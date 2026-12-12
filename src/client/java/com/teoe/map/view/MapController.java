package com.teoe.map.view;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.Client;
import com.teoe.map.compat.Hud;
import com.teoe.map.config.ConfigScreen;
import com.teoe.map.config.Keybinds;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.nav.Navigation;
import com.teoe.map.render.TileCacheOptions;
import com.teoe.map.render.TileTextureCache;
import com.teoe.map.session.MapSession;
import com.teoe.map.storage.DimensionStore;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * La mappa a tutto schermo (SPEC §7.4): apertura e chiusura, vista attuale e camera di ogni vista. Singleton,
 * {@link #get()}; si usa solo dal main/render thread.
 * <p>
 * <b>Senza {@code Screen}:</b> all'apertura il mouse viene sganciato ({@code releaseMouse}) e i tasti restano al gioco,
 * quindi il giocatore continua a muoversi. I mixin su {@code MouseHandler} e {@code KeyboardHandler} passano mouse ed
 * {@code ESC} alla mappa ({@link MapInputHooks}). La mappa si chiude da sola quando si apre una qualsiasi
 * {@code Screen} e alla disconnessione.
 * <p>
 * La camera di ogni vista si ricorda tra un'apertura e l'altra (fino alla disconnessione): a ogni apertura e a ogni
 * cambio vista si centra sul giocatore e solo lo zoom resta quello della vista (WP-60). Possiede l'unica
 * {@link TileTextureCache} della mappa.
 * <p>
 * <b>Lucchetto (WP-62):</b> {@link #isCameraLocked()} è un solo valore per tutte le viste, in RAM: resta alla chiusura
 * della mappa e al cambio di vista e si azzera alla disconnessione, con le camere. Col blocco {@link MapHud} centra la
 * camera sul giocatore a ogni frame, senza toccare lo zoom; se la vista non può mostrarlo la camera sta ferma.
 * <p>
 * <b>Spostamento animato (WP-70, {@link CenterGlide}):</b> quando {@link #setView} (apertura, cambio vista) o
 * l'attivazione del lucchetto centrano la camera sul giocatore, la camera scorre fin lì in 300 ms invece di saltare,
 * se il giocatore è entro due schermi; altrimenti salta come prima. Un trascinamento (pan o selezione), la chiusura
 * della mappa, lo sblocco e {@link #resume()} (che riapre la mappa com'era) lo fermano. {@link #updateCamera} lo fa
 * avanzare a ogni frame, prima del blocco.
 * <p>
 * <b>Config:</b> applica colori, priorità, overlay e budget della cache a ogni salvataggio, senza riaprire la mappa.
 * <p>
 * <b>Vista all'apertura:</b> si riprende l'ultima vista usata se mostra la dimensione del giocatore (es. l'overlay
 * mentre si passa da Overworld a Nether), altrimenti la vista della dimensione del giocatore.
 * <p>
 * <b>Modalità disegno (WP-95):</b> lo stato è nell'input ({@link MapInputController#isDrawMode()}), in RAM. Si spegne
 * alla chiusura della mappa (tasto, {@code ESC}, una {@code Screen}), a ogni apertura e alla disconnessione; resta
 * solo dopo la finestra di modifica di una forma, aperta con {@link #openKeepingDrawMode} e chiusa con
 * {@link #resume()}. Dove va una forma lo decide {@link #drawTarget()}.
 */
public final class MapController {
	private static final MapController INSTANCE = new MapController();
	private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "map");
	/** Opzione JVM di debug: {@code -Dteoe_map.autoopen=true} apre la mappa alla prima occasione dopo l'avvio. */
	private static final boolean AUTO_OPEN = Boolean.getBoolean("teoe_map.autoopen");
	/**
	 * Opzione JVM di debug: {@code -Dteoe_map.bench=true} con la mappa aperta cicla le viste ogni
	 * {@value #BENCH_PERIOD_NANOS} ns, con lo zoom al minimo, e logga i tempi di ogni vista ({@link MapPerfLog}).
	 */
	private static final boolean BENCH = Boolean.getBoolean("teoe_map.bench");
	private static final long BENCH_PERIOD_NANOS = 5_000_000_000L;

	private final ViewManager views = new ViewManager();
	private final Map<String, Camera> cameras = new HashMap<>();
	private final MapInputController input = new MapInputController(this::camera, this::popup,
			this::isCameraLocked, this::toggleCameraLock, this::cycleView, Navigation::togglePause,
			() -> this.hud.controls());
	private final MapHud hud = new MapHud(this);
	private final Camera detached = new Camera();
	private final CenterGlide glide = new CenterGlide();
	private TileTextureCache cache;
	private String paletteSignature;
	private MapView currentView;
	private @Nullable MapPopup popup;
	private boolean open;
	private boolean cameraLocked;
	/** Una selezione d'area ha sospeso il lucchetto (WP-78): al rilascio la camera torna sul giocatore scorrendo. */
	private boolean lockSuspended;
	private boolean autoOpened;
	private long benchSwitchAt;
	/** WP-95: la mappa si chiude per la finestra di modifica di una forma, la modalità disegno resta fino al resume. */
	private boolean holdDrawMode;

	private MapController() {
		input.setConfigButtonHandler(this::openConfig); // WP-76
		input.setDrawTarget(this::drawTarget); // WP-95
	}

	public static MapController get() {
		return INSTANCE;
	}

	/** Chiamato una volta da {@code onInitializeClient}. */
	public static void init() {
		INSTANCE.applyConfig();
		TeoeMapConfig.addListener(INSTANCE::applyConfig);
		// WP-50: prima dell'action bar (e quindi di titoli e chat), così le conferme dell'action bar si vedono sopra la
		// mappa aperta.
		Hud.attachElementBefore(Hud.OVERLAY_MESSAGE, HUD_ID, INSTANCE.hud::render);
		ClientTickEvents.END_CLIENT_TICK.register(client -> INSTANCE.tick(client));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(INSTANCE::onDisconnect));
	}

	public boolean isOpen() {
		return open;
	}

	public void toggle() {
		if (open) {
			close();
		} else {
			open();
		}
	}

	/**
	 * Apre la mappa sulla vista della dimensione del giocatore. Non fa nulla se c'è una {@code Screen} aperta o se non
	 * c'è una sessione.
	 *
	 * @return true se la mappa è aperta
	 */
	public boolean open() {
		Minecraft mc = Minecraft.getInstance();
		DimKey dim = MapSession.current().map(MapSession::activeDim).orElse(null);
		if (open || Client.screen() != null || mc.player == null || dim == null) {
			return open;
		}
		setView(viewOnOpen(dim));
		holdDrawMode = false;
		input.exitDrawMode(); // WP-95: riaprendo la mappa la modalità disegno è spenta
		open = true;
		mc.mouseHandler.releaseMouse();
		return true;
	}

	private MapView viewOnOpen(DimKey dim) {
		if (currentView != null && currentView.shows(dim)) {
			// Per id: l'istanza può essere stata ricreata (es. overlay dopo un cambio di config).
			for (MapView v : views.cycle(dim)) {
				if (v.id().equals(currentView.id())) {
					return v;
				}
			}
		}
		return views.defaultFor(dim);
	}

	/**
	 * Riapre la mappa com'era quando si è chiusa: stessa vista (se mostra ancora la dimensione del giocatore) e stessa
	 * camera, senza centrare sul giocatore se la camera non è bloccata (WP-62). Serve dopo una {@code Screen} aperta da
	 * un'azione (WP09: la schermata del checkpoint). Le stesse condizioni di {@link #open()}.
	 *
	 * @return true se la mappa è aperta
	 */
	public boolean resume() {
		Minecraft mc = Minecraft.getInstance();
		DimKey dim = MapSession.current().map(MapSession::activeDim).orElse(null);
		if (open || Client.screen() != null || mc.player == null || dim == null) {
			return open;
		}
		MapView v = viewOnOpen(dim);
		glide.cancel();
		if (currentView != null && v.id().equals(currentView.id()) && cameras.containsKey(v.id())) {
			currentView = v; // stessa camera, ricentrata solo col blocco
			if (cameraLocked) {
				centerOnPlayer(camera(), v);
			}
			input.reset();
			closePopup();
		} else {
			setView(v);
		}
		holdDrawMode = false; // WP-95: la modalità disegno tenuta per la finestra di modifica resta
		open = true;
		mc.mouseHandler.releaseMouse();
		return true;
	}

	/**
	 * Apre {@code screen} (WP-95: la finestra di modifica di una forma), che chiude la mappa tenendo accesa la modalità
	 * disegno: alla chiusura la schermata riapre la mappa con {@link #resume()}.
	 */
	public void openKeepingDrawMode(Screen screen) {
		holdDrawMode = open && input.isDrawMode();
		Client.setScreen(screen);
	}

	/**
	 * Dove va una forma disegnata adesso (WP-95, {@link DrawMode#target}): la vista attuale e la dimensione del
	 * giocatore; {@code null} senza vista o nell'overlay col giocatore fuori da Overworld e Nether.
	 */
	DrawMode.@Nullable Target drawTarget() {
		DimKey dim = MapSession.current().map(MapSession::activeDim).orElse(null);
		if (currentView == null) {
			return null;
		}
		return DrawMode.target(currentView.spaceDim(), HoverHighlight.isOverlay(currentView), dim);
	}

	/**
	 * Il bottone delle opzioni (WP-76): apre la schermata di config, che chiude la mappa; alla chiusura (<i>Fatto</i>
	 * o <i>Annulla</i>) la schermata la riapre com'era con {@link #resume()}.
	 */
	void openConfig() {
		Client.setScreen(ConfigScreen.forMap());
	}

	/** Chiude la mappa e riaggancia il mouse al gioco (se non c'è una {@code Screen} che lo gestisce). */
	public void close() {
		close(true);
	}

	void close(boolean regrabMouse) {
		if (!open) {
			return;
		}
		open = false;
		input.reset();
		if (!holdDrawMode) {
			input.exitDrawMode(); // WP-95
		}
		glide.cancel();
		lockSuspended = false;
		closePopup();
		Minecraft mc = Minecraft.getInstance();
		if (regrabMouse && Client.screen() == null) {
			mc.mouseHandler.grabMouse();
		}
	}

	/**
	 * Cambia vista: la camera della vista si centra sul giocatore, scorrendo se è vicino (WP-70), e lo zoom resta.
	 */
	public void setView(MapView v) {
		currentView = v;
		lockSuspended = false;
		glideToPlayer(cameras.computeIfAbsent(v.id(), id -> detached.copy()), v);
		input.reset();
		closePopup();
	}

	/**
	 * Centra {@code c} sul giocatore con lo spostamento animato (WP-70) se è entro {@link CenterGlide#MAX_SCREENS}
	 * schermi, altrimenti subito; niente se {@code v} non può mostrarlo.
	 */
	private void glideToPlayer(Camera c, MapView v) {
		double[] p = playerPos(v);
		if (p == null) {
			glide.cancel();
		} else if (!glide.start(c, p[0], p[1], System.nanoTime())) {
			c.centerOn(p[0], p[1]);
		}
	}

	/**
	 * A ogni frame della mappa aperta, prima dell'input ({@link MapHud}): fa avanzare lo spostamento animato (WP-70),
	 * fermandolo durante un trascinamento; senza spostamento, col blocco centra la camera sul giocatore (WP-62).
	 * Finita una selezione fatta col blocco (WP-78: durante la selezione la camera è libera, con lo zoom e lo
	 * scorrimento al bordo; WP-84: anche durante la costruzione di un poligono, col pan) la camera torna sul giocatore
	 * come all'attivazione del blocco: scorre se è entro
	 * {@link CenterGlide#MAX_SCREENS} schermi, altrimenti salta.
	 */
	void updateCamera(Camera cam, MapView view) {
		if (cameraLocked && input.freesCamera()) {
			lockSuspended = true;
		} else if (lockSuspended) {
			lockSuspended = false;
			if (cameraLocked) {
				glideToPlayer(cam, view);
			}
		}
		if (glide.active()) {
			double[] p = input.isDragging() ? null : playerPos(view);
			if (p != null) {
				glide.step(cam, p[0], p[1], System.nanoTime());
				return;
			}
			glide.cancel();
		}
		if (input.followsPlayer()) {
			centerOnPlayer(cam, view);
		}
	}

	public @Nullable MapView currentView() {
		return currentView;
	}

	/** {@code true} se la camera è bloccata sul giocatore (WP-62). */
	public boolean isCameraLocked() {
		return cameraLocked;
	}

	/** Inverte il blocco della camera: all'attivazione la camera va subito sul giocatore. */
	void toggleCameraLock() {
		cameraLocked = !cameraLocked;
		if (!cameraLocked) {
			glide.cancel();
		} else if (currentView != null) {
			glideToPlayer(camera(), currentView); // WP-70: scorre fino al giocatore, poi lo segue
		}
	}

	/** La camera della vista attuale (una camera staccata se non c'è ancora una vista). */
	public Camera camera() {
		Camera c = currentView == null ? null : cameras.get(currentView.id());
		return c != null ? c : detached;
	}

	/**
	 * Lo zoom della camera di {@code v} (WP-14: la minimappa usa lo stesso). Se la vista non ha ancora una camera, lo
	 * zoom con cui {@link #setView} ne creerebbe una nuova. Non crea camere.
	 */
	public double pixelsPerChunkFor(MapView v) {
		Camera c = cameras.get(v.id());
		return (c != null ? c : detached).pixelsPerChunk();
	}

	/** Installa il popup disegnato sopra la mappa (WP08: il menu contestuale); {@code null} lo rimuove. */
	public void setPopup(@Nullable MapPopup p) {
		closePopup();
		popup = p;
	}

	public @Nullable MapPopup popup() {
		return popup;
	}

	/** Chiude il popup, se è aperto. */
	public void closePopup() {
		if (popup != null && popup.isOpen()) {
			popup.close();
		}
	}

	/**
	 * Lo stato del chunk {@code (cx, cz)} di {@code dim} preso solo dai dati già in RAM dello store
	 * ({@link DimensionStore#hasTile} e {@link DimensionStore#get}: i tile caricati o modificati in sessione). Mai IO.
	 * Dal WP-69 la barra informativa non legge più lo snapshot del tile sotto il cursore: un tile che è solo su disco
	 * dà {@link CellState#EMPTY}.
	 *
	 * Un chunk in un'area nascosta (WP-108) vale {@link CellState#EMPTY}, anche prima che le aree siano caricate.
	 *
	 * @return {@link CellState#EMPTY} anche se lo stato non è noto, senza sessione o con lo storage chiuso
	 */
	public CellState cachedStateAt(DimKey dim, int cx, int cz) {
		MapSession session = MapSession.current().orElse(null);
		if (session == null || !HiddenAreas.ready() || HiddenAreas.mask().hidesCell(dim, 0, cx, cz)) {
			return CellState.EMPTY;
		}
		try {
			DimensionStore store = session.storage().dimension(dim);
			return store.hasTile(TileKey.ofChunk(0, cx, cz)) ? store.get(cx, cz) : CellState.EMPTY;
		} catch (IllegalStateException e) {
			return CellState.EMPTY; // storage chiuso durante la disconnessione
		}
	}

	/**
	 * Tempi dell'ultimo frame disegnato con la mappa aperta (WP12, overlay di debug). Solo render thread.
	 *
	 * @param frameNanos  tutto l'elemento HUD della mappa (upload, layer, selezione, legenda, barra)
	 * @param layersNanos solo il disegno dei layer (come il benchmark delle viste)
	 * @param level       livello scelto; {@code -1} prima del primo frame
	 */
	public record FrameTimes(long frameNanos, long layersNanos, int level) {
	}

	public FrameTimes lastFrameTimes() {
		return new FrameTimes(hud.lastFrameNanos, hud.lastLayersNanos, hud.lastLevel);
	}

	public MapInputController input() {
		return input;
	}

	public ViewManager views() {
		return views;
	}

	/** La cache delle texture della mappa, creata al primo uso. Solo render thread. */
	public TileTextureCache cache() {
		if (cache == null) {
			TeoeMapConfig config = TeoeMapConfig.get();
			cache = new TileTextureCache(TileCacheOptions.DEFAULT, HiddenAreas::mask); // WP-108
			cache.setPalette(config.palette());
			paletteSignature = config.paletteSignature();
		}
		return cache;
	}

	/** Passa alla vista successiva (tasto vista e bottone delle viste sulla mappa, WP-68). */
	public void cycleView() {
		DimKey dim = MapSession.current().map(MapSession::activeDim).orElse(null);
		if (currentView != null && dim != null) {
			setView(views.next(currentView, dim));
		}
	}

	/**
	 * Centra {@code c} sul giocatore, con la stessa posizione interpolata della freccia ({@code PlayerLayer}): col blocco
	 * la freccia resta ferma al centro. Non fa nulla se {@code v} non può mostrare il giocatore.
	 */
	static void centerOnPlayer(Camera c, MapView v) {
		double[] pos = playerPos(v);
		if (pos != null) {
			c.centerOn(pos[0], pos[1]);
		}
	}

	/**
	 * Il giocatore nello spazio di {@code v}, in chunk, con la posizione interpolata della freccia; {@code null} se non
	 * c'è o se la vista non può mostrarlo.
	 */
	private static double @Nullable [] playerPos(MapView v) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		DimKey dim = MapSession.current().map(MapSession::activeDim).orElse(null);
		if (player == null || dim == null) {
			return null;
		}
		Vec3 p = player.getPosition(mc.getDeltaTracker().getGameTimeDeltaPartialTick(true));
		return v.toViewSpace(dim, p.x / 16.0, p.z / 16.0);
	}

	private void tick(Minecraft mc) {
		if (AUTO_OPEN && !autoOpened && Client.screen() == null && mc.player != null && mc.isWindowActive()) {
			autoOpened = open();
		}
		while (Keybinds.TOGGLE_MAP.consumeClick()) {
			toggle();
		}
		while (Keybinds.CYCLE_VIEW.consumeClick()) {
			if (open) {
				cycleView();
			}
		}
		if (open && (Client.screen() != null || mc.player == null || MapSession.current().isEmpty())) {
			close(false);
		}
		if (BENCH && open) {
			benchTick();
		}
	}

	/**
	 * Applica la config attuale (main thread, a ogni salvataggio): palette (invalida le texture solo se i colori sono
	 * cambiati) e stile dell'overlay. I budget della cache sono fissi ({@link TileCacheOptions#DEFAULT}, WP-45). La vista attuale si sostituisce con la nuova
	 * istanza con lo stesso id, senza toccare la camera.
	 */
	private void applyConfig() {
		TeoeMapConfig config = TeoeMapConfig.get();
		if (cache != null) {
			String signature = config.paletteSignature();
			if (!signature.equals(paletteSignature)) {
				paletteSignature = signature;
				cache.setPalette(config.palette());
			}
		}
		views.setOverlayStyle(config.overlayNetherAlpha, config.overlayInset);
		if (currentView != null && currentView.id().equals(ViewManager.OVERLAY_ID)) {
			currentView = views.overlay();
		}
	}

	private void benchTick() {
		long now = System.nanoTime();
		if (benchSwitchAt == 0) {
			benchSwitchAt = now + BENCH_PERIOD_NANOS;
			camera().setPixelsPerChunk(camera().minPixelsPerChunk());
			hud.perf().reset();
		} else if (now >= benchSwitchAt) {
			benchSwitchAt = now + BENCH_PERIOD_NANOS;
			Camera prev = camera();
			hud.perf().logAndReset(currentView, prev);
			cycleView();
			Camera c = camera();
			c.setViewport(prev.width(), prev.height(), prev.guiScale());
			c.setPixelsPerChunk(c.minPixelsPerChunk());
		}
	}

	private void onDisconnect() {
		close(false);
		holdDrawMode = false;
		input.exitDrawMode(); // WP-95
		glide.cancel();
		benchSwitchAt = 0;
		cameras.clear();
		cameraLocked = false;
		currentView = null;
		if (cache != null) {
			cache.clear();
		}
	}
}

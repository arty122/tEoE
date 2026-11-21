package com.teoe.map.view;

import com.teoe.map.core.ChunkRect;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Input del mouse con la mappa aperta (SPEC §7.4): rotellina = zoom sul cursore, trascinamento sinistro = pan,
 * {@code Shift} + trascinamento sinistro = selezione di un'area, click destro = menu del punto, click della rotellina
 * = azione rapida di navigazione (WP-31). I mixin su {@code MouseHandler} passano qui gli eventi e li annullano per il
 * gioco. Coordinate in pixel della GUI.
 * <p>
 * <b>Punti di estensione:</b> {@link #setRightClickHandler} (WP08, menu contestuale),
 * {@link #setAreaSelectionHandler} (WP10, menu dell'area) e {@link #setMiddleClickHandler} (WP-31, click della
 * rotellina). Di default non fanno nulla. Con un {@link MapPopup} aperto i click premuti vanno prima al popup e la
 * rotellina lo chiude.
 * <p>
 * <b>Lucchetto (WP-62):</b> il tasto sinistro premuto su {@link MapCameraLock} inverte il blocco della camera e non
 * inizia pan né selezione, anche con {@code Shift}. Da bloccata il trascinamento non fa nulla, la rotellina zooma sul
 * centro del viewport (cioè sul giocatore) e {@code Shift} + trascinamento seleziona come sempre.
 * <p>
 * <b>Bottone delle viste (WP-68):</b> il tasto sinistro premuto su {@link MapViewButton} fa lo stesso del tasto vista
 * ({@link MapController#cycleView()}) e non inizia pan né selezione, anche con {@code Shift}. I due bottoni si cercano
 * nel {@link MapControlsLayout} dell'ultimo frame disegnato ({@link MapHud}); prima del primo frame non ce ne sono.
 * <p>
 * <b>Bottone della navigazione (WP-72):</b> il tasto sinistro premuto su {@link MapNavButton} fa lo stesso del tasto
 * <i>pausa/riprendi</i> e non inizia pan né selezione, anche con {@code Shift}.
 * <p>
 * <b>Bottone delle opzioni (WP-76):</b> il tasto sinistro premuto su {@link MapConfigButton} chiama il gestore di
 * {@link #setConfigButtonHandler} (la schermata di config) e non inizia pan né selezione, anche con {@code Shift}.
 * <p>
 * <b>Inerzia (WP-70, {@link PanInertia}):</b> lasciato il trascinamento la mappa continua a scivolare e rallenta. Un
 * tasto qualsiasi premuto, il blocco della camera e {@link #reset()} fermano la scivolata; la rotellina no.
 * <p>
 * <b>Selezione grande (WP-78):</b> il primo angolo della selezione si salva nello spazio della vista (chunk), non in
 * pixel: durante uno {@code Shift} + trascinamento si può zoomare con la rotellina (sempre sul cursore, anche col
 * lucchetto: la camera è libera finché dura la selezione) e, con il cursore vicino a un bordo del viewport, la mappa
 * scorre ({@link EdgePan}); il primo angolo resta sul suo chunk e l'area può essere più grande dello schermo.
 * <p>
 * Solo render thread (in Minecraft è anche il main thread).
 */
public final class MapInputController {
	/** Fattore di zoom per ogni scatto della rotellina. */
	public static final double ZOOM_STEP = 1.25;
	/**
	 * Sotto questo spostamento (pixel della GUI) uno Shift+trascinamento non è una selezione: vale sul movimento del
	 * cursore o sul rettangolo a schermo (WP-78: uno zoom o uno scorrimento senza muovere il mouse la allargano).
	 */
	private static final double MIN_SELECTION_PX = 2;

	@FunctionalInterface
	public interface RightClickHandler {
		void onRightClick(double screenX, double screenY);
	}

	@FunctionalInterface
	public interface MiddleClickHandler {
		/** @param modifiers i modificatori GLFW ({@code GLFW_MOD_SHIFT}, …) */
		void onMiddleClick(double screenX, double screenY, int modifiers);
	}

	@FunctionalInterface
	public interface AreaSelectionHandler {
		/** @param rectInViewSpace i chunk selezionati, nello spazio della vista */
		void onAreaSelected(ChunkRect rectInViewSpace);
	}

	private final Supplier<Camera> camera;
	private final Supplier<@Nullable MapPopup> popup;
	private final BooleanSupplier cameraLocked;
	private final Runnable toggleCameraLock;
	private final Runnable cycleView;
	private final Runnable toggleNavigation;
	private final Supplier<@Nullable MapControlsLayout> controls;
	private final LongSupplier clock;
	private final PanInertia inertia = new PanInertia();
	private final EdgePan edgePan = new EdgePan();
	private RightClickHandler rightClickHandler = (x, y) -> {
	};
	private AreaSelectionHandler areaSelectionHandler = rect -> {
	};
	private MiddleClickHandler middleClickHandler = (x, y, modifiers) -> {
	};
	private Runnable configButtonHandler = () -> {
	};

	private boolean panning;
	private double lastX;
	private double lastY;
	private boolean selecting;
	/** Dove è stato premuto lo Shift + trascinamento, in pixel della GUI: solo per la soglia del movimento. */
	private double selStartX;
	private double selStartY;
	/** Il primo angolo della selezione nello spazio della vista, in chunk (WP-78): resta fermo sulla mappa. */
	private double selAnchorX;
	private double selAnchorZ;
	private double mouseX;
	private double mouseY;

	/**
	 * @param camera           la camera della vista attuale
	 * @param popup            il popup sopra la mappa, se c'è
	 * @param cameraLocked     se la camera è bloccata sul giocatore (WP-62)
	 * @param toggleCameraLock inverte il blocco della camera
	 * @param cycleView        passa alla vista successiva, come il tasto vista (WP-68)
	 * @param toggleNavigation mette in pausa o riprende la navigazione, come il tasto <i>pausa/riprendi</i> (WP-72)
	 * @param controls         il blocco dei controlli dell'ultimo frame disegnato; {@code null} prima del primo
	 */
	MapInputController(Supplier<Camera> camera, Supplier<@Nullable MapPopup> popup, BooleanSupplier cameraLocked,
			Runnable toggleCameraLock, Runnable cycleView, Runnable toggleNavigation,
			Supplier<@Nullable MapControlsLayout> controls) {
		this(camera, popup, cameraLocked, toggleCameraLock, cycleView, toggleNavigation, controls, System::nanoTime);
	}

	/** Come l'altro costruttore, con l'orologio dell'inerzia in nanosecondi (finto nei test). */
	MapInputController(Supplier<Camera> camera, Supplier<@Nullable MapPopup> popup, BooleanSupplier cameraLocked,
			Runnable toggleCameraLock, Runnable cycleView, Runnable toggleNavigation,
			Supplier<@Nullable MapControlsLayout> controls, LongSupplier clock) {
		this.clock = clock;
		this.camera = camera;
		this.popup = popup;
		this.cameraLocked = cameraLocked;
		this.toggleCameraLock = toggleCameraLock;
		this.cycleView = cycleView;
		this.toggleNavigation = toggleNavigation;
		this.controls = controls;
	}

	public void setRightClickHandler(RightClickHandler handler) {
		rightClickHandler = Objects.requireNonNull(handler);
	}

	public void setAreaSelectionHandler(AreaSelectionHandler handler) {
		areaSelectionHandler = Objects.requireNonNull(handler);
	}

	public void setMiddleClickHandler(MiddleClickHandler handler) {
		middleClickHandler = Objects.requireNonNull(handler);
	}

	/** Il click sul bottone delle opzioni (WP-76); di default non fa nulla. */
	public void setConfigButtonHandler(Runnable handler) {
		configButtonHandler = Objects.requireNonNull(handler);
	}

	/** Click destro: chiama il gestore del WP08. */
	public void onRightClick(double screenX, double screenY) {
		rightClickHandler.onRightClick(screenX, screenY);
	}

	/** Fine di uno Shift+trascinamento: chiama il gestore del WP10. */
	public void onAreaSelected(ChunkRect rect) {
		areaSelectionHandler.onAreaSelected(rect);
	}

	/** Un tasto del mouse premuto o rilasciato ({@code GLFW_PRESS} / {@code GLFW_RELEASE}). */
	void onMouseButton(int button, int action, int modifiers, double x, double y) {
		boolean press = action == GLFW.GLFW_PRESS;
		if (press) {
			inertia.cancel(); // WP-70: un click ferma la scivolata
		}
		MapPopup p = popup.get();
		if (press && p != null && p.isOpen() && p.mousePressed(button, x, y)) {
			mouseX = x;
			mouseY = y;
			return;
		}
		if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
			if (press) {
				MapControlsLayout c = controls.get();
				if (c != null && c.lock().contains(x, y)) {
					toggleCameraLock.run();
				} else if (c != null && c.viewBtn().contains(x, y)) {
					cycleView.run();
				} else if (c != null && c.navBtn().contains(x, y)) {
					toggleNavigation.run();
				} else if (c != null && c.configBtn().contains(x, y)) {
					configButtonHandler.run();
				} else if ((modifiers & GLFW.GLFW_MOD_SHIFT) != 0) {
					selecting = true;
					selStartX = x;
					selStartY = y;
					Camera cam = camera.get();
					selAnchorX = cam.screenToChunkX(x);
					selAnchorZ = cam.screenToChunkZ(y);
					edgePan.start(clock.getAsLong());
				} else {
					panning = !cameraLocked.getAsBoolean();
					if (panning) {
						inertia.startDrag(clock.getAsLong());
					}
				}
				lastX = x;
				lastY = y;
				mouseX = x;
				mouseY = y;
			} else if (action == GLFW.GLFW_RELEASE) {
				onFrame(x, y);
				if (panning) {
					inertia.release(clock.getAsLong());
				}
				panning = false;
				if (selecting) {
					boolean large = largeEnough();
					selecting = false;
					edgePan.stop();
					if (large) {
						onAreaSelected(selectionRect(x, y));
					}
				}
			}
		} else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && press) {
			onRightClick(x, y);
		} else if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && press && !selecting) {
			middleClickHandler.onMiddleClick(x, y, modifiers); // WP-31; ignorato durante una selezione d'area
		}
	}

	void onScroll(double amount, double x, double y) {
		if (amount != 0 && Double.isFinite(amount)) {
			MapPopup p = popup.get();
			if (p != null && p.isOpen()) {
				p.close();
			}
			Camera cam = camera.get();
			// WP-62: col lucchetto lo zoom resta sul giocatore, al centro del viewport; durante una selezione (WP-78) la
			// camera non segue e lo zoom è sul cursore, così l'angolo sotto il cursore resta dov'è.
			boolean center = followsPlayer();
			cam.zoomAt(Math.pow(ZOOM_STEP, amount), center ? cam.width() / 2.0 : x, center ? cam.height() / 2.0 : y);
		}
	}

	/**
	 * A ogni frame, con la posizione del cursore: applica il pan del trascinamento o la scivolata (WP-70) e, durante una
	 * selezione, lo scorrimento al bordo (WP-78).
	 */
	void onFrame(double x, double y) {
		if (selecting) {
			Camera cam = camera.get();
			double[] d = edgePan.step(x, y, cam.width(), cam.height(), clock.getAsLong());
			if (d != null) {
				cam.panPixels(-d[0], -d[1]); // la camera va verso il bordo: la mappa scorre al contrario
			}
		} else if (panning) {
			if (x != lastX || y != lastY) {
				camera.get().panPixels(x - lastX, y - lastY);
			}
			inertia.drag(x - lastX, y - lastY, clock.getAsLong());
		} else if (inertia.gliding()) {
			if (cameraLocked.getAsBoolean()) {
				inertia.cancel();
			} else {
				double[] d = inertia.step(clock.getAsLong());
				if (d != null) {
					camera.get().panPixels(d[0], d[1]);
				}
			}
		}
		lastX = x;
		lastY = y;
		mouseX = x;
		mouseY = y;
	}

	/** Annulla trascinamenti, selezioni e scivolate in corso (alla chiusura della mappa o al cambio di vista). */
	void reset() {
		panning = false;
		selecting = false;
		inertia.cancel();
		edgePan.stop();
	}

	/** {@code true} durante un trascinamento (pan o selezione): ferma lo spostamento animato della camera (WP-70). */
	boolean isDragging() {
		return panning || selecting;
	}

	/** {@code true} durante uno {@code Shift} + trascinamento (anche prima che il cursore si sposti); WP-24. */
	boolean isSelecting() {
		return selecting;
	}

	/**
	 * {@code true} se in questo frame la camera va centrata sul giocatore (WP-62): col blocco attivo, tranne durante una
	 * selezione (la camera è libera per lo zoom e lo scorrimento al bordo, WP-78); riprende al rilascio.
	 */
	boolean followsPlayer() {
		return cameraLocked.getAsBoolean() && !selecting;
	}

	public double mouseX() {
		return mouseX;
	}

	public double mouseY() {
		return mouseY;
	}

	/**
	 * Il rettangolo, in pixel della GUI, della selezione in corso: {@code {x0, y0, x1, y1}}, dal primo angolo riportato
	 * a schermo con la camera di adesso (può stare fuori dallo schermo, WP-78) al cursore; {@code null} se nessuna.
	 */
	public double @Nullable [] selectionScreenRect() {
		if (!selecting) {
			return null;
		}
		Camera cam = camera.get();
		double ax = cam.chunkToScreenX(selAnchorX);
		double ay = cam.chunkToScreenZ(selAnchorZ);
		return new double[] {Math.min(ax, mouseX), Math.min(ay, mouseY), Math.max(ax, mouseX), Math.max(ay, mouseY)};
	}

	/** La soglia di {@link #MIN_SELECTION_PX}: sul movimento del cursore o sul rettangolo a schermo. */
	private boolean largeEnough() {
		if (Math.abs(mouseX - selStartX) >= MIN_SELECTION_PX || Math.abs(mouseY - selStartY) >= MIN_SELECTION_PX) {
			return true;
		}
		double[] r = selectionScreenRect();
		return r != null && (r[2] - r[0] >= MIN_SELECTION_PX || r[3] - r[1] >= MIN_SELECTION_PX);
	}

	/**
	 * La selezione in corso come rettangolo di chunk (quello che si selezionerebbe rilasciando adesso), per disegnarla
	 * allineata ai chunk; {@code null} se non c'è o se il cursore non si è ancora spostato abbastanza. Aggiunto nel WP10.
	 */
	public @Nullable ChunkRect selectionChunkRect() {
		if (!selecting || !largeEnough()) {
			return null;
		}
		return selectionRect(mouseX, mouseY);
	}

	/** Dal primo angolo (spazio della vista) al cursore {@code (x, y)} convertito con la camera di adesso. */
	private ChunkRect selectionRect(double x, double y) {
		Camera cam = camera.get();
		return ChunkRect.normalized((int) Math.floor(selAnchorX), (int) Math.floor(selAnchorZ),
				(int) Math.floor(cam.screenToChunkX(x)), (int) Math.floor(cam.screenToChunkZ(y)));
	}
}

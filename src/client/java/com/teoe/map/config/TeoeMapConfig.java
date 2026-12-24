package com.teoe.map.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.draw.Drawing;
import com.teoe.map.elytra.ElytraSettings;
import com.teoe.map.elytra.FlightMode;
import com.teoe.map.elytra.FlightSettings;
import com.teoe.map.link.LinkClient;
import com.teoe.map.minimap.MinimapPosition;
import com.teoe.map.nav.ElytraEngine;
import com.teoe.map.nav.follow.FollowNavigatorType;
import com.teoe.map.nav.follow.GoalSelector;
import com.teoe.map.nav.plan.TrailGapFiller;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.session.SessionManager;
import com.teoe.map.storage.AtomicFiles;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.view.ViewManager;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Configurazione del mod (SPEC §11), serializzata con Gson in {@code config/teoe_map.json}. Un solo oggetto condiviso,
 * {@link #get()}; i campi si modificano dal main thread (la schermata della config, {@link ConfigScreen}, WP-76) e poi
 * si chiama {@link #save()}, che li normalizza, li scrive e avvisa i listener ({@link #addListener}).
 * <p>
 * <b>Colori:</b> per ogni dimensione nota (Overworld, Nether, End) e stato, stringhe {@code "#AARRGGBB"}. Le dimensioni
 * custom usano i colori dell'Overworld; una voce nel JSON con l'id di un'altra dimensione ne sovrascrive i colori.
 * <p>
 * <b>File:</b> se manca viene creato con i default. Un JSON malformato porta ai default con un warning: il file viene
 * rinominato in {@code teoe_map.json.corrupt} (resta recuperabile) e riscritto. I valori fuori intervallo si riportano
 * nell'intervallo, quelli mancanti prendono il default. I campi sconosciuti (opzioni tolte: per esempio quelle diventate
 * costanti nel WP-45) Gson li ignora, senza {@code .corrupt}; al prossimo salvataggio spariscono dal file.
 */
public final class TeoeMapConfig {
	public static final String FILE_NAME = TeoeMapClient.MOD_ID + ".json";
	public static final int CONFIG_VERSION = 1;
	/** Le dimensioni con colori propri nella schermata; le altre usano quelli dell'Overworld. */
	public static final List<DimKey> KNOWN_DIMS = List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END);
	/** Gli stati con un colore (tutti tranne {@link CellState#EMPTY}). */
	public static final List<CellState> STATES = List.of(CellState.NEW, CellState.OLD, CellState.OLD_GEN,
			CellState.SOFT_OLD);

	public static final float DEFAULT_OVERLAY_NETHER_ALPHA = ViewManager.DEFAULT_OVERLAY_NETHER_ALPHA;
	public static final float DEFAULT_OVERLAY_INSET = ViewManager.DEFAULT_OVERLAY_INSET;
	/** L'opacità dello sfondo del WP05 ({@code 0xD0}). */
	public static final float DEFAULT_BACKGROUND_OPACITY = 0xD0 / 255f;
	/** WP-94: bianco semitrasparente, si vede sopra tutti i colori degli stati e sullo sfondo scuro. */
	public static final int DEFAULT_HIGHWAY_COLOR = 0xA0FFFFFF;
	/** WP-95: giallo ambra opaco, il colore delle linee nuove (segmenti e rette). */
	public static final int DEFAULT_DRAWING_LINE_COLOR = 0xFFFFD54F;
	/** WP-95: lo stesso giallo semitrasparente, il riempimento delle forme nuove (rettangoli e cerchi). */
	public static final int DEFAULT_DRAWING_FILL_COLOR = 0x50FFD54F;
	/** WP-95: spessore delle linee nuove in pixel della GUI, {@value #MIN_DRAWING_LINE_WIDTH}..{@value #MAX_DRAWING_LINE_WIDTH}. */
	public static final int DEFAULT_DRAWING_LINE_WIDTH = Drawing.DEFAULT_WIDTH;
	public static final int MIN_DRAWING_LINE_WIDTH = Drawing.MIN_WIDTH;
	public static final int MAX_DRAWING_LINE_WIDTH = Drawing.MAX_WIDTH;
	/** Colore dello sfondo senza alpha. */
	public static final int BACKGROUND_RGB = 0x101014;
	public static final float MIN_OVERLAY_INSET = 0.1f;

	/** Lato della minimappa in pixel della GUI (WP-14). */
	public static final int DEFAULT_MINIMAP_SIZE = 128;
	public static final int MIN_MINIMAP_SIZE = 64;
	public static final int MAX_MINIMAP_SIZE = 256;
	public static final MinimapPosition DEFAULT_MINIMAP_POSITION = MinimapPosition.TOP_RIGHT;
	/** Navigazione (SPEC §15): raggi entro cui un goal è raggiunto, in blocchi. */
	public static final int DEFAULT_NAV_BARITONE_REACH_RADIUS = 250;
	public static final int DEFAULT_NAV_LOOK_REACH_RADIUS = 64;
	public static final int MIN_NAV_REACH_RADIUS = 16;
	public static final int MAX_NAV_REACH_RADIUS = 1024;
	/** Distanza tra le righe di una scansione (WP-18, WP-19), in chunk. */
	public static final int DEFAULT_NAV_ROW_GAP = 12;
	/** Distanza tra i giri della spirale (WP-17), in chunk della dimensione della spirale (Overworld o Nether). */
	public static final int DEFAULT_NAV_SPIRAL_GAP = 12;
	public static final int MIN_NAV_GAP = 1;
	public static final int MAX_NAV_GAP = 64;
	/** Giri di default della schermata della spirale (WP-17). */
	public static final int DEFAULT_NAV_SPIRAL_TURNS = 5;
	public static final int MIN_NAV_SPIRAL_TURNS = 1;
	public static final int MAX_NAV_SPIRAL_TURNS = 100;
	/** Minuti di navigazione attiva da cui la fine della coda disconnette (WP-124). */
	public static final int DEFAULT_NAV_QUEUE_END_DISCONNECT_MINUTES = 15;
	public static final int MIN_NAV_QUEUE_END_DISCONNECT_MINUTES = 1;
	public static final int MAX_NAV_QUEUE_END_DISCONNECT_MINUTES = 1440;
	/** Stati del Nether che contano come trail (WP-19). */
	public static final List<CellState> DEFAULT_NAV_TRAIL_STATES = List.of(CellState.OLD, CellState.OLD_GEN);
	public static final int DEFAULT_NAV_TRAIL_EDGE_EXCLUSION = 1;
	public static final int MIN_NAV_TRAIL_EDGE_EXCLUSION = 0;
	public static final int MAX_NAV_TRAIL_EDGE_EXCLUSION = 16;
	public static final int DEFAULT_NAV_TRAIL_FILL_RADIUS = TrailGapFiller.DEFAULT_RADIUS;
	public static final int MIN_NAV_TRAIL_FILL_RADIUS = TrailGapFiller.MIN_RADIUS;
	public static final int MAX_NAV_TRAIL_FILL_RADIUS = TrailGapFiller.MAX_RADIUS;
	/** Il motore dell'elytra del Nether (WP-83): il pilota della mod. */
	public static final ElytraEngine DEFAULT_NAV_ELYTRA_ENGINE = ElytraEngine.TEOE;
	/**
	 * Il navigatore del trail follower (WP-47); dal WP-106 Skeleton (prima Predictive): una config che ha già un valore
	 * lo tiene.
	 */
	public static final FollowNavigatorType DEFAULT_NAV_FOLLOW_NAVIGATOR = FollowNavigatorType.SKELETON;
	/** Dal WP-63 le due code insieme; una config che ha già un valore lo tiene ({@link #CONFIG_VERSION} non cambia). */
	public static final GoalSelector.TrailType DEFAULT_NAV_FOLLOW_TRAIL = GoalSelector.TrailType.BOTH;
	/** Voci per stato e dimensione del registro cronologico dei chunk (WP-47, {@code cache-size} del prototipo). */
	public static final int DEFAULT_NAV_FOLLOW_LOG_SIZE = 8192;
	public static final int MIN_NAV_FOLLOW_LOG_SIZE = 1024;
	public static final int MAX_NAV_FOLLOW_LOG_SIZE = 65536;
	public static final int DEFAULT_NAV_FOLLOW_PREDICT_DISTANCE = 300;
	public static final int MIN_NAV_FOLLOW_PREDICT_DISTANCE = 32;
	public static final int MAX_NAV_FOLLOW_PREDICT_DISTANCE = 2000;
	public static final int DEFAULT_NAV_FOLLOW_DIRECTION_WINDOW = 256;
	public static final int MIN_NAV_FOLLOW_DIRECTION_WINDOW = 16;
	public static final int MAX_NAV_FOLLOW_DIRECTION_WINDOW = 2048;
	/** Peso del salto tra candidati nella media di Predictive (0,5 = il punto medio del prototipo). */
	public static final double DEFAULT_NAV_FOLLOW_HOP_WEIGHT = 0.5;
	public static final double DEFAULT_NAV_FOLLOW_RECENCY_WEIGHT = 1.0;
	public static final double DEFAULT_NAV_FOLLOW_DIRECTION_WEIGHT = 1.5;
	public static final double DEFAULT_NAV_FOLLOW_AVOID_WEIGHT = 0.5;
	/** Il massimo dei pesi di recenza e direzione (gli slider del prototipo). */
	public static final double MAX_NAV_FOLLOW_WEIGHT = 5.0;
	/** Il massimo della penalità vicino ai NEW. */
	public static final double MAX_NAV_FOLLOW_AVOID_WEIGHT = 2.0;
	/**
	 * Skeleton (WP-90): blocchi oltre la distanza minima del goal (la vista e il raggio d'arrivo). Il default è il
	 * margine del WP-89 (~550 blocchi con il raggio 250); il minimo sta sopra i 30 blocchi sotto cui Skeleton rinnova
	 * il goal, altrimenti un goal appena emesso sarebbe già vicino.
	 */
	public static final int DEFAULT_NAV_FOLLOW_SKELETON_GOAL_MARGIN = 290;
	public static final int MIN_NAV_FOLLOW_SKELETON_GOAL_MARGIN = 50;
	public static final int MAX_NAV_FOLLOW_SKELETON_GOAL_MARGIN = 1000;

	public static final int MIN_ELYTRA_MINIMUM_DURABILITY = 1;
	public static final int MAX_ELYTRA_MINIMUM_DURABILITY = 100;
	public static final int MIN_ELYTRA_MIN_FIREWORKS = 0;
	public static final int MAX_ELYTRA_MIN_FIREWORKS = 64;
	/** WP-117: porta TCP della condivisione tra istanze; in LAN si usa anche la UDP successiva. */
	public static final int DEFAULT_LINK_PORT = LinkClient.DEFAULT_PORT;
	public static final int MIN_LINK_PORT = LinkClient.MIN_PORT;
	public static final int MAX_LINK_PORT = LinkClient.MAX_PORT;

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
	private static TeoeMapConfig instance;

	// ------------------------------------------------------------------ campi serializzati

	int configVersion = CONFIG_VERSION;
	/** id della dimensione → stato → {@code "#AARRGGBB"}. */
	Map<String, Map<CellState, String>> colors = defaultColors();
	/** Alpha del riempimento del Nether nell'overlay, 0..1. */
	public float overlayNetherAlpha = DEFAULT_OVERLAY_NETHER_ALPHA;
	/** Lato delle tracce dell'Overworld nell'overlay rispetto alla cella, {@value #MIN_OVERLAY_INSET}..1. */
	public float overlayInset = DEFAULT_OVERLAY_INSET;
	/** Opacità del pannello scuro sotto la mappa, 0..1. */
	public float backgroundOpacity = DEFAULT_BACKGROUND_OPACITY;
	public boolean showGrid = true;
	/**
	 * <i>Mostra le highway</i> (WP-94): le linee di {@code config/teoe_map_highways.json} sulla mappa e nella minimappa.
	 * Letto a ogni uso.
	 */
	public boolean showHighways = true;
	/**
	 * WP-94: colore delle highway, {@code "#AARRGGBB"} (l'alpha è la trasparenza), per quelle senza un {@code color}
	 * nel file; non valido → default. Letto a ogni uso ({@link #highwayArgb()}).
	 */
	public String highwayColor = formatColor(DEFAULT_HIGHWAY_COLOR);
	// WP-97: tolto showDrawings (Mostra i disegni, WP-95), le forme si vedono sempre; il campo rimasto in una config
	// salvata si ignora e sparisce al salvataggio, come le altre opzioni tolte.
	/**
	 * WP-95: colore di default delle linee (segmenti e rette nuovi), {@code "#AARRGGBB"}; non valido → default.
	 */
	public String drawingLineColor = formatColor(DEFAULT_DRAWING_LINE_COLOR);
	/**
	 * WP-95: spessore di default delle linee nuove in pixel della GUI,
	 * {@value #MIN_DRAWING_LINE_WIDTH}..{@value #MAX_DRAWING_LINE_WIDTH}.
	 */
	public int drawingLineWidth = DEFAULT_DRAWING_LINE_WIDTH;
	/**
	 * WP-95: riempimento di default delle forme nuove (rettangoli e cerchi), {@code "#AARRGGBB"}; non valido → default.
	 */
	public String drawingFillColor = formatColor(DEFAULT_DRAWING_FILL_COLOR);
	/**
	 * <i>Nascondi coordinate</i> (WP-50): i testi della mappa mostrano {@code ???} al posto delle coordinate di blocchi
	 * e chunk. Letto a ogni uso.
	 */
	public boolean hideCoords = false;
	/**
	 * <i>Mostra i pin</i> (WP-79): spento, i pin non si disegnano né si colpiscono (mappa e minimappa); i comandi per
	 * aggiungerli restano. Letto a ogni uso.
	 */
	public boolean showPins = true;
	/**
	 * WP-130: screenshot col massimo dettaglio (1 pixel per blocco con chunk mappati nell'area, altrimenti 1 per chunk);
	 * spento, col dettaglio dello zoom attuale della mappa. Letto all'avvio di ogni screenshot.
	 */
	public boolean screenshotMaxQuality = true;
	/** WP-81: negli screenshot i checkpoint dell'area (rombi senza nome). Letto all'avvio di ogni screenshot. */
	public boolean screenshotCheckpoints = true;
	/** WP-81: negli screenshot i pin dell'area (anche delle mod). Letto all'avvio di ogni screenshot. */
	public boolean screenshotPins = true;
	/** Minimappa nell'HUD (WP-14). */
	public boolean minimapEnabled = true;
	/** Una delle 6 posizioni; un valore sconosciuto nel JSON torna al default. */
	public MinimapPosition minimapPosition = DEFAULT_MINIMAP_POSITION;
	/** Lato in pixel della GUI, {@value #MIN_MINIMAP_SIZE}..{@value #MAX_MINIMAP_SIZE}. */
	public int minimapSize = DEFAULT_MINIMAP_SIZE;
	/**
	 * Raggio di arrivo dell'elytra nel Nether, {@value #MIN_NAV_REACH_RADIUS}..{@value #MAX_NAV_REACH_RADIUS} blocchi.
	 * Nome storico (dei tempi di Baritone), tenuto per la compatibilità della config (WP-35).
	 */
	public int navBaritoneReachRadius = DEFAULT_NAV_BARITONE_REACH_RADIUS;
	/**
	 * Raggio di arrivo in modalità LOOK (goal in Overworld e nell'End), {@value #MIN_NAV_REACH_RADIUS}..
	 * {@value #MAX_NAV_REACH_RADIUS} blocchi.
	 */
	public int navLookReachRadius = DEFAULT_NAV_LOOK_REACH_RADIUS;
	/** Distanza tra le righe delle scansioni, {@value #MIN_NAV_GAP}..{@value #MAX_NAV_GAP} chunk. */
	public int navRowGap = DEFAULT_NAV_ROW_GAP;
	/** Lato della spirale, {@value #MIN_NAV_GAP}..{@value #MAX_NAV_GAP} chunk della sua dimensione (OW o Nether). */
	public int navSpiralGap = DEFAULT_NAV_SPIRAL_GAP;
	/** Giri di default della spirale, {@value #MIN_NAV_SPIRAL_TURNS}..{@value #MAX_NAV_SPIRAL_TURNS}. */
	public int navSpiralTurns = DEFAULT_NAV_SPIRAL_TURNS;
	/**
	 * WP-124: raggiunto l'ultimo goal della coda con la navigazione attiva da almeno questi minuti si esce dal mondo come
	 * con un <i>Finisci qui</i>, {@value #MIN_NAV_QUEUE_END_DISCONNECT_MINUTES}..
	 * {@value #MAX_NAV_QUEUE_END_DISCONNECT_MINUTES}. Letto a ogni fine della coda; nessun valore lo spegne.
	 */
	public int navQueueEndDisconnectMinutes = DEFAULT_NAV_QUEUE_END_DISCONNECT_MINUTES;
	/** Sottoinsieme non vuoto di {@link #STATES}: gli stati dei chunk del Nether seguiti come trail. */
	public List<CellState> navTrailStates = new ArrayList<>(DEFAULT_NAV_TRAIL_STATES);
	/**
	 * I chunk delle trail del Nether entro questa distanza (4 vicini, in passi) da un chunk {@code NEW} non si percorrono,
	 * {@value #MIN_NAV_TRAIL_EDGE_EXCLUSION}..{@value #MAX_NAV_TRAIL_EDGE_EXCLUSION} chunk del Nether; 0 = nessuna
	 * esclusione.
	 */
	public int navTrailEdgeExclusion = DEFAULT_NAV_TRAIL_EDGE_EXCLUSION;
	/**
	 * Riempimento dei buchi delle trail del Nether (WP-27): prima dell'esclusione del bordo i chunk mai visti dentro la
	 * zona esplorata diventano OLD o NEW <i>presunti</i> (mai salvati), con il limite d'area di
	 * {@code TrailGapFiller.MAX_FILL_CELLS}; {@code false} = come prima del WP-27.
	 */
	public boolean navTrailFill = true;
	/**
	 * Il raggio in chunk del Nether della chiusura del riempimento dei buchi (WP-57; {@code r} dello script, prima una
	 * costante): canali mai visti larghi meno di ~2r dentro la zona esplorata si riempiono.
	 * {@value #MIN_NAV_TRAIL_FILL_RADIUS}..{@value #MAX_NAV_TRAIL_FILL_RADIUS}; più grande = più lento.
	 */
	public int navTrailFillRadius = DEFAULT_NAV_TRAIL_FILL_RADIUS;
	/**
	 * Il percorso delle trail del Nether salta le zone già caricate in Overworld (WP-66, {@code TrailLoadedFilter}), con
	 * un raggio di metà {@link #navRowGap}; {@code false} = come prima del WP-66.
	 */
	public boolean navTrailSkipLoaded = false;
	/** Il navigatore del trail follower (WP-47); un valore sconosciuto nel JSON torna al default. */
	public FollowNavigatorType navFollowNavigator = DEFAULT_NAV_FOLLOW_NAVIGATOR;
	/** Il tipo di trail seguito: {@code OLD} (con {@code SOFT_OLD}) o {@code OLD_GEN}; l'altro si evita. */
	public GoalSelector.TrailType navFollowTrail = DEFAULT_NAV_FOLLOW_TRAIL;
	/**
	 * Voci per stato del registro cronologico di ogni dimensione, {@value #MIN_NAV_FOLLOW_LOG_SIZE}..
	 * {@value #MAX_NAV_FOLLOW_LOG_SIZE}; vale al prossimo JOIN.
	 */
	public int navFollowLogSize = DEFAULT_NAV_FOLLOW_LOG_SIZE;
	/** Quanto oltre la frontiera Predictive mette il goal, in blocchi della dimensione. */
	public int navFollowPredictDistance = DEFAULT_NAV_FOLLOW_PREDICT_DISTANCE;
	/**
	 * Predictive: peso della direzione del salto tra candidati nella media con la direzione della trail, 0..1 (0 = solo
	 * la direzione della trail, 1 = solo il salto).
	 */
	public double navFollowHopWeight = DEFAULT_NAV_FOLLOW_HOP_WEIGHT;
	/** Gli ultimi chunk della trail usati per la direzione; è anche il warm-up. */
	public int navFollowDirectionWindow = DEFAULT_NAV_FOLLOW_DIRECTION_WINDOW;
	/** Peso dei chunk di frontiera arrivati da poco, 0..{@value #MAX_NAV_FOLLOW_WEIGHT}. */
	public double navFollowRecencyWeight = DEFAULT_NAV_FOLLOW_RECENCY_WEIGHT;
	/** Peso dell'allineamento con la direzione della trail, 0..{@value #MAX_NAV_FOLLOW_WEIGHT}. */
	public double navFollowDirectionWeight = DEFAULT_NAV_FOLLOW_DIRECTION_WEIGHT;
	/** Penalità dei candidati vicini ai NEW e all'altro tipo di old, 0..{@value #MAX_NAV_FOLLOW_AVOID_WEIGHT}. */
	public double navFollowAvoidWeight = DEFAULT_NAV_FOLLOW_AVOID_WEIGHT;
	/**
	 * Skeleton (WP-90): blocchi oltre la render distance e il raggio d'arrivo a cui va il goal,
	 * {@value #MIN_NAV_FOLLOW_SKELETON_GOAL_MARGIN}..{@value #MAX_NAV_FOLLOW_SKELETON_GOAL_MARGIN}.
	 */
	public int navFollowSkeletonGoalMargin = DEFAULT_NAV_FOLLOW_SKELETON_GOAL_MARGIN;
	/**
	 * Chi vola le azioni del Nether (WP-83): il pilota della mod ({@code TEOE}) o, se è installato, Baritone
	 * ({@code BARITONE}; senza Baritone vola la mod). Nome storico del campo tolto nel WP-35: una config di allora con
	 * {@code "BARITONE"} lo riprende; un valore sconosciuto nel JSON torna al default. Letto quando un driver elytra parte.
	 */
	public ElytraEngine navElytraEngine = DEFAULT_NAV_ELYTRA_ENGINE;
	/**
	 * Il pathfinder elytra della mod (WP-32) prevede il terreno dei chunk del Nether non caricati col generatore di
	 * prima della 1.16 e {@link #elytraNetherSeed}; {@code false}: le zone non caricate contano come aria.
	 */
	public boolean elytraPredictTerrain = true;
	/** Seme del Nether per la previsione del terreno (WP-32); il default è quello di Baritone (2b2t). */
	public long elytraNetherSeed = ElytraSettings.DEFAULT_NETHER_SEED;
	/** Cambia in volo l'elytra consumata con una dell'inventario (WP-33, {@code elytraAutoSwap}). */
	public boolean elytraAutoSwap = FlightSettings.DEFAULT_AUTO_SWAP;
	/**
	 * WP-59: con i setback del server continui il pilota toglie l'elytra, la rimette dopo un secondo e riparte
	 * ({@code SetbackRecovery}); spento il pilota ignora i setback come nel WP-39.
	 */
	public boolean elytraSetbackRecovery = FlightSettings.DEFAULT_SETBACK_RECOVERY;
	/**
	 * Durabilità sotto cui l'elytra è da cambiare (WP-33),
	 * {@value #MIN_ELYTRA_MINIMUM_DURABILITY}..{@value #MAX_ELYTRA_MINIMUM_DURABILITY}.
	 */
	public int elytraMinimumDurability = FlightSettings.DEFAULT_MINIMUM_DURABILITY;
	/** Atterraggio d'emergenza con pochi fuochi o l'elytra quasi rotta senza ricambio (WP-33). */
	public boolean elytraAllowEmergencyLand = FlightSettings.DEFAULT_ALLOW_EMERGENCY_LAND;
	/**
	 * Con fuochi fino a questo numero si atterra (WP-33),
	 * {@value #MIN_ELYTRA_MIN_FIREWORKS}..{@value #MAX_ELYTRA_MIN_FIREWORKS}.
	 */
	public int elytraMinFireworksBeforeLanding = FlightSettings.DEFAULT_MIN_FIREWORKS_BEFORE_LANDING;
	/** Usa i fuochi solo sotto la quota del percorso (WP-33, {@code elytraConserveFireworks}). */
	public boolean elytraConserveFireworks = FlightSettings.DEFAULT_CONSERVE_FIREWORKS;
	/** Decollo automatico da terra: salto, apertura all'apice, razzo verso una direzione libera (WP-34). */
	public boolean elytraAutoTakeoff = FlightSettings.DEFAULT_AUTO_TAKEOFF;
	/** Disegna nel mondo il tratto vicino del percorso, il punto mirato e l'anteprima (WP-36). */
	public boolean elytraRenderPath = FlightSettings.DEFAULT_RENDER_PATH;
	/** Disegna nel mondo la traiettoria simulata (WP-36, {@code elytraRenderSimulation}). */
	public boolean elytraRenderSimulation = FlightSettings.DEFAULT_RENDER_SIMULATION;
	/** Disegna nel mondo i raggi degli ostacoli, per il debug (WP-36, {@code elytraRenderRaytraces}). */
	public boolean elytraRenderRaytraces = FlightSettings.DEFAULT_RENDER_RAYTRACES;
	/**
	 * Come vola il pilota (WP-37): {@code LEGIT} (Baritone, fuochi), {@code VANILLA} (velocità impostata, niente
	 * fuochi) o {@code PACKET} (WP-41: come {@code VANILLA}, elytra aperta e chiusa a ogni tick, non si consuma); un
	 * valore sconosciuto nel JSON torna al default (WP-54: anche {@code METEOR_PACKET}, modalità tolta).
	 */
	public FlightMode elytraFlightMode = FlightSettings.DEFAULT_FLIGHT_MODE;
	/**
	 * Velocità delle modalità {@code VANILLA} (WP-37) e {@code PACKET} (WP-41), {@value FlightSettings#MIN_FLIGHT_SPEED}..
	 * {@value FlightSettings#MAX_FLIGHT_SPEED} blocchi/s.
	 */
	public int elytraFlightSpeed = FlightSettings.DEFAULT_FLIGHT_SPEED;
	/**
	 * Con la velocità impostata ({@code VANILLA}, {@code PACKET}) il pilota non mira dentro i
	 * chunk a meno di questa distanza da un chunk non caricato (WP-37),
	 * 0..{@value FlightSettings#MAX_UNLOADED_CHUNK_MARGIN} chunk; 0 = solo i chunk non caricati.
	 */
	public int elytraUnloadedChunkMargin = FlightSettings.DEFAULT_UNLOADED_CHUNK_MARGIN;
	/**
	 * WP-117: condivisione della mappa tra istanze di tEoE (stesso PC o LAN, guida §7.1). Vale al salvataggio della
	 * config: la condivisione si ferma e riparte con i valori nuovi.
	 */
	public boolean linkEnabled = false;
	/**
	 * WP-117: token della condivisione, uguale su tutte le istanze; almeno {@value LinkClient#MIN_TOKEN_LENGTH}
	 * caratteri, altrimenti la condivisione resta ferma. Senza spazi all'inizio e alla fine, al più
	 * {@value LinkClient#MAX_TOKEN_LENGTH} caratteri. In chiaro nel file (mai nel log).
	 */
	public String linkToken = "";
	/** WP-117: {@code false} = solo questo PC (hub su {@code 127.0.0.1}), {@code true} = aperta in LAN. */
	public boolean linkLan = false;
	/** WP-117: porta TCP, {@value #MIN_LINK_PORT}..{@value #MAX_LINK_PORT} (in LAN anche la UDP {@code porta + 1}). */
	public int linkPort = DEFAULT_LINK_PORT;
	/**
	 * WP-118: mostra sulla mappa e sulla minimappa le frecce degli altri giocatori della stanza della condivisione. Non
	 * ferma l'invio della propria posizione; vale subito, senza riavviare la condivisione.
	 */
	public boolean showLinkedPlayers = true;

	// ------------------------------------------------------------------ istanza globale

	/** La config attuale; alla prima chiamata la legge da {@code config/teoe_map.json} (e la crea se manca). */
	public static synchronized TeoeMapConfig get() {
		if (instance == null) {
			instance = loadOrCreate(path());
		}
		return instance;
	}

	/**
	 * Normalizza la config attuale, la scrive su disco e avvisa i listener (main thread). La scrittura del file avviene
	 * sul thread di IO se c'è.
	 */
	public static void save() {
		TeoeMapConfig c = get();
		c.sanitize();
		byte[] json = c.toJson().getBytes(StandardCharsets.UTF_8);
		Path p = path();
		IoExecutor io = SessionManager.io();
		if (io != null) {
			io.run(() -> AtomicFiles.write(p, json)).exceptionally(e -> {
				TeoeMapClient.LOGGER.error("Impossibile salvare {}", p, e);
				return null;
			});
		} else {
			try {
				AtomicFiles.write(p, json);
			} catch (IOException e) {
				TeoeMapClient.LOGGER.error("Impossibile salvare {}", p, e);
			}
		}
		for (Runnable l : LISTENERS) {
			try {
				l.run();
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.error("Errore in un listener della config", e);
			}
		}
	}

	/** {@code onChange} viene chiamato sul main thread dopo ogni {@link #save()}. */
	public static void addListener(Runnable onChange) {
		LISTENERS.add(onChange);
	}

	private static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
	}

	// ------------------------------------------------------------------ lettura e scrittura (senza Minecraft)

	/**
	 * Legge la config da {@code file}. Non lancia mai: se il file manca restituisce i default; se è malformato logga un
	 * warning, lo rinomina in {@code *.corrupt} e restituisce i default.
	 */
	public static TeoeMapConfig load(Path file) {
		String json;
		try {
			json = Files.readString(file, StandardCharsets.UTF_8);
		} catch (NoSuchFileException e) {
			return new TeoeMapConfig();
		} catch (IOException e) {
			TeoeMapClient.LOGGER.warn("Impossibile leggere {}: uso i default", file, e);
			return new TeoeMapConfig();
		}
		try {
			TeoeMapConfig c = fromJson(json);
			if (c == null) {
				throw new JsonParseException("file vuoto");
			}
			c.sanitize();
			return c;
		} catch (RuntimeException e) {
			Path corrupt = file.resolveSibling(file.getFileName() + ".corrupt");
			TeoeMapClient.LOGGER.warn("{} malformato ({}): uso i default, il file è stato rinominato in {}", file,
					e.getMessage(), corrupt.getFileName());
			try {
				Files.move(file, corrupt, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveError) {
				TeoeMapClient.LOGGER.warn("Impossibile rinominare {}", file, moveError);
			}
			return new TeoeMapConfig();
		}
	}

	/** Come {@link #load}, poi scrive il file se mancava o era malformato (così contiene sempre una config valida). */
	public static TeoeMapConfig loadOrCreate(Path file) {
		TeoeMapConfig c = load(file);
		if (!Files.exists(file)) {
			try {
				c.write(file);
			} catch (IOException e) {
				TeoeMapClient.LOGGER.warn("Impossibile creare {}", file, e);
			}
		}
		return c;
	}

	/** Scrittura atomica (normalizza prima i valori). */
	public void write(Path file) throws IOException {
		sanitize();
		AtomicFiles.write(file, toJson().getBytes(StandardCharsets.UTF_8));
	}

	public String toJson() {
		return GSON.toJson(this);
	}

	static TeoeMapConfig fromJson(String json) {
		return GSON.fromJson(json, TeoeMapConfig.class);
	}

	// ------------------------------------------------------------------ valori derivati

	/** Colore ARGB di uno stato in una dimensione (le dimensioni senza voce usano l'Overworld). */
	public int color(DimKey dim, CellState s) {
		Map<CellState, String> m = colors.get(dim.id());
		Integer argb = m == null ? null : parseColor(m.get(s));
		if (argb == null && !dim.equals(DimKey.OVERWORLD)) {
			return color(DimKey.OVERWORLD, s);
		}
		return argb != null ? argb : defaultColor(s);
	}

	public void setColor(DimKey dim, CellState s, int argb) {
		colors.computeIfAbsent(dim.id(), d -> new EnumMap<>(CellState.class)).put(s, formatColor(argb));
	}

	/**
	 * La palette per la cache delle texture: base = Overworld, colori propri per le altre dimensioni nel file; priorità
	 * fissa {@link ColorPalette#DEFAULT_PRIORITY} (WP-45: non è più un'opzione).
	 */
	public ColorPalette palette() {
		ColorPalette.Builder b = ColorPalette.builder();
		for (CellState s : STATES) {
			b.color(s, color(DimKey.OVERWORLD, s));
		}
		for (String id : colors.keySet()) {
			DimKey dim = new DimKey(id);
			if (!dim.equals(DimKey.OVERWORLD)) {
				for (CellState s : STATES) {
					b.color(dim, s, color(dim, s));
				}
			}
		}
		return b.priority(ColorPalette.DEFAULT_PRIORITY).build();
	}

	/** Stringa canonica dei colori: se non cambia, la palette è la stessa (la priorità è fissa). */
	public String paletteSignature() {
		Map<String, Map<CellState, Integer>> all = new TreeMap<>();
		for (String id : colors.keySet()) {
			Map<CellState, Integer> m = new EnumMap<>(CellState.class);
			for (CellState s : STATES) {
				m.put(s, color(new DimKey(id), s));
			}
			all.put(id, m);
		}
		return all.toString();
	}

	/** Colore ARGB del pannello sotto la mappa. */
	public int backgroundArgb() {
		return (Math.round(backgroundOpacity * 255) << 24) | BACKGROUND_RGB;
	}

	/** Copia profonda (per i test e per confrontare). */
	public TeoeMapConfig copy() {
		return fromJson(toJson());
	}

	// ------------------------------------------------------------------ normalizzazione

	/** Riporta ogni valore nell'intervallo valido; i valori mancanti o illeggibili prendono il default. */
	void sanitize() {
		configVersion = CONFIG_VERSION;
		Map<String, Map<CellState, String>> clean = new LinkedHashMap<>(defaultColors());
		if (colors != null) {
			colors.forEach((id, m) -> {
				if (id == null || id.isBlank() || m == null) {
					return;
				}
				Map<CellState, String> target = clean.computeIfAbsent(id, d -> new EnumMap<>(CellState.class));
				m.forEach((s, value) -> {
					Integer argb = parseColor(value);
					if (s != null && s != CellState.EMPTY && argb != null) {
						target.put(s, formatColor(argb));
					}
				});
			});
		}
		colors = clean;
		overlayNetherAlpha = clamp(overlayNetherAlpha, 0, 1, DEFAULT_OVERLAY_NETHER_ALPHA);
		overlayInset = clamp(overlayInset, MIN_OVERLAY_INSET, 1, DEFAULT_OVERLAY_INSET);
		backgroundOpacity = clamp(backgroundOpacity, 0, 1, DEFAULT_BACKGROUND_OPACITY);
		highwayColor = formatColor(highwayArgb());
		drawingLineColor = formatColor(drawingLineArgb());
		drawingFillColor = formatColor(drawingFillArgb());
		drawingLineWidth = Math.clamp(drawingLineWidth, MIN_DRAWING_LINE_WIDTH, MAX_DRAWING_LINE_WIDTH);
		if (minimapPosition == null) {
			minimapPosition = DEFAULT_MINIMAP_POSITION;
		}
		minimapSize = Math.clamp(minimapSize, MIN_MINIMAP_SIZE, MAX_MINIMAP_SIZE);
		navBaritoneReachRadius = Math.clamp(navBaritoneReachRadius, MIN_NAV_REACH_RADIUS, MAX_NAV_REACH_RADIUS);
		navLookReachRadius = Math.clamp(navLookReachRadius, MIN_NAV_REACH_RADIUS, MAX_NAV_REACH_RADIUS);
		navRowGap = Math.clamp(navRowGap, MIN_NAV_GAP, MAX_NAV_GAP);
		navSpiralGap = Math.clamp(navSpiralGap, MIN_NAV_GAP, MAX_NAV_GAP);
		navSpiralTurns = Math.clamp(navSpiralTurns, MIN_NAV_SPIRAL_TURNS, MAX_NAV_SPIRAL_TURNS);
		navQueueEndDisconnectMinutes = Math.clamp(navQueueEndDisconnectMinutes, MIN_NAV_QUEUE_END_DISCONNECT_MINUTES,
				MAX_NAV_QUEUE_END_DISCONNECT_MINUTES);
		navTrailStates = normalizeTrailStates(navTrailStates);
		navTrailEdgeExclusion = Math.clamp(navTrailEdgeExclusion, MIN_NAV_TRAIL_EDGE_EXCLUSION,
				MAX_NAV_TRAIL_EDGE_EXCLUSION);
		navTrailFillRadius = Math.clamp(navTrailFillRadius, MIN_NAV_TRAIL_FILL_RADIUS, MAX_NAV_TRAIL_FILL_RADIUS);
		if (navFollowNavigator == null) {
			navFollowNavigator = DEFAULT_NAV_FOLLOW_NAVIGATOR;
		}
		if (navFollowTrail == null) {
			navFollowTrail = DEFAULT_NAV_FOLLOW_TRAIL;
		}
		navFollowLogSize = Math.clamp(navFollowLogSize, MIN_NAV_FOLLOW_LOG_SIZE, MAX_NAV_FOLLOW_LOG_SIZE);
		navFollowPredictDistance = Math.clamp(navFollowPredictDistance, MIN_NAV_FOLLOW_PREDICT_DISTANCE,
				MAX_NAV_FOLLOW_PREDICT_DISTANCE);
		navFollowDirectionWindow = Math.clamp(navFollowDirectionWindow, MIN_NAV_FOLLOW_DIRECTION_WINDOW,
				MAX_NAV_FOLLOW_DIRECTION_WINDOW);
		navFollowHopWeight = clamp(navFollowHopWeight, 0, 1, DEFAULT_NAV_FOLLOW_HOP_WEIGHT);
		navFollowRecencyWeight = clamp(navFollowRecencyWeight, 0, MAX_NAV_FOLLOW_WEIGHT,
				DEFAULT_NAV_FOLLOW_RECENCY_WEIGHT);
		navFollowDirectionWeight = clamp(navFollowDirectionWeight, 0, MAX_NAV_FOLLOW_WEIGHT,
				DEFAULT_NAV_FOLLOW_DIRECTION_WEIGHT);
		navFollowAvoidWeight = clamp(navFollowAvoidWeight, 0, MAX_NAV_FOLLOW_AVOID_WEIGHT,
				DEFAULT_NAV_FOLLOW_AVOID_WEIGHT);
		navFollowSkeletonGoalMargin = Math.clamp(navFollowSkeletonGoalMargin, MIN_NAV_FOLLOW_SKELETON_GOAL_MARGIN,
				MAX_NAV_FOLLOW_SKELETON_GOAL_MARGIN);
		elytraMinimumDurability = Math.clamp(elytraMinimumDurability, MIN_ELYTRA_MINIMUM_DURABILITY,
				MAX_ELYTRA_MINIMUM_DURABILITY);
		elytraMinFireworksBeforeLanding = Math.clamp(elytraMinFireworksBeforeLanding, MIN_ELYTRA_MIN_FIREWORKS,
				MAX_ELYTRA_MIN_FIREWORKS);
		if (navElytraEngine == null) {
			navElytraEngine = DEFAULT_NAV_ELYTRA_ENGINE;
		}
		if (elytraFlightMode == null) {
			elytraFlightMode = FlightSettings.DEFAULT_FLIGHT_MODE;
		}
		elytraFlightSpeed = Math.clamp(elytraFlightSpeed, FlightSettings.MIN_FLIGHT_SPEED, FlightSettings.MAX_FLIGHT_SPEED);
		elytraUnloadedChunkMargin = Math.clamp(elytraUnloadedChunkMargin, 0, FlightSettings.MAX_UNLOADED_CHUNK_MARGIN);
		linkToken = LinkClient.normalizeToken(linkToken);
		linkPort = Math.clamp(linkPort, MIN_LINK_PORT, MAX_LINK_PORT);
	}

	/**
	 * Gli stati nell'ordine di {@link #STATES}, senza duplicati, {@code EMPTY} e voci illeggibili; se non ne resta
	 * nessuno, il default ({@link #DEFAULT_NAV_TRAIL_STATES}).
	 */
	static List<CellState> normalizeTrailStates(List<CellState> states) {
		List<CellState> out = new ArrayList<>(STATES.size());
		if (states != null) {
			for (CellState s : STATES) {
				if (states.contains(s)) {
					out.add(s);
				}
			}
		}
		return out.isEmpty() ? new ArrayList<>(DEFAULT_NAV_TRAIL_STATES) : out;
	}

	private static float clamp(float v, float min, float max, float fallback) {
		return Float.isFinite(v) ? Math.clamp(v, min, max) : fallback;
	}

	private static double clamp(double v, double min, double max, double fallback) {
		return Double.isFinite(v) ? Math.clamp(v, min, max) : fallback;
	}

	private static Map<String, Map<CellState, String>> defaultColors() {
		Map<String, Map<CellState, String>> m = new LinkedHashMap<>();
		for (DimKey dim : KNOWN_DIMS) {
			Map<CellState, String> c = new EnumMap<>(CellState.class);
			for (CellState s : STATES) {
				c.put(s, formatColor(defaultColor(s)));
			}
			m.put(dim.id(), c);
		}
		return m;
	}

	public static int defaultColor(CellState s) {
		return switch (s) {
			case NEW -> ColorPalette.DEFAULT_NEW;
			case OLD -> ColorPalette.DEFAULT_OLD;
			case OLD_GEN -> ColorPalette.DEFAULT_OLD_GEN;
			case SOFT_OLD -> ColorPalette.DEFAULT_SOFT_OLD;
			case EMPTY -> 0;
		};
	}

	/** {@code "#AARRGGBB"} (anche {@code "#RRGGBB"}, opaco) → ARGB; {@code null} se non è un colore. */
	public static Integer parseColor(String s) {
		if (s == null) {
			return null;
		}
		String hex = s.trim();
		if (hex.startsWith("#")) {
			hex = hex.substring(1);
		}
		if (hex.length() != 6 && hex.length() != 8) {
			return null;
		}
		try {
			long v = Long.parseLong(hex, 16);
			return hex.length() == 6 ? (int) (0xFF000000L | v) : (int) v;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** Il colore delle highway (WP-94) in ARGB; {@link #DEFAULT_HIGHWAY_COLOR} se {@code highwayColor} non è valido. */
	public int highwayArgb() {
		Integer argb = parseColor(highwayColor);
		return argb == null ? DEFAULT_HIGHWAY_COLOR : argb;
	}

	/** Il colore delle linee nuove (WP-95) in ARGB; il default se {@code drawingLineColor} non è valido. */
	public int drawingLineArgb() {
		Integer argb = parseColor(drawingLineColor);
		return argb == null ? DEFAULT_DRAWING_LINE_COLOR : argb;
	}

	/** Il riempimento delle forme nuove (WP-95) in ARGB; il default se {@code drawingFillColor} non è valido. */
	public int drawingFillArgb() {
		Integer argb = parseColor(drawingFillColor);
		return argb == null ? DEFAULT_DRAWING_FILL_COLOR : argb;
	}

	/** ARGB → {@code "#AARRGGBB"}. */
	public static String formatColor(int argb) {
		return String.format(Locale.ROOT, "#%08X", argb);
	}
}

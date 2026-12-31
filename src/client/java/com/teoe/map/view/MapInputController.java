package com.teoe.map.view;

import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.draw.Drawing;
import com.teoe.map.draw.DrawingKind;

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
 * {@link #setConfigButtonHandler} (la schermata di config) e non inizia pan né selezione, anche con {@code Shift}. Lo stesso {@link MapStatsButton}
 * (WP-157) con {@link #setStatsButtonHandler} (la schermata delle statistiche).
 * <p>
 * <b>Inerzia (WP-70, {@link PanInertia}):</b> lasciato il trascinamento la mappa continua a scivolare e rallenta. Un
 * tasto qualsiasi premuto, il blocco della camera e {@link #reset()} fermano la scivolata; la rotellina no.
 * <p>
 * <b>Zoom fluido (WP-100, {@link ZoomGlide}):</b> uno scatto della rotellina sposta lo zoom bersaglio di
 * {@link #ZOOM_STEP} (partendo dal bersaglio se lo zoom sta ancora andando, quindi N scatti danno sempre
 * {@code ZOOM_STEP^N}) e {@link #onFrame} porta lo zoom fin lì in un paio di decimi di secondo, tenendo fermo il punto
 * dell'ultimo scatto (il cursore, o il centro del viewport finché la camera segue il giocatore). Pan, scivolata e
 * scorrimento al bordo continuano durante lo zoom. {@link #reset()} completa lo zoom sulla camera su cui stava andando.
 * <p>
 * <b>Selezione grande (WP-78):</b> il primo angolo della selezione si salva nello spazio della vista (chunk), non in
 * pixel: durante uno {@code Shift} + trascinamento si può zoomare con la rotellina (sempre sul cursore, anche col
 * lucchetto: la camera è libera finché dura la selezione) e, con il cursore vicino a un bordo del viewport, la mappa
 * scorre ({@link EdgePan}); il primo angolo resta sul suo chunk e l'area può essere più grande dello schermo.
 * <p>
 * <b>Selezione a poligono (WP-84, {@link PolygonSelection}):</b> {@code Ctrl} + click sinistro (premuto e rilasciato
 * senza trascinare) mette un vertice sull'angolo di chunk più vicino al cursore; il primo click inizia il poligono. Tra
 * un click e l'altro la mappa si usa come sempre (trascinamento = pan, anche col lucchetto: la camera è libera finché
 * dura la costruzione; rotellina = zoom sul cursore; scorrimento al bordo). Si chiude con un click sul primo vertice
 * (entro {@link PolygonSelection#CLOSE_PX}) o con un doppio click, con almeno 3 vertici, e al
 * {@link ChunkShape#MAX_VERTICES}-esimo vertice; chiuso, va al gestore dell'area come la selezione rettangolare (un
 * poligono senza chunk dentro si scarta). {@code Ctrl} + click destro toglie l'ultimo vertice; {@code ESC}
 * ({@link #cancelPolygon}), {@code Shift} + trascinamento e {@link #reset()} lo annullano. Il click della rotellina,
 * anche con {@code Ctrl}, va al suo gestore con i modificatori come prima.
 * <p>
 * <b>Modalità mappa (WP-95, {@link DrawMode}; fino al WP-126 <i>modalità disegno</i>):</b> il suo bottone la
 * accende; legenda e bottoni non
 * ricevono click e al loro posto c'è la colonna degli strumenti ({@link MapDrawToolbar}, dal WP-96 nella posizione
 * della minimappa: un click sceglie o toglie lo strumento, <i>Esci</i> spegne la modalità, un click nel riquadro fuori
 * dai bottoni non fa nulla, come nel riquadro della riga dei bottoni a modalità spenta). Il trascinamento sinistro è
 * sempre il pan (anche col lucchetto: la camera è libera finché la modalità è accesa); con uno
 * strumento scelto un click (entro {@link #CLICK_SLOP_PX} per asse, come il poligono) mette il primo punto sulla cella
 * sotto il cursore alla pressione.
 * Durante la costruzione la mappa scorre anche al bordo ({@link EdgePan}, fermo durante il pan) e il secondo click
 * finisce la forma, che va al gestore di {@link #setDrawHandler}. Il click destro annulla la forma in costruzione,
 * altrimenti va al gestore di {@link #setDrawRightClickHandler} (le forme); niente selezioni, poligoni, menu del punto
 * né click della rotellina. {@link #reset()} annulla la costruzione ma lascia la modalità accesa.
 * <p>
 * <b>Aree mappate (WP-126):</b> nella modalità mappa lo strumento {@link DrawMode.AreaTool} fa un rettangolo a due
 * click, come i disegni (il poligono è stato tolto col WP-132). L'area finita va al gestore di
 * {@link #setMappedAreaHandler}. Il click destro fuori dalla costruzione va prima ai disegni e, se non ne prende
 * nessuno, a {@link #setMappedAreaRightClickHandler}.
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
	/** Oltre questo spostamento (pixel della GUI, per asse) un {@code Ctrl} + click è un trascinamento: niente vertice. */
	static final double CLICK_SLOP_PX = 3;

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
		/**
		 * @param shape i chunk selezionati, nello spazio della vista: un rettangolo ({@code Shift} + trascinamento) o,
		 *              dal WP-84, un poligono ({@code Ctrl} + click)
		 */
		void onAreaSelected(ChunkShape shape);
	}

	/**
	 * Il poligono in costruzione da disegnare (WP-84): i vertici, angoli di chunk nello spazio della vista, l'angolo
	 * sotto il cursore (dove andrebbe il prossimo vertice) e se un click lì chiuderebbe il poligono sul primo vertice.
	 */
	public record PolygonDraft(int[] xs, int[] zs, int cursorX, int cursorZ, boolean closable) {
	}

	/** Chi riceve le forme finite della modalità mappa (WP-95). */
	@FunctionalInterface
	public interface DrawHandler {
		/** Una forma finita al secondo click, da salvare. */
		void onDrawn(DrawMode.Shape shape);
	}

	/** Il click destro sui disegni nella modalità mappa. */
	@FunctionalInterface
	public interface DrawRightClickHandler {
		/** @return {@code true} se c'era un disegno sotto il cursore: il click non va alle aree mappate (WP-126) */
		boolean onRightClick(double screenX, double screenY);
	}

	/** Chi riceve le aree mappate finite (WP-126). */
	@FunctionalInterface
	public interface MappedAreaHandler {
		/** Un'area nuova, in chunk di {@code dim} (Overworld o End), con almeno un chunk dentro. */
		void onArea(DimKey dim, ChunkShape shape);
	}

	/**
	 * Quello che il Goal Manager (WP-144) chiede alla navigazione ({@code nav.GoalTools}): se uno strumento è
	 * disponibile, l'azione di un click o di un'area e l'elenco delle code. Di default niente.
	 */
	public interface GoalHandler {
		/** I giri della spirale con cui si accende la modalità (la config). */
		default int spiralTurns() {
			return TeoeMapConfig.DEFAULT_NAV_SPIRAL_TURNS;
		}

		/** La chiave del motivo per cui {@code tool} non si può usare nella vista di adesso; {@code null} se si può. */
		default @Nullable String unavailableKey(GoalMode.Tool tool) {
			return null;
		}

		/** Un click con uno strumento a punto, in {@code (chunkX, chunkZ)} dello spazio della vista. */
		default void onPoint(GoalMode.Tool tool, double chunkX, double chunkZ, int turns) {
		}

		/** Un'area finita con uno strumento d'area, in chunk dello spazio della vista. */
		default void onArea(GoalMode.Tool tool, ChunkShape shape) {
		}

		/** La modalità si è spenta. */
		default void onExit() {
		}

		/** {@code true} se il punto è sul riquadro dell'elenco disegnato nell'ultimo frame. */
		default boolean listContains(double x, double y) {
			return false;
		}

		/** Il tasto sinistro premuto sull'elenco. */
		default void listPress(double x, double y) {
		}

		/** Il rilascio dopo {@link #listPress}, ovunque sia il cursore. */
		default void listRelease(double x, double y) {
		}

		/** Annulla la pressione o il trascinamento nell'elenco. @return {@code true} se si stava trascinando */
		default boolean cancelListDrag() {
			return false;
		}

		/** La rotellina sull'elenco. */
		default void listScroll(double amount) {
		}

		/** {@code Canc}: annulla l'azione della riga in {@code (x, y)}. @return {@code true} se c'era una riga */
		default boolean listDelete(double x, double y) {
			return false;
		}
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
	private final PolygonSelection polygon = new PolygonSelection();
	private final DrawMode draw = new DrawMode();
	private final GoalMode goal = new GoalMode(TeoeMapConfig.MIN_NAV_SPIRAL_TURNS, TeoeMapConfig.MAX_NAV_SPIRAL_TURNS);
	private final ZoomGlide zoom = new ZoomGlide();
	private RightClickHandler rightClickHandler = (x, y) -> {
	};
	private AreaSelectionHandler areaSelectionHandler = rect -> {
	};
	private MiddleClickHandler middleClickHandler = (x, y, modifiers) -> {
	};
	private Runnable configButtonHandler = () -> {
	};
	private Runnable statsButtonHandler = () -> {
	};
	private Supplier<DrawMode.@Nullable Target> drawTarget = () -> null;
	private DrawHandler drawHandler = shape -> {
	};
	private DrawRightClickHandler drawRightClickHandler = (x, y) -> false;
	private MappedAreaHandler mappedAreaHandler = (dim, shape) -> {
	};
	private RightClickHandler mappedAreaRightClickHandler = (x, y) -> {
	};
	private GoalHandler goalHandler = new GoalHandler() {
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
	/** Un {@code Ctrl} + click sinistro premuto (WP-84): al rilascio, se il cursore non si è spostato, un vertice. */
	private boolean ctrlPress;
	private double ctrlPressX;
	private double ctrlPressY;
	/** L'angolo di chunk sotto il cursore alla pressione: il vertice del click. */
	private int ctrlVertexX;
	private int ctrlVertexZ;
	/** Un click sinistro premuto nella modalità mappa (WP-95): al rilascio, se non è un trascinamento, un punto. */
	private boolean drawPress;
	private boolean drawMoved;
	private double drawPressX;
	private double drawPressY;
	/** La cella della vista sotto il cursore alla pressione. */
	private long drawCellX;
	private long drawCellZ;
	/** Un click sinistro premuto con uno strumento a punto del Goal Manager (WP-144): al rilascio, se non è un pan, un goal. */
	private boolean goalPress;
	private boolean goalMoved;
	private double goalPressX;
	private double goalPressY;
	/** Il punto sotto il cursore alla pressione, in chunk della vista. */
	private double goalChunkX;
	private double goalChunkZ;
	/** Il tasto sinistro premuto sull'elenco del Goal Manager. */
	private boolean listPress;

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

	/** Il click sul bottone delle statistiche (WP-157); di default non fa nulla. */
	public void setStatsButtonHandler(Runnable handler) {
		statsButtonHandler = Objects.requireNonNull(handler);
	}

	/**
	 * Dove va una forma della modalità mappa (WP-95), chiesto al primo click: la vista (WP-110); {@code null} = nessuna
	 * vista, il click non fa nulla. Di default nessuna.
	 */
	public void setDrawTarget(Supplier<DrawMode.@Nullable Target> target) {
		drawTarget = Objects.requireNonNull(target);
	}

	/** Le forme finite della modalità mappa (WP-95); di default non fa nulla. */
	public void setDrawHandler(DrawHandler handler) {
		drawHandler = Objects.requireNonNull(handler);
	}

	/** Il click destro nella modalità mappa fuori dalla costruzione (WP-95: le forme); di default non fa nulla. */
	public void setDrawRightClickHandler(DrawRightClickHandler handler) {
		drawRightClickHandler = Objects.requireNonNull(handler);
	}

	/** Le aree mappate finite (WP-126); di default non fa nulla. */
	public void setMappedAreaHandler(MappedAreaHandler handler) {
		mappedAreaHandler = Objects.requireNonNull(handler);
	}

	/** Il click destro nella modalità mappa che non ha preso un disegno (WP-126); di default non fa nulla. */
	public void setMappedAreaRightClickHandler(RightClickHandler handler) {
		mappedAreaRightClickHandler = Objects.requireNonNull(handler);
	}

	/** Il Goal Manager (WP-144); di default gli strumenti non fanno nulla e l'elenco non c'è. */
	public void setGoalHandler(GoalHandler handler) {
		goalHandler = Objects.requireNonNull(handler);
	}

	/** Click destro: chiama il gestore del WP08. */
	public void onRightClick(double screenX, double screenY) {
		rightClickHandler.onRightClick(screenX, screenY);
	}

	/** Un'area finita: con uno strumento d'area del Goal Manager la sua azione (WP-144), altrimenti il menu. */
	private void finishArea(ChunkShape shape) {
		GoalMode.Tool tool = goal.tool();
		if (tool != null && tool.isArea()) {
			goalHandler.onArea(tool, shape);
		} else {
			onAreaSelected(shape);
		}
	}

	/** Fine di uno Shift+trascinamento o poligono chiuso (WP-84): chiama il gestore del WP10. */
	public void onAreaSelected(ChunkShape shape) {
		areaSelectionHandler.onAreaSelected(shape);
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
				DrawingKind tool = c != null && draw.active() ? c.toolbar().toolAt(x, y) : null;
				DrawMode.AreaTool areaTool = c != null && draw.active() ? c.toolbar().areaToolAt(x, y) : null;
				if (goal.active() && goalPanelPress(c, x, y)) {
					// WP-144: colonna o elenco del Goal Manager
				} else if (goal.pointTool()) {
					goalPress(x, y); // WP-144: un goal o il pan, anche con Shift o Ctrl
				} else if (areaTool != null) {
					if (areaToolsAvailable()) { // WP-126: spento, non tocca nemmeno la costruzione
						draw.selectAreaTool(areaTool, drawTarget.get());
						edgePan.stop();
					}
				} else if (tool != null) {
					draw.selectTool(tool); // WP-95: annulla la forma in costruzione
					edgePan.stop();
				} else if (draw.active() && c != null && c.toolbar().exit().contains(x, y)) {
					exitDrawMode();
				} else if (draw.active() && c != null && c.toolbar().contains(x, y)) {
					// WP-96: il riquadro della colonna fuori dai bottoni non fa nulla
				} else if (draw.active()) {
					drawPress(x, y); // WP-95: niente bottoni, selezioni né poligoni, anche con Shift o Ctrl
				} else if (!goal.active() && controlPress(c, x, y)) {
					// un bottone della riga; col Goal Manager la riga non c'è (WP-144)
				} else if ((modifiers & GLFW.GLFW_MOD_SHIFT) != 0) {
					cancelPolygon(); // WP-84: lo Shift + trascinamento sostituisce il poligono in costruzione
					selecting = true;
					selStartX = x;
					selStartY = y;
					Camera cam = camera.get();
					selAnchorX = cam.screenToChunkX(x);
					selAnchorZ = cam.screenToChunkZ(y);
					edgePan.start(clock.getAsLong());
				} else if ((modifiers & GLFW.GLFW_MOD_CONTROL) != 0) {
					Camera cam = camera.get();
					ctrlPress = true;
					ctrlPressX = x;
					ctrlPressY = y;
					ctrlVertexX = corner(cam.screenToChunkX(x));
					ctrlVertexZ = corner(cam.screenToChunkZ(y));
				} else {
					// WP-84: durante la costruzione del poligono la camera è libera, quindi il pan c'è anche col lucchetto
					panning = !cameraLocked.getAsBoolean() || polygon.active() || goal.active();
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
					if (polygon.active() || draw.building()) {
						edgePan.start(clock.getAsLong()); // durante il pan lo scorrimento al bordo era fermo
					}
				}
				panning = false;
				if (selecting) {
					boolean large = largeEnough();
					selecting = false;
					edgePan.stop();
					if (large) {
						finishArea(ChunkShape.rect(selectionRect(x, y)));
					}
				}
				if (ctrlPress) {
					ctrlPress = false;
					if (Math.abs(x - ctrlPressX) <= CLICK_SLOP_PX && Math.abs(y - ctrlPressY) <= CLICK_SLOP_PX) {
						polygonClick(ctrlVertexX, ctrlVertexZ, ctrlPressX, ctrlPressY);
					}
				}
				if (drawPress) {
					drawPress = false;
					if (!drawMoved) {
						inertia.cancel(); // un click, non un trascinamento: niente scivolata
						drawClick();
					}
				}
				if (goalPress) {
					goalPress = false;
					GoalMode.Tool tool = goal.tool();
					if (!goalMoved && tool != null) {
						inertia.cancel();
						goalHandler.onPoint(tool, goalChunkX, goalChunkZ, goal.turns());
					}
				}
				if (listPress) {
					listPress = false;
					goalHandler.listRelease(x, y);
				}
			}
		} else if (onGoalPanels(x, y)) {
			// WP-144: destro e rotellina su colonna ed elenco non fanno nulla
		} else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && press) {
			if (draw.active()) {
				if (!cancelDrawing() && !drawRightClickHandler.onRightClick(x, y)) {
					mappedAreaRightClickHandler.onRightClick(x, y); // WP-126: i disegni stanno sopra le aree
				}
			} else if ((modifiers & GLFW.GLFW_MOD_CONTROL) != 0 && polygon.active()) {
				if (!polygon.removeLast()) {
					edgePan.stop(); // WP-84: tolto l'ultimo vertice rimasto, poligono annullato
				}
			} else {
				onRightClick(x, y);
			}
		} else if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && press && !selecting && !draw.active()) {
			// WP-31; ignorato durante una selezione d'area e nella modalità mappa (WP-95)
			middleClickHandler.onMiddleClick(x, y, modifiers);
		}
	}

	void onScroll(double amount, double x, double y) {
		onScroll(amount, false, x, y);
	}

	/** @param ctrl {@code Ctrl} premuto: con lo strumento spirale del Goal Manager cambia i giri (WP-144) */
	void onScroll(double amount, boolean ctrl, double x, double y) {
		if (amount != 0 && Double.isFinite(amount)) {
			MapPopup p = popup.get();
			if (p != null && p.isOpen()) {
				p.close();
			}
			if (goal.active() && goalHandler.listContains(x, y)) {
				goalHandler.listScroll(amount);
				return;
			}
			if (ctrl && goal.tool() == GoalMode.Tool.SPIRAL) {
				goal.scrollTurns(amount);
				return;
			}
			// WP-62: col lucchetto lo zoom resta sul giocatore, al centro del viewport; durante una selezione (WP-78) la
			// camera non segue e lo zoom è sul cursore, così l'angolo sotto il cursore resta dov'è. WP-100: lo scatto
			// cambia il bersaglio, lo zoom ci arriva nei frame dopo (onFrame).
			zoom.scroll(camera.get(), Math.pow(ZOOM_STEP, amount), x, y, followsPlayer(), clock.getAsLong());
		}
	}

	/**
	 * A ogni frame, con la posizione del cursore: applica il pan del trascinamento o la scivolata (WP-70), durante una
	 * selezione lo scorrimento al bordo (WP-78) e poi il passo dello zoom fluido (WP-100).
	 */
	void onFrame(double x, double y) {
		if (drawPress && (Math.abs(x - drawPressX) > CLICK_SLOP_PX || Math.abs(y - drawPressY) > CLICK_SLOP_PX)) {
			drawMoved = true; // WP-95: un trascinamento, non un click
		}
		if (goalPress && (Math.abs(x - goalPressX) > CLICK_SLOP_PX || Math.abs(y - goalPressY) > CLICK_SLOP_PX)) {
			goalMoved = true; // WP-144
		}
		if (selecting) {
			edgeStep(x, y);
		} else if (panning) {
			if (x != lastX || y != lastY) {
				camera.get().panPixels(x - lastX, y - lastY);
			}
			inertia.drag(x - lastX, y - lastY, clock.getAsLong());
		} else {
			if (polygon.active() || draw.building()) {
				edgeStep(x, y); // WP-84, WP-95: scorrimento al bordo mentre si costruisce un poligono o una forma
			}
			if (inertia.gliding()) {
				if (followsPlayer()) {
					inertia.cancel();
				} else {
					double[] d = inertia.step(clock.getAsLong());
					if (d != null) {
						camera.get().panPixels(d[0], d[1]);
					}
				}
			}
		}
		// WP-100: dopo il pan, così il punto fermo dello zoom resta dov'è anche durante un trascinamento
		zoom.step(camera.get(), followsPlayer(), clock.getAsLong());
		lastX = x;
		lastY = y;
		mouseX = x;
		mouseY = y;
	}

	/** Lo scorrimento al bordo di questo frame (WP-78), col cursore in {@code (x, y)}. */
	private void edgeStep(double x, double y) {
		Camera cam = camera.get();
		double[] d = edgePan.step(x, y, cam.width(), cam.height(), clock.getAsLong());
		if (d != null) {
			cam.panPixels(-d[0], -d[1]); // la camera va verso il bordo: la mappa scorre al contrario
		}
	}

	/** Un {@code Ctrl} + click sul vertice {@code (vx, vz)}, premuto in {@code (sx, sy)} (WP-84). */
	private void polygonClick(int vx, int vz, double sx, double sy) {
		Camera cam = camera.get();
		boolean wasActive = polygon.active();
		double fx = wasActive ? cam.chunkToScreenX(polygon.x(0)) : sx;
		double fy = wasActive ? cam.chunkToScreenZ(polygon.z(0)) : sy;
		long now = clock.getAsLong();
		switch (polygon.click(vx, vz, sx, sy, fx, fy, now)) {
			case ADDED -> {
				if (!wasActive) {
					edgePan.start(now);
				}
			}
			case CLOSED -> {
				edgePan.stop();
				ChunkShape.Polygon p = polygon.closed();
				if (p != null && p.chunkCount() > 0) {
					finishArea(p);
				}
			}
			case IGNORED -> {
			}
		}
	}

	/**
	 * Il tasto sinistro premuto nella modalità mappa (WP-95) fuori dalla colonna: inizia il pan, anche con una forma
	 * in costruzione (WP-152), e ricorda la cella sotto il cursore per il click.
	 */
	private void drawPress(double x, double y) {
		Camera cam = camera.get();
		drawPress = true;
		drawMoved = false;
		drawPressX = x;
		drawPressY = y;
		drawCellX = DrawMode.cellIndex(cam.screenToChunkX(x));
		drawCellZ = DrawMode.cellIndex(cam.screenToChunkZ(y));
		panning = true;
		inertia.startDrag(clock.getAsLong());
	}

	/** Un click su un bottone della riga dei controlli, o sul suo riquadro. @return {@code false} se il punto è fuori */
	private boolean controlPress(@Nullable MapControlsLayout c, double x, double y) {
		if (c == null) {
			return false;
		}
		if (c.lock().contains(x, y)) {
			toggleCameraLock.run();
		} else if (c.viewBtn().contains(x, y)) {
			cycleView.run();
		} else if (c.navBtn().contains(x, y)) {
			toggleNavigation.run();
		} else if (c.configBtn().contains(x, y)) {
			configButtonHandler.run();
		} else if (c.drawBtn().contains(x, y)) {
			enterDrawMode();
		} else if (c.goalsBtn().contains(x, y)) {
			enterGoalMode();
		} else if (c.statsBtn().contains(x, y)) {
			statsButtonHandler.run();
		} else {
			return c.buttonsPanel().contains(x, y); // WP-96: margine e distacchi non fanno nulla
		}
		return true;
	}

	// ------------------------------------------------------------------ Goal Manager (WP-144)

	/** Il tasto sinistro su colonna o elenco del Goal Manager. @return {@code false} se il punto è fuori */
	private boolean goalPanelPress(@Nullable MapControlsLayout c, double x, double y) {
		if (goalHandler.listContains(x, y)) {
			listPress = true;
			goalHandler.listPress(x, y);
			return true;
		}
		if (c == null || !c.goalToolbar().contains(x, y)) {
			return false;
		}
		GoalMode.Tool tool = c.goalToolbar().toolAt(x, y);
		if (tool != null) {
			if (goalHandler.unavailableKey(tool) == null) {
				cancelPolygon();
				goal.select(tool);
			}
		} else if (c.goalToolbar().exit().contains(x, y)) {
			exitGoalMode();
		}
		return true;
	}

	/** Il tasto sinistro premuto sulla mappa con uno strumento a punto: inizia il pan e ricorda il punto per il click. */
	private void goalPress(double x, double y) {
		Camera cam = camera.get();
		goalPress = true;
		goalMoved = false;
		goalPressX = x;
		goalPressY = y;
		goalChunkX = cam.screenToChunkX(x);
		goalChunkZ = cam.screenToChunkZ(y);
		panning = true;
		inertia.startDrag(clock.getAsLong());
	}

	/** Lo stato del Goal Manager. */
	public GoalMode goalMode() {
		return goal;
	}

	/** Il motivo per cui lo strumento è spento, {@code null} se si può usare. */
	@Nullable String goalUnavailableKey(GoalMode.Tool tool) {
		return goalHandler.unavailableKey(tool);
	}

	/** {@code true} se il punto è sulla colonna o sull'elenco del Goal Manager acceso. */
	public boolean onGoalPanels(double x, double y) {
		if (!goal.active()) {
			return false;
		}
		MapControlsLayout c = controls.get();
		return c != null && c.goalToolbar().contains(x, y) || goalHandler.listContains(x, y);
	}

	/**
	 * Dove un click di adesso metterebbe il goal, in chunk della vista: il punto della pressione se il tasto è premuto,
	 * altrimenti quello sotto il cursore; {@code null} senza strumento a punto, su colonna ed elenco e durante un pan.
	 */
	public double @Nullable [] goalPoint() {
		if (!goal.pointTool()) {
			return null;
		}
		if (goalPress) {
			return goalMoved ? null : new double[] {goalChunkX, goalChunkZ};
		}
		if (panning || onGoalPanels(mouseX, mouseY)) {
			return null;
		}
		Camera cam = camera.get();
		return new double[] {cam.screenToChunkX(mouseX), cam.screenToChunkZ(mouseY)};
	}

	/** Accende il Goal Manager: spegne la modalità mappa e annulla una selezione in corso. */
	void enterGoalMode() {
		exitDrawMode();
		cancelPolygon();
		selecting = false;
		edgePan.stop();
		goal.enter(goalHandler.spiralTurns());
	}

	/** Spegne il Goal Manager, con lo strumento e i gesti in corso. @return {@code true} se era acceso */
	boolean exitGoalMode() {
		if (!goal.exit()) {
			return false;
		}
		goalPress = false;
		cancelSelection();
		cancelListDrag();
		closePopup(); // WP-147: le sue voci possono essere per un altro giocatore, che adesso non è più scelto
		goalHandler.onExit();
		return true;
	}

	private void closePopup() {
		MapPopup p = popup.get();
		if (p != null) {
			p.close();
		}
	}

	/**
	 * Le code su cui lavora il Goal Manager sono cambiate (WP-146): i gesti cominciati su quelle di prima si annullano,
	 * così non finiscono su quelle nuove, e un menu aperto si chiude (WP-147); lo strumento resta se vale ancora.
	 *
	 * @param clearTool toglie comunque lo strumento
	 */
	public void goalTargetChanged(boolean clearTool) {
		goalPress = false;
		cancelSelection();
		closePopup();
		if (clearTool) {
			goal.clearTool();
		}
		goal.viewChanged(t -> goalHandler.unavailableKey(t) == null);
	}

	private boolean cancelListDrag() {
		listPress = false;
		return goalHandler.cancelListDrag();
	}

	/** Annulla lo {@code Shift} + trascinamento o il poligono in costruzione. @return {@code true} se c'erano */
	private boolean cancelSelection() {
		boolean was = selecting;
		if (selecting) {
			selecting = false;
			edgePan.stop();
		}
		return cancelPolygon() || was;
	}

	/**
	 * {@code ESC}, un livello per volta: il popup; con la modalità mappa la forma in costruzione e poi la modalità; col
	 * Goal Manager (WP-144) il trascinamento nell'elenco, la selezione in corso, lo strumento e poi la modalità; senza
	 * modalità il poligono in costruzione.
	 *
	 * @return {@code false} se non c'era niente da annullare: si chiude la mappa
	 */
	boolean onEscape() {
		MapPopup p = popup.get();
		if (p != null && p.isOpen()) {
			p.close();
			return true;
		}
		if (goal.active()) {
			if (!cancelListDrag() && !cancelSelection()) {
				goalPress = false;
				if (!goal.clearTool()) {
					exitGoalMode();
				}
			}
			return true;
		}
		return cancelDrawing() || exitDrawMode() || cancelPolygon();
	}

	/** {@code Canc}: col Goal Manager annulla l'azione della riga sotto il cursore. @return {@code true} se c'era */
	boolean onDelete() {
		MapPopup p = popup.get();
		return goal.active() && (p == null || !p.isOpen()) && goalHandler.listDelete(mouseX, mouseY);
	}

	/** Un click della modalità mappa, sulla cella della pressione. */
	private void drawClick() {
		switch (draw.click(drawCellX, drawCellZ, drawTarget)) {
			case FIRST -> edgePan.start(clock.getAsLong());
			case DONE -> {
				edgePan.stop();
				if (draw.areaTool() != null) {
					mappedAreaHandler.onArea(draw.lastAreaDim(), draw.lastArea());
				} else {
					drawHandler.onDrawn(draw.lastShape());
				}
			}
			case IGNORED -> {
			}
		}
	}

	/** La vista della mappa è cambiata (WP-126): fuori da Overworld, End e overlay lo strumento delle aree si toglie. */
	void onViewChanged() {
		if (draw.building()) {
			edgePan.stop();
		}
		drawPress = false;
		draw.viewChanged(drawTarget.get());
		goal.viewChanged(t -> goalHandler.unavailableKey(t) == null);
	}

	/** {@code true} se nella vista di adesso si possono fare le aree mappate (WP-126). */
	boolean areaToolsAvailable() {
		return DrawMode.mapsAreas(drawTarget.get());
	}

	/** Lo strumento scelto delle aree mappate (WP-126); {@code null} se nessuno. */
	DrawMode.@Nullable AreaTool areaTool() {
		return draw.areaTool();
	}

	/** Il rettangolo dell'area mappata in costruzione (WP-126), fino al chunk sotto il cursore; {@code null} se non c'è. */
	@Nullable ChunkRect areaRectPreview() {
		if (!draw.building() || draw.areaTool() != DrawMode.AreaTool.RECT) {
			return null;
		}
		return ChunkRect.normalized(draw.firstX(), draw.firstZ(), cursorCell(camera.get().screenToChunkX(mouseX)),
				cursorCell(camera.get().screenToChunkZ(mouseY)));
	}

	/** La cella della vista alla coordinata {@code c}, entro il limite dei disegni. */
	private static int cursorCell(double c) {
		return (int) Math.clamp(DrawMode.cellIndex(c), -Drawing.MAX_INDEX, Drawing.MAX_INDEX);
	}

	/** Accende la modalità mappa (WP-95): annulla un poligono in costruzione. */
	void enterDrawMode() {
		exitGoalMode();
		cancelPolygon();
		selecting = false;
		edgePan.stop();
		draw.enter();
	}

	/**
	 * Spegne la modalità mappa (WP-95), con lo strumento e la forma in costruzione.
	 *
	 * @return {@code true} se era accesa
	 */
	boolean exitDrawMode() {
		drawPress = false;
		if (!draw.exit()) {
			return false;
		}
		edgePan.stop();
		return true;
	}

	/**
	 * Annulla la forma in costruzione (WP-95; {@code ESC} dopo il popup, prima di uscire dalla modalità).
	 *
	 * @return {@code true} se c'era una forma da annullare
	 */
	boolean cancelDrawing() {
		if (!draw.cancel()) {
			return false;
		}
		drawPress = false;
		edgePan.stop();
		return true;
	}

	/** {@code true} con la modalità mappa accesa (WP-95). */
	public boolean isDrawMode() {
		return draw.active();
	}

	/** Lo strumento scelto della modalità mappa (WP-95); {@code null} se nessuno o con la modalità spenta. */
	public @Nullable DrawingKind drawTool() {
		return draw.tool();
	}

	/** {@code true} mentre si costruisce una forma (WP-95, dopo il primo punto). */
	public boolean isBuildingDrawing() {
		return draw.building();
	}

	/**
	 * L'anteprima della forma in costruzione (WP-95): dal primo punto alla cella sotto il cursore; {@code null} se non
	 * se ne costruisce una. Un segmento o una retta con A = B non ha geometria (non si disegna nulla).
	 */
	public DrawMode.@Nullable Shape drawPreview() {
		DrawMode.Target t = draw.target();
		DrawingKind tool = draw.tool();
		if (t == null || tool == null) {
			return null;
		}
		Camera cam = camera.get();
		return new DrawMode.Shape(tool, t.dim(), t.overlay(), draw.firstX(), draw.firstZ(),
				cursorCell(cam.screenToChunkX(mouseX)), cursorCell(cam.screenToChunkZ(mouseY)));
	}

	/** L'angolo di chunk più vicino alla coordinata {@code c} (in chunk) dello spazio della vista. */
	private static int corner(double c) {
		return (int) Math.max(Integer.MIN_VALUE + 1, Math.min(Integer.MAX_VALUE - 1, Math.round(c)));
	}

	/**
	 * Annulla il poligono in costruzione (WP-84; {@code ESC} dopo il popup, prima della chiusura della mappa).
	 *
	 * @return {@code true} se c'era un poligono da annullare
	 */
	boolean cancelPolygon() {
		ctrlPress = false;
		if (!polygon.active()) {
			return false;
		}
		polygon.cancel();
		edgePan.stop();
		return true;
	}

	/** {@code true} mentre si costruisce un poligono (WP-84). */
	boolean isBuildingPolygon() {
		return polygon.active();
	}

	/**
	 * Il poligono in costruzione da disegnare (WP-84), con l'angolo sotto il cursore; {@code null} se non se ne
	 * costruisce uno.
	 */
	public @Nullable PolygonDraft polygonDraft() {
		if (!polygon.active()) {
			return null;
		}
		int n = polygon.size();
		int[] xs = new int[n];
		int[] zs = new int[n];
		for (int i = 0; i < n; i++) {
			xs[i] = polygon.x(i);
			zs[i] = polygon.z(i);
		}
		Camera cam = camera.get();
		boolean closable = polygon.closesAt(mouseX, mouseY, cam.chunkToScreenX(xs[0]), cam.chunkToScreenZ(zs[0]));
		return new PolygonDraft(xs, zs, corner(cam.screenToChunkX(mouseX)), corner(cam.screenToChunkZ(mouseY)),
				closable);
	}

	/**
	 * Annulla trascinamenti, selezioni, poligoni e forme in costruzione e scivolate in corso (alla chiusura della mappa
	 * o al cambio di vista). La modalità mappa resta accesa (WP-95: la spegne {@link #exitDrawMode()}). Lo zoom fluido
	 * (WP-100) arriva subito al bersaglio sulla camera su cui stava andando: uno scatto non si perde a metà (WP-112:
	 * al cambio vista {@link MapController} chiama questo metodo prima di riportare la camera nello spazio della vista
	 * nuova).
	 */
	void reset() {
		zoom.finish(followsPlayer());
		panning = false;
		selecting = false;
		inertia.cancel();
		edgePan.stop();
		polygon.cancel();
		ctrlPress = false;
		draw.cancel();
		drawPress = false;
		goalPress = false;
		cancelListDrag();
	}

	/** {@code true} mentre lo zoom fluido va verso il bersaglio (WP-100). */
	boolean isZooming() {
		return zoom.active();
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
	 * {@code true} durante una selezione (WP-78), la costruzione di un poligono (WP-84) o con la modalità mappa (WP-95) o
	 * il Goal Manager (WP-144) accesi: la camera è libera anche col lucchetto, che riprende alla fine.
	 */
	boolean freesCamera() {
		return selecting || polygon.active() || draw.active() || goal.active();
	}

	/**
	 * {@code true} se in questo frame la camera va centrata sul giocatore (WP-62): col blocco attivo, tranne durante una
	 * selezione o la costruzione di un poligono ({@link #freesCamera()}: la camera è libera per il pan, lo zoom e lo
	 * scorrimento al bordo, WP-78, WP-84); riprende al rilascio o alla chiusura.
	 */
	boolean followsPlayer() {
		return cameraLocked.getAsBoolean() && !freesCamera();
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

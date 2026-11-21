package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Il tempo stimato per finire la coda in esecuzione (WP-82), per la riga di stato del {@link NavLayer}. Java puro, con
 * l'orologio a tick.
 * <p>
 * <b>Velocità misurata</b>, non quella della config: a ogni tick con la navigazione attiva, nella coda della dimensione
 * del giocatore, con il goal corrente della testa {@code g} e il cancello di {@link NavReadyGate} aperto
 * ({@link #tick}), un campione {@code progresso = d(p_prima, g) − d(p_adesso, g)}: distanze orizzontali in blocchi
 * della dimensione della coda ({@link NavRunner#horizontalDistance}), con <b>lo stesso goal</b> per le due posizioni,
 * così al cambio di goal non c'è un salto. Vale per tutte le modalità ({@code LEGIT}, {@code VANILLA}, {@code PACKET},
 * "guarda lì") e tiene conto da sola di deviazioni, attese dei chunk, fuochi e setback: i tick fermi contano come
 * progresso 0 (o negativo, in allontanamento), ed è voluto.
 * <ul>
 * <li><b>Finestra:</b> gli ultimi {@link #WINDOW_TICKS} campioni in un buffer circolare senza allocazioni; velocità =
 * somma dei progressi / durata della finestra in secondi ({@link #speed()}, blocchi/s).</li>
 * <li><b>Teletrasporto:</b> un tick con uno spostamento orizzontale oltre {@link #TELEPORT_BLOCKS} non è un campione
 * (setback, teletrasporto): si salta e la finestra resta.</li>
 * <li><b>Svuotamento</b> ({@link #reset()}): a ogni tick senza le condizioni del campione (pausa, e quindi anche la
 * ripresa; coda finita o vuota; testa di un'altra dimensione; cancello chiuso, che si chiude a ogni cambio di dimensione
 * o di {@code ClientLevel}, respawn compreso), al cambio di dimensione e, da {@link Navigation}, al cambio di level, a
 * mondo non pronto e alla disconnessione.</li>
 * <li><b>Nessuna stima</b> con meno di {@link #MIN_TICKS} campioni o con la velocità sotto {@link #MIN_SPEED} (fermo o in
 * allontanamento): {@link #speed()} è {@code NaN}.</li>
 * </ul>
 * <b>Stima:</b> {@link #seconds} = resto della coda ({@link NavDistance}, WP-67: linea retta tra i goal, non il percorso
 * del pilota) / velocità. <b>Formato</b> ({@link #format}): {@code < 1 min}, {@code N min}, {@code H h MM min},
 * {@code H h} da 100 ore; argomenti {@code long} nelle traduzioni {@code teoe_map.nav.eta.*}, niente {@code Locale}.
 * <p>
 * Campioni solo dal main thread; {@link #speed()} legge un'istantanea {@code volatile} (in Minecraft il render thread
 * è il main thread, ma così è sicura anche da un altro thread).
 */
public final class NavEta {
	/** I campioni della finestra: 200 tick, 10 s. */
	public static final int WINDOW_TICKS = 200;
	/** I campioni minimi per una stima: 40 tick, 2 s. */
	public static final int MIN_TICKS = 40;
	/** La velocità minima per una stima, in blocchi/s: sotto si è fermi o ci si allontana. */
	public static final double MIN_SPEED = 0.5;
	/**
	 * Lo spostamento orizzontale in un tick oltre il quale il tick non è un campione (setback, teletrasporto): sopra i 10
	 * blocchi/tick della velocità massima di {@code VANILLA}.
	 */
	public static final double TELEPORT_BLOCKS = 32;
	/** Tick in un secondo. */
	static final double TICKS_PER_SECOND = 20;

	private static final long SECONDS_PER_MINUTE = 60;
	private static final long MINUTES_PER_HOUR = 60;
	/** Da qui (100 ore, in minuti) il formato è solo in ore. */
	private static final long HOURS_ONLY_MINUTES = 100 * MINUTES_PER_HOUR;

	/** I progressi dei campioni della finestra, in blocchi; buffer circolare. */
	private final double[] samples = new double[WINDOW_TICKS];
	/** Il prossimo posto da scrivere in {@link #samples}. */
	private int next;
	/** I campioni nella finestra, al massimo {@link #WINDOW_TICKS}. */
	private int count;
	/** La somma dei progressi della finestra, in blocchi. */
	private double sum;
	/** La posizione del tick precedente; {@link #hasPrev} {@code false} dopo uno svuotamento. */
	private double prevX;
	private double prevZ;
	private boolean hasPrev;
	/** La dimensione dell'ultimo tick, per lo svuotamento al cambio di dimensione. */
	private @Nullable DimKey lastDim;
	/** L'istantanea di {@link #speed()} dopo l'ultimo campione o svuotamento. */
	private volatile double speed = Double.NaN;

	/**
	 * Un tick (main thread, dopo il runner): campione se la navigazione è attiva, la coda di {@code playerDim} ha una
	 * testa della sua dimensione con un goal corrente e il cancello è aperto; altrimenti svuota la finestra. Svuota
	 * anche al cambio di dimensione.
	 *
	 * @param gateOpen il cancello a mondo pronto del runner in questo tick ({@link NavReadyGate})
	 * @param x        X del giocatore in blocchi (posizione del tick)
	 * @param z        Z del giocatore in blocchi
	 */
	public void tick(NavQueues queues, @Nullable DimKey playerDim, boolean gateOpen, double x, double z) {
		if (playerDim == null || !playerDim.equals(lastDim)) {
			reset();
			lastDim = playerDim;
		}
		NavQueue queue = playerDim == null ? null : queues.get(playerDim);
		NavTask head = queue == null ? null : queue.head();
		BlockXZ goal = head == null || !head.dim().equals(playerDim) ? null : head.currentGoal();
		if (goal == null || !gateOpen || !queues.isRunning()) {
			reset();
			return;
		}
		sample(goal, x, z);
	}

	/**
	 * Un campione verso {@code goal} con il giocatore in {@code (x, z)}: il progresso dalla posizione del tick
	 * precedente, misurato con lo stesso goal. Il primo tick dopo uno svuotamento ricorda solo la posizione; uno
	 * spostamento oltre {@link #TELEPORT_BLOCKS} non è un campione.
	 */
	void sample(BlockXZ goal, double x, double z) {
		Objects.requireNonNull(goal, "goal");
		if (hasPrev && Math.hypot(x - prevX, z - prevZ) <= TELEPORT_BLOCKS) {
			add(NavRunner.horizontalDistance(goal, prevX, prevZ) - NavRunner.horizontalDistance(goal, x, z));
		}
		prevX = x;
		prevZ = z;
		hasPrev = true;
	}

	private void add(double progress) {
		if (count == WINDOW_TICKS) {
			sum -= samples[next];
		} else {
			count++;
		}
		samples[next] = progress;
		sum += progress;
		next = (next + 1) % WINDOW_TICKS;
		if (next == 0 && count == WINDOW_TICKS) {
			// Una volta per giro la somma si ricalcola: le sottrazioni non accumulano errore.
			double s = 0;
			for (double p : samples) {
				s += p;
			}
			sum = s;
		}
		speed = count < MIN_TICKS ? Double.NaN : sum / (count / TICKS_PER_SECOND);
	}

	/** Svuota la finestra e dimentica la posizione precedente. */
	public void reset() {
		next = 0;
		count = 0;
		sum = 0;
		hasPrev = false;
		speed = Double.NaN;
	}

	/** I campioni nella finestra. Main thread. */
	int samples() {
		return count;
	}

	/**
	 * La velocità media verso il goal nella finestra, in blocchi/s; {@code NaN} senza una stima (meno di
	 * {@link #MIN_TICKS} campioni o sotto {@link #MIN_SPEED}). Da qualsiasi thread.
	 */
	public double speed() {
		double s = speed;
		return s >= MIN_SPEED ? s : Double.NaN;
	}

	/**
	 * I secondi per fare {@code blocks} blocchi a {@code speed} blocchi/s; {@code NaN} se la velocità non è una stima
	 * ({@code NaN} o sotto {@link #MIN_SPEED}).
	 */
	public static double seconds(double blocks, double speed) {
		if (!(speed >= MIN_SPEED)) {
			return Double.NaN;
		}
		return Math.max(0, blocks) / speed;
	}

	/**
	 * Un tempo da mostrare: la traduzione e i suoi argomenti.
	 *
	 * @param key  {@code teoe_map.nav.eta.*}
	 * @param args gli argomenti {@code long} della traduzione
	 */
	public record Text(String key, List<Long> args) {
		public Text {
			Objects.requireNonNull(key, "key");
			args = List.copyOf(args);
		}
	}

	/**
	 * Il testo di {@code seconds}: sotto 1 minuto {@code < 1 min} ({@code teoe_map.nav.eta.under_minute}); poi i minuti
	 * arrotondati (metà per eccesso) <b>prima</b> della divisione in ore, così 59 min 40 s dà {@code 1 h 00 min}: sotto
	 * 1 ora {@code N min} ({@code teoe_map.nav.eta.minutes}), poi {@code H h MM min} con i minuti a due cifre
	 * ({@code teoe_map.nav.eta.hours_minutes}: ore, decine e unità dei minuti), da 100 ore {@code H h} con le ore
	 * arrotondate ({@code teoe_map.nav.eta.hours}). {@code null} per un tempo non finito o negativo.
	 */
	public static @Nullable Text format(double seconds) {
		if (!Double.isFinite(seconds) || seconds < 0) {
			return null;
		}
		if (seconds < SECONDS_PER_MINUTE) {
			return new Text("teoe_map.nav.eta.under_minute", List.of());
		}
		long minutes = Math.round(seconds / SECONDS_PER_MINUTE);
		if (minutes < MINUTES_PER_HOUR) {
			return new Text("teoe_map.nav.eta.minutes", List.of(minutes));
		}
		if (minutes < HOURS_ONLY_MINUTES) {
			long m = minutes % MINUTES_PER_HOUR;
			return new Text("teoe_map.nav.eta.hours_minutes", List.of(minutes / MINUTES_PER_HOUR, m / 10, m % 10));
		}
		return new Text("teoe_map.nav.eta.hours", List.of((minutes + MINUTES_PER_HOUR / 2) / MINUTES_PER_HOUR));
	}
}

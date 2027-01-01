package com.teoe.map.stats;

/**
 * I contatori di un mondo (WP-157): goal, distanze, tempo di volo e setback, da zero alla prima sessione con questa
 * funzione. I chunk non ci sono: si contano dai tile ({@link ChunkCounts}).
 * <p>
 * Java puro. Si aggiornano sul main thread; i metodi sono sincronizzati perché la copia da scrivere ({@link #copy()}) si
 * prende anche dal thread di rete (DISCONNECT).
 */
public final class WorldStats {
	/** Da quando si conta, in millisecondi epoch. */
	private long since;
	private long goalsAdded;
	private long goalsReached;
	private long followAdded;
	private long followReached;
	private double elytraBlocks;
	private double lookBlocks;
	private double trailBlocks;
	private double longestFlight;
	private long elytraMillis;
	private long setbacks;
	/** Quante volte i contatori sono cambiati: per sapere se c'è qualcosa da scrivere. */
	private long changes;

	public WorldStats(long since) {
		this.since = since;
	}

	/** I contatori letti da un file, già validi. */
	WorldStats(long since, long goalsAdded, long goalsReached, long followAdded, long followReached,
			double elytraBlocks, double lookBlocks, double trailBlocks, double longestFlight, long elytraMillis,
			long setbacks) {
		this.since = since;
		this.goalsAdded = goalsAdded;
		this.goalsReached = goalsReached;
		this.followAdded = followAdded;
		this.followReached = followReached;
		this.elytraBlocks = elytraBlocks;
		this.lookBlocks = lookBlocks;
		this.trailBlocks = trailBlocks;
		this.longestFlight = longestFlight;
		this.elytraMillis = elytraMillis;
		this.setbacks = setbacks;
	}

	// ------------------------------------------------------------------ modifiche (main thread)

	/** {@code goals} punti messi in coda; {@code follow} = dal trail follower. */
	public synchronized void goalsAdded(int goals, boolean follow) {
		if (follow) {
			followAdded += goals;
		} else {
			goalsAdded += goals;
		}
		changes++;
	}

	/** Un goal raggiunto; {@code follow} = del trail follower. */
	public synchronized void goalReached(boolean follow) {
		if (follow) {
			followReached++;
		} else {
			goalsReached++;
		}
		changes++;
	}

	/**
	 * Strada fatta con la navigazione attiva.
	 *
	 * @param elytra {@code true} con la modalità {@code ELYTRA}, {@code false} con {@code LOOK}
	 * @param trail  {@code true} con un'azione del trail follower in testa: conta anche nella distanza delle trail
	 */
	public synchronized void travelled(double blocks, boolean elytra, boolean trail) {
		if (elytra) {
			elytraBlocks += blocks;
		} else {
			lookBlocks += blocks;
		}
		if (trail) {
			trailBlocks += blocks;
		}
		changes++;
	}

	/** Tempo in volo col pilota. */
	public synchronized void flown(long millis) {
		elytraMillis += millis;
		changes++;
	}

	/** Un volo col pilota è arrivato a {@code blocks} blocchi: resta il più lungo. */
	public synchronized void flight(double blocks) {
		if (blocks > longestFlight) {
			longestFlight = blocks;
			changes++;
		}
	}

	/** Un setback del server col pilota in volo. */
	public synchronized void setback() {
		setbacks++;
		changes++;
	}

	/**
	 * Unisce i contatori letti dal file a quelli fatti durante il caricamento: si sommano, del volo più lungo resta il
	 * massimo e la data d'inizio è quella del file.
	 */
	synchronized void addSaved(WorldStats saved) {
		since = saved.since;
		goalsAdded += saved.goalsAdded;
		goalsReached += saved.goalsReached;
		followAdded += saved.followAdded;
		followReached += saved.followReached;
		elytraBlocks += saved.elytraBlocks;
		lookBlocks += saved.lookBlocks;
		trailBlocks += saved.trailBlocks;
		longestFlight = Math.max(longestFlight, saved.longestFlight);
		elytraMillis += saved.elytraMillis;
		setbacks += saved.setbacks;
	}

	// ------------------------------------------------------------------ lettura (qualsiasi thread)

	/** Una copia coerente, per scriverla. */
	synchronized WorldStats copy() {
		return new WorldStats(since, goalsAdded, goalsReached, followAdded, followReached, elytraBlocks, lookBlocks,
				trailBlocks, longestFlight, elytraMillis, setbacks);
	}

	/** Cresce a ogni modifica dei contatori (non con {@link #addSaved}). */
	synchronized long changes() {
		return changes;
	}

	public synchronized long since() {
		return since;
	}

	/** Punti messi in coda, follower escluso. */
	public synchronized long goalsAdded() {
		return goalsAdded;
	}

	/** Punti raggiunti, follower escluso. */
	public synchronized long goalsReached() {
		return goalsReached;
	}

	public synchronized long followAdded() {
		return followAdded;
	}

	public synchronized long followReached() {
		return followReached;
	}

	/** Blocchi in orizzontale con la modalità {@code ELYTRA}. */
	public synchronized double elytraBlocks() {
		return elytraBlocks;
	}

	/** Blocchi in orizzontale con la modalità {@code LOOK}. */
	public synchronized double lookBlocks() {
		return lookBlocks;
	}

	/** La parte di {@link #elytraBlocks()} e {@link #lookBlocks()} fatta seguendo una trail. */
	public synchronized double trailBlocks() {
		return trailBlocks;
	}

	public synchronized double longestFlight() {
		return longestFlight;
	}

	public synchronized long elytraMillis() {
		return elytraMillis;
	}

	public synchronized long setbacks() {
		return setbacks;
	}
}

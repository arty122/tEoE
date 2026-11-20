/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.teoe.map.elytra;

import org.jetbrains.annotations.Nullable;

/**
 * La sequenza del decollo automatico (WP-34), in Java puro: mira, salto, rilascio del salto, apertura dell'elytra
 * all'apice (nuova pressione del salto in aria), razzo nella direzione del decollo, qualche tick di mantenimento
 * (senza razzo, WP-37: finita all'apertura). Un
 * tentativo fallito (non in aria dopo il salto, di nuovo a terra prima di planare, elytra non aperta) rilascia tutto e
 * riprova dopo {@link ElytraSettings#TAKEOFF_RETRY_DELAY_TICKS} tick con la direzione ricalcolata, al massimo
 * {@link ElytraSettings#TAKEOFF_ATTEMPTS} volte. Un setback del server non conta (WP-39): il tick dopo vale come un
 * tick qualunque e decidono i controlli sopra.
 * <p>
 * <b>Dalla lava</b> (WP-39; in 1.21.11 {@code Player.tryToStartFallFlying} rifiuta solo l'acqua): nella lava e non a
 * terra niente salto né attesa dell'apice, il tick dei controlli rilascia il salto e quello dopo lo preme
 * ({@link Step#LAVA_OPEN}); nella lava e a terra (fondo di una pozza) si salta come da terra e l'elytra si apre appena il
 * giocatore si stacca, senza aspettare l'apice. Nella lava il volo parte dalla posizione attuale: la direzione si
 * chiede con altezza di partenza 0.
 * <p>
 * Un {@link #tick} per tick del client, all'inizio del tick (prima che il giocatore si muova): legge lo stato lasciato
 * dal tick prima e decide i tasti e la rotazione di questo. Il bersaglio di rotazione si consuma a ogni tick, quindi
 * la sequenza mira a ogni tick finché è in corso. Main thread.
 */
public final class TakeoffSequence {
	/** Lo stato del giocatore all'inizio del tick. */
	public interface PlayerState {
		boolean onGround();

		boolean fallFlying();

		/** Velocità verticale (blocchi/tick). */
		double verticalSpeed();

		/** Nella lava (WP-39: si decolla anche da lì). */
		boolean inLava();
	}

	/** Quello che la sequenza fa fare al pilota. */
	public interface Actions {
		/** I controlli prima del salto: {@code null} se si può saltare, altrimenti la chiave del motivo. */
		@Nullable String checkBeforeJump();

		/**
		 * La direzione del decollo dalla posizione attuale.
		 *
		 * @param startHeight altezza della partenza del volo sopra i piedi: {@link ElytraSettings#TAKEOFF_JUMP_HEIGHT}
		 *                    da terra (apice del salto), 0 nella lava (WP-39, si apre subito)
		 */
		TakeoffPlanner.Plan plan(double startHeight);

		/** Bersaglio di rotazione di questo tick. */
		void aim(float yaw, float pitch);

		/** Salto premuto ({@code true}) o rilasciato in questo tick. */
		void jump(boolean pressed);

		/** Usa un fuoco con la rotazione data; {@code false} se non ce ne sono. */
		boolean useFirework(float yaw, float pitch);

		/** Tasti rilasciati e bersaglio tolto. */
		void release();
	}

	public enum Result {
		/** In corso o in attesa del prossimo tentativo. */
		RUNNING,
		/** In volo nella direzione del decollo: il pilota passa al volo. */
		DONE,
		/** Non si decolla: motivo in {@link #failureKey()}. */
		FAILED
	}

	enum Step {
		/** Controlli e scelta della direzione (inizio di un tentativo). */
		PLAN,
		/** Mira presa: si salta. */
		JUMP,
		/** Salto rilasciato per un tick (l'apertura vuole una pressione nuova). */
		RELEASE,
		/** In aria, si aspetta l'apice (nella lava no: si apre subito). */
		WAIT_APEX,
		/** Nella lava e non a terra (WP-39): salto rilasciato nel tick dei controlli, ora si preme per aprire. */
		LAVA_OPEN,
		/** Salto premuto in aria: si aspetta che l'elytra sia aperta. */
		OPENING,
		/** Razzo usato: la mira resta sulla direzione del decollo. */
		HOLD,
		/** Tra un tentativo fallito e il successivo. */
		RETRY_WAIT,
		DONE,
		FAILED
	}

	/** Chiave del messaggio "decollo non riuscito" dopo l'ultimo tentativo. */
	public static final String KEY_FAILED = "teoe_map.elytra.takeoff.failed";
	/** Tick dopo il salto entro cui il giocatore deve essere in aria. */
	static final int AIRBORNE_TICKS = 5;
	/** Tick dopo la pressione in aria entro cui l'elytra deve essere aperta. */
	static final int OPEN_TICKS = 3;

	private final Actions actions;
	private final boolean firework;
	private Step step = Step.PLAN;
	private float yaw;
	private float pitch;
	private int attempts;
	private int ticks;
	private @Nullable String failureKey;

	public TakeoffSequence(Actions actions) {
		this(actions, true);
	}

	/**
	 * @param firework {@code true}: razzo e mantenimento dopo l'apertura (volo {@code LEGIT}); {@code false}: finito
	 *                 appena l'elytra è aperta (WP-37, volo con la velocità impostata)
	 */
	public TakeoffSequence(Actions actions, boolean firework) {
		this.actions = actions;
		this.firework = firework;
	}

	/** {@code true} dal salto alla fine del mantenimento: il pilota non deve fare altro in questo tick. */
	public boolean inProgress() {
		return switch (this.step) {
			case JUMP, RELEASE, WAIT_APEX, LAVA_OPEN, OPENING, HOLD -> true;
			default -> false;
		};
	}

	/** {@code true} tra un tentativo fallito e il successivo. */
	public boolean waitingToRetry() {
		return this.step == Step.RETRY_WAIT;
	}

	/** Il tentativo in corso, da 1. */
	public int attempt() {
		return this.attempts + 1;
	}

	public @Nullable String failureKey() {
		return this.failureKey;
	}

	Step step() {
		return this.step;
	}

	/** Annullata dal driver: tasti rilasciati e bersaglio tolto subito. */
	public void cancel() {
		if (this.step != Step.DONE && this.step != Step.FAILED) {
			this.actions.release();
			this.step = Step.FAILED;
		}
	}

	public Result tick(PlayerState player) {
		switch (this.step) {
			case PLAN -> {
				if (!player.onGround() && !player.inLava()) {
					// a terra o nella lava si parte; in aria (caduto, saltato da sé) si aspetta
					return Result.RUNNING;
				}
				String reason = this.actions.checkBeforeJump();
				if (reason != null) {
					return this.fail(reason);
				}
				TakeoffPlanner.Plan plan = this.actions.plan(player.inLava() ? 0 : ElytraSettings.TAKEOFF_JUMP_HEIGHT);
				switch (plan.outcome()) {
					case NO_JUMP_SPACE -> {
						return this.fail("teoe_map.elytra.takeoff.no_jump_space");
					}
					case NO_DIRECTION -> {
						return this.fail("teoe_map.elytra.takeoff.no_direction");
					}
					case OK -> {
					}
				}
				this.yaw = plan.yaw();
				this.pitch = plan.pitch();
				this.aim();
				if (player.inLava() && !player.onGround()) {
					// l'apertura vuole una pressione nuova (LocalPlayer.aiStep): un tick rilasciato, poi premuto
					this.actions.jump(false);
					this.step = Step.LAVA_OPEN;
				} else {
					this.step = Step.JUMP;
				}
			}
			case JUMP -> {
				this.aim();
				if (!player.onGround()) {
					return this.failAttempt();
				}
				this.actions.jump(true);
				this.ticks = 0;
				this.step = Step.RELEASE;
			}
			case RELEASE -> {
				this.aim();
				this.actions.jump(false);
				this.ticks++;
				if (!player.onGround()) {
					this.step = Step.WAIT_APEX;
				} else if (this.ticks >= AIRBORNE_TICKS) {
					return this.failAttempt();
				}
			}
			case WAIT_APEX -> {
				this.aim();
				if (player.onGround()) {
					return this.failAttempt();
				}
				// nella lava non si aspetta l'apice: l'elytra si apre anche lì, e aspettando si ricadrebbe
				if (player.inLava() || player.verticalSpeed() <= ElytraSettings.TAKEOFF_OPEN_VY) {
					this.actions.jump(true);
					this.ticks = 0;
					this.step = Step.OPENING;
				} else {
					this.actions.jump(false);
				}
			}
			case LAVA_OPEN -> {
				this.aim();
				this.actions.jump(true);
				this.ticks = 0;
				this.step = Step.OPENING;
			}
			case OPENING -> {
				this.aim();
				this.actions.jump(false);
				if (player.fallFlying()) {
					if (!this.firework) {
						this.step = Step.DONE;
						return Result.DONE;
					}
					if (!this.actions.useFirework(this.yaw, this.pitch)) {
						return this.fail("teoe_map.elytra.no_fireworks");
					}
					this.ticks = 0;
					this.step = Step.HOLD;
				} else if (player.onGround() || ++this.ticks >= OPEN_TICKS) {
					return this.failAttempt();
				}
			}
			case HOLD -> {
				if (!player.fallFlying()) {
					return this.failAttempt();
				}
				if (this.ticks++ >= ElytraSettings.TAKEOFF_HOLD_TICKS) {
					this.step = Step.DONE;
					return Result.DONE;
				}
				this.aim();
			}
			case RETRY_WAIT -> {
				if (--this.ticks <= 0) {
					this.step = Step.PLAN;
					return this.tick(player);
				}
			}
			case DONE -> {
				return Result.DONE;
			}
			case FAILED -> {
				return Result.FAILED;
			}
		}
		return Result.RUNNING;
	}

	private void aim() {
		this.actions.aim(this.yaw, this.pitch);
	}

	private Result failAttempt() {
		this.attempts++;
		if (this.attempts >= ElytraSettings.TAKEOFF_ATTEMPTS) {
			return this.fail(KEY_FAILED);
		}
		this.actions.release();
		this.ticks = ElytraSettings.TAKEOFF_RETRY_DELAY_TICKS;
		this.step = Step.RETRY_WAIT;
		return Result.RUNNING;
	}

	private Result fail(String key) {
		this.actions.release();
		this.failureKey = key;
		this.step = Step.FAILED;
		return Result.FAILED;
	}
}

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

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Il volo della modalità {@link FlightMode#VANILLA} (WP-37), in Java puro: a ogni tick una velocità in linea retta verso
 * il punto più avanti del percorso raggiungibile senza ostacoli, al posto della planata simulata e dei fuochi di
 * {@code ElytraBehavior}. Il mondo arriva come {@link World} (nel gioco raggi del pathfinder e level, nei test un
 * terreno finto).
 * <p>
 * Il punto mirato si sceglie come in {@code solveAngles}: per margine dell'hitbox (il doppio di
 * {@link FlightSettings#MINIMUM_AVOIDANCE}, poi il valore, poi nessuno: 0,4 e 0,2) i nodi
 * da {@code near + 20} indietro, con il secondo margine anche tre punti di ogni tratto (¾, ½, ¼) e senza margine un punto
 * ogni blocco. Il nodo {@code near} viene per ultimo: il giocatore ci è già vicino, e mirarlo con il margine pieno
 * prima dei nodi successivi con un margine minore lo terrebbe fermo nei passaggi stretti. La velocità non supera la
 * distanza dal punto (non si passa oltre una linea non controllata), anche in discesa (WP-40). Il passo del tick passa
 * per le collisioni esatte del gioco ({@link World#collide}): se tocca un blocco si scivola lungo il blocco quando si
 * avanza ancora verso il punto, altrimenti il punto è scartato e si prova il successivo. WP-48: se i raggi dai piedi
 * sono bloccati il punto vale lo stesso quando il passo del tick (con le collisioni, che muovono prima l'asse Y) passa e
 * dalla posizione dopo il passo i raggi arrivano al punto: con la testa a filo della faccia di un blocco (hitbox in piedi
 * dei voli {@code PACKET}) ogni linea retta verso un punto più in basso entrava nel blocco. Senza punto il giocatore resta
 * fermo in aria; il comando dice se per un ostacolo ({@link Command#blocked}, WP-38: dopo un po' {@code ElytraBehavior}
 * ricalcola il percorso) o in attesa dei chunk.
 * <p>
 * Danno da caduta (WP-40): il server accumula la caduta dai nostri pacchetti e la azzera con un pacchetto in salita
 * (vedi {@link #FALL_BUDGET}). Il pilota conta la discesa dall'ultima salita ({@link FallTracker}); un passo che finisce
 * vicino al suolo ({@link World#groundBelow}) non la porta oltre {@link #FALL_BUDGET}: si accorcia o, senza margine,
 * diventa una piccola salita ({@link #RESET_RISE}) che la azzera.
 */
public final class VanillaFlight {
	/** Il mondo visto dal volo. */
	public interface World {
		/**
		 * L'hitbox del giocatore, allargata di {@code margin}, va in linea retta dai piedi {@code start} a {@code dest}
		 * senza toccare blocchi. {@code start} è la posizione attuale o, WP-48, quella dopo il passo del tick.
		 */
		boolean hitboxClear(Vec3 start, Vec3 dest, double margin);

		/** Il chunk è caricato (nel gioco: nel client e, per i raggi del pathfinder, arrivato dal server nel contesto). */
		boolean isChunkLoaded(int chunkX, int chunkZ);

		/**
		 * Lo spostamento che le collisioni lasciano a {@code velocity} dalla posizione attuale, come {@code move} del
		 * gioco ({@code Entity.collideBoundingBox}): uguale a {@code velocity} se il passo non tocca blocchi.
		 */
		Vec3 collide(Vec3 velocity);

		/**
		 * WP-40: l'hitbox del giocatore con i piedi in {@code feet}, allungata in basso di {@code depth}, tocca un blocco
		 * (nel gioco: le collisioni del level, quindi non la lava).
		 */
		boolean groundBelow(Vec3 feet, double depth);
	}

	/**
	 * Le opzioni del volo.
	 *
	 * @param speed            blocchi/tick
	 * @param minimumAvoidance margine dell'hitbox dai blocchi (nel gioco {@link FlightSettings#MINIMUM_AVOIDANCE})
	 * @param chunkMargin      un punto vale solo se i chunk entro questa distanza (in chunk, quadrato) da quelli lungo la
	 *                         linea sono caricati; 0 = solo quelli lungo la linea
	 */
	public record Params(double speed, double minimumAvoidance, int chunkMargin) {
	}

	/**
	 * La velocità di un tick e il punto mirato.
	 *
	 * @param velocity blocchi/tick
	 * @param aim      il punto verso cui si va; {@code null} se fermi senza punto
	 * @param blocked  WP-38: fermi senza punto e almeno un punto aveva i chunk caricati ma è stato scartato da raggi o
	 *                 collisioni (il percorso è bloccato); {@code false} se tutti aspettavano i chunk
	 */
	public record Command(Vec3 velocity, @Nullable Vec3 aim, boolean blocked) {
		/** Fermo in aria in attesa dei chunk (o senza percorso). */
		public static final Command HOVER = new Command(Vec3.ZERO, null, false);
		/** Fermo in aria: i punti con i chunk caricati sono tutti bloccati. */
		public static final Command BLOCKED = new Command(Vec3.ZERO, null, true);

		public Command(Vec3 velocity, @Nullable Vec3 aim) {
			this(velocity, aim, false);
		}
	}

	/**
	 * Discesa dell'atterraggio ({@link #land}), blocchi/tick. Il WP-37 la usava anche nel volo pensando che sopra −0,5
	 * {@code Entity.checkFallDistanceAccumulation} riportasse a 1 la caduta; sul server però quel reset (in
	 * {@code LivingEntity.updateFallFlying}, tick del server) guarda la planata che il server simula con la nostra
	 * rotazione, non i nostri pacchetti, quindi non garantisce niente (WP-40). Il volo non la usa più (vedi
	 * {@link #FALL_BUDGET}); l'atterraggio sì, invariato (GUIDE §19).
	 */
	public static final double MAX_DESCENT = 0.45;
	/**
	 * WP-40: caduta massima, in blocchi, accumulata dall'ultima salita quando un passo può toccare il suolo. Bytecode
	 * 1.21.11: il server accumula la caduta solo dai pacchetti ({@code handleMovePlayer} → {@code doCheckFallDamage} →
	 * {@code checkFallDamage}: {@code fallDistance −= dy} con {@code dy < 0}, danno e azzeramento con {@code onGround});
	 * nello stesso ramo, dopo, un pacchetto accettato con {@code y − lastGoodY > 0} chiama {@code resetFallDistance} (0);
	 * il reset a 1 di {@code checkFallDistanceAccumulation} può solo abbassarla. Quindi la caduta del server non supera
	 * mai la discesa contata dall'ultima salita ({@link FallTracker}); sotto i 3 blocchi di {@code safe_fall_distance}
	 * non c'è danno, 0,5 di margine per gli arrotondamenti ({@code float}) del server.
	 */
	public static final double FALL_BUDGET = 2.5;
	/** WP-40: salita del tick che azzera la caduta sul server, blocchi. */
	static final double RESET_RISE = 0.1;
	/** WP-40: un passo è "vicino al suolo" se l'hitbox alla sua fine, allungata in basso di tanto, tocca un blocco. */
	static final double GROUND_MARGIN = 0.1;
	/**
	 * WP-40: vicino al suolo, con meno margine di caduta di così si sale invece di accorciare il passo (passi minuscoli
	 * farebbero solo perdere tempo).
	 */
	static final double MIN_BUDGET_DESCENT = 0.25;
	/** Nodi guardati dopo il più vicino ({@code solveAngles}: {@code playerNear + 20}). */
	static final int LOOKAHEAD_NODES = 20;
	/** Punti di un tratto provati con il margine intermedio (relaxation 1: {@code interps} senza 1,0). */
	private static final double[] INTERPOLATIONS = {0.75, 0.5, 0.25};
	/** Distanza tra i punti in cui si controlla che il chunk sia caricato lungo la linea verso il punto mirato. */
	static final double CHUNK_SAMPLE_STEP = 8;
	/**
	 * Uno scivolamento lungo un blocco vale se avanza verso il punto almeno di questa frazione del passo voluto; sotto,
	 * il punto si scarta.
	 */
	static final double MIN_SLIDE_PROGRESS = 0.25;
	/** Sotto questa distanza dal punto mirato si è arrivati. */
	private static final double ARRIVED = 1e-3;

	private VanillaFlight() {
	}

	/**
	 * Un tick di volo lungo il percorso.
	 *
	 * @param feet     i piedi del giocatore
	 * @param path     i nodi del percorso
	 * @param near     il nodo più vicino al giocatore
	 * @param complete      il percorso arriva alla destinazione: il suo ultimo nodo è un punto d'arrivo (centro del
	 *                      blocco in orizzontale) e lì ci si ferma
	 * @param fallSinceRise la discesa dall'ultima salita ({@link FallTracker})
	 */
	public static Command fly(Vec3 feet, List<BlockPos> path, int near, boolean complete, Params params, World world,
			double fallSinceRise) {
		if (path.isEmpty()) {
			return Command.HOVER;
		}
		final int last = path.size() - 1;
		near = Math.clamp(near, 0, last);
		final int from = Math.min(near + LOOKAHEAD_NODES, last);
		final Attempts attempts = new Attempts(feet, params, world, fallSinceRise);
		// relaxation 0, 1, 2 di solveAngles; l'ultimo senza margine
		final double[] margins = {2 * params.minimumAvoidance(), params.minimumAvoidance(), 0};
		for (int relaxation = 0; relaxation < margins.length; relaxation++) {
			final double margin = margins[relaxation];
			for (int i = from; i > near && i >= attempts.reachedTract; i--) {
				attempts.tract = i;
				Vec3 dest = point(path, i, complete && i == last);
				Command c = attempts.toward(dest, margin, complete && i == last);
				if (c != null) {
					return c;
				}
				Vec3 dest0 = point(path, i - 1, false);
				if (relaxation == 1) {
					for (double interp : INTERPOLATIONS) {
						Vec3 p = dest.scale(interp).add(dest0.scale(1 - interp));
						if (attempts.behind(p, dest)) {
							break;
						}
						c = attempts.toward(p, margin);
						if (c != null) {
							return c;
						}
					}
				} else if (relaxation == 2) {
					// un punto ogni blocco del tratto, dal fondo (il nodo i è già provato)
					Vec3 delta = dest.subtract(dest0);
					int steps = (int) Math.floor(delta.length());
					Vec3 step = delta.normalize();
					Vec3 p = dest;
					for (int k = 1; k < steps; k++) {
						p = p.subtract(step);
						if (attempts.behind(p, dest)) {
							break;
						}
						c = attempts.toward(p, margin);
						if (c != null) {
							return c;
						}
					}
				}
			}
		}
		if (attempts.reached != null) {
			return attempts.reached;
		}
		Command c = attempts.toward(point(path, near, complete && near == last), 0, complete && near == last);
		if (c != null) {
			return c;
		}
		if (attempts.reached != null) {
			return attempts.reached;
		}
		return attempts.blocked ? Command.BLOCKED : Command.HOVER;
	}

	/** I tentativi di un tick: ricorda se un punto con i chunk caricati è stato scartato (WP-38). */
	private static final class Attempts {
		private final Vec3 feet;
		private final Params params;
		private final World world;
		private final double fallSinceRise;
		boolean blocked;
		/** Il tratto che si sta provando: l'indice del suo nodo finale. */
		int tract;
		/**
		 * WP-156: fermi sul punto intermedio in cui si è già, da usare se con nessun margine se ne raggiunge uno più avanti.
		 */
		@Nullable Command reached;
		/** Il tratto di quel punto; −1 se non c'è. */
		int reachedTract = -1;

		Attempts(Vec3 feet, Params params, World world, double fallSinceRise) {
			this.feet = feet;
			this.params = params;
			this.world = world;
			this.fallSinceRise = fallSinceRise;
		}

		/** Il comando verso {@code dest} se è raggiungibile, altrimenti {@code null}. */
		@Nullable Command toward(Vec3 dest, double margin) {
			return this.toward(dest, margin, false);
		}

		/**
		 * @param arrival {@code dest} è l'arrivo del percorso completo. WP-42: un punto intermedio già raggiunto (il
		 *                giocatore ci sta sopra e nessun punto più avanti è libero) vale come fermo per un ostacolo,
		 *                così dopo {@code HOVER_RECALC_TICKS} il percorso si ricalcola; prima restava fermo lì senza
		 *                ricalcoli fino ai 100 tick senza progressi. WP-156: quel punto però non chiude la ricerca
		 *                ({@link #reached}): con il margine intermedio vinceva sui nodi dopo, raggiungibili solo senza
		 *                margine (soffitto basso), e il volo restava lì a ricalcolare lo stesso percorso
		 */
		@Nullable Command toward(Vec3 dest, double margin, boolean arrival) {
			if (!loadedAlong(this.feet, dest, this.params.chunkMargin(), this.world)) {
				return null;
			}
			final boolean arrived = this.feet.distanceToSqr(dest) < ARRIVED * ARRIVED;
			Command c;
			if (arrived || this.world.hitboxClear(this.feet, dest, margin)) {
				c = this.step(dest);
			} else {
				// WP-48: i raggi dai piedi sono bloccati; il passo del tick con le collisioni del gioco (prima l'asse Y)
				// può passare lo stesso, per esempio con la testa a filo della faccia di un blocco e il punto più in
				// basso: allora vale se dalla posizione dopo il passo i raggi arrivano al punto
				c = this.step(dest);
				if (c != null && !this.clearAfter(c.velocity(), dest, margin)) {
					c = null;
				}
			}
			if (c == null) {
				this.blocked = true;
			} else if (arrived && !arrival) {
				if (this.reached == null) {
					this.reached = new Command(c.velocity(), c.aim(), true);
					this.reachedTract = this.tract;
				}
				this.blocked = true;
				return null;
			}
			return c;
		}

		/**
		 * WP-156: {@code p}, sul tratto che finisce in {@code dest}, non è più avanti del punto già raggiunto: andarci
		 * riporterebbe indietro il giocatore, che al tick dopo tornerebbe qui.
		 */
		boolean behind(Vec3 p, Vec3 dest) {
			return this.tract == this.reachedTract && p.distanceToSqr(dest) >= this.feet.distanceToSqr(dest);
		}

		/** Il passo del tick verso {@code dest} ({@link VanillaFlight#toward}), {@code null} se le collisioni lo fermano. */
		private @Nullable Command step(Vec3 dest) {
			return VanillaFlight.toward(this.feet, dest, this.params.speed(), this.fallSinceRise, this.world);
		}

		/**
		 * WP-48: dalla posizione dopo il passo {@code step} (già controllato dalle collisioni) l'hitbox arriva a
		 * {@code dest} in linea retta. Un passo nullo non stacca il giocatore da niente: no. Un passo che arriva al punto
		 * vale solo senza margine: le collisioni dicono che il passo è libero, non che resta lontano dai blocchi.
		 */
		private boolean clearAfter(Vec3 step, Vec3 dest, double margin) {
			if (step.lengthSqr() < ARRIVED * ARRIVED) {
				return false;
			}
			Vec3 after = this.feet.add(step);
			if (after.distanceToSqr(dest) < ARRIVED * ARRIVED) {
				return margin == 0;
			}
			return this.world.hitboxClear(after, dest, margin);
		}
	}

	/**
	 * Un tick dell'atterraggio: in orizzontale verso il centro di {@code spot}, in discesa di {@link #MAX_DESCENT}. Il
	 * terreno lo trova il movimento del gioco (la colonna sotto il punto è aria, l'ha controllato la ricerca).
	 */
	public static Command land(Vec3 feet, BlockPos spot, double speed) {
		Vec3 center = new Vec3(spot.getX() + 0.5, feet.y, spot.getZ() + 0.5);
		Vec3 horizontal = center.subtract(feet);
		double distance = horizontal.length();
		Vec3 move = distance < ARRIVED ? Vec3.ZERO : horizontal.scale(Math.min(speed, distance) / distance);
		return new Command(new Vec3(move.x, -MAX_DESCENT, move.z), center);
	}

	/** Il punto del nodo {@code i}: come {@code NetherPath.getVec}, o il centro del blocco in orizzontale se è l'arrivo. */
	static Vec3 point(List<BlockPos> path, int i, boolean arrival) {
		BlockPos pos = path.get(i);
		return arrival ? new Vec3(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5)
				: new Vec3(pos.getX(), pos.getY(), pos.getZ());
	}

	/**
	 * I chunk lungo la linea (un punto ogni {@link #CHUNK_SAMPLE_STEP} blocchi e la fine) e quelli entro
	 * {@code chunkMargin} da loro sono caricati.
	 */
	static boolean loadedAlong(Vec3 from, Vec3 to, int chunkMargin, World world) {
		Vec3 delta = to.subtract(from);
		double length = delta.horizontalDistance();
		int samples = (int) Math.ceil(length / CHUNK_SAMPLE_STEP);
		long previous = Long.MIN_VALUE;
		for (int k = 1; k <= samples + 1; k++) {
			Vec3 p = k > samples ? to : from.add(delta.scale(Math.min(1, k * CHUNK_SAMPLE_STEP / length)));
			int cx = Mth.floor(p.x) >> 4;
			int cz = Mth.floor(p.z) >> 4;
			long key = ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
			if (key == previous) {
				continue;
			}
			previous = key;
			for (int dx = -chunkMargin; dx <= chunkMargin; dx++) {
				for (int dz = -chunkMargin; dz <= chunkMargin; dz++) {
					if (!world.isChunkLoaded(cx + dx, cz + dz)) {
						return false;
					}
				}
			}
		}
		return true;
	}

	/**
	 * Il passo verso {@code dest}: la velocità voluta se le collisioni la lasciano intera, lo scivolamento lungo il
	 * blocco se avanza abbastanza ({@link #MIN_SLIDE_PROGRESS}), altrimenti {@code null} (punto scartato). WP-40: in
	 * discesa a piena velocità; se il passo finisce vicino al suolo e porterebbe {@code fallSinceRise} oltre
	 * {@link #FALL_BUDGET}, si accorcia nella stessa direzione fino al margine o, con meno di
	 * {@link #MIN_BUDGET_DESCENT} di margine, diventa una salita di azzeramento ({@link #resetRise}).
	 */
	static @Nullable Command toward(Vec3 feet, Vec3 dest, double speed, double fallSinceRise, World world) {
		Vec3 delta = dest.subtract(feet);
		double distance = delta.length();
		if (distance < ARRIVED) {
			return new Command(Vec3.ZERO, dest);
		}
		Vec3 velocity = delta.scale(Math.min(speed, distance) / distance);
		Vec3 step = step(velocity, delta, distance, world);
		if (step == null) {
			return null;
		}
		if (step.y >= 0 || fallSinceRise - step.y <= FALL_BUDGET || !world.groundBelow(feet.add(step), GROUND_MARGIN)) {
			return new Command(step, dest);
		}
		// vicino al suolo senza margine di caduta: le collisioni non cambiano il segno, quindi velocity.y < step.y < 0
		double budget = FALL_BUDGET - fallSinceRise;
		if (budget >= MIN_BUDGET_DESCENT) {
			Vec3 shorter = step(velocity.scale(budget / -velocity.y), delta, distance, world);
			if (shorter != null) {
				return new Command(shorter, dest);
			}
		}
		Vec3 rise = resetRise(velocity, world);
		return rise == null ? null : new Command(rise, dest);
	}

	/** Le collisioni di {@code velocity}: intera, scivolata se avanza abbastanza verso il punto, o {@code null}. */
	private static @Nullable Vec3 step(Vec3 velocity, Vec3 delta, double distance, World world) {
		Vec3 allowed = world.collide(velocity);
		if (allowed.distanceToSqr(velocity) < 1e-12) {
			return velocity;
		}
		double progress = allowed.dot(delta) / distance;
		return progress >= MIN_SLIDE_PROGRESS * velocity.length() ? allowed : null;
	}

	/**
	 * WP-40: il passo che azzera la caduta sul server: {@link #RESET_RISE} in alto con la parte orizzontale di
	 * {@code velocity}, se no solo in alto; vale se le collisioni lasciano salire almeno metà. {@code null} sotto un
	 * soffitto (il punto si scarta).
	 */
	static @Nullable Vec3 resetRise(Vec3 velocity, World world) {
		for (Vec3 rise : new Vec3[]{new Vec3(velocity.x, RESET_RISE, velocity.z), new Vec3(0, RESET_RISE, 0)}) {
			Vec3 allowed = world.collide(rise);
			if (allowed.y >= RESET_RISE / 2) {
				return allowed;
			}
		}
		return null;
	}

	/**
	 * WP-40: la discesa del giocatore dall'ultima salita, cioè un limite alto della caduta che il server ha accumulato
	 * (vedi {@link #FALL_BUDGET}), misurata sulla posizione vera dei piedi a ogni tick (quella che va nei pacchetti,
	 * dopo collisioni e setback). Prudente in ogni dubbio: all'inizio, dopo un tick saltato o un setback vale almeno
	 * {@link #FALL_BUDGET} (sconosciuta: serve una salita prima di scendere vicino al suolo), la lava non la dimezza.
	 */
	public static final class FallTracker {
		/** Una salita conta sotto questa soglia: il client non manda spostamenti più piccoli di 2·10⁻⁴. */
		static final double MIN_RISE = 1e-3;

		private double fallSinceRise = FALL_BUDGET;
		private double lastY = Double.NaN;
		private long lastTick;

		/**
		 * Un tick del giocatore.
		 *
		 * @param tick     il contatore dei tick del giocatore ({@code tickCount}): un salto vuol dire tick non visti
		 * @param y        la y dei piedi
		 * @param onGround a terra (il server azzera la caduta all'atterraggio)
		 */
		public void update(long tick, double y, boolean onGround) {
			if (onGround) {
				this.fallSinceRise = 0;
			} else if (Double.isNaN(this.lastY) || tick != this.lastTick + 1) {
				this.fallSinceRise = Math.max(this.fallSinceRise, FALL_BUDGET);
			} else {
				double dy = y - this.lastY;
				if (dy > MIN_RISE) {
					this.fallSinceRise = 0;
				} else if (dy < 0) {
					this.fallSinceRise -= dy;
				}
			}
			this.lastY = y;
			this.lastTick = tick;
		}

		/**
		 * Il server ha spostato il giocatore: la posizione precedente non vale più e al tick dopo la caduta vale almeno
		 * {@link #FALL_BUDGET} (il server può non averla azzerata).
		 */
		public void onSetback() {
			this.lastY = Double.NaN;
		}

		public double fallSinceRise() {
			return this.fallSinceRise;
		}
	}
}

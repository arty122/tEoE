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

import java.util.Arrays;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Sceglie la direzione del decollo automatico (WP-34), in Java puro: yaw ogni {@link ElytraSettings#TAKEOFF_YAW_STEP}
 * gradi × pitch di {@link ElytraSettings#TAKEOFF_PITCHES}; vince lo yaw libero più vicino alla direzione del percorso,
 * a parità di yaw il primo pitch libero. Lo spazio lo dà il chiamante ({@link Space}): nel gioco le collisioni del
 * level sul main thread, nei test un terreno finto.
 *
 * <p>Regole:
 * <ul>
 * <li><b>Altezza di partenza</b> (WP-39): sopra i piedi, dove si apre l'elytra. Da terra l'apice del salto
 * ({@link ElytraSettings#TAKEOFF_JUMP_HEIGHT}, {@link #plan(Vec3, List, float, Space)}); nella lava 0: l'elytra si apre
 * subito, senza salto.</li>
 * <li><b>Spazio per il salto</b> (solo con altezza di partenza maggiore di 0): il box del giocatore in piedi
 * ({@value #STANDING_WIDTH} di lato, centrato sui piedi in x/z) da {@code feet.y} a
 * {@code feet.y + }{@link ElytraSettings#TAKEOFF_JUMP_CLEARANCE} deve essere libero, altrimenti
 * {@link Outcome#NO_JUMP_SPACE}. Il fondo del box è alzato di {@value #FLOOR_EPSILON} blocchi perché il blocco sotto i
 * piedi non conti per gli arrotondamenti della quota.</li>
 * <li><b>Candidato libero:</b> l'hitbox in planata (posa {@code FALL_FLYING}: {@value #GLIDE_SIZE} × {@value #GLIDE_SIZE}
 * × {@value #GLIDE_SIZE} in 1.21.11, verificato sul bytecode di {@code Avatar.POSES}), con il fondo all'altezza di
 * partenza ({@code feet.y + startHeight}) e centrata in x/z sul giocatore, si sposta lungo la direzione per
 * {@link ElytraSettings#TAKEOFF_CLEAR_DISTANCE} blocchi a passi uguali di al più {@value #MAX_STEP} blocchi e deve
 * essere libera a ogni passo (passi del box, non raggi). La partenza sta dentro il box del salto, già controllato, o
 * (altezza 0) dove il giocatore è già.</li>
 * <li><b>Margine, in due giri:</b> nel primo giro l'hitbox è allargata di un margine che cresce da 0 alla partenza a
 * {@link FlightSettings#MINIMUM_AVOIDANCE} dopo {@link ElytraSettings#TAKEOFF_AVOIDANCE_RAMP} blocchi (un giocatore
 * accanto a un muro occupa già lo spazio della partenza: con il margine pieno da subito ogni direzione risultava
 * bloccata); se nessun candidato è libero, un secondo giro senza margine (spazi stretti). Vince sempre il primo giro.</li>
 * <li><b>Direzione del percorso:</b> yaw dai piedi al centro in x/z ({@code x + 0,5}, {@code z + 0,5}) del primo nodo a
 * più di {@link ElytraSettings#TAKEOFF_PATH_DIRECTION_DISTANCE} blocchi in orizzontale; se nessun nodo è così lontano
 * l'ultimo nodo, se è a distanza orizzontale maggiore di zero; altrimenti {@code fallbackYaw}.</li>
 * <li><b>Scelta:</b> gli yaw si provano in ordine di distanza angolare (con il giro a 360°) dalla direzione del
 * percorso; vince il primo con almeno un pitch libero, con il primo pitch libero nell'ordine di preferenza. <b>A
 * parità di distanza</b> (direzione a metà tra due candidati, entro {@value #TIE_EPSILON} gradi) vince il candidato
 * con lo yaw maggiore rispetto alla direzione, cioè quello a <b>destra</b> (in Minecraft lo yaw cresce girando a
 * destra).</li>
 * </ul>
 * Convenzioni di Minecraft: yaw 0 = sud (+Z), 90 = ovest (−X); pitch negativo = verso l'alto. Seni e coseni con
 * {@link Math} (non le tabelle di {@code Mth}), così i test sono esatti. Costo: al più 1 + 2 × 108 × 24 chiamate di
 * {@link Space#isFree}, uno o due {@link AABB} per chiamata.
 */
public final class TakeoffPlanner {
	/** Lo spazio attorno al giocatore. */
	@FunctionalInterface
	public interface Space {
		/** {@code true} se il box non tocca blocchi solidi. */
		boolean isFree(AABB box);
	}

	public enum Outcome {
		/** Direzione trovata. */
		OK,
		/** Niente spazio per saltare sopra la testa. */
		NO_JUMP_SPACE,
		/** Nessun candidato libero. */
		NO_DIRECTION
	}

	/** Il risultato: con {@link Outcome#OK} yaw e pitch (gradi di Minecraft) del decollo, altrimenti 0. */
	public record Plan(Outcome outcome, float yaw, float pitch) {
	}

	/** Lato del box del giocatore in piedi. */
	static final double STANDING_WIDTH = 0.6;
	/** Lato dell'hitbox nella posa {@code FALL_FLYING} (larghezza e altezza). */
	static final double GLIDE_SIZE = 0.6;
	/** Passo massimo dell'hitbox lungo la direzione, in blocchi. */
	static final double MAX_STEP = 0.5;
	/** Il fondo del box del salto è alzato di tanto sopra i piedi. */
	static final double FLOOR_EPSILON = 1.0E-3;
	/** Due distanze angolari che differiscono meno di tanto (gradi) sono una parità. */
	static final double TIE_EPSILON = 1.0E-4;

	private TakeoffPlanner() {
	}

	/**
	 * Da terra: partenza all'apice del salto ({@link ElytraSettings#TAKEOFF_JUMP_HEIGHT}) e controllo dello spazio per il
	 * salto.
	 *
	 * @param feet        posizione dei piedi del giocatore a terra
	 * @param path        il percorso del pilota (anche solo il primo segmento)
	 * @param fallbackYaw yaw preferito se nessun nodo del percorso dà una direzione
	 * @param space       le collisioni
	 */
	public static Plan plan(Vec3 feet, List<BlockPos> path, float fallbackYaw, Space space) {
		return plan(feet, ElytraSettings.TAKEOFF_JUMP_HEIGHT, path, fallbackYaw, space);
	}

	/**
	 * @param feet        posizione dei piedi del giocatore
	 * @param startHeight altezza della partenza del volo sopra i piedi: {@link ElytraSettings#TAKEOFF_JUMP_HEIGHT} da
	 *                    terra, 0 nella lava (WP-39: niente salto, quindi niente controllo dello spazio per il salto)
	 * @param path        il percorso del pilota (anche solo il primo segmento)
	 * @param fallbackYaw yaw preferito se nessun nodo del percorso dà una direzione
	 * @param space       le collisioni
	 */
	public static Plan plan(Vec3 feet, double startHeight, List<BlockPos> path, float fallbackYaw, Space space) {
		if (startHeight > 0) {
			double half = STANDING_WIDTH / 2;
			AABB jump = new AABB(feet.x - half, feet.y + FLOOR_EPSILON, feet.z - half,
					feet.x + half, feet.y + ElytraSettings.TAKEOFF_JUMP_CLEARANCE, feet.z + half);
			if (!space.isFree(jump)) {
				return new Plan(Outcome.NO_JUMP_SPACE, 0, 0);
			}
		}

		double glideHalf = GLIDE_SIZE / 2;
		double startY = feet.y + startHeight;
		AABB start = new AABB(feet.x - glideHalf, startY, feet.z - glideHalf,
				feet.x + glideHalf, startY + GLIDE_SIZE, feet.z + glideHalf);

		int steps = (int) Math.ceil(ElytraSettings.TAKEOFF_CLEAR_DISTANCE / MAX_STEP);
		double stepLength = ElytraSettings.TAKEOFF_CLEAR_DISTANCE / steps;
		float[] pitches = ElytraSettings.TAKEOFF_PITCHES;
		int[] yaws = yawOrder(pathYaw(feet, path, fallbackYaw));
		for (double avoidance : new double[] {FlightSettings.MINIMUM_AVOIDANCE, 0}) {
			for (int yaw : yaws) {
				double yawRad = Math.toRadians(yaw);
				double horizontalX = -Math.sin(yawRad);
				double horizontalZ = Math.cos(yawRad);
				for (float pitch : pitches) {
					double pitchRad = Math.toRadians(pitch);
					double cosPitch = Math.cos(pitchRad);
					double stepX = horizontalX * cosPitch * stepLength;
					double stepY = -Math.sin(pitchRad) * stepLength;
					double stepZ = horizontalZ * cosPitch * stepLength;
					if (isSweepFree(start, stepX, stepY, stepZ, steps, stepLength, avoidance, space)) {
						return new Plan(Outcome.OK, yaw, pitch);
					}
				}
			}
		}
		return new Plan(Outcome.NO_DIRECTION, 0, 0);
	}

	/**
	 * {@code true} se il box spostato di 1..{@code steps} passi è libero a ogni passo, allargato di un margine che cresce
	 * fino ad {@code avoidance} lungo {@link ElytraSettings#TAKEOFF_AVOIDANCE_RAMP} blocchi.
	 */
	private static boolean isSweepFree(AABB start, double stepX, double stepY, double stepZ, int steps,
			double stepLength, double avoidance, Space space) {
		for (int i = 1; i <= steps; i++) {
			AABB box = start.move(stepX * i, stepY * i, stepZ * i);
			if (avoidance > 0) {
				box = box.inflate(avoidance * Math.min(1, i * stepLength / ElytraSettings.TAKEOFF_AVOIDANCE_RAMP));
			}
			if (!space.isFree(box)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Lo yaw della direzione del percorso: verso il centro in x/z del primo nodo a più di
	 * {@link ElytraSettings#TAKEOFF_PATH_DIRECTION_DISTANCE} blocchi in orizzontale, altrimenti dell'ultimo nodo se non è
	 * sopra o sotto il giocatore, altrimenti {@code fallbackYaw}.
	 */
	static double pathYaw(Vec3 feet, List<BlockPos> path, float fallbackYaw) {
		if (path == null || path.isEmpty()) {
			return fallbackYaw;
		}
		double minDistanceSq = ElytraSettings.TAKEOFF_PATH_DIRECTION_DISTANCE
				* ElytraSettings.TAKEOFF_PATH_DIRECTION_DISTANCE;
		for (BlockPos node : path) {
			double dx = node.getX() + 0.5 - feet.x;
			double dz = node.getZ() + 0.5 - feet.z;
			if (dx * dx + dz * dz > minDistanceSq) {
				return yawOf(dx, dz);
			}
		}
		BlockPos last = path.get(path.size() - 1);
		double dx = last.getX() + 0.5 - feet.x;
		double dz = last.getZ() + 0.5 - feet.z;
		if (dx * dx + dz * dz > 1.0E-12) {
			return yawOf(dx, dz);
		}
		return fallbackYaw;
	}

	/** Lo yaw di Minecraft dello spostamento orizzontale ({@code dx}, {@code dz}): 0 = +Z, 90 = −X. */
	private static double yawOf(double dx, double dz) {
		return Math.toDegrees(Math.atan2(-dx, dz));
	}

	/**
	 * Gli yaw dei candidati (0, passo, …, 360 − passo) in ordine di distanza angolare da {@code targetYaw}; a parità
	 * prima quello a destra (yaw maggiore rispetto al bersaglio).
	 */
	static int[] yawOrder(double targetYaw) {
		int count = 360 / ElytraSettings.TAKEOFF_YAW_STEP;
		Integer[] order = new Integer[count];
		double[] delta = new double[count];
		for (int i = 0; i < count; i++) {
			order[i] = i;
			delta[i] = wrapDegrees(i * ElytraSettings.TAKEOFF_YAW_STEP - targetYaw);
		}
		Arrays.sort(order, (a, b) -> {
			double da = Math.abs(delta[a]);
			double db = Math.abs(delta[b]);
			if (Math.abs(da - db) > TIE_EPSILON) {
				return Double.compare(da, db);
			}
			return Double.compare(delta[b], delta[a]); // parità: prima il delta positivo, cioè a destra
		});
		int[] yaws = new int[count];
		for (int i = 0; i < count; i++) {
			yaws[i] = order[i] * ElytraSettings.TAKEOFF_YAW_STEP;
		}
		return yaws;
	}

	/** L'angolo in gradi riportato in [−180, 180). */
	private static double wrapDegrees(double degrees) {
		double d = degrees % 360;
		if (d >= 180) {
			d -= 360;
		} else if (d < -180) {
			d += 360;
		}
		return d;
	}
}

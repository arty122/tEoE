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

import net.minecraft.world.phys.AABB;

/**
 * I punti da cui partono i raggi di un'hitbox che si sposta in linea retta (WP-48), in Java puro. Baritone usa gli 8
 * angoli (più il raggio dei piedi): con l'hitbox in planata senza margine (0,6) basta, ma con il margine (0,4 per lato)
 * o con l'hitbox in piedi dei voli {@code PACKET} (1,8) tra due angoli resta più di un blocco e un blocco intero passa
 * tra i raggi (nel dump dell'operatore del 2026-10-25 un glowstone all'altezza della testa). Qui i raggi partono da una
 * griglia sulla superficie della scatola, con passo al massimo {@link #MAX_GAP} per asse, angoli compresi: un blocco
 * che entra nella scatola in movimento attraversa una faccia davanti, e su quella faccia la sua sezione (1 × 1) contiene
 * un punto della griglia.
 */
public final class HitboxRays {
	/** Distanza massima tra due punti vicini della griglia, per asse: sotto 1, nessun blocco passa tra due raggi. */
	public static final double MAX_GAP = 0.9;

	private HitboxRays() {
	}

	/**
	 * I punti della superficie di {@code box} (x, y, z di fila): per ogni asse {@code n + 1} valori equidistanti dal
	 * minimo al massimo, con {@code n} il minimo che tiene il passo sotto {@link #MAX_GAP}, senza i punti interni. Con
	 * una scatola che sta in {@link #MAX_GAP} su ogni asse sono gli 8 angoli.
	 */
	public static double[] surface(AABB box) {
		final int nx = intervals(box.getXsize());
		final int ny = intervals(box.getYsize());
		final int nz = intervals(box.getZsize());
		final int count = (nx + 1) * (ny + 1) * (nz + 1) - (nx - 1) * (ny - 1) * (nz - 1);
		final double[] points = new double[count * 3];
		int p = 0;
		for (int i = 0; i <= nx; i++) {
			for (int j = 0; j <= ny; j++) {
				for (int k = 0; k <= nz; k++) {
					if (i > 0 && i < nx && j > 0 && j < ny && k > 0 && k < nz) {
						continue;
					}
					points[p++] = box.minX + box.getXsize() * i / nx;
					points[p++] = box.minY + box.getYsize() * j / ny;
					points[p++] = box.minZ + box.getZsize() * k / nz;
				}
			}
		}
		return points;
	}

	/** I punti di {@link #surface} spostati di (dx, dy, dz): gli arrivi dei raggi. */
	public static double[] moved(double[] points, double dx, double dy, double dz) {
		final double[] out = new double[points.length];
		for (int p = 0; p < points.length; p += 3) {
			out[p] = points[p] + dx;
			out[p + 1] = points[p + 1] + dy;
			out[p + 2] = points[p + 2] + dz;
		}
		return out;
	}

	private static int intervals(double size) {
		return Math.max(1, (int) Math.ceil(size / MAX_GAP - 1e-9));
	}
}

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

package com.teoe.map.elytra.render;

import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;

/**
 * Istantanea immutabile di quello che il pilota disegna nel mondo (WP-36), come i campi di rendering di
 * {@code ElytraBehavior} di Baritone. La pubblica il pilota a ogni tick in un campo {@code volatile}: il render thread
 * legge sempre uno stato coerente.
 *
 * @param visiblePath    tratto vicino del percorso ({@code visiblePath}: nodi da {@code playerNear − 30} a {@code + 100})
 * @param aimPos         punto mirato ({@code aimPos}), {@code null} se non c'è
 * @param simulationLine traiettoria simulata ({@code simulationLine}): posizioni <b>relative</b> al giocatore, da
 *                       sommare alla sua posizione interpolata al momento del disegno; vuota se non c'è
 * @param clearLines     raggi liberi ({@code clearLines}), vuota se {@code elytraRenderRaytraces} è spento
 * @param blockedLines   raggi bloccati ({@code blockedLines}), vuota se {@code elytraRenderRaytraces} è spento
 */
public record ElytraRenderData(List<BlockPos> visiblePath, @Nullable BlockPos aimPos, List<Vec3> simulationLine,
		List<Line> clearLines, List<Line> blockedLines) {
	/** Niente da disegnare (nessun volo). */
	public static final ElytraRenderData EMPTY = new ElytraRenderData(List.of(), null, List.of(), List.of(), List.of());

	/** Un segmento in coordinate del mondo ({@code Pair<Vec3, Vec3>} di Baritone). */
	public record Line(Vec3 start, Vec3 end) {
	}
}

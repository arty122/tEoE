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

import java.util.List;

/**
 * Blocchi cambiati in un chunk, per {@link NetherPathfinderContext#queueBlockUpdate} (WP-32): al posto del
 * {@code BlockChangeEvent} di Baritone, con lo stato già ridotto a "solido" sul main thread (solido = non aria, come in
 * Baritone).
 *
 * @param chunkX  chunk dei blocchi
 * @param chunkZ  chunk dei blocchi
 * @param changes i blocchi, tutti in quel chunk, in coordinate assolute
 */
public record BlockChanges(int chunkX, int chunkZ, List<Change> changes) {
	public BlockChanges {
		changes = List.copyOf(changes);
	}

	/** Un blocco cambiato: posizione assoluta (immutabile) e se adesso è solido. */
	public record Change(BlockPos pos, boolean solid) {
	}
}

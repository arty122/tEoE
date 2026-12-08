/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.api: l'API pubblica per le altre mod (il resto della mod è
 * GPL-3.0-or-later).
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

package com.teoe.map.api;

/**
 * Punto di ingresso per le mod che usano tEoE Map. Si dichiara nel {@code fabric.mod.json} della mod:
 * <pre>{@code "entrypoints": {
 *   "teoe_map": ["com.example.MyTeoeMapPlugin"]
 * }
 * }</pre>
 * La classe deve avere un costruttore pubblico senza argomenti. {@link #onInitialize} si chiama una volta, all'avvio
 * del client, sul main thread, quando tEoE Map ha finito la sua inizializzazione. Un'eccezione viene loggata e il
 * plugin ignorato, senza crash.
 */
@FunctionalInterface
public interface TeoeMapPlugin {
	/**
	 * @param api l'API già legata al mod id della mod che dichiara l'entrypoint
	 */
	void onInitialize(TeoeMapApi api);
}

/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra (WP-156).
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

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Come si cerca un segmento del percorso (WP-156): normale, o in un altro modo quando la ricerca normale non trova niente. */
public enum SearchMode {
	/**
	 * Con le impostazioni del contesto ({@link ElytraSettings}). Se i cubi da 4 blocchi si esauriscono senza un pezzo
	 * valido prosegue da sola con {@link #TIGHT} ({@code NetherPathfinder.pathFindOrTight}).
	 */
	NORMAL("normale"),
	/** Anche per i passaggi più stretti di 4 blocchi ({@code atLeastX4} falso). */
	TIGHT("passaggi stretti"),
	/** Senza generare il terreno che manca: i chunk sconosciuti sono aria. */
	NO_PREDICTION("senza previsione");

	/** Il nome per il log e la diagnostica. */
	public final String label;

	SearchMode(String label) {
		this.label = label;
	}

	/** I modi da provare in ordine, senza quelli che con queste impostazioni sarebbero uguali alla ricerca normale. */
	static List<SearchMode> sequence(ElytraSettings settings) {
		List<SearchMode> modes = new ArrayList<>(List.of(NORMAL));
		if (!settings.allowTightSpaces()) {
			modes.add(TIGHT);
		}
		if (settings.predictTerrain()) {
			modes.add(NO_PREDICTION);
		}
		return List.copyOf(modes);
	}

	/** {@code atLeastX4} della ricerca. */
	boolean atLeastX4(ElytraSettings settings) {
		return !settings.allowTightSpaces() && this != TIGHT;
	}

	/** Se la ricerca genera i chunk che mancano (solo nel Nether, lo controlla chi cerca). */
	boolean predictTerrain(ElytraSettings settings) {
		return settings.predictTerrain() && this != NO_PREDICTION;
	}

	/** I nomi di {@code modes}, per il log e la diagnostica. */
	static String labels(List<SearchMode> modes) {
		return modes.stream().map(mode -> mode.label).collect(Collectors.joining(", "));
	}
}

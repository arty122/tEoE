package com.teoe.map.classify.scan;

import java.util.List;
import java.util.Objects;

/**
 * Descrizione neutra di un chunk ricevuto (WP-71): dimensione, altezze del level e sezioni dal basso verso l'alto
 * (indice 0 = la sezione che parte da {@code minY}).
 *
 * @param dimension dimensione del level che ha ricevuto il chunk
 * @param minY blocco più basso del level
 * @param maxY blocco più alto valido del level, compreso
 * @param states tabella con cui leggere gli stati delle sezioni
 * @param sections sezioni decodificate, dal basso; se la decodifica si è interrotta sono meno di quelle del level e
 * le mancanti valgono {@link ScanSection#MISSING}
 */
public record ScanChunk(ScanDimension dimension, int minY, int maxY, StateTable states, List<ScanSection> sections) {
	public ScanChunk {
		Objects.requireNonNull(dimension, "dimension");
		Objects.requireNonNull(states, "states");
		sections = List.copyOf(sections);
	}

	/** Sezione con indice {@code index} dal basso; {@link ScanSection#MISSING} se il pacchetto non l'aveva. */
	public ScanSection section(int index) {
		return index >= 0 && index < sections.size() ? sections.get(index) : ScanSection.MISSING;
	}

	/** Numero di sezioni decodificate. */
	public int sectionCount() {
		return sections.size();
	}
}

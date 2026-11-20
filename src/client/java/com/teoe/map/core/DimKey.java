package com.teoe.map.core;

import java.util.Objects;

/** Identificativo di una dimensione, es. {@code minecraft:overworld}. Le dimensioni custom sono supportate. */
public record DimKey(String id) {
	public static final DimKey OVERWORLD = new DimKey("minecraft:overworld");
	public static final DimKey NETHER = new DimKey("minecraft:the_nether");
	public static final DimKey END = new DimKey("minecraft:the_end");

	public DimKey {
		Objects.requireNonNull(id, "id");
		if (id.isBlank()) {
			throw new IllegalArgumentException("DimKey vuota");
		}
	}

	/** Nome della cartella su disco: {@code minecraft:the_nether} → {@code minecraft_the_nether}. */
	public String folderName() {
		return Names.sanitize(id);
	}

	public boolean isNether() {
		return equals(NETHER);
	}
}

package com.teoe.map.classify.scan;

/** Dimensione di un chunk per le regole di {@link ScanRules}: le tre vanilla, tutte le altre sono custom. */
public enum ScanDimension {
	OVERWORLD,
	NETHER,
	END,
	/** Dimensione di un datapack. */
	CUSTOM;

	/** Dall'id della dimensione, per esempio {@code minecraft:the_nether}. */
	public static ScanDimension of(String id) {
		return switch (id) {
			case "minecraft:overworld" -> OVERWORLD;
			case "minecraft:the_nether" -> NETHER;
			case "minecraft:the_end" -> END;
			default -> CUSTOM;
		};
	}
}

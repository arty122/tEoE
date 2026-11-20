package com.teoe.map.compat;

import net.minecraft.world.level.ChunkPos;

/**
 * {@code ChunkPos} nelle versioni di Minecraft (WP-55): dalla 26.1 le coordinate sono metodi ({@code x()},
 * {@code z()}) e {@code asLong} si chiama {@code pack}.
 */
public final class Chunks {
	private Chunks() {
	}

	public static int x(ChunkPos pos) {
		//? if >=26.1 {
		/*return pos.x();
		*///?} else
		return pos.x;
	}

	public static int z(ChunkPos pos) {
		//? if >=26.1 {
		/*return pos.z();
		*///?} else
		return pos.z;
	}

	/** La chiave {@code long} del chunk {@code (x, z)}, uguale in tutte le versioni. */
	public static long asLong(int x, int z) {
		//? if >=26.1 {
		/*return ChunkPos.pack(x, z);
		*///?} else
		return ChunkPos.asLong(x, z);
	}
}

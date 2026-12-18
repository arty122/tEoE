package com.teoe.map.link;

import com.teoe.map.core.CellState;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.OptionalLong;

/**
 * Digest a 64 bit di un tile L0 (WP-114, GUIDE §7.1): serve a capire, alla connessione tra due istanze, quali tile
 * sono diversi e vanno mandati. Java puro.
 * <p>
 * Il digest non è sui dati grezzi ma su una <b>proiezione</b> di 2 bit per cella: <i>piena</i> (stato noto diverso da
 * {@code EMPTY}, id 1..4) e <i>soft</i> (stato {@code SOFT_OLD}). Così le differenze NEW/OLD/OLD_GEN tra due istanze,
 * che il merge tiene di proposito (ogni istanza tiene la sua cella), non rendono diversi i digest; {@code OLD} contro
 * {@code SOFT_OLD} sì, e il merge li riallinea. Gli id riservati (5..15) valgono vuoti, come per la mod
 * ({@code CellState.fromIdOrEmpty}).
 * <p>
 * <b>Formato (stabile: stesso risultato su ogni istanza e versione di Minecraft).</b> La proiezione è di
 * {@value #PROJECTION_BYTES} byte: la cella {@code i} (indice per righe, {@code cellZ * 256 + cellX}, come
 * {@code StateTile}) sta nel byte {@code i >> 2}, bit {@code 2 * (i & 3)} = piena e {@code 2 * (i & 3) + 1} = soft.
 * Il digest sono i primi 8 byte, big-endian, dello SHA-256 della proiezione. Un tile senza celle piene non ha digest.
 * Cambiare proiezione o funzione di hash rende diversi tutti i digest tra versioni della mod (si rimandano tutti i
 * tile alla prima connessione, senza perdere dati).
 */
public final class TileDigest {
	public static final int PROJECTION_BYTES = LinkStore.TILE_CELL_BYTES / 2;

	/** Per ogni byte di celle (due nibble) i 4 bit della proiezione delle sue due celle. */
	private static final byte[] PAIR = new byte[256];

	static {
		for (int b = 0; b < 256; b++) {
			PAIR[b] = (byte) (project(b & 0x0F) | project(b >> 4) << 2);
		}
	}

	private TileDigest() {
	}

	/** I 2 bit di una cella: bit 0 = piena, bit 1 = soft. */
	private static int project(int id) {
		if (id == CellState.SOFT_OLD.id()) {
			return 3;
		}
		return id >= 1 && id < CellState.SOFT_OLD.id() ? 1 : 0;
	}

	/**
	 * La proiezione di un tile L0 ({@link LinkStore#TILE_CELL_BYTES} byte di nibble) in {@code out}
	 * ({@value #PROJECTION_BYTES} byte).
	 *
	 * @return true se il tile ha almeno una cella piena
	 */
	public static boolean project(byte[] cells, byte[] out) {
		check(cells);
		if (out.length != PROJECTION_BYTES) {
			throw new IllegalArgumentException("proiezione di " + out.length + " byte invece di " + PROJECTION_BYTES);
		}
		int any = 0;
		for (int k = 0; k < PROJECTION_BYTES; k++) {
			int p = PAIR[cells[2 * k] & 0xFF] | PAIR[cells[2 * k + 1] & 0xFF] << 4;
			out[k] = (byte) p;
			any |= p;
		}
		return any != 0;
	}

	/** Il digest di un tile L0, o vuoto se il tile non ha celle piene. */
	public static OptionalLong of(byte[] cells) {
		byte[] projection = new byte[PROJECTION_BYTES];
		if (!project(cells, projection)) {
			return OptionalLong.empty();
		}
		return OptionalLong.of(hash(projection));
	}

	/** I primi 8 byte, big-endian, dello SHA-256 di {@code data}. */
	static long hash(byte[] data) {
		byte[] sha;
		try {
			sha = MessageDigest.getInstance("SHA-256").digest(data);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 non disponibile", e); // ogni JVM deve averlo
		}
		long h = 0;
		for (int i = 0; i < Long.BYTES; i++) {
			h = h << 8 | sha[i] & 0xFF;
		}
		return h;
	}

	private static void check(byte[] cells) {
		if (cells.length != LinkStore.TILE_CELL_BYTES) {
			throw new IllegalArgumentException("tile di " + cells.length + " byte invece di " + LinkStore.TILE_CELL_BYTES);
		}
	}
}

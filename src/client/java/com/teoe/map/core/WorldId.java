package com.teoe.map.core;

import java.util.Objects;

/**
 * Identificativo del server o del mondo (SPEC §6.1). L'{@code id} è già sanificato per il filesystem
 * ({@code [a-z0-9._-]+}): usare le factory {@link #ofServer} e {@link #ofSingleplayer}.
 */
public record WorldId(String id) {
	private static final String DEFAULT_PORT = "25565";

	public WorldId {
		Objects.requireNonNull(id, "id");
		if (!Names.isSanitized(id)) {
			throw new IllegalArgumentException("WorldId non sanificato: " + id);
		}
	}

	/**
	 * Multiplayer: indirizzo in minuscolo, con {@code :25565} aggiunto se manca la porta, poi sanificato.
	 * Es. {@code "Play.Example.ORG"} → {@code "play.example.org_25565"}, {@code "2b2t.org:25566"} → {@code "2b2t.org_25566"}.
	 */
	public static WorldId ofServer(String address) {
		String a = address.strip();
		if (a.isEmpty()) {
			throw new IllegalArgumentException("Indirizzo del server vuoto");
		}
		if (!hasPort(a)) {
			a = a + ":" + DEFAULT_PORT;
		}
		return new WorldId(Names.sanitize(a));
	}

	/** Singleplayer: {@code sp_} + nome della cartella del mondo, sanificato. */
	public static WorldId ofSingleplayer(String folder) {
		String f = folder.strip();
		if (f.isEmpty()) {
			throw new IllegalArgumentException("Cartella del mondo vuota");
		}
		return new WorldId("sp_" + Names.sanitize(f));
	}

	public String folderName() {
		return id;
	}

	/** {@code host:port}, {@code [ipv6]:port}; un IPv6 senza parentesi (più di un {@code :}) non ha porta. */
	private static boolean hasPort(String a) {
		if (a.startsWith("[")) {
			return a.contains("]:");
		}
		int colon = a.indexOf(':');
		return colon >= 0 && colon == a.lastIndexOf(':');
	}
}

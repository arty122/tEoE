package com.teoe.map.storage;

import com.teoe.map.core.TileKey;

/**
 * Notifica dei tile modificati (di qualunque livello), per invalidare le texture (WP04).
 * <p>
 * Viene chiamato dal main thread (report) o dal thread di IO (merge di un caricamento, upgrade differiti,
 * {@code rebuildPyramid}), anche mentre lo store tiene il proprio lock interno: l'implementazione dev'essere
 * veloce, thread-safe e non deve attendere il completamento di operazioni dello store.
 * Lo stesso tile può essere notificato più volte di seguito.
 */
@FunctionalInterface
public interface TileChangeListener {
	void tileChanged(TileKey key);
}

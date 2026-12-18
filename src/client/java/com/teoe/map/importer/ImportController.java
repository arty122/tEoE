package com.teoe.map.importer;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapMessages;
import com.teoe.map.core.CellState;
import com.teoe.map.core.WorldId;
import com.teoe.map.session.LinkBinding;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.time.LocalDateTime;

/**
 * Collante dell'import di XaeroPlus (WP-98) con il gioco: un solo import alla volta, nel mondo della sessione attuale
 * ({@link MapSession#storage()}, thread di IO di {@link SessionManager#io()}); il DISCONNECT lo interrompe (come
 * {@code /teoemap fill stop}, con il flush di quello che è già scritto); alla fine un messaggio in chat e il riepilogo
 * nel log. La finestra ({@link XaeroImportScreen}) legge da qui l'import in corso o l'ultimo finito.
 */
public final class ImportController {
	private static volatile @Nullable ImportRunner runner;
	private static volatile @Nullable WorldId runnerWorld;

	private ImportController() {
	}

	/** Chiamato una volta da {@code onInitializeClient}. */
	public static void init() {
		// DISCONNECT può arrivare dal thread di rete: cancel() è thread-safe
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			ImportRunner r = runner;
			if (r != null && !r.isDone()) {
				TeoeMapClient.LOGGER.info("Import da XaeroPlus interrotto dalla disconnessione");
				r.cancel();
			}
		});
	}

	/** {@code true} in un mondo (c'è una sessione della mappa): l'import scrive lì. */
	public static boolean available() {
		return MapSession.current().isPresent();
	}

	/** L'import in corso o l'ultimo finito, se è di {@code world}; {@code null} altrimenti. */
	public static @Nullable ImportRunner runnerFor(WorldId world) {
		ImportRunner r = runner;
		return r != null && world.equals(runnerWorld) ? r : null;
	}

	/** {@code true} se c'è un import in corso (in qualsiasi mondo). */
	public static boolean running() {
		ImportRunner r = runner;
		return r != null && !r.isDone();
	}

	/**
	 * Main thread: avvia l'import nel mondo attuale.
	 *
	 * @return l'import, o {@code null} senza sessione o con un altro import in corso
	 */
	public static @Nullable ImportRunner start(ImportRunner.Options options) {
		MapSession session = MapSession.current().orElse(null);
		if (session == null || running()) {
			return null;
		}
		ImportRunner r = ImportRunner.start(session.storage(), SessionManager.io(), options, LocalDateTime.now());
		runner = r;
		runnerWorld = session.worldId();
		TeoeMapClient.LOGGER.info("Import da XaeroPlus avviato: {} → {} (tutti i database presenti, con il backup)",
				options.folder(), session.worldId().id());
		Minecraft mc = Minecraft.getInstance();
		r.future().whenComplete((result, e) -> mc.execute(() -> finished(result, e)));
		return r;
	}

	/** Main thread: log e messaggio in chat alla fine. */
	private static void finished(@Nullable ImportRunner.Result r, @Nullable Throwable e) {
		if (r == null) {
			TeoeMapClient.LOGGER.error("Import da XaeroPlus fallito", e);
			MapMessages.error(Component.translatable("teoe_map.import.chat.failed", String.valueOf(e)));
			return;
		}
		long written = 0;
		for (ImportRunner.DimResult d : r.dims()) {
			written += d.writtenTotal();
			TeoeMapClient.LOGGER.info("Import da XaeroPlus, {}: {} righe; scritti NEW {}, OLD {}, OLD_GEN {}; già in tEoE "
							+ "{}; scartati N+G {}, N+I {}", d.dim().id(), d.rows(), d.written(CellState.NEW),
					d.written(CellState.OLD), d.written(CellState.OLD_GEN), d.alreadyPresent(), d.discardedNewOldGen(),
					d.discardedNewInverse());
		}
		for (String w : r.warnings()) {
			TeoeMapClient.LOGGER.warn("Import da XaeroPlus: {}", w);
		}
		TeoeMapClient.LOGGER.info("Import da XaeroPlus finito: {} in {} s, backup {}{}", r.phase(),
				r.elapsedNanos() / 1_000_000_000L, r.backup(), r.error() != null ? ", " + r.error() : "");
		if (written > 0 && runnerWorld != null) {
			// WP-117: le celle importate non passano dal sink, la condivisione le manda con una nuova sincronizzazione
			LinkBinding.resync(runnerWorld);
		}
		switch (r.phase()) {
			case DONE -> MapMessages.chat(Component.translatable("teoe_map.import.chat.done", XaeroImportScreen.number(written)));
			case CANCELLED -> MapMessages.chat(Component.translatable("teoe_map.import.chat.cancelled",
					XaeroImportScreen.number(written)));
			default -> MapMessages.error(Component.translatable("teoe_map.import.chat.failed", String.valueOf(r.error())));
		}
	}
}

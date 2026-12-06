package com.teoe.map.highway;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapMessages;
import com.teoe.map.session.SessionManager;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.List;

/**
 * Le highway della mappa (WP-94), lette da {@code config/teoe_map_highways.json} ({@link HighwayFile}) sul thread di IO
 * all'avvio e a ogni JOIN: per vedere le modifiche al file basta rientrare nel mondo. La lista si sostituisce sul main
 * thread e si legge da qualsiasi thread.
 * <p>
 * Al JOIN un file malformato, illeggibile o con voci scartate si segnala in chat (errore), così chi l'ha scritto a mano
 * sa perché le linee non ci sono; i dettagli sono nel log.
 */
public final class Highways {
	private static volatile List<Highway> current = List.of();

	private Highways() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@code SessionManager.init()} (serve il thread di IO). */
	public static void init() {
		reload(false);
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> reload(true));
	}

	/** Le highway da disegnare (vuota finché il file non è letto). */
	public static List<Highway> current() {
		return current;
	}

	private static void reload(boolean report) {
		Path file = FabricLoader.getInstance().getConfigDir().resolve(HighwayFile.FILE_NAME);
		SessionManager.io().submit(() -> HighwayFile.load(file)).thenAccept(loaded ->
				Minecraft.getInstance().execute(() -> {
					current = loaded.highways();
					if (report) {
						report(loaded);
					}
				})).exceptionally(e -> {
					TeoeMapClient.LOGGER.error("Impossibile leggere {}", file, e);
					return null;
				});
	}

	private static void report(HighwayFile.Loaded loaded) {
		switch (loaded.status()) {
			case MALFORMED, UNREADABLE -> MapMessages.error(Component.translatable("teoe_map.highways.unreadable",
					HighwayFile.FILE_NAME));
			case LOADED, CREATED -> {
				if (loaded.discarded() > 0) {
					MapMessages.error(Component.translatable("teoe_map.highways.discarded", loaded.discarded(),
							HighwayFile.FILE_NAME));
				}
			}
		}
	}
}

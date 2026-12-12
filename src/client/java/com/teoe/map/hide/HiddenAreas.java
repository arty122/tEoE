package com.teoe.map.hide;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;

import org.jetbrains.annotations.Nullable;

/**
 * Il collante delle aree nascoste (WP-108): lo {@link HiddenAreaStore} della sessione corrente (aperto al JOIN nella
 * cartella dello storage della sessione, lasciato al DISCONNECT, come {@code Drawings}) e la {@link HiddenMask}
 * pubblicata in un campo {@code volatile}, ricostruita sul main thread a ogni modifica e al caricamento.
 * <p>
 * <b>Prima del caricamento</b> il file si legge in modo asincrono dopo il JOIN: finché non è letto {@link #ready()} è
 * falso e i layer dei chunk, delle celle presunte, dei checkpoint e dei pin non disegnano nulla (la mappa resta vuota
 * per un attimo), così i chunk nascosti non compaiono nei primi istanti.
 * <p>
 * Solo main/render thread, tranne {@link #mask()} (qualsiasi thread).
 */
public final class HiddenAreas {
	private static @Nullable HiddenAreaStore store;
	private static volatile HiddenMask mask = HiddenMask.EMPTY;

	private HiddenAreas() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@code SessionManager.init()}. */
	public static void init() {
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(HiddenAreas::current));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
			store = null;
			mask = HiddenMask.EMPTY;
		}));
	}

	/**
	 * Lo store del mondo della sessione corrente, aperto (e caricato in modo asincrono) al primo uso dopo il JOIN;
	 * {@code null} senza sessione.
	 */
	public static @Nullable HiddenAreaStore current() {
		MapSession session = MapSession.current().orElse(null);
		if (session == null) {
			return null;
		}
		HiddenAreaStore s = store;
		if (s == null || !s.worldId().equals(session.worldId())) {
			HiddenAreaStore opened = HiddenAreaStore.open(session.worldId(), session.storage().root(),
					SessionManager.io(), Minecraft.getInstance());
			mask = HiddenMask.EMPTY;
			opened.addListener(() -> {
				if (store == opened) {
					mask = HiddenMask.of(opened.all());
				}
			});
			opened.loaded().thenRun(() -> TeoeMapClient.LOGGER.info("Aree nascoste di {}: {}", opened.worldId().id(),
					opened.all().size()));
			store = opened;
			s = opened;
		}
		return s;
	}

	/**
	 * {@code true} con lo store della sessione corrente già caricato: da qui la mappa disegna chunk e marker. Senza
	 * sessione {@code false}.
	 */
	public static boolean ready() {
		HiddenAreaStore s = current();
		return s != null && s.isLoaded();
	}

	/** Le aree nascoste del mondo corrente; {@link HiddenMask#EMPTY} senza sessione. Qualsiasi thread. */
	public static HiddenMask mask() {
		return mask;
	}
}

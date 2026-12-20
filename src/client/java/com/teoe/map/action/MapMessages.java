package com.teoe.map.action;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.Client;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.CoordText;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

/**
 * Il punto unico dei messaggi della mappa (WP-50, al posto dei toast): <b>errori e rifiuti in chat</b> in rosso (e nel
 * log), <b>conferme e avanzamenti nell'action bar</b> (il testo sopra la hotbar), gli altri avvisi in chat con il loro
 * colore. La mod non mostra toast né titoli al centro dello schermo. Senza client (test) i metodi non fanno nulla.
 * <p>
 * Un messaggio con un titolo e un dettaglio diventa una riga sola ({@link #withDetail}: "titolo · dettaglio").
 * <p>
 * Con <i>Nascondi coordinate</i> ({@link #coordsHidden()}) chi compone un messaggio con coordinate usa
 * {@link CoordText}: il messaggio arriva già mascherato. Solo main/render thread.
 */
public final class MapMessages {
	private MapMessages() {
	}

	/** Una conferma o un avanzamento nell'action bar; sostituisce il messaggio precedente. */
	public static void info(Component msg) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null) {
			return; // test senza client
		}
		Client.actionBar(msg);
	}

	/** Un errore o un rifiuto: in chat in rosso e nel log ({@code WARN}) con lo stesso testo. */
	public static void error(Component msg) {
		error(msg, msg);
	}

	/**
	 * Come {@link #error(Component)}, con un testo diverso per il log: quello con le coordinate vere quando a schermo
	 * sono nascoste (il log non si maschera).
	 */
	public static void error(Component msg, Component logText) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null) {
			return; // test senza client
		}
		TeoeMapClient.LOGGER.warn("{}", logText.getString());
		chat(msg.copy().withStyle(ChatFormatting.RED));
	}

	/** Un messaggio in chat che non è un errore (pause, ripristino delle code, link di uno screenshot), senza log. */
	public static void chat(Component msg) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null) {
			return; // test senza client
		}
		Client.chat(msg);
	}

	/**
	 * Titolo e dettaglio di un messaggio in una riga ({@code teoe_map.message.with_detail}, "titolo · dettaglio"); solo
	 * il titolo se il dettaglio manca.
	 */
	public static Component withDetail(Component title, @Nullable Component detail) {
		return detail == null ? title : Component.translatable("teoe_map.message.with_detail", title, detail);
	}

	/**
	 * {@code true} con <i>Nascondi coordinate</i> attivo ({@code hideCoords}), letto dalla config a ogni chiamata:
	 * l'opzione ha effetto dal frame dopo. Senza client (test) {@code false}.
	 */
	public static boolean coordsHidden() {
		return Minecraft.getInstance() != null && TeoeMapConfig.get().hideCoords;
	}

	/**
	 * La coordinata {@code v} da mostrare: il numero con il punto delle migliaia (WP-121, {@link CoordText#of}), oppure
	 * {@value CoordText#PLACEHOLDER} con l'opzione attiva. Per i testi dei comandi di debug e del pilota elytra.
	 */
	public static String coord(int v) {
		return CoordText.of(v, coordsHidden());
	}
}

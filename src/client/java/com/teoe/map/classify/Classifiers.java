package com.teoe.map.classify;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.classify.scan.ScanClassifier;

import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;

import java.util.Locale;
import java.util.Objects;

/**
 * Registro del classificatore attivo. I mixin passano sempre da {@link #get()}, così un nuovo classificatore (WP11) si
 * collega con {@link #set} senza toccarli.
 * <p>
 * La scelta iniziale viene dalla proprietà di sistema {@value #PROPERTY}: {@code scan} ({@link ScanClassifier}, il
 * default dal WP-71, anche per un valore sconosciuto), {@code stub} ({@link DebugStubClassifier}) oppure
 * {@code none} (nessuna classificazione).
 */
public final class Classifiers {
	public static final String PROPERTY = "teoe_map.classifier";

	/** Non classifica nulla. */
	public static final ChunkClassifier NONE = new ChunkClassifier() {
		@Override
		public void onChunkData(ClientboundLevelChunkWithLightPacket packet, ClassifyContext ctx) {
		}

		@Override
		public void onBlockUpdate(ClientboundBlockUpdatePacket packet, ClassifyContext ctx) {
		}

		@Override
		public void onSectionUpdate(ClientboundSectionBlocksUpdatePacket packet, ClassifyContext ctx) {
		}

		@Override
		public String toString() {
			return "none";
		}
	};

	private static volatile ChunkClassifier current = NONE;

	private Classifiers() {
	}

	public static ChunkClassifier get() {
		return current;
	}

	public static void set(ChunkClassifier classifier) {
		current = Objects.requireNonNull(classifier, "classifier");
	}

	/** Sceglie il classificatore in base a {@value #PROPERTY}; chiamato all'avvio del client. */
	public static void initFromSystemProperty() {
		String value = System.getProperty(PROPERTY, "scan").strip().toLowerCase(Locale.ROOT);
		switch (value) {
			case "scan" -> set(new ScanClassifier());
			case "stub" -> set(new DebugStubClassifier());
			case "none" -> set(NONE);
			default -> {
				TeoeMapClient.LOGGER.warn("Valore sconosciuto per -D{}: {}; uso scan", PROPERTY, value);
				set(new ScanClassifier());
			}
		}
		TeoeMapClient.LOGGER.info("Classificatore dei chunk: {}", current);
	}
}

package com.teoe.map.classify;

import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;

/**
 * Classificatore dei chunk (SPEC §4.2), sostituibile tramite {@link Classifiers#set}.
 * <p>
 * Tutti i metodi sono chiamati sul main thread, una sola volta per pacchetto, prima che il pacchetto venga applicato
 * al {@code ClientLevel}. Devono essere veloci (SPEC §12): il lavoro pesante va su {@link ClassifyContext#worker()}
 * e i risultati si consegnano a {@link ClassifyContext#sink()}.
 */
public interface ChunkClassifier {
	/** Main thread, PRIMA che il chunk venga inserito nel ClientLevel. Il lavoro pesante va su ctx.worker(). */
	void onChunkData(ClientboundLevelChunkWithLightPacket packet, ClassifyContext ctx);

	void onBlockUpdate(ClientboundBlockUpdatePacket packet, ClassifyContext ctx);

	void onSectionUpdate(ClientboundSectionBlocksUpdatePacket packet, ClassifyContext ctx);
}

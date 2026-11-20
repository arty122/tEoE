package com.teoe.map.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.teoe.map.TeoeMapClient;

import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import java.util.HashMap;
import java.util.Map;

/**
 * Pipeline per disegnare i tile (SPEC §7.3). Con inset 1 è {@link RenderPipelines#GUI_TEXTURED}. Con inset < 1 è la
 * stessa pipeline con il fragment shader {@code teoe_map:core/tile_inset}, che tiene di ogni cella solo il quadrato
 * centrale di lato {@code inset}: le tracce sottili dell'overlay si disegnano con un solo blit per tile e con le
 * stesse texture degli altri layer.
 * <p>
 * <b>Celle piccole:</b> lo shader tiene ogni pixel la cui impronta tocca il quadrato centrale, quindi ogni cella ha
 * almeno un pixel. Quando una cella è sotto i 3 pixel fisici il ritaglio non si distingue più: la cella si disegna
 * intera e opaca (alpha della palette ignorato, resta quello del layer), così la traccia resta leggibile sopra il
 * riempimento del Nether, che è semitrasparente.
 * <p>
 * L'inset entra nello shader come {@code #define}: c'è una pipeline per ogni valore (arrotondato al centesimo),
 * creata al primo uso. Solo render thread.
 */
public final class TilePipelines {
	private static final Map<Integer, RenderPipeline> INSET = new HashMap<>();

	private TilePipelines() {
	}

	/** La pipeline per celle di lato {@code inset} (0 < inset ≤ 1). */
	public static RenderPipeline forInset(float inset) {
		int hundredths = Math.round(inset * 100);
		if (hundredths >= 100) {
			return RenderPipelines.GUI_TEXTURED;
		}
		int key = Math.max(1, hundredths);
		return INSET.computeIfAbsent(key, h -> RenderPipeline.builder(RenderPipelines.GUI_TEXTURED_SNIPPET)
				.withLocation(Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "pipeline/tile_inset_" + h))
				.withFragmentShader(Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "core/tile_inset"))
				.withShaderDefine("TEOE_INSET", h / 100f)
				.build());
	}
}

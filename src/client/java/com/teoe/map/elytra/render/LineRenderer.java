/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Modificato per tEoE Map (2026): IRenderer e le parti di PathRenderer che servono al volo (drawPath, emitPathLine,
 * drawGoal per GoalBlock, drawDankLitGoalBox), dal fork 1.21.11 di Baritone di Meteor, in una sola classe; impostazioni
 * di Baritone come costanti con i loro default; niente IPlayerContext né IEntityRenderManager (coordinate relative
 * alla camera passata da chi disegna); colori RGB al posto di java.awt.Color; snippet delle linee e
 * RenderType.create raggiunti senza accessor mixin (sono accessibili grazie agli access widener transitivi di
 * Fabric API e al nostro); drawPath e drawGoal scrivono in un buffer già aperto (un solo disegno per frame); linee di
 * lunghezza nulla saltate. Dal 2026 (WP-55) le primitive scrivono in un VertexConsumer con la PoseStack.Pose del frame
 * e la pipeline ha le varianti per Minecraft 26.1 e 26.2 (sulla 26.2 non c'è il disegno immediato: il RenderType si
 * passa a submitCustomGeometry).
 */

package com.teoe.map.elytra.render;

import java.util.List;
//? if >=26.1 {
/*import java.util.Optional;
*///?}

import com.mojang.blaze3d.pipeline.BlendFunction;
//? if >=26.1 {
/*import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
*///?}
import com.mojang.blaze3d.pipeline.RenderPipeline;
//? if >=26.2 {
/*import com.mojang.blaze3d.platform.BlendFactor;
import com.mojang.blaze3d.platform.CompareOp;
*///?} elif >=26.1 {
/*import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.platform.DestFactor;
import com.mojang.blaze3d.platform.SourceFactor;
*///?} else {
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.platform.DestFactor;
import com.mojang.blaze3d.platform.SourceFactor;
//?}
//? if <26.2 {
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
//?}
import com.mojang.blaze3d.vertex.PoseStack;
//? if <26.2 {
import com.mojang.blaze3d.vertex.Tesselator;
//?}
import com.mojang.blaze3d.vertex.VertexConsumer;
//? if <26.2 {
import com.mojang.blaze3d.vertex.VertexFormat;
//?}
import com.teoe.map.TeoeMapClient;

import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Linee nel mondo come le disegna Baritone (WP-36): port di {@code IRenderer} (linee e riquadri) e di
 * {@code PathRenderer} ({@code drawPath}, {@code drawGoal} per un {@code GoalBlock}). Solo dal render thread.
 *
 * <p>Uso: {@code setCamera}, {@code startLines}, poi {@code color} e le primitive, infine {@code endLines}; dalla
 * 26.2 (WP-55) le primitive scrivono nel {@code VertexConsumer} che Minecraft passa a {@code submitCustomGeometry} con
 * {@code renderType}. Le coordinate delle primitive {@code emit*} sono relative alla camera; quelle di
 * {@code drawPath}, {@code drawGoalBlock}, {@code emitWorldLine} e {@code emitAABB} sono del mondo.
 */
public final class LineRenderer {
	/** {@code pathRenderLineWidthPixels} di Baritone (default). */
	public static final float PATH_LINE_WIDTH = 5F;
	/** {@code goalRenderLineWidthPixels} di Baritone (default). */
	public static final float GOAL_LINE_WIDTH = 3F;
	/** L'alpha di {@code IRenderer.startLines(Color)}. */
	public static final float DEFAULT_ALPHA = 0.4F;

	//? if >=26.2 {
	/*private static final BlendFunction BLEND = new BlendFunction(
			BlendFactor.SRC_ALPHA,
			BlendFactor.ONE_MINUS_SRC_ALPHA,
			BlendFactor.ONE,
			BlendFactor.ZERO
	);
	*///?} else {
	private static final BlendFunction BLEND = new BlendFunction(
			SourceFactor.SRC_ALPHA,
			DestFactor.ONE_MINUS_SRC_ALPHA,
			SourceFactor.ONE,
			DestFactor.ZERO
	);
	//?}

	// Dalla 26.1 blend e scrittura della profondità stanno in ColorTargetState e DepthStencilState (WP-55).
	private static final RenderPipeline.Snippet LINES_SNIPPET = RenderPipeline.builder(RenderPipelines.LINES_SNIPPET)
			//? if >=26.1 {
			/*.withColorTargetState(new ColorTargetState(BLEND))
			*///?} else {
			.withBlend(BLEND)
			.withDepthWrite(false)
			//?}
			.withCull(false)
			.buildSnippet();

	private static final RenderType LINES_WITH_DEPTH = linesType("teoe_map_elytra_lines_with_depth",
			"pipelines/elytra_lines_with_depth", false);
	private static final RenderType LINES_NO_DEPTH = linesType("teoe_map_elytra_lines_no_depth",
			"pipelines/elytra_lines_no_depth", true);

	// Colore attuale ({@code IRenderer.color}) e posizione della camera ({@code renderPos*}); solo render thread.
	private static float red = 1F;
	private static float green = 1F;
	private static float blue = 1F;
	private static float alpha = DEFAULT_ALPHA;
	private static double camX;
	private static double camY;
	private static double camZ;

	private LineRenderer() {
	}

	private static RenderType linesType(String name, String location, boolean ignoreDepth) {
		RenderPipeline.Builder pipeline = RenderPipeline.builder(LINES_SNIPPET)
				.withLocation(Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, location));
		//? if >=26.1 {
		/*// Senza test di profondità (la vecchia NO_DEPTH_TEST) non c'è uno stato di profondità, come le pipeline
		// "see through" di Minecraft; con il test, LEQUAL senza scrittura.
		pipeline.withDepthStencilState(ignoreDepth ? Optional.empty()
				: Optional.of(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false)));
		*///?} else
		pipeline.withDepthTestFunction(ignoreDepth ? DepthTestFunction.NO_DEPTH_TEST : DepthTestFunction.LEQUAL_DEPTH_TEST);
		RenderSetup.RenderSetupBuilder setup = RenderSetup.builder(pipeline.build());
		//? if <26.2 {
		setup.bufferSize(256);
		//?}
		return RenderType.create(name, setup.createRenderSetup());
	}

	/** La posizione della camera, sottratta dalle coordinate del mondo ({@code renderPosX/Y/Z}). */
	public static void setCamera(Vec3 pos) {
		camX = pos.x;
		camY = pos.y;
		camZ = pos.z;
	}

	/** Il colore delle linee che seguono ({@code glColor}). */
	public static void color(int rgb, float a) {
		red = ((rgb >> 16) & 0xFF) / 255F;
		green = ((rgb >> 8) & 0xFF) / 255F;
		blue = (rgb & 0xFF) / 255F;
		alpha = a;
	}

	//? if >=26.2 {
	/*// Il RenderType delle linee per submitCustomGeometry; con ignoreDepth si vedono attraverso i blocchi.
	public static RenderType renderType(boolean ignoreDepth) {
		return ignoreDepth ? LINES_NO_DEPTH : LINES_WITH_DEPTH;
	}
	*///?} else {
	/** Apre il buffer delle linee ({@code startLines}). */
	public static BufferBuilder startLines() {
		return Tesselator.getInstance().begin(VertexFormat.Mode.LINES, DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH);
	}

	/** Disegna subito il buffer ({@code endLines}); con {@code ignoreDepth} le linee si vedono attraverso i blocchi. */
	public static void endLines(BufferBuilder bufferBuilder, boolean ignoreDepth) {
		MeshData meshData = bufferBuilder.build();
		if (meshData != null) {
			if (ignoreDepth) {
				LINES_NO_DEPTH.draw(meshData);
			} else {
				LINES_WITH_DEPTH.draw(meshData);
			}
		}
	}
	//?}

	/** Una linea in coordinate relative alla camera, con la normale lungo la linea. */
	public static void emitLine(VertexConsumer bufferBuilder, PoseStack.Pose pose, double x1, double y1, double z1,
			double x2, double y2, double z2, float lineWidth) {
		final double dx = x2 - x1;
		final double dy = y2 - y1;
		final double dz = z2 - z1;
		final double mag = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (mag == 0) {
			return; // normale indefinita (in Baritone NaN)
		}
		final double invMag = 1.0 / mag;
		emitLine(bufferBuilder, pose, x1, y1, z1, x2, y2, z2, dx * invMag, dy * invMag, dz * invMag, lineWidth);
	}

	/** Una linea in coordinate relative alla camera, con la normale data. */
	public static void emitLine(VertexConsumer bufferBuilder, PoseStack.Pose pose, double x1, double y1, double z1,
			double x2, double y2, double z2, double nx, double ny, double nz, float lineWidth) {
		bufferBuilder.addVertex(pose, (float) x1, (float) y1, (float) z1).setColor(red, green, blue, alpha)
				.setNormal(pose, (float) nx, (float) ny, (float) nz).setLineWidth(lineWidth);
		bufferBuilder.addVertex(pose, (float) x2, (float) y2, (float) z2).setColor(red, green, blue, alpha)
				.setNormal(pose, (float) nx, (float) ny, (float) nz).setLineWidth(lineWidth);
	}

	/** Una linea in coordinate del mondo ({@code emitLine(…, Vec3, Vec3, …)} senza allocare i vettori). */
	public static void emitWorldLine(VertexConsumer bufferBuilder, PoseStack.Pose pose, double x1, double y1, double z1,
			double x2, double y2, double z2, float lineWidth) {
		emitLine(bufferBuilder, pose, x1 - camX, y1 - camY, z1 - camZ, x2 - camX, y2 - camY, z2 - camZ, lineWidth);
	}

	/** Gli spigoli di un riquadro in coordinate del mondo ({@code emitAABB}). */
	public static void emitAABB(VertexConsumer bufferBuilder, PoseStack.Pose pose, AABB aabb, float lineWidth) {
		final double minX = aabb.minX - camX;
		final double minY = aabb.minY - camY;
		final double minZ = aabb.minZ - camZ;
		final double maxX = aabb.maxX - camX;
		final double maxY = aabb.maxY - camY;
		final double maxZ = aabb.maxZ - camZ;
		// bottom
		emitLine(bufferBuilder, pose, minX, minY, minZ, maxX, minY, minZ, 1.0, 0.0, 0.0, lineWidth);
		emitLine(bufferBuilder, pose, maxX, minY, minZ, maxX, minY, maxZ, 0.0, 0.0, 1.0, lineWidth);
		emitLine(bufferBuilder, pose, maxX, minY, maxZ, minX, minY, maxZ, -1.0, 0.0, 0.0, lineWidth);
		emitLine(bufferBuilder, pose, minX, minY, maxZ, minX, minY, minZ, 0.0, 0.0, -1.0, lineWidth);
		// top
		emitLine(bufferBuilder, pose, minX, maxY, minZ, maxX, maxY, minZ, 1.0, 0.0, 0.0, lineWidth);
		emitLine(bufferBuilder, pose, maxX, maxY, minZ, maxX, maxY, maxZ, 0.0, 0.0, 1.0, lineWidth);
		emitLine(bufferBuilder, pose, maxX, maxY, maxZ, minX, maxY, maxZ, -1.0, 0.0, 0.0, lineWidth);
		emitLine(bufferBuilder, pose, minX, maxY, maxZ, minX, maxY, minZ, 0.0, 0.0, -1.0, lineWidth);
		// corners
		emitLine(bufferBuilder, pose, minX, minY, minZ, minX, maxY, minZ, 0.0, 1.0, 0.0, lineWidth);
		emitLine(bufferBuilder, pose, maxX, minY, minZ, maxX, maxY, minZ, 0.0, 1.0, 0.0, lineWidth);
		emitLine(bufferBuilder, pose, maxX, minY, maxZ, maxX, maxY, maxZ, 0.0, 1.0, 0.0, lineWidth);
		emitLine(bufferBuilder, pose, minX, minY, maxZ, minX, maxY, maxZ, 0.0, 1.0, 0.0, lineWidth);
	}

	/**
	 * Il percorso fra i nodi {@code start} ed {@code end} (esclusivo), come {@code PathRenderer.drawPath} senza
	 * dissolvenza: i segmenti allineati si fondono in una linea ({@link PathLines#mergedEnd}), ognuna disegnata come
	 * {@code emitPathLine} con {@code renderPathAsLine} spento. Il colore è quello attuale.
	 *
	 * @param offset spostamento dei nodi su ogni asse (0,5 = centro del blocco)
	 */
	public static void drawPath(VertexConsumer bufferBuilder, PoseStack.Pose pose, List<BlockPos> positions, int start,
			int end, double offset) {
		for (int i = start, next; i < end - 1; i = next) {
			BlockPos a = positions.get(i);
			next = PathLines.mergedEnd(positions, i, end);
			BlockPos b = positions.get(next);
			emitPathLine(bufferBuilder, pose, a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ(), offset);
		}
	}

	private static void emitPathLine(VertexConsumer bufferBuilder, PoseStack.Pose pose, double x1, double y1, double z1,
			double x2, double y2, double z2, double offset) {
		final double extraOffset = offset + 0.03D;

		double vpX = camX;
		double vpY = camY;
		double vpZ = camZ;

		emitLine(bufferBuilder, pose,
				x1 + offset - vpX, y1 + offset - vpY, z1 + offset - vpZ,
				x2 + offset - vpX, y2 + offset - vpY, z2 + offset - vpZ,
				PATH_LINE_WIDTH
		);
		// renderPathAsLine spento (default di Baritone): il percorso è un nastro sottile alto 0,03.
		emitLine(bufferBuilder, pose,
				x2 + offset - vpX, y2 + offset - vpY, z2 + offset - vpZ,
				x2 + offset - vpX, y2 + extraOffset - vpY, z2 + offset - vpZ,
				PATH_LINE_WIDTH
		);
		emitLine(bufferBuilder, pose,
				x2 + offset - vpX, y2 + extraOffset - vpY, z2 + offset - vpZ,
				x1 + offset - vpX, y1 + extraOffset - vpY, z1 + offset - vpZ,
				PATH_LINE_WIDTH
		);
		emitLine(bufferBuilder, pose,
				x1 + offset - vpX, y1 + extraOffset - vpY, z1 + offset - vpZ,
				x1 + offset - vpX, y1 + offset - vpY, z1 + offset - vpZ,
				PATH_LINE_WIDTH
		);
	}

	/**
	 * Il riquadro di un {@code GoalBlock} in {@code goalPos}, come {@code PathRenderer.drawGoal} con
	 * {@code renderGoalAnimated} acceso (default): due quadrati che oscillano attorno a metà altezza e i quattro
	 * spigoli verticali alti 2 blocchi. Il colore è quello attuale.
	 */
	public static void drawGoalBlock(VertexConsumer bufferBuilder, PoseStack.Pose pose, BlockPos goalPos) {
		double renderPosX = camX;
		double renderPosY = camY;
		double renderPosZ = camZ;
		double y = Mth.cos((float) (((float) ((System.nanoTime() / 100000L) % 20000L)) / 20000F * Math.PI * 2));
		double minX = goalPos.getX() + 0.002 - renderPosX;
		double maxX = goalPos.getX() + 1 - 0.002 - renderPosX;
		double minZ = goalPos.getZ() + 0.002 - renderPosZ;
		double maxZ = goalPos.getZ() + 1 - 0.002 - renderPosZ;
		double y1 = 1 + y + goalPos.getY() - renderPosY;
		double y2 = 1 - y + goalPos.getY() - renderPosY;
		double minY = goalPos.getY() - renderPosY;
		double maxY = minY + 2;
		drawDankLitGoalBox(bufferBuilder, pose, minX, maxX, minZ, maxZ, minY, maxY, y1, y2);
	}

	private static void drawDankLitGoalBox(VertexConsumer bufferBuilder, PoseStack.Pose pose, double minX, double maxX,
			double minZ, double maxZ, double minY, double maxY, double y1, double y2) {
		renderHorizontalQuad(bufferBuilder, pose, minX, maxX, minZ, maxZ, y1, GOAL_LINE_WIDTH);
		renderHorizontalQuad(bufferBuilder, pose, minX, maxX, minZ, maxZ, y2, GOAL_LINE_WIDTH);

		for (double y = minY; y < maxY; y += 16) {
			double max = Math.min(maxY, y + 16);
			emitLine(bufferBuilder, pose, minX, y, minZ, minX, max, minZ, 0.0, 1.0, 0.0, GOAL_LINE_WIDTH);
			emitLine(bufferBuilder, pose, maxX, y, minZ, maxX, max, minZ, 0.0, 1.0, 0.0, GOAL_LINE_WIDTH);
			emitLine(bufferBuilder, pose, maxX, y, maxZ, maxX, max, maxZ, 0.0, 1.0, 0.0, GOAL_LINE_WIDTH);
			emitLine(bufferBuilder, pose, minX, y, maxZ, minX, max, maxZ, 0.0, 1.0, 0.0, GOAL_LINE_WIDTH);
		}
	}

	private static void renderHorizontalQuad(VertexConsumer bufferBuilder, PoseStack.Pose pose, double minX, double maxX,
			double minZ, double maxZ, double y, float lineWidth) {
		if (y != 0) {
			emitLine(bufferBuilder, pose, minX, y, minZ, maxX, y, minZ, 1.0, 0.0, 0.0, lineWidth);
			emitLine(bufferBuilder, pose, maxX, y, minZ, maxX, y, maxZ, 0.0, 0.0, 1.0, lineWidth);
			emitLine(bufferBuilder, pose, maxX, y, maxZ, minX, y, maxZ, -1.0, 0.0, 0.0, lineWidth);
			emitLine(bufferBuilder, pose, minX, y, maxZ, minX, y, minZ, 0.0, 0.0, -1.0, lineWidth);
		}
	}
}

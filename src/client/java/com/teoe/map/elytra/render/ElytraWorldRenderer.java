/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706; disegno dal fork 1.21.11 di Meteor).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.teoe.map.elytra.render;

import java.util.List;

//? if <26.2 {
import com.mojang.blaze3d.vertex.BufferBuilder;
//?}
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.teoe.map.compat.Client;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.elytra.ElytraPathPreview;
import com.teoe.map.elytra.ElytraPilot;
import com.teoe.map.elytra.FlightSettings;

//? if >=26.1 {
/*import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
*///?} else
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
//? if >=26.2 {
/*import net.minecraft.client.renderer.SubmitNodeCollector;
*///?}
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Il volo elytra disegnato nel mondo (WP-36), come {@code ElytraBehavior.onRenderPass} di Baritone: tratto vicino
 * del percorso (rosso), punto mirato (riquadro verde), raggi liberi (verdi) e bloccati (blu), traiettoria simulata
 * ({@code 0x36CCDC}). Senza volo, l'anteprima di {@code /teoemap elytra path} in rosso più trasparente, limitata ai
 * nodi entro la render distance e a {@link #MAX_PREVIEW_NODES}.
 *
 * <p>Si aggancia a {@code END_MAIN} degli eventi di disegno del mondo di Fabric API (fine del passaggio principale,
 * dopo il terreno traslucido): lì la model-view di {@code RenderSystem} contiene già la rotazione della camera, quindi
 * si disegna subito con coordinate relative alla camera e la {@code PoseStack} del contesto. Dalla 26.2 (WP-55) il
 * disegno immediato non c'è più: le stesse linee si consegnano in {@code COLLECT_SUBMITS} con
 * {@code submitCustomGeometry} e Minecraft le disegna con il resto del frame. Si disegna anche con l'HUD nascosto
 * (F1). Solo nel Nether. Render thread: legge le istantanee immutabili pubblicate dal pilota e dall'anteprima.
 */
public final class ElytraWorldRenderer {
	/** Tetto ai nodi dell'anteprima disegnati per frame. */
	public static final int MAX_PREVIEW_NODES = 2000;
	/**
	 * Spostamento dei nodi del percorso: 0 come la chiamata di {@code drawPath} in {@code onRenderPass} (i nodi del
	 * volo sono già i punti verso cui si vola, {@code NetherPath.getVec} non aggiunge 0,5).
	 */
	public static final double PATH_OFFSET = 0.0D;
	/** {@code Color.RED}. */
	public static final int PATH_COLOR = 0xFF0000;
	/** {@code Color.GREEN}. */
	public static final int AIM_COLOR = 0x00FF00;
	/** {@code Color.GREEN}. */
	public static final int CLEAR_COLOR = 0x00FF00;
	/** {@code Color.BLUE}. */
	public static final int BLOCKED_COLOR = 0x0000FF;
	/** Il colore della traiettoria simulata in Baritone. */
	public static final int SIMULATION_COLOR = 0x36CCDC;
	/** Alpha dell'anteprima (il percorso in volo ha {@link LineRenderer#DEFAULT_ALPHA}). */
	public static final float PREVIEW_ALPHA = 0.2F;

	private ElytraWorldRenderer() {
	}

	/** Registra il disegno (da {@code TeoeMapClient}). */
	public static void init() {
		//? if >=26.2 {
		/*LevelRenderEvents.COLLECT_SUBMITS.register(context -> render(context.submitNodeCollector(), context.poseStack()));
		*///?} elif >=26.1 {
		/*LevelRenderEvents.END_MAIN.register(context -> render(context.poseStack()));
		*///?} else
		WorldRenderEvents.END_MAIN.register(context -> render(context.matrices()));
	}

	//? if >=26.2 {
	/*private static void render(SubmitNodeCollector collector, PoseStack stack) {
		Frame frame = Frame.current();
		if (frame != null) {
			collector.submitCustomGeometry(stack, LineRenderer.renderType(FlightSettings.RENDER_IGNORE_DEPTH),
					frame::emit);
		}
	}
	*///?} else {
	private static void render(PoseStack stack) {
		Frame frame = Frame.current();
		if (frame != null) {
			// Un solo buffer per tutto: stesso RenderType (stessa profondità), il colore sta nei vertici.
			BufferBuilder buf = LineRenderer.startLines();
			frame.emit(stack.last(), buf);
			LineRenderer.endLines(buf, FlightSettings.RENDER_IGNORE_DEPTH);
		}
	}
	//?}

	/** Cosa disegnare in questo frame, letto una volta sola dal render thread. */
	private record Frame(ElytraRenderData data, List<BlockPos> preview, boolean drawPath, boolean drawAim,
			boolean drawRays, boolean drawSimulation, boolean drawPreview, Vec3 camera, Vec3 playerPos,
			int renderDistanceChunks) {

		/** {@code null} se non c'è niente da disegnare (fuori dal Nether, senza volo né anteprima, tutto spento). */
		static Frame current() {
			Minecraft mc = Minecraft.getInstance();
			ClientLevel level = mc.level;
			LocalPlayer player = mc.player;
			if (level == null || player == null || level.dimension() != Level.NETHER) {
				return null;
			}
			FlightSettings settings = FlightSettings.fromConfig(TeoeMapConfig.get());
			ElytraPilot pilot = ElytraPilot.get();
			ElytraRenderData data = pilot.renderData();
			boolean flying = data != ElytraRenderData.EMPTY;
			List<BlockPos> preview = flying || !pilot.path().isEmpty() ? List.of() : ElytraPathPreview.path();

			boolean drawPath = settings.renderPath() && data.visiblePath().size() > 1;
			boolean drawAim = settings.renderPath() && data.aimPos() != null;
			boolean drawRays = settings.renderRaytraces()
					&& (!data.clearLines().isEmpty() || !data.blockedLines().isEmpty());
			boolean drawSimulation = settings.renderSimulation() && data.simulationLine().size() > 1;
			boolean drawPreview = settings.renderPath() && preview.size() > 1;
			if (!drawPath && !drawAim && !drawRays && !drawSimulation && !drawPreview) {
				return null;
			}
			// Posizione interpolata del giocatore per la traiettoria simulata, come in onRenderPass.
			Vec3 playerPos = drawSimulation
					? player.getPosition(mc.getDeltaTracker().getGameTimeDeltaPartialTick(false))
					: Vec3.ZERO;
			return new Frame(data, preview, drawPath, drawAim, drawRays, drawSimulation, drawPreview,
					Client.mainCamera().position(), playerPos, mc.options.getEffectiveRenderDistance());
		}

		/** Le linee del frame in {@code buf}, in coordinate relative alla camera. */
		void emit(PoseStack.Pose pose, VertexConsumer buf) {
			LineRenderer.setCamera(camera);
			if (drawPath) {
				List<BlockPos> path = data.visiblePath();
				LineRenderer.color(PATH_COLOR, LineRenderer.DEFAULT_ALPHA);
				LineRenderer.drawPath(buf, pose, path, 0, path.size(), PATH_OFFSET);
			}
			if (drawAim) {
				LineRenderer.color(AIM_COLOR, LineRenderer.DEFAULT_ALPHA);
				LineRenderer.drawGoalBlock(buf, pose, data.aimPos());
			}
			if (drawRays) {
				LineRenderer.color(CLEAR_COLOR, LineRenderer.DEFAULT_ALPHA);
				emitLines(buf, pose, data.clearLines());
				LineRenderer.color(BLOCKED_COLOR, LineRenderer.DEFAULT_ALPHA);
				emitLines(buf, pose, data.blockedLines());
			}
			if (drawSimulation) {
				LineRenderer.color(SIMULATION_COLOR, LineRenderer.DEFAULT_ALPHA);
				// Posizioni relative al giocatore, sommate alla sua posizione interpolata come in onRenderPass.
				Vec3 offset = playerPos;
				List<Vec3> line = data.simulationLine();
				for (int i = 0; i < line.size() - 1; i++) {
					Vec3 src = line.get(i);
					Vec3 dst = line.get(i + 1);
					LineRenderer.emitWorldLine(buf, pose, src.x + offset.x, src.y + offset.y, src.z + offset.z,
							dst.x + offset.x, dst.y + offset.y, dst.z + offset.z, LineRenderer.PATH_LINE_WIDTH);
				}
			}
			if (drawPreview) {
				LineRenderer.color(PATH_COLOR, PREVIEW_ALPHA);
				ElytraWorldRenderer.drawPreview(buf, pose, preview, camera, renderDistanceChunks);
			}
		}
	}

	private static void emitLines(VertexConsumer buf, PoseStack.Pose pose, List<ElytraRenderData.Line> lines) {
		for (int i = 0; i < lines.size(); i++) {
			ElytraRenderData.Line l = lines.get(i);
			LineRenderer.emitWorldLine(buf, pose, l.start().x, l.start().y, l.start().z, l.end().x, l.end().y,
					l.end().z, LineRenderer.PATH_LINE_WIDTH);
		}
	}

	/** L'anteprima: i tratti di nodi consecutivi entro la render distance, al massimo {@link #MAX_PREVIEW_NODES}. */
	private static void drawPreview(VertexConsumer buf, PoseStack.Pose pose, List<BlockPos> preview, Vec3 camera,
			int renderDistanceChunks) {
		double maxDist = renderDistanceChunks * 16.0;
		double maxDistSq = maxDist * maxDist;
		int budget = MAX_PREVIEW_NODES;
		int from = 0;
		long run;
		while ((run = PathLines.nextRun(preview, from, camera.x, camera.z, maxDistSq, budget)) != PathLines.NO_RUN) {
			int start = PathLines.runStart(run);
			int end = PathLines.runEnd(run);
			LineRenderer.drawPath(buf, pose, preview, start, end, PATH_OFFSET);
			budget -= end - start;
			from = end;
		}
	}
}

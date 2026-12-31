/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra (WP-42; WP-156: tipo d'aria e tentativi del
 * segmento successivo).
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

package com.teoe.map.elytra;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * La fotografia del pilota per capire un blocco in volo (WP-42, {@code /teoemap elytra dump}): giocatore, stato del
 * pilota, percorso attuale e percorsi sostituiti ({@link ElytraTrace}), messaggi recenti e i blocchi attorno al
 * giocatore come li vedono il gioco (stato, collisione, scalabile) e il pathfinder (solido o aria). La raccolta gira sul
 * main thread ({@link #capture}); la scrittura del file la fa chi chiama, sul thread di IO. Formato JSON con
 * {@code version}, pensato per essere letto da una persona: nodi e blocchi sono righe di testo.
 */
public final class ElytraDump {
	public static final int VERSION = 1;
	/** Raggio di default dei blocchi attorno al giocatore (cubo di lato {@code 2r + 1}). */
	public static final int DEFAULT_RADIUS = 4;
	public static final int MAX_RADIUS = 8;

	private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT);

	/** Come il pathfinder vede un blocco. */
	enum Pathfinder {
		SOLID("S"), AIR("A"),
		/** Il contesto non ha il chunk vero (previsione o niente). */
		NO_CHUNK("nochunk"),
		/** Nessun contesto o read lock occupato. */
		UNKNOWN("?");

		final String id;

		Pathfinder(String id) {
			this.id = id;
		}
	}

	private ElytraDump() {
	}

	/** Il nome del file: {@code elytra-yyyyMMdd-HHmmss.json}. */
	public static String fileName(LocalDateTime time) {
		return "elytra-" + FILE_TIME.format(time) + ".json";
	}

	/**
	 * Raccoglie tutto (main thread). {@code null} senza giocatore o level.
	 *
	 * @param radius raggio del cubo di blocchi attorno al giocatore, 0..{@link #MAX_RADIUS}
	 */
	public static @Nullable JsonObject capture(int radius) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		ClientLevel level = mc.level;
		if (player == null || level == null) {
			return null;
		}
		long now = System.currentTimeMillis();
		ElytraPilot pilot = ElytraPilot.get();
		ElytraBehavior behavior = pilot.behavior();
		NetherPathfinderContext context = ElytraWorld.current();

		JsonObject root = new JsonObject();
		root.addProperty("version", VERSION);
		root.addProperty("time", LocalDateTime.now().toString());
		root.addProperty("nowMillis", now);
		root.addProperty("dimension", level.dimension().identifier().toString());
		root.add("player", player(player, pilot, level));
		root.add("pilot", pilot(pilot, behavior));
		root.add("path", behavior == null ? null : path(behavior));
		root.add("previousPaths", previousPaths(pilot.trace.paths(), now));
		root.add("events", events(pilot.trace.events(), now));
		root.add("previewPath", nodes(ElytraPathPreview.path()));

		boolean locked = context != null && context.tryAcquireReadLock();
		try {
			JsonObject pf = new JsonObject();
			pf.addProperty("context", context != null);
			pf.addProperty("readLock", locked);
			root.add("pathfinder", pf);
			root.add("blocks", blocks(level, player.blockPosition(), Math.clamp(radius, 0, MAX_RADIUS),
					locked ? context : null));
		} finally {
			if (locked) {
				context.releaseReadLock();
			}
		}
		return root;
	}

	private static JsonObject player(LocalPlayer player, ElytraPilot pilot, ClientLevel level) {
		JsonObject o = new JsonObject();
		o.addProperty("pos", vec(player.position()));
		o.addProperty("velocity", vec(player.getDeltaMovement()));
		o.addProperty("yaw", player.getYRot());
		o.addProperty("pitch", player.getXRot());
		o.addProperty("blockPos", pos(player.blockPosition()));
		o.addProperty("pilotFeet", pos(ElytraWorld.playerFeet(player)));
		// WP-156: i blocchi d'aria non sono nell'elenco dei blocchi, ma il loro tipo conta (aria o cave air)
		o.addProperty("feetBlock", block(level, player.blockPosition()));
		o.addProperty("eyesBlock", block(level, BlockPos.containing(player.getEyePosition())));
		AABB box = player.getBoundingBox();
		o.addProperty("box", vec(new Vec3(box.minX, box.minY, box.minZ)) + " → " + vec(new Vec3(box.maxX, box.maxY, box.maxZ)));
		o.addProperty("onGround", player.onGround());
		o.addProperty("fallFlying", player.isFallFlying());
		o.addProperty("pilotFlying", pilot.isFlying(player));
		o.addProperty("inLava", player.isInLava());
		o.addProperty("onClimbable", player.onClimbable());
		o.addProperty("insideNonColliding", ElytraBehavior.insideNonColliding(level, box));
		o.addProperty("horizontalCollision", player.horizontalCollision);
		o.addProperty("verticalCollision", player.verticalCollision);
		ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
		o.addProperty("chest", chest.isEmpty() ? "vuoto"
				: chest.getItem() + " " + (chest.getMaxDamage() - chest.getDamageValue()) + "/" + chest.getMaxDamage());
		return o;
	}

	private static JsonObject pilot(ElytraPilot pilot, @Nullable ElytraBehavior behavior) {
		JsonObject o = new JsonObject();
		o.addProperty("status", pilot.status().name());
		o.addProperty("state", pilot.state.name());
		o.addProperty("flightMode", pilot.settings().flightMode().name());
		o.addProperty("flightSpeed", pilot.settings().flightSpeed());
		o.addProperty("packetGlide", pilot.packetGlideActive());
		o.addProperty("takeoff", pilot.takeoffInProgress());
		BlockPos landing = pilot.landingSpot();
		o.addProperty("landingSpot", landing == null ? null : pos(landing));
		o.addProperty("behavior", behavior != null);
		return o;
	}

	private static JsonObject path(ElytraBehavior behavior) {
		ElytraBehavior.PathManager pm = behavior.pathManager;
		JsonObject o = new JsonObject();
		o.addProperty("createdBy", pm.createdBy());
		o.addProperty("near", pm.getNear());
		o.addProperty("complete", pm.isComplete());
		o.addProperty("recalculating", pm.isRecalculating());
		o.addProperty("lastNodeToDestination", Math.round(pm.lastNodeToDestination()));
		o.add("failedSegmentModes", modes(pm.failedSegmentModes()));
		o.addProperty("ticksNearUnchanged", pm.ticksNearUnchanged());
		o.addProperty("blockedHoverTicks", pm.blockedHoverTicks());
		BlockPos aim = behavior.aimPos();
		o.addProperty("aim", aim == null ? null : pos(aim));
		o.addProperty("destination", behavior.destination == null ? null : pos(behavior.destination));
		o.add("nodes", nodes(pm.getPath()));
		return o;
	}

	/** WP-156: i modi di cercare il segmento successivo già falliti dall'ultimo nodo, in ordine. */
	static JsonArray modes(List<SearchMode> modes) {
		JsonArray a = new JsonArray();
		for (SearchMode mode : modes) {
			a.add(mode.label);
		}
		return a;
	}

	/** I percorsi sostituiti, dal più recente. */
	static JsonArray previousPaths(List<ElytraTrace.PathEntry> entries, long now) {
		JsonArray a = new JsonArray();
		for (int i = entries.size() - 1; i >= 0; i--) {
			ElytraTrace.PathEntry e = entries.get(i);
			JsonObject o = new JsonObject();
			o.addProperty("createdBy", e.createdBy());
			o.addProperty("createdAgoMs", now - e.createdMillis());
			o.addProperty("replacedBy", e.replacedBy());
			o.addProperty("replacedAgoMs", now - e.replacedMillis());
			o.addProperty("near", e.near());
			o.add("nodes", nodes(e.nodes()));
			a.add(o);
		}
		return a;
	}

	/** I messaggi come righe {@code "-1234 ms ×3 messaggio"}, dal più recente. */
	static JsonArray events(List<ElytraTrace.Event> events, long now) {
		JsonArray a = new JsonArray();
		for (int i = events.size() - 1; i >= 0; i--) {
			ElytraTrace.Event e = events.get(i);
			String when = "-" + (now - e.lastMillis()) + " ms";
			if (e.count() > 1) {
				when += " ×" + e.count() + " (dal -" + (now - e.firstMillis()) + " ms)";
			}
			a.add(when + " " + e.message());
		}
		return a;
	}

	/** I nodi come righe {@code "x y z"}. */
	static JsonArray nodes(List<BlockPos> nodes) {
		JsonArray a = new JsonArray();
		for (BlockPos p : nodes) {
			a.add(pos(p));
		}
		return a;
	}

	private static String block(ClientLevel level, BlockPos p) {
		return BlockStateParser.serialize(level.getBlockState(p));
	}

	private static JsonObject blocks(ClientLevel level, BlockPos center, int radius,
									 @Nullable NetherPathfinderContext context) {
		JsonObject o = new JsonObject();
		o.addProperty("center", pos(center));
		o.addProperty("radius", radius);
		o.addProperty("legend", "x y z blocco coll=collisione climb=scalabile pf=pathfinder (S solido, A aria, "
				+ "nochunk chunk non arrivato, ? sconosciuto); DIFF = pathfinder e collisioni non d'accordo");
		JsonArray lines = new JsonArray();
		for (BlockPos p : BlockPos.betweenClosed(center.offset(-radius, -radius, -radius), center.offset(radius, radius, radius))) {
			BlockState state = level.getBlockState(p);
			Pathfinder pf = context == null ? Pathfinder.UNKNOWN
					: !context.hasChunk(p.getX() >> 4, p.getZ() >> 4) ? Pathfinder.NO_CHUNK
					: context.passable(p.getX(), p.getY(), p.getZ()) ? Pathfinder.AIR : Pathfinder.SOLID;
			if (state.isAir() && pf != Pathfinder.SOLID) {
				continue;
			}
			lines.add(blockLine(p, BlockStateParser.serialize(state), !state.getCollisionShape(level, p).isEmpty(),
					state.is(BlockTags.CLIMBABLE), pf));
		}
		o.add("entries", lines);
		return o;
	}

	/** Una riga dei blocchi; {@code DIFF} se il pathfinder lo vede solido senza collisione o aria con collisione. */
	static String blockLine(BlockPos p, String state, boolean collision, boolean climbable, Pathfinder pf) {
		boolean diff = (pf == Pathfinder.SOLID && !collision) || (pf == Pathfinder.AIR && collision);
		return pos(p) + " " + state + " coll=" + (collision ? 1 : 0) + " climb=" + (climbable ? 1 : 0) + " pf=" + pf.id
				+ (diff ? " DIFF" : "");
	}

	static String pos(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}

	static String vec(Vec3 v) {
		return String.format(Locale.ROOT, "%.3f %.3f %.3f", v.x, v.y, v.z);
	}
}

/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706).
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

package com.teoe.map.elytra.look;

import com.teoe.map.compat.LevelEvents;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.entity.LivingEntity;

import org.jetbrains.annotations.Nullable;

import java.util.function.Supplier;

/**
 * Le rotazioni del pilota elytra (WP-33): la parte di {@code LookBehavior} di Baritone che serve al volo, con il
 * <b>free look</b>. Il pilota imposta un bersaglio per tick ({@link #updateTarget}); i mixin lo applicano:
 * <ol>
 * <li>{@code LivingEntity.updateFallFlyingMovement} prima di {@code getLookAngle()} → {@link #onPreFallFlyingMove}:
 * la fisica dell'elytra usa {@code aim().peekRotation(bersaglio)}; dopo {@code move} in {@code travelFallFlying} →
 * {@link #onPostFallFlyingMove}: torna la rotazione della telecamera;</li>
 * <li>{@code LocalPlayer.tick} dopo {@code AbstractClientPlayer.tick()}, prima di {@code sendPosition} →
 * {@link #onPlayerTickPre}: il server riceve la rotazione del pilota ({@code PlayerUpdateEvent} PRE);</li>
 * <li>{@code Minecraft.tick} dopo {@code ClientLevel.tickEntities()} → {@link #onEntitiesTicked}: in modalità
 * {@code SERVER} (free look) torna la telecamera, in {@code CLIENT} resta la rotazione del pilota; il bersaglio del
 * tick si consuma ({@code PlayerUpdateEvent} POST). I fuochi attaccati al giocatore fanno tick dentro
 * {@code tickEntities}, quindi vedono ancora la rotazione del pilota.</li>
 * </ol>
 * La rotazione "precedente" dell'aim processor è quella inviata al server ({@link #playerRotations()}, da
 * {@link #onPacketSent}), come {@code getEffectiveRotation} con {@code freeLook} di Baritone.
 * <p>
 * Differenza da Baritone: la rotazione della telecamera si salva una volta per tick, al primo hook che la cambia, e si
 * ripristina quella (Baritone ripristina l'originale di ogni evento). In un tick normale è la stessa cosa; con Baritone
 * installato insieme, i suoi mixin sugli stessi punti non possono farci "ricordare" come telecamera una rotazione del
 * pilota. Lo smoothing di Baritone ({@code elytraSmoothLook}, spento di default) non c'è.
 * <p>
 * Solo main thread, salvo {@link #onPacketSent} e {@link #playerRotations()}.
 */
public final class RotationControl {
	/** Come {@code Target.Mode} di Baritone in volo: {@code SERVER} con il free look, {@code CLIENT} senza. */
	private enum Mode {
		CLIENT,
		SERVER
	}

	private static final AimProcessor AIM = new AimProcessor(RotationControl::playerRotations,
			RotationControl::sensitivity);

	/** Il bersaglio del tick corrente; {@code null}: nessun effetto. */
	private static @Nullable Rotation target;
	/** Il bersaglio del tick precedente, se quel tick ne aveva uno; lo ripete {@link #holdLastTarget()}. */
	private static @Nullable Rotation lastTarget;
	private static Mode mode = Mode.SERVER;
	/** L'ultima rotazione inviata al server in un pacchetto di movimento; {@code null} se non nota. */
	private static volatile @Nullable Rotation serverRotation;
	/** La rotazione della telecamera, salvata al primo hook del tick che la cambia; {@code null} se nessuno l'ha fatto. */
	private static @Nullable Rotation camera;
	/** {@link #onPlayerTickPre} ha impostato la rotazione in questo tick (il {@code prevRotation} di Baritone). */
	private static boolean appliedPre;
	/** {@link #onPreFallFlyingMove} ha impostato la rotazione e il {@code move} non è ancora finito. */
	private static boolean inFallFlyingMove;

	private RotationControl() {
	}

	/**
	 * Chiamato una volta da {@code onInitializeClient}, <b>prima</b> di registrare il tick del pilota: Fabric chiama i
	 * listener nell'ordine di registrazione e l'aim processor va avanzato prima che il pilota calcoli la soluzione
	 * (come {@code LookBehavior} prima dei processi in Baritone).
	 */
	public static void init() {
		ClientTickEvents.START_CLIENT_TICK.register(client -> {
			if (client.player != null && client.level != null) {
				AIM.tick();
			}
		});
		LevelEvents.registerAfterLevelChange((client, level) -> reset());
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(RotationControl::reset));
	}

	/** L'aim processor globale; la simulazione del volo ne usa un {@code fork()}. */
	public static ITickableAimProcessor aim() {
		return AIM;
	}

	/**
	 * Il bersaglio del tick corrente (da chiamare a ogni tick in cui il pilota guida: si consuma alla fine del tick).
	 *
	 * @param freeLook {@code true}: solo fisica e server vedono il bersaglio, la telecamera resta libera
	 */
	public static void updateTarget(Rotation rotation, boolean freeLook) {
		target = rotation;
		mode = freeLook ? Mode.SERVER : Mode.CLIENT;
	}

	/** Toglie il bersaglio; se il tick l'aveva già applicato, la telecamera torna comunque a fine tick. */
	public static void clearTarget() {
		target = null;
		lastTarget = null;
	}

	/**
	 * Se in questo tick non c'è ancora un bersaglio, ripete quello del tick precedente (se c'era). Con il free look un
	 * tick senza bersaglio fa planare la fisica dell'elytra verso la telecamera: in {@code LEGIT} succedeva a ogni tick
	 * con il contesto del pathfinder occupato da una scrittura (impacchettamento dei chunk nuovi, culling) o senza
	 * soluzione. Senza free look la rotazione del giocatore resta quella dell'ultimo bersaglio: così i due casi si
	 * comportano allo stesso modo. I tick ripetuti di fila continuano finché il pilota non imposta un bersaglio nuovo.
	 *
	 * @return {@code true} se ha ripetuto il bersaglio precedente
	 */
	public static boolean holdLastTarget() {
		if (target != null || lastTarget == null) {
			return false;
		}
		target = lastTarget;
		return true;
	}

	public static boolean hasTarget() {
		return target != null;
	}

	/**
	 * L'ultima rotazione inviata al server; se non nota, quella del giocatore (o zero senza giocatore). Da qualsiasi
	 * thread: il solver la legge attraverso l'aim processor.
	 */
	public static Rotation playerRotations() {
		Rotation sent = serverRotation;
		if (sent != null) {
			return sent;
		}
		LocalPlayer player = Minecraft.getInstance().player;
		return player == null ? new Rotation(0, 0) : rotationOf(player);
	}

	/**
	 * Esegue {@code action} con yaw e pitch del giocatore uguali a {@code rotation} e poi li ripristina: per i pacchetti
	 * che portano la rotazione del giocatore (in 1.21.11 {@code ServerboundUseItemPacket}, che il server applica).
	 */
	public static <T> T withRotation(Rotation rotation, Supplier<T> action) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null) {
			return action.get();
		}
		Rotation saved = rotationOf(player);
		set(player, rotation);
		try {
			return action.get();
		} finally {
			set(player, saved);
		}
	}

	// ------------------------------------------------------------------ hook dei mixin

	/** {@code LivingEntity.updateFallFlyingMovement}, prima di {@code getLookAngle()}. */
	public static void onPreFallFlyingMove(LivingEntity entity) {
		Rotation t = target;
		if (t == null || entity != Minecraft.getInstance().player) {
			return;
		}
		saveCamera(entity);
		set(entity, AIM.peekRotation(t));
		inFallFlyingMove = true;
	}

	/** {@code LivingEntity.travelFallFlying}, dopo {@code move(...)}. */
	public static void onPostFallFlyingMove(LivingEntity entity) {
		if (!inFallFlyingMove || entity != Minecraft.getInstance().player) {
			return;
		}
		inFallFlyingMove = false;
		if (camera != null) {
			set(entity, camera);
		}
	}

	/** {@code LocalPlayer.tick}, dopo {@code AbstractClientPlayer.tick()}: prima di {@code sendPosition}. */
	public static void onPlayerTickPre(LocalPlayer player) {
		Rotation t = target;
		if (t == null) {
			return;
		}
		saveCamera(player);
		set(player, AIM.peekRotation(t));
		appliedPre = true;
	}

	/** {@code Minecraft.tick}, dopo {@code ClientLevel.tickEntities()}: fine dell'uso del bersaglio in questo tick. */
	public static void onEntitiesTicked() {
		LocalPlayer player = Minecraft.getInstance().player;
		if (appliedPre && mode == Mode.SERVER && camera != null && player != null) {
			set(player, camera);
		}
		// The target is done being used for this game tick, so it can be invalidated
		lastTarget = target;
		target = null;
		camera = null;
		appliedPre = false;
		inFallFlyingMove = false;
	}

	/** Invio di un pacchetto al server (qualsiasi thread): ricorda la rotazione dei pacchetti di movimento. */
	public static void onPacketSent(Packet<?> packet) {
		if (packet instanceof ServerboundMovePlayerPacket move && move.hasRotation()) {
			serverRotation = new Rotation(move.getYRot(0.0f), move.getXRot(0.0f));
		}
	}

	// ------------------------------------------------------------------ interni

	/** Come {@code LookBehavior.onWorldEvent}: rotazione inviata e bersaglio dimenticati. */
	private static void reset() {
		serverRotation = null;
		target = null;
		lastTarget = null;
		camera = null;
		appliedPre = false;
		inFallFlyingMove = false;
	}

	private static void saveCamera(LivingEntity entity) {
		if (camera == null) {
			camera = rotationOf(entity);
		}
	}

	private static Rotation rotationOf(LivingEntity entity) {
		return new Rotation(entity.getYRot(), entity.getXRot());
	}

	private static void set(LivingEntity entity, Rotation rotation) {
		entity.setYRot(rotation.getYaw());
		entity.setXRot(rotation.getPitch());
	}

	private static double sensitivity() {
		return Minecraft.getInstance().options.sensitivity().get();
	}
}

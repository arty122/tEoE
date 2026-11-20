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

package com.teoe.map.elytra;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;

/**
 * La velocità del giocatore per il tick corrente nelle modalità che la impostano direttamente (WP-37,
 * {@link FlightMode#VANILLA}). Il pilota la imposta all'inizio del tick del client; il movimento dell'elytra del
 * giocatore locale la usa al posto della fisica della planata ({@code LivingEntity.updateFallFlyingMovement}, mixin) e
 * la consuma; WP-39: anche nella lava ({@link #overridesFluid}). WP-41 ({@link FlightMode#PACKET}): il client non plana
 * (il server chiude l'elytra a ogni tick), quindi la velocità si applica in {@code LivingEntity.travel}, planata o no
 * ({@link #consumeTravel}). Solo main thread.
 */
public final class ElytraMotion {
	private static @Nullable Vec3 velocity;
	/** WP-41: la velocità si applica in {@code travel} invece che nel movimento dell'elytra. */
	private static boolean inTravel;

	private ElytraMotion() {
	}

	/** La velocità di questo tick, in blocchi/tick, applicata dal movimento dell'elytra. */
	public static void set(Vec3 v) {
		set(v, false);
	}

	/**
	 * La velocità di questo tick, in blocchi/tick.
	 *
	 * @param travel WP-41: {@code true} se si applica in {@code travel} anche senza planata ({@link FlightMode#PACKET})
	 */
	public static void set(Vec3 v, boolean travel) {
		velocity = v;
		inTravel = travel;
	}

	/** Nessuna velocità imposta: torna la fisica della planata. */
	public static void clear() {
		velocity = null;
		inTravel = false;
	}

	/**
	 * {@code HEAD} di {@code LivingEntity.travel} (WP-41): la velocità imposta per il giocatore locale con
	 * {@code travel} vero ({@link #set(Vec3, boolean)}), consumata; {@code null} altrimenti (e per le altre entità).
	 */
	public static @Nullable Vec3 consumeTravel(LivingEntity entity) {
		Vec3 v = velocity;
		if (v == null || !inTravel || entity != Minecraft.getInstance().player) {
			return null;
		}
		velocity = null;
		inTravel = false;
		return v;
	}

	/**
	 * {@code LivingEntity.travel} (WP-39): {@code true} se il giocatore locale plana e c'è una velocità imposta per
	 * questo tick; allora anche nella lava il movimento passa da {@code travelFallFlying}, dove la velocità si applica.
	 * Non la consuma. Il controllo sull'entità viene prima: {@code travel} gira anche sul thread del server integrato.
	 */
	public static boolean overridesFluid(LivingEntity entity) {
		return entity == Minecraft.getInstance().player && velocity != null && !inTravel && entity.isFallFlying();
	}

	/**
	 * {@code LivingEntity.travelFallFlying} (WP-42): {@code true} se il giocatore locale ha una velocità imposta per
	 * questo tick nel movimento dell'elytra ({@code VANILLA}); allora un blocco scalabile (liane del Nether) non chiude
	 * l'elytra e non passa a {@code travelInAir}, che limita la velocità a 0,15 blocchi/tick. Non la consuma.
	 */
	public static boolean overridesClimbable(LivingEntity entity) {
		return entity == Minecraft.getInstance().player && velocity != null && !inTravel;
	}

	/**
	 * {@code LivingEntity.updateFallFlyingMovement}: la velocità imposta per il giocatore locale, consumata; {@code null}
	 * se non c'è (o per le altre entità).
	 */
	public static @Nullable Vec3 consume(LivingEntity entity) {
		Vec3 v = velocity;
		if (v == null || inTravel || entity != Minecraft.getInstance().player) {
			return null;
		}
		velocity = null;
		return v;
	}
}

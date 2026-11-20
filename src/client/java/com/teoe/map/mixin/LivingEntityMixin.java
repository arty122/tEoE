/*
 * Questo file fa parte di tEoE Map: mixin derivato da MixinLivingEntity di Baritone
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

package com.teoe.map.mixin;

import com.teoe.map.elytra.ElytraMotion;
import com.teoe.map.elytra.look.RotationControl;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Volo con l'elytra del pilota della mod (WP-33): durante il movimento dell'elytra il giocatore guarda nella direzione
 * del bersaglio di {@link RotationControl}, poi torna la rotazione della telecamera (free look). Senza bersaglio non fa
 * nulla. Con la velocità impostata dal pilota (WP-37, {@link ElytraMotion}) {@code updateFallFlyingMovement} la
 * restituisce subito al posto della fisica della planata: {@code travelFallFlying} la mette in {@code deltaMovement} e
 * la usa per {@code move}. WP-39: con quella velocità {@code shouldTravelInFluid} vale {@code false} dentro
 * {@code travel}, così anche nella lava (o in un altro fluido) il giocatore che plana passa da {@code travelFallFlying}
 * invece che da {@code travelInFluid}; senza velocità del pilota (pilota fermo, {@code LEGIT}, altre entità) tutto
 * resta vanilla. Target verificati sul bytecode Mojmap 1.21.11: {@code updateFallFlyingMovement(Vec3)Vec3} chiama
 * {@code getLookAngle()} una volta, {@code travelFallFlying(Vec3)V} chiama {@code move(MoverType, Vec3)} una volta, con
 * {@code setDeltaMovement(updateFallFlyingMovement(getDeltaMovement()))} subito prima; {@code travel(Vec3)V} chiama
 * {@code shouldTravelInFluid(FluidState)Z} una volta, poi {@code travelInFluid} se vale {@code true}, altrimenti
 * {@code isFallFlying()} → {@code travelFallFlying}, altrimenti {@code travelInAir}.
 * <p>
 * WP-41 ({@code PACKET}): il client non plana (il server chiude l'elytra a ogni tick), quindi a {@code HEAD} di
 * {@code travel} la velocità del pilota diventa {@code deltaMovement} e va a {@code move(SELF, …)} con le collisioni
 * del gioco, senza gravità, attrito né fluidi, come fa {@code travelFallFlying} con la velocità della {@code VANILLA}.
 * {@code Player.travel} chiama {@code LivingEntity.travel} con {@code invokespecial} (via {@code Avatar.travel}) quando
 * il giocatore non è su un veicolo.
 * <p>
 * WP-42: {@code travelFallFlying(Vec3)V} comincia con {@code onClimbable()} (una volta): su un blocco scalabile (le
 * liane del Nether) chiama {@code travelInAir} e {@code stopFallFlying}, quindi in {@code VANILLA} il giocatore entrato
 * tra le liane smetteva di planare e restava appeso, a 0,15 blocchi/tick al massimo. Con la velocità del pilota quel
 * controllo vale {@code false}; il server non lo fa (il movimento del giocatore arriva dai pacchetti, e
 * {@code handleMovePlayer} su un blocco scalabile azzera solo la caduta).
 */
@Mixin(LivingEntity.class)
abstract class LivingEntityMixin {
	/** WP-41: con la velocità del pilota della {@code PACKET} il movimento del tick è solo quella. */
	@Inject(method = "travel", at = @At("HEAD"), cancellable = true)
	private void teoe_map$directTravel(Vec3 input, CallbackInfo ci) {
		LivingEntity self = (LivingEntity) (Object) this;
		Vec3 velocity = ElytraMotion.consumeTravel(self);
		if (velocity != null) {
			self.setDeltaMovement(velocity);
			self.move(MoverType.SELF, velocity);
			ci.cancel();
		}
	}

	@Inject(method = "updateFallFlyingMovement", at = @At("HEAD"), cancellable = true)
	private void teoe_map$directFallFlyingMove(Vec3 deltaMovement, CallbackInfoReturnable<Vec3> cir) {
		Vec3 velocity = ElytraMotion.consume((LivingEntity) (Object) this);
		if (velocity != null) {
			cir.setReturnValue(velocity);
		}
	}

	/** WP-39: con la velocità del pilota si plana anche nella lava (il mixin sopra la applica). */
	@ModifyExpressionValue(method = "travel", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/entity/LivingEntity;shouldTravelInFluid(Lnet/minecraft/world/level/material/FluidState;)Z"))
	private boolean teoe_map$fallFlyInFluid(boolean original) {
		return original && !ElytraMotion.overridesFluid((LivingEntity) (Object) this);
	}

	/** WP-42: con la velocità del pilota si plana anche tra le liane (blocchi scalabili). */
	@ModifyExpressionValue(method = "travelFallFlying", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/entity/LivingEntity;onClimbable()Z"))
	private boolean teoe_map$fallFlyOnClimbable(boolean original) {
		return original && !ElytraMotion.overridesClimbable((LivingEntity) (Object) this);
	}

	@Inject(method = "updateFallFlyingMovement", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/entity/LivingEntity;getLookAngle()Lnet/minecraft/world/phys/Vec3;"))
	private void teoe_map$preFallFlyingMove(Vec3 direction, CallbackInfoReturnable<Vec3> cir) {
		RotationControl.onPreFallFlyingMove((LivingEntity) (Object) this);
	}

	@Inject(method = "travelFallFlying", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/entity/LivingEntity;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V",
			shift = At.Shift.AFTER))
	private void teoe_map$postFallFlyingMove(Vec3 input, CallbackInfo ci) {
		RotationControl.onPostFallFlyingMove((LivingEntity) (Object) this);
	}
}

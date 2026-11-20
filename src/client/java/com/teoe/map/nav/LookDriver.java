package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;

import org.jetbrains.annotations.Nullable;

/**
 * Modalità {@link NavTask.Mode#LOOK} (SPEC §15.2, Overworld ed End): lo <b>yaw</b> del giocatore punta al goal, il
 * pitch resta del mouse e il giocatore vola da sé (elytra o fly). Il lock vale solo finché il {@link NavRunner} lo
 * tiene attivo, cioè con la navigazione attiva e la testa in modalità LOOK: in pausa il runner chiama
 * {@link #cancel()} e il mouse torna libero.
 * <p>
 * Lo yaw si imposta a ogni tick e dopo ogni {@code MouseHandler.turnPlayer} (inject al {@code TAIL} in
 * {@code mixin.MouseHandlerMixin}, tramite {@link Navigation#afterTurnPlayer()}), così il mouse non lo sposta nemmeno
 * tra un tick e l'altro. Solo main thread.
 */
public final class LookDriver implements NavDriver {
	private @Nullable BlockXZ goal;

	@Override
	public void start(BlockXZ goal) {
		this.goal = goal;
		apply();
	}

	@Override
	public Status tick() {
		apply();
		return Status.OK;
	}

	@Override
	public void cancel() {
		goal = null;
	}

	/** Il goal bloccato, se c'è. */
	public @Nullable BlockXZ goal() {
		return goal;
	}

	/** Punta lo yaw del giocatore al goal, se c'è un goal e un giocatore. */
	void apply() {
		BlockXZ g = goal;
		LocalPlayer player = Minecraft.getInstance().player;
		if (g == null || player == null) {
			return;
		}
		float target = yawTowards(player.getX(), player.getZ(), g);
		float current = player.getYRot();
		// Lo yaw resta continuo (niente salti di 360° nell'interpolazione tra yRotO e yRot).
		float yaw = current + Mth.wrapDegrees(target - current);
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
	}

	/**
	 * Lo yaw di Minecraft (gradi, 0 = sud/+Z, 90 = ovest/−X) che guarda da {@code (x, z)} verso il centro del blocco
	 * {@code goal}, in {@code [-180, 180)}.
	 */
	public static float yawTowards(double x, double z, BlockXZ goal) {
		double dx = goal.x() + 0.5 - x;
		double dz = goal.z() + 0.5 - z;
		return Mth.wrapDegrees((float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0));
	}
}

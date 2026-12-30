package com.teoe.map.render;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import org.joml.Matrix3x2fStack;

/**
 * Il giocatore: una freccia nella direzione in cui guarda. Si disegna solo se la sua dimensione si può mostrare nello
 * spazio della vista ({@link MapView#toViewSpace}): nella vista Overworld, per esempio, un giocatore nel Nether
 * compare nelle coordinate Overworld corrispondenti (×8).
 * <p>
 * WP-70: freccia a punta con la coda intagliata, contorno nero e la metà destra in bianco più scuro, per dare volume.
 */
public final class PlayerLayer implements MapLayer {
	public static final String ID = "teoe_map:player";
	private static final int FILL = 0xFFFFFFFF;
	private static final int SHADE = 0xFFC4CDD9;
	private static final int OUTLINE = 0xFF000000;
	/** La freccia, punta in su: la colonna {@link #PIVOT_X} della riga di indice {@code -TOP} sta sul giocatore. */
	private static final String[] ARROW = {
			"....#....",
			"...###...",
			"...###...",
			"..#####..",
			"..#####..",
			".#######.",
			".#######.",
			"####.####",
			"###...###",
			"##.....##"};
	private static final int PIVOT_X = 4;
	/** La {@code y} locale della prima riga. */
	private static final int TOP = -6;

	@Override
	public String id() {
		return ID;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null || ctx.session().activeDim() == null) {
			return;
		}
		float partial = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(true);
		Vec3 p = player.getPosition(partial);
		double[] pos = ctx.view().toViewSpace(ctx.session().activeDim(), p.x / 16.0, p.z / 16.0);
		if (pos == null) {
			return;
		}
		Camera cam = ctx.camera();
		float sx = (float) cam.chunkToScreenX(pos[0]);
		float sy = (float) cam.chunkToScreenZ(pos[1]);
		if (sx < -16 || sy < -16 || sx > ctx.width() + 16 || sy > ctx.height() + 16) {
			return;
		}
		drawArrow(g, sx, sy, player.getViewYRot(partial), FILL, SHADE);
	}

	/**
	 * La freccia con il perno (il giocatore, verso il centro) sul punto {@code (sx, sy)} dello schermo, nella direzione di {@code yaw} (gradi di
	 * Minecraft), con il contorno nero, la metà sinistra in {@code fill} e la destra in {@code shade}. La usa anche la
	 * freccia degli altri giocatori (WP-118, {@link OtherPlayersLayer}).
	 */
	public static void drawArrow(GuiCanvas g, float sx, float sy, float yaw, int fill, int shade) {
		// yaw 0 = sud (+z, giù sullo schermo), 90 = ovest: la freccia che punta in su va ruotata di yaw + 180°.
		Matrix3x2fStack pose = g.pose();
		pose.pushMatrix();
		pose.translate(sx, sy);
		pose.rotate((float) Math.toRadians(yaw + 180));
		drawRows(g, 1, OUTLINE, 0);
		drawRows(g, 0, fill, 0);
		drawRows(g, 0, shade, PIVOT_X + 1);
		pose.popMatrix();
	}

	/**
	 * I tratti pieni della freccia dalla colonna {@code fromCol} in poi, allargati di {@code grow} px per lato (il
	 * contorno), nel colore {@code argb}.
	 */
	private static void drawRows(GuiCanvas g, int grow, int argb, int fromCol) {
		for (int r = 0; r < ARROW.length; r++) {
			String row = ARROW[r];
			int y = TOP + r;
			int col = 0;
			while (col < row.length()) {
				if (row.charAt(col) != '#') {
					col++;
					continue;
				}
				int start = col;
				while (col < row.length() && row.charAt(col) == '#') {
					col++;
				}
				int from = Math.max(start, fromCol);
				if (from < col) {
					g.fill(from - PIVOT_X - grow, y - grow, col - PIVOT_X + grow, y + 1 + grow, argb);
				}
			}
		}
	}
}

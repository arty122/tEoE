package com.teoe.map.nav;

import com.teoe.map.action.PointContext;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.nav.plan.SpiralPlanner;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;
import com.teoe.map.view.GoalMode.Tool;
import com.teoe.map.view.MapView;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * L'anteprima dell'azione che un click metterebbe con uno strumento a punto del Goal Manager (WP-144): il marker
 * semitrasparente nel colore che l'azione prenderà, la linea dal goal che la precede e, per la spirale, tutto il
 * percorso.
 * <p>
 * {@link #compute} decide <b>dove</b> con le stesse funzioni dell'azione ({@link NavActions#destination},
 * {@link PointContext#in}, {@link NavActions#followPoint}, {@link TrailFollower#pointError}), quindi l'ologramma sta sul
 * goal che il click crea e non c'è dove il click verrebbe rifiutato. Non guarda mai i goal delle azioni in coda, e le
 * azioni solo quando la coda cambia ({@link Place}).
 * <p>
 * I goal della spirale si calcolano attorno all'origine quando cambiano giri, distanza o dimensione della coda
 * ({@link #spiral}); a ogni frame si sposta solo la camera, con {@link NavDrawPlan} (dettaglio per zoom e ritaglio allo
 * schermo come le azioni vere). Solo render thread.
 */
final class GoalHologram {
	private static final int ALPHA = 0xA0;
	private static final int LINE_ALPHA = 0x70;
	/** Mezzo lato del marker, col bordo. */
	private static final int RADIUS = 4;
	private static final BlockXZ ORIGIN = new BlockXZ(0, 0);

	/**
	 * L'azione che il click metterebbe.
	 *
	 * @param dim    la dimensione della sua coda
	 * @param goal   il suo primo goal, in blocchi di {@code dim}
	 * @param color  l'indice del colore che prenderà
	 * @param before il goal che la precede nella coda; {@code null} se sarebbe la prima
	 */
	record Preview(Tool tool, DimKey dim, BlockXZ goal, int color, @Nullable BlockXZ before) {
	}

	private final NavDrawPlan plan = new NavDrawPlan();
	private final NavGeometryCache geometry = new NavGeometryCache();
	/** Le code finte con la sola spirale attorno all'origine. */
	private @Nullable NavQueues spiralQueues;
	private @Nullable DimKey spiralDim;
	private int spiralTurns;
	private int spiralGap;
	private @Nullable Place place;

	/**
	 * Quello che l'anteprima prende dalla lista delle azioni: si ricalcola solo quando cambia la chiave. Le liste di
	 * {@link NavQueue} sono immutabili e sostituite a ogni modifica, quindi basta l'identità: con migliaia di azioni in
	 * coda un frame costa come con una.
	 *
	 * @param refused <i>Segui la trail</i> verrebbe rifiutato
	 */
	private record Place(List<NavTask> tasks, InsertPoint at, boolean follow, boolean logLoaded, boolean refused,
			int color, @Nullable BlockXZ before) {
	}

	private Place place(NavQueue q, InsertPoint at, boolean follow, boolean logLoaded) {
		List<NavTask> tasks = q.tasks();
		Place p = place;
		if (p == null || p.tasks() != tasks || !p.at().equals(at) || p.follow() != follow || p.logLoaded() != logLoaded) {
			p = new Place(tasks, at, follow, logLoaded, follow && TrailFollower.pointError(q, logLoaded) != null,
					NavQueue.pickColor(tasks), NavActions.goalBefore(tasks, at));
			place = p;
		}
		return p;
	}

	/**
	 * L'anteprima dello strumento {@code tool} nel punto {@code ctx}; {@code null} se il click verrebbe rifiutato.
	 *
	 * @param at        il punto d'inserimento di ogni coda (<i>Segui la trail</i> va sempre in fondo)
	 * @param logLoaded il registro della trail della dimensione del giocatore è caricato
	 */
	@Nullable Preview compute(Tool tool, PointContext ctx, NavQueues queues, @Nullable DimKey playerDim,
			Function<DimKey, InsertPoint> at, boolean logLoaded) {
		DimKey dim;
		BlockXZ goal;
		if (tool == Tool.FOLLOW) {
			dim = playerDim;
			NavQueue q = queues.get(dim);
			BlockXZ point = q == null ? null : NavActions.followPoint(ctx, dim);
			if (point == null) {
				return null;
			}
			goal = TrailFollower.goalBlock(TrailFollower.pointGoal(point));
		} else {
			dim = NavActions.destination(ctx, playerDim).dim();
			if (dim == null) {
				return null;
			}
			goal = ctx.in(dim);
		}
		boolean follow = tool == Tool.FOLLOW;
		Place p = place(queues.get(dim), follow ? InsertPoint.END : at.apply(dim), follow, logLoaded);
		return p.refused() ? null : new Preview(tool, dim, goal, p.color(), p.before());
	}

	/** I goal della spirale attorno all'origine, ricalcolati solo se cambiano dimensione, giri o distanza. */
	NavTask spiral(DimKey dim, int turns, int gapChunks) {
		if (spiralQueues == null || !dim.equals(spiralDim) || turns != spiralTurns || gapChunks != spiralGap) {
			spiralQueues = new NavQueues();
			spiralQueues.get(dim).enqueue(NavTask.create(NavTask.Kind.SPIRAL, dim, NavActions.modeFor(dim), "",
					SpiralPlanner.plan(ORIGIN, turns, gapChunks)));
			spiralDim = dim;
			spiralTurns = turns;
			spiralGap = gapChunks;
		}
		return spiralQueues.get(dim).head();
	}

	/**
	 * La camera con cui le coordinate attorno all'origine si vedono dove le vedrebbe {@code cam} attorno a {@code goal}.
	 */
	static @Nullable Camera shifted(Camera cam, MapView view, DimKey dim, BlockXZ goal) {
		double[] offset = NavLayer.viewPos(view, dim, goal);
		if (offset == null) {
			return null;
		}
		Camera c = cam.copy();
		c.centerOn(cam.centerX() - offset[0], cam.centerZ() - offset[1]);
		return c;
	}

	/**
	 * Disegna l'anteprima.
	 *
	 * @param player il giocatore sullo schermo, se la linea parte da lui (l'azione sarebbe la prima della coda della sua
	 *               dimensione); altrimenti {@code null}
	 */
	void render(GuiCanvas g, Preview p, MapView view, Camera cam, double @Nullable [] player, int turns,
			int gapChunks) {
		double[] at = NavLayer.viewPos(view, p.dim(), p.goal());
		if (at == null) {
			return;
		}
		double x = cam.chunkToScreenX(at[0]);
		double y = cam.chunkToScreenZ(at[1]);
		int rgb = NavLayer.PALETTE[p.color()];
		int border = MapTheme.alpha(NavLayer.borderOf(p.color()), ALPHA);
		double[] from = p.before() == null ? player : null;
		if (p.before() != null) {
			double[] v = NavLayer.viewPos(view, p.dim(), p.before());
			from = v == null ? null : new double[] {cam.chunkToScreenX(v[0]), cam.chunkToScreenZ(v[1])};
		}
		if (from != null) {
			double[] c = NavLayer.clip(from[0], from[1], x, y, -8, -8, cam.width() + 8, cam.height() + 8);
			if (c != null) {
				MapTheme.line(g, c[0], c[1], c[2], c[3], MapTheme.alpha(rgb, LINE_ALPHA));
			}
		}
		if (p.tool() == Tool.SPIRAL) {
			path(g, p, view, cam, turns, gapChunks, rgb, border);
		}
		int sx = (int) Math.round(x);
		int sy = (int) Math.round(y);
		int color = MapTheme.alpha(rgb, ALPHA);
		switch (p.tool()) {
			case FOLLOW -> NavLayer.arrow(g, sx, sy,
					from == null ? -Math.PI / 2 : NavLayer.arrowAngle(from[0], from[1], x, y, -Math.PI / 2), false, color,
					border);
			case FINISH -> {
				marker(g, sx, sy, RADIUS, color, border);
				for (int i = -RADIUS + 1; i < RADIUS; i++) {
					g.fill(sx + i, sy + i, sx + i + 1, sy + i + 1, border);
					if (i != 0) {
						g.fill(sx + i, sy - i, sx + i + 1, sy - i + 1, border);
					}
				}
			}
			default -> marker(g, sx, sy, RADIUS - 1, color, border);
		}
	}

	private void path(GuiCanvas g, Preview p, MapView view, Camera cam, int turns, int gapChunks, int rgb, int border) {
		spiral(p.dim(), turns, gapChunks);
		Camera c = shifted(cam, view, p.dim(), p.goal());
		if (c == null) {
			return;
		}
		plan.compute(spiralQueues, Set.of(p.dim()), view, c, null, Double.NaN, Double.NaN, geometry);
		double[] seg = plan.segments();
		for (int i = 0; i < plan.segmentCount(); i++) {
			MapTheme.line(g, seg[4 * i], seg[4 * i + 1], seg[4 * i + 2], seg[4 * i + 3], MapTheme.alpha(rgb, LINE_ALPHA));
		}
		for (NavLayer.Marker m : plan.markers()) {
			if (m.ref().index() > 0) { // il primo è il centro, disegnato come marker dell'azione
				marker(g, (int) Math.round(m.x()), (int) Math.round(m.y()), RADIUS - 1, MapTheme.alpha(rgb, ALPHA),
						border);
			}
		}
	}

	/** Un quadratino di mezzo lato {@code r} col bordo di 1 px dentro: bordo e fondo non si sovrappongono (alpha). */
	private static void marker(GuiCanvas g, int x, int y, int r, int color, int border) {
		g.fill(x - r, y - r, x + r + 1, y - r + 1, border);
		g.fill(x - r, y + r, x + r + 1, y + r + 1, border);
		g.fill(x - r, y - r + 1, x - r + 1, y + r, border);
		g.fill(x + r, y - r + 1, x + r + 1, y + r, border);
		g.fill(x - r + 1, y - r + 1, x + r, y + r, color);
	}

	/** Le righe vicino al cursore: a chi va l'azione (WP-146), giri e goal della spirale. */
	static void renderLabel(GuiCanvas g, Font font, @Nullable String target, int turns, double mx, double my, int w,
			int h) {
		List<String> lines = new ArrayList<>(2);
		if (target != null) {
			lines.add(Component.translatable("teoe_map.goals.other.target", target).getString());
		}
		if (turns > 0) {
			lines.add(Component.translatable("teoe_map.goals.spiral", turns, 1 + 4 * turns).getString());
		}
		if (!lines.isEmpty()) {
			NavLayer.drawTooltip(g, font, lines, mx, my, w, h);
		}
	}
}

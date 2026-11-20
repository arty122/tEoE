package com.teoe.map.action;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * <i>Copia coordinate</i> (SPEC §8): copia negli appunti {@code X Z} della dimensione della vista; nell'overlay
 * {@code OW: X Z | Nether: X/8 Z/8}. Poi la conferma
 * nell'action bar, con il testo copiato solo se le coordinate sono visibili (WP-50): con <i>Nascondi coordinate</i>
 * gli appunti ricevono comunque le coordinate vere.
 */
public final class CopyCoordsAction implements MapAction<PointContext> {
	public static final String ID = "teoe_map:copy_coords";

	@Override
	public String id() {
		return ID;
	}

	@Override
	public Component label(PointContext ctx) {
		return Component.translatable("teoe_map.action.copy_coords");
	}

	@Override
	public void execute(PointContext ctx) {
		String text = format(ctx);
		Minecraft.getInstance().keyboardHandler.setClipboard(text);
		MapMessages.info(doneMessage(text, MapMessages.coordsHidden()));
	}

	/** La conferma: "Coordinate copiate · 120 -45", con le coordinate nascoste solo "Coordinate copiate". */
	static Component doneMessage(String text, boolean hidden) {
		Component title = Component.translatable("teoe_map.action.copy_coords.done");
		return MapMessages.withDetail(title, hidden ? null : Component.literal(text));
	}

	/** Il testo copiato (sempre con le coordinate vere). */
	public static String format(PointContext ctx) {
		if (ctx.viewDim().equals(DimKey.OVERWORLD) && ctx.shows(DimKey.NETHER)) {
			BlockXZ nether = ctx.in(DimKey.NETHER);
			return "OW: " + ctx.blockX() + " " + ctx.blockZ() + " | Nether: " + nether.x() + " " + nether.z();
		}
		return ctx.blockX() + " " + ctx.blockZ();
	}
}

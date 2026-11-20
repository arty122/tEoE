package com.teoe.map.action;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * {@link MapMessages} (WP-50): messaggi in una riga al posto dei toast, nessun effetto senza client; intestazione del
 * menu del punto e conferma di <i>Copia coordinate</i> con le coordinate nascoste.
 */
class MapMessagesTest {
	@Test
	void titleAndDetailBecomeOneLine() {
		Component title = Component.literal("Checkpoint creato");
		assertSame(title, MapMessages.withDetail(title, null));
		Component detail = Component.literal("Base");
		TranslatableContents line = (TranslatableContents) MapMessages.withDetail(title, detail).getContents();
		assertEquals("teoe_map.message.with_detail", line.getKey());
		assertEquals(List.of(title, detail), List.of(line.getArgs()));
	}

	@Test
	void withoutClientNothingHappensAndCoordinatesAreVisible() {
		Component msg = Component.literal("x");
		MapMessages.info(msg);
		MapMessages.error(msg);
		MapMessages.error(msg, Component.literal("log"));
		MapMessages.chat(msg);
		assertFalse(MapMessages.coordsHidden());
		assertEquals("-45", MapMessages.coord(-45));
	}

	@Test
	void pointHeaderHidesCoordinates() {
		assertEquals("X 123  Z -456", MapActions.pointHeader(123, -456, false));
		assertEquals("X ???  Z ???", MapActions.pointHeader(123, -456, true));
	}

	@Test
	void copyCoordsConfirmationShowsTheTextOnlyWithVisibleCoordinates() {
		Component shown = CopyCoordsAction.doneMessage("120 -45", false);
		TranslatableContents line = (TranslatableContents) shown.getContents();
		assertEquals("teoe_map.message.with_detail", line.getKey());
		assertEquals("120 -45", ((Component) line.getArgs()[1]).getString());

		TranslatableContents hidden = (TranslatableContents) CopyCoordsAction.doneMessage("120 -45", true)
				.getContents();
		assertEquals("teoe_map.action.copy_coords.done", hidden.getKey());
		assertEquals(0, hidden.getArgs().length);
	}
}

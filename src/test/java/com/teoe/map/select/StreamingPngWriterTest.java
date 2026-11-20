package com.teoe.map.select;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;
import java.util.zip.Deflater;

import javax.imageio.ImageIO;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

/** Il PNG scritto in streaming si rilegge con {@code ImageIO} con gli stessi pixel (WP10). */
class StreamingPngWriterTest {
	@ParameterizedTest
	@CsvSource({"1, 1, SUB", "1, 1, NONE", "257, 3, SUB", "257, 3, NONE", "1000, 1000, SUB", "1000, 1000, NONE"})
	void writesValidPng(int width, int height, StreamingPngWriter.Filter filter) throws IOException {
		int[] pixels = pattern(width, height, width * 31L + height);
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (StreamingPngWriter w = new StreamingPngWriter(bytes, width, height, filter, Deflater.DEFAULT_COMPRESSION)) {
			for (int y = 0; y < height; y++) {
				w.writeRow(pixels, y * width);
			}
		}
		BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes.toByteArray()));
		assertNotNull(img, "ImageIO non riconosce il PNG");
		assertEquals(width, img.getWidth());
		assertEquals(height, img.getHeight());
		assertEquals(4, img.getColorModel().getNumComponents());
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				int expected = pixels[y * width + x];
				int actual = img.getRGB(x, y);
				if ((expected >>> 24) == 0) {
					assertEquals(0, actual >>> 24, "alpha in " + x + "," + y);
				} else {
					assertEquals(expected, actual, "pixel " + x + "," + y);
				}
			}
		}
	}

	@Test
	void incompleteImageIsRejected() throws IOException {
		StreamingPngWriter w = new StreamingPngWriter(new ByteArrayOutputStream(), 4, 2);
		w.writeRow(new int[4], 0);
		assertThrows(IllegalStateException.class, w::close);
	}

	@Test
	void tooManyRowsAreRejected() throws IOException {
		try (StreamingPngWriter w = new StreamingPngWriter(new ByteArrayOutputStream(), 2, 1)) {
			w.writeRow(new int[2], 0);
			assertThrows(IllegalStateException.class, () -> w.writeRow(new int[2], 0));
		}
	}

	/** Corse di colori uguali (come una mappa), pixel casuali e trasparenti, alpha intermedi. */
	private static int[] pattern(int width, int height, long seed) {
		Random r = new Random(seed);
		int[] colors = {0, 0xB0FF3030, 0xB030FF30, 0xFFFFD020, 0x7312ABCD, 0xFF000000, 0xFFFFFFFF};
		int[] out = new int[width * height];
		for (int i = 0; i < out.length; i++) {
			out[i] = r.nextInt(5) == 0 ? r.nextInt() : colors[(i / 7 + i / width) % colors.length];
		}
		return out;
	}
}

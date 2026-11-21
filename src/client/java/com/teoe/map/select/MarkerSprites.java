package com.teoe.map.select;

import com.mojang.blaze3d.platform.NativeImage;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.pin.Pin;
import com.teoe.map.pin.PinIcons;
import com.teoe.map.pin.PinLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.select.ScreenshotMarkers.Sprite;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import org.jetbrains.annotations.Nullable;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Gli sprite dei marker degli screenshot (WP-81) come {@code int[]} ARGB, disegnati come sulla mappa ma in pixel
 * dell'immagine:
 * <ul>
 * <li>checkpoint ({@link #checkpointSprite}): il rombo di 7 px di {@code CheckpointLayer} col bordo scuro (viola per
 * l'altra dimensione dell'overlay), l'ombra di 1 px e il riflesso, senza nome;</li>
 * <li>pin ({@link #pinSprite}): l'icona a {@value #PIN_SIZE} × {@value #PIN_SIZE} px (bandierina o icona della mod,
 * ridimensionata <i>nearest</i>) con l'ombra di 1 px; la bandierina con la punta dell'asta sul blocco, l'icona di una
 * mod centrata (come {@code PinDrawPlan}); nell'overlay il puntino viola alla base per l'altra dimensione.</li>
 * </ul>
 * La parte pura (sprite, ridimensionamento, cache per colore e icona) è testata; {@link #load} è il sottile strato
 * Minecraft che legge i PNG dalle risorse del gioco, sul thread di IO come {@link PinIcons}. Un'istanza per screenshot,
 * usata da un thread solo.
 */
final class MarkerSprites implements ScreenshotMarkers.Sprites {
	/** Lato dell'icona dei pin, in pixel dell'immagine (come {@code PinDrawPlan.ICON_SIZE} sulla mappa). */
	static final int PIN_SIZE = 12;
	/** Colonna della punta dell'asta nella bandierina di {@value #PIN_SIZE} px ({@code PinDrawPlan.FLAG_TIP_FRACTION}). */
	static final int FLAG_TIP_X = 1;
	/** Mezza diagonale del rombo colorato: 7 px di lato, come {@code CheckpointLayer}. */
	static final int DIAMOND_RADIUS = 3;
	static final int BORDER = 0xFF000000;
	static final int BORDER_OTHER_DIM = 0xFFB040FF;
	static final int DOT = 0xFFB040FF;
	static final int DOT_BORDER = 0xFF000000;

	/** La bandierina a {@value #PIN_SIZE} px; {@code null} se non si è potuta leggere (i pin non si disegnano). */
	private final int @Nullable [] flag;
	/** Le icone delle mod a {@value #PIN_SIZE} px, per id; un id assente = bandierina. */
	private final Map<String, int[]> icons;
	private final Map<Long, Sprite> checkpoints = new HashMap<>();
	private final Map<String, Sprite> pins = new HashMap<>();

	/**
	 * @param flag  la bandierina, {@value #PIN_SIZE} × {@value #PIN_SIZE} ARGB, o {@code null}
	 * @param icons le icone delle mod per id, {@value #PIN_SIZE} × {@value #PIN_SIZE} ARGB
	 */
	MarkerSprites(int @Nullable [] flag, Map<String, int[]> icons) {
		this.flag = flag;
		this.icons = Map.copyOf(icons);
	}

	@Override
	public @Nullable Sprite pin(Pin pin, boolean otherDim) {
		String id = pin.icon();
		// la forma dipende solo da pin.icon(), come sulla mappa: un'icona mancante è la bandierina, centrata
		boolean centered = id != null;
		int[] image = id != null ? icons.get(id) : null;
		String key = (image != null ? "i:" + id : centered ? "c" : "f") + (otherDim ? "/o" : "");
		if (image == null) {
			image = flag;
		}
		if (image == null) {
			return null;
		}
		Sprite s = pins.get(key);
		if (s == null) {
			s = pinSprite(image, centered, otherDim);
			pins.put(key, s);
		}
		return s;
	}

	@Override
	public Sprite checkpoint(Checkpoint checkpoint, boolean otherDim) {
		int color = checkpoint.argb() | 0xFF000000;
		long key = (color & 0xFFFFFFFFL) | (otherDim ? 1L << 32 : 0);
		return checkpoints.computeIfAbsent(key, k -> checkpointSprite(color, otherDim));
	}

	// ------------------------------------------------------------------ sprite (Java puro)

	/**
	 * Il rombo di un checkpoint del colore {@code argb} (opaco), con l'ancora al centro: ombra di 1 px in basso a
	 * destra ({@link MapTheme#SHADOW}), bordo di 1 px ({@link #BORDER_OTHER_DIM} per l'altra dimensione dell'overlay),
	 * rombo di 7 px e riflesso in alto a sinistra. 10 × 10 px.
	 */
	static Sprite checkpointSprite(int argb, boolean otherDim) {
		int r = DIAMOND_RADIUS + 1;
		int side = 2 * r + 2; // il rombo col bordo più l'ombra
		int[] px = new int[side * side];
		int color = argb | 0xFF000000;
		diamond(px, side, r + 1, r + 1, r, MapTheme.SHADOW);
		diamond(px, side, r, r, r, otherDim ? BORDER_OTHER_DIM : BORDER);
		diamond(px, side, r, r, DIAMOND_RADIUS, color);
		int shine = MapTheme.mix(color, 0xFFFFFFFF, 0.55f);
		put(px, side, r - 1, r - 1, shine);
		put(px, side, r, r - 2, shine);
		return new Sprite(side, side, r, r, px);
	}

	/**
	 * Un pin con l'icona {@code icon} ({@value #PIN_SIZE} × {@value #PIN_SIZE} ARGB): ombra di 1 px in basso a destra
	 * (l'alpha dell'icona per quello di {@link MapTheme#SHADOW}), l'icona e, con {@code otherDim}, il puntino viola di
	 * 2 px col bordo scuro sotto l'icona. L'ancora è la punta dell'asta (colonna {@value #FLAG_TIP_X}, ultima riga) o,
	 * con {@code centered}, il pixel {@code (PIN_SIZE / 2, PIN_SIZE / 2)} dell'icona (come {@code PinDrawPlan}).
	 */
	static Sprite pinSprite(int[] icon, boolean centered, boolean otherDim) {
		if (icon.length != PIN_SIZE * PIN_SIZE) {
			throw new IllegalArgumentException("icona di " + icon.length + " pixel");
		}
		// posizione dell'icona rispetto all'ancora, come iconLeft/iconTop di PinDrawPlan
		int iconX = centered ? -PIN_SIZE / 2 : -FLAG_TIP_X;
		int iconY = centered ? -PIN_SIZE / 2 : -(PIN_SIZE - 1);
		int dotY = iconY + PIN_SIZE; // la riga subito sotto l'icona
		int minX = iconX;
		int maxX = iconX + PIN_SIZE; // con l'ombra
		int minY = iconY;
		int maxY = iconY + PIN_SIZE;
		if (otherDim) {
			minX = Math.min(minX, -1);
			maxX = Math.max(maxX, 2);
			maxY = Math.max(maxY, dotY + 2);
		}
		int w = maxX - minX + 1;
		int h = maxY - minY + 1;
		int[] px = new int[w * h];
		int ox = iconX - minX;
		int oy = iconY - minY;
		int shadowAlpha = MapTheme.SHADOW >>> 24;
		for (int y = 0; y < PIN_SIZE; y++) {
			for (int x = 0; x < PIN_SIZE; x++) {
				int a = icon[y * PIN_SIZE + x] >>> 24;
				if (a != 0) {
					blend(px, w, ox + x + 1, oy + y + 1, ((a * shadowAlpha + 127) / 255) << 24);
				}
			}
		}
		for (int y = 0; y < PIN_SIZE; y++) {
			for (int x = 0; x < PIN_SIZE; x++) {
				blend(px, w, ox + x, oy + y, icon[y * PIN_SIZE + x]);
			}
		}
		if (otherDim) {
			int dx = -minX;
			int dy = dotY - minY;
			for (int y = -1; y <= 2; y++) {
				for (int x = -1; x <= 2; x++) {
					boolean inner = x >= 0 && x <= 1 && y >= 0 && y <= 1;
					put(px, w, dx + x, dy + y, inner ? DOT : DOT_BORDER);
				}
			}
		}
		return new Sprite(w, h, -minX, -minY, px);
	}

	/**
	 * L'immagine {@code src} ({@code srcSize}² ARGB) ridimensionata a {@code dstSize}² col campionamento <i>nearest</i>
	 * della GPU: il pixel {@code d} prende il texel {@code floor((d + 0,5) · srcSize / dstSize)}.
	 */
	static int[] scaleNearest(int[] src, int srcSize, int dstSize) {
		if (src.length != srcSize * srcSize || dstSize <= 0) {
			throw new IllegalArgumentException("immagine di " + src.length + " pixel, lato " + srcSize);
		}
		int[] out = new int[dstSize * dstSize];
		for (int y = 0; y < dstSize; y++) {
			int sy = (int) (((2L * y + 1) * srcSize) / (2L * dstSize));
			for (int x = 0; x < dstSize; x++) {
				int sx = (int) (((2L * x + 1) * srcSize) / (2L * dstSize));
				out[y * dstSize + x] = src[sy * srcSize + sx];
			}
		}
		return out;
	}

	/** Un rombo pieno con centro {@code (cx, cy)} e mezza diagonale {@code r}, sopra quello che c'è. */
	private static void diamond(int[] px, int w, int cx, int cy, int r, int argb) {
		for (int dy = -r; dy <= r; dy++) {
			int hw = r - Math.abs(dy);
			for (int dx = -hw; dx <= hw; dx++) {
				blend(px, w, cx + dx, cy + dy, argb);
			}
		}
	}

	private static void blend(int[] px, int w, int x, int y, int argb) {
		if (argb >>> 24 != 0) {
			int i = y * w + x;
			px[i] = ScreenshotRenderer.over(argb, px[i]);
		}
	}

	private static void put(int[] px, int w, int x, int y, int argb) {
		px[y * w + x] = argb;
	}

	// ------------------------------------------------------------------ risorse (Minecraft)

	/**
	 * Thread di IO: legge dalle risorse del gioco la bandierina e le icone {@code iconIds} (una volta per id, al più
	 * {@link PinIcons#MAX_ICONS}), ridimensionate a {@value #PIN_SIZE} px. Un'icona mancante o non adatta resta la
	 * bandierina, con un warning; senza la bandierina i pin non si disegnano.
	 */
	static MarkerSprites load(List<String> iconIds) {
		ResourceManager resources = Minecraft.getInstance().getResourceManager();
		int[] flag = null;
		try {
			flag = read(resources, PinLayer.FLAG);
		} catch (IOException | RuntimeException e) {
			TeoeMapClient.LOGGER.warn("Screenshot: bandierina dei pin non disponibile ({}), pin non disegnati",
					e.getMessage());
		}
		Map<String, int[]> icons = new HashMap<>();
		for (String id : iconIds) {
			if (icons.size() >= PinIcons.MAX_ICONS) {
				TeoeMapClient.LOGGER.warn("Screenshot: più di {} icone diverse per i pin, le altre sono la bandierina",
						PinIcons.MAX_ICONS);
				break;
			}
			Identifier resource = Identifier.tryParse(id);
			try {
				if (resource == null) {
					throw new IOException("id non valido");
				}
				icons.put(id, read(resources, resource));
			} catch (IOException | RuntimeException e) {
				TeoeMapClient.LOGGER.warn("Screenshot: icona del pin {} non disponibile ({}), si usa la bandierina",
						id, e.getMessage());
			}
		}
		return new MarkerSprites(flag, icons);
	}

	/** Il PNG della risorsa a {@value #PIN_SIZE} × {@value #PIN_SIZE} ARGB; quadrato da 8 a 64 px. */
	private static int[] read(ResourceManager resources, Identifier id) throws IOException {
		Resource r = resources.getResource(id).orElseThrow(() -> new FileNotFoundException("texture assente"));
		try (InputStream in = r.open(); NativeImage image = NativeImage.read(NativeImage.Format.RGBA, in)) {
			int size = image.getWidth();
			if (!PinIcons.isUsableSize(size, image.getHeight())) {
				throw new IOException("texture di " + size + " × " + image.getHeight() + " px: serve quadrata, da "
						+ "8 a 64 px");
			}
			int[] argb = new int[size * size];
			for (int y = 0; y < size; y++) {
				for (int x = 0; x < size; x++) {
					argb[y * size + x] = image.getPixel(x, y); // ARGB
				}
			}
			return scaleNearest(argb, size, PIN_SIZE);
		}
	}
}

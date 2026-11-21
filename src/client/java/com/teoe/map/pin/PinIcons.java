package com.teoe.map.pin;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.session.SessionManager;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;

import org.jetbrains.annotations.Nullable;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Function;

/**
 * Le icone dei pin delle mod (WP-80): l'id di una texture ({@link Pin#icon()}, {@code namespace:percorso}) diventa una
 * texture da disegnare, con la bandierina ({@link #FLAG}) come ripiego.
 * <p>
 * <b>Caricamento</b> al primo uso di un id: il PNG si legge dalle risorse del gioco (anche dai jar delle mod) sul
 * thread di IO e si controlla (quadrato, da {@value #MIN_SIZE} a {@value #MAX_SIZE} px); poi sul render thread
 * diventa una {@link DynamicTexture} con il campionamento <i>nearest</i> (pixel art), registrata nel
 * {@code TextureManager} come {@code teoe_map:pin_icon/<n>}. Finché non è pronta si disegna la bandierina. Un'icona
 * mancante o non adatta (mod tolta, file sbagliato) resta la bandierina, con un warning una volta per id.
 * <p>
 * <b>Cache</b> per id ({@link Cache}, Java puro): le texture restano per tutta la vita del client (al più
 * {@value #MAX_ICONS} id diversi; oltre, la bandierina con un warning). Solo render thread.
 */
public final class PinIcons {
	/** Lato minimo di una texture d'icona, in pixel. */
	static final int MIN_SIZE = 8;
	/** Lato massimo di una texture d'icona, in pixel. */
	static final int MAX_SIZE = 64;
	/**
	 * Id d'icona diversi al massimo nella cache (texture registrate più tentativi falliti); vale anche per le icone di
	 * uno screenshot (WP-81, {@code select.MarkerSprites}).
	 */
	public static final int MAX_ICONS = 256;

	/** Una texture da disegnare e il suo lato in pixel. */
	public record Icon(Identifier texture, int size) {
	}

	/** La bandierina di tEoE Map (16 × 16). */
	public static final Icon FLAG = new Icon(PinLayer.FLAG, PinLayer.TEXTURE_SIZE);

	// Solo render thread.
	private static @Nullable Cache<Icon> cache;
	private static int nextId;

	private PinIcons() {
	}

	/**
	 * Render thread. L'icona da disegnare per il pin: la bandierina per i pin senza icona e per le icone non (ancora)
	 * disponibili.
	 */
	static Icon of(Pin pin) {
		String id = pin.icon();
		if (id == null) {
			return FLAG;
		}
		Cache<Icon> c = cache;
		if (c == null) {
			c = new Cache<>(PinIcons::load, Minecraft.getInstance(), MAX_ICONS);
			cache = c;
		}
		Icon icon = c.get(id);
		return icon != null ? icon : FLAG;
	}

	/** {@code true} se una texture {@code w} × {@code h} va bene per un'icona: quadrata, da 8 a 64 px. */
	public static boolean isUsableSize(int w, int h) {
		return w == h && w >= MIN_SIZE && w <= MAX_SIZE;
	}

	// ------------------------------------------------------------------ caricamento (Minecraft)

	/** Legge il PNG sul thread di IO, poi lo registra come texture sul render thread. */
	private static CompletableFuture<Icon> load(String id) {
		Identifier resource = Identifier.tryParse(id);
		if (resource == null) {
			return CompletableFuture.failedFuture(new IllegalArgumentException("id non valido"));
		}
		Minecraft mc = Minecraft.getInstance();
		return SessionManager.io().submit(() -> read(mc, resource)).thenApplyAsync(PinIcons::register, mc);
	}

	/** Thread di IO: l'immagine RGBA della risorsa, se c'è e ha un lato adatto. */
	private static NativeImage read(Minecraft mc, Identifier resource) throws IOException {
		Resource r = mc.getResourceManager().getResource(resource)
				.orElseThrow(() -> new FileNotFoundException("texture assente"));
		NativeImage image;
		try (InputStream in = r.open()) {
			image = NativeImage.read(NativeImage.Format.RGBA, in);
		}
		if (!isUsableSize(image.getWidth(), image.getHeight())) {
			int w = image.getWidth();
			int h = image.getHeight();
			image.close();
			throw new IOException("texture di " + w + " × " + h + " px: serve quadrata, da " + MIN_SIZE + " a "
					+ MAX_SIZE + " px");
		}
		return image;
	}

	/** Render thread: la texture dell'immagine, registrata nel {@code TextureManager}. */
	private static Icon register(NativeImage image) {
		Identifier id = Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "pin_icon/" + nextId++);
		int size = image.getWidth();
		IconTexture texture = new IconTexture(id.toString(), image);
		Minecraft.getInstance().getTextureManager().register(id, texture);
		return new Icon(id, size);
	}

	/** {@link DynamicTexture} di un'icona, con campionamento nearest e senza ripetizione ai bordi. */
	private static final class IconTexture extends DynamicTexture {
		IconTexture(String label, NativeImage image) {
			super(() -> label, image);
			sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
		}
	}

	// ------------------------------------------------------------------ cache (Java puro)

	/**
	 * Lo stato delle icone per id, Java puro: al primo {@link #get} di un id avvia il caricamento ({@code loader}) e
	 * restituisce {@code null} finché non è pronto; un caricamento fallito resta fallito (un warning, una volta) e
	 * l'id dà {@code null} per sempre. Oltre {@code maxIcons} id nuovi non si caricano più (un warning, una volta).
	 * Solo render thread: l'esito del caricamento si applica su {@code renderThread}.
	 *
	 * @param <H> la texture caricata
	 */
	static final class Cache<H> {
		private final Function<String, CompletableFuture<H>> loader;
		private final Executor renderThread;
		private final int maxIcons;
		private final Map<String, Entry<H>> entries = new HashMap<>();
		private int warnings;
		private boolean fullWarned;

		private static final class Entry<H> {
			@Nullable H handle;
		}

		Cache(Function<String, CompletableFuture<H>> loader, Executor renderThread, int maxIcons) {
			this.loader = Objects.requireNonNull(loader, "loader");
			this.renderThread = Objects.requireNonNull(renderThread, "renderThread");
			this.maxIcons = maxIcons;
		}

		/** La texture dell'id; {@code null} se non è ancora pronta o non si può caricare. */
		@Nullable H get(String id) {
			Entry<H> e = entries.get(id);
			if (e == null) {
				if (entries.size() >= maxIcons) {
					if (!fullWarned) {
						fullWarned = true;
						warnings++;
						TeoeMapClient.LOGGER.warn("Più di {} icone diverse per i pin: le nuove (da {}) restano la "
								+ "bandierina", maxIcons, id);
					}
					return null;
				}
				Entry<H> created = new Entry<>();
				entries.put(id, created);
				CompletableFuture<H> f;
				try {
					f = loader.apply(id);
				} catch (RuntimeException ex) {
					f = CompletableFuture.failedFuture(ex);
				}
				f.whenCompleteAsync((h, error) -> {
					if (error == null && h != null) {
						created.handle = h;
					} else {
						warnings++;
						Throwable cause = error instanceof CompletionException ce && ce.getCause() != null ? ce.getCause()
								: error;
						TeoeMapClient.LOGGER.warn("Icona del pin {} non disponibile ({}): si usa la bandierina", id,
								cause == null ? "nessuna texture" : cause.getMessage());
					}
				}, renderThread);
				e = created;
			}
			return e.handle;
		}

		/** Gli id nella cache, anche falliti o in caricamento (per i test). */
		int size() {
			return entries.size();
		}

		/** I warning scritti finora (per i test). */
		int warnings() {
			return warnings;
		}
	}
}

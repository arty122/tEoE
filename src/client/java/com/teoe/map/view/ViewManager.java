package com.teoe.map.view;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.blocks.MappedArea;
import com.teoe.map.blocks.MappedAreaLayer;
import com.teoe.map.blocks.MappedBlocksLayer;
import com.teoe.map.checkpoint.CheckpointLayer;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.draw.DrawingLayer;
import com.teoe.map.highway.HighwayLayer;
import com.teoe.map.nav.NavLayer;
import com.teoe.map.nav.TrailFillLayer;
import com.teoe.map.pin.PinLayer;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.ChunkLayerStyle;
import com.teoe.map.render.GridLayer;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.OtherPlayersLayer;
import com.teoe.map.render.PlayerLayer;
import com.teoe.map.style.DiscoveryLayer;

import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Le viste disponibili (SPEC §7.3): Overworld, Nether, l'overlay OW+Nether ed End, in quest'ordine nel ciclo del tasto
 * vista (WP-113: l'overlay prima dell'End, accanto alle viste che mostra). Una dimensione custom ha la sua vista, che
 * entra nel ciclo (dopo l'End) solo mentre il giocatore è lì.
 * Le viste si creano al primo uso e restano le stesse istanze; la camera, unica per tutte le viste (WP-112), la tiene
 * {@link MapController}.
 * <p>
 * L'overlay ha lo spazio dell'Overworld: sotto il Nether in coordinate Overworld (riempimento con alpha ridotto), sopra
 * l'Overworld come tracce sottili (celle ridotte all'inset, centrate).
 */
public final class ViewManager {
	public static final String OVERLAY_ID = TeoeMapClient.MOD_ID + ":overlay";
	/** Alpha del riempimento del Nether nell'overlay (default di {@code overlayNetherAlpha} nella config). */
	public static final float DEFAULT_OVERLAY_NETHER_ALPHA = 0.45f;
	/** Lato delle tracce dell'Overworld nell'overlay (default di {@code overlayInset} nella config). */
	public static final float DEFAULT_OVERLAY_INSET = 0.4f;

	private static final List<DimKey> VANILLA = List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END);

	private final Map<DimKey, MapView> dimensionViews = new HashMap<>();
	private MapView overlay;
	private float overlayNetherAlpha = DEFAULT_OVERLAY_NETHER_ALPHA;
	private float overlayInset = DEFAULT_OVERLAY_INSET;

	/**
	 * La vista della dimensione {@code dim}: griglia, chunk di {@code dim}, highway (WP-94), aree mappate in Overworld ed
	 * End (WP-126, solo nella modalità mappa), disegni (WP-95), pin di
	 * {@code dim} (WP-79), checkpoint di {@code dim}, goal della navigazione di {@code dim} (WP-16), gli altri giocatori
	 * della condivisione (WP-118), giocatore; nel
	 * Nether anche le celle presunte delle trail (WP-27), sotto le highway. Il percorso elytra non si disegna sulla
	 * mappa (WP-51), solo nel mondo.
	 */
	public MapView viewFor(DimKey dim) {
		return dimensionViews.computeIfAbsent(dim, d -> {
			List<MapLayer> layers = new ArrayList<>(List.of(new GridLayer(), new ChunkLayer(d, ChunkLayerStyle.DEFAULT)));
			if (d.isNether()) {
				// celle presunte delle trail in coda (WP-27), sopra i chunk del Nether
				layers.add(new TrailFillLayer(ChunkLayerStyle.DEFAULT.alpha(), 1));
			}
			if (MappedArea.supports(d)) {
				layers.add(new MappedBlocksLayer(d)); // WP-128, sopra le celle
			}
			layers.add(new DiscoveryLayer()); // WP-153
			layers.add(new HighwayLayer()); // WP-94
			if (MappedArea.supports(d)) {
				layers.add(new MappedAreaLayer()); // WP-126
			}
			layers.add(new DrawingLayer()); // WP-95
			layers.add(new PinLayer(Set.of(d)));
			layers.add(new CheckpointLayer(Set.of(d)));
			layers.addAll(List.of(new NavLayer(Set.of(d)), new OtherPlayersLayer(), new PlayerLayer()));
			return new MapView(TeoeMapClient.MOD_ID + ":" + d.id(), dimName(d), d, List.copyOf(layers));
		});
	}

	/**
	 * L'overlay OW+Nether (SPEC §7.3), con i pin (WP-79), i checkpoint, i goal della navigazione e gli altri giocatori
	 * della condivisione (WP-118) di entrambe le dimensioni.
	 */
	public MapView overlay() {
		if (overlay == null) {
			overlay = new MapView(OVERLAY_ID, Component.translatable("teoe_map.view.overlay"), DimKey.OVERWORLD, List.of(
					new GridLayer(),
					new ChunkLayer(DimKey.NETHER, new ChunkLayerStyle(overlayNetherAlpha, 1f, DimTransform.SCALE)),
					new TrailFillLayer(overlayNetherAlpha, DimTransform.SCALE),
					new ChunkLayer(DimKey.OVERWORLD, new ChunkLayerStyle(1f, overlayInset, 1)),
					new MappedBlocksLayer(DimKey.OVERWORLD), // WP-128: a grandezza piena, senza overlayInset
					new DiscoveryLayer(), // WP-153
					new HighwayLayer(), // WP-94
					new MappedAreaLayer(), // WP-126
					new DrawingLayer(), // WP-95
					new PinLayer(Set.of(DimKey.OVERWORLD, DimKey.NETHER)),
					new CheckpointLayer(Set.of(DimKey.OVERWORLD, DimKey.NETHER)),
					new NavLayer(Set.of(DimKey.OVERWORLD, DimKey.NETHER)),
					new OtherPlayersLayer(), // WP-118
					new PlayerLayer()));
		}
		return overlay;
	}

	/**
	 * Cambia l'aspetto dell'overlay (dalla config): l'overlay viene ricreato con lo stesso id, quindi la sua
	 * camera resta. Chi tiene la vecchia istanza (es. la vista attuale di {@link MapController}) la deve sostituire.
	 */
	public void setOverlayStyle(float netherAlpha, float inset) {
		new ChunkLayerStyle(netherAlpha, inset, 1); // valida
		if (netherAlpha != overlayNetherAlpha || inset != overlayInset) {
			overlayNetherAlpha = netherAlpha;
			overlayInset = inset;
			overlay = null;
		}
	}

	/** La vista con cui aprire la mappa quando il giocatore è in {@code playerDim}. */
	public MapView defaultFor(DimKey playerDim) {
		return viewFor(playerDim);
	}

	/** Le viste tra cui cicla il tasto vista quando il giocatore è in {@code playerDim}. */
	public List<MapView> cycle(DimKey playerDim) {
		List<MapView> views = new ArrayList<>(5);
		views.add(viewFor(DimKey.OVERWORLD));
		views.add(viewFor(DimKey.NETHER));
		views.add(overlay()); // WP-113: prima dell'End
		views.add(viewFor(DimKey.END));
		if (!VANILLA.contains(playerDim)) {
			views.add(viewFor(playerDim));
		}
		return views;
	}

	/**
	 * La vista con cui riaprire la mappa dopo una {@code Screen} aperta dalla mappa ({@link MapController#resume()}):
	 * quella di prima, cercata per id in {@code cycle} (l'istanza può essere stata ricreata, es. l'overlay dopo un
	 * cambio di config), finché è ancora fra le viste del ciclo, anche se non mostra la dimensione del giocatore (la
	 * vista OW stando nel Nether); altrimenti {@code fallback} (es. la vista di una dimensione custom lasciata).
	 */
	static MapView resumeView(@Nullable MapView current, List<MapView> cycle, MapView fallback) {
		if (current != null) {
			for (MapView v : cycle) {
				if (v.id().equals(current.id())) {
					return v;
				}
			}
		}
		return fallback;
	}

	/**
	 * La vista in cui mostrare un punto di {@code dim} (WP-148): quella di adesso se mostra {@code dim}
	 * ({@link MapView#shows}: la vista OW converte i punti del Nether, ma non ne mostra né giocatori né goal), altrimenti
	 * la vista di {@code dim}, mai l'overlay.
	 *
	 * @param playerDim la dimensione di questo giocatore, che decide il ciclo
	 * @return {@code null} se la vista di {@code dim} non è nel ciclo (una dimensione custom dove questo giocatore non è)
	 */
	@Nullable MapView viewShowing(MapView current, DimKey dim, DimKey playerDim) {
		if (current.shows(dim)) {
			return current;
		}
		return VANILLA.contains(dim) || dim.equals(playerDim) ? viewFor(dim) : null;
	}

	/** La vista dopo {@code current} in {@link #cycle}; la prima se {@code current} non c'è. */
	public MapView next(MapView current, DimKey playerDim) {
		List<MapView> views = cycle(playerDim);
		int i = views.indexOf(current);
		return views.get((i + 1) % views.size());
	}

	/** Nome tradotto di una dimensione vanilla, l'id per le altre. È anche il nome della sua vista. */
	public static Component dimName(DimKey dim) {
		if (VANILLA.contains(dim)) {
			return Component.translatable("teoe_map.view." + dim.id().substring(dim.id().indexOf(':') + 1));
		}
		return Component.literal(dim.id());
	}
}

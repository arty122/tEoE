package com.teoe.map.pin;

import com.teoe.map.action.MapAction;
import com.teoe.map.action.MapMessages;
import com.teoe.map.action.PointContext;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.session.MapSession;

import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Le azioni dei pin (WP-79): le voci del menu del punto <i>Aggiungi un pin</i> e <i>Rimuovi il pin</i> (registrate da
 * {@link com.teoe.map.action.DefaultActions}) e le funzioni comuni con la rotellina ({@code nav.NavQuickClick}: Ctrl +
 * rotellina aggiunge, rotellina su un pin toglie), con gli stessi messaggi. La logica è Java pura ({@link #add},
 * {@link #remove}, {@link #target}); {@link #report} manda i messaggi.
 * <ul>
 * <li><b>Aggiungere:</b> sul blocco esatto sotto il cursore ({@link PointContext#cursorX()}) nella dimensione della
 * vista (anche End e dimensioni custom); nell'overlay nella dimensione del giocatore: Overworld con le coordinate
 * Overworld, Nether ÷8 ({@code floorDiv}), altrove {@link Result#NO_DIMENSION}. Sopra un pin non si aggiunge nulla
 * (la voce del menu non compare, la rotellina non fa nulla); sopra un goal o un checkpoint sì.</li>
 * <li><b>Togliere:</b> subito, senza conferma né annullamento (come <i>Elimina</i> dei checkpoint, WP-60).</li>
 * </ul>
 * Main thread (il render thread di Minecraft).
 */
public final class PinActions {
	public static final String ADD_ID = "teoe_map:pin_add";
	public static final String REMOVE_ID = "teoe_map:pin_remove";
	/** Posizione nel menu: dopo le voci dei checkpoint (10..12), prima della navigazione (20). */
	public static final int ORDER = 13;

	/** L'esito di un'aggiunta o di una rimozione. */
	public enum Result {
		/** Pin aggiunto: "Pin aggiunto" nell'action bar. */
		ADDED,
		/** Pin tolto: "Pin rimosso" nell'action bar. */
		REMOVED,
		/** Il pin non c'era più (tolto nel frattempo): nessun messaggio. */
		GONE,
		/** Overlay con il giocatore fuori da Overworld e Nether: errore in chat. */
		NO_DIMENSION,
		/** Nessuna sessione: errore in chat. */
		NO_SESSION,
		/** I pin del mondo non sono ancora stati letti: errore in chat. */
		NOT_LOADED
	}

	/** Dove va un pin nuovo: dimensione e blocco. */
	public record Target(DimKey dim, int blockX, int blockZ) {
	}

	private PinActions() {
	}

	/** Le due voci, nell'ordine del menu. */
	public static List<MapAction<PointContext>> all() {
		return List.of(new Add(), new Remove());
	}

	/**
	 * Dove va il pin aggiunto dal punto {@code ctx}: vista di una dimensione → quella dimensione e il blocco sotto il
	 * cursore; overlay → la dimensione del giocatore se è l'Overworld (stesse coordinate) o il Nether (÷8 con
	 * {@code floorDiv}), altrimenti {@code null}.
	 */
	public static @Nullable Target target(PointContext ctx, @Nullable DimKey playerDim) {
		if (ctx.dataDims().size() <= 1) {
			return new Target(ctx.viewDim(), ctx.cursorX(), ctx.cursorZ());
		}
		if (playerDim == null || !ctx.shows(playerDim)) {
			return null;
		}
		if (playerDim.equals(ctx.viewDim())) {
			return new Target(playerDim, ctx.cursorX(), ctx.cursorZ());
		}
		if (playerDim.isNether() && ctx.viewDim().equals(DimKey.OVERWORLD)) {
			BlockXZ b = DimTransform.overworldToNetherBlock(ctx.cursorX(), ctx.cursorZ());
			return new Target(playerDim, b.x(), b.z());
		}
		return null;
	}

	/** Aggiunge un pin del giocatore dal punto {@code ctx} (Java puro: senza messaggi). */
	public static Result add(PointContext ctx, @Nullable DimKey playerDim, @Nullable PinStore store, long nowMillis) {
		if (store == null) {
			return Result.NO_SESSION;
		}
		Target t = target(ctx, playerDim);
		if (t == null) {
			return Result.NO_DIMENSION;
		}
		if (!store.isLoaded()) {
			return Result.NOT_LOADED;
		}
		store.add(Pin.ofPlayer(t.dim(), t.blockX(), t.blockZ(), nowMillis));
		return Result.ADDED;
	}

	/** Toglie {@code pin} (Java puro: senza messaggi). Il giocatore può togliere tutti i pin, anche delle mod. */
	public static Result remove(Pin pin, @Nullable PinStore store) {
		if (store == null) {
			return Result.NO_SESSION;
		}
		return store.remove(pin.id()) ? Result.REMOVED : Result.GONE;
	}

	/** Il messaggio di un esito: conferme nell'action bar, errori in chat ({@link MapMessages}). */
	public static void report(Result r) {
		report(r, MapMessages::info, MapMessages::error);
	}

	/** Come {@link #report(Result)}, con i messaggi dati (per i test). */
	static void report(Result r, Consumer<Component> info, Consumer<Component> error) {
		switch (r) {
			case ADDED -> info.accept(Component.translatable("teoe_map.pin.added"));
			case REMOVED -> info.accept(Component.translatable("teoe_map.pin.removed"));
			case GONE -> {
			}
			case NO_DIMENSION -> error.accept(Component.translatable("teoe_map.pin.no_dimension"));
			case NO_SESSION -> error.accept(Component.translatable("teoe_map.pin.no_session"));
			case NOT_LOADED -> error.accept(Component.translatable("teoe_map.pin.not_loaded"));
		}
	}

	/** La dimensione del giocatore, dalla sessione. */
	public static @Nullable DimKey playerDim() {
		return MapSession.current().map(MapSession::activeDim).orElse(null);
	}

	/** <i>Aggiungi un pin</i>: sul punto, non sopra un pin. */
	static final class Add implements MapAction<PointContext> {
		private final Supplier<@Nullable PinStore> store;
		private final Supplier<@Nullable DimKey> playerDim;
		private final LongSupplier clock;
		private final Consumer<Result> report;

		Add() {
			this(Pins::current, PinActions::playerDim, System::currentTimeMillis, PinActions::report);
		}

		/** Con store, giocatore, orologio e messaggi dati (per i test). */
		Add(Supplier<@Nullable PinStore> store, Supplier<@Nullable DimKey> playerDim, LongSupplier clock,
				Consumer<Result> report) {
			this.store = store;
			this.playerDim = playerDim;
			this.clock = clock;
			this.report = report;
		}

		@Override
		public String id() {
			return ADD_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.pin_add");
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return ctx.pin() == null;
		}

		@Override
		public int order() {
			return ORDER;
		}

		@Override
		public void execute(PointContext ctx) {
			report.accept(add(ctx, playerDim.get(), store.get(), clock.getAsLong()));
		}
	}

	/** <i>Rimuovi il pin</i>: solo sopra un pin. */
	static final class Remove implements MapAction<PointContext> {
		private final Supplier<@Nullable PinStore> store;
		private final Consumer<Result> report;

		Remove() {
			this(Pins::current, PinActions::report);
		}

		/** Con store e messaggi dati (per i test). */
		Remove(Supplier<@Nullable PinStore> store, Consumer<Result> report) {
			this.store = store;
			this.report = report;
		}

		@Override
		public String id() {
			return REMOVE_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.pin_remove");
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return ctx.pin() != null;
		}

		@Override
		public int order() {
			return ORDER;
		}

		@Override
		public void execute(PointContext ctx) {
			Pin pin = ctx.pin();
			if (pin != null) {
				report.accept(remove(pin, store.get()));
			}
		}
	}
}

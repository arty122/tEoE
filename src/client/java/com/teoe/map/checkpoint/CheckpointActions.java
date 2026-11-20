package com.teoe.map.checkpoint;

import com.teoe.map.action.MapAction;
import com.teoe.map.action.MapMessages;
import com.teoe.map.action.PointContext;
import com.teoe.map.compat.Client;
import com.teoe.map.session.MapSession;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Le azioni di punto dei checkpoint (SPEC §8), registrate da {@link com.teoe.map.action.DefaultActions}:
 * <i>Crea checkpoint</i> (sempre), <i>Modifica checkpoint</i> ed <i>Elimina checkpoint</i> (solo con un marker sotto
 * il cursore). Nel menu vengono dopo <i>Copia coordinate</i>.
 * <p>
 * Dal WP-16 <i>Modifica</i> ed <i>Elimina</i> compaiono solo se il marker sotto il cursore è un checkpoint salvato in
 * {@link Checkpoints#current()} ({@link #isStored}): i goal della navigazione arrivano come checkpoint sintetici e
 * non devono offrire queste voci.
 * <p>
 * Dal WP-60 <i>Elimina</i> agisce subito, senza conferma né {@code Screen}: la mappa resta aperta.
 */
public final class CheckpointActions {
	public static final String CREATE_ID = "teoe_map:checkpoint_create";
	public static final String EDIT_ID = "teoe_map:checkpoint_edit";
	public static final String DELETE_ID = "teoe_map:checkpoint_delete";

	private CheckpointActions() {
	}

	/** Le tre azioni, nell'ordine del menu. */
	public static List<MapAction<PointContext>> all() {
		return List.of(new Create(), new Edit(), new Delete());
	}

	/**
	 * {@code true} se {@code c} è un checkpoint vero, salvato in {@code store}: i marker sintetici di altri layer (i goal
	 * della navigazione, WP-16) non sono nello store e non si modificano né si eliminano.
	 */
	static boolean isStored(@Nullable Checkpoint c, @Nullable CheckpointStore store) {
		return c != null && store != null && store.get(c.id()) != null;
	}

	private static CheckpointStore storeOrError() {
		return storeOrError(Checkpoints::current, MapMessages::error);
	}

	private static @Nullable CheckpointStore storeOrError(Supplier<@Nullable CheckpointStore> source,
			Consumer<Component> error) {
		CheckpointStore store = source.get();
		if (store == null) {
			error.accept(Component.translatable("teoe_map.checkpoint.no_session"));
		}
		return store;
	}

	static final class Create implements MapAction<PointContext> {
		@Override
		public String id() {
			return CREATE_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.checkpoint_create");
		}

		@Override
		public int order() {
			return 10;
		}

		@Override
		public void execute(PointContext ctx) {
			CheckpointStore store = storeOrError();
			if (store == null) {
				return;
			}
			String name = Component.translatable("teoe_map.checkpoint.default_name", store.all().size() + 1)
					.getString();
			Client.setScreen(CheckpointEditScreen.create(ctx,
					MapSession.current().map(MapSession::activeDim).orElse(null), name));
		}
	}

	static final class Edit implements MapAction<PointContext> {
		private final Supplier<@Nullable CheckpointStore> store;

		Edit() {
			this(Checkpoints::current);
		}

		/** Con uno store dato (per i test). */
		Edit(Supplier<@Nullable CheckpointStore> store) {
			this.store = store;
		}

		@Override
		public String id() {
			return EDIT_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.checkpoint_edit", ctx.checkpoint().name());
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return isStored(ctx.checkpoint(), store.get());
		}

		@Override
		public int order() {
			return 11;
		}

		@Override
		public void execute(PointContext ctx) {
			if (storeOrError() != null) {
				Client.setScreen(CheckpointEditScreen.edit(ctx.checkpoint()));
			}
		}
	}

	static final class Delete implements MapAction<PointContext> {
		private final Supplier<@Nullable CheckpointStore> store;
		private final Consumer<Component> info;
		private final Consumer<Component> error;

		Delete() {
			this(Checkpoints::current);
		}

		/** Con uno store dato (per i test). */
		Delete(Supplier<@Nullable CheckpointStore> store) {
			this(store, MapMessages::info, MapMessages::error);
		}

		/** Con uno store e i messaggi dati (per i test: senza client {@link MapMessages} non fa nulla). */
		Delete(Supplier<@Nullable CheckpointStore> store, Consumer<Component> info, Consumer<Component> error) {
			this.store = store;
			this.info = info;
			this.error = error;
		}

		@Override
		public String id() {
			return DELETE_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.checkpoint_delete", ctx.checkpoint().name());
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return isStored(ctx.checkpoint(), store.get());
		}

		@Override
		public int order() {
			return 12;
		}

		@Override
		public void execute(PointContext ctx) {
			CheckpointStore s = storeOrError(store, error);
			if (s != null) {
				Checkpoint c = ctx.checkpoint();
				s.remove(c.id());
				info.accept(MapMessages.withDetail(Component.translatable("teoe_map.checkpoint.deleted"),
						Component.literal(c.name())));
			}
		}
	}
}

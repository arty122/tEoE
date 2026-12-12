package com.teoe.map.hide;

import static com.teoe.map.compat.Commands.argument;
import static com.teoe.map.compat.Commands.literal;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.function.Predicate;

/**
 * I comandi delle aree nascoste (WP-108), nell'albero pubblico di {@code /teoemap} (WP-107, sempre registrati):
 * <ul>
 *   <li>{@code hide <id>}: nasconde di nuovo un'area mostrata (suggerisce le aree mostrate);</li>
 *   <li>{@code show <id>}: mostra un'area nascosta (suggerisce le aree nascoste);</li>
 *   <li>{@code delete <id>}: toglie l'area dall'elenco e da {@code hidden-areas.json}, senza conferma; i chunk che
 *       nascondeva tornano visibili (suggerisce tutte le aree).</li>
 * </ul>
 * L'id si confronta senza distinguere maiuscole e minuscole; i suggerimenti vengono dal mondo corrente, filtrati per
 * prefisso. Messaggi tradotti: conferma in chat, errori (nessun mondo, aree non ancora caricate, id sconosciuto, area
 * già nascosta o mostrata) con {@code sendError}. Gli id non sono coordinate: nessun {@code CoordText}. Main thread; i
 * dati della mappa non si toccano mai.
 */
public final class HideCommands {
	private static final String ID_ARG = "id";

	private HideCommands() {
	}

	/** Aggiunge {@code hide}, {@code show} e {@code delete} a {@code root} ({@code /teoemap}) e lo restituisce. */
	public static LiteralArgumentBuilder<FabricClientCommandSource> attach(
			LiteralArgumentBuilder<FabricClientCommandSource> root) {
		return root
				.then(literal("hide").then(argument(ID_ARG, StringArgumentType.word())
						.suggests(suggest(a -> !a.hidden()))
						.executes(c -> setHidden(c, true))))
				.then(literal("show").then(argument(ID_ARG, StringArgumentType.word())
						.suggests(suggest(HiddenArea::hidden))
						.executes(c -> setHidden(c, false))))
				.then(literal("delete").then(argument(ID_ARG, StringArgumentType.word())
						.suggests(suggest(a -> true))
						.executes(HideCommands::delete)));
	}

	private static SuggestionProvider<FabricClientCommandSource> suggest(Predicate<HiddenArea> filter) {
		return (c, builder) -> {
			HiddenAreaStore store = HiddenAreas.current();
			if (store == null) {
				return builder.buildFuture();
			}
			return SharedSuggestionProvider.suggest(store.all().stream().filter(filter).map(HiddenArea::id), builder);
		};
	}

	private static int setHidden(CommandContext<FabricClientCommandSource> c, boolean hidden) {
		FabricClientCommandSource src = c.getSource();
		HiddenAreaStore store = loadedStore(src);
		if (store == null) {
			return 0;
		}
		String id = StringArgumentType.getString(c, ID_ARG);
		HiddenArea old = store.setHidden(id, hidden);
		if (old == null) {
			src.sendError(Component.translatable("teoe_map.hide.unknown", id));
			return 0;
		}
		if (old.hidden() == hidden) {
			src.sendError(Component.translatable(hidden ? "teoe_map.hide.already_hidden" : "teoe_map.hide.already_shown",
					old.id()));
			return 0;
		}
		src.sendFeedback(Component.translatable(hidden ? "teoe_map.hide.hidden" : "teoe_map.hide.shown", old.id()));
		return 1;
	}

	private static int delete(CommandContext<FabricClientCommandSource> c) {
		FabricClientCommandSource src = c.getSource();
		HiddenAreaStore store = loadedStore(src);
		if (store == null) {
			return 0;
		}
		String id = StringArgumentType.getString(c, ID_ARG);
		HiddenArea old = store.remove(id);
		if (old == null) {
			src.sendError(Component.translatable("teoe_map.hide.unknown", id));
			return 0;
		}
		src.sendFeedback(Component.translatable("teoe_map.hide.deleted", old.id()));
		return 1;
	}

	/** Lo store del mondo, caricato; altrimenti un errore e {@code null}. */
	private static @Nullable HiddenAreaStore loadedStore(FabricClientCommandSource src) {
		HiddenAreaStore store = HiddenAreas.current();
		if (store == null) {
			src.sendError(Component.translatable("teoe_map.hide.no_world"));
			return null;
		}
		if (!store.isLoaded()) {
			src.sendError(Component.translatable("teoe_map.hide.loading"));
			return null;
		}
		return store;
	}
}

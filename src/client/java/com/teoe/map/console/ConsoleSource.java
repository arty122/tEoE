package com.teoe.map.console;

import com.teoe.map.link.GoalMessage;
import com.teoe.map.storage.TileSnapshot;

import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** I dati della console (WP-134). Tutti i metodi si chiamano dai thread del server e non aspettano il gioco. */
public interface ConsoleSource {
	/** L'ultima istantanea pubblicata dal main thread, {@code null} se non ce n'è ancora una. */
	@Nullable ConsoleState state();

	/**
	 * Lettura di un tile, sul thread di IO.
	 *
	 * @throws IllegalStateException se il mondo è chiuso
	 */
	CompletableFuture<TileSnapshot> load(TileRef tile);

	/** Il registro dei tile cambiati. Un cambio di {@link ConsoleState#filter()} si pubblica prima del suo reset. */
	TileChanges changes();

	/** I testi della pagina nella lingua del gioco: codice della lingua e chiave → testo. */
	Strings strings();

	/**
	 * Accoda un goal al giocatore {@code player} ({@link ConsoleState.Player#id}) di questa istanza o di un'altra (WP-139).
	 * Un esito già completato da chi chiede (non aspetta più) annulla la richiesta, se non è ancora partita.
	 */
	CompletableFuture<GoalMessage.Outcome> goal(String player, GoalMessage.Goal goal);

	/**
	 * Manda un comando al giocatore {@code player} di questa istanza o di un'altra (WP-150). Il future riceve il primo
	 * esito; se chi chiede lo completa prima (non aspetta più), un comando non ancora partito non parte.
	 *
	 * @param later riceve l'esito definitivo quando il primo è {@code PLANNING}, al più dopo 2 minuti; altrimenti non si
	 *              chiama. Dal main thread
	 */
	CompletableFuture<GoalMessage.Outcome> command(String player, GoalMessage.Order order,
			Consumer<GoalMessage.Outcome> later);

	/** @param lang codice della lingua per l'attributo {@code lang} della pagina */
	record Strings(String lang, Map<String, String> texts) {
	}
}

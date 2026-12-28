package com.teoe.map.console;

import com.teoe.map.link.GoalMessage;
import com.teoe.map.storage.TileSnapshot;

import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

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

	/** @param lang codice della lingua per l'attributo {@code lang} della pagina */
	record Strings(String lang, Map<String, String> texts) {
	}
}

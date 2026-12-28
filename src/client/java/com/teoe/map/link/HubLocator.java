package com.teoe.map.link;

import org.jetbrains.annotations.Nullable;

import java.net.InetSocketAddress;

/**
 * Dice al peer (WP-115) dove si trova l'hub. Implementazione in gioco: {@code HubElection} (WP-116); nei test del
 * trasporto un indirizzo fisso.
 * <p>
 * <b>Thread:</b> si chiama dal thread di rete del peer; non blocca.
 */
public interface HubLocator {
	/** Indirizzo dell'hub, o {@code null} se non è ancora noto (ricerca in corso o non disponibile): il peer riprova. */
	@Nullable InetSocketAddress currentHub();

	/** Il peer non raggiunge {@code hub} o ha perso la connessione: il locator ricomincia la ricerca. */
	void hubLost(InetSocketAddress hub);

	/**
	 * L'handshake con {@code hub} non è riuscito per un rifiuto (token, versione o risposta che non è di un hub, WP-141):
	 * se l'indirizzo viene da un annuncio il locator lo lascia e ricomincia la ricerca.
	 */
	void hubRejected(InetSocketAddress hub);
}

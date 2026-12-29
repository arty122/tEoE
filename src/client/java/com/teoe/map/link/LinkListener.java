package com.teoe.map.link;

import java.util.List;

/**
 * Callback di un {@link LinkPeer} verso il gioco (WP-117: riga di stato e chat; WP-118: membri e posizioni).
 * <p>
 * <b>Thread:</b> arrivano sul thread di rete ({@code teoe-map-net}); devono essere veloci e non bloccare. Chi tocca
 * stato condiviso passa al main thread (guida §3).
 */
public interface LinkListener {
	/** Handshake riuscito e {@code HUB_INFO} ricevuto. */
	default void connected(LinkProtocol.HubInfo hub) {
	}

	/**
	 * Connessione chiusa o rifiutata (anche un tentativo non riuscito). Il peer riprova da solo finché non lo si
	 * chiude.
	 *
	 * @param detail testo per il log (es. le due versioni del protocollo), mai il token
	 */
	default void disconnected(Reason reason, String detail) {
	}

	/** I membri della stanza {@code worldId} (compreso questo peer), in ordine d'ingresso. */
	default void members(String worldId, List<LinkProtocol.Member> members) {
	}

	/** Un {@code POSITION} di un altro membro della stanza (contenuto del WP-118). */
	default void position(long senderId, byte[] payload) {
	}

	/** Un {@code QUEUES} di un altro membro della stanza (WP-145, contenuto di {@link QueueShare}). */
	default void queues(long senderId, byte[] payload) {
	}

	/** Un {@code DIRECT} di un altro membro della stanza {@code worldId} (WP-139). */
	default void direct(String worldId, long senderId, byte[] payload) {
	}

	/**
	 * La parte di questo peer di una sincronizzazione è finita: digest confrontati e tile chiesti tutti ricevuti.
	 *
	 * @param asNew         {@code true} se questo peer è il nuovo arrivato, {@code false} se è il partner
	 * @param tilesReceived tile ricevuti e passati a {@link LinkStore#applyTile}
	 * @param tilesSent     tile mandati all'altro fino a questo momento
	 */
	default void syncFinished(long otherId, boolean asNew, int tilesReceived, int tilesSent) {
	}

	/** Perché una connessione si è chiusa (il WP-117 ne fa il messaggio in chat). */
	enum Reason {
		/** Chiusa da questa parte ({@code close()}). */
		CLOSED,
		/** Hub non raggiungibile, connessione caduta o chiusa dall'altra parte. */
		IO,
		/** Nessun frame per il tempo massimo (15 s): connessione morta. */
		TIMEOUT,
		/** Token diverso tra le due istanze. */
		TOKEN,
		/** Versione del protocollo diversa. */
		VERSION,
		/** Dati non validi: frame troppo grande, non decifrabile o messaggio malformato. */
		PROTOCOL,
		/** Contatore dei frame esaurito: si riapre con chiavi nuove. */
		REKEY
	}
}

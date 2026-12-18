package com.teoe.map.link;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * La riga di stato della scheda <i>Condivisione</i> della config (WP-117, guida §7.1 e §14), in Java puro: da
 * un'istantanea dello stato ({@link Snapshot}, la dà {@link LinkClient#status()}) al testo da tradurre e al tooltip.
 * La riga dice lo stato della config <b>salvata</b> (quello della condivisione che gira), non della bozza.
 */
public final class LinkStatus {
	/** Prefisso delle chiavi di traduzione della riga di stato. */
	public static final String KEY = "teoe_map.link.status.";
	/** "%s · %s" (come {@code MapMessages.withDetail}). */
	static final String WITH_DETAIL = "teoe_map.message.with_detail";

	private LinkStatus() {
	}

	/** In che fase è la condivisione. */
	public enum Phase {
		/** {@code linkEnabled} spento. */
		OFF,
		/** Accesa con il token vuoto o più corto di {@value LinkClient#MIN_TOKEN_LENGTH} caratteri: ferma. */
		NO_TOKEN,
		/** Ricerca dell'hub o connessione in corso. */
		SEARCHING,
		/** Collegata a un hub (anche quello di questa istanza). */
		CONNECTED,
		/** L'hub ha rifiutato il token (token diverso). */
		REJECTED_TOKEN,
		/** L'hub ha un'altra versione del protocollo. */
		REJECTED_VERSION,
		/** Errore di rete dell'elezione (motivo in {@link Snapshot#problem()}), nuovo tentativo più tardi. */
		UNAVAILABLE
	}

	/** Il colore della riga. */
	public enum Tone {
		NEUTRAL,
		OK,
		ERROR
	}

	/**
	 * Un testo da tradurre: chiave e argomenti; un argomento può essere un altro {@code Text} (tradotto anche lui), gli
	 * altri si mostrano così come sono.
	 */
	public record Text(String key, List<Object> args) {
		public Text {
			Objects.requireNonNull(key, "key");
			args = List.copyOf(args);
		}

		public Text(String key, Object... args) {
			this(key, List.of(args));
		}
	}

	/** La riga: testo, colore e righe del tooltip (i giocatori della stanza; vuoto = nessun tooltip). */
	public record Line(Text text, Tone tone, List<String> tooltip) {
		public Line {
			Objects.requireNonNull(text, "text");
			Objects.requireNonNull(tone, "tone");
			tooltip = List.copyOf(tooltip);
		}
	}

	/**
	 * Istantanea dello stato.
	 *
	 * @param problem    motivo di {@link Phase#UNAVAILABLE}
	 * @param hubPlayer  giocatore dell'istanza che ospita l'hub (da {@code HUB_INFO}), solo da collegati
	 * @param hubMachine nome del PC dell'hub, solo da collegati
	 * @param hubIsSelf  l'hub è questa istanza
	 * @param room       i giocatori della stanza (questo compreso), {@code null} fuori da un server o prima della
	 *                   risposta dell'hub
	 */
	public record Snapshot(Phase phase, boolean lan, int port, HubElection.@Nullable Problem problem,
			@Nullable String hubPlayer, @Nullable String hubMachine, boolean hubIsSelf, @Nullable List<String> room) {
		public Snapshot {
			Objects.requireNonNull(phase, "phase");
			room = room == null ? null : List.copyOf(room);
		}

		/** Condivisione spenta. */
		public static Snapshot off() {
			return new Snapshot(Phase.OFF, false, 0, null, null, null, false, null);
		}

		/** Accesa ma senza un token valido. */
		public static Snapshot noToken() {
			return new Snapshot(Phase.NO_TOKEN, false, 0, null, null, null, false, null);
		}
	}

	/** La riga di stato per {@code s}. */
	public static Line line(Snapshot s) {
		return switch (s.phase()) {
			case OFF -> new Line(new Text(KEY + "off"), Tone.NEUTRAL, List.of());
			case NO_TOKEN -> new Line(new Text(KEY + "no_token", LinkClient.MIN_TOKEN_LENGTH), Tone.ERROR, List.of());
			case SEARCHING -> new Line(new Text(KEY + "searching", mode(s)), Tone.NEUTRAL, List.of());
			case REJECTED_TOKEN -> new Line(new Text(KEY + "token"), Tone.ERROR, List.of());
			case REJECTED_VERSION -> new Line(new Text(KEY + "version"), Tone.ERROR, List.of());
			case UNAVAILABLE -> new Line(unavailable(s.problem(), s.port()), Tone.ERROR, List.of());
			case CONNECTED -> connected(s);
		};
	}

	/** Il motivo di {@link Phase#UNAVAILABLE}; senza motivo, errore di rete. */
	static Text unavailable(HubElection.@Nullable Problem problem, int port) {
		if (problem == null) {
			return new Text(KEY + "network");
		}
		return switch (problem) {
			case PORT_BUSY -> new Text(KEY + "port_busy", port);
			case MULTICAST -> new Text(KEY + "multicast");
			case NETWORK -> new Text(KEY + "network");
		};
	}

	private static Line connected(Snapshot s) {
		Text hub = s.hubIsSelf()
				? new Text(KEY + "hub_self", mode(s))
				: new Text(KEY + "hub_remote", orUnknown(s.hubPlayer()), orUnknown(s.hubMachine()), mode(s));
		List<String> room = s.room();
		if (room == null) {
			return new Line(hub, Tone.OK, List.of());
		}
		Text members = room.size() <= 1 ? new Text(KEY + "room_alone") : new Text(KEY + "room", room.size());
		return new Line(new Text(WITH_DETAIL, hub, members), Tone.OK, room);
	}

	private static Text mode(Snapshot s) {
		return new Text(KEY + (s.lan() ? "mode.lan" : "mode.local"));
	}

	private static String orUnknown(@Nullable String s) {
		return s == null || s.isBlank() ? "?" : s;
	}
}

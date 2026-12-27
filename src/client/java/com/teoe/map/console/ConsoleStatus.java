package com.teoe.map.console;

import com.teoe.map.link.LinkStatus.Line;
import com.teoe.map.link.LinkStatus.Text;
import com.teoe.map.link.LinkStatus.Tone;

import java.util.ArrayList;
import java.util.List;

/**
 * La riga di stato del gruppo <i>Console web</i> della config (WP-134), in Java puro: come {@code link.LinkStatus}, dallo
 * stato delle opzioni <b>salvate</b> al testo da tradurre e al tooltip.
 */
public final class ConsoleStatus {
	public static final String KEY = "teoe_map.console.status.";
	private static final String WITH_DETAIL = "teoe_map.message.with_detail";
	/** Coppie dell'impronta per riga del tooltip. */
	private static final int PAIRS = 8;

	private ConsoleStatus() {
	}

	/** In che fase è la console. */
	public enum Phase {
		OFF,
		/** Condivisione spenta o senza un token valido. */
		NO_SHARING,
		/** Fuori da un server. */
		WAITING,
		STARTING,
		OPEN,
		PORT_BUSY,
		/** Errore di rete o Java senza {@code jdk.httpserver} (motivo nel log). */
		UNAVAILABLE
	}

	/**
	 * @param hosts       da aperta, gli indirizzi a cui risponde, il più probabile per primo
	 * @param fingerprint da aperta, l'impronta del certificato
	 * @param sessions    da aperta, gli accessi
	 */
	public record Snapshot(Phase phase, int port, List<String> hosts, String fingerprint, int sessions) {
		public Snapshot {
			hosts = List.copyOf(hosts);
		}

		/** Una fase senza indirizzi. */
		public static Snapshot of(Phase phase, int port) {
			return new Snapshot(phase, port, List.of(), "", 0);
		}
	}

	public static Line line(Snapshot s) {
		return switch (s.phase()) {
			case OFF -> line("off", Tone.NEUTRAL);
			case NO_SHARING -> line("no_sharing", Tone.ERROR);
			case WAITING -> line("waiting", Tone.NEUTRAL);
			case STARTING -> line("starting", Tone.NEUTRAL);
			case PORT_BUSY -> line("port_busy", Tone.ERROR, s.port());
			case UNAVAILABLE -> line("unavailable", Tone.ERROR);
			case OPEN -> open(s);
		};
	}

	private static Line line(String key, Tone tone, Object... args) {
		return new Line(new Text(KEY + key, args), tone, List.of());
	}

	private static Line open(Snapshot s) {
		List<String> tooltip = new ArrayList<>();
		for (String host : s.hosts()) {
			tooltip.add(url(host, s.port()));
		}
		tooltip.add("SHA-256:");
		String f = s.fingerprint();
		for (int i = 0; i < f.length(); i += PAIRS * 3) {
			tooltip.add(f.substring(i, Math.min(f.length(), i + PAIRS * 3 - 1)));
		}
		Text text = new Text(KEY + "open", s.hosts().isEmpty() ? "?" : url(s.hosts().getFirst(), s.port()));
		if (s.sessions() > 0) {
			text = new Text(WITH_DETAIL, text, s.sessions() == 1 ? new Text(KEY + "session")
					: new Text(KEY + "sessions", s.sessions()));
		}
		return new Line(text, Tone.OK, tooltip);
	}

	static String url(String host, int port) {
		return "https://" + host + ":" + port;
	}
}

package com.teoe.map.config;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.elytra.FlightMode;
import com.teoe.map.elytra.FlightSettings;
import com.teoe.map.link.LinkClient;
import com.teoe.map.minimap.MinimapPosition;
import com.teoe.map.nav.ElytraEngine;
import com.teoe.map.nav.baritone.BaritoneSupport;
import com.teoe.map.nav.follow.FollowNavigatorType;
import com.teoe.map.nav.follow.GoalSelector;
import com.teoe.map.style.MapStyle;

import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;
import java.util.regex.Pattern;

/**
 * Il modello delle voci della schermata di config (WP-76, {@link ConfigScreen}), in Java puro: categorie, gruppi
 * chiudibili e voci tipizzate che sanno leggere e scrivere un campo di una {@link TeoeMapConfig}, con il default,
 * l'intervallo (gli stessi limiti di {@code sanitize}) e le chiavi di traduzione. Qui stanno anche parsing e
 * validazione del testo dei campi numerici e dei colori, e la {@link Draft bozza} su cui lavora la schermata.
 * <p>
 * Le voci sono quelle della schermata di Cloth Config tolta nel WP-76, con le stesse chiavi; dal WP-105 le categorie
 * sono Colori (con l'Overlay), Mappa (con la Minimappa), Navigazione (con l'Elytra) e Import, dal WP-117 anche
 * Condivisione, e nelle schede le voci libere vengono prima dei gruppi, tutti chiusi. Gli stati con un colore e quelli delle trail si prendono da
 * {@link TeoeMapConfig#STATES}: nessuna voce nomina uno stato a mano.
 * <p>
 * Un campo nuovo della config = una voce qui, nella categoria giusta (GUIDE §3).
 */
public final class ConfigEntries {
	/** Prefisso delle chiavi di traduzione della config. */
	public static final String KEY = "teoe_map.config.";
	/** L'{@link Action} che apre l'import di XaeroPlus (WP-98). */
	public static final String IMPORT_XAEROPLUS = "map.import_xaeroplus";
	/** L'{@link Action} che genera il token della condivisione nella bozza e lo copia negli appunti (WP-117). */
	public static final String LINK_GENERATE_TOKEN = "link.generate_token";
	/** La {@link StatusLine} della condivisione tra istanze (WP-117). */
	public static final String LINK_STATUS = "link.status";
	/** La {@link StatusLine} della console web (WP-134). */
	public static final String CONSOLE_STATUS = "link.console_status";
	/** L'{@link Action} che chiude tutti gli accessi alla console web, subito e senza passare dalla bozza (WP-134). */
	public static final String CONSOLE_CLOSE_SESSIONS = "link.console_close_sessions";

	private static final Pattern INTEGER = Pattern.compile("-?\\d+");
	private static final Pattern DECIMAL = Pattern.compile("-?(\\d+([.,]\\d*)?|[.,]\\d+)");
	private static final Pattern COLOR = Pattern.compile("#?([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})");

	private static final List<Category> CATEGORIES = build();

	private ConfigEntries() {
	}

	// ------------------------------------------------------------------ testi

	/** Un testo da tradurre, senza classi di Minecraft (la schermata lo converte). */
	public sealed interface Label permits Key, Joined {
	}

	/** Una chiave di traduzione con i suoi argomenti. */
	public record Key(String key, List<Object> args) implements Label {
		public Key {
			Objects.requireNonNull(key);
			args = List.copyOf(args);
		}

		public Key(String key, Object... args) {
			this(key, List.of(args));
		}
	}

	/** Più testi uniti da un separatore (es. "Vecchi + Vecchi (pre-1.12)"). */
	public record Joined(List<Label> parts, String separator) implements Label {
		public Joined {
			parts = List.copyOf(parts);
			Objects.requireNonNull(separator);
		}
	}

	/** Il nome di uno stato ({@code teoe_map.state.<stato>}). */
	public static Label stateName(CellState s) {
		return new Key("teoe_map.state." + s.name().toLowerCase(Locale.ROOT));
	}

	/** Il nome di una dimensione vanilla, come {@code ViewManager.dimName} ({@code teoe_map.view.<path>}). */
	static Label dimName(DimKey dim) {
		return new Key("teoe_map.view." + dim.id().substring(dim.id().indexOf(':') + 1));
	}

	/** Il nome di un tipo di trail del follower: i nomi dei suoi stati uniti da " + " (come {@code Navigation.trailName}). */
	static Label trailName(GoalSelector.TrailType type) {
		List<Label> parts = new ArrayList<>();
		for (CellState s : type.states()) {
			parts.add(stateName(s));
		}
		return new Joined(parts, " + ");
	}

	// ------------------------------------------------------------------ struttura

	/** Il tipo di una voce: decide il controllo della schermata. */
	public enum Kind {
		/** Bottone a ciclo sì/no. */
		BOOL,
		/** Bottone a ciclo sui valori di un enum. */
		ENUM,
		/** Campo di testo intero con un intervallo. */
		INT,
		/** Slider intero con un intervallo. */
		INT_SLIDER,
		/** Slider di un valore 0..1 mostrato × 100. */
		PERCENT,
		/** Campo di testo decimale con un intervallo. */
		DOUBLE,
		/** Campo di testo {@code long} senza limiti (il seme). */
		LONG,
		/** Campo hex {@code #AARRGGBB}. */
		COLOR,
		/** Campo di testo libero, anche mascherato (WP-117: il token della condivisione). */
		TEXT
	}

	/** Una categoria (una scheda della schermata). */
	public record Category(String id, Label title, List<Node> nodes) {
		public Category {
			nodes = List.copyOf(nodes);
		}

		/** Tutte le voci della categoria, anche quelle dei gruppi, in ordine. */
		public List<Entry<?>> entries() {
			List<Entry<?>> out = new ArrayList<>();
			for (Node n : nodes) {
				switch (n) {
					case Entry<?> e -> out.add(e);
					case Group g -> out.addAll(g.entries());
					case Note note -> {
					}
					case Action action -> {
					}
					case StatusLine status -> {
					}
				}
			}
			return out;
		}
	}

	/** Un elemento di una categoria: voce, gruppo, nota, bottone o riga di stato. */
	public sealed interface Node permits Entry, Group, Note, Action, StatusLine {
	}

	/**
	 * Una riga di testo dinamico (WP-117: lo stato della condivisione tra istanze): la schermata sa dall'{@code id} da
	 * dove prenderlo e lo ricalcola a ogni frame dallo stato del gioco, non dalla bozza. Non è un campo della config.
	 */
	public record StatusLine(String id) implements Node {
	}

	/** Un testo fisso (come {@code colors.note}). */
	public record Note(Label text) implements Node {
	}

	/**
	 * Un bottone largo quanto la riga che apre un'altra schermata (WP-98: <i>Importa da XaeroPlus…</i>). Non è un campo
	 * della config: la schermata sa dall'{@code id} cosa apre e quando è attivo.
	 *
	 * @param unavailableTooltip il tooltip quando il bottone è spento (es. fuori da un mondo)
	 * @param shown              WP-155: la riga c'è solo se è vero sulla bozza, come {@link Entry#shownWhen}
	 */
	public record Action(String id, Label title, Label tooltip, Label unavailableTooltip,
			Predicate<TeoeMapConfig> shown) implements Node {
		public Action {
			Objects.requireNonNull(shown);
		}

		/** Un bottone che si vede sempre. */
		public Action(String id, Label title, Label tooltip, Label unavailableTooltip) {
			this(id, title, tooltip, unavailableTooltip, c -> true);
		}
	}

	/**
	 * Un gruppo chiudibile di voci (i colori di una dimensione, gli stati delle trail, il trail follower, l'elytra); dal
	 * WP-134 può contenere anche righe di stato e bottoni, mai un altro gruppo.
	 *
	 * @param expanded aperto all'apertura della schermata
	 */
	public record Group(String id, Label title, @Nullable Label tooltip, boolean expanded, List<Node> nodes)
			implements Node {
		public Group {
			nodes = List.copyOf(nodes);
			if (nodes.stream().anyMatch(n -> n instanceof Group)) {
				throw new IllegalArgumentException("gruppo dentro il gruppo " + id);
			}
		}

		/** Le sole voci del gruppo, in ordine. */
		public List<Entry<?>> entries() {
			List<Entry<?>> out = new ArrayList<>();
			for (Node n : nodes) {
				if (n instanceof Entry<?> e) {
					out.add(e);
				}
			}
			return out;
		}

		/** Le voci del gruppo visibili con i valori di {@code c} (WP-90, {@link Entry#isShown}), in ordine. */
		public List<Entry<?>> shownEntries(TeoeMapConfig c) {
			List<Entry<?>> out = new ArrayList<>();
			for (Entry<?> e : entries()) {
				if (e.isShown(c)) {
					out.add(e);
				}
			}
			return out;
		}
	}

	/**
	 * Una voce: legge e scrive un campo di una {@link TeoeMapConfig}. Le istanze sono uniche (si confrontano per
	 * identità).
	 *
	 * @param <T> il tipo del valore
	 */
	public abstract static sealed class Entry<T> implements Node
			permits BoolEntry, EnumEntry, IntEntry, PercentEntry, DoubleEntry, LongEntry, ColorEntry, TextFieldEntry {
		private final String id;
		private final String field;
		private final Kind kind;
		private final Label name;
		private final @Nullable Label tooltip;
		private final Function<TeoeMapConfig, T> getter;
		private final BiConsumer<TeoeMapConfig, T> setter;
		private final T defaultValue;
		private @Nullable BooleanSupplier available;
		private @Nullable Label unavailableTooltip;
		private @Nullable Predicate<TeoeMapConfig> shown;

		Entry(String id, String field, Kind kind, Label name, @Nullable Label tooltip,
				Function<TeoeMapConfig, T> getter, BiConsumer<TeoeMapConfig, T> setter, T defaultValue) {
			this.id = id;
			this.field = field;
			this.kind = kind;
			this.name = name;
			this.tooltip = tooltip;
			this.getter = getter;
			this.setter = setter;
			this.defaultValue = Objects.requireNonNull(defaultValue);
		}

		/** Identificatore unico della voce (di solito la chiave senza {@link #KEY}). */
		public String id() {
			return id;
		}

		/** Il nome del campo di {@link TeoeMapConfig} (nel JSON). */
		public String field() {
			return field;
		}

		public Kind kind() {
			return kind;
		}

		public Label name() {
			return name;
		}

		public @Nullable Label tooltip() {
			return tooltip;
		}

		public T defaultValue() {
			return defaultValue;
		}

		public T get(TeoeMapConfig c) {
			return getter.apply(c);
		}

		public void set(TeoeMapConfig c, T value) {
			setter.accept(c, Objects.requireNonNull(value));
		}

		/**
		 * WP-83: la voce si può cambiare solo se {@code available} è vero (letto a ogni apertura della schermata);
		 * altrimenti il controllo è spento, con {@code tooltip} al posto della descrizione. Il valore resta salvato.
		 */
		Entry<T> availableWhen(BooleanSupplier available, Label tooltip) {
			this.available = Objects.requireNonNull(available);
			this.unavailableTooltip = Objects.requireNonNull(tooltip);
			return this;
		}

		/** {@code false} se la voce non si può cambiare adesso (il controllo è spento, WP-83). */
		public boolean isAvailable() {
			BooleanSupplier a = available;
			return a == null || a.getAsBoolean();
		}

		/** Il tooltip della voce quando non si può cambiare ({@link #isAvailable()} falso); {@code null} se lo è sempre. */
		public @Nullable Label unavailableTooltip() {
			return unavailableTooltip;
		}

		/**
		 * WP-90: la voce ha una riga solo se {@code shown} è vero sui valori della config mostrata (nella schermata la
		 * {@link Draft#work() bozza}, non la config salvata), es. le opzioni di un navigatore del trail follower. A
		 * differenza di {@link #availableWhen} la voce nascosta non c'è proprio; il suo valore resta e si salva come gli
		 * altri. Senza condizione la voce si vede sempre.
		 */
		Entry<T> shownWhen(Predicate<TeoeMapConfig> shown) {
			this.shown = Objects.requireNonNull(shown);
			return this;
		}

		/** {@code true} se la voce si vede con i valori di {@code c} (sempre, senza condizione, WP-90). */
		public boolean isShown(TeoeMapConfig c) {
			Predicate<TeoeMapConfig> p = shown;
			return p == null || p.test(c);
		}

		/** Il valore di {@code c} è il default (come appare nella schermata). */
		public boolean isDefault(TeoeMapConfig c) {
			return same(get(c), defaultValue);
		}

		/** Due valori sono uguali per la schermata. */
		boolean same(T a, T b) {
			return a.equals(b);
		}

		/** Rimette il default in {@code c}. */
		public void reset(TeoeMapConfig c) {
			set(c, defaultValue);
		}

		/** Copia il valore di questa voce da {@code from} a {@code to}. */
		void copy(TeoeMapConfig from, TeoeMapConfig to) {
			set(to, get(from));
		}

		@Override
		public String toString() {
			return kind + " " + id;
		}
	}

	/** Una voce che si scrive in un campo di testo ({@code INT}, {@code DOUBLE}, {@code LONG}, {@code COLOR}). */
	public interface TextEntry {
		/** Il testo del campo per il valore di {@code c}. */
		String text(TeoeMapConfig c);

		/**
		 * Scrive in {@code c} il valore di {@code text} se è valido.
		 *
		 * @return {@code false} (e {@code c} non cambia) se il testo non è un valore valido
		 */
		boolean setText(TeoeMapConfig c, String text);

		/** Il carattere si può scrivere nel campo (filtro della digitazione; la validità la decide il parsing). */
		boolean allowed(char ch);

		/** I caratteri massimi del campo. */
		default int maxLength() {
			return 32;
		}

		/** WP-117: il campo mostra asterischi al posto del testo, tranne mentre lo si modifica. */
		default boolean masked() {
			return false;
		}
	}

	/** Una voce con uno slider di interi ({@code INT_SLIDER}, {@code PERCENT}). */
	public interface SliderEntry {
		int sliderMin();

		int sliderMax();

		/** La posizione dello slider per il valore di {@code c}, in {@link #sliderMin()}..{@link #sliderMax()}. */
		int sliderValue(TeoeMapConfig c);

		/** Scrive in {@code c} il valore della posizione {@code v} (riportata nell'intervallo). */
		void setSliderValue(TeoeMapConfig c, int v);

		/** Il testo dello slider nella posizione {@code v} (es. {@code "128 px"}, {@code "45%"}). */
		String sliderText(int v);
	}

	/** Sì/no. */
	public static final class BoolEntry extends Entry<Boolean> {
		BoolEntry(String id, String field, Label name, @Nullable Label tooltip, Function<TeoeMapConfig, Boolean> getter,
				BiConsumer<TeoeMapConfig, Boolean> setter, boolean defaultValue) {
			super(id, field, Kind.BOOL, name, tooltip, getter, setter, defaultValue);
		}
	}

	/** Uno dei valori di un enum, ognuno col suo nome tradotto. */
	public static final class EnumEntry<E extends Enum<E>> extends Entry<E> {
		private final List<E> values;
		private final Function<E, Label> valueName;

		EnumEntry(String id, String field, List<E> values, Label name, @Nullable Label tooltip,
				Function<TeoeMapConfig, E> getter, BiConsumer<TeoeMapConfig, E> setter, E defaultValue,
				Function<E, Label> valueName) {
			super(id, field, Kind.ENUM, name, tooltip, getter, setter, defaultValue);
			this.values = List.copyOf(values);
			this.valueName = valueName;
		}

		public List<E> values() {
			return values;
		}

		public Label valueName(E value) {
			return valueName.apply(value);
		}
	}

	/** Un intero in {@code min..max}: campo di testo ({@code INT}) o slider ({@code INT_SLIDER}, con un'unità). */
	public static final class IntEntry extends Entry<Integer> implements TextEntry, SliderEntry {
		private final int min;
		private final int max;
		private final String unit;

		IntEntry(String id, String field, Kind kind, Label name, @Nullable Label tooltip,
				Function<TeoeMapConfig, Integer> getter, BiConsumer<TeoeMapConfig, Integer> setter, int defaultValue,
				int min, int max, String unit) {
			super(id, field, kind, name, tooltip, getter, setter, defaultValue);
			if (kind != Kind.INT && kind != Kind.INT_SLIDER) {
				throw new IllegalArgumentException(kind.name());
			}
			this.min = min;
			this.max = max;
			this.unit = unit;
		}

		public int min() {
			return min;
		}

		public int max() {
			return max;
		}

		/** L'intero in {@code text} se sta in {@code min..max}, altrimenti {@code null}. */
		public @Nullable Integer parse(String text) {
			Long v = parseLong(text);
			return v != null && v >= min && v <= max ? (int) (long) v : null;
		}

		@Override
		public String text(TeoeMapConfig c) {
			return Integer.toString(get(c));
		}

		@Override
		public boolean setText(TeoeMapConfig c, String text) {
			Integer v = parse(text);
			if (v != null) {
				set(c, v);
			}
			return v != null;
		}

		@Override
		public boolean allowed(char ch) {
			return Character.isDigit(ch) || (ch == '-' && min < 0);
		}

		@Override
		public int sliderMin() {
			return min;
		}

		@Override
		public int sliderMax() {
			return max;
		}

		@Override
		public int sliderValue(TeoeMapConfig c) {
			return Math.clamp(get(c), min, max);
		}

		@Override
		public void setSliderValue(TeoeMapConfig c, int v) {
			set(c, Math.clamp(v, min, max));
		}

		@Override
		public String sliderText(int v) {
			return v + unit;
		}
	}

	/**
	 * Un valore {@code float} 0..1 mostrato come percentuale intera ({@code minPercent}..100), come la vecchia
	 * schermata. Il valore resta quello della config finché lo slider non si muove.
	 */
	public static final class PercentEntry extends Entry<Float> implements SliderEntry {
		private final int minPercent;

		PercentEntry(String id, String field, Label name, @Nullable Label tooltip, Function<TeoeMapConfig, Float> getter,
				BiConsumer<TeoeMapConfig, Float> setter, float defaultValue, int minPercent) {
			super(id, field, Kind.PERCENT, name, tooltip, getter, setter, defaultValue);
			this.minPercent = minPercent;
		}

		/** Il valore 0..1 come percentuale intera. */
		public static int percent(float value) {
			return Math.round(value * 100);
		}

		@Override
		boolean same(Float a, Float b) {
			return percent(a) == percent(b);
		}

		@Override
		public int sliderMin() {
			return minPercent;
		}

		@Override
		public int sliderMax() {
			return 100;
		}

		@Override
		public int sliderValue(TeoeMapConfig c) {
			return Math.clamp(percent(get(c)), minPercent, 100);
		}

		@Override
		public void setSliderValue(TeoeMapConfig c, int v) {
			set(c, Math.clamp(v, minPercent, 100) / 100f);
		}

		@Override
		public String sliderText(int v) {
			return v + "%";
		}
	}

	/** Un decimale in {@code min..max}; nel campo si accettano punto e virgola. */
	public static final class DoubleEntry extends Entry<Double> implements TextEntry {
		/** Le cifre decimali mostrate nel campo (un valore con più cifre si arrotonda solo nel testo). */
		static final int DECIMALS = 3;
		private final double min;
		private final double max;

		DoubleEntry(String id, String field, Label name, @Nullable Label tooltip, Function<TeoeMapConfig, Double> getter,
				BiConsumer<TeoeMapConfig, Double> setter, double defaultValue, double min, double max) {
			super(id, field, Kind.DOUBLE, name, tooltip, getter, setter, defaultValue);
			this.min = min;
			this.max = max;
		}

		public double min() {
			return min;
		}

		public double max() {
			return max;
		}

		/** Il decimale in {@code text} se sta in {@code min..max}, altrimenti {@code null}. */
		public @Nullable Double parse(String text) {
			Double v = parseDecimal(text);
			return v != null && v >= min && v <= max ? v : null;
		}

		@Override
		public String text(TeoeMapConfig c) {
			return formatDecimal(get(c));
		}

		@Override
		public boolean setText(TeoeMapConfig c, String text) {
			Double v = parse(text);
			if (v != null) {
				set(c, v);
			}
			return v != null;
		}

		@Override
		public boolean allowed(char ch) {
			return Character.isDigit(ch) || ch == '.' || ch == ',' || (ch == '-' && min < 0);
		}
	}

	/** Un {@code long} qualsiasi (il seme del Nether), con il segno. */
	public static final class LongEntry extends Entry<Long> implements TextEntry {
		LongEntry(String id, String field, Label name, @Nullable Label tooltip, Function<TeoeMapConfig, Long> getter,
				BiConsumer<TeoeMapConfig, Long> setter, long defaultValue) {
			super(id, field, Kind.LONG, name, tooltip, getter, setter, defaultValue);
		}

		@Override
		public String text(TeoeMapConfig c) {
			return Long.toString(get(c));
		}

		@Override
		public boolean setText(TeoeMapConfig c, String text) {
			Long v = parseLong(text);
			if (v != null) {
				set(c, v);
			}
			return v != null;
		}

		@Override
		public boolean allowed(char ch) {
			return Character.isDigit(ch) || ch == '-';
		}
	}

	/**
	 * Un colore ARGB: di uno stato in una dimensione o, dal WP-94, di un campo a sé (le highway); nel campo
	 * {@code #AARRGGBB} (anche {@code #RRGGBB}, opaco).
	 */
	public static final class ColorEntry extends Entry<Integer> implements TextEntry {
		ColorEntry(String id, DimKey dim, CellState state) {
			super(id, "colors", Kind.COLOR, stateName(state), null, c -> c.color(dim, state),
					(c, argb) -> c.setColor(dim, state, argb), TeoeMapConfig.defaultColor(state));
		}

		ColorEntry(String id, String field, Label name, @Nullable Label tooltip, Function<TeoeMapConfig, Integer> get,
				BiConsumer<TeoeMapConfig, Integer> set, int def) {
			super(id, field, Kind.COLOR, name, tooltip, get, set, def);
		}

		@Override
		public String text(TeoeMapConfig c) {
			return TeoeMapConfig.formatColor(get(c));
		}

		@Override
		public boolean setText(TeoeMapConfig c, String text) {
			Integer v = parseColor(text);
			if (v != null) {
				set(c, v);
			}
			return v != null;
		}

		@Override
		public boolean allowed(char ch) {
			return ch == '#' || Character.digit(ch, 16) >= 0;
		}
	}

	/**
	 * Un testo libero ({@code TEXT}, WP-117), sempre valido: il campo accetta solo i caratteri di {@code allowed} e al
	 * più {@code maxLength}; il valore salvato è quello di {@code normalize} (es. senza spazi in fondo). Con
	 * {@code masked} il campo mostra asterischi, tranne mentre lo si modifica.
	 */
	public static final class TextFieldEntry extends Entry<String> implements TextEntry {
		private final int maxLength;
		private final boolean masked;
		private final IntPredicate allowed;
		private final Function<String, String> normalize;

		TextFieldEntry(String id, String field, Label name, @Nullable Label tooltip, Function<TeoeMapConfig, String> get,
				BiConsumer<TeoeMapConfig, String> set, String def, int maxLength, boolean masked, IntPredicate allowed,
				Function<String, String> normalize) {
			super(id, field, Kind.TEXT, name, tooltip, get, set, def);
			this.maxLength = maxLength;
			this.masked = masked;
			this.allowed = allowed;
			this.normalize = normalize;
		}

		@Override
		public String text(TeoeMapConfig c) {
			return get(c);
		}

		/** Sempre valido: si salva il testo normalizzato (i caratteri non ammessi li ferma già il filtro del campo). */
		@Override
		public boolean setText(TeoeMapConfig c, String text) {
			StringBuilder b = new StringBuilder(text.length());
			text.codePoints().filter(allowed).forEach(b::appendCodePoint);
			set(c, normalize.apply(b.toString()));
			return true;
		}

		@Override
		public boolean allowed(char ch) {
			return allowed.test(ch);
		}

		@Override
		public int maxLength() {
			return maxLength;
		}

		@Override
		public boolean masked() {
			return masked;
		}
	}

	/**
	 * WP-117: un token nuovo ({@link LinkClient#newToken}) nella <b>bozza</b>, al posto di quello scritto; si salva con
	 * <i>Fatto</i> come ogni altra voce. La schermata lo copia anche negli appunti.
	 *
	 * @return il token
	 */
	public static String generateToken(Draft draft, RandomGenerator random) {
		String token = LinkClient.newToken(random);
		draft.setText(linkToken(), token);
		return token;
	}

	/** La voce del token della condivisione. */
	static TextFieldEntry linkToken() {
		for (Entry<?> e : all()) {
			if (e instanceof TextFieldEntry t && t.field().equals("linkToken")) {
				return t;
			}
		}
		throw new IllegalStateException("voce del token mancante");
	}

	// ------------------------------------------------------------------ parsing (puro)

	/** Un intero con il segno ({@code long}), senza spazi né altri caratteri; {@code null} se non lo è o è troppo grande. */
	public static @Nullable Long parseLong(String text) {
		String t = text.strip();
		if (!INTEGER.matcher(t).matches()) {
			return null;
		}
		try {
			return Long.parseLong(t);
		} catch (NumberFormatException e) {
			return null; // fuori dal long
		}
	}

	/** Un decimale con il punto o la virgola ({@code 0,5}, {@code 1.25}, {@code .5}); {@code null} se non lo è. */
	public static @Nullable Double parseDecimal(String text) {
		String t = text.strip();
		if (!DECIMAL.matcher(t).matches()) {
			return null;
		}
		double v = Double.parseDouble(t.replace(',', '.'));
		return Double.isFinite(v) ? v : null;
	}

	/** {@code #AARRGGBB} o {@code #RRGGBB} (opaco), il {@code #} facoltativo; {@code null} se non è un colore. */
	public static @Nullable Integer parseColor(String text) {
		String t = text.strip();
		return COLOR.matcher(t).matches() ? TeoeMapConfig.parseColor(t) : null;
	}

	/** Un decimale con al più {@value DoubleEntry#DECIMALS} cifre dopo il punto, senza zeri in fondo ({@code 1.5}, {@code 2}). */
	public static String formatDecimal(double v) {
		BigDecimal d = BigDecimal.valueOf(v).setScale(DoubleEntry.DECIMALS, RoundingMode.HALF_UP).stripTrailingZeros();
		return d.scale() < 0 ? d.setScale(0).toPlainString() : d.toPlainString();
	}

	// ------------------------------------------------------------------ bozza

	/**
	 * La bozza della schermata: una copia della config su cui lavorano i controlli, più il testo dei campi non validi.
	 * {@link #applyTo} copia i valori delle voci nella config vera (<i>Fatto</i>); se la bozza si butta (<i>Annulla</i>,
	 * {@code ESC}) la config non cambia. Solo main thread.
	 * <p>
	 * WP-90: una voce che un cambio della bozza nasconde ({@link Entry#isShown}) tiene il suo valore, ma un suo testo non
	 * valido si scarta (resta l'ultimo valore valido): così un campo che non si vede non blocca <i>Fatto</i>.
	 */
	public static final class Draft {
		private final TeoeMapConfig work;
		/** Voci il cui campo ha un testo non valido → quel testo (la bozza tiene l'ultimo valore valido). */
		private final Map<Object, String> invalid = new IdentityHashMap<>();

		/** Una bozza con i valori di {@code source} ({@code source} non si tocca). */
		public Draft(TeoeMapConfig source) {
			this.work = source.copy();
		}

		/** La copia su cui si lavora. */
		public TeoeMapConfig work() {
			return work;
		}

		public <T> T get(Entry<T> e) {
			return e.get(work);
		}

		public <T> void set(Entry<T> e, T value) {
			e.set(work, value);
			invalid.remove(e);
			dropHiddenInvalid();
		}

		/** Il testo del campo di {@code e}: quello scritto se non è valido, altrimenti il valore della bozza. */
		public String text(TextEntry e) {
			String raw = invalid.get(e);
			return raw != null ? raw : e.text(work);
		}

		/**
		 * Il testo scritto nel campo di {@code e}: se è valido diventa il valore della bozza, altrimenti si ricorda
		 * come non valido (e <i>Fatto</i> si blocca).
		 *
		 * @return {@code true} se il testo è valido
		 */
		public boolean setText(TextEntry e, String text) {
			if (e.setText(work, text)) {
				invalid.remove(e);
				dropHiddenInvalid();
				return true;
			}
			invalid.put(e, text);
			return false;
		}

		/** La posizione {@code v} dello slider di {@code e}. */
		public void setSlider(SliderEntry e, int v) {
			e.setSliderValue(work, v);
			invalid.remove(e);
			dropHiddenInvalid();
		}

		/** {@code true} se {@code e} si vede con i valori della bozza (WP-90). */
		public boolean isShown(Entry<?> e) {
			return e.isShown(work);
		}

		/** WP-90: scarta il testo non valido delle voci che la bozza adesso nasconde (resta l'ultimo valore valido). */
		private void dropHiddenInvalid() {
			invalid.keySet().removeIf(k -> k instanceof Entry<?> e && !e.isShown(work));
		}

		/** {@code false} se il campo di {@code e} ha un testo non valido. */
		public boolean isValid(Entry<?> e) {
			return !invalid.containsKey(e);
		}

		/** Il valore di {@code e} è il default e il campo è valido: il bottone del ripristino è spento. */
		public boolean isDefault(Entry<?> e) {
			return isValid(e) && e.isDefault(work);
		}

		/** Rimette il default di {@code e} (e il campo torna valido). */
		public void reset(Entry<?> e) {
			e.reset(work);
			invalid.remove(e);
			dropHiddenInvalid();
		}

		/** Nessun campo non valido: <i>Fatto</i> è attivo. */
		public boolean canApply() {
			return invalid.isEmpty();
		}

		/**
		 * Copia nella config {@code target} i valori di tutte le voci (gli altri campi, come i colori delle dimensioni
		 * custom, restano). Non salva: dopo si chiama {@link TeoeMapConfig#save()}.
		 *
		 * @throws IllegalStateException se un campo non è valido
		 */
		public void applyTo(TeoeMapConfig target) {
			if (!canApply()) {
				throw new IllegalStateException("campi non validi: " + invalid.keySet());
			}
			for (Category cat : CATEGORIES) {
				for (Entry<?> e : cat.entries()) {
					e.copy(work, target);
				}
			}
		}
	}

	// ------------------------------------------------------------------ le voci

	/** Le categorie della schermata, in ordine. */
	public static List<Category> categories() {
		return CATEGORIES;
	}

	/** Tutte le voci, in ordine. */
	public static List<Entry<?>> all() {
		List<Entry<?>> out = new ArrayList<>();
		for (Category c : CATEGORIES) {
			out.addAll(c.entries());
		}
		return out;
	}

	private static Label key(String id) {
		return new Key(KEY + id);
	}

	private static Label tip(String id, Object... args) {
		return new Key(KEY + id + ".tooltip", args);
	}

	private static BoolEntry toggle(String id, String field, boolean withTooltip, Function<TeoeMapConfig, Boolean> get,
			BiConsumer<TeoeMapConfig, Boolean> set, boolean def) {
		return new BoolEntry(id, field, key(id), withTooltip ? tip(id) : null, get, set, def);
	}

	private static IntEntry intField(String id, String field, Function<TeoeMapConfig, Integer> get,
			BiConsumer<TeoeMapConfig, Integer> set, int def, int min, int max) {
		return new IntEntry(id, field, Kind.INT, key(id), tip(id, min, max), get, set, def, min, max, "");
	}

	private static PercentEntry percent(String id, String field, Function<TeoeMapConfig, Float> get,
			BiConsumer<TeoeMapConfig, Float> set, float def, int minPercent) {
		return new PercentEntry(id, field, key(id), tip(id), get, set, def, minPercent);
	}

	private static <E extends Enum<E>> EnumEntry<E> enumField(String id, String field, Function<TeoeMapConfig, E> get,
			BiConsumer<TeoeMapConfig, E> set, E def, Function<E, Label> valueName) {
		return enumField(id, field, List.of(def.getDeclaringClass().getEnumConstants()), get, set, def, valueName);
	}

	/** Come sopra, ma si scelgono solo {@code values} (WP-133). */
	private static <E extends Enum<E>> EnumEntry<E> enumField(String id, String field, List<E> values,
			Function<TeoeMapConfig, E> get, BiConsumer<TeoeMapConfig, E> set, E def, Function<E, Label> valueName) {
		return new EnumEntry<>(id, field, values, key(id), tip(id), get, set, def, valueName);
	}

	/** Il nome di un valore di un enum: {@code <prefisso>.<valore in minuscolo>}. */
	private static <E extends Enum<E>> Function<E, Label> enumNames(String prefix) {
		return v -> key(prefix + "." + v.name().toLowerCase(Locale.ROOT));
	}

	private static List<Category> build() {
		TeoeMapConfig d = new TeoeMapConfig(); // default
		List<Category> out = new ArrayList<>();

		// Colori: la nota, poi un gruppo per dimensione, una voce per stato, e l'Overlay (WP-105: tutti chiusi).
		List<Node> colors = new ArrayList<>();
		colors.add(new Note(key("colors.note")));
		for (DimKey dim : TeoeMapConfig.KNOWN_DIMS) {
			String path = dim.id().substring(dim.id().indexOf(':') + 1);
			List<Node> entries = new ArrayList<>();
			for (CellState s : TeoeMapConfig.STATES) {
				entries.add(new ColorEntry("colors." + path + "." + s.name().toLowerCase(Locale.ROOT), dim, s));
			}
			colors.add(new Group("colors." + path, dimName(dim), null, false, entries));
		}
		// WP-105: le opzioni dell'overlay, prima nella loro scheda
		colors.add(new Group("colors.overlay", key("overlay"), tip("overlay"), false, List.of(
				percent("overlay.nether_alpha", "overlayNetherAlpha", c -> c.overlayNetherAlpha,
						(c, v) -> c.overlayNetherAlpha = v, d.overlayNetherAlpha, 0),
				percent("overlay.inset", "overlayInset", c -> c.overlayInset, (c, v) -> c.overlayInset = v,
						d.overlayInset, Math.round(TeoeMapConfig.MIN_OVERLAY_INSET * 100)))));
		out.add(new Category("colors", key("colors"), colors));

		// Mappa (WP-105): prima le voci libere, poi i gruppi, tutti chiusi; la minimappa non ha più una scheda.
		out.add(new Category("map", key("map"), List.of(
				toggle("map.hide_coords", "hideCoords", true, c -> c.hideCoords, (c, v) -> c.hideCoords = v,
						d.hideCoords),
				toggle("map.screenshot_max_quality", "screenshotMaxQuality", true, c -> c.screenshotMaxQuality,
						(c, v) -> c.screenshotMaxQuality = v, d.screenshotMaxQuality),
				toggle("map.screenshot_checkpoints", "screenshotCheckpoints", true, c -> c.screenshotCheckpoints,
						(c, v) -> c.screenshotCheckpoints = v, d.screenshotCheckpoints),
				toggle("map.screenshot_pins", "screenshotPins", true, c -> c.screenshotPins,
						(c, v) -> c.screenshotPins = v, d.screenshotPins),
				new Group("map.visuals", key("map.visuals"), null, false, List.of(
						enumField("map.style", "mapStyle", c -> c.mapStyle, (c, v) -> c.mapStyle = v, d.mapStyle,
								ConfigEntries.<MapStyle>enumNames("map.style")), // WP-153
						toggle("map.animations", "mapAnimations", true, c -> c.mapAnimations,
								(c, v) -> c.mapAnimations = v, d.mapAnimations),
						toggle("map.show_pins", "showPins", true, c -> c.showPins, (c, v) -> c.showPins = v,
								d.showPins),
						toggle("map.grid", "showGrid", false, c -> c.showGrid, (c, v) -> c.showGrid = v, d.showGrid),
						percent("map.background", "backgroundOpacity", c -> c.backgroundOpacity,
								(c, v) -> c.backgroundOpacity = v, d.backgroundOpacity, 0))),
				new Group("map.minimap", key("minimap"), null, false, List.of(
						toggle("minimap.enabled", "minimapEnabled", true, c -> c.minimapEnabled,
								(c, v) -> c.minimapEnabled = v, d.minimapEnabled),
						enumField("minimap.position", "minimapPosition", c -> c.minimapPosition,
								(c, v) -> c.minimapPosition = v, d.minimapPosition,
								ConfigEntries.<MinimapPosition>enumNames("minimap.position")),
						new IntEntry("minimap.size", "minimapSize", Kind.INT_SLIDER, key("minimap.size"),
								tip("minimap.size"), c -> c.minimapSize, (c, v) -> c.minimapSize = v, d.minimapSize,
								TeoeMapConfig.MIN_MINIMAP_SIZE, TeoeMapConfig.MAX_MINIMAP_SIZE, " px"))),
				// WP-94: gruppo chiudibile delle highway, chiuso di default.
				new Group("map.highways", key("map.highways"), tip("map.highways"), false, List.of(
						toggle("map.show_highways", "showHighways", true, c -> c.showHighways,
								(c, v) -> c.showHighways = v, d.showHighways),
						new ColorEntry("map.highway_color", "highwayColor", key("map.highway_color"),
								tip("map.highway_color"), TeoeMapConfig::highwayArgb,
								(c, argb) -> c.highwayColor = TeoeMapConfig.formatColor(argb), d.highwayArgb()))),
				// WP-95: gruppo chiudibile dei disegni, chiuso di default; WP-97: solo lo stile di default delle forme
				// nuove (via Mostra i disegni).
				new Group("map.drawings", key("map.drawings"), tip("map.drawings"), false, List.of(
						new ColorEntry("map.drawing_line_color", "drawingLineColor", key("map.drawing_line_color"),
								tip("map.drawing_line_color"), TeoeMapConfig::drawingLineArgb,
								(c, argb) -> c.drawingLineColor = TeoeMapConfig.formatColor(argb), d.drawingLineArgb()),
						new IntEntry("map.drawing_line_width", "drawingLineWidth", Kind.INT_SLIDER,
								key("map.drawing_line_width"), tip("map.drawing_line_width"), c -> c.drawingLineWidth,
								(c, v) -> c.drawingLineWidth = v, d.drawingLineWidth,
								TeoeMapConfig.MIN_DRAWING_LINE_WIDTH, TeoeMapConfig.MAX_DRAWING_LINE_WIDTH, " px"),
						new ColorEntry("map.drawing_fill_color", "drawingFillColor", key("map.drawing_fill_color"),
								tip("map.drawing_fill_color"), TeoeMapConfig::drawingFillArgb,
								(c, argb) -> c.drawingFillColor = TeoeMapConfig.formatColor(argb),
								d.drawingFillArgb()))))));

		// Navigazione (WP-105): prima le voci libere, poi i gruppi, tutti chiusi.
		List<Node> nav = new ArrayList<>();
		nav.add(intField("nav.baritone_reach", "navBaritoneReachRadius", c -> c.navBaritoneReachRadius,
				(c, v) -> c.navBaritoneReachRadius = v, d.navBaritoneReachRadius, TeoeMapConfig.MIN_NAV_REACH_RADIUS,
				TeoeMapConfig.MAX_NAV_REACH_RADIUS));
		nav.add(intField("nav.look_reach", "navLookReachRadius", c -> c.navLookReachRadius,
				(c, v) -> c.navLookReachRadius = v, d.navLookReachRadius, TeoeMapConfig.MIN_NAV_REACH_RADIUS,
				TeoeMapConfig.MAX_NAV_REACH_RADIUS));
		nav.add(intField("nav.row_gap", "navRowGap", c -> c.navRowGap, (c, v) -> c.navRowGap = v, d.navRowGap,
				TeoeMapConfig.MIN_NAV_GAP, TeoeMapConfig.MAX_NAV_GAP));
		nav.add(intField("nav.spiral_gap", "navSpiralGap", c -> c.navSpiralGap, (c, v) -> c.navSpiralGap = v,
				d.navSpiralGap, TeoeMapConfig.MIN_NAV_GAP, TeoeMapConfig.MAX_NAV_GAP));
		nav.add(intField("nav.spiral_turns", "navSpiralTurns", c -> c.navSpiralTurns, (c, v) -> c.navSpiralTurns = v,
				d.navSpiralTurns, TeoeMapConfig.MIN_NAV_SPIRAL_TURNS, TeoeMapConfig.MAX_NAV_SPIRAL_TURNS));
		nav.add(intField("nav.queue_end_disconnect", "navQueueEndDisconnectMinutes",
				c -> c.navQueueEndDisconnectMinutes, (c, v) -> c.navQueueEndDisconnectMinutes = v,
				d.navQueueEndDisconnectMinutes, TeoeMapConfig.MIN_NAV_QUEUE_END_DISCONNECT_MINUTES,
				TeoeMapConfig.MAX_NAV_QUEUE_END_DISCONNECT_MINUTES));
		// Gli stati delle trail: un interruttore per stato (nessuno → default, lo decide sanitize al salvataggio).
		List<Node> trailStates = new ArrayList<>();
		for (CellState s : TeoeMapConfig.STATES) {
			trailStates.add(new BoolEntry("nav.trail_states." + s.name().toLowerCase(Locale.ROOT), "navTrailStates",
					stateName(s), null, c -> c.navTrailStates.contains(s), (c, v) -> setTrailState(c, s, v),
					d.navTrailStates.contains(s)));
		}
		nav.add(new Group("nav.trail_states", key("nav.trail_states"), tip("nav.trail_states"), false, trailStates));
		// WP-105: le opzioni di "Carica in OW le trail del Nether"
		nav.add(new Group("nav.mirrorer", key("nav.mirrorer"), tip("nav.mirrorer"), false, List.of(
				intField("nav.trail_edge_exclusion", "navTrailEdgeExclusion", c -> c.navTrailEdgeExclusion,
						(c, v) -> c.navTrailEdgeExclusion = v, d.navTrailEdgeExclusion,
						TeoeMapConfig.MIN_NAV_TRAIL_EDGE_EXCLUSION, TeoeMapConfig.MAX_NAV_TRAIL_EDGE_EXCLUSION),
				toggle("nav.trail_fill", "navTrailFill", true, c -> c.navTrailFill, (c, v) -> c.navTrailFill = v,
						d.navTrailFill),
				intField("nav.trail_fill_radius", "navTrailFillRadius", c -> c.navTrailFillRadius,
						(c, v) -> c.navTrailFillRadius = v, d.navTrailFillRadius,
						TeoeMapConfig.MIN_NAV_TRAIL_FILL_RADIUS, TeoeMapConfig.MAX_NAV_TRAIL_FILL_RADIUS),
				toggle("nav.trail_skip_loaded", "navTrailSkipLoaded", true, c -> c.navTrailSkipLoaded,
						(c, v) -> c.navTrailSkipLoaded = v, d.navTrailSkipLoaded))));
		// Trail follower (WP-47): tutte le sue opzioni in un gruppo chiuso. WP-90: le comuni sempre, le altre solo con il
		// navigatore che le usa (sulla bozza: cambiando il navigatore le righe cambiano subito).
		Predicate<TeoeMapConfig> skeleton = navigator(FollowNavigatorType.SKELETON);
		nav.add(new Group("nav.follow", key("nav.follow"), tip("nav.follow"), false, List.of(
				enumField("nav.follow_navigator", "navFollowNavigator", FollowNavigatorType.SELECTABLE,
						c -> c.navFollowNavigator, (c, v) -> c.navFollowNavigator = v, d.navFollowNavigator,
						ConfigEntries.<FollowNavigatorType>enumNames("nav.follow_navigator")),
				enumField("nav.follow_trail", "navFollowTrail", c -> c.navFollowTrail, (c, v) -> c.navFollowTrail = v,
						d.navFollowTrail, ConfigEntries::trailName),
				intField("nav.follow_skeleton_goal_margin", "navFollowSkeletonGoalMargin",
						c -> c.navFollowSkeletonGoalMargin, (c, v) -> c.navFollowSkeletonGoalMargin = v,
						d.navFollowSkeletonGoalMargin, TeoeMapConfig.MIN_NAV_FOLLOW_SKELETON_GOAL_MARGIN,
						TeoeMapConfig.MAX_NAV_FOLLOW_SKELETON_GOAL_MARGIN).shownWhen(skeleton),
				intField("nav.follow_direction_window", "navFollowDirectionWindow", c -> c.navFollowDirectionWindow,
						(c, v) -> c.navFollowDirectionWindow = v, d.navFollowDirectionWindow,
						TeoeMapConfig.MIN_NAV_FOLLOW_DIRECTION_WINDOW, TeoeMapConfig.MAX_NAV_FOLLOW_DIRECTION_WINDOW),
				intField("nav.follow_log_size", "navFollowLogSize", c -> c.navFollowLogSize,
						(c, v) -> c.navFollowLogSize = v, d.navFollowLogSize, TeoeMapConfig.MIN_NAV_FOLLOW_LOG_SIZE,
						TeoeMapConfig.MAX_NAV_FOLLOW_LOG_SIZE))));
		// Elytra (WP-105: prima una scheda a sé). Con Baritone (scelto e installato) la modalità e la velocità non
		// contano; la velocità vale solo in Vanilla e Packet, i fuochi solo in Legit (o con Baritone).
		Predicate<TeoeMapConfig> modPilot = c -> modPilot(c, BaritoneSupport.isAvailable());
		Predicate<TeoeMapConfig> setSpeed = c -> setSpeedFlight(c, BaritoneSupport.isAvailable());
		nav.add(new Group("nav.elytra", key("elytra"), null, false, List.of(
				// WP-83: in cima; senza Baritone il controllo è spento
				enumField("elytra.engine", "navElytraEngine", c -> c.navElytraEngine,
						(c, v) -> c.navElytraEngine = v, d.navElytraEngine,
						ConfigEntries.<ElytraEngine>enumNames("elytra.engine"))
						.availableWhen(BaritoneSupport::isAvailable, key("elytra.engine.unavailable")),
				toggle("elytra.predict_terrain", "elytraPredictTerrain", true, c -> c.elytraPredictTerrain,
						(c, v) -> c.elytraPredictTerrain = v, d.elytraPredictTerrain),
				new LongEntry("elytra.nether_seed", "elytraNetherSeed", key("elytra.nether_seed"),
						tip("elytra.nether_seed"), c -> c.elytraNetherSeed, (c, v) -> c.elytraNetherSeed = v,
						d.elytraNetherSeed),
				enumField("elytra.flight_mode", "elytraFlightMode", c -> c.elytraFlightMode,
						(c, v) -> c.elytraFlightMode = v, d.elytraFlightMode,
						ConfigEntries.<FlightMode>enumNames("elytra.flight_mode")).shownWhen(modPilot),
				intField("elytra.flight_speed", "elytraFlightSpeed", c -> c.elytraFlightSpeed,
						(c, v) -> c.elytraFlightSpeed = v, d.elytraFlightSpeed, FlightSettings.MIN_FLIGHT_SPEED,
						FlightSettings.MAX_FLIGHT_SPEED).shownWhen(setSpeed),
				intField("elytra.unloaded_chunk_margin", "elytraUnloadedChunkMargin", c -> c.elytraUnloadedChunkMargin,
						(c, v) -> c.elytraUnloadedChunkMargin = v, d.elytraUnloadedChunkMargin, 0,
						FlightSettings.MAX_UNLOADED_CHUNK_MARGIN),
				toggle("elytra.auto_swap", "elytraAutoSwap", true, c -> c.elytraAutoSwap,
						(c, v) -> c.elytraAutoSwap = v, d.elytraAutoSwap),
				toggle("elytra.setback_recovery", "elytraSetbackRecovery", true, c -> c.elytraSetbackRecovery,
						(c, v) -> c.elytraSetbackRecovery = v, d.elytraSetbackRecovery),
				intField("elytra.minimum_durability", "elytraMinimumDurability", c -> c.elytraMinimumDurability,
						(c, v) -> c.elytraMinimumDurability = v, d.elytraMinimumDurability,
						TeoeMapConfig.MIN_ELYTRA_MINIMUM_DURABILITY, TeoeMapConfig.MAX_ELYTRA_MINIMUM_DURABILITY),
				toggle("elytra.emergency_land", "elytraAllowEmergencyLand", true, c -> c.elytraAllowEmergencyLand,
						(c, v) -> c.elytraAllowEmergencyLand = v, d.elytraAllowEmergencyLand),
				intField("elytra.min_fireworks", "elytraMinFireworksBeforeLanding",
						c -> c.elytraMinFireworksBeforeLanding, (c, v) -> c.elytraMinFireworksBeforeLanding = v,
						d.elytraMinFireworksBeforeLanding, TeoeMapConfig.MIN_ELYTRA_MIN_FIREWORKS,
						TeoeMapConfig.MAX_ELYTRA_MIN_FIREWORKS).shownWhen(setSpeed.negate()),
				toggle("elytra.conserve_fireworks", "elytraConserveFireworks", true, c -> c.elytraConserveFireworks,
						(c, v) -> c.elytraConserveFireworks = v, d.elytraConserveFireworks)
						.shownWhen(setSpeed.negate()),
				toggle("elytra.auto_takeoff", "elytraAutoTakeoff", true, c -> c.elytraAutoTakeoff,
						(c, v) -> c.elytraAutoTakeoff = v, d.elytraAutoTakeoff),
				toggle("elytra.render_path", "elytraRenderPath", true, c -> c.elytraRenderPath,
						(c, v) -> c.elytraRenderPath = v, d.elytraRenderPath),
				toggle("elytra.render_simulation", "elytraRenderSimulation", true, c -> c.elytraRenderSimulation,
						(c, v) -> c.elytraRenderSimulation = v, d.elytraRenderSimulation),
				toggle("elytra.render_raytraces", "elytraRenderRaytraces", true, c -> c.elytraRenderRaytraces,
						(c, v) -> c.elytraRenderRaytraces = v, d.elytraRenderRaytraces))));
		out.add(new Category("nav", key("nav"), nav));

		// WP-98: l'import dei chunk di XaeroPlus (solo in un mondo); WP-105: in una scheda a sé.
		out.add(new Category("import", key("import"), List.of(
				new Action(IMPORT_XAEROPLUS, key(IMPORT_XAEROPLUS), tip(IMPORT_XAEROPLUS),
						key(IMPORT_XAEROPLUS + ".unavailable")))));

		// WP-117: la condivisione tra istanze, in una scheda a sé: la riga di stato (dalla config salvata) in cima,
		// poi le voci; il bottone del token subito sotto il campo. WP-134: la console web in un gruppo chiuso, con la
		// sua riga di stato. WP-155: con la condivisione spenta (nella bozza) restano la riga di stato e il suo interruttore.
		Predicate<TeoeMapConfig> sharing = c -> c.linkEnabled;
		out.add(new Category("link", key("link"), List.of(
				new StatusLine(LINK_STATUS),
				toggle("link.enabled", "linkEnabled", true, c -> c.linkEnabled, (c, v) -> c.linkEnabled = v,
						d.linkEnabled),
				new TextFieldEntry("link.token", "linkToken", key("link.token"),
						tip("link.token", LinkClient.MIN_TOKEN_LENGTH), c -> c.linkToken, (c, v) -> c.linkToken = v,
						d.linkToken, LinkClient.MAX_TOKEN_LENGTH, true, LinkClient::tokenChar,
						LinkClient::normalizeToken).shownWhen(sharing),
				new Action(LINK_GENERATE_TOKEN, key(LINK_GENERATE_TOKEN), tip(LINK_GENERATE_TOKEN),
						tip(LINK_GENERATE_TOKEN), sharing),
				toggle("link.lan", "linkLan", true, c -> c.linkLan, (c, v) -> c.linkLan = v, d.linkLan)
						.shownWhen(sharing),
				intField("link.port", "linkPort", c -> c.linkPort, (c, v) -> c.linkPort = v, d.linkPort,
						TeoeMapConfig.MIN_LINK_PORT, TeoeMapConfig.MAX_LINK_PORT).shownWhen(sharing),
				new Group("link.console", key("link.console"), tip("link.console"), false, List.of(
						new StatusLine(CONSOLE_STATUS),
						new Action(CONSOLE_CLOSE_SESSIONS, key(CONSOLE_CLOSE_SESSIONS), tip(CONSOLE_CLOSE_SESSIONS),
								key(CONSOLE_CLOSE_SESSIONS + ".unavailable")),
						toggle("link.console_enabled", "consoleEnabled", true, c -> c.consoleEnabled,
								(c, v) -> c.consoleEnabled = v, d.consoleEnabled).shownWhen(sharing),
						intField("link.console_port", "consolePort", c -> c.consolePort, (c, v) -> c.consolePort = v,
								d.consolePort, TeoeMapConfig.MIN_CONSOLE_PORT, TeoeMapConfig.MAX_CONSOLE_PORT)
								.shownWhen(sharing))))));
		return List.copyOf(out);
	}

	/** WP-105: vola il pilota della mod, non Baritone (che vola solo se è scelto e installato). */
	static boolean modPilot(TeoeMapConfig c, boolean baritoneAvailable) {
		return c.navElytraEngine.effective(baritoneAvailable) == ElytraEngine.TEOE;
	}

	/** WP-105: vola il pilota della mod a velocità impostata (Vanilla, Packet): conta la velocità, non i fuochi. */
	static boolean setSpeedFlight(TeoeMapConfig c, boolean baritoneAvailable) {
		return modPilot(c, baritoneAvailable) && c.elytraFlightMode != FlightMode.LEGIT;
	}

	/** La condizione "il navigatore del trail follower è uno di {@code types}" (WP-90). */
	private static Predicate<TeoeMapConfig> navigator(FollowNavigatorType... types) {
		List<FollowNavigatorType> list = List.of(types);
		return c -> list.contains(c.navFollowNavigator);
	}

	/** Aggiunge o toglie {@code s} dagli stati delle trail (l'ordine e il caso "nessuno" li sistema {@code sanitize}). */
	private static void setTrailState(TeoeMapConfig c, CellState s, boolean on) {
		List<CellState> states = new ArrayList<>(c.navTrailStates);
		states.remove(s);
		if (on) {
			states.add(s);
		}
		c.navTrailStates = states;
	}
}

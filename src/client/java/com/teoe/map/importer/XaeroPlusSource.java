package com.teoe.map.importer;

import com.teoe.map.core.DimKey;
import com.teoe.map.importer.sqlite.BTreeCursor;
import com.teoe.map.importer.sqlite.Record;
import com.teoe.map.importer.sqlite.SqliteFile;
import com.teoe.map.importer.sqlite.SqliteFormatException;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * I database di XaeroPlus (WP-98), in sola lettura. Java puro.
 * <p>
 * <b>Dove stanno:</b> {@code <gameDir>/xaero/world-map/<id del mondo di Xaero>/XaeroPlus<Nome>.db} con Xaero's World
 * Map recente, {@code <gameDir>/XaeroWorldMap/<id del mondo>/} con le versioni vecchie (WP-99: si cercano tutte e due,
 * {@link #ROOTS}), più {@code -wal} e {@code -shm} (XaeroPlus li apre in modalità WAL). L'id del mondo lo decide Xaero's
 * World Map ({@code Multiplayer_<ip>}
 * per un server, il nome della cartella del mondo in singleplayer) o, con l'opzione <i>Data Folder Resolution Mode</i>
 * di XaeroPlus, {@code Multiplayer_<nome del server nella lista>} o {@code Multiplayer_<dominio base>}: la cartella del
 * server attuale si indovina dal nome ({@link #bestFolder}), il giocatore può sceglierne un'altra.
 * <p>
 * <b>Schema</b> (versione in {@code metadata(id INTEGER PRIMARY KEY, version INTEGER)}, riga 0): una tabella per
 * dimensione chiamata con l'id della dimensione ({@code minecraft:overworld}, ...). Versione 2:
 * {@code (x INTEGER, z INTEGER, foundTime INTEGER, PRIMARY KEY (x, z)) WITHOUT ROWID}, una b-tree index ordinata per
 * {@code (x, z)}; versione 1: tabella con rowid e indice unico {@code unique_xz_<tabella> (x, z)}, che ha la stessa
 * chiave e basta per leggere le coordinate. Coordinate in chunk della dimensione. Altre versioni (anche il formato senza
 * {@code metadata}, con le tabelle {@code "0"}, {@code "-1"}, {@code "1"}) → il database si salta con un avviso:
 * XaeroPlus lo aggiorna da solo alla prima apertura. Le dimensioni custom si ignorano.
 */
public final class XaeroPlusSource {
	/** La cartella dei dati di Xaero's World Map recente nella cartella del gioco. */
	public static final Path XAERO_FOLDER = Path.of("xaero", "world-map");
	/** La cartella dei dati delle versioni vecchie di Xaero's World Map. */
	public static final Path LEGACY_FOLDER = Path.of("XaeroWorldMap");
	/** Le radici in cui si cercano le cartelle dei mondi, nell'ordine (WP-99): prima la recente. */
	public static final List<Path> ROOTS = List.of(XAERO_FOLDER, LEGACY_FOLDER);
	/** Versioni dello schema lette ({@code ChunkHighlightDatabase.DATABASE_VERSION} = 2 e la precedente). */
	public static final Set<Integer> KNOWN_VERSIONS = Set.of(1, 2);
	/** Le dimensioni importate, nell'ordine dell'import. */
	public static final List<DimKey> DIMS = List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END);

	private static final Pattern INDEX_XZ = Pattern.compile("\\(\\s*\"?x\"?\\s*,\\s*\"?z\"?\\s*\\)\\s*$",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern UNSAFE = Pattern.compile("[^a-z0-9._-]");
	private static final String MULTIPLAYER = "multiplayer_";
	private static final String DEFAULT_PORT = "_25565";

	private XaeroPlusSource() {
	}

	/** I database letti, con il segnale che danno ({@link XaeroPlusMerge}). */
	public enum Database {
		/** Palette NewChunks: chunk nuovi. */
		PALETTE_NEW("XaeroPlusPaletteNewChunks", XaeroPlusMerge.N, false),
		/** Palette NewChunks, inverso: chunk analizzati e non nuovi. */
		PALETTE_INVERSE("XaeroPlusPaletteNewChunksInverse", XaeroPlusMerge.I, false),
		/** OldChunks: generazione vecchia (blocchi e biomi). */
		OLD_CHUNKS("XaeroPlusOldChunks", XaeroPlusMerge.G, false),
		/** OldBiomes: biomi della 1.12.2 col seme di 2b2t, solo Overworld. */
		OLD_BIOMES("XaeroPlusOldBiomes", XaeroPlusMerge.G, true);

		private final String baseName;
		private final int signal;
		private final boolean overworldOnly;

		Database(String baseName, int signal, boolean overworldOnly) {
			this.baseName = baseName;
			this.signal = signal;
			this.overworldOnly = overworldOnly;
		}

		/** Il nome del file ({@code XaeroPlus<Nome>.db}). */
		public String fileName() {
			return baseName + ".db";
		}

		/** Il nome del modulo senza il prefisso, per i testi ({@code PaletteNewChunks}, ...). */
		public String shortName() {
			return baseName.substring("XaeroPlus".length());
		}

		/** Il segnale per {@link XaeroPlusMerge}: {@link XaeroPlusMerge#N}, {@link XaeroPlusMerge#I} o {@link XaeroPlusMerge#G}. */
		public int signal() {
			return signal;
		}

		/** Se il database si legge nella dimensione. */
		public boolean appliesTo(DimKey dim) {
			return !overworldOnly || dim.equals(DimKey.OVERWORLD);
		}
	}

	// ------------------------------------------------------------------ cartelle

	/**
	 * Una cartella con almeno uno dei quattro database.
	 *
	 * @param sizes  byte di ogni database presente (file principale più {@code -wal}), nell'ordine di {@link Database}
	 * @param legacy se sta in {@link #LEGACY_FOLDER} (Xaero vecchio)
	 */
	public record Folder(Path path, String name, Map<Database, Long> sizes, boolean legacy) {
		public Folder {
			sizes = Map.copyOf(sizes);
		}

		public boolean has(Database db) {
			return sizes.containsKey(db);
		}
	}

	/**
	 * La cartella {@code dir} se contiene almeno uno dei quattro database, altrimenti {@code null} (anche se non esiste
	 * o non è una cartella). Fa IO: thread di IO.
	 */
	public static @Nullable Folder inspect(Path dir) {
		return inspect(dir, false);
	}

	private static @Nullable Folder inspect(Path dir, boolean legacy) {
		if (!Files.isDirectory(dir)) {
			return null;
		}
		Map<Database, Long> sizes = new EnumMap<>(Database.class);
		for (Database db : Database.values()) {
			Path f = dir.resolve(db.fileName());
			if (Files.isRegularFile(f)) {
				sizes.put(db, size(f) + size(f.resolveSibling(db.fileName() + "-wal")));
			}
		}
		if (sizes.isEmpty()) {
			return null;
		}
		Path name = dir.toAbsolutePath().normalize().getFileName();
		return new Folder(dir, name != null ? name.toString() : dir.toString(), sizes, legacy);
	}

	/**
	 * Le cartelle dei mondi con almeno un database nelle due radici di {@code gameDir} ({@link #ROOTS}), in ordine di
	 * nome; una cartella con lo stesso nome nelle due radici c'è due volte, prima quella recente. Vuota se non ci sono le
	 * radici. Fa IO: thread di IO.
	 */
	public static List<Folder> list(Path gameDir) {
		List<Folder> out = new ArrayList<>();
		for (Path root : ROOTS) {
			addFolders(gameDir.resolve(root), root.equals(LEGACY_FOLDER), out);
		}
		// ordinamento stabile: a parità di nome resta prima la radice recente
		out.sort(Comparator.comparing(f -> f.name().toLowerCase(Locale.ROOT)));
		return out;
	}

	/** Le sottocartelle di {@code root} con almeno un database; niente se la radice non c'è o non si legge. */
	private static void addFolders(Path root, boolean legacy, List<Folder> out) {
		if (!Files.isDirectory(root)) {
			return;
		}
		List<Folder> found = new ArrayList<>();
		try (DirectoryStream<Path> ds = Files.newDirectoryStream(root, Files::isDirectory)) {
			for (Path p : ds) {
				Folder f = inspect(p, legacy);
				if (f != null) {
					found.add(f);
				}
			}
		} catch (IOException e) {
			return;
		}
		out.addAll(found);
	}

	private static long size(Path f) {
		try {
			return Files.isRegularFile(f) ? Files.size(f) : 0;
		} catch (IOException e) {
			return 0;
		}
	}

	/**
	 * La cartella del mondo attuale tra {@code folders} ({@link #bestMatch} sui nomi); a pari corrispondenza vince quella
	 * di Xaero recente ({@link Folder#legacy()} falso). {@code null} se nessuna corrisponde.
	 */
	public static @Nullable Folder bestFolder(List<Folder> folders, String worldId, @Nullable String serverName) {
		List<Folder> ordered = new ArrayList<>(folders);
		ordered.sort(Comparator.comparing(Folder::legacy)); // stabile: prima le recenti
		int i = bestIndex(ordered.stream().map(Folder::name).toList(), worldId, serverName);
		return i < 0 ? null : ordered.get(i);
	}

	/**
	 * La cartella del mondo attuale tra {@code folders}, dal nome; {@code null} se nessuna corrisponde (a pari
	 * corrispondenza la prima).
	 * Corrispondenze, dalla più forte: indirizzo del server ({@code Multiplayer_<ip>}, porta 25565 facoltativa), nome del
	 * server nella lista ({@code Multiplayer_<nome>}), dominio base ({@code Multiplayer_2b2t.org} per
	 * {@code connect.2b2t.org}); in singleplayer il nome della cartella del mondo. Confronto senza maiuscole, con i
	 * caratteri fuori da {@code [a-z0-9._-]} come {@code _} (la sanificazione del {@code WorldId}).
	 *
	 * @param worldId    l'id del {@code WorldId} della sessione ({@code 2b2t.org_25565}, {@code sp_<cartella>})
	 * @param serverName il nome del server nella lista, se c'è
	 */
	public static @Nullable String bestMatch(List<String> folders, String worldId, @Nullable String serverName) {
		int i = bestIndex(folders, worldId, serverName);
		return i < 0 ? null : folders.get(i);
	}

	private static int bestIndex(List<String> folders, String worldId, @Nullable String serverName) {
		Map<String, Integer> wanted = new LinkedHashMap<>();
		if (worldId.startsWith("sp_")) {
			wanted.put(worldId.substring(3), 4);
		} else {
			String host = stripPort(worldId);
			wanted.put(worldId, 4);
			wanted.putIfAbsent(host, 4);
			if (serverName != null && !serverName.isBlank()) {
				wanted.putIfAbsent(sanitize(serverName.strip()), 3);
			}
			String base = baseDomain(host);
			if (base != null) {
				wanted.putIfAbsent(base, 2);
			}
		}
		int best = -1;
		int bestScore = 0;
		for (int i = 0; i < folders.size(); i++) {
			String key = sanitize(folders.get(i));
			boolean multiplayer = key.startsWith(MULTIPLAYER);
			if (multiplayer) {
				key = key.substring(MULTIPLAYER.length());
			}
			if (worldId.startsWith("sp_") == multiplayer) {
				continue; // una cartella di server per un mondo singleplayer, o il contrario
			}
			int score = wanted.getOrDefault(key, 0);
			if (score > bestScore) {
				best = i;
				bestScore = score;
			}
		}
		return best;
	}

	private static String sanitize(String s) {
		return UNSAFE.matcher(s.toLowerCase(Locale.ROOT)).replaceAll("_");
	}

	private static String stripPort(String s) {
		return s.endsWith(DEFAULT_PORT) ? s.substring(0, s.length() - DEFAULT_PORT.length()) : s;
	}

	/** Gli ultimi due nomi di un dominio con almeno tre ({@code connect.2b2t.org} → {@code 2b2t.org}), altrimenti null. */
	private static @Nullable String baseDomain(String host) {
		String[] parts = host.split("\\.");
		if (parts.length < 3 || host.chars().allMatch(c -> c == '.' || Character.isDigit(c))) {
			return null;
		}
		return parts[parts.length - 2] + "." + parts[parts.length - 1];
	}

	// ------------------------------------------------------------------ database

	/**
	 * La tabella di una dimensione, pronta per la lettura per {@code (x, z)}.
	 *
	 * @param root la radice della b-tree index con chiave {@code (x, z)}: la tabella {@code WITHOUT ROWID} (versione 2)
	 *             o l'indice {@code (x, z)} (versione 1)
	 */
	public record Table(DimKey dim, int root) {
	}

	/**
	 * Un database aperto: il file, la versione dello schema e le tabelle delle dimensioni note che ci sono.
	 * Va chiuso ({@link #close()}).
	 */
	public static final class Opened implements AutoCloseable {
		private final Database db;
		private final SqliteFile file;
		private final int version;
		private final Map<DimKey, Table> tables;
		private final List<String> warnings;

		Opened(Database db, SqliteFile file, int version, Map<DimKey, Table> tables, List<String> warnings) {
			this.db = db;
			this.file = file;
			this.version = version;
			this.tables = tables;
			this.warnings = warnings;
		}

		public Database database() {
			return db;
		}

		public SqliteFile file() {
			return file;
		}

		public int version() {
			return version;
		}

		/** La tabella della dimensione, se c'è e il database vale per quella dimensione. */
		public @Nullable Table table(DimKey dim) {
			return db.appliesTo(dim) ? tables.get(dim) : null;
		}

		/** Avvisi dell'apertura (WAL ignorato, tabelle senza indice). */
		public List<String> warnings() {
			return warnings;
		}

		@Override
		public void close() throws IOException {
			file.close();
		}
	}

	/**
	 * Apre il database {@code db} della cartella. Fa IO: thread di IO.
	 *
	 * @throws SqliteFormatException file non SQLite, versione dello schema non nota, b-tree malformata
	 * @throws IOException           errori di lettura
	 */
	public static Opened open(Path folder, Database db) throws IOException {
		SqliteFile file = SqliteFile.open(folder.resolve(db.fileName()));
		try {
			List<String> warnings = new ArrayList<>(file.warnings());
			List<SqliteFile.SchemaEntry> schema = file.schema();
			int version = version(file, schema);
			if (!KNOWN_VERSIONS.contains(version)) {
				throw new SqliteFormatException("versione dello schema di XaeroPlus non supportata: " + version
						+ " (aprire il mondo con un XaeroPlus recente la aggiorna)");
			}
			Map<DimKey, Table> tables = new LinkedHashMap<>();
			for (DimKey dim : DIMS) {
				SqliteFile.SchemaEntry t = find(schema, "table", dim.id());
				if (t == null) {
					continue;
				}
				int root = 0;
				if (t.sql() != null && t.sql().toUpperCase(Locale.ROOT).contains("WITHOUT ROWID")) {
					root = t.rootPage();
				} else {
					for (SqliteFile.SchemaEntry e : schema) {
						if ("index".equals(e.type()) && dim.id().equals(e.tableName()) && e.sql() != null
								&& INDEX_XZ.matcher(e.sql()).find()) {
							root = e.rootPage();
							break;
						}
					}
				}
				if (root <= 0) {
					warnings.add("tabella " + dim.id() + " senza chiave (x, z): saltata");
					continue;
				}
				if (!new BTreeCursor(file, root).isIndex()) {
					throw new SqliteFormatException("la tabella " + dim.id() + " non è una b-tree index");
				}
				tables.put(dim, new Table(dim, root));
			}
			return new Opened(db, file, version, tables, List.copyOf(warnings));
		} catch (IOException | RuntimeException e) {
			file.close();
			throw e;
		}
	}

	private static @Nullable SqliteFile.SchemaEntry find(List<SqliteFile.SchemaEntry> schema, String type, String name) {
		for (SqliteFile.SchemaEntry e : schema) {
			if (type.equals(e.type()) && name.equals(e.name())) {
				return e;
			}
		}
		return null;
	}

	/** La versione dello schema dalla riga 0 di {@code metadata}; 0 senza la tabella o senza la riga. */
	private static int version(SqliteFile file, List<SqliteFile.SchemaEntry> schema) throws IOException {
		SqliteFile.SchemaEntry meta = find(schema, "table", "metadata");
		if (meta == null || meta.rootPage() <= 0) {
			return 0;
		}
		BTreeCursor c = new BTreeCursor(file, meta.rootPage());
		if (c.isIndex()) {
			throw new SqliteFormatException("tabella metadata inattesa");
		}
		for (boolean ok = c.first(); ok; ok = c.next()) {
			if (c.rowid() == 0) {
				Record r = c.record();
				// id è INTEGER PRIMARY KEY: nel record è NULL (è il rowid); version è la seconda colonna
				if (r.columnCount() >= 2 && r.isInteger(1)) {
					long v = r.getLong(1);
					return v >= 0 && v <= Integer.MAX_VALUE ? (int) v : -1;
				}
				return -1;
			}
		}
		return 0;
	}
}

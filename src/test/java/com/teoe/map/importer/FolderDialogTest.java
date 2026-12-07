package com.teoe.map.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** La cartella iniziale e il risultato della finestra di selezione (WP-99), senza aprire la finestra. */
class FolderDialogTest {
	@TempDir
	Path tmp;

	@Test
	void theFirstExistingCandidateIsTheInitialFolder() throws Exception {
		Path game = tmp.toAbsolutePath();
		Path xaero = game.resolve("xaero").resolve("world-map");
		String field = game.resolve("non esiste").toString();
		// il campo non esiste, xaero/world-map nemmeno: la cartella del gioco
		assertEquals(game + File.separator, FolderDialog.initial(List.of(field, xaero.toString(), game.toString())));
		Files.createDirectories(xaero);
		assertEquals(xaero + File.separator, FolderDialog.initial(List.of(field, xaero.toString(), game.toString())));
		// il campo, se esiste, vince (anche con spazi intorno)
		Path world = Files.createDirectories(xaero.resolve("Multiplayer_2b2t.org"));
		assertEquals(world + File.separator,
				FolderDialog.initial(List.of("  " + world + " ", xaero.toString(), game.toString())));
		// campo vuoto o con le virgolette (tinyfd le rifiuta): il prossimo
		assertEquals(xaero + File.separator, FolderDialog.initial(List.of("", xaero.toString())));
		Path quoted = Files.createDirectories(game.resolve("l'altra"));
		assertEquals(xaero + File.separator, FolderDialog.initial(List.of(quoted.toString(), xaero.toString())));
		// un file non è una cartella; nessuna valida → null (cartella di default del sistema)
		Path file = Files.writeString(game.resolve("file.txt"), "x");
		assertNull(FolderDialog.initial(List.of(file.toString(), field)));
		assertNull(FolderDialog.initial(Arrays.asList((String) null)));
	}

	@Test
	void cancelledOrEmptyResultIsNull() {
		assertNull(FolderDialog.toPath(null));
		assertNull(FolderDialog.toPath(""));
		assertNull(FolderDialog.toPath("  "));
		assertEquals(Path.of("/a/b"), FolderDialog.toPath("/a/b"));
	}
}

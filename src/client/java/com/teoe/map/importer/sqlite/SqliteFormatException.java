package com.teoe.map.importer.sqlite;

import java.io.IOException;

/** File SQLite non valido o non supportato dal lettore (WP-98): il database si salta, gli altri si leggono. */
public final class SqliteFormatException extends IOException {
	public SqliteFormatException(String message) {
		super(message);
	}
}

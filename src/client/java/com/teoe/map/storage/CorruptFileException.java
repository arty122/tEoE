package com.teoe.map.storage;

import java.io.IOException;

/** File di storage illeggibile: magic, versione, header o payload non validi. */
final class CorruptFileException extends IOException {
	CorruptFileException(String message) {
		super(message);
	}
}

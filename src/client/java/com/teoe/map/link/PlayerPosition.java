package com.teoe.map.link;

import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * La posizione di un giocatore per gli altri membri della stanza (WP-118, guida §7.1): il contenuto del messaggio
 * {@code POSITION} del WP-115, che l'hub ripete alla stanza senza leggerlo.
 * <p>
 * <b>Formato</b> (big-endian): versione {@code u8} = {@value #VERSION}, nome del giocatore ({@code u16} + UTF-8, al più
 * {@value #MAX_NAME_BYTES} byte), id della dimensione ({@code u16} + UTF-8, al più {@value #MAX_DIM_BYTES} byte), X e
 * Z in blocchi ({@code f64}), yaw in gradi ({@code f32}, come Minecraft: 0 = sud, 90 = ovest), poi l'attività
 * ({@link PlayerActivity}, WP-135; può mancare). Byte in più alla fine si ignorano (campi futuri); un'altra versione, dati troppo corti, stringhe troppo lunghe o coordinate oltre
 * {@value #MAX_COORD} blocchi non si decodificano ({@link #decode} → {@code null}).
 *
 * @param yaw      riportato in {@code [-180, 180)}
 * @param activity {@code null} = sconosciuta (l'altra istanza ha una versione della mod che non la manda, o non si legge)
 */
public record PlayerPosition(String playerName, DimKey dim, double x, double z, float yaw,
		@Nullable PlayerActivity activity) {
	public static final int VERSION = 1;
	/** I nomi di Minecraft hanno al più 16 caratteri; un margine per i nomi offline. */
	static final int MAX_NAME_BYTES = 64;
	static final int MAX_DIM_BYTES = 256;
	/** Ben oltre il bordo del mondo (30.000.000): solo contro dati assurdi. */
	static final double MAX_COORD = 1e9;

	public PlayerPosition {
		Objects.requireNonNull(playerName, "playerName");
		Objects.requireNonNull(dim, "dim");
		if (!validCoord(x) || !validCoord(z) || !Float.isFinite(yaw)) {
			throw new IllegalArgumentException("posizione non valida: " + x + ", " + z + ", " + yaw);
		}
		yaw = wrapDegrees(yaw);
	}

	/** Una posizione con l'attività sconosciuta. */
	public PlayerPosition(String playerName, DimKey dim, double x, double z, float yaw) {
		this(playerName, dim, x, z, yaw, null);
	}

	/** Il contenuto del {@code POSITION}; un nome troppo lungo si accorcia. */
	public byte[] encode() {
		byte[] name = utf8(playerName, MAX_NAME_BYTES);
		byte[] d = dim.id().getBytes(StandardCharsets.UTF_8);
		if (d.length > MAX_DIM_BYTES) {
			throw new IllegalArgumentException("id della dimensione troppo lungo: " + dim.id());
		}
		byte[] act = activity == null ? new byte[0] : activity.encode();
		ByteBuffer b = ByteBuffer.allocate(1 + 2 + name.length + 2 + d.length + 8 + 8 + 4 + act.length);
		b.put((byte) VERSION);
		b.putShort((short) name.length).put(name);
		b.putShort((short) d.length).put(d);
		b.putDouble(x).putDouble(z).putFloat(yaw).put(act);
		return b.array();
	}

	/** La posizione da un {@code POSITION} ricevuto; {@code null} se non si legge (vedi il formato). */
	public static @Nullable PlayerPosition decode(byte[] payload) {
		try {
			ByteBuffer b = ByteBuffer.wrap(payload);
			if ((b.get() & 0xFF) != VERSION) {
				return null;
			}
			String name = str(b, MAX_NAME_BYTES);
			String dim = str(b, MAX_DIM_BYTES);
			if (name == null || dim == null || dim.isEmpty()) {
				return null;
			}
			double x = b.getDouble();
			double z = b.getDouble();
			float yaw = b.getFloat();
			if (!validCoord(x) || !validCoord(z) || !Float.isFinite(yaw)) {
				return null;
			}
			return new PlayerPosition(name, new DimKey(dim), x, z, yaw, PlayerActivity.decode(b));
		} catch (BufferUnderflowException | IllegalArgumentException e) {
			return null;
		}
	}

	/** Un angolo in gradi riportato in {@code [-180, 180)}. */
	static float wrapDegrees(float deg) {
		float d = deg % 360f;
		if (d >= 180f) {
			d -= 360f;
		} else if (d < -180f) {
			d += 360f;
		}
		return d;
	}

	private static boolean validCoord(double v) {
		return Double.isFinite(v) && Math.abs(v) <= MAX_COORD;
	}

	static @Nullable String str(ByteBuffer b, int max) {
		int n = b.getShort() & 0xFFFF;
		if (n > max) {
			return null;
		}
		byte[] out = new byte[n];
		b.get(out);
		return new String(out, StandardCharsets.UTF_8);
	}

	/** I byte UTF-8 di {@link #shorten}. */
	static byte[] utf8(String s, int max) {
		return shorten(s, max).getBytes(StandardCharsets.UTF_8);
	}

	/** {@code s} accorciata a carattere intero finché i suoi byte UTF-8 stanno in {@code max}. */
	static String shorten(String s, int max) {
		String t = s;
		while (t.getBytes(StandardCharsets.UTF_8).length > max) {
			t = t.substring(0, t.offsetByCodePoints(t.length(), -1));
		}
		return t;
	}
}

package com.teoe.map.console;

import com.teoe.map.link.LinkCrypto;

import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * Il certificato autofirmato della console (WP-134): EC P-256, {@code SHA256withECDSA}, con gli IPv4 del PC nel SAN. Il
 * JDK non ha un'API pubblica per crearne uno, quindi il DER si scrive qui.
 * <p>
 * Si conserva in un file PKCS#12 e si riusa a ogni avvio, così l'eccezione accettata nel browser resta valida. Si rifà
 * solo se manca, se scade entro {@value #RENEW_DAYS} giorni o se un IP attuale non è nel SAN ({@link #usable}); in
 * quest'ultimo caso tiene anche gli IP di prima, al più {@value #MAX_IPS} in tutto.
 * <p>
 * La chiave privata non va mai nel log: {@link #toString()} dà solo l'impronta.
 */
public final class ConsoleCertificate {
	/** Indirizzi al massimo nel SAN, {@code 127.0.0.1} compreso. */
	static final int MAX_IPS = 8;
	static final int VALID_DAYS = 730;
	static final int RENEW_DAYS = 30;
	static final String LOOPBACK = "127.0.0.1";

	private static final String ALIAS = "console";
	/** PKCS#12 vuole una password; non protegge nulla (sta nel codice): il file si protegge con i permessi. */
	private static final char[] PASSWORD = "teoe-map-console".toCharArray();

	private static final byte[] OID_ECDSA_SHA256 = {0x2A, (byte) 0x86, 0x48, (byte) 0xCE, 0x3D, 0x04, 0x03, 0x02};
	private static final byte[] OID_COMMON_NAME = {0x55, 0x04, 0x03};
	private static final byte[] OID_KEY_USAGE = {0x55, 0x1D, 0x0F};
	private static final byte[] OID_SAN = {0x55, 0x1D, 0x11};
	private static final byte[] OID_BASIC_CONSTRAINTS = {0x55, 0x1D, 0x13};
	private static final byte[] OID_EXT_KEY_USAGE = {0x55, 0x1D, 0x25};
	private static final byte[] OID_SERVER_AUTH = {0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x01};
	private static final DateTimeFormatter UTC_TIME = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'", Locale.ROOT)
			.withZone(ZoneOffset.UTC);

	private final PrivateKey key;
	private final X509Certificate certificate;
	private final List<String> ips;

	private ConsoleCertificate(PrivateKey key, X509Certificate certificate) throws GeneralSecurityException {
		this.key = key;
		this.certificate = certificate;
		this.ips = sanIps(certificate);
	}

	// ------------------------------------------------------------------ uso

	public X509Certificate certificate() {
		return certificate;
	}

	/** Gli IP nel SAN. */
	public List<String> ips() {
		return ips;
	}

	/** L'impronta SHA-256 come la mostrano i browser: {@code AB:CD:…}, 32 coppie. */
	public String fingerprint() {
		try {
			byte[] d = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
			StringBuilder b = new StringBuilder(d.length * 3);
			for (byte x : d) {
				b.append(b.isEmpty() ? "" : ":").append(String.format(Locale.ROOT, "%02X", x & 0xFF));
			}
			return b.toString();
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("impronta del certificato non calcolabile", e);
		}
	}

	/** Il contesto TLS del server. */
	public SSLContext sslContext() throws GeneralSecurityException, IOException {
		KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		kmf.init(keyStore(), PASSWORD);
		SSLContext ctx = SSLContext.getInstance("TLS");
		ctx.init(kmf.getKeyManagers(), null, null);
		return ctx;
	}

	/** {@code true} se vale ancora almeno {@value #RENEW_DAYS} giorni dopo {@code now} e ha tutti i {@code current}. */
	public boolean usable(Collection<String> current, Instant now) {
		return !now.isBefore(certificate.getNotBefore().toInstant())
				&& now.plus(Duration.ofDays(RENEW_DAYS)).isBefore(certificate.getNotAfter().toInstant())
				&& ips.containsAll(limited(current, List.of()));
	}

	@Override
	public String toString() {
		return "ConsoleCertificate[" + fingerprint() + ", " + ips + "]";
	}

	// ------------------------------------------------------------------ creazione

	/** Un certificato nuovo per {@code current} (e, se c'è posto, {@code previous}). */
	public static ConsoleCertificate create(Collection<String> current, Collection<String> previous, Instant now)
			throws GeneralSecurityException {
		KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
		g.initialize(new ECGenParameterSpec("secp256r1"));
		KeyPair pair = g.generateKeyPair();

		byte[] algorithm = seq(tlv(0x06, OID_ECDSA_SHA256));
		byte[] name = seq(tlv(0x31, seq(tlv(0x06, OID_COMMON_NAME),
				tlv(0x0C, "tEoE Map console".getBytes(StandardCharsets.UTF_8)))));
		byte[] serial = LinkCrypto.randomBytes(16);
		serial[0] = (byte) (serial[0] & 0x7F | 0x40); // positivo e senza zeri davanti
		byte[] validity = seq(utcTime(now.minus(Duration.ofDays(1))), utcTime(now.plus(Duration.ofDays(VALID_DAYS))));
		byte[][] names = limited(current, previous).stream().map(ip -> tlv(0x87, ipv4(ip))).toArray(byte[][]::new);
		byte[] extensions = tlv(0xA3, seq(
				extension(OID_BASIC_CONSTRAINTS, true, seq()),
				extension(OID_KEY_USAGE, true, tlv(0x03, new byte[]{7, (byte) 0x80})), // digitalSignature
				extension(OID_EXT_KEY_USAGE, false, seq(tlv(0x06, OID_SERVER_AUTH))),
				extension(OID_SAN, false, seq(names))));
		byte[] tbs = seq(tlv(0xA0, tlv(0x02, new byte[]{2})), // versione 3
				tlv(0x02, new BigInteger(serial).toByteArray()), algorithm, name, validity, name,
				pair.getPublic().getEncoded(), extensions);

		Signature s = Signature.getInstance("SHA256withECDSA");
		s.initSign(pair.getPrivate());
		s.update(tbs);
		byte[] signature = s.sign();
		byte[] bits = new byte[signature.length + 1];
		System.arraycopy(signature, 0, bits, 1, signature.length);
		byte[] der = seq(tbs, algorithm, tlv(0x03, bits));
		X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
				.generateCertificate(new ByteArrayInputStream(der));
		return new ConsoleCertificate(pair.getPrivate(), cert);
	}

	/** {@code 127.0.0.1}, poi gli attuali, poi quelli di prima: senza ripetizioni, al più {@value #MAX_IPS}. */
	private static List<String> limited(Collection<String> current, Collection<String> previous) {
		Set<String> out = new LinkedHashSet<>();
		out.add(LOOPBACK);
		out.addAll(current);
		out.addAll(previous);
		return out.stream().limit(MAX_IPS).toList();
	}

	/** Gli IPv4 delle interfacce attive (senza loopback), in un ordine stabile. */
	public static List<String> localIps() throws SocketException {
		List<String> out = new ArrayList<>();
		for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
			if (!nif.isUp() || nif.isLoopback()) {
				continue;
			}
			for (InetAddress a : Collections.list(nif.getInetAddresses())) {
				if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
					out.add(a.getHostAddress());
				}
			}
		}
		Collections.sort(out);
		return out;
	}

	// ------------------------------------------------------------------ file

	/** I byte del file PKCS#12. */
	public byte[] encode() throws GeneralSecurityException, IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		keyStore().store(out, PASSWORD);
		return out.toByteArray();
	}

	/** Il certificato da un file scritto con {@link #encode()}. */
	public static ConsoleCertificate decode(byte[] file) throws GeneralSecurityException, IOException {
		KeyStore ks = KeyStore.getInstance("PKCS12");
		ks.load(new ByteArrayInputStream(file), PASSWORD);
		if (!(ks.getKey(ALIAS, PASSWORD) instanceof PrivateKey k)
				|| !(ks.getCertificate(ALIAS) instanceof X509Certificate c)) {
			throw new GeneralSecurityException("chiave o certificato mancante");
		}
		return new ConsoleCertificate(k, c);
	}

	private KeyStore keyStore() throws GeneralSecurityException, IOException {
		KeyStore ks = KeyStore.getInstance("PKCS12");
		ks.load(null, null);
		ks.setKeyEntry(ALIAS, key, PASSWORD, new X509Certificate[]{certificate});
		return ks;
	}

	/** Il contenuto di {@code file}, {@code null} se non c'è. Thread di IO. */
	public static byte @Nullable [] read(Path file) throws IOException {
		try {
			return Files.readAllBytes(file);
		} catch (NoSuchFileException e) {
			return null;
		}
	}

	/**
	 * Scrittura atomica, leggibile solo dal proprietario dove il file system lo permette: il file temporaneo nasce già
	 * con quei permessi. Thread di IO.
	 */
	public static void write(Path file, byte[] bytes) throws IOException {
		Path target = file.toAbsolutePath();
		Files.createDirectories(target.getParent());
		Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
		Files.deleteIfExists(tmp);
		if (target.getFileSystem().supportedFileAttributeViews().contains("posix")) {
			Files.createFile(tmp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
		} else {
			Files.createFile(tmp);
		}
		Files.write(tmp, bytes, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
		try {
			Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	/** Un file illeggibile non si sovrascrive: si rinomina in {@code *.corrupt}. Thread di IO. */
	public static void setAside(Path file) throws IOException {
		Files.move(file, file.resolveSibling(file.getFileName() + ".corrupt"), StandardCopyOption.REPLACE_EXISTING);
	}

	// ------------------------------------------------------------------ DER

	private static List<String> sanIps(X509Certificate c) throws GeneralSecurityException {
		List<String> out = new ArrayList<>();
		Collection<List<?>> names = c.getSubjectAlternativeNames();
		if (names != null) {
			for (List<?> n : names) {
				if (n.get(0).equals(7)) { // iPAddress
					out.add((String) n.get(1));
				}
			}
		}
		return List.copyOf(out);
	}

	private static byte[] ipv4(String ip) {
		String[] parts = ip.split("\\.", -1);
		if (parts.length != 4) {
			throw new IllegalArgumentException("non è un IPv4: " + ip);
		}
		byte[] out = new byte[4];
		for (int i = 0; i < 4; i++) {
			out[i] = (byte) Integer.parseInt(parts[i]);
		}
		return out;
	}

	private static byte[] utcTime(Instant t) {
		return tlv(0x17, UTC_TIME.format(t).getBytes(StandardCharsets.US_ASCII));
	}

	private static byte[] extension(byte[] oid, boolean critical, byte[] value) {
		byte[] octets = tlv(0x04, value);
		return critical ? seq(tlv(0x06, oid), tlv(0x01, new byte[]{(byte) 0xFF}), octets) : seq(tlv(0x06, oid), octets);
	}

	private static byte[] seq(byte[]... parts) {
		ByteArrayOutputStream b = new ByteArrayOutputStream();
		for (byte[] p : parts) {
			b.writeBytes(p);
		}
		return tlv(0x30, b.toByteArray());
	}

	private static byte[] tlv(int tag, byte[] value) {
		ByteArrayOutputStream b = new ByteArrayOutputStream(value.length + 6);
		b.write(tag);
		if (value.length < 0x80) {
			b.write(value.length);
		} else {
			byte[] len = BigInteger.valueOf(value.length).toByteArray();
			byte[] l = len[0] == 0 ? Arrays.copyOfRange(len, 1, len.length) : len;
			b.write(0x80 | l.length);
			b.writeBytes(l);
		}
		b.writeBytes(value);
		return b.toByteArray();
	}
}

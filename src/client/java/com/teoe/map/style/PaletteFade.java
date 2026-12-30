package com.teoe.map.style;

/**
 * La tavolozza del frame (WP-153): quando cambia quella voluta (cambio vista o di stile) ci arriva in
 * {@link #FADE_NANOS}, partendo da quella che si vede. Java puro, con l'orologio di chi chiama.
 */
final class PaletteFade {
	static final long FADE_NANOS = 250_000_000L;
	/** Dopo una pausa così (mappa e minimappa nascoste) la tavolozza nuova vale subito. */
	static final long STALE_NANOS = 500_000_000L;

	private Palette from = Palette.CLASSIC;
	private Palette to = Palette.CLASSIC;
	private Palette shown = Palette.CLASSIC;
	private long startedAt;
	private long lastAt;
	private boolean any;

	/** La tavolozza da mostrare a {@code now}; senza {@code animate} è subito {@code target}. */
	Palette update(Palette target, boolean animate, long now) {
		if (!animate || !any || now - lastAt > STALE_NANOS) {
			from = target;
			to = target;
		} else if (!target.equals(to)) {
			from = shown;
			to = target;
			startedAt = now;
		}
		any = true;
		lastAt = now;
		shown = Palette.mix(from, to, Ease.out((now - startedAt) / (float) FADE_NANOS));
		return shown;
	}
}

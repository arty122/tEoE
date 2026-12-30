package com.teoe.map.style;

/** La scala della mappa (WP-153): la lunghezza tonda da mostrare. Java puro. */
public final class ScaleBar {
	private ScaleBar() {
	}

	/**
	 * La lunghezza più grande tra 1, 2 e 5 × 10<sup>n</sup> blocchi che sta in {@code maxPx} pixel.
	 *
	 * @param pxPerBlock pixel della GUI per blocco (&gt; 0)
	 * @return almeno 1
	 */
	public static int blocks(double pxPerBlock, int maxPx) {
		double max = Math.min(maxPx / pxPerBlock, 1_000_000_000);
		int best = 1;
		for (long p = 1; p <= max; p *= 10) {
			for (int m : new int[] {1, 2, 5}) {
				if (m * p <= max) {
					best = (int) (m * p);
				}
			}
		}
		return best;
	}
}

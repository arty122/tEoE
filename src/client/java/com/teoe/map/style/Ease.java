package com.teoe.map.style;

/** Curve delle animazioni (WP-153). Java puro. */
final class Ease {
	private Ease() {
	}

	/** Parte veloce e rallenta (cubica): 0 → 0, 1 → 1, limitata fuori. */
	static float out(float t) {
		float k = 1 - Math.clamp(t, 0f, 1f);
		return 1 - k * k * k;
	}
}

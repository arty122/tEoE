package com.teoe.map.minimap;

/**
 * Dove sta la minimappa sullo schermo (WP-14, config {@code minimapPosition}): sinistra o destra combinato con alto,
 * centro o basso. Nel JSON si salva con il nome della costante.
 */
public enum MinimapPosition {
	TOP_LEFT(false, Vertical.TOP),
	MIDDLE_LEFT(false, Vertical.MIDDLE),
	BOTTOM_LEFT(false, Vertical.BOTTOM),
	TOP_RIGHT(true, Vertical.TOP),
	MIDDLE_RIGHT(true, Vertical.MIDDLE),
	BOTTOM_RIGHT(true, Vertical.BOTTOM);

	/** La posizione verticale. */
	public enum Vertical {
		TOP, MIDDLE, BOTTOM
	}

	private final boolean right;
	private final Vertical vertical;

	MinimapPosition(boolean right, Vertical vertical) {
		this.right = right;
		this.vertical = vertical;
	}

	/** {@code true} sul lato destro dello schermo. */
	public boolean right() {
		return right;
	}

	public Vertical vertical() {
		return vertical;
	}
}

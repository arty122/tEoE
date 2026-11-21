package com.teoe.map.config;

import com.teoe.map.config.ConfigEntries.Draft;
import com.teoe.map.config.ConfigEntries.SliderEntry;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.Component;

/**
 * Lo slider di una voce {@code INT_SLIDER} o {@code PERCENT} della schermata di config (WP-76): passi interi da
 * {@link SliderEntry#sliderMin()} a {@link SliderEntry#sliderMax()}, testo da {@link SliderEntry#sliderText}. Scrive
 * nella bozza solo quando la posizione cambia (un valore della config non intero, come l'opacità 0,816, resta finché
 * lo slider non si muove). Sovrascrive solo {@code updateMessage} e {@code applyValue}, uguali in tutte le versioni.
 */
final class ConfigSlider extends AbstractSliderButton {
	private final SliderEntry entry;
	private final Draft draft;
	private final Runnable onChange;
	private int current;

	ConfigSlider(int x, int y, int width, int height, SliderEntry entry, Draft draft, Runnable onChange) {
		super(x, y, width, height, Component.empty(), position(entry, entry.sliderValue(draft.work())));
		this.entry = entry;
		this.draft = draft;
		this.onChange = onChange;
		this.current = entry.sliderValue(draft.work());
		updateMessage();
	}

	/** La posizione 0..1 dello slider per il valore {@code v}. */
	static double position(SliderEntry e, int v) {
		int span = e.sliderMax() - e.sliderMin();
		return span <= 0 ? 0 : (double) (v - e.sliderMin()) / span;
	}

	/** Il valore intero della posizione {@code position} (0..1). */
	static int valueAt(SliderEntry e, double position) {
		int span = e.sliderMax() - e.sliderMin();
		return e.sliderMin() + (int) Math.round(Math.clamp(position, 0, 1) * span);
	}

	@Override
	protected void updateMessage() {
		// Chiamato anche dal costruttore della superclasse, prima che entry esista.
		if (entry != null) {
			setMessage(Component.literal(entry.sliderText(valueAt(entry, value))));
		}
	}

	@Override
	protected void applyValue() {
		int v = valueAt(entry, value);
		if (v != current) {
			current = v;
			draft.setSlider(entry, v);
			onChange.run();
		}
	}
}

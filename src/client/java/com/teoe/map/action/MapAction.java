package com.teoe.map.action;

import net.minecraft.network.chat.Component;

/**
 * Un'azione del menu contestuale della mappa (SPEC §8): su un punto ({@link PointContext}) o su un'area
 * ({@link AreaContext}). Si registra con {@link ActionRegistry#registerPoint} o {@link ActionRegistry#registerArea}.
 * Interna dal WP-49: le mod esterne non aggiungono voci al menu (fino al WP-48 era nell'API pubblica).
 * <p>
 * Tutti i metodi si chiamano dal render thread, all'apertura del menu ({@link #isAvailable}, {@link #label}) o al click
 * sulla voce ({@link #execute}). Un'eccezione non fa crashare il gioco: in {@code isAvailable} o {@code label} l'azione
 * non compare nel menu, in {@code execute} viene loggata e mostrata con un toast.
 *
 * @param <C> il tipo di contesto: {@link PointContext} o {@link AreaContext}
 */
public interface MapAction<C extends ActionContext> {
	/** Identificativo univoco e stabile, nella forma {@code "<modid>:<nome>"}, es. {@code "teoe_map:copy_coords"}. */
	String id();

	/** Il testo della voce del menu. */
	Component label(C ctx);

	/** Se {@code false} la voce non compare nel menu. */
	default boolean isAvailable(C ctx) {
		return true;
	}

	/**
	 * Posizione nel menu: crescente, a parità si ordina per {@link #id()}. Si legge una volta alla registrazione, quindi
	 * deve essere costante.
	 */
	default int order() {
		return 0;
	}

	/**
	 * Solo per le azioni d'area (WP-84): {@code true} se l'azione sa lavorare sulla forma dell'area
	 * ({@link AreaContext#shape()}) e non solo sul rettangolo. Con un poligono le azioni con {@code false} non compaiono
	 * nel menu; con un rettangolo compaiono tutte. Di default {@code false}: un'azione nuova che guarda solo
	 * {@link AreaContext#rectInViewSpace()} non lavora per sbaglio fuori dal poligono. Si legge una volta alla
	 * registrazione, quindi deve essere costante.
	 */
	default boolean supportsShape() {
		return false;
	}

	/**
	 * {@code true} se l'azione lavora sulle code di navigazione (WP-148): col Goal Manager acceso il menu ha solo queste.
	 * Di default {@code false}: un'azione nuova non compare lì se non lo dichiara. Si legge una volta alla registrazione,
	 * quindi deve essere costante.
	 */
	default boolean navigation() {
		return false;
	}

	/**
	 * Esegue l'azione. Il menu è già chiuso; la mappa è ancora aperta. Per aprire una {@code Screen} basta
	 * {@code Minecraft.getInstance().setScreen(...)}: la mappa si chiude da sola.
	 */
	void execute(C ctx);
}

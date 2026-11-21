package com.teoe.map.view;

import net.minecraft.world.entity.player.Input;

/**
 * Accovacciarsi e scattare non arrivano al giocatore con la mappa aperta (WP-78): {@code Shift} serve alla selezione
 * d'area e {@code Ctrl} alla selezione a poligono. Si tolgono le <b>azioni</b> ({@code shift} e {@code sprint}
 * dell'{@link Input} del tick), non i tasti fisici: vale qualunque tasto sia assegnato ad accovacciarsi e scattare. Gli
 * altri tasti (WASD, salto) restano al gioco.
 * <p>
 * Le funzioni sono pure; le chiamano i mixin {@code MapKeyFilterMixin} (dopo {@code KeyboardInput.tick}) e
 * {@code MapToggleKeyMixin} (opzioni <i>a interruttore</i>), con lo stato della mappa da
 * {@link MapInputHooks#filtersMovementKeys()}. Solo main thread.
 */
public final class MapKeyFilter {
	private MapKeyFilter() {
	}

	/**
	 * L'input del tick con la mappa aperta: {@code shift} e {@code sprint} falsi, gli altri campi uguali; con la mappa
	 * chiusa {@code in} così com'è.
	 */
	public static Input apply(Input in, boolean mapOpen) {
		return apply(in, mapOpen, false);
	}

	/**
	 * Come {@link #apply(Input, boolean)}, ma con {@code sneakForced} (il pilota elytra tiene premuto accovacciarsi per
	 * atterrare, {@code ElytraInput}) {@code shift} resta quello di {@code in}: il tasto forzato vince. Così il risultato
	 * è lo stesso sia che il filtro venga prima dei tasti forzati sia che venga dopo. Il pilota non forza mai lo scatto.
	 */
	public static Input apply(Input in, boolean mapOpen, boolean sneakForced) {
		if (!mapOpen) {
			return in;
		}
		boolean shift = sneakForced && in.shift();
		if (shift == in.shift() && !in.sprint()) {
			return in;
		}
		return new Input(in.forward(), in.backward(), in.left(), in.right(), in.jump(), shift, false);
	}

	/**
	 * {@code true} se la pressione di un tasto <i>a interruttore</i> va ignorata: con la mappa aperta, per
	 * accovacciarsi e scattare con l'opzione <i>interruttore</i>. Senza, ogni {@code Shift} della selezione invertirebbe
	 * lo stato e alla chiusura della mappa il giocatore si troverebbe accovacciato (o in scatto) senza volerlo; così lo
	 * stato resta quello di quando la mappa si è aperta. Il rilascio non conta: per un interruttore non cambia nulla.
	 *
	 * @param down       il tasto premuto ({@code true}) o rilasciato
	 * @param toggleMode il tasto è accovacciarsi o scattare e la sua opzione è <i>interruttore</i>
	 */
	public static boolean ignoresTogglePress(boolean mapOpen, boolean down, boolean toggleMode) {
		return mapOpen && down && toggleMode;
	}
}

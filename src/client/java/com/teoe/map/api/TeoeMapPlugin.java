package com.teoe.map.api;

/**
 * Punto di ingresso per le mod che usano tEoE Map. Si dichiara nel {@code fabric.mod.json} della mod:
 * <pre>{@code "entrypoints": {
 *   "teoe_map": ["com.example.MyTeoeMapPlugin"]
 * }
 * }</pre>
 * La classe deve avere un costruttore pubblico senza argomenti. {@link #onInitialize} si chiama una volta, all'avvio
 * del client, sul main thread, quando tEoE Map ha finito la sua inizializzazione. Un'eccezione viene loggata e il
 * plugin ignorato, senza crash.
 */
@FunctionalInterface
public interface TeoeMapPlugin {
	/**
	 * @param api l'API già legata al mod id della mod che dichiara l'entrypoint
	 */
	void onInitialize(TeoeMapApi api);
}

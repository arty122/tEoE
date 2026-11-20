package com.teoe.map.api;

/**
 * Un listener registrato con uno dei metodi {@code on…} dell'API. {@link #close()} lo toglie; chiamarlo più volte non
 * fa nulla.
 */
@FunctionalInterface
public interface Subscription extends AutoCloseable {
	/** Toglie il listener. Idempotente; qualsiasi thread. */
	@Override
	void close();
}

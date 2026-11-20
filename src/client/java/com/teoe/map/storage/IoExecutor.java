package com.teoe.map.storage;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * L'unico executor per le letture e le scritture su disco (SPEC §5.4): un solo thread daemon chiamato
 * {@value #THREAD_NAME}. I task girano in ordine FIFO; lo storage si basa su questo ordine (una lettura accodata
 * dopo una scrittura dello stesso file vede i dati scritti).
 * <p>
 * Va creato una volta sola per tutto il client e condiviso tra le {@link MapStorage} che si susseguono.
 */
public final class IoExecutor implements AutoCloseable {
	public static final String THREAD_NAME = "teoe-map-io";

	private final ExecutorService executor;
	private volatile Thread thread;

	public IoExecutor() {
		executor = Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, THREAD_NAME);
			t.setDaemon(true);
			thread = t;
			return t;
		});
	}

	/** true se il thread corrente è il thread di IO. */
	public boolean isIoThread() {
		return Thread.currentThread() == thread;
	}

	/** Esegue {@code task} sul thread di IO. Il future fallisce con l'eccezione del task. */
	public <T> CompletableFuture<T> submit(Callable<T> task) {
		CompletableFuture<T> future = new CompletableFuture<>();
		try {
			executor.execute(() -> {
				try {
					future.complete(task.call());
				} catch (Throwable t) {
					future.completeExceptionally(t);
				}
			});
		} catch (RejectedExecutionException e) {
			future.completeExceptionally(e);
		}
		return future;
	}

	/** Come {@link #submit}, per un task senza risultato. */
	public CompletableFuture<Void> run(IoTask task) {
		return submit(() -> {
			task.run();
			return null;
		});
	}

	/** Si completa quando tutti i task accodati prima di questa chiamata sono terminati. */
	public CompletableFuture<Void> drain() {
		return run(() -> {
		});
	}

	/** Non accetta altri task e attende (al massimo 30 s) che quelli accodati finiscano. */
	@Override
	public void close() {
		executor.shutdown();
		try {
			if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
				executor.shutdownNow();
			}
		} catch (InterruptedException e) {
			executor.shutdownNow();
			Thread.currentThread().interrupt();
		}
	}

	@FunctionalInterface
	public interface IoTask {
		void run() throws Exception;
	}
}

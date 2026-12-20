/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.teoe.map.elytra;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapMessages;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * Anteprima di un percorso elytra (WP-32, comando {@code /teoemap elytra path}): dal giocatore a {@code (x, 64, z)}
 * con il pathfinder della mod, senza volare. Riprende {@code ElytraProcess.pathTo(GoalXZ)}/{@code isSupportedPos} e
 * {@code PathManager.pathToDestination}/{@code pathNextSegment} di Baritone, con una differenza: il segmento dopo si
 * calcola subito dall'ultimo nodo, senza aspettare che i chunk lì siano caricati (in volo Baritone aspetta), fino a
 * {@value #MAX_SEGMENTS} segmenti. Il percorso si pubblica per il layer della mappa a ogni segmento.
 * <p>
 * Avvio e risultati sul main thread; le ricerche sugli executor del contesto.
 */
public final class ElytraPathPreview {
	/** Massimo numero di segmenti di un'anteprima. */
	public static final int MAX_SEGMENTS = 50;
	/** La quota della destinazione, come {@code ElytraProcess.pathTo(GoalXZ)}: sotto il tetto, il pathfinder la sposta. */
	public static final int DESTINATION_Y = 64;
	/** Sopra questa quota il Nether non è supportato (niente volo sopra il tetto). */
	public static final int MAX_Y_EXCLUSIVE = NetherPathfinderContext.NETHER_ROOF_HEIGHT - 1;

	/** Il percorso dell'ultima anteprima, letto dal render thread. */
	private static volatile List<BlockPos> path = List.of();
	/** Cresce a ogni avvio e a ogni {@link #clear()}: i risultati di un'anteprima superata si scartano. Main thread. */
	private static int generation;

	private ElytraPathPreview() {
	}

	/** Il percorso da disegnare (vuoto se non c'è); da qualsiasi thread. */
	public static List<BlockPos> path() {
		return path;
	}

	/** Cancella l'anteprima (e scarta le ricerche ancora in corso). Main thread. */
	public static void clear() {
		generation++;
		path = List.of();
	}

	/**
	 * Calcola il percorso dal giocatore a {@code (x, z)}. Main thread.
	 *
	 * @param out dove scrivere i messaggi (sul main thread, anche più tardi)
	 * @return {@code false} se non è partito (il motivo è già in {@code out})
	 */
	public static boolean start(int x, int z, Consumer<Component> out) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		LocalPlayer player = mc.player;
		if (level == null || player == null || level.dimension() != Level.NETHER) {
			out.accept(Component.literal("Anteprima elytra: solo nel Nether").withStyle(ChatFormatting.RED));
			return false;
		}
		BlockPos feet = ElytraWorld.playerFeet(player);
		BlockPos dest = new BlockPos(x, DESTINATION_Y, z);
		int minY = level.dimensionType().minY();
		if (!isSupported(feet, minY)) {
			out.accept(Component.literal("Anteprima elytra: il giocatore deve stare sotto il tetto del Nether")
					.withStyle(ChatFormatting.RED));
			return false;
		}
		NetherPathfinderContext ctx = ElytraWorld.acquire();
		if (ctx == null) {
			out.accept(Component.literal("Anteprima elytra: contesto del pathfinder non disponibile")
					.withStyle(ChatFormatting.RED));
			return false;
		}
		int gen = ++generation;
		path = List.of();
		out.accept(Component.literal("Anteprima elytra: calcolo del percorso verso " + MapMessages.coord(x) + " "
				+ MapMessages.coord(z) + "…"));
		segment(ctx, gen, feet, dest, List.of(), 1, System.nanoTime(), out);
		return true;
	}

	/** Come {@code ElytraProcess.isSupportedPos} nel Nether senza volo sopra il tetto. */
	static boolean isSupported(BlockPos pos, int minY) {
		return pos.getY() >= minY && pos.getY() < MAX_Y_EXCLUSIVE;
	}

	/** Lunghezza della spezzata, in blocchi. */
	static double length(List<BlockPos> nodes) {
		double sum = 0;
		for (int i = 1; i < nodes.size(); i++) {
			sum += Math.sqrt(nodes.get(i - 1).distSqr(nodes.get(i)));
		}
		return sum;
	}

	private static void segment(NetherPathfinderContext ctx, int gen, BlockPos from, BlockPos dest,
			List<BlockPos> before, int n, long startNanos, Consumer<Component> out) {
		Minecraft mc = Minecraft.getInstance();
		ctx.pathFindAsync(from, dest).whenCompleteAsync((segment, ex) -> {
			if (gen != generation) {
				return; // anteprima cancellata o sostituita
			}
			if (ex != null) {
				Throwable cause = ex instanceof CompletionException && ex.getCause() != null ? ex.getCause() : ex;
				if (cause instanceof PathCalculationException) {
					out.accept(Component.literal("Anteprima elytra: percorso non trovato (segmento " + n + ")")
							.withStyle(ChatFormatting.RED));
				} else {
					TeoeMapClient.LOGGER.error("Elytra: errore nel calcolo dell'anteprima", cause);
					out.accept(Component.literal("Anteprima elytra: errore nel calcolo, vedi il log")
							.withStyle(ChatFormatting.RED));
				}
				return;
			}
			// Come pathNextSegment: il segmento nuovo parte dall'ultimo nodo e si attacca dopo i precedenti.
			List<BlockPos> full = List.copyOf(segment.prepend(before.stream()).collect());
			path = full;
			if (full.isEmpty()) {
				out.accept(Component.literal("Anteprima elytra: percorso vuoto").withStyle(ChatFormatting.RED));
			} else if (segment.isFinished() || n >= MAX_SEGMENTS) {
				double secs = (System.nanoTime() - startNanos) / 1e9;
				String what = segment.isFinished() ? "Percorso elytra" : "Percorso elytra incompleto";
				out.accept(Component.literal(String.format(Locale.ROOT, "%s: %.0f blocchi, %d nodi, %d segmenti, %.1f s",
						what, length(full), full.size(), n, secs)));
			} else {
				segment(ctx, gen, full.get(full.size() - 1), dest, full, n + 1, startNanos, out);
			}
		}, mc::execute);
	}
}

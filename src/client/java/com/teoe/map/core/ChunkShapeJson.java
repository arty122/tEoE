package com.teoe.map.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Le forme dei file JSON della mod (aree nascoste, WP-108; aree mappate, WP-126): dentro un oggetto, {@code "rect":
 * [minX, minZ, maxX, maxZ]} (chunk, estremi compresi) oppure {@code "polygon": [[x, z], ...]} (vertici interi, angoli
 * di chunk, da 3 a {@value ChunkShape#MAX_VERTICES}). Java puro.
 */
public final class ChunkShapeJson {
	private static final String RECT = "rect";
	private static final String POLYGON = "polygon";

	private ChunkShapeJson() {
	}

	/** Aggiunge a {@code o} il campo della forma. */
	public static void write(ChunkShape shape, JsonObject o) {
		JsonArray out = new JsonArray();
		if (shape instanceof ChunkShape.Polygon p) {
			for (int v = 0; v < p.size(); v++) {
				JsonArray xz = new JsonArray();
				xz.add(p.x(v));
				xz.add(p.z(v));
				out.add(xz);
			}
			o.add(POLYGON, out);
		} else {
			ChunkRect r = shape.bounds();
			out.add(r.minX());
			out.add(r.minZ());
			out.add(r.maxX());
			out.add(r.maxZ());
			o.add(RECT, out);
		}
	}

	/**
	 * La forma scritta in {@code o} da {@link #write}; con tutti e due i campi vale il poligono.
	 *
	 * @throws RuntimeException se la forma manca o non è valida (chi legge scarta la voce)
	 */
	public static ChunkShape read(JsonObject o) {
		if (o.has(POLYGON)) {
			JsonArray vs = o.getAsJsonArray(POLYGON);
			int[] xs = new int[vs.size()];
			int[] zs = new int[vs.size()];
			for (int i = 0; i < xs.length; i++) {
				JsonArray xz = vs.get(i).getAsJsonArray();
				if (xz.size() != 2) {
					throw new IllegalArgumentException("vertice senza due coordinate");
				}
				xs[i] = exactInt(xz.get(0));
				zs[i] = exactInt(xz.get(1));
			}
			return ChunkShape.polygon(xs, zs);
		}
		JsonArray r = o.getAsJsonArray(RECT);
		if (r == null || r.size() != 4) {
			throw new IllegalArgumentException("né rect di 4 numeri né polygon");
		}
		return ChunkShape.rect(new ChunkRect(exactInt(r.get(0)), exactInt(r.get(1)), exactInt(r.get(2)),
				exactInt(r.get(3))));
	}

	/** Un intero senza parte decimale né overflow; altrimenti {@link IllegalArgumentException}. */
	private static int exactInt(JsonElement e) {
		double v = e.getAsDouble();
		if (v != Math.rint(v) || v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("non è un intero: " + e);
		}
		return (int) v;
	}
}

package com.teoe.map.view;

import org.jetbrains.annotations.Nullable;

import java.util.function.Predicate;

/**
 * Il Goal Manager della mappa aperta (WP-144), in Java puro: la modalità accesa o spenta, lo strumento scelto e i giri
 * della spirale. Non è mai accesa insieme alla modalità mappa ({@link DrawMode}): ci pensa {@link MapInputController}, che
 * tiene lo stato. L'elenco delle code e il suo punto d'inserimento stanno in {@code nav.GoalListPanel}, le azioni degli
 * strumenti in {@code nav.GoalTools}. In RAM, non in config. Solo render thread.
 */
public final class GoalMode {
	/** Gli strumenti, nell'ordine della colonna ({@link GoalToolbar}): uno per ogni azione che accoda goal, più la cancellazione. */
	public enum Tool {
		GOTO("teoe_map.action.nav_goto", false),
		FINISH("teoe_map.action.nav_finish", false),
		SPIRAL("teoe_map.goals.tool.spiral", false),
		FOLLOW("teoe_map.action.nav_follow", false),
		SCAN_AREA("teoe_map.action.nav_scan_area", true),
		SCAN_TRAILS("teoe_map.action.nav_scan_nether_trails", true),
		DELETE("teoe_map.goals.tool.delete", true);

		private final String translationKey;
		private final boolean area;

		Tool(String translationKey, boolean area) {
			this.translationKey = translationKey;
			this.area = area;
		}

		public String translationKey() {
			return translationKey;
		}

		/** {@code true} se lavora su un'area ({@code Shift} + trascinamento o {@code Ctrl} + click), {@code false} su un punto. */
		public boolean isArea() {
			return area;
		}
	}

	private final int minTurns;
	private final int maxTurns;
	private boolean active;
	private @Nullable Tool tool;
	private int turns;
	/** Le frazioni di scatto della rotellina non ancora diventate un giro (touchpad). */
	private double scrollRest;

	GoalMode(int minTurns, int maxTurns) {
		this.minTurns = minTurns;
		this.maxTurns = maxTurns;
		this.turns = minTurns;
	}

	public boolean active() {
		return active;
	}

	/** Accende la modalità senza strumento, con {@code turns} giri della spirale (quelli della config). */
	void enter(int turns) {
		active = true;
		tool = null;
		this.turns = Math.clamp(turns, minTurns, maxTurns);
		scrollRest = 0;
	}

	/** Spegne la modalità, strumento compreso. @return {@code true} se era accesa */
	boolean exit() {
		boolean was = active;
		active = false;
		tool = null;
		return was;
	}

	/** Lo strumento scelto; {@code null} se nessuno. */
	public @Nullable Tool tool() {
		return tool;
	}

	/** {@code true} con uno strumento a punto scelto: il click sinistro mette un goal. */
	public boolean pointTool() {
		return tool != null && !tool.isArea();
	}

	/** Un click sullo strumento {@code t}: lo sceglie, o lo toglie se era già scelto. */
	void select(Tool t) {
		if (active) {
			tool = tool == t ? null : t;
			scrollRest = 0;
		}
	}

	/** Toglie lo strumento. @return {@code true} se ce n'era uno */
	boolean clearTool() {
		boolean was = tool != null;
		tool = null;
		return was;
	}

	/** La vista è cambiata: lo strumento resta solo se lì è disponibile. */
	void viewChanged(Predicate<Tool> available) {
		if (tool != null && !available.test(tool)) {
			tool = null;
		}
	}

	/** I giri della spirale. */
	public int turns() {
		return turns;
	}

	/** {@code Ctrl} + rotellina con la spirale: un giro per scatto (in su aggiunge), entro i limiti della config. */
	void scrollTurns(double amount) {
		scrollRest += amount;
		int steps = (int) Math.clamp(scrollRest, -maxTurns, maxTurns);
		scrollRest -= steps;
		if (Math.abs(scrollRest) > 1) {
			scrollRest = 0; // uno scatto enorme: il resto non conta
		}
		int next = Math.clamp((long) turns + steps, minTurns, maxTurns);
		if (next != turns + steps) {
			scrollRest = 0; // al limite: lo scatto opposto vale subito
		}
		turns = next;
	}
}

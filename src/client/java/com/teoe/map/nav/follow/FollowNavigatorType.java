package com.teoe.map.nav.follow;

import java.util.List;

/**
 * Il navigatore del trail follower ({@code navFollowNavigator}, WP-47): i due del prototipo dell'operatore portati
 * nella mod e, dal simulatore, Skeleton (WP-89) e Falena (WP-133). Dal WP-133 si scelgono solo quelli di
 * {@link #SELECTABLE}: Frontier e Predictive restano per il confronto nel simulatore e nei test. Uno nuovo = costante qui
 * + {@code case} in {@link #create} + posto in {@link #SELECTABLE} + traduzione
 * {@code teoe_map.config.nav.follow_navigator.<nome>}.
 */
public enum FollowNavigatorType {
	/** Vola al miglior chunk della frontiera della trail ({@link FrontierNavigator}). */
	FRONTIER,
	/** Proietta il goal oltre il miglior chunk della frontiera, lungo la trail ({@link PredictiveNavigator}). */
	PREDICTIVE,
	/** Segue la topologia della trail attorno al giocatore, goal sempre oltre la vista ({@link SkeletonNavigator}, WP-89). */
	SKELETON,
	/** Si orienta toccando i due orli della trail, goal sempre oltre la vista ({@link FalenaNavigator}, WP-133). */
	FALENA;

	/** I navigatori della config, nell'ordine della schermata; uno salvato che non è qui torna al default. */
	public static final List<FollowNavigatorType> SELECTABLE = List.of(SKELETON, FALENA);

	/** Un navigatore nuovo, senza stato. */
	public TrailNavigator create() {
		return switch (this) {
			case FRONTIER -> new FrontierNavigator();
			case PREDICTIVE -> new PredictiveNavigator();
			case SKELETON -> new SkeletonNavigator();
			case FALENA -> new FalenaNavigator();
		};
	}
}

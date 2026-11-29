package com.teoe.map.nav.follow;

/**
 * Il navigatore del trail follower ({@code navFollowNavigator}, WP-47): i due del prototipo dell'operatore portati
 * nella mod e, dal WP-89, Skeleton dal simulatore. Uno nuovo = costante qui + {@code case} in {@link #create} +
 * traduzione {@code teoe_map.config.nav.follow_navigator.<nome>}.
 */
public enum FollowNavigatorType {
	/** Vola al miglior chunk della frontiera della trail ({@link FrontierNavigator}). */
	FRONTIER,
	/** Proietta il goal oltre il miglior chunk della frontiera, lungo la trail ({@link PredictiveNavigator}). */
	PREDICTIVE,
	/** Segue la topologia della trail attorno al giocatore, goal sempre oltre la vista ({@link SkeletonNavigator}, WP-89). */
	SKELETON;

	/** Un navigatore nuovo, senza stato. */
	public TrailNavigator create() {
		return switch (this) {
			case FRONTIER -> new FrontierNavigator();
			case PREDICTIVE -> new PredictiveNavigator();
			case SKELETON -> new SkeletonNavigator();
		};
	}
}

/**
 * Il trail follower (WP-47, GUIDE §16.7), in Java puro: il registro cronologico dei chunk per dimensione
 * ({@link com.teoe.map.nav.follow.TrailChunkLog}, su disco con {@link com.teoe.map.nav.follow.TrailLogFile}, per
 * sessione in {@link com.teoe.map.nav.follow.TrailLogs}), i navigatori portati dal prototipo dell'operatore
 * ({@link com.teoe.map.nav.follow.FrontierNavigator}, {@link com.teoe.map.nav.follow.PredictiveNavigator} sul
 * {@link com.teoe.map.nav.follow.GoalSelector}) e il follower ({@link com.teoe.map.nav.follow.TrailFollower}), che
 * produce le azioni {@code TRAIL_FOLLOW} della coda. Il collante con Minecraft sta in {@code nav.Navigation}.
 */
package com.teoe.map.nav.follow;

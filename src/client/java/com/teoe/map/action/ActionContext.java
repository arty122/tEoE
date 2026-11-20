package com.teoe.map.action;

/**
 * Il contesto in cui si apre il menu: un punto ({@link PointContext}) o un'area ({@link AreaContext}). Interno dal
 * WP-49 (fino al WP-48 era nell'API pubblica).
 */
public sealed interface ActionContext permits PointContext, AreaContext {
}

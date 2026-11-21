/**
 * Pin (WP-79): posizioni segnate al volo sulla mappa, più semplici dei checkpoint. Il record
 * {@link com.teoe.map.pin.Pin}, lo store per mondo ({@link com.teoe.map.pin.PinStore}, {@code <worldId>/pins.json},
 * scritture raggruppate) con il suo ciclo di vita ({@link com.teoe.map.pin.Pins}), l'indice spaziale immutabile
 * ({@link com.teoe.map.pin.PinIndex}), il layer delle bandierine ({@link com.teoe.map.pin.PinLayer}, con il
 * diradamento di {@code PinDrawPlan}) e le azioni del menu e della rotellina ({@link com.teoe.map.pin.PinActions}).
 * Le altre mod li useranno con l'API dal WP-80.
 */
package com.teoe.map.pin;

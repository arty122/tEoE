package com.teoe.map.compat;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

/**
 * Stato del client che cambia posto tra le versioni (WP-55): schermata aperta, overlay di caricamento, HUD nascosto
 * (F1), camera principale, chat e action bar. Dalla 26.2 schermata e overlay stanno in {@code Minecraft.gui}, chat,
 * action bar e HUD nascosto in {@code Minecraft.gui.hud}; dalla 26.1 i messaggi del client hanno metodi propri. Tutto dal main thread.
 */
public final class Client {
	private Client() {
	}

	/** La schermata aperta, {@code null} se non ce n'è. */
	public static Screen screen() {
		//? if >=26.2 {
		/*return Minecraft.getInstance().gui.screen();
		*///?} else
		return Minecraft.getInstance().screen;
	}

	public static void setScreen(Screen screen) {
		//? if >=26.2 {
		/*Minecraft.getInstance().gui.setScreen(screen);
		*///?} else
		Minecraft.getInstance().setScreen(screen);
	}

	/** L'overlay di caricamento (risorse), {@code null} se non c'è. */
	public static Overlay overlay() {
		//? if >=26.2 {
		/*return Minecraft.getInstance().gui.overlay();
		*///?} else
		return Minecraft.getInstance().getOverlay();
	}

	/** L'HUD è nascosto (F1). */
	public static boolean hideGui() {
		//? if >=26.2 {
		/*return Minecraft.getInstance().gui.hud.isHidden();
		*///?} else
		return Minecraft.getInstance().options.hideGui;
	}

	public static Camera mainCamera() {
		//? if >=26.2 {
		/*return Minecraft.getInstance().gameRenderer.mainCamera();
		*///?} else
		return Minecraft.getInstance().gameRenderer.getMainCamera();
	}

	/**
	 * La render distance effettiva in chunk: quella del client, limitata dalla view distance del server se la manda
	 * (WP-89, la vista del trail follower).
	 */
	public static int viewDistanceChunks() {
		return Minecraft.getInstance().options.getEffectiveRenderDistance();
	}

	/** Un messaggio del client in chat (non mandato al server). */
	public static void chat(Component message) {
		//? if >=26.2 {
		/*Minecraft.getInstance().gui.hud.getChat().addClientSystemMessage(message);
		*///?} elif >=26.1 {
		/*Minecraft.getInstance().gui.getChat().addClientSystemMessage(message);
		*///?} else
		Minecraft.getInstance().gui.getChat().addMessage(message);
	}

	/** Un messaggio nell'action bar, senza l'effetto arcobaleno. */
	public static void actionBar(Component message) {
		//? if >=26.2 {
		/*Minecraft.getInstance().gui.hud.setOverlayMessage(message, false);
		*///?} else
		Minecraft.getInstance().gui.setOverlayMessage(message, false);
	}

	/** {@code displayClientMessage} del giocatore: action bar se {@code actionBar}, altrimenti chat. */
	public static void displayClientMessage(LocalPlayer player, Component message, boolean actionBar) {
		//? if >=26.1 {
		/*if (actionBar) {
			player.sendOverlayMessage(message);
		} else {
			player.sendSystemMessage(message);
		}
		*///?} else
		player.displayClientMessage(message, actionBar);
	}
}

package com.teoe.map.compat;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;

//? if >=26.1 {
/*import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
*///?} else
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

/**
 * Nodi dei comandi del client (WP-55): {@code ClientCommandManager} di Fabric API, dalla 26.1 {@code ClientCommands}.
 * Si importano in modo statico come gli originali.
 */
public final class Commands {
	private Commands() {
	}

	public static LiteralArgumentBuilder<FabricClientCommandSource> literal(String name) {
		//? if >=26.1 {
		/*return ClientCommands.literal(name);
		*///?} else
		return ClientCommandManager.literal(name);
	}

	public static <T> RequiredArgumentBuilder<FabricClientCommandSource, T> argument(String name, ArgumentType<T> type) {
		//? if >=26.1 {
		/*return ClientCommands.argument(name, type);
		*///?} else
		return ClientCommandManager.argument(name, type);
	}
}

/*
 * PrimeBackup Porting - Registers Fabric server lifecycle and command callbacks used by the managed bridge.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.porting;

import com.mojang.brigadier.CommandDispatcher;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.level.ServerPlayer;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;

final class PrimeBackupHooks {
	private PrimeBackupHooks() {
	}

	static void register() {
		ServerLifecycleEvents.SERVER_STARTED.register(AgentRuntime::onServerStarted);
		ServerLifecycleEvents.SERVER_STOPPING.register(AgentRuntime::onServerStopping);
		ServerTickEvents.END_SERVER_TICK.register(AgentRuntime::tick);
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
				AgentRuntime.onPlayerJoined(handler, server));
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> registerCommands(dispatcher));
	}

	private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(literal("primebackup")
				.executes(context -> {
					if (!isGamemaster(context.getSource())) {
						return 0;
					}
					message(context.getSource(), "PrimeBackup UI: " + AgentRuntime.uiUrl());
					return 1;
				})
				.then(literal("ui").requires(PrimeBackupHooks::isGamemaster).executes(context -> {
					message(context.getSource(), "PrimeBackup UI: " + AgentRuntime.uiUrl());
					return 1;
				}))
				.then(literal("status").requires(PrimeBackupHooks::isGamemaster).executes(context -> {
					AgentRuntime.status().thenAccept(response -> context.getSource().getServer().execute(() -> {
						if (response == null) {
							message(context.getSource(), "PrimeBackup manager is unavailable: " + AgentRuntime.lastError());
						} else {
							message(context.getSource(), "PrimeBackup manager HTTP " + response.statusCode());
						}
					}));
					message(context.getSource(), "Requested PrimeBackup status");
					return 1;
				}))
				.then(literal("backup").requires(PrimeBackupHooks::isGamemaster).executes(context -> {
					AgentRuntime.requestBackup("Fabric command").thenAccept(response ->
							context.getSource().getServer().execute(() ->
									message(context.getSource(), response != null && response.statusCode() < 300
											? "PrimeBackup backup request accepted"
											: "PrimeBackup backup request failed: " + AgentRuntime.lastError())));
					return 1;
				}))
				.then(literal("mcdr")
						.then(argument("command", greedyString()).executes(context -> {
							String command = getString(context, "command").trim();
							if (!command.startsWith("!!")) {
								message(context.getSource(), "PrimeBackup only forwards MCDR custom commands");
								return 0;
							}
							ServerPlayer sourcePlayer = context.getSource().getPlayer();
							String player = sourcePlayer == null ? null : sourcePlayer.getGameProfile().name();
							AgentRuntime.executeMcdrCommand(player, command).thenAccept(response ->
									context.getSource().getServer().execute(() -> {
										if (response == null || response.statusCode() >= 400) {
											message(context.getSource(), "PrimeBackup command bridge is unavailable: "
													+ AgentRuntime.lastError());
										} else {
											message(context.getSource(), "PrimeBackup command sent to MCDR");
										}
									}));
							return 1;
						}))));
	}

	private static boolean isGamemaster(CommandSourceStack source) {
		return source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	private static void message(CommandSourceStack source, String text) {
		source.sendSuccess(() -> Component.literal(text), false);
	}
}


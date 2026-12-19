/*
 * PrimeBackup Porting - Registers Fabric server lifecycle and command callbacks used by the managed bridge.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.porting;

import com.mojang.brigadier.CommandDispatcher;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.level.ServerPlayer;

import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;

final class PrimeBackupHooks {
	private static final long SWITCH_COOLDOWN_MS = 1800L;
	private static final Map<UUID, Long> LAST_SWITCH_REQUEST = new ConcurrentHashMap<>();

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
		dispatcher.register(literal("servers").executes(context -> {
			requestServerList(context.getSource());
			return 1;
		}));
		dispatcher.register(literal("server")
				.executes(context -> {
					requestServerList(context.getSource());
					return 1;
				})
				.then(literal("list").executes(context -> {
					requestServerList(context.getSource());
					return 1;
				}))
				.then(argument("instance", word()).executes(context -> {
					ServerPlayer player = context.getSource().getPlayer();
					if (player == null) {
						error(context.getSource(), "该命令只能由游戏内玩家执行");
						return 0;
					}
					String targetId = getString(context, "instance");
					long now = System.currentTimeMillis();
					Long previous = LAST_SWITCH_REQUEST.put(player.getUUID(), now);
					if (previous != null && now - previous < SWITCH_COOLDOWN_MS) {
						error(context.getSource(), "切服请求过于频繁，请稍候再试");
						return 0;
					}
					message(context.getSource(), "正在请求切换到实例 " + targetId + "，请稍候...");
					CompletableFuture<HttpResponse<String>> request =
							AgentRuntime.switchServer(
									player.getGameProfile().name(),
									player.getUUID().toString(),
									targetId
							);
					AtomicBoolean completed = new AtomicBoolean(false);
					request.whenComplete((response, ignored) -> {
						completed.set(true);
						context.getSource().getServer().execute(() ->
								handleSwitchResponse(context.getSource(), player, response));
					});
					CompletableFuture.delayedExecutor(4, TimeUnit.SECONDS).execute(() -> {
						if (completed.get()) return;
						context.getSource().getServer().execute(() ->
								message(context.getSource(), "目标实例尚未就绪，仍在启动或检测中，请稍候..."));
					});
					return 1;
				})));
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

	private static void requestServerList(CommandSourceStack source) {
		AgentRuntime.listInstances().thenAccept(response ->
				source.getServer().execute(() -> {
					if (response == null) {
						error(source, "控制中心不可用：" + AgentRuntime.lastError());
						return;
					}
					if (response.statusCode() >= 400) {
						error(source, "控制中心返回错误：HTTP " + response.statusCode());
						return;
					}
					try {
						JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
						JsonArray instances = root.getAsJsonArray("instances");
						StringBuilder text = new StringBuilder("服务器实例：");
						for (int i = 0; i < instances.size(); i++) {
							JsonObject item = instances.get(i).getAsJsonObject();
							if (i > 0) text.append("；");
							text.append(item.get("id").getAsString())
									.append("=")
									.append(item.get("name").getAsString())
									.append("[")
									.append(item.has("state") ? item.get("state").getAsString() : "unknown")
									.append("]");
						}
						message(source, text.toString());
						message(source, "输入 /server <实例ID> 可将自己切换到目标服务器");
					} catch (Exception e) {
						error(source, "读取实例列表失败：" + e.getMessage());
					}
				}));
	}

	private static void handleSwitchResponse(
			CommandSourceStack source,
			ServerPlayer player,
			HttpResponse<String> response
	) {
		if (response == null) {
			error(source, "切换失败：控制中心不可用（" + AgentRuntime.lastError() + "）");
			return;
		}
		try {
			JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
			if (response.statusCode() >= 400) {
				String detail = root.has("message")
						? root.get("message").getAsString()
						: "HTTP " + response.statusCode();
				error(source, "切换失败：" + detail);
				return;
			}
			if (root.has("proxy") && root.get("proxy").isJsonPrimitive() && root.get("proxy").getAsBoolean()) {
				message(source, "已通过 Velocity 请求切换到实例 "
						+ root.get("name").getAsString() + "，即将完成切服...");
				return;
			}
			String host = root.get("host").getAsString();
			int port = root.get("port").getAsInt();
			if (!host.matches("[A-Za-z0-9._:\\-\\[\\]]+")) {
				error(source, "切换失败：目标地址格式无效");
				return;
			}
			String playerName = player.getGameProfile().name();
			if (!playerName.matches("[A-Za-z0-9_]{1,16}")) {
				error(source, "切换失败：无法识别当前玩家昵称");
				return;
			}
			message(source, "正在转移到实例 " + root.get("name").getAsString()
					+ "（" + host + ":" + port + "）...");
			AgentRuntime.runServerCommand(
					source.getServer(),
					"transfer " + host + " " + port + " " + playerName
			);
		} catch (Exception e) {
			error(source, "处理切服结果失败：" + e.getMessage());
		}
	}

	private static boolean isGamemaster(CommandSourceStack source) {
		return source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	private static void message(CommandSourceStack source, String text) {
		source.sendSystemMessage(Component.literal("[PrimeBackup] " + text));
	}

	private static void error(CommandSourceStack source, String text) {
		source.sendSystemMessage(Component.literal("[PrimeBackup] " + text).withStyle(ChatFormatting.RED));
	}
}


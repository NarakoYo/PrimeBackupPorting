/*
 * PrimeBackup Porting - Fabric-side manager bootstrap, heartbeat, player metadata, and lifecycle bridge client.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.porting;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AgentRuntime {
	private static final Pattern ACTION_PATTERN = Pattern.compile("\"action\"\\s*:\\s*\"([^\"]+)\"");
	private static final Pattern JOB_PATTERN = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"");
	private static final Pattern STATE_PATTERN = Pattern.compile("\"state\"\\s*:\\s*\"([^\"]+)\"");
	private static final Pattern BACKUPS_PATTERN = Pattern.compile("\"backups\"\\s*:\\s*\\[");
	private static final HttpClient HTTP = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(2))
			.build();
	private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(
			Thread.ofPlatform().name("primebackup-fabric").daemon(true).factory()
	);

	private static volatile boolean agentStarting;
	private static volatile boolean agentReady;
	private static volatile long lastControlRequest;
	private static volatile String lastError;
	private static Path gameDirectory;
	private static Path managerConfigPath;

	private AgentRuntime() {
	}

	static void onServerStarted(MinecraftServer server) {
		gameDirectory = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
		managerConfigPath = FabricLoader.getInstance().getConfigDir()
				.resolve(PrimeBackupPorting.MOD_ID)
				.resolve("manager.properties")
				.toAbsolutePath()
				.normalize();
		prepareControlBootstrapIfOwner();
		refreshManagerConnection();
		heartbeat(server);
	}

	static void onServerStopping(MinecraftServer server) {
		post("/api/v1/attached/offline", "{}");
	}

	static void onPlayerJoined(ServerGamePacketListenerImpl handler, MinecraftServer server) {
		Properties properties = readConfig();
		if (!Boolean.parseBoolean(properties.getProperty("trustedNetworkAdmin", "true"))) {
			return;
		}
		try {
			String addressText = handler.player.getIpAddress();
			if (!isTrustedLocalAddress(InetAddress.getByName(addressText))) {
				return;
			}
			String player = handler.player.getGameProfile().name();
			runServerCommand(server, "op " + player);
			post("/api/v1/players/local-admin", "{\"player\":" + quote(player) + "}");
			PrimeBackupPorting.LOGGER.info("Granted local-network administrator access to {}", player);
		} catch (Exception e) {
			lastError = rootMessage(e);
			PrimeBackupPorting.LOGGER.warn("Failed to grant local-network administrator access", e);
		}
	}

	static void tick(MinecraftServer server) {
		if (server.getTickCount() % 20 != 0) {
			return;
		}
		refreshManagerConnection();
		heartbeat(server);
		if (agentReady && System.currentTimeMillis() - lastControlRequest > 900) {
			lastControlRequest = System.currentTimeMillis();
			pollControl(server);
		}
	}

	static CompletableFuture<HttpResponse<String>> requestBackup(String reason) {
		return post(
				"/api/v1/backups/create",
				"{\"comment\":" + quote(reason) + "}"
		);
	}

	static CompletableFuture<HttpResponse<String>> executeMcdrCommand(String player, String command) {
		return post("/api/v1/commands/execute", mcdrCommandBody(player, command));
	}

	static String mcdrCommandBody(String player, String command) {
		String playerName = player == null ? "" : player;
		String source = playerName.isBlank() ? "console" : "player";
		return "{\"kind\":\"mcdr\",\"source\":\"" + source + "\",\"player\":" + quote(playerName) +
				",\"command\":" + quote(command) + "}";
	}

	static CompletableFuture<HttpResponse<String>> status() {
		return get("/api/v1/status");
	}

	static CompletableFuture<HttpResponse<String>> listInstances() {
		return get("/api/v1/instances");
	}

	static CompletableFuture<HttpResponse<String>> switchServer(
			String player,
			String playerUuid,
			String targetId
	) {
		return post(
				"/api/v1/instances/switch",
				"{\"id\":" + quote(targetId)
						+ ",\"player\":" + quote(player)
						+ ",\"uuid\":" + quote(playerUuid) + "}",
				Duration.ofSeconds(130)
		);
	}

	static boolean isReady() {
		return agentReady;
	}

	static String uiUrl() {
		Properties properties = readConfig();
		String publicUrl = properties.getProperty("publicUrl", "").trim();
		if (!publicUrl.isEmpty()) return publicUrl;
		String host = properties.getProperty("host", "127.0.0.1");
		if (host.equals("0.0.0.0") || host.equals("::")) host = "127.0.0.1";
		return "http://" + host + ":"
				+ properties.getProperty("port", "25580") + "/";
	}

	static String lastError() {
		return lastError;
	}

	@SuppressWarnings("unchecked")
	static Path worldPath(MinecraftServer server) {
		for (String className : new String[]{
				"net.minecraft.world.level.storage.LevelResource",
				"net.minecraft.world.level.storage.WorldSavePath"
		}) {
			try {
				Class<?> resourceClass = Class.forName(className);
				Object root = resourceClass.isEnum()
						? Enum.valueOf(resourceClass.asSubclass(Enum.class), "ROOT")
						: resourceClass.getField("ROOT").get(null);
				for (String methodName : new String[]{"getWorldPath", "getSavePath"}) {
					try {
						Object result = server.getClass().getMethod(methodName, resourceClass).invoke(server, root);
						if (result instanceof Path path) {
							return path.toAbsolutePath().normalize();
						}
					} catch (ReflectiveOperationException ignored) {
					}
				}
			} catch (ReflectiveOperationException ignored) {
			}
		}
		Path game = FabricLoader.getInstance().getGameDir();
		String levelName = levelName(game);
		return FabricLoader.getInstance().getEnvironmentType().name().equals("CLIENT")
				? game.resolve("saves").resolve(levelName).toAbsolutePath().normalize()
				: game.resolve(levelName).toAbsolutePath().normalize();
	}

	private static synchronized void refreshManagerConnection() {
		if (agentReady || agentStarting) {
			return;
		}
		agentStarting = true;
		try {
			Properties properties = readConfig();
			int port = parseInt(properties.getProperty("port", "25580"), 25580);
			if (healthy(port)) {
				agentReady = true;
				lastError = null;
			}
		} finally {
			agentStarting = false;
		}
	}

	private static void prepareControlBootstrapIfOwner() {
		if (gameDirectory == null) {
			return;
		}
		Path childMarker = gameDirectory.resolve("config")
				.resolve(PrimeBackupPorting.MOD_ID)
				.resolve("control-child.properties");
		if (Files.isRegularFile(childMarker)) {
			return;
		}
		try {
			Path controlRoot = gameDirectory.resolve("PrimeBackupControl");
			Path destination = controlRoot.resolve("primebackup-agent.jar");
			ControlBootstrap.stage(gameDirectory, controlRoot);
			Path pending = controlRoot.resolve(ControlBootstrap.PENDING_FILE);
			if (!Files.isRegularFile(destination) && Files.isRegularFile(pending)) {
				ControlBootstrap.apply(gameDirectory, controlRoot);
			}
			ControlScriptGenerator.write(gameDirectory, controlRoot);
		} catch (Exception e) {
			lastError = rootMessage(e);
			PrimeBackupPorting.LOGGER.warn("Failed to materialize the independent PrimeBackup control launcher", e);
		}
	}

	private static void heartbeat(MinecraftServer server) {
		if (!agentReady) {
			return;
		}
		Path world = worldPath(server);
		post("/api/v1/attached/heartbeat", "{\"world\":" + quote(world.toString()) + "}");
		sendPlayerMetadata(server);
	}

	private static void sendPlayerMetadata(MinecraftServer server) {
		StringBuilder json = new StringBuilder("{\"players\":[");
		boolean first = true;
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (!first) {
				json.append(',');
			}
			first = false;
			json.append("{\"name\":").append(quote(player.getGameProfile().name()))
					.append(",\"uuid\":").append(quote(player.getUUID().toString()))
					.append(",\"dimension\":")
					.append(quote(player.level().dimension().identifier().toString()))
					.append(",\"x\":").append(player.getX())
					.append(",\"y\":").append(player.getY())
					.append(",\"z\":").append(player.getZ())
					.append('}');
		}
		json.append("]}");
		post("/api/v1/players/client-metadata", json.toString());
	}

	private static void pollControl(MinecraftServer server) {
		if (!agentReady) {
			return;
		}
		Path world = worldPath(server);
		String query;
		try {
			query = URLEncoder.encode(world.toString(), StandardCharsets.UTF_8);
		} catch (Exception e) {
			lastError = e.getMessage();
			return;
		}
		get("/api/v1/control/next?world=" + query).thenAccept(response -> {
			String action = match(ACTION_PATTERN, response);
			String job = match(JOB_PATTERN, response);
			if (action == null || job == null) {
				return;
			}
			server.execute(() -> handleControl(server, action, job));
		});
	}

	private static void handleControl(MinecraftServer server, String action, String job) {
		if (action.equals("save-on")) {
			runServerCommand(server, "save-on");
			post("/api/v1/control/ack", "{\"job\":" + quote(job) + "}");
			return;
		}
		if (!action.equals("backup")) {
			return;
		}
		runServerCommand(server, "save-off");
		runServerCommand(server, "save-all flush");
		SCHEDULER.schedule(() -> post(
				"/api/v1/control/backup-start",
				"{\"job\":" + quote(job) + ",\"reason\":\"Fabric online backup\"}"
		), 2, TimeUnit.SECONDS);
	}

	static void runServerCommand(MinecraftServer server, String command) {
		server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command);
	}

	private static Properties readConfig() {
		Properties properties = new Properties();
		if (managerConfigPath != null && Files.isRegularFile(managerConfigPath)) {
			try (InputStream input = Files.newInputStream(managerConfigPath)) {
				properties.load(input);
			} catch (IOException ignored) {
			}
		}
		return properties;
	}

	private static CompletableFuture<HttpResponse<String>> get(String path) {
		Properties properties = readConfig();
		String port = properties.getProperty("port", "25580");
		String token = properties.getProperty("token", "");
		HttpRequest.Builder builder = HttpRequest.newBuilder()
				.uri(URI.create("http://127.0.0.1:" + port + path))
				.timeout(Duration.ofSeconds(10))
				.header("X-PrimeBackup-Token", token)
				.GET();
		addInstanceHeader(builder, properties);
		HttpRequest request = builder.build();
		return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
				.exceptionally(error -> {
					lastError = rootMessage(error);
					return null;
				});
	}

	private static CompletableFuture<HttpResponse<String>> post(String path, String body) {
		return post(path, body, Duration.ofSeconds(30));
	}

	private static CompletableFuture<HttpResponse<String>> post(String path, String body, Duration timeout) {
		Properties properties = readConfig();
		String port = properties.getProperty("port", "25580");
		String token = properties.getProperty("token", "");
		HttpRequest.Builder builder = HttpRequest.newBuilder()
				.uri(URI.create("http://127.0.0.1:" + port + path))
				.timeout(timeout)
				.header("X-PrimeBackup-Token", token)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
		addInstanceHeader(builder, properties);
		HttpRequest request = builder.build();
		return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
				.exceptionally(error -> {
					lastError = rootMessage(error);
					return null;
				});
	}

	private static boolean healthy(int port) {
		try {
			HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create("http://127.0.0.1:" + port + "/health"))
					.timeout(Duration.ofSeconds(1))
					.GET()
					.build();
			return HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
		} catch (Exception ignored) {
			return false;
		}
	}

	private static String match(Pattern pattern, HttpResponse<String> response) {
		if (response == null || response.body() == null) {
			return null;
		}
		Matcher matcher = pattern.matcher(response.body());
		return matcher.find() ? matcher.group(1) : null;
	}

	private static String levelName(Path gameDirectory) {
		Path properties = gameDirectory.resolve("server.properties");
		if (Files.isRegularFile(properties)) {
			Properties values = new Properties();
			try (InputStream input = Files.newInputStream(properties)) {
				values.load(input);
				return values.getProperty("level-name", "world");
			} catch (IOException ignored) {
			}
		}
		return "world";
	}

	static boolean isTrustedLocalAddress(InetAddress address) {
		if (address.isLoopbackAddress() || address.isSiteLocalAddress()
				|| address.isLinkLocalAddress() || address.isAnyLocalAddress()) {
			return true;
		}
		byte[] bytes = address.getAddress();
		return bytes.length == 16 && (bytes[0] & 0xFE) == 0xFC;
	}

	private static String quote(String value) {
		return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

	private static void addInstanceHeader(HttpRequest.Builder builder, Properties properties) {
		String instanceId = properties.getProperty("instanceId", "").trim();
		if (!instanceId.isEmpty()) {
			builder.header("X-PrimeBackup-Instance", instanceId);
		}
	}

	private static int parseInt(String value, int fallback) {
		try {
			return Integer.parseInt(value);
		} catch (NumberFormatException ignored) {
			return fallback;
		}
	}

	private static String rootMessage(Throwable error) {
		Throwable current = error;
		while (current.getCause() != null) {
			current = current.getCause();
		}
		return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
	}
}


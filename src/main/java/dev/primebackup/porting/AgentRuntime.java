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
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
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
		ensureAgent();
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
		ensureAgent();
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

	private static synchronized void ensureAgent() {
		if (agentReady || agentStarting) {
			return;
		}
		agentStarting = true;
		Thread.ofPlatform().name("primebackup-agent-bootstrap").daemon(true).start(() -> {
			try {
				Path config = managerProperties();
				Properties properties = new Properties();
				try (InputStream input = Files.newInputStream(config)) {
					properties.load(input);
				}
				int port = Integer.parseInt(properties.getProperty("port", "25580"));
				if (healthy(port)) {
					agentReady = true;
					return;
				}
				markFabricBootstrap(config);
				Path jar = extractAgentJar();
				Path logs = config.getParent().resolve("logs");
				Files.createDirectories(logs);
				String javaExecutable = Path.of(System.getProperty("java.home"), "bin",
						System.getProperty("os.name").toLowerCase().contains("win") ? "javaw.exe" : "java").toString();
				ProcessBuilder builder = new ProcessBuilder(
						javaExecutable,
						"-Xms64M",
						"-Xmx384M",
						"-jar",
						jar.toString(),
						"--config",
						config.toString()
				);
				builder.directory(gameDirectory.toFile());
				builder.redirectOutput(ProcessBuilder.Redirect.appendTo(logs.resolve("manager.out.log").toFile()));
				builder.redirectError(ProcessBuilder.Redirect.appendTo(logs.resolve("manager.err.log").toFile()));
				builder.start();
				for (int i = 0; i < 60; i++) {
					if (healthy(port)) {
						agentReady = true;
						lastError = null;
						return;
					}
					Thread.sleep(500);
				}
				lastError = "PrimeBackup manager did not become ready";
			} catch (Exception e) {
				lastError = e.getMessage();
				PrimeBackupPorting.LOGGER.error("Failed to start PrimeBackup manager", e);
			} finally {
				agentStarting = false;
			}
		});
	}

	private static Path managerProperties() throws IOException {
		Path config = managerConfigPath;
		Files.createDirectories(config.getParent());
		Properties properties = new Properties();
		if (Files.isRegularFile(config)) {
			try (InputStream input = Files.newInputStream(config)) {
				properties.load(input);
			}
		}
		properties.setProperty("host", properties.getProperty("host", "127.0.0.1"));
		properties.setProperty("port", properties.getProperty("port", "25580"));
		properties.setProperty("token", properties.getProperty("token", randomToken()));
		properties.setProperty("bridgePort", properties.getProperty("bridgePort", "25581"));
		properties.setProperty("bridgeToken", properties.getProperty("bridgeToken", randomToken()));
		properties.setProperty("mode", properties.getProperty("mode", "MANAGED"));
		properties.setProperty(
				"runtimeBackend",
				properties.getProperty("runtimeBackend", "BUNDLED_CPYTHON")
		);
		properties.setProperty("pythonCommand",
				properties.getProperty("pythonCommand", System.getProperty("os.name").toLowerCase().contains("win") ? "py" : "python3"));
		properties.setProperty("workspaceDirectory",
				properties.getProperty("workspaceDirectory", config.getParent().resolve("workspace").toString()));
		properties.setProperty("serverDirectory",
				properties.getProperty("serverDirectory", gameDirectory.toString()));
		properties.setProperty("minecraftVersion", properties.getProperty("minecraftVersion", "26.3"));
		properties.setProperty("memoryMb", properties.getProperty("memoryMb", "2048"));
		properties.setProperty("eulaAccepted", properties.getProperty("eulaAccepted", "false"));
		properties.setProperty("autoStartServer", properties.getProperty("autoStartServer", "false"));
		properties.setProperty("trustedNetworkAdmin", properties.getProperty("trustedNetworkAdmin", "true"));
		Path temp = config.resolveSibling(config.getFileName() + ".tmp");
		try (var output = Files.newOutputStream(temp)) {
			properties.store(output, "PrimeBackup Porting manager");
		}
		Files.move(temp, config, StandardCopyOption.REPLACE_EXISTING);
		return config;
	}

	private static Path extractAgentJar() throws IOException {
		Path destination = managerConfigPath.getParent().resolve("primebackup-agent.jar");
		try (InputStream input = AgentRuntime.class.getResourceAsStream("/primebackup/primebackup-agent.jar")) {
			if (input == null) {
				throw new IOException("Embedded PrimeBackup manager JAR is missing");
			}
			Files.createDirectories(destination.getParent());
			Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING);
		}
		return destination;
	}

	private static void markFabricBootstrap(Path config) throws IOException {
		Properties properties = new Properties();
		try (InputStream input = Files.newInputStream(config)) {
			properties.load(input);
		}
		if ("ATTACHED".equalsIgnoreCase(properties.getProperty("mode", "MANAGED"))) {
			return;
		}
		properties.setProperty("bootstrapMode", "ATTACHED_FROM_FABRIC");
		Path temp = config.resolveSibling(config.getFileName() + ".tmp");
		try (var output = Files.newOutputStream(temp)) {
			properties.store(output, "PrimeBackup Porting manager");
		}
		Files.move(temp, config, StandardCopyOption.REPLACE_EXISTING);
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

	private static void runServerCommand(MinecraftServer server, String command) {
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
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create("http://127.0.0.1:" + port + path))
				.timeout(Duration.ofSeconds(10))
				.header("X-PrimeBackup-Token", token)
				.GET()
				.build();
		return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
				.exceptionally(error -> {
					lastError = rootMessage(error);
					return null;
				});
	}

	private static CompletableFuture<HttpResponse<String>> post(String path, String body) {
		Properties properties = readConfig();
		String port = properties.getProperty("port", "25580");
		String token = properties.getProperty("token", "");
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create("http://127.0.0.1:" + port + path))
				.timeout(Duration.ofSeconds(30))
				.header("X-PrimeBackup-Token", token)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
				.build();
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

	private static String randomToken() {
		byte[] bytes = new byte[24];
		new SecureRandom().nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}

	private static String rootMessage(Throwable error) {
		Throwable current = error;
		while (current.getCause() != null) {
			current = current.getCause();
		}
		return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
	}
}


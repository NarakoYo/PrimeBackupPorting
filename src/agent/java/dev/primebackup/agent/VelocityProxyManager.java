/*
 * PrimeBackup Porting - Optional Velocity proxy lifecycle, modern forwarding configuration, and safe downloader.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

final class VelocityProxyManager implements AutoCloseable {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final String VELOCITY_VERSIONS_URL = "https://fill.papermc.io/v3/projects/velocity/versions";
	private static final long MAX_VELOCITY_JAR_BYTES = 256L * 1024L * 1024L;
	private static final String USER_AGENT = "PrimeBackupPorting/" + ManagerMain.VERSION;

	private final Path initialRoot;
	private final Path controlRoot;
	private final Path proxyRoot;
	private final Path settingsFile;
	private final Path configFile;
	private final Path managedMarker;
	private final Path secretFile;
	private final Path userBackupFile;
	private final Path downloadMetadataFile;
	private final Path restartRestoreMarker;
	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.build();
	private final Object processLock = new Object();
	private Settings settings = new Settings();
	private volatile Process process;
	private volatile long startedAt;
	private int suggestedPortCache;
	private long suggestedPortCachedAt;

	VelocityProxyManager(Path initialRoot, Path controlRoot) throws IOException {
		this.initialRoot = initialRoot.toAbsolutePath().normalize();
		this.controlRoot = controlRoot.toAbsolutePath().normalize();
		ensureInsideRoot(this.controlRoot);
		this.proxyRoot = this.controlRoot.resolve("velocity").normalize();
		ensureInsideRoot(this.proxyRoot);
		this.settingsFile = this.proxyRoot.resolve("settings.json");
		this.configFile = this.proxyRoot.resolve("velocity.toml");
		this.managedMarker = this.proxyRoot.resolve(".primebackup-managed");
		this.secretFile = this.proxyRoot.resolve("forwarding.secret");
		this.userBackupFile = this.proxyRoot.resolve("velocity.user.toml.bak");
		this.downloadMetadataFile = this.proxyRoot.resolve("download.json");
		this.restartRestoreMarker = this.proxyRoot.resolve(".restore-on-start");
		Files.createDirectories(this.proxyRoot);
		loadSettings();
	}

	boolean isEnabled() {
		synchronized (this) {
			return settings.enabled;
		}
	}

	boolean isAutoStart() {
		synchronized (this) {
			return settings.enabled && settings.autoStart;
		}
	}

	boolean isRunning() {
		Process current = process;
		return current != null && current.isAlive();
	}

	void markRestartRestore() throws IOException {
		Files.createDirectories(proxyRoot);
		Files.writeString(restartRestoreMarker, "1\n", StandardCharsets.US_ASCII);
	}

	void clearRestartRestore() {
		try {
			Files.deleteIfExists(restartRestoreMarker);
		} catch (IOException ignored) {
		}
	}

	boolean consumeRestartRestore() {
		boolean marked = Files.isRegularFile(restartRestoreMarker);
		clearRestartRestore();
		return marked && isEnabled();
	}

	int port() {
		synchronized (this) {
			return settings.port;
		}
	}

	String bindHost() {
		synchronized (this) {
			return settings.bindHost;
		}
	}

	Path proxyRoot() {
		return proxyRoot;
	}

	Path configFile() {
		return configFile;
	}

	synchronized String forwardingSecret() throws IOException {
		if (Files.isRegularFile(secretFile)) {
			String existing = Files.readString(secretFile, StandardCharsets.UTF_8).trim();
			if (!existing.isBlank()) return existing;
		}
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		writeSecret(secret);
		return secret;
	}

	synchronized Map<String, Object> status(List<Backend> backends, Set<Integer> reservedPorts) {
		Map<String, Object> output = new LinkedHashMap<>();
		boolean running = isRunning();
		Path jar = resolveJar();
		boolean jarPresent = jar != null && isUsableJar(jar);
		boolean secretConfigured = isNonEmptyFile(secretFile);
		output.put("available", true);
		output.put("enabled", settings.enabled);
		output.put("autoStart", settings.autoStart);
		output.put("running", running);
		output.put("starting", false);
		output.put("bindHost", settings.bindHost);
		output.put("port", settings.port);
		output.put("memoryMb", settings.memoryMb);
		output.put("motd", settings.motd);
		output.put("onlineMode", settings.onlineMode);
		output.put("jarPresent", jarPresent);
		output.put("jarFile", jar == null ? "" : relative(initialRoot, jar));
		output.put("jarVersion", readDownloadedVersion());
		output.put("secretConfigured", secretConfigured);
		output.put("managedConfig", Files.isRegularFile(managedMarker));
		output.put("configFile", relative(initialRoot, configFile));
		output.put("secretFile", relative(initialRoot, secretFile));
		output.put("logFile", relative(initialRoot, controlRoot.resolve("logs").resolve("velocity.log")));
		output.put("backendCount", backends.size());
		output.put("missingBackendMods", backends.stream()
				.filter(backend -> !backend.hasFabricProxyMod())
				.map(Backend::id)
				.toList());
		output.put("exposedBackends", backends.stream()
				.filter(Backend::backendExposed)
				.map(Backend::id)
				.toList());
		output.put("portConflict", settings.enabled && portConflicts(backends, reservedPorts, settings.port));
		output.put("suggestedPort", suggestFreePort(backends, reservedPorts, settings.bindHost));
		output.put("warnings", buildWarnings(backends, reservedPorts, jarPresent));
		output.put("backends", backends.stream().map(Backend::toMap).toList());
		if (running) {
			output.put("startedAt", startedAt);
			output.put("pid", process == null ? null : process.pid());
		}
		return output;
	}

	synchronized Map<String, Object> configure(
			Map<String, Object> body,
			List<Backend> backends,
			Set<Integer> reservedPorts
	) throws IOException {
		Settings next = copySettings(settings);
		if (body.containsKey("enabled")) {
			next.enabled = boolValue(body.get("enabled"), next.enabled);
		}
		if (body.containsKey("autoStart")) {
			next.autoStart = boolValue(body.get("autoStart"), next.autoStart);
		}
		if (body.containsKey("onlineMode")) {
			next.onlineMode = boolValue(body.get("onlineMode"), next.onlineMode);
		}
		if (body.containsKey("bindHost")) {
			String host = stringValue(body.get("bindHost")).trim();
			if (host.isEmpty() || host.length() > 255 || !host.matches("[A-Za-z0-9._:%\\-\\[\\]]+")) {
				throw new IllegalArgumentException("Velocity 监听地址格式无效");
			}
			next.bindHost = host;
		}
		if (body.containsKey("port")) {
			next.port = strictInteger(body.get("port"), "Velocity 入口端口", 1, 65535);
		}
		if (body.containsKey("memoryMb")) {
			next.memoryMb = strictInteger(body.get("memoryMb"), "Velocity 内存上限", 256, 8192);
		}
		if (body.containsKey("motd")) {
			String motd = stringValue(body.get("motd")).trim();
			if (motd.length() > 128 || motd.contains("\r") || motd.contains("\n")) {
				throw new IllegalArgumentException("Velocity MOTD 不能超过 128 个字符且不能换行");
			}
			next.motd = motd.isEmpty() ? "PrimeBackup Multi-Server" : motd;
		}
		if (body.containsKey("jarFile")) {
			next.jarFile = normalizeJarName(stringValue(body.get("jarFile")));
		}

		boolean running = isRunning();
		boolean beforeEnabled = settings.enabled;
		boolean beforeAutoStart = settings.autoStart;
		if (next.enabled) {
			validateProxyPort(next, backends, reservedPorts, running && next.port == settings.port);
			if (!next.onlineMode) {
				// Warn in status; allow advanced users to choose an explicit offline network.
			}
		}
		boolean restartRequired = running
				&& (next.port != settings.port
				|| !next.bindHost.equals(settings.bindHost)
				|| next.memoryMb != settings.memoryMb
				|| next.onlineMode != settings.onlineMode
				|| !next.motd.equals(settings.motd));
		settings = next;
		saveSettings();
		syncConfig(backends);

		Map<String, Object> output = status(backends, reservedPorts);
		output.put("saved", true);
		output.put("restartRequired", restartRequired);
		output.put("message", restartRequired
				? "Velocity 设置已保存；正在运行的代理需要重启后生效"
				: next.enabled
					? "Velocity 设置已保存"
					: "Velocity 代理模式已关闭，直连 Transfer 模式继续可用");
		if (beforeEnabled != next.enabled || beforeAutoStart != next.autoStart) {
			output.put("modeChanged", true);
		}
		return output;
	}

	synchronized void syncConfig(List<Backend> backends) throws IOException {
		ensureProxyDirectories();
		Files.writeString(managedMarker, "managed by PrimeBackup Porting\n", StandardCharsets.UTF_8);
		if (Files.isRegularFile(configFile) && !isManagedConfig()) {
			if (!Files.exists(userBackupFile)) {
				Files.copy(configFile, userBackupFile, StandardCopyOption.COPY_ATTRIBUTES);
			}
		}
		forwardingSecret();
		String next = renderConfig(backends);
		String current = Files.isRegularFile(configFile)
				? Files.readString(configFile, StandardCharsets.UTF_8)
				: "";
		if (next.equals(current)) return;
		Path temp = configFile.resolveSibling("velocity.toml.tmp");
		Files.writeString(temp, next, StandardCharsets.UTF_8);
		Files.move(temp, configFile, StandardCopyOption.REPLACE_EXISTING);
		if (!Files.exists(proxyRoot.resolve(".primebackup-claimed"))) {
			Files.writeString(proxyRoot.resolve(".primebackup-claimed"), "1\n", StandardCharsets.UTF_8);
		}
	}

	String renderConfig(List<Backend> backends) {
		StringBuilder toml = new StringBuilder();
		toml.append("# Managed by PrimeBackup Porting. Manual edits may be replaced when instances change.\n");
		toml.append("config-version = \"2.9\"\n");
		toml.append("bind = \"").append(tomlEscape(settings.bindHost)).append(":")
				.append(settings.port).append("\"\n");
		toml.append("motd = \"").append(tomlEscape(settings.motd)).append("\"\n");
		toml.append("show-max-players = 500\n");
		toml.append("online-mode = ").append(settings.onlineMode).append('\n');
		toml.append("force-key-authentication = true\n");
		toml.append("prevent-client-proxy-connections = false\n");
		toml.append("player-info-forwarding-mode = \"modern\"\n");
		toml.append("forwarding-secret-file = \"forwarding.secret\"\n");
		toml.append("announce-forge = false\n");
		toml.append("kick-existing-players = false\n");
		toml.append("sample-players-in-ping = false\n");
		toml.append("enable-player-address-logging = true\n\n");
		toml.append("[ping-passthrough]\n");
		toml.append("version = false\n");
		toml.append("players = false\n");
		toml.append("description = false\n");
		toml.append("favicon = false\n");
		toml.append("modinfo = false\n\n");
		toml.append("[servers]\n");
		for (Backend backend : backends) {
			toml.append(backend.id())
					.append(" = \"")
					.append(tomlEscape(backend.contactHost()))
					.append(":")
					.append(backend.port())
					.append("\"\n");
		}
		Backend primary = backends.stream()
				.filter(Backend::primary)
				.findFirst()
				.orElse(backends.isEmpty() ? null : backends.get(0));
		toml.append("try = [");
		if (primary != null) {
			toml.append('"').append(primary.id()).append('"');
		}
		toml.append("]\n\n");
		toml.append("[forced-hosts]\n\n");
		toml.append("[advanced]\n");
		toml.append("compression-threshold = 256\n");
		toml.append("compression-level = -1\n");
		toml.append("login-ratelimit = 3000\n");
		toml.append("connection-timeout = 5000\n");
		toml.append("read-timeout = 30000\n");
		toml.append("haproxy-protocol = false\n");
		toml.append("tcp-fast-open = false\n");
		toml.append("bungee-plugin-message-channel = true\n");
		toml.append("show-ping-requests = false\n");
		toml.append("failover-on-unexpected-server-disconnect = true\n");
		toml.append("announce-proxy-commands = true\n");
		toml.append("log-command-executions = false\n");
		toml.append("log-player-connections = true\n");
		toml.append("accepts-transfers = true\n");
		toml.append("enable-reuse-port = false\n\n");
		toml.append("[query]\n");
		toml.append("enabled = false\n");
		toml.append("port = 25565\n");
		toml.append("map = \"Velocity\"\n");
		toml.append("show-plugins = false\n");
		return toml.toString();
	}

	Map<String, Object> start(List<Backend> backends, Set<Integer> reservedPorts)
			throws IOException {
		synchronized (processLock) {
			if (!isEnabled()) {
				throw new IllegalStateException("Velocity 代理模式尚未启用，请先在设置中启用并保存");
			}
			if (isRunning()) {
				Map<String, Object> output = status(backends, reservedPorts);
				output.put("accepted", true);
				output.put("alreadyRunning", true);
				output.put("message", "Velocity 已在运行");
				return output;
			}
			if (backends.isEmpty()) {
				throw new IllegalStateException("没有可用的 Minecraft 实例，无法启动 Velocity");
			}
			Path jar = resolveJar();
			if (jar == null || !isUsableJar(jar)) {
				throw new IllegalStateException("尚未安装 Velocity 启动 JAR，请点击“下载 Velocity”或手动放入代理目录");
			}
			validateProxyPort(settings, backends, reservedPorts, false);
			if (!PortRegistry.canBind(settings.port, settings.bindHost)) {
				throw new IllegalStateException(
						"Velocity 入口端口 " + settings.port + " 已被其他程序占用，请修改入口端口或释放占用；配置未被自动修改"
				);
			}
			syncConfig(backends);
			Path logs = controlRoot.resolve("logs");
			Files.createDirectories(logs);
			Path logFile = logs.resolve("velocity.log");
			List<String> command = new ArrayList<>();
			command.add(javaExecutable());
			command.add("-Xms64M");
			command.add("-Xmx" + settings.memoryMb + "M");
			command.add("-XX:+UseG1GC");
			command.add("-Dfile.encoding=UTF-8");
			command.add("-jar");
			command.add(jar.getFileName().toString());
			ProcessBuilder builder = new ProcessBuilder(command);
			builder.directory(proxyRoot.toFile());
			builder.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
			builder.redirectError(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
			Process started = builder.start();
			this.process = started;
			this.startedAt = System.currentTimeMillis();
			try {
				Thread.sleep(450);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			if (!started.isAlive()) {
				this.process = null;
				throw new IllegalStateException(
						"Velocity 启动后立即退出，请查看控制台日志"
								+ tailLogLine(logFile)
				);
			}
			Map<String, Object> output = status(backends, reservedPorts);
			output.put("accepted", true);
			output.put("message", "Velocity 代理已启动，入口端口 " + settings.port);
			return output;
		}
	}

	Map<String, Object> stop(List<Backend> backends, Set<Integer> reservedPorts) {
		synchronized (processLock) {
			Process current = this.process;
			if (current == null || !current.isAlive()) {
				this.process = null;
				Map<String, Object> output = status(backends, reservedPorts);
				output.put("accepted", true);
				output.put("alreadyStopped", true);
				output.put("message", "Velocity 未在运行");
				return output;
			}
			try {
				OutputStream stdin = current.getOutputStream();
				stdin.write("shutdown\n".getBytes(StandardCharsets.UTF_8));
				stdin.flush();
			} catch (IOException ignored) {
				// Forceful fallback below.
			}
			try {
				if (!current.waitFor(20, TimeUnit.SECONDS)) {
					current.destroy();
					if (!current.waitFor(5, TimeUnit.SECONDS)) {
						current.destroyForcibly();
						current.waitFor(5, TimeUnit.SECONDS);
					}
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				current.destroyForcibly();
			}
			this.process = null;
			Map<String, Object> output = status(backends, reservedPorts);
			output.put("accepted", true);
			output.put("message", "Velocity 代理已停止");
			return output;
		}
	}

	Map<String, Object> restart(List<Backend> backends, Set<Integer> reservedPorts)
			throws IOException {
		stop(backends, reservedPorts);
		return start(backends, reservedPorts);
	}

	boolean switchPlayer(String player, String backendId, List<Backend> backends) throws IOException {
		if (!isEnabled()) return false;
		if (!isRunning()) {
			throw new IllegalStateException("Velocity 代理正在启用但尚未运行，请先启动代理");
		}
		if (player == null || !player.matches("[A-Za-z0-9_]{1,16}")) {
			throw new IllegalArgumentException("Velocity 切服需要有效的玩家昵称");
		}
		boolean exists = backends.stream().anyMatch(backend -> backend.id().equals(backendId));
		if (!exists) {
			throw new IllegalArgumentException("Velocity 未配置目标实例：" + backendId);
		}
		Process current = process;
		if (current == null || !current.isAlive()) {
			throw new IllegalStateException("Velocity 进程已退出");
		}
		synchronized (processLock) {
			OutputStream stdin = current.getOutputStream();
			stdin.write(("send " + player + " " + backendId + "\n").getBytes(StandardCharsets.UTF_8));
			stdin.flush();
		}
		return true;
	}

	synchronized Map<String, Object> installLatest(List<Backend> backends, Set<Integer> reservedPorts)
			throws IOException, InterruptedException {
		if (isRunning()) {
			throw new IllegalStateException("请先停止 Velocity 代理，再下载或替换启动 JAR");
		}
		JsonObject versions = getJson(VELOCITY_VERSIONS_URL);
		JsonArray entries = versions.getAsJsonArray("versions");
		String selectedVersion = "";
		int selectedBuild = 0;
		for (JsonElement element : entries) {
			if (!element.isJsonObject()) continue;
			JsonObject entry = element.getAsJsonObject();
			JsonObject version = entry.getAsJsonObject("version");
			if (version == null) continue;
			String id = jsonString(version.get("id"));
			if (id.isBlank() || id.toUpperCase(Locale.ROOT).contains("SNAPSHOT")) continue;
			JsonObject support = version.has("support") && version.get("support").isJsonObject()
					? version.getAsJsonObject("support")
					: null;
			String status = support == null ? "" : jsonString(support.get("status"));
			if (!status.isBlank() && !status.equalsIgnoreCase("SUPPORTED")) continue;
			JsonArray builds = entry.has("builds") && entry.get("builds").isJsonArray()
					? entry.getAsJsonArray("builds")
					: null;
			if (builds == null || builds.isEmpty()) continue;
			selectedVersion = id;
			int maxBuild = 0;
			for (JsonElement build : builds) {
				if (build.isJsonPrimitive()) {
					try {
						maxBuild = Math.max(maxBuild, Integer.parseInt(build.getAsString()));
					} catch (NumberFormatException ignored) {
					}
				}
			}
			if (maxBuild > 0) {
				selectedBuild = maxBuild;
				break;
			}
		}
		if (selectedVersion.isBlank() || selectedBuild <= 0) {
			throw new IOException("PaperMC 下载 API 未返回可用的稳定 Velocity 版本");
		}
		String buildUrl = VELOCITY_VERSIONS_URL + "/" + selectedVersion + "/builds/" + selectedBuild;
		JsonObject build = getJson(buildUrl);
		JsonObject downloads = build.getAsJsonObject("downloads");
		JsonObject server = downloads == null ? null : downloads.getAsJsonObject("server:default");
		if (server == null) {
			throw new IOException("PaperMC 下载 API 未返回 server:default 下载项");
		}
		String downloadUrl = jsonString(server.get("url"));
		String filename = jsonString(server.get("name"));
		String expectedSha256 = "";
		if (server.has("checksums") && server.get("checksums").isJsonObject()) {
			expectedSha256 = jsonString(server.getAsJsonObject("checksums").get("sha256"));
		}
		long expectedSize = longValue(server.get("size"), 0);
		validateDownloadUrl(downloadUrl, Set.of("fill-data.papermc.io", "fill.papermc.io"));
		if (!filename.matches("[A-Za-z0-9._-]+\\.jar")) {
			filename = "velocity-" + selectedVersion + "-" + selectedBuild + ".jar";
		}
		if (expectedSha256.isBlank() || expectedSize <= 0 || expectedSize > MAX_VELOCITY_JAR_BYTES) {
			throw new IOException("Velocity 下载校验信息无效或文件大小超出限制");
		}
		Path target = proxyRoot.resolve(settings.jarFile);
		Files.createDirectories(target.getParent());
		Path temp = target.resolveSibling(target.getFileName() + ".download");
		downloadVerified(downloadUrl, temp, expectedSha256, expectedSize);
		if (Files.isRegularFile(target) && Files.size(target) > 1024) {
			Files.copy(
					target,
					proxyRoot.resolve("velocity.previous.jar"),
					StandardCopyOption.REPLACE_EXISTING,
					StandardCopyOption.COPY_ATTRIBUTES
			);
		}
		Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
		Map<String, Object> metadata = new LinkedHashMap<>();
		metadata.put("version", selectedVersion);
		metadata.put("build", selectedBuild);
		metadata.put("file", filename);
		metadata.put("sha256", expectedSha256);
		metadata.put("downloadedAt", Instant.now().toString());
		Files.writeString(downloadMetadataFile, GSON.toJson(metadata), StandardCharsets.UTF_8);

		Map<String, Object> output = status(backends, reservedPorts);
		output.put("accepted", true);
		output.put("downloaded", true);
		output.put("version", selectedVersion);
		output.put("build", selectedBuild);
		output.put("message", "Velocity " + selectedVersion + " (build " + selectedBuild
				+ ") 已下载并校验 SHA-256");
		return output;
	}

	@Override
	public void close() {
		synchronized (processLock) {
			Process current = process;
			if (current != null && current.isAlive()) {
				try {
					OutputStream stdin = current.getOutputStream();
					stdin.write("shutdown\n".getBytes(StandardCharsets.UTF_8));
					stdin.flush();
				} catch (IOException ignored) {
				}
				try {
					if (!current.waitFor(12, TimeUnit.SECONDS)) {
						current.destroy();
					}
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					current.destroyForcibly();
				}
			}
			process = null;
		}
	}

	private List<String> buildWarnings(
			List<Backend> backends,
			Set<Integer> reservedPorts,
			boolean jarPresent
	) {
		List<String> warnings = new ArrayList<>();
		if (!settings.enabled) return warnings;
		if (!jarPresent) warnings.add("尚未安装 Velocity 启动 JAR");
		if (backends.isEmpty()) warnings.add("没有已启用的 Minecraft 实例");
		if (portConflicts(backends, reservedPorts, settings.port)) {
			warnings.add("入口端口 " + settings.port + " 与现有实例或控制中心端口冲突，必须修改后才能启动");
		}
		if (isLoopbackHost(settings.bindHost)) {
			warnings.add("当前代理只监听本机；外部玩家需要监听 0.0.0.0 或具体网卡地址");
		}
		if (!settings.onlineMode) {
			warnings.add("Velocity 正版验证已关闭，请在可信离线环境使用");
		}
		List<String> missing = backends.stream()
				.filter(backend -> !backend.hasFabricProxyMod())
				.map(Backend::id)
				.toList();
		if (!missing.isEmpty()) {
			warnings.add("以下实例缺少 FabricProxy-Lite：" + String.join("、", missing));
		}
		List<String> exposed = backends.stream()
				.filter(Backend::backendExposed)
				.map(Backend::id)
				.toList();
		if (!exposed.isEmpty()) {
			warnings.add("以下后端可能被绕过代理直接连接：" + String.join("、", exposed));
		}
		return warnings;
	}

	private boolean portConflicts(List<Backend> backends, Set<Integer> reservedPorts, int port) {
		if (backends.stream().anyMatch(backend -> backend.port() == port)) return true;
		return reservedPorts != null && reservedPorts.contains(port);
	}

	private void validateProxyPort(
			Settings candidate,
			List<Backend> backends,
			Set<Integer> reservedPorts,
			boolean allowRunningPort
	) {
		for (Backend backend : backends) {
			if (backend.port() == candidate.port) {
				throw new IllegalArgumentException(
						"Velocity 入口端口 " + candidate.port + " 与实例 " + backend.id()
								+ " 的 Minecraft 端口相同；请先修改其中一个端口"
				);
			}
		}
		if (reservedPorts != null && reservedPorts.contains(candidate.port)) {
			throw new IllegalArgumentException(
					"Velocity 入口端口 " + candidate.port + " 已被控制中心或其他实例占用，请选择空闲端口"
			);
		}
		if (!allowRunningPort && !PortRegistry.canBind(candidate.port, candidate.bindHost)) {
			throw new IllegalArgumentException(
					"Velocity 入口端口 " + candidate.port + " 当前已被其他程序占用，请选择空闲端口"
			);
		}
	}

	private int suggestFreePort(List<Backend> backends, Set<Integer> reservedPorts, String bindHost) {
		long now = System.currentTimeMillis();
		if (suggestedPortCache > 0 && now - suggestedPortCachedAt < 8000L) {
			return suggestedPortCache;
		}
		for (int candidate = 25565; candidate <= 65000; candidate++) {
			int probe = candidate;
			if (backends.stream().anyMatch(backend -> backend.port() == probe)) continue;
			if (reservedPorts != null && reservedPorts.contains(probe)) continue;
			if (!PortRegistry.canBind(probe, bindHost)) continue;
			suggestedPortCache = probe;
			suggestedPortCachedAt = now;
			return probe;
		}
		return 0;
	}

	private Path resolveJar() {
		synchronized (this) {
			Path configured = proxyRoot.resolve(settings.jarFile).normalize();
			if (!configured.startsWith(proxyRoot)) return null;
			if (Files.isRegularFile(configured)) return configured;
			if (!Files.isDirectory(proxyRoot)) return null;
			try (var stream = Files.list(proxyRoot)) {
				return stream
						.filter(Files::isRegularFile)
						.filter(path -> {
							String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
							return name.startsWith("velocity") && name.endsWith(".jar")
									&& !name.contains("sources") && !name.contains("javadoc");
						})
						.max(Comparator.comparingLong(path -> path.toFile().lastModified()))
						.orElse(null);
			} catch (IOException ignored) {
				return null;
			}
		}
	}

	private static boolean isUsableJar(Path path) {
		try {
			return Files.size(path) > 60_000L;
		} catch (IOException ignored) {
			return false;
		}
	}

	private static boolean isNonEmptyFile(Path path) {
		try {
			return Files.isRegularFile(path) && Files.size(path) > 0;
		} catch (IOException ignored) {
			return false;
		}
	}

	private void ensureProxyDirectories() throws IOException {
		Files.createDirectories(proxyRoot);
		Files.createDirectories(controlRoot.resolve("logs"));
	}

	private boolean isManagedConfig() {
		return Files.isRegularFile(proxyRoot.resolve(".primebackup-claimed"));
	}

	private void writeSecret(String secret) throws IOException {
		ensureProxyDirectories();
		Files.writeString(
				secretFile,
				secret,
				StandardCharsets.UTF_8,
				StandardOpenOption.CREATE,
				StandardOpenOption.TRUNCATE_EXISTING,
				StandardOpenOption.WRITE
		);
		try {
			Files.setPosixFilePermissions(secretFile, Set.of(
					PosixFilePermission.OWNER_READ,
					PosixFilePermission.OWNER_WRITE
			));
		} catch (UnsupportedOperationException | IOException ignored) {
			// Windows ACLs are managed by the parent server directory.
		}
	}

	private void loadSettings() throws IOException {
		if (!Files.isRegularFile(settingsFile)) {
			saveSettings();
			return;
		}
		try {
			Settings loaded = GSON.fromJson(
					Files.readString(settingsFile, StandardCharsets.UTF_8),
					Settings.class
			);
			if (loaded != null) settings = loaded;
		} catch (Exception e) {
			throw new IOException("无法读取 Velocity 设置：" + settingsFile, e);
		}
		settings.bindHost = defaultIfBlank(settings.bindHost, "0.0.0.0");
		settings.port = settings.port < 1 || settings.port > 65535 ? 25565 : settings.port;
		settings.memoryMb = settings.memoryMb < 256 || settings.memoryMb > 8192 ? 512 : settings.memoryMb;
		settings.motd = settings.motd == null || settings.motd.isBlank()
				? "PrimeBackup Multi-Server"
				: settings.motd.trim();
		settings.jarFile = normalizeJarName(settings.jarFile);
		saveSettings();
	}

	private void saveSettings() throws IOException {
		ensureProxyDirectories();
		Path temp = settingsFile.resolveSibling("settings.json.tmp");
		Files.writeString(temp, GSON.toJson(settings), StandardCharsets.UTF_8);
		Files.move(temp, settingsFile, StandardCopyOption.REPLACE_EXISTING);
	}

	private static Settings copySettings(Settings source) {
		Settings copy = new Settings();
		copy.enabled = source.enabled;
		copy.autoStart = source.autoStart;
		copy.bindHost = source.bindHost;
		copy.port = source.port;
		copy.memoryMb = source.memoryMb;
		copy.motd = source.motd;
		copy.onlineMode = source.onlineMode;
		copy.jarFile = source.jarFile;
		return copy;
	}

	private String readDownloadedVersion() {
		if (!Files.isRegularFile(downloadMetadataFile)) return "";
		try {
			JsonObject metadata = JsonParser.parseString(
					Files.readString(downloadMetadataFile, StandardCharsets.UTF_8)
			).getAsJsonObject();
			String version = jsonString(metadata.get("version"));
			String build = jsonString(metadata.get("build"));
			return version.isBlank() ? "" : version + (build.isBlank() ? "" : " (build " + build + ")");
		} catch (Exception ignored) {
			return "";
		}
	}

	private JsonObject getJson(String url) throws IOException, InterruptedException {
		URI uri = URI.create(url);
		if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
				|| !(uri.getHost().equals("fill.papermc.io") || uri.getHost().endsWith(".papermc.io"))) {
			throw new IOException("拒绝访问未授权的版本 API 地址");
		}
		HttpRequest request = HttpRequest.newBuilder(uri)
				.timeout(Duration.ofSeconds(25))
				.header("Accept", "application/json")
				.header("User-Agent", USER_AGENT)
				.GET()
				.build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (response.statusCode() < 200 || response.statusCode() >= 300) {
			throw new IOException("PaperMC API 返回 HTTP " + response.statusCode());
		}
		try {
			return JsonParser.parseString(response.body()).getAsJsonObject();
		} catch (Exception e) {
			throw new IOException("PaperMC API 返回了无效 JSON", e);
		}
	}

	private void downloadVerified(String url, Path target, String expectedSha256, long expectedSize)
			throws IOException, InterruptedException {
		URI uri = URI.create(url);
		validateDownloadUrl(url, Set.of("fill-data.papermc.io", "fill.papermc.io"));
		HttpRequest request = HttpRequest.newBuilder(uri)
				.timeout(Duration.ofMinutes(4))
				.header("User-Agent", USER_AGENT)
				.GET()
				.build();
		Files.createDirectories(target.getParent());
		MessageDigest digest;
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (Exception e) {
			throw new IOException("SHA-256 不可用", e);
		}
		HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
		if (response.statusCode() < 200 || response.statusCode() >= 300) {
			throw new IOException("Velocity 下载返回 HTTP " + response.statusCode());
		}
		long total = 0;
		try (InputStream input = response.body();
				OutputStream output = Files.newOutputStream(
						target,
						StandardOpenOption.CREATE,
						StandardOpenOption.TRUNCATE_EXISTING,
						StandardOpenOption.WRITE
				)) {
			byte[] buffer = new byte[64 * 1024];
			int read;
			while ((read = input.read(buffer)) >= 0) {
				if (read == 0) continue;
				total += read;
				if (total > MAX_VELOCITY_JAR_BYTES || (expectedSize > 0 && total > expectedSize)) {
					throw new IOException("Velocity 下载文件超出预期大小");
				}
				digest.update(buffer, 0, read);
				output.write(buffer, 0, read);
			}
		}
		if (expectedSize > 0 && total != expectedSize) {
			Files.deleteIfExists(target);
			throw new IOException("Velocity 下载文件大小不匹配");
		}
		String actual = HexFormat.of().formatHex(digest.digest());
		if (!actual.equalsIgnoreCase(expectedSha256)) {
			Files.deleteIfExists(target);
			throw new IOException("Velocity 下载文件 SHA-256 校验失败");
		}
	}

	private static void validateDownloadUrl(String url, Set<String> allowedHosts) throws IOException {
		URI uri;
		try {
			uri = URI.create(url);
		} catch (Exception e) {
			throw new IOException("下载地址无效");
		}
		if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
				|| !allowedHosts.contains(uri.getHost().toLowerCase(Locale.ROOT))) {
			throw new IOException("拒绝访问未授权的下载地址");
		}
	}

	private static String tailLogLine(Path logFile) {
		try {
			List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
			for (int i = lines.size() - 1; i >= Math.max(0, lines.size() - 8); i--) {
				String line = lines.get(i).trim();
				if (!line.isEmpty()) {
					if (line.length() > 240) line = line.substring(0, 240) + "...";
					return "：" + line;
				}
			}
		} catch (IOException ignored) {
		}
		return "";
	}

	private String normalizeJarName(String value) {
		String name = value == null || value.isBlank() ? "velocity.jar" : value.trim();
		if (name.contains("/") || name.contains("\\") || name.equals(".") || name.equals("..")
				|| !name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
			throw new IllegalArgumentException("Velocity JAR 名称必须是代理目录内的 .jar 文件名");
		}
		return name;
	}

	private void ensureInsideRoot(Path path) {
		Path normalized = path.toAbsolutePath().normalize();
		if (!normalized.startsWith(initialRoot)) {
			throw new IllegalArgumentException("Velocity 路径超出初始 Minecraft 服务端目录");
		}
	}

	private static String relative(Path root, Path path) {
		Path normalizedRoot = root.toAbsolutePath().normalize();
		Path normalizedPath = path.toAbsolutePath().normalize();
		if (!normalizedPath.startsWith(normalizedRoot)) return ".";
		String value = normalizedRoot.relativize(normalizedPath).toString().replace('\\', '/');
		return value.isBlank() ? "." : value;
	}

	private static String tomlEscape(String value) {
		return String.valueOf(value)
				.replace("\\", "\\\\")
				.replace("\"", "\\\"")
				.replace("\r", "")
				.replace("\n", "\\n");
	}

	private static boolean isLoopbackHost(String host) {
		String value = String.valueOf(host).toLowerCase(Locale.ROOT);
		return value.equals("localhost")
				|| value.equals("::1")
				|| value.equals("[::1]")
				|| value.startsWith("127.");
	}

	private static String javaExecutable() {
		Path bin = Path.of(System.getProperty("java.home"), "bin");
		return bin.resolve(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
				? "java.exe"
				: "java").toString();
	}

	private static String stringValue(Object value) {
		return value == null ? "" : String.valueOf(value);
	}

	private static String jsonString(JsonElement value) {
		if (value == null || value.isJsonNull()) return "";
		return value.isJsonPrimitive() ? value.getAsString() : value.toString();
	}

	private static boolean boolValue(Object value, boolean fallback) {
		if (value == null) return fallback;
		if (value instanceof Boolean bool) return bool;
		String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
		if (text.equals("true")) return true;
		if (text.equals("false")) return false;
		return fallback;
	}

	private static int strictInteger(Object value, String label, int min, int max) {
		int parsed;
		try {
			if (value instanceof Number number) parsed = number.intValue();
			else parsed = Integer.parseInt(String.valueOf(value).trim());
		} catch (Exception e) {
			throw new IllegalArgumentException(label + "必须为整数");
		}
		if (parsed < min || parsed > max) {
			throw new IllegalArgumentException(label + "必须在 " + min + "-" + max + " 之间");
		}
		return parsed;
	}

	private static long longValue(Object value, long fallback) {
		if (value instanceof JsonElement element && element.isJsonPrimitive()) {
			try {
				return element.getAsLong();
			} catch (Exception ignored) {
				return fallback;
			}
		}
		if (value instanceof Number number) return number.longValue();
		try {
			return Long.parseLong(String.valueOf(value).trim());
		} catch (Exception ignored) {
			return fallback;
		}
	}

	private static String defaultIfBlank(String value, String fallback) {
		return value == null || value.isBlank() ? fallback : value.trim();
	}

	record Backend(
			String id,
			String name,
			String contactHost,
			int port,
			boolean primary,
			boolean hasFabricProxyMod,
			String fabricProxyModName,
			boolean onlineMode,
			String serverIp
	) {
		boolean backendExposed() {
			String ip = serverIp == null ? "" : serverIp.trim();
			return ip.isEmpty() || ip.equals("0.0.0.0") || ip.equals("::");
		}

		Map<String, Object> toMap() {
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("id", id);
			item.put("name", name);
			item.put("contactHost", contactHost);
			item.put("port", port);
			item.put("primary", primary);
			item.put("hasFabricProxyMod", hasFabricProxyMod);
			item.put("fabricProxyModName", fabricProxyModName == null ? "" : fabricProxyModName);
			item.put("onlineMode", onlineMode);
			item.put("serverIp", serverIp == null ? "" : serverIp);
			item.put("backendExposed", backendExposed());
			return item;
		}
	}

	static final class Settings {
		boolean enabled;
		boolean autoStart;
		String bindHost = "0.0.0.0";
		int port = 25565;
		int memoryMb = 512;
		String motd = "PrimeBackup Multi-Server";
		boolean onlineMode = true;
		String jarFile = "velocity.jar";
	}
}

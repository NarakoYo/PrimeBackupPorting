/*
 * PrimeBackup Porting - Independent multi-instance control plane with isolated MCDR/PB child managers.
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
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.SecureRandom;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class ControlCenter implements AutoCloseable {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final Duration CHILD_REQUEST_TIMEOUT = Duration.ofSeconds(70);
	private static final int MANAGER_PORT_START = 30000;
	private static final int BRIDGE_PORT_START = 31000;
	private static final String FABRICPROXY_MODRINTH_URL =
			"https://api.modrinth.com/v2/project/fabricproxy-lite/version";
	private static final long MAX_PROXY_MOD_BYTES = 64L * 1024L * 1024L;
	private static final Set<String> ACCESS_SYNC_SECTIONS = Set.of(
			"whitelist", "operators", "bannedPlayers", "mcdrPermissions", "serverSwitches",
			"fabricMods", "mcdrPlugins"
	);
	private static final Set<String> ACCESS_SYNC_MODES = Set.of("add_missing", "replace");
	private static final Set<String> MCDR_PERMISSION_LEVELS = Set.of(
			"guest", "user", "helper", "admin", "owner"
	);
	private static final long ACCESS_PREVIEW_TTL_MS = 15L * 60L * 1000L;

	private final ManagerConfig rootConfig;
	private final Path initialRoot;
	private final Path controlRoot;
	private final Path registryFile;
	private final Path agentJar;
	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(2))
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
	private final HttpClient networkHttp = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(6))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.build();
	private final Map<String, InstanceRecord> records = new LinkedHashMap<>();
	private final Map<String, ChildProcess> children = new ConcurrentHashMap<>();
	private final Map<String, MigrationCandidate> pendingMigrations = new ConcurrentHashMap<>();
	private final Map<String, CachedFabricProxyRelease> fabricProxyCache = new ConcurrentHashMap<>();
	private final Map<String, AccessSyncPlan> pendingAccessSyncs = new ConcurrentHashMap<>();
	private final VelocityProxyManager velocity;
	private final AtomicBoolean closing = new AtomicBoolean();
	private String defaultInstanceId = "";

	ControlCenter(ManagerConfig rootConfig) throws IOException {
		this.rootConfig = rootConfig;
		Path launchRoot = Path.of("").toAbsolutePath().normalize();
		Path configuredServer = rootConfig.serverDirectory().toAbsolutePath().normalize();
		this.initialRoot = rootConfig.path().startsWith(launchRoot) ? launchRoot : configuredServer;
		if (!rootConfig.path().startsWith(initialRoot) || !configuredServer.startsWith(initialRoot)) {
			throw new IOException(
					"控制中心配置和实例路径必须位于初始 Minecraft 服务端目录内部："
							+ initialRoot
			);
		}
		if (!rootConfig.workspaceDirectory().toAbsolutePath().normalize().startsWith(initialRoot)) {
			throw new IOException(
					"主服工作区必须位于初始 Minecraft 服务端目录内部："
							+ rootConfig.workspaceDirectory()
			);
		}
		this.controlRoot = initialRoot.resolve("PrimeBackupControl").normalize();
		if (!controlRoot.startsWith(initialRoot)) {
			throw new IOException("Invalid control root");
		}
		this.registryFile = controlRoot.resolve("instances.json");
		this.agentJar = resolveAgentJar();
		this.velocity = new VelocityProxyManager(initialRoot, controlRoot);
		Files.createDirectories(controlRoot.resolve("instances"));
		Files.createDirectories(controlRoot.resolve("logs").resolve("instances"));
		loadRegistry();
		ensureDefaultInstance();
		ensureChildInstanceConfigs();
	}

	void start() {
		for (InstanceRecord record : records.values()) {
			if (!record.enabled) continue;
			Thread.ofVirtual().name("primebackup-control-launch-" + record.id).start(() -> {
				try {
					startChildManager(record);
					if (record.autoStart) {
						startInstanceServices(record);
					}
				} catch (Exception e) {
					appendControlError(record.id, e);
				}
			});
		}
		boolean restoreVelocity = velocity.consumeRestartRestore();
		if (velocity.isEnabled() && (velocity.isAutoStart() || restoreVelocity)) {
			Thread.ofVirtual().name("primebackup-control-velocity-autostart").start(() -> {
				try {
					Thread.sleep(1800);
					velocity.start(velocityBackends(), reservedNonProxyPorts());
				} catch (Exception e) {
					appendControlError("velocity", e);
				}
			});
		}
	}

	Map<String, Object> listInstances() {
		List<VelocityProxyManager.Backend> backends = velocityBackends();
		try {
			if (!velocity.isRunning()) {
				velocity.syncConfig(backends);
			}
		} catch (IOException e) {
			appendControlError("velocity", e);
		}
		List<Map<String, Object>> items = new ArrayList<>();
		for (InstanceRecord record : snapshotRecords()) {
			items.add(instanceSummary(record));
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("controlMode", true);
		output.put("defaultInstanceId", defaultInstanceId);
		output.put("rootPath", ".");
		output.put("velocity", velocity.status(backends, reservedNonProxyPorts()));
		output.put("instances", items);
		return output;
	}

	synchronized Map<String, Object> createInstance(Map<String, Object> body) throws IOException {
		String id = normalizeInstanceId(stringValue(body.get("id")));
		if (records.containsKey(id)) {
			throw new IllegalArgumentException("实例 ID 已存在：" + id);
		}
		String name = stringValue(body.get("name")).trim();
		if (name.isEmpty()) name = id;
		if (name.length() > 80) throw new IllegalArgumentException("实例名称不能超过 80 个字符");
		String role = normalizeRole(stringValue(body.get("role")));
		String description = stringValue(body.get("description")).trim();
		if (description.length() > 400) throw new IllegalArgumentException("实例说明不能超过 400 个字符");
		boolean autoStart = boolValue(body.get("autoStart"), false);
		boolean primary = false;

		Path instanceDir = controlRoot.resolve("instances").resolve(id).normalize();
		Path configFile = instanceDir.resolve("manager.properties");
		Path serverDir = instanceDir.resolve("server").normalize();
		Path workspaceDir = instanceDir.resolve("workspace").normalize();
		ensureInsideRoot(instanceDir);
		if (Files.isDirectory(instanceDir)) {
			try (var existing = Files.list(instanceDir)) {
				if (existing.findAny().isPresent()) {
					throw new IllegalArgumentException(
							"实例目录已存在且非空，控制中心不会覆盖旧包：" + relative(initialRoot, instanceDir)
					);
				}
			}
		}
		Files.createDirectories(serverDir.resolve("config").resolve("primebackup"));
		Files.createDirectories(workspaceDir);

		Set<Integer> usedPorts = usedPorts();
		int gamePort = choosePort(usedPorts, 25565);
		int managerPort = choosePort(usedPorts, MANAGER_PORT_START);
		int bridgePort = choosePort(usedPorts, BRIDGE_PORT_START);
		InstanceRecord record = new InstanceRecord();
		record.id = id;
		record.name = name;
		record.role = role;
		record.description = description;
		record.primary = primary;
		record.enabled = true;
		record.autoStart = autoStart;
		record.gamePort = gamePort;
		record.configPath = relative(initialRoot, configFile);
		record.serverDirectory = relative(initialRoot, serverDir);
		record.workspaceDirectory = relative(initialRoot, workspaceDir);
		record.managerPort = managerPort;
		record.bridgePort = bridgePort;
		record.token = randomToken();
		record.bridgeToken = randomToken();
		writeChildConfig(record);
		writeChildRuntimeDescriptor(record);
		writeInitialServerProperties(record);
		records.put(id, record);
		if (primary) {
			for (InstanceRecord other : records.values()) {
				if (!other.id.equals(id)) other.primary = false;
			}
			defaultInstanceId = id;
		}
		saveRegistry();
		syncVelocityConfig();
		if (Files.size(agentJar) > 1024) {
			Thread.ofVirtual().name("primebackup-control-new-" + id).start(() -> {
				try {
					startChildManager(record);
				} catch (Exception e) {
					appendControlError(id, e);
				}
			});
		}
		return instanceSummary(record);
	}

	Map<String, Object> scanMigration(Map<String, Object> body) throws IOException {
		String id = normalizeInstanceId(stringValue(body.get("id")));
		synchronized (this) {
			if (records.containsKey(id)) {
				throw new IllegalArgumentException("实例 ID 已存在：" + id);
			}
		}
		String rawSource = stringValue(body.get("sourceDirectory")).trim();
		if (rawSource.isBlank()) {
			throw new IllegalArgumentException("请填写平行服务器目录");
		}
		Path source = Path.of(rawSource).toAbsolutePath().normalize();
		if (!Files.isDirectory(source)) {
			throw new IllegalArgumentException("平行服务器目录不存在");
		}
		if (source.startsWith(controlRoot)) {
			throw new IllegalArgumentException("源目录已位于控制中心内部，不需要执行平行迁移");
		}
		Path serverDir;
		boolean mcdrRoot;
		if (Files.isRegularFile(source.resolve("server.properties"))) {
			serverDir = source;
			mcdrRoot = false;
		} else if (Files.isRegularFile(source.resolve("server").resolve("server.properties"))) {
			serverDir = source.resolve("server");
			mcdrRoot = true;
		} else {
			throw new IllegalArgumentException("在源目录中未找到 server.properties，无法确认 Minecraft 服务端目录");
		}
		Path serverJar = ManagerConfig.discoverServerJar(serverDir);
		Path fabricMod = findFabricMod(serverDir);
		int gamePort = serverPropertyInt(serverDir, "server-port", 25565);
		String serverIp = property(serverDir.resolve("server.properties"), "server-ip", "");
		boolean running = isPortListening(gamePort, serverIp);
		boolean portConflict = false;
		for (InstanceRecord record : snapshotRecords()) {
			if (effectiveGamePort(record) == gamePort) {
				portConflict = true;
				break;
			}
		}
		long now = System.currentTimeMillis();
		pendingMigrations.entrySet().removeIf(entry -> now - entry.getValue().scannedAt > 30L * 60L * 1000L);
		String scanId = UUID.randomUUID().toString();
		String sourceLabel = source.getFileName() == null ? "external-server" : source.getFileName().toString();
		String name = stringValue(body.get("name")).trim();
		if (name.isBlank()) name = sourceLabel;
		String role = normalizeRole(stringValue(body.get("role")));
		String description = stringValue(body.get("description")).trim();
		MigrationCandidate candidate = new MigrationCandidate();
		candidate.scanId = scanId;
		candidate.instanceId = id;
		candidate.name = name;
		candidate.role = role;
		candidate.description = description;
		candidate.sourceRoot = source;
		candidate.serverDirectory = serverDir;
		candidate.sourceLabel = sourceLabel;
		candidate.mcdrRoot = mcdrRoot;
		candidate.gamePort = gamePort;
		candidate.serverIp = serverIp;
		candidate.runningAtScan = running;
		candidate.portConflict = portConflict;
		candidate.hasServerJar = serverJar != null;
		candidate.serverJarName = serverJar == null ? null : serverJar.getFileName().toString();
		candidate.hasFabricMod = fabricMod != null;
		candidate.fabricModName = fabricMod == null ? null : fabricMod.getFileName().toString();
		candidate.scannedAt = now;
		pendingMigrations.put(scanId, candidate);

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("migrationId", scanId);
		output.put("instanceId", id);
		output.put("name", name);
		output.put("role", role);
		output.put("sourceLabel", sourceLabel);
		output.put("mcdrRootDetected", mcdrRoot);
		output.put("hasServerJar", serverJar != null);
		output.put("serverJarName", candidate.serverJarName);
		output.put("hasFabricMod", fabricMod != null);
		output.put("fabricModName", candidate.fabricModName);
		output.put("gamePort", gamePort);
		output.put("running", running);
		output.put("portConflict", portConflict);
		output.put("canImport", !running);
		output.put("message", running
				? "检测到源服务器端口仍在监听。请先在外部服务器执行 save-all flush 并完全停止，再重新预检。"
				: portConflict
					? "源服务器已停止，但端口与现有实例冲突。导入后需先修改副本端口再启动。"
					: "预检通过，可以导入。源目录不会被修改。");
		return output;
	}

	Map<String, Object> importMigration(Map<String, Object> body) throws IOException {
		String migrationId = stringValue(body.get("migrationId")).trim();
		MigrationCandidate candidate = pendingMigrations.get(migrationId);
		if (candidate == null) {
			throw new IllegalArgumentException("迁移预检已过期，请重新预检");
		}
		if (isPortListening(candidate.gamePort, candidate.serverIp)) {
			throw new IllegalStateException("源服务器仍在运行，控制中心不会复制正在写入的世界；请先完成停服");
		}
		synchronized (this) {
			if (records.containsKey(candidate.instanceId)) {
				throw new IllegalArgumentException("实例 ID 已存在：" + candidate.instanceId);
			}
			Path instanceDir = controlRoot.resolve("instances").resolve(candidate.instanceId).normalize();
			ensureInsideRoot(instanceDir);
			if (Files.isDirectory(instanceDir)) {
				try (var existing = Files.list(instanceDir)) {
					if (existing.findAny().isPresent()) {
						throw new IllegalArgumentException(
								"目标实例目录已存在且非空，控制中心不会覆盖：" + relative(initialRoot, instanceDir)
						);
					}
				}
			}
			Path serverDir = instanceDir.resolve("server").normalize();
			Path workspaceDir = instanceDir.resolve("workspace").normalize();
			Path migrationDir = instanceDir.resolve("migration").normalize();
			Files.createDirectories(workspaceDir);
			Files.createDirectories(migrationDir);
			CopyStats stats;
			try {
				stats = copyMigrationServer(candidate.serverDirectory, serverDir, migrationDir);
			} catch (IOException e) {
				deleteTree(instanceDir);
				throw e;
			}

			Set<Integer> usedPorts = usedPorts();
			InstanceRecord record = new InstanceRecord();
			record.id = candidate.instanceId;
			record.name = candidate.name;
			record.role = candidate.role;
			record.description = candidate.description;
			record.primary = false;
			record.enabled = true;
			record.autoStart = false;
			record.gamePort = serverPropertyInt(serverDir, "server-port", candidate.gamePort);
			record.configPath = relative(initialRoot, instanceDir.resolve("manager.properties"));
			record.serverDirectory = relative(initialRoot, serverDir);
			record.workspaceDirectory = relative(initialRoot, workspaceDir);
			record.managerPort = choosePort(usedPorts, MANAGER_PORT_START);
			record.bridgePort = choosePort(usedPorts, BRIDGE_PORT_START);
			record.token = randomToken();
			record.bridgeToken = randomToken();
			writeChildConfig(record);
			writeChildRuntimeDescriptor(record);
			records.put(record.id, record);
			saveRegistry();
			pendingMigrations.remove(migrationId);
			syncVelocityConfig();

			Map<String, Object> manifest = new LinkedHashMap<>();
			manifest.put("schemaVersion", 1);
			manifest.put("instanceId", record.id);
			manifest.put("sourceLabel", candidate.sourceLabel);
			manifest.put("migratedAt", java.time.Instant.now().toString());
			manifest.put("mcdrRootDetected", candidate.mcdrRoot);
			manifest.put("copiedFiles", stats.copied);
			manifest.put("skippedFiles", stats.skipped);
			manifest.put("excluded", stats.excluded);
			manifest.put("sourceModified", false);
			manifest.put("notes", List.of(
					"world、mods、server.properties、config 和 pb_files 已从源服务端目录复制",
					"旧 manager.properties 仅保存在 migration/original-manager.properties",
					"源目录及其中的 MCDR 配置与第三方插件未被修改"
			));
			Files.writeString(
					migrationDir.resolve("migration.json"),
					GSON.toJson(manifest),
					StandardCharsets.UTF_8
			);
			if (Files.size(agentJar) > 1024) {
				Thread.ofVirtual().name("primebackup-control-migrated-" + record.id).start(() -> {
					try {
						startChildManager(record);
					} catch (Exception e) {
						appendControlError(record.id, e);
					}
				});
			}
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("accepted", true);
			output.put("instance", instanceSummary(record));
			output.put("copiedFiles", stats.copied);
			output.put("skippedFiles", stats.skipped);
			output.put("excluded", stats.excluded);
			output.put("message", "源服务器已复制到 PrimeBackupControl/instances/"
					+ record.id + "/server，源目录未被修改");
			return output;
		}
	}

	Map<String, Object> action(Map<String, Object> body) throws IOException, InterruptedException {
		String id = stringValue(body.get("id"));
		String action = stringValue(body.get("action"));
		if (action.isBlank()) {
			throw new IllegalArgumentException("action 不能为空");
		}
		if (action.equals("start_all") || action.equals("stop_all")) {
			Map<String, Object> proxyResult = new LinkedHashMap<>();
			if (action.equals("stop_all")) {
				proxyResult = velocity.stop(velocityBackends(), reservedNonProxyPorts());
			}
			List<Map<String, Object>> results = new ArrayList<>();
			for (InstanceRecord record : snapshotRecords()) {
				if (!record.enabled) continue;
				Map<String, Object> item = new LinkedHashMap<>();
				item.put("id", record.id);
				try {
					item.putAll(action.equals("start_all")
							? startInstanceServices(record)
							: stopInstanceServices(record));
					item.put("ok", true);
				} catch (Exception e) {
					item.put("ok", false);
					item.put("error", rootMessage(e));
				}
				results.add(item);
			}
			if (action.equals("start_all") && velocity.isEnabled()) {
				try {
					proxyResult = velocity.start(velocityBackends(), reservedNonProxyPorts());
					proxyResult.put("ok", true);
				} catch (Exception e) {
					proxyResult = new LinkedHashMap<>();
					proxyResult.put("ok", false);
					proxyResult.put("error", rootMessage(e));
				}
			}
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("action", action);
			output.put("results", results);
			if (!proxyResult.isEmpty()) output.put("velocity", proxyResult);
			return output;
		}
		if (id.isBlank()) {
			throw new IllegalArgumentException("该操作需要实例 ID");
		}
		InstanceRecord record = requireInstance(id);
		return switch (action) {
			case "start" -> startInstanceServices(record);
			case "stop" -> stopInstanceServices(record);
			case "restart" -> restartInstanceServices(record);
			case "prepare_components" -> prepareInstanceComponents(record);
			case "start_agent" -> {
				startChildManager(record);
				yield Map.of("accepted", true, "id", record.id, "agentOnline", true);
			}
			case "stop_agent" -> {
				stopChildManager(record);
				yield Map.of("accepted", true, "id", record.id, "agentOnline", false);
			}
			default -> throw new IllegalArgumentException("不支持的实例操作：" + action);
		};
	}

	Map<String, Object> switchPlayer(Map<String, Object> body) throws IOException, InterruptedException {
		String sourceId = stringValue(body.get("sourceInstanceId")).trim();
		String targetId = stringValue(body.get("id")).trim();
		String player = stringValue(body.get("player")).trim();
		if (targetId.isBlank() || player.isBlank()) {
			throw new IllegalArgumentException("目标实例和玩家不能为空");
		}
		if (!sourceId.isBlank() && sourceId.equals(targetId)) {
			throw new IllegalStateException("玩家已经在该实例中");
		}
		InstanceRecord target = requireInstance(targetId);
		boolean useVelocity = velocity.isEnabled();
		if (useVelocity) {
			if (!velocity.isRunning()) {
				throw new IllegalStateException("Velocity 代理模式已启用但代理尚未运行，请先启动代理");
			}
			Path targetServerForProxy = resolveInsideRoot(target.serverDirectory);
			if (findFabricProxyMod(targetServerForProxy) == null) {
				throw new IllegalStateException(
						"目标实例尚未安装 FabricProxy-Lite，无法通过 Velocity 进入；请先在设置中准备代理后端"
				);
			}
		}
		Map<String, Object> status = fetchInstanceStatus(target);
		if (!Boolean.TRUE.equals(status.get("minecraftOnline"))
				&& !Boolean.TRUE.equals(status.get("minecraftActive"))) {
			startInstanceServices(target);
			boolean online = false;
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
			while (System.nanoTime() < deadline) {
				Map<String, Object> current = fetchInstanceStatus(target);
				if (Boolean.TRUE.equals(current.get("minecraftOnline"))
						|| Boolean.TRUE.equals(current.get("minecraftActive"))) {
					online = true;
					break;
				}
				Thread.sleep(400);
			}
			if (!online) {
				throw new IllegalStateException("目标实例未能在 90 秒内就绪");
			}
		}
		if (useVelocity) {
			velocity.switchPlayer(player, target.id, velocityBackends());
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("accepted", true);
			output.put("proxy", true);
			output.put("id", target.id);
			output.put("name", target.name);
			output.put("player", player);
			output.put("message", "已通过 Velocity 请求切换到 " + target.name);
			return output;
		}
		Path targetServer = resolveInsideRoot(target.serverDirectory);
		Properties serverProperties = loadProperties(targetServer.resolve("server.properties"));
		if (!Boolean.parseBoolean(serverProperties.getProperty("accepts-transfers", "false"))) {
			throw new IllegalStateException(
					"目标实例尚未在 server.properties 中启用 accepts-transfers=true"
			);
		}
		int gamePort = parseInt(serverProperties.getProperty("server-port", ""), target.gamePort);
		if (gamePort < 1 || gamePort > 65535) {
			throw new IllegalStateException("目标实例 Minecraft 端口无效");
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("proxy", false);
		output.put("id", target.id);
		output.put("name", target.name);
		output.put("host", transferHost());
		output.put("port", gamePort);
		output.put("player", player);
		return output;
	}

	Map<String, Object> velocityStatus() {
		return velocity.status(velocityBackends(), reservedNonProxyPorts());
	}

	Map<String, Object> auditEvents(Map<String, String> query) {
		String requested = query.getOrDefault("instance", "").trim();
		String category = query.getOrDefault("category", "").trim();
		String actor = query.getOrDefault("actor", "").trim().toLowerCase(java.util.Locale.ROOT);
		String search = query.getOrDefault("q", "").trim().toLowerCase(java.util.Locale.ROOT);
		int limit = parseInt(query.getOrDefault("limit", "300"), 300);
		limit = Math.max(1, Math.min(limit, 1000));

		List<InstanceRecord> targets = new ArrayList<>();
		if (!requested.isBlank() && !requested.equalsIgnoreCase("all")) {
			requireInstance(requested);
		}
		for (InstanceRecord record : snapshotRecords()) {
			if (record.enabled) targets.add(record);
		}
		List<Map<String, Object>> events = new ArrayList<>();
		List<Map<String, Object>> instances = new ArrayList<>();
		int totalAcross = 0;
		int available = 0;
		for (InstanceRecord record : targets) {
			Map<String, Object> stat = new LinkedHashMap<>();
			stat.put("id", record.id);
			stat.put("name", record.name);
			stat.put("primary", record.primary);
			stat.put("available", false);
			stat.put("total", 0);
			stat.put("shown", 0);
			Path database = resolveInsideRoot(record.serverDirectory)
					.resolve("config").resolve("primebackup").resolve("command-audit.sqlite3");
			AuditDatabase.Result audit = AuditDatabase.read(database, 500);
			if (!audit.available()) {
				stat.put("error", audit.error());
				instances.add(stat);
				continue;
			}
			totalAcross += audit.total();
			available++;
			stat.put("available", true);
			stat.put("total", audit.total());
			int shown = 0;
			boolean matchesRequested = requested.isBlank()
					|| requested.equalsIgnoreCase("all")
					|| requested.equalsIgnoreCase(record.id);
			if (matchesRequested) {
				for (Map<String, Object> sourceEvent : audit.events()) {
					Map<String, Object> event = new LinkedHashMap<>(sourceEvent);
					if (!category.isBlank() && !category.equalsIgnoreCase(stringValue(event.get("category")))) continue;
					String eventActor = stringValue(event.get("actor")).toLowerCase(java.util.Locale.ROOT);
					if (!actor.isBlank() && !eventActor.contains(actor)) continue;
					if (!search.isBlank()) {
						String haystack = (stringValue(event.get("command")) + " "
								+ eventActor + " "
								+ stringValue(event.get("source")) + " "
								+ record.id + " "
								+ record.name).toLowerCase(java.util.Locale.ROOT);
						if (!haystack.contains(search)) continue;
					}
					event.put("instanceId", record.id);
					event.put("instanceName", record.name);
					event.put("primary", record.primary);
					events.add(event);
					shown++;
				}
			}
			stat.put("shown", shown);
			instances.add(stat);
		}
		events.sort((left, right) -> String.valueOf(right.get("timestampUtc"))
				.compareTo(String.valueOf(left.get("timestampUtc"))));
		if (events.size() > limit) {
			events = new ArrayList<>(events.subList(0, limit));
		}
		Map<String, Integer> categoryCounts = new LinkedHashMap<>();
		for (Map<String, Object> event : events) {
			String key = stringValue(event.get("category"));
			categoryCounts.merge(key.isBlank() ? "server" : key, 1, Integer::sum);
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("multiInstance", true);
		output.put("events", events);
		output.put("instances", instances);
		output.put("total", totalAcross);
		output.put("returned", events.size());
		output.put("limit", limit);
		output.put("availableInstances", available);
		output.put("categoryCounts", categoryCounts);
		output.put("filters", Map.of(
				"instance", requested.isBlank() ? "all" : requested,
				"category", category,
				"actor", actor,
				"q", search
		));
		return output;
	}

	Map<String, Object> accessSyncSource(String instanceId) throws IOException {
		InstanceRecord record = requireInstance(instanceId);
		AccessSnapshot snapshot = loadAccessSnapshot(record);
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("instance", Map.of(
				"id", record.id,
				"name", record.name,
				"primary", record.primary,
				"minecraftOnline", snapshot.minecraftOnline,
				"mcdrOnline", snapshot.mcdrOnline
		));
		output.put("counts", Map.of(
				"whitelist", snapshot.whitelist.size(),
				"operators", snapshot.operators.size(),
				"bannedPlayers", snapshot.bannedPlayers.size(),
				"mcdrPermissions", snapshot.mcdrPermissions.size()
		));
		output.put("players", sourceAccessPlayers(snapshot));
		output.put("switches", Map.of(
				"whitelistEnabled", snapshot.whitelistEnabled,
				"enforceWhitelist", snapshot.enforceWhitelist,
				"onlineMode", snapshot.onlineMode
		));
		return output;
	}

	Map<String, Object> previewAccessSync(Map<String, Object> body) throws IOException {
		String sourceId = stringValue(body.get("sourceInstanceId")).trim();
		if (sourceId.isBlank()) throw new IllegalArgumentException("请选择来源实例");
		InstanceRecord source = requireInstance(sourceId);
		List<String> targetIds = stringList(body.get("targetInstanceIds"));
		if (targetIds.isEmpty()) throw new IllegalArgumentException("至少选择一个目标实例");
		List<String> sections = stringList(body.get("sections"));
		if (sections.isEmpty()) throw new IllegalArgumentException("至少选择一项要同步的玩家或权限配置");
		for (String section : sections) {
			if (!ACCESS_SYNC_SECTIONS.contains(section)) {
				throw new IllegalArgumentException("不支持的同步项目：" + section);
			}
		}
		String mode = stringValue(body.get("mode")).trim();
		if (mode.isBlank()) mode = "add_missing";
		if (!ACCESS_SYNC_MODES.contains(mode)) {
			throw new IllegalArgumentException("同步模式只能为 add_missing 或 replace");
		}
		List<String> selectedPlayers = stringList(body.get("selectedPlayers"));
		List<String> permissionLevels = stringList(body.get("permissionLevels")).stream()
				.map(level -> level.toLowerCase(java.util.Locale.ROOT))
				.filter(MCDR_PERMISSION_LEVELS::contains)
				.toList();

		AccessSnapshot sourceSnapshot = loadAccessSnapshot(source);
		AccessSelection selection = resolveAccessSelection(
				sourceSnapshot,
				selectedPlayers,
				permissionLevels
		);
		if (selection.selective && sections.stream().anyMatch(section -> List.of(
				"serverSwitches", "fabricMods", "mcdrPlugins"
		).contains(section))) {
			throw new IllegalArgumentException("按玩家选择性同步时不能同时同步服务器开关、Fabric Mod 或 MCDR 插件");
		}
		AccessSnapshot effectiveSource = filterSourceSnapshot(sourceSnapshot, selection);
		Map<String, AccessSnapshot> targetSnapshots = new LinkedHashMap<>();
		List<InstanceRecord> targetRecords = new ArrayList<>();
		for (String targetId : targetIds) {
			if (targetId.equals(source.id) || targetSnapshots.containsKey(targetId)) continue;
			InstanceRecord target = requireInstance(targetId);
			targetRecords.add(target);
			targetSnapshots.put(target.id, loadAccessSnapshot(target));
		}
		if (targetSnapshots.isEmpty()) {
			throw new IllegalArgumentException("目标实例不能与来源实例相同");
		}

		long now = System.currentTimeMillis();
		pendingAccessSyncs.entrySet().removeIf(entry -> now - entry.getValue().createdAt > ACCESS_PREVIEW_TTL_MS);
		String previewId = UUID.randomUUID().toString();
		AccessSyncPlan plan = new AccessSyncPlan();
		plan.previewId = previewId;
		plan.sourceId = source.id;
		plan.sourceName = source.name;
		plan.sections = List.copyOf(new LinkedHashSet<>(sections));
		plan.mode = mode;
		plan.createdAt = now;
		plan.sourceSnapshot = sourceSnapshot;
		plan.selection = selection;
		plan.targetSnapshots = targetSnapshots;
		plan.targetIds = targetRecords.stream().map(record -> record.id).toList();
		pendingAccessSyncs.put(previewId, plan);

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("previewId", previewId);
		output.put("source", Map.of(
				"id", source.id,
				"name", source.name,
				"primary", source.primary,
				"minecraftOnline", sourceSnapshot.minecraftOnline,
				"mcdrOnline", sourceSnapshot.mcdrOnline
		));
		output.put("sections", plan.sections);
		output.put("mode", mode);
		output.put("selective", selection.selective);
		output.put("selectedPlayers", selection.players);
		output.put("unmatchedPlayers", selection.unmatched);
		output.put("permissionLevels", permissionLevels);
		output.put("createdAt", java.time.Instant.ofEpochMilli(now).toString());
		output.put("expiresAt", java.time.Instant.ofEpochMilli(now + ACCESS_PREVIEW_TTL_MS).toString());
		List<Map<String, Object>> targetOutputs = new ArrayList<>();
		boolean canApply = true;
		for (InstanceRecord target : targetRecords) {
			AccessSnapshot targetSnapshot = targetSnapshots.get(target.id);
			String blockedReason = accessSyncBlockedReason(targetSnapshot, plan.sections);
			Map<String, Object> targetResult = new LinkedHashMap<>();
			targetResult.put("id", target.id);
			targetResult.put("name", target.name);
			targetResult.put("primary", target.primary);
			targetResult.put("blocked", blockedReason != null);
			targetResult.put("blockedReason", blockedReason == null ? "" : blockedReason);
			targetResult.put("minecraftOnline", targetSnapshot.minecraftOnline);
			targetResult.put("mcdrOnline", targetSnapshot.mcdrOnline);
			Map<String, Object> changes = accessChanges(
					effectiveSource, targetSnapshot, plan.sections, mode, selection
			);
			targetResult.put("changes", changes);
			targetResult.put("hasChanges", accessChangesPresent(changes));
			targetResult.put("backupWillBeCreated", true);
			if (blockedReason != null) canApply = false;
			targetOutputs.add(targetResult);
		}
		output.put("targets", targetOutputs);
		output.put("canApply", canApply);
		output.put("warnings", accessSyncWarnings(plan.sections, mode, selection));
		return output;
	}

	synchronized Map<String, Object> applyAccessSync(Map<String, Object> body) throws IOException {
		String previewId = stringValue(body.get("previewId")).trim();
		if (previewId.isBlank()) throw new IllegalArgumentException("缺少预览 ID，请先执行预览");
		if (!boolValue(body.get("confirm"), false)) {
			throw new IllegalArgumentException("跨实例同步属于高风险操作，需要明确确认");
		}
		AccessSyncPlan plan = pendingAccessSyncs.get(previewId);
		if (plan == null) {
			throw new IllegalStateException("同步预览已过期或不存在，请重新预览");
		}
		if (System.currentTimeMillis() - plan.createdAt > ACCESS_PREVIEW_TTL_MS) {
			pendingAccessSyncs.remove(previewId);
			throw new IllegalStateException("同步预览已过期，请重新预览");
		}
		InstanceRecord source = requireInstance(plan.sourceId);
		AccessSnapshot freshSource = loadAccessSnapshot(source);
		if (!freshSource.fingerprint.equals(plan.sourceSnapshot.fingerprint)) {
			throw new IllegalStateException("来源实例配置在预览后发生变化，请重新预览");
		}
		AccessSnapshot effectiveSource = filterSourceSnapshot(freshSource, plan.selection);
		Map<String, AccessSnapshot> freshTargets = new LinkedHashMap<>();
		for (String targetId : plan.targetIds) {
			InstanceRecord target = requireInstance(targetId);
			AccessSnapshot fresh = loadAccessSnapshot(target);
			AccessSnapshot previewSnapshot = plan.targetSnapshots.get(targetId);
			if (previewSnapshot == null || !fresh.fingerprint.equals(previewSnapshot.fingerprint)) {
				throw new IllegalStateException("目标实例 " + target.name + " 的配置在预览后发生变化，请重新预览");
			}
			String blocked = accessSyncBlockedReason(fresh, plan.sections);
			if (blocked != null) throw new IllegalStateException("目标实例 " + target.name + "：" + blocked);
			freshTargets.put(targetId, fresh);
		}

		String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
				.withZone(ZoneOffset.UTC)
				.format(java.time.Instant.now());
		Path backupRoot = controlRoot.resolve("backups").resolve("access-sync")
				.resolve(stamp + "-" + previewId.substring(0, 8));
		ensureInsideRoot(backupRoot);
		Files.createDirectories(backupRoot);
		List<Map<String, Object>> results = new ArrayList<>();
		for (String targetId : plan.targetIds) {
			InstanceRecord target = requireInstance(targetId);
			AccessSnapshot targetSnapshot = freshTargets.get(targetId);
			Path targetBackup = backupRoot.resolve(target.id);
			Files.createDirectories(targetBackup);
			backupAccessFiles(target, targetSnapshot, targetBackup);
			Map<String, Object> changes = accessChanges(
					effectiveSource, targetSnapshot, plan.sections, plan.mode, plan.selection
			);
			applyAccessChanges(
					source, target, effectiveSource, targetSnapshot,
					plan.sections, plan.mode, plan.selection, targetBackup
			);
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("id", target.id);
			item.put("name", target.name);
			item.put("changes", changes);
			item.put("backupDirectory", relative(initialRoot, targetBackup));
			results.add(item);
		}
		Map<String, Object> manifest = new LinkedHashMap<>();
		manifest.put("schemaVersion", 1);
		manifest.put("createdAt", java.time.Instant.now().toString());
		manifest.put("sourceInstanceId", source.id);
		manifest.put("sourceInstanceName", source.name);
		manifest.put("targetInstanceIds", plan.targetIds);
		manifest.put("mode", plan.mode);
		manifest.put("sections", plan.sections);
		manifest.put("results", results);
		Files.writeString(
				backupRoot.resolve("manifest.json"),
				GSON.toJson(manifest),
				StandardCharsets.UTF_8
		);
		pendingAccessSyncs.remove(previewId);
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("previewId", previewId);
		output.put("mode", plan.mode);
		output.put("sections", plan.sections);
		output.put("backupDirectory", relative(initialRoot, backupRoot));
		output.put("results", results);
		output.put("message", "跨实例玩家与权限配置已按预览完成同步；修改前的文件已备份");
		return output;
	}

	private AccessSnapshot loadAccessSnapshot(InstanceRecord record) throws IOException {
		AccessSnapshot snapshot = new AccessSnapshot();
		snapshot.instanceId = record.id;
		snapshot.instanceName = record.name;
		snapshot.primary = record.primary;
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		Path workspace = resolveInsideRoot(record.workspaceDirectory);
		Path permissionsFile = workspace.resolve("mcdr").resolve("permissions.yml");
		snapshot.permissionsPath = permissionsFile;
		snapshot.whitelist = readJsonArrayFile(serverDir.resolve("whitelist.json"));
		snapshot.operators = readJsonArrayFile(serverDir.resolve("ops.json"));
		snapshot.bannedPlayers = readJsonArrayFile(serverDir.resolve("banned-players.json"));
		snapshot.fabricMods = scanFabricMods(serverDir.resolve("mods"));
		snapshot.mcdrPlugins = scanMcdrPlugins(workspace.resolve("mcdr").resolve("plugins"));
		Properties properties = loadProperties(serverDir.resolve("server.properties"));
		snapshot.whitelistEnabled = Boolean.parseBoolean(properties.getProperty("white-list", "false"));
		snapshot.enforceWhitelist = Boolean.parseBoolean(properties.getProperty("enforce-whitelist", "false"));
		snapshot.onlineMode = Boolean.parseBoolean(properties.getProperty("online-mode", "true"));
		loadMcdrPermissions(permissionsFile, snapshot);
		Map<String, Object> status = fetchInstanceStatus(record);
		String serverIp = properties.getProperty("server-ip", "");
		boolean portListening = isPortListening(effectiveGamePort(record), serverIp);
		snapshot.minecraftOnline = portListening
				|| Boolean.TRUE.equals(status.get("minecraftOnline"))
				|| Boolean.TRUE.equals(status.get("minecraftActive"));
		snapshot.mcdrOnline = Boolean.TRUE.equals(status.get("mcdrOnline"));
		snapshot.fingerprint = accessFingerprint(snapshot);
		return snapshot;
	}

	private static List<Map<String, Object>> sourceAccessPlayers(AccessSnapshot snapshot) {
		Map<String, Map<String, Object>> byName = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		addAccessPlayers(byName, snapshot.whitelist, "whitelist");
		addAccessPlayers(byName, snapshot.operators, "operator");
		addAccessPlayers(byName, snapshot.bannedPlayers, "banned");
		for (Map.Entry<String, String> entry : snapshot.mcdrPermissions.entrySet()) {
			Map<String, Object> player = byName.computeIfAbsent(entry.getKey(), name -> {
				Map<String, Object> item = new LinkedHashMap<>();
				item.put("name", name);
				item.put("uuid", "");
				item.put("whitelist", false);
				item.put("operator", false);
				item.put("banned", false);
				item.put("mcdrPermission", "");
				return item;
			});
			player.put("mcdrPermission", entry.getValue());
		}
		return new ArrayList<>(byName.values());
	}

	private static void addAccessPlayers(
			Map<String, Map<String, Object>> byName,
			JsonArray entries,
			String flag
	) {
		for (JsonElement element : entries) {
			if (!element.isJsonObject()) continue;
			JsonObject entry = element.getAsJsonObject();
			String name = jsonString(entry.get("name")).trim();
			if (name.isBlank()) continue;
			Map<String, Object> player = byName.computeIfAbsent(name, key -> {
				Map<String, Object> item = new LinkedHashMap<>();
				item.put("name", key);
				item.put("uuid", "");
				item.put("whitelist", false);
				item.put("operator", false);
				item.put("banned", false);
				item.put("mcdrPermission", "");
				return item;
			});
			String uuid = jsonString(entry.get("uuid")).trim();
			if (!uuid.isBlank() && String.valueOf(player.get("uuid")).isBlank()) {
				player.put("uuid", uuid);
			}
			player.put(flag, true);
		}
	}

	private static AccessSelection resolveAccessSelection(
			AccessSnapshot source,
			List<String> selectedPlayers,
			List<String> permissionLevels
	) {
		AccessSelection selection = new AccessSelection();
		boolean explicit = selectedPlayers != null && !selectedPlayers.isEmpty();
		boolean levelFilter = permissionLevels != null && !permissionLevels.isEmpty();
		if (!explicit && !levelFilter) return selection;

		List<Map<String, Object>> players = sourceAccessPlayers(source);
		Map<String, String> lookup = new LinkedHashMap<>();
		for (Map<String, Object> player : players) {
			String name = String.valueOf(player.get("name"));
			lookup.put(name.toLowerCase(java.util.Locale.ROOT), name);
			String uuid = String.valueOf(player.get("uuid")).trim();
			if (!uuid.isBlank()) lookup.put(uuid.toLowerCase(java.util.Locale.ROOT), name);
		}
		Set<String> chosenNames = new LinkedHashSet<>();
		Set<String> unmatched = new LinkedHashSet<>();
		if (explicit) {
			for (String selector : selectedPlayers) {
				String matched = lookup.get(selector.trim().toLowerCase(java.util.Locale.ROOT));
				if (matched == null) unmatched.add(selector);
				else chosenNames.add(matched);
			}
		}
		if (levelFilter) {
			if (!explicit) {
				for (Map.Entry<String, String> entry : source.mcdrPermissions.entrySet()) {
					if (permissionLevels.contains(entry.getValue())) chosenNames.add(entry.getKey());
				}
			} else {
				chosenNames.removeIf(name -> {
					String level = findPermissionLevelIgnoreCase(source.mcdrPermissions, name);
					return level == null || !permissionLevels.contains(level);
				});
			}
		}
		if (chosenNames.isEmpty()) {
			throw new IllegalArgumentException("没有匹配所选玩家或权限等级的来源玩家");
		}
		selection.selective = true;
		selection.players = chosenNames.stream()
				.sorted(String.CASE_INSENSITIVE_ORDER)
				.toList();
		selection.unmatched = new ArrayList<>(unmatched);
		for (String name : chosenNames) {
			selection.names.add(name.toLowerCase(java.util.Locale.ROOT));
		}
		for (Map<String, Object> player : players) {
			String name = String.valueOf(player.get("name"));
			if (chosenNames.stream().anyMatch(chosen -> chosen.equalsIgnoreCase(name))) {
				String uuid = String.valueOf(player.get("uuid")).trim().toLowerCase(java.util.Locale.ROOT);
				if (!uuid.isBlank()) selection.uuids.add(uuid);
			}
		}
		return selection;
	}

	private static AccessSnapshot filterSourceSnapshot(AccessSnapshot source, AccessSelection selection) {
		if (!selection.selective) return source;
		AccessSnapshot filtered = new AccessSnapshot();
		filtered.instanceId = source.instanceId;
		filtered.instanceName = source.instanceName;
		filtered.primary = source.primary;
		filtered.minecraftOnline = source.minecraftOnline;
		filtered.mcdrOnline = source.mcdrOnline;
		filtered.whitelistEnabled = source.whitelistEnabled;
		filtered.enforceWhitelist = source.enforceWhitelist;
		filtered.onlineMode = source.onlineMode;
		filtered.permissionsPath = source.permissionsPath;
		filtered.defaultPermission = source.defaultPermission;
		filtered.whitelist = filterAccessEntries(source.whitelist, selection);
		filtered.operators = filterAccessEntries(source.operators, selection);
		filtered.bannedPlayers = filterAccessEntries(source.bannedPlayers, selection);
		for (Map.Entry<String, String> entry : source.mcdrPermissions.entrySet()) {
			if (selection.matchesName(entry.getKey())) {
				filtered.mcdrPermissions.put(entry.getKey(), entry.getValue());
			}
		}
		return filtered;
	}

	private static JsonArray filterAccessEntries(JsonArray source, AccessSelection selection) {
		JsonArray filtered = new JsonArray();
		for (JsonElement element : source) {
			if (element.isJsonObject() && selection.matchesEntry(element.getAsJsonObject())) {
				filtered.add(element.getAsJsonObject().deepCopy());
			}
		}
		return filtered;
	}

	private static JsonArray readJsonArrayFile(Path file) throws IOException {
		if (!Files.isRegularFile(file)) return new JsonArray();
		String text = Files.readString(file, StandardCharsets.UTF_8).trim();
		if (text.isEmpty()) return new JsonArray();
		try {
			JsonElement parsed = JsonParser.parseString(text);
			if (!parsed.isJsonArray()) {
				throw new IOException(file.getFileName() + " 不是玩家列表 JSON 数组");
			}
			return parsed.getAsJsonArray();
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			throw new IOException("无法解析玩家配置文件：" + file.getFileName(), e);
		}
	}

	private static JsonArray scanFabricMods(Path modsDir) throws IOException {
		JsonArray entries = new JsonArray();
		if (!Files.isDirectory(modsDir)) return entries;
		List<Path> files;
		try (var stream = Files.list(modsDir)) {
			files = stream
					.filter(Files::isRegularFile)
					.filter(path -> {
						String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
						return name.endsWith(".jar") || name.endsWith(".jar.disabled");
					})
					.sorted(Comparator.comparing(path -> path.getFileName().toString().toLowerCase(java.util.Locale.ROOT)))
					.toList();
		}
		for (Path file : files) {
			String fileName = file.getFileName().toString();
			String lower = fileName.toLowerCase(java.util.Locale.ROOT);
			boolean enabled = lower.endsWith(".jar");
			String baseName = lower.endsWith(".disabled")
					? fileName.substring(0, fileName.length() - ".disabled".length())
					: fileName;
			String family = modFamilyKey(baseName);
			boolean protectedMod = family.startsWith("fabric-api") || family.contains("primebackup");
			JsonObject entry = new JsonObject();
			entry.addProperty("name", fileName);
			entry.addProperty("family", family);
			entry.addProperty("enabled", enabled);
			entry.addProperty("protected", protectedMod);
			entry.addProperty("size", Files.size(file));
			entries.add(entry);
		}
		return entries;
	}

	private static JsonArray scanMcdrPlugins(Path pluginsDir) throws IOException {
		JsonArray entries = new JsonArray();
		if (!Files.isDirectory(pluginsDir)) return entries;
		List<Path> paths;
		try (var stream = Files.list(pluginsDir)) {
			paths = stream
					.filter(path -> !path.getFileName().toString().startsWith("."))
					.filter(path -> !path.getFileName().toString().equals("__pycache__"))
					.sorted(Comparator.comparing(path -> path.getFileName().toString().toLowerCase(java.util.Locale.ROOT)))
					.toList();
		}
		for (Path path : paths) {
			String name = path.getFileName().toString();
			boolean directory = Files.isDirectory(path);
			String lower = name.toLowerCase(java.util.Locale.ROOT);
			boolean protectedPlugin = lower.contains("primebackup")
					|| lower.equals("prime_backup.pyz")
					|| lower.equals("primebackup.pyz");
			JsonObject entry = new JsonObject();
			entry.addProperty("name", name);
			entry.addProperty("directory", directory);
			entry.addProperty("protected", protectedPlugin);
			entry.addProperty("size", directory ? 0L : Files.size(path));
			entries.add(entry);
		}
		return entries;
	}

	private static void writeJsonArrayFile(Path file, JsonArray array) throws IOException {
		Files.createDirectories(file.getParent());
		Path temp = file.resolveSibling(file.getFileName() + ".primebackup-sync.tmp");
		Files.writeString(temp, GSON.toJson(array) + System.lineSeparator(), StandardCharsets.UTF_8);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
	}

	private static void loadMcdrPermissions(Path file, AccessSnapshot snapshot) throws IOException {
		snapshot.defaultPermission = "user";
		snapshot.mcdrPermissions = new LinkedHashMap<>();
		if (!Files.isRegularFile(file)) return;
		boolean inPlayers = false;
		for (String rawLine : Files.readAllLines(file, StandardCharsets.UTF_8)) {
			if (rawLine.isBlank()) continue;
			String trimmed = rawLine.trim();
			if (trimmed.startsWith("#")) continue;
			int indent = rawLine.length() - rawLine.stripLeading().length();
			if (indent == 0) {
				if (trimmed.startsWith("default_level:")) {
					String value = yamlUnquote(trimmed.substring("default_level:".length()).trim())
							.toLowerCase(java.util.Locale.ROOT);
					snapshot.defaultPermission = MCDR_PERMISSION_LEVELS.contains(value) ? value : "user";
					inPlayers = false;
				} else if (trimmed.equals("players:") || trimmed.startsWith("players: ")) {
					inPlayers = true;
				} else {
					inPlayers = false;
				}
				continue;
			}
			if (!inPlayers) continue;
			int colon = trimmed.indexOf(':');
			if (colon <= 0) continue;
			String player = yamlUnquote(trimmed.substring(0, colon).trim());
			String level = yamlUnquote(trimmed.substring(colon + 1).trim()).toLowerCase(java.util.Locale.ROOT);
			if (!player.isBlank() && MCDR_PERMISSION_LEVELS.contains(level)) {
				snapshot.mcdrPermissions.put(player, level);
			}
		}
	}

	private static String yamlUnquote(String value) {
		String result = value == null ? "" : value.trim();
		if (result.length() >= 2 && result.startsWith("\"") && result.endsWith("\"")) {
			return result.substring(1, result.length() - 1)
					.replace("\\\"", "\"")
					.replace("\\\\", "\\");
		}
		if (result.length() >= 2 && result.startsWith("'") && result.endsWith("'")) {
			return result.substring(1, result.length() - 1).replace("''", "'");
		}
		return result;
	}

	private static String yamlScalar(String value) {
		String text = value == null ? "" : value;
		if (text.matches("[A-Za-z0-9_.-]+")) return text;
		return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

	private static void writeMcdrPermissions(Path file, String defaultLevel, Map<String, String> players)
			throws IOException {
		Files.createDirectories(file.getParent());
		StringBuilder yaml = new StringBuilder();
		yaml.append("default_level: ").append(yamlScalar(defaultLevel)).append('\n');
		yaml.append("players:");
		if (players == null || players.isEmpty()) {
			yaml.append(" {}\n");
		} else {
			yaml.append('\n');
			players.entrySet().stream()
					.sorted(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER))
					.forEach(entry -> yaml.append("  ")
							.append(yamlScalar(entry.getKey()))
							.append(": ")
							.append(yamlScalar(entry.getValue()))
							.append('\n'));
		}
		Path temp = file.resolveSibling(file.getFileName() + ".primebackup-sync.tmp");
		Files.writeString(temp, yaml.toString(), StandardCharsets.UTF_8);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
	}

	private static String accessFingerprint(AccessSnapshot snapshot) {
		Map<String, Object> canonical = new LinkedHashMap<>();
		canonical.put("whitelist", snapshot.whitelist);
		canonical.put("operators", snapshot.operators);
		canonical.put("bannedPlayers", snapshot.bannedPlayers);
		canonical.put("fabricMods", snapshot.fabricMods);
		canonical.put("mcdrPlugins", snapshot.mcdrPlugins);
		canonical.put("whitelistEnabled", snapshot.whitelistEnabled);
		canonical.put("enforceWhitelist", snapshot.enforceWhitelist);
		canonical.put("onlineMode", snapshot.onlineMode);
		canonical.put("defaultPermission", snapshot.defaultPermission);
		canonical.put("mcdrPermissions", new java.util.TreeMap<>(snapshot.mcdrPermissions));
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(
					GSON.toJson(canonical).getBytes(StandardCharsets.UTF_8)
			);
			return HexFormat.of().formatHex(digest);
		} catch (Exception ignored) {
			return GSON.toJson(canonical);
		}
	}

	private static String accessSyncBlockedReason(AccessSnapshot target, List<String> sections) {
		if (target.minecraftOnline) {
			return "目标 Minecraft 正在运行，请先停止该实例后再同步";
		}
		if ((sections.contains("mcdrPermissions") || sections.contains("mcdrPlugins")) && target.mcdrOnline) {
			return "目标 MCDR 正在运行；同步 MCDR 权限或插件前请先停止该实例";
		}
		return null;
	}

	private static List<String> accessSyncWarnings(
			List<String> sections,
			String mode,
			AccessSelection selection
	) {
		List<String> warnings = new ArrayList<>();
		if (selection.selective) {
			warnings.add("本次仅同步已选择的玩家；未选中的玩家配置在目标实例中保持不变");
		}
		if (mode.equals("replace")) {
			warnings.add("覆盖模式会删除目标实例中不在来源实例里的同类玩家配置项");
		}
		if (sections.contains("operators")) warnings.add("OP 列表同步会改变目标实例的最高游戏管理权限");
		if (sections.contains("bannedPlayers")) warnings.add("封禁列表同步可能立即改变目标实例的准入状态");
		if (sections.contains("mcdrPermissions")) {
			warnings.add("MCDR 权限写入后需要重启或重新加载 permission 文件");
		}
		if (sections.contains("serverSwitches")) {
			warnings.add("正版验证、白名单开关与强制白名单会改变目标实例的登录和准入规则");
		}
		if (sections.contains("fabricMods")) {
			warnings.add("Fabric Mod 同步会复制模组文件；Fabric API 与 PrimeBackup Porting 受保护，不会被删除或覆盖");
		}
		if (sections.contains("mcdrPlugins")) {
			warnings.add("MCDR 插件同步会复制插件文件；PrimeBackup 与 Bridge 插件受保护，不会被删除或覆盖");
		}
		warnings.add("执行前会备份目标配置；同步不会自动启动或重启目标实例");
		return warnings;
	}

	private static Map<String, Object> accessChanges(
			AccessSnapshot source,
			AccessSnapshot target,
			List<String> sections,
			String mode,
			AccessSelection selection
	) {
		Map<String, Object> changes = new LinkedHashMap<>();
		if (sections.contains("whitelist")) {
			changes.put("whitelist", arrayPreview(source.whitelist, target.whitelist, mode, selection));
		}
		if (sections.contains("operators")) {
			changes.put("operators", arrayPreview(source.operators, target.operators, mode, selection));
		}
		if (sections.contains("bannedPlayers")) {
			changes.put("bannedPlayers", arrayPreview(
					source.bannedPlayers, target.bannedPlayers, mode, selection
			));
		}
		if (sections.contains("mcdrPermissions")) {
			changes.put("mcdrPermissions", permissionPreview(source, target, mode, selection));
		}
		if (sections.contains("serverSwitches")) {
			Map<String, Object> switches = new LinkedHashMap<>();
			switches.put("whitelistEnabled", Map.of(
					"before", target.whitelistEnabled,
					"after", source.whitelistEnabled,
					"changed", target.whitelistEnabled != source.whitelistEnabled
			));
			switches.put("enforceWhitelist", Map.of(
					"before", target.enforceWhitelist,
					"after", source.enforceWhitelist,
					"changed", target.enforceWhitelist != source.enforceWhitelist
			));
			switches.put("onlineMode", Map.of(
					"before", target.onlineMode,
					"after", source.onlineMode,
					"changed", target.onlineMode != source.onlineMode
			));
			changes.put("serverSwitches", switches);
		}
		if (sections.contains("fabricMods")) {
			changes.put("fabricMods", fileSetPreview(
					source.fabricMods, target.fabricMods, mode, "family"
			));
		}
		if (sections.contains("mcdrPlugins")) {
			changes.put("mcdrPlugins", fileSetPreview(
					source.mcdrPlugins, target.mcdrPlugins, mode, "name"
			));
		}
		return changes;
	}

	private static boolean accessChangesPresent(Map<String, Object> changes) {
		for (Object section : changes.values()) {
			if (section instanceof Map<?, ?> map) {
				for (Object value : map.values()) {
					if (value instanceof Map<?, ?> nested && Boolean.TRUE.equals(nested.get("changed"))) {
						return true;
					}
				}
				for (String field : List.of("added", "updated", "removed", "defaultChanged")) {
					Object value = map.get(field);
					if (value instanceof Number number && number.intValue() > 0) return true;
					if (value instanceof Boolean bool && bool) return true;
				}
			}
		}
		return false;
	}

	private static Map<String, Object> arrayPreview(
			JsonArray source,
			JsonArray target,
			String mode,
			AccessSelection selection
	) {
		AccessMerge merge = mergeAccessEntries(target, source, mode, selection);
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("sourceCount", source.size());
		output.put("targetCount", target.size());
		output.put("added", merge.added);
		output.put("existing", merge.existing);
		output.put("updated", merge.updated);
		output.put("removed", merge.removed);
		output.put("conflicts", merge.conflicts);
		output.put("changed", merge.changed());
		return output;
	}

	private static Map<String, Object> fileSetPreview(
			JsonArray source,
			JsonArray target,
			String mode,
			String keyField
	) {
		Map<String, JsonObject> sourceByKey = fileEntriesByKey(source, keyField);
		Map<String, JsonObject> targetByKey = fileEntriesByKey(target, keyField);
		int added = 0;
		int existing = 0;
		int updated = 0;
		int removed = 0;
		int conflicts = 0;
		for (Map.Entry<String, JsonObject> entry : sourceByKey.entrySet()) {
			JsonObject sourceEntry = entry.getValue();
			JsonObject targetEntry = targetByKey.get(entry.getKey());
			if (targetEntry == null) {
				added++;
			} else if (fileEntriesEqual(sourceEntry, targetEntry, keyField)) {
				existing++;
			} else if ("replace".equals(mode) && !entryProtected(targetEntry)) {
				updated++;
			} else {
				existing++;
				conflicts++;
			}
		}
		if ("replace".equals(mode)) {
			for (Map.Entry<String, JsonObject> entry : targetByKey.entrySet()) {
				if (!sourceByKey.containsKey(entry.getKey()) && !entryProtected(entry.getValue())) {
					removed++;
				}
			}
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("sourceCount", source.size());
		output.put("targetCount", target.size());
		output.put("added", added);
		output.put("existing", existing);
		output.put("updated", updated);
		output.put("removed", removed);
		output.put("conflicts", conflicts);
		output.put("changed", added > 0 || updated > 0 || removed > 0);
		return output;
	}

	private static Map<String, JsonObject> fileEntriesByKey(JsonArray entries, String keyField) {
		Map<String, JsonObject> output = new LinkedHashMap<>();
		for (JsonElement element : entries) {
			if (!element.isJsonObject()) continue;
			JsonObject entry = element.getAsJsonObject();
			String key = jsonString(entry.get(keyField)).toLowerCase(java.util.Locale.ROOT);
			if (!key.isBlank()) output.put(key, entry);
		}
		return output;
	}

	private static boolean fileEntriesEqual(JsonObject left, JsonObject right, String keyField) {
		return jsonString(left.get("name")).equalsIgnoreCase(jsonString(right.get("name")))
				&& jsonString(left.get("size")).equals(jsonString(right.get("size")))
				&& (keyField.equals("family") || left.equals(right));
	}

	private static boolean entryProtected(JsonObject entry) {
		return entry.has("protected") && entry.get("protected").isJsonPrimitive()
				&& entry.get("protected").getAsBoolean();
	}

	private static Map<String, Object> permissionPreview(
			AccessSnapshot source,
			AccessSnapshot target,
			String mode,
			AccessSelection selection
	) {
		int added = 0;
		int updated = 0;
		int removed = 0;
		int existing = 0;
		int conflicts = 0;
		if (selection.selective && "replace".equals(mode)) {
			for (Map.Entry<String, String> entry : source.mcdrPermissions.entrySet()) {
				String targetLevel = findPermissionLevelIgnoreCase(target.mcdrPermissions, entry.getKey());
				if (targetLevel == null) added++;
				else if (!targetLevel.equals(entry.getValue())) updated++;
				else existing++;
			}
			for (Map.Entry<String, String> entry : target.mcdrPermissions.entrySet()) {
				if (selection.matchesName(entry.getKey())
						&& findPermissionLevelIgnoreCase(source.mcdrPermissions, entry.getKey()) == null) {
					removed++;
				}
			}
		} else if ("replace".equals(mode)) {
			for (Map.Entry<String, String> entry : source.mcdrPermissions.entrySet()) {
				String targetLevel = findPermissionLevelIgnoreCase(target.mcdrPermissions, entry.getKey());
				if (targetLevel == null) added++;
				else if (!targetLevel.equals(entry.getValue())) updated++;
				else existing++;
			}
			for (String targetPlayer : target.mcdrPermissions.keySet()) {
				if (findPermissionLevelIgnoreCase(source.mcdrPermissions, targetPlayer) == null) removed++;
			}
		} else {
			for (Map.Entry<String, String> entry : source.mcdrPermissions.entrySet()) {
				String targetLevel = findPermissionLevelIgnoreCase(target.mcdrPermissions, entry.getKey());
				if (targetLevel == null) added++;
				else {
					existing++;
					if (!targetLevel.equals(entry.getValue())) conflicts++;
				}
			}
		}
		boolean defaultChanged = !selection.selective
				&& "replace".equals(mode)
				&& !source.defaultPermission.equals(target.defaultPermission);
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("sourceCount", source.mcdrPermissions.size());
		output.put("targetCount", target.mcdrPermissions.size());
		output.put("added", added);
		output.put("existing", existing);
		output.put("updated", updated);
		output.put("removed", removed);
		output.put("conflicts", conflicts);
		output.put("defaultPermissionBefore", target.defaultPermission);
		output.put("defaultPermissionAfter", source.defaultPermission);
		output.put("defaultChanged", defaultChanged);
		output.put("changed", added > 0 || updated > 0 || removed > 0 || defaultChanged);
		return output;
	}

	private static String findPermissionLevelIgnoreCase(Map<String, String> map, String player) {
		for (Map.Entry<String, String> entry : map.entrySet()) {
			if (entry.getKey().equalsIgnoreCase(player)) return entry.getValue();
		}
		return null;
	}

	private static AccessMerge mergeAccessEntries(
			JsonArray target,
			JsonArray source,
			String mode,
			AccessSelection selection
	) {
		AccessMerge merge = new AccessMerge();
		merge.entries = new JsonArray();
		if ("replace".equals(mode)) {
			for (JsonElement targetElement : target) {
				if (!targetElement.isJsonObject()) continue;
				JsonObject targetEntry = targetElement.getAsJsonObject();
				if (selection.selective && !selection.matchesEntry(targetEntry)) {
					merge.entries.add(targetEntry.deepCopy());
					continue;
				}
				if (findAccessEntry(source, targetEntry) == null) merge.removed++;
			}
			for (JsonElement sourceElement : source) {
				if (!sourceElement.isJsonObject()) continue;
				JsonObject sourceEntry = sourceElement.getAsJsonObject();
				merge.entries.add(sourceEntry.deepCopy());
				JsonObject match = findAccessEntry(target, sourceEntry);
				if (match == null) merge.added++;
				else if (match.equals(sourceEntry)) merge.existing++;
				else merge.updated++;
			}
		} else {
			for (JsonElement targetElement : target) {
				if (targetElement.isJsonObject()) {
					merge.entries.add(targetElement.getAsJsonObject().deepCopy());
				}
			}
			for (JsonElement sourceElement : source) {
				if (!sourceElement.isJsonObject()) continue;
				JsonObject sourceEntry = sourceElement.getAsJsonObject();
				JsonObject match = findAccessEntry(target, sourceEntry);
				if (match == null) {
					merge.entries.add(sourceEntry.deepCopy());
					merge.added++;
				} else {
					merge.existing++;
					if (!match.equals(sourceEntry)) merge.conflicts++;
				}
			}
		}
		return merge;
	}

	private static JsonObject findAccessEntry(JsonArray entries, JsonObject candidate) {
		String uuid = jsonString(candidate.get("uuid")).trim().toLowerCase(java.util.Locale.ROOT);
		String name = jsonString(candidate.get("name")).trim().toLowerCase(java.util.Locale.ROOT);
		for (JsonElement element : entries) {
			if (!element.isJsonObject()) continue;
			JsonObject entry = element.getAsJsonObject();
			String entryUuid = jsonString(entry.get("uuid")).trim().toLowerCase(java.util.Locale.ROOT);
			String entryName = jsonString(entry.get("name")).trim().toLowerCase(java.util.Locale.ROOT);
			if ((!uuid.isBlank() && uuid.equals(entryUuid))
					|| (!name.isBlank() && name.equals(entryName))) {
				return entry;
			}
		}
		return null;
	}

	private void applyAccessChanges(
			InstanceRecord sourceRecord,
			InstanceRecord target,
			AccessSnapshot source,
			AccessSnapshot targetSnapshot,
			List<String> sections,
			String mode,
			AccessSelection selection,
			Path backupDir
	) throws IOException {
		Path serverDir = resolveInsideRoot(target.serverDirectory);
		if (sections.contains("whitelist")) {
			AccessMerge merge = mergeAccessEntries(
					targetSnapshot.whitelist, source.whitelist, mode, selection
			);
			if (merge.changed()) writeJsonArrayFile(serverDir.resolve("whitelist.json"), merge.entries);
		}
		if (sections.contains("operators")) {
			AccessMerge merge = mergeAccessEntries(
					targetSnapshot.operators, source.operators, mode, selection
			);
			if (merge.changed()) writeJsonArrayFile(serverDir.resolve("ops.json"), merge.entries);
		}
		if (sections.contains("bannedPlayers")) {
			AccessMerge merge = mergeAccessEntries(
					targetSnapshot.bannedPlayers, source.bannedPlayers, mode, selection
			);
			if (merge.changed()) writeJsonArrayFile(serverDir.resolve("banned-players.json"), merge.entries);
		}
		if (sections.contains("mcdrPermissions")) {
			String nextDefault = !selection.selective && "replace".equals(mode)
					? source.defaultPermission
					: targetSnapshot.defaultPermission;
			Map<String, String> nextPlayers = new LinkedHashMap<>(targetSnapshot.mcdrPermissions);
			if (selection.selective) {
				if ("replace".equals(mode)) {
					nextPlayers.entrySet().removeIf(entry -> selection.matchesName(entry.getKey()));
				}
				for (Map.Entry<String, String> entry : source.mcdrPermissions.entrySet()) {
					String existingLevel = findPermissionLevelIgnoreCase(nextPlayers, entry.getKey());
					if ("replace".equals(mode) || existingLevel == null) {
						nextPlayers.put(entry.getKey(), entry.getValue());
					}
				}
			} else if ("replace".equals(mode)) {
				nextPlayers = new LinkedHashMap<>(source.mcdrPermissions);
			} else {
				for (Map.Entry<String, String> entry : source.mcdrPermissions.entrySet()) {
					if (findPermissionLevelIgnoreCase(nextPlayers, entry.getKey()) == null) {
						nextPlayers.put(entry.getKey(), entry.getValue());
					}
				}
			}
			if (!nextDefault.equals(targetSnapshot.defaultPermission)
					|| !nextPlayers.equals(targetSnapshot.mcdrPermissions)) {
				writeMcdrPermissions(targetSnapshot.permissionsPath, nextDefault, nextPlayers);
			}
		}
		if (sections.contains("serverSwitches")) {
			Path propertiesFile = serverDir.resolve("server.properties");
			String current = Files.isRegularFile(propertiesFile)
					? Files.readString(propertiesFile, StandardCharsets.ISO_8859_1)
					: "";
			String next = current;
			next = updateServerProperty(next, "white-list", Boolean.toString(source.whitelistEnabled));
			next = updateServerProperty(next, "enforce-whitelist", Boolean.toString(source.enforceWhitelist));
			next = updateServerProperty(next, "online-mode", Boolean.toString(source.onlineMode));
			if (!next.equals(current)) {
				Path temp = propertiesFile.resolveSibling("server.properties.primebackup-sync.tmp");
				Files.writeString(temp, next, StandardCharsets.ISO_8859_1);
				Files.move(temp, propertiesFile, StandardCopyOption.REPLACE_EXISTING);
			}
		}
		if (sections.contains("fabricMods")) {
			syncFabricMods(sourceRecord, target, source.fabricMods, mode, backupDir);
		}
		if (sections.contains("mcdrPlugins")) {
			syncMcdrPlugins(sourceRecord, target, source.mcdrPlugins, mode, backupDir);
		}
	}

	private void syncFabricMods(
			InstanceRecord sourceRecord,
			InstanceRecord targetRecord,
			JsonArray sourceMods,
			String mode,
			Path backupDir
	) throws IOException {
		Path sourceDir = resolveInsideRoot(sourceRecord.serverDirectory).resolve("mods");
		Path targetDir = resolveInsideRoot(targetRecord.serverDirectory).resolve("mods");
		Files.createDirectories(targetDir);
		Map<String, JsonObject> sourceByFamily = fileEntriesByKey(sourceMods, "family");
		Map<String, JsonObject> targetByFamily = fileEntriesByKey(
				scanFabricMods(targetDir), "family"
		);
		if ("replace".equals(mode)) {
			for (Map.Entry<String, JsonObject> entry : targetByFamily.entrySet()) {
				if (sourceByFamily.containsKey(entry.getKey()) || entryProtected(entry.getValue())) continue;
				String fileName = jsonString(entry.getValue().get("name"));
				Path targetFile = targetDir.resolve(fileName).normalize();
				if (!targetFile.startsWith(targetDir)) continue;
				if (Files.isRegularFile(targetFile)) {
					backupPath(targetFile, backupDir.resolve("mods").resolve(fileName));
					Files.deleteIfExists(targetFile);
				}
			}
		}
		for (Map.Entry<String, JsonObject> entry : sourceByFamily.entrySet()) {
			JsonObject sourceEntry = entry.getValue();
			String sourceName = jsonString(sourceEntry.get("name"));
			JsonObject existing = targetByFamily.get(entry.getKey());
			if (existing != null) {
				if (!"replace".equals(mode) || entryProtected(existing)) continue;
				if (fileEntriesEqual(sourceEntry, existing, "family")) continue;
				String existingName = jsonString(existing.get("name"));
				Path existingFile = targetDir.resolve(existingName).normalize();
				if (existingFile.startsWith(targetDir) && Files.isRegularFile(existingFile)) {
					backupPath(existingFile, backupDir.resolve("mods").resolve(existingName));
					Files.deleteIfExists(existingFile);
				}
			}
			Path sourceFile = sourceDir.resolve(sourceName).normalize();
			Path targetFile = targetDir.resolve(sourceName).normalize();
			if (sourceFile.startsWith(sourceDir) && targetFile.startsWith(targetDir)
					&& Files.isRegularFile(sourceFile)) {
				copyPath(sourceFile, targetFile);
			}
		}
	}

	private void syncMcdrPlugins(
			InstanceRecord sourceRecord,
			InstanceRecord targetRecord,
			JsonArray sourcePlugins,
			String mode,
			Path backupDir
	) throws IOException {
		Path sourceDir = resolveInsideRoot(sourceRecord.workspaceDirectory)
				.resolve("mcdr").resolve("plugins");
		Path targetDir = resolveInsideRoot(targetRecord.workspaceDirectory)
				.resolve("mcdr").resolve("plugins");
		Files.createDirectories(targetDir);
		Map<String, JsonObject> sourceByName = fileEntriesByKey(sourcePlugins, "name");
		Map<String, JsonObject> targetByName = fileEntriesByKey(
				scanMcdrPlugins(targetDir), "name"
		);
		if ("replace".equals(mode)) {
			for (Map.Entry<String, JsonObject> entry : targetByName.entrySet()) {
				if (sourceByName.containsKey(entry.getKey()) || entryProtected(entry.getValue())) continue;
				String name = jsonString(entry.getValue().get("name"));
				Path targetPath = targetDir.resolve(name).normalize();
				if (!targetPath.startsWith(targetDir)) continue;
				backupPath(targetPath, backupDir.resolve("plugins").resolve(name));
				deleteTree(targetPath);
			}
		}
		for (Map.Entry<String, JsonObject> entry : sourceByName.entrySet()) {
			JsonObject sourceEntry = entry.getValue();
			String name = jsonString(sourceEntry.get("name"));
			JsonObject existing = targetByName.get(entry.getKey());
			if (existing != null) {
				if (!"replace".equals(mode) || entryProtected(existing)) continue;
				if (fileEntriesEqual(sourceEntry, existing, "name")) continue;
				Path existingPath = targetDir.resolve(name).normalize();
				if (existingPath.startsWith(targetDir)) {
					backupPath(existingPath, backupDir.resolve("plugins").resolve(name));
					deleteTree(existingPath);
				}
			}
			Path sourcePath = sourceDir.resolve(name).normalize();
			Path targetPath = targetDir.resolve(name).normalize();
			if (sourcePath.startsWith(sourceDir) && targetPath.startsWith(targetDir)
					&& Files.exists(sourcePath)) {
				copyPath(sourcePath, targetPath);
			}
		}
	}

	private void backupAccessFiles(InstanceRecord record, AccessSnapshot snapshot, Path backupDir)
			throws IOException {
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		Files.createDirectories(backupDir);
		for (String fileName : List.of("whitelist.json", "ops.json", "banned-players.json", "server.properties")) {
			Path source = serverDir.resolve(fileName);
			if (Files.isRegularFile(source)) {
				Files.copy(source, backupDir.resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
			}
		}
		if (Files.isRegularFile(snapshot.permissionsPath)) {
			Files.copy(
					snapshot.permissionsPath,
					backupDir.resolve("mcdr-permissions.yml"),
					StandardCopyOption.REPLACE_EXISTING
			);
		}
	}

	private static void copyPath(Path source, Path target) throws IOException {
		if (Files.isDirectory(source)) {
			Files.walkFileTree(source, new SimpleFileVisitor<>() {
				@Override
				public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
					Path destination = target.resolve(source.relativize(dir).toString()).normalize();
					Files.createDirectories(destination);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
					Path destination = target.resolve(source.relativize(file).toString()).normalize();
					Files.createDirectories(destination.getParent());
					Files.copy(
							file,
							destination,
							StandardCopyOption.REPLACE_EXISTING,
							StandardCopyOption.COPY_ATTRIBUTES
					);
					return FileVisitResult.CONTINUE;
				}
			});
			return;
		}
		Files.createDirectories(target.getParent());
		Files.copy(
				source,
				target,
				StandardCopyOption.REPLACE_EXISTING,
				StandardCopyOption.COPY_ATTRIBUTES
		);
	}

	private static void backupPath(Path source, Path backupTarget) throws IOException {
		if (!Files.exists(source) || !Files.exists(backupTarget)) {
			copyPath(source, backupTarget);
		}
	}

	private static List<String> stringList(Object value) {
		List<String> output = new ArrayList<>();
		if (value instanceof List<?> list) {
			for (Object item : list) {
				if (item != null) {
					String text = String.valueOf(item).trim();
					if (!text.isEmpty()) output.add(text);
				}
			}
		} else if (value instanceof String text) {
			for (String item : text.split(",")) {
				if (!item.trim().isEmpty()) output.add(item.trim());
			}
		}
		return output;
	}

	private static Map<String, Object> jsonObjectToMap(JsonObject object) {
		@SuppressWarnings("unchecked")
		Map<String, Object> map = GSON.fromJson(object, LinkedHashMap.class);
		return map == null ? new LinkedHashMap<>() : map;
	}

	private static final class AccessMerge {
		JsonArray entries = new JsonArray();
		int added;
		int existing;
		int updated;
		int removed;
		int conflicts;

		boolean changed() {
			return added > 0 || updated > 0 || removed > 0;
		}
	}

	Map<String, Object> configureVelocity(Map<String, Object> body) throws IOException {
		Map<String, Object> output = velocity.configure(body, velocityBackends(), reservedNonProxyPorts());
		syncVelocityConfig();
		return output;
	}

	synchronized Map<String, Object> velocityAction(Map<String, Object> body)
			throws IOException, InterruptedException {
		String action = stringValue(body.get("action")).trim().toLowerCase(java.util.Locale.ROOT);
		if (action.isBlank()) {
			throw new IllegalArgumentException("Velocity 操作不能为空");
		}
		return switch (action) {
			case "download" -> {
				Map<String, Object> result = velocity.installLatest(velocityBackends(), reservedNonProxyPorts());
				result.put("action", action);
				yield result;
			}
			case "start" -> {
				Map<String, Object> result = velocity.start(velocityBackends(), reservedNonProxyPorts());
				result.put("action", action);
				yield result;
			}
			case "stop" -> {
				Map<String, Object> result = velocity.stop(velocityBackends(), reservedNonProxyPorts());
				result.put("action", action);
				yield result;
			}
			case "restart" -> {
				Map<String, Object> result = velocity.restart(velocityBackends(), reservedNonProxyPorts());
				result.put("action", action);
				yield result;
			}
			case "sync" -> {
				syncVelocityConfig();
				Map<String, Object> result = new LinkedHashMap<>(velocityStatus());
				result.put("action", action);
				result.put("accepted", true);
				result.put("message", "Velocity 配置已根据当前实例列表刷新");
				yield result;
			}
			case "install_backend_mods" -> installBackendProxyMods();
			case "prepare_backends" -> prepareBackendForwarding(body);
			default -> throw new IllegalArgumentException("不支持的 Velocity 操作：" + action);
		};
	}

	private Map<String, Object> installBackendProxyMods() {
		List<Map<String, Object>> results = new ArrayList<>();
		int installed = 0;
		int already = 0;
		int failed = 0;
		for (InstanceRecord record : snapshotRecords()) {
			if (!record.enabled) continue;
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("id", record.id);
			item.put("name", record.name);
			try {
				Path serverDir = resolveInsideRoot(record.serverDirectory);
				Path existing = findFabricProxyMod(serverDir);
				if (existing != null) {
					already++;
					item.put("ok", true);
					item.put("installed", false);
					item.put("file", existing.getFileName().toString());
					item.put("message", "已安装，未覆盖");
				} else {
					FabricProxyRelease release = resolveFabricProxyRelease(instanceMinecraftVersion(record));
					Path mods = serverDir.resolve("mods");
					Files.createDirectories(mods);
					Path target = mods.resolve(release.filename());
					Path temp = mods.resolve(".fabricproxy-lite.download");
					downloadFabricProxyMod(release, temp);
					Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
					installed++;
					item.put("ok", true);
					item.put("installed", true);
					item.put("file", release.filename());
					item.put("version", release.version());
					item.put("message", "已下载并校验 " + release.filename());
				}
			} catch (Exception e) {
				failed++;
				item.put("ok", false);
				item.put("installed", false);
				item.put("error", rootMessage(e));
			}
			results.add(item);
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("action", "install_backend_mods");
		output.put("ok", failed == 0);
		output.put("installed", installed);
		output.put("alreadyInstalled", already);
		output.put("failed", failed);
		output.put("results", results);
		output.put("message", failed == 0
				? "FabricProxy-Lite 准备完成：新安装 " + installed + " 个，已存在 " + already + " 个"
				: "部分实例安装失败：" + failed + " 个；请查看列表详情");
		return output;
	}

	private Map<String, Object> prepareBackendForwarding(Map<String, Object> body) throws IOException {
		boolean restrictLoopback = boolValue(body.get("restrictLoopback"), false);
		String secret = velocity.forwardingSecret();
		List<Map<String, Object>> results = new ArrayList<>();
		int changed = 0;
		for (InstanceRecord record : snapshotRecords()) {
			if (!record.enabled) continue;
			Path serverDir = resolveInsideRoot(record.serverDirectory);
			Path config = serverDir.resolve("config").resolve("FabricProxy-Lite.toml");
			Files.createDirectories(config.getParent());
			String before = Files.isRegularFile(config)
					? Files.readString(config, StandardCharsets.UTF_8)
					: "";
			String after = updateFabricProxyConfig(before, secret);
			boolean configChanged = !after.equals(before);
			if (configChanged) {
				if (Files.isRegularFile(config)) {
					Path backup = config.resolveSibling("FabricProxy-Lite.toml.pre-velocity.bak");
					if (!Files.exists(backup)) {
						Files.copy(config, backup, StandardCopyOption.COPY_ATTRIBUTES);
					}
				}
				Files.writeString(config, after, StandardCharsets.UTF_8);
				changed++;
			}

			boolean serverPropertiesChanged = false;
			if (restrictLoopback) {
				Path serverProperties = serverDir.resolve("server.properties");
				if (Files.isRegularFile(serverProperties)) {
					String propertiesBefore = Files.readString(serverProperties, StandardCharsets.ISO_8859_1);
					String propertiesAfter = updateServerProperty(propertiesBefore, "server-ip", "127.0.0.1");
					if (!propertiesAfter.equals(propertiesBefore)) {
						Path backup = serverProperties.resolveSibling("server.properties.pre-velocity.bak");
						if (!Files.exists(backup)) {
							Files.copy(serverProperties, backup, StandardCopyOption.COPY_ATTRIBUTES);
						}
						Files.writeString(serverProperties, propertiesAfter, StandardCharsets.ISO_8859_1);
						serverPropertiesChanged = true;
						changed++;
					}
				}
			}

			Map<String, Object> item = new LinkedHashMap<>();
			item.put("id", record.id);
			item.put("name", record.name);
			item.put("forwardingConfigChanged", configChanged);
			item.put("serverPropertiesChanged", serverPropertiesChanged);
			item.put("hasFabricProxyMod", findFabricProxyMod(serverDir) != null);
			results.add(item);
		}
		syncVelocityConfig();

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("action", "prepare_backends");
		output.put("changed", changed);
		output.put("restrictLoopback", restrictLoopback);
		output.put("results", results);
		output.put("message", changed == 0
				? "后端转发配置已是最新，没有覆盖任何文件"
				: "后端代理转发配置已更新并保留备份；请重启对应 Minecraft 实例后生效");
		return output;
	}

	private List<VelocityProxyManager.Backend> velocityBackends() {
		List<VelocityProxyManager.Backend> backends = new ArrayList<>();
		for (InstanceRecord record : snapshotRecords()) {
			if (!record.enabled) continue;
			Path serverDir = resolveInsideRoot(record.serverDirectory);
			String serverIp = property(serverDir.resolve("server.properties"), "server-ip", "");
			String contactHost = serverContactHost(serverIp);
			Path proxyMod = findFabricProxyMod(serverDir);
			boolean onlineMode = Boolean.parseBoolean(
					property(serverDir.resolve("server.properties"), "online-mode", "true")
			);
			backends.add(new VelocityProxyManager.Backend(
					record.id,
					record.name,
					contactHost,
					effectiveGamePort(record),
					record.primary,
					proxyMod != null,
					proxyMod == null ? "" : proxyMod.getFileName().toString(),
					onlineMode,
					serverIp
			));
		}
		return backends;
	}

	private static String serverContactHost(String serverIp) {
		String ip = serverIp == null ? "" : serverIp.trim();
		if (ip.isBlank() || ip.equals("0.0.0.0")) return "127.0.0.1";
		if (ip.equals("::") || ip.equals("[::]")) return "[::1]";
		if (ip.contains(":") && !ip.startsWith("[")) return "[" + ip + "]";
		return ip;
	}

	private void syncVelocityConfig() {
		try {
			velocity.syncConfig(velocityBackends());
		} catch (IOException e) {
			appendControlError("velocity", e);
		}
	}

	private String instanceMinecraftVersion(InstanceRecord record) {
		if (record.primary) return rootConfig.minecraftVersion();
		return property(
				resolveInsideRoot(record.configPath),
				"minecraftVersion",
				rootConfig.minecraftVersion()
		);
	}

	private FabricProxyRelease resolveFabricProxyRelease(String minecraftVersion)
			throws IOException, InterruptedException {
		String version = minecraftVersion == null || minecraftVersion.isBlank()
				? "26.3"
				: minecraftVersion.trim();
		CachedFabricProxyRelease cached = fabricProxyCache.get(version);
		long now = System.currentTimeMillis();
		if (cached != null && cached.expiresAt() > now) {
			return cached.release();
		}

		HttpRequest request = HttpRequest.newBuilder(URI.create(FABRICPROXY_MODRINTH_URL))
				.timeout(Duration.ofSeconds(25))
				.header("Accept", "application/json")
				.header("User-Agent", "PrimeBackupPorting/" + ManagerMain.VERSION)
				.GET()
				.build();
		HttpResponse<String> response = networkHttp.send(
				request,
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
		);
		if (response.statusCode() < 200 || response.statusCode() >= 300) {
			throw new IOException("Modrinth API 返回 HTTP " + response.statusCode());
		}
		JsonArray versions;
		try {
			versions = JsonParser.parseString(response.body()).getAsJsonArray();
		} catch (Exception e) {
			throw new IOException("Modrinth API 返回了无效 JSON", e);
		}
		FabricProxyRelease release = null;
		FabricProxyRelease fallback = null;
		for (JsonElement element : versions) {
			if (!element.isJsonObject()) continue;
			JsonObject item = element.getAsJsonObject();
			if (!"listed".equals(jsonString(item.get("status")))) continue;
			if (!jsonArrayContains(item.getAsJsonArray("loaders"), "fabric")) continue;
			if (!jsonArrayContains(item.getAsJsonArray("game_versions"), version)) continue;
			JsonObject file = primaryModrinthFile(item);
			if (file == null) continue;
			String url = jsonString(file.get("url"));
			String filename = jsonString(file.get("filename"));
			long size = longValue(file.get("size"), 0);
			String sha512 = "";
			if (file.has("hashes") && file.get("hashes").isJsonObject()) {
				sha512 = jsonString(file.getAsJsonObject("hashes").get("sha512"));
			}
			if (!filename.matches("[A-Za-z0-9._+-]+\\.jar") || size <= 0 || size > MAX_PROXY_MOD_BYTES
					|| sha512.isBlank() || !isAllowedModrinthUrl(url)) {
				continue;
			}
			FabricProxyRelease candidate = new FabricProxyRelease(
					jsonString(item.get("version_number")),
					filename,
					url,
					sha512,
					size
			);
			if ("release".equalsIgnoreCase(jsonString(item.get("version_type")))) {
				release = candidate;
				break;
			}
			if (fallback == null) fallback = candidate;
		}
		if (release == null) release = fallback;
		if (release == null) {
			throw new IOException("Modrinth 未提供适配 Minecraft " + version + " 的 FabricProxy-Lite");
		}
		fabricProxyCache.put(version, new CachedFabricProxyRelease(release, now + 10L * 60L * 1000L));
		return release;
	}

	private void downloadFabricProxyMod(FabricProxyRelease release, Path target)
			throws IOException, InterruptedException {
		if (!isAllowedModrinthUrl(release.url())) {
			throw new IOException("FabricProxy-Lite 下载地址不在允许的 Modrinth CDN 范围内");
		}
		HttpRequest request = HttpRequest.newBuilder(URI.create(release.url()))
				.timeout(Duration.ofMinutes(2))
				.header("User-Agent", "PrimeBackupPorting/" + ManagerMain.VERSION)
				.GET()
				.build();
		HttpResponse<InputStream> response = networkHttp.send(
				request,
				HttpResponse.BodyHandlers.ofInputStream()
		);
		if (response.statusCode() < 200 || response.statusCode() >= 300) {
			throw new IOException("FabricProxy-Lite 下载返回 HTTP " + response.statusCode());
		}
		MessageDigest digest = sha512Digest();
		long total = 0;
		Files.createDirectories(target.getParent());
		try (InputStream input = response.body();
				OutputStream output = Files.newOutputStream(
						target,
						StandardOpenOption.CREATE,
						StandardOpenOption.TRUNCATE_EXISTING,
						StandardOpenOption.WRITE
				)) {
			byte[] buffer = new byte[32 * 1024];
			int read;
			while ((read = input.read(buffer)) >= 0) {
				if (read == 0) continue;
				total += read;
				if (total > MAX_PROXY_MOD_BYTES || total > release.size()) {
					throw new IOException("FabricProxy-Lite 下载大小超出预期");
				}
				digest.update(buffer, 0, read);
				output.write(buffer, 0, read);
			}
		}
		if (total != release.size()) {
			Files.deleteIfExists(target);
			throw new IOException("FabricProxy-Lite 下载大小不匹配");
		}
		String actual = HexFormat.of().formatHex(digest.digest());
		if (!actual.equalsIgnoreCase(release.sha512())) {
			Files.deleteIfExists(target);
			throw new IOException("FabricProxy-Lite SHA-512 校验失败");
		}
	}

	private static boolean isAllowedModrinthUrl(String url) {
		try {
			URI uri = URI.create(url);
			String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
			return "https".equalsIgnoreCase(uri.getScheme())
					&& (host.equals("cdn.modrinth.com") || host.equals("cdn-raw.modrinth.com"));
		} catch (Exception ignored) {
			return false;
		}
	}

	private static JsonObject primaryModrinthFile(JsonObject version) {
		if (!version.has("files") || !version.get("files").isJsonArray()) return null;
		JsonArray files = version.getAsJsonArray("files");
		JsonObject first = null;
		for (JsonElement fileElement : files) {
			if (!fileElement.isJsonObject()) continue;
			JsonObject file = fileElement.getAsJsonObject();
			if (first == null) first = file;
			if (file.has("primary") && file.get("primary").getAsBoolean()) return file;
		}
		return first;
	}

	private static boolean jsonArrayContains(JsonArray array, String expected) {
		if (array == null) return false;
		for (JsonElement item : array) {
			if (item.isJsonPrimitive() && expected.equalsIgnoreCase(item.getAsString())) {
				return true;
			}
		}
		return false;
	}

	private static MessageDigest sha512Digest() {
		try {
			return MessageDigest.getInstance("SHA-512");
		} catch (Exception e) {
			throw new IllegalStateException("SHA-512 不可用", e);
		}
	}

	private static Path findFabricProxyMod(Path serverDir) {
		Path mods = serverDir.resolve("mods");
		if (!Files.isDirectory(mods)) return null;
		try (var stream = Files.list(mods)) {
			return stream
					.filter(Files::isRegularFile)
					.filter(path -> {
						String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
						return name.endsWith(".jar")
								&& (name.contains("fabricproxy-lite") || name.contains("fabricproxylite"));
					})
					.max(Comparator.comparingLong(path -> path.toFile().lastModified()))
					.orElse(null);
		} catch (IOException ignored) {
			return null;
		}
	}

	private static String updateFabricProxyConfig(String existing, String secret) {
		String content = existing == null ? "" : existing;
		content = upsertTomlKey(content, "hackOnlineMode", "true");
		content = upsertTomlKey(content, "hackEarlySend", "false");
		content = upsertTomlKey(content, "hackMessageChain", "true");
		content = upsertTomlKey(
				content,
				"disconnectMessage",
				"\"This server requires you to connect with Velocity.\""
		);
		content = upsertTomlKey(content, "secret", "\"" + secret.replace("\"", "\\\"") + "\"");
		if (!content.endsWith("\n")) content += "\n";
		return content;
	}

	private static String upsertTomlKey(String content, String key, String valueLiteral) {
		String lineToWrite = key + " = " + valueLiteral;
		List<String> lines = new ArrayList<>();
		if (content != null && !content.isEmpty()) {
			lines.addAll(List.of(content.split("\\r?\\n", -1)));
		}
		boolean replaced = false;
		for (int i = 0; i < lines.size(); i++) {
			String trimmed = lines.get(i).trim();
			if (trimmed.startsWith(key + " ") || trimmed.startsWith(key + "=")) {
				int equals = trimmed.indexOf('=');
				if (equals > 0 && trimmed.substring(0, equals).trim().equals(key)) {
					lines.set(i, lineToWrite);
					replaced = true;
					break;
				}
			}
		}
		if (!replaced) {
			while (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
				lines.remove(lines.size() - 1);
			}
			lines.add(lineToWrite);
		}
		return String.join("\n", lines).replaceAll("\\n+$", "") + "\n";
	}

	private static String updateServerProperty(String content, String key, String value) {
		List<String> lines = new ArrayList<>(List.of(content.split("\\r?\\n", -1)));
		boolean replaced = false;
		for (int i = 0; i < lines.size(); i++) {
			String raw = lines.get(i);
			String trimmed = raw.trim();
			if (trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
			int equals = trimmed.indexOf('=');
			if (equals <= 0) continue;
			if (trimmed.substring(0, equals).trim().equals(key)) {
				lines.set(i, key + "=" + value);
				replaced = true;
				break;
			}
		}
		if (!replaced) lines.add(key + "=" + value);
		return String.join("\n", lines);
	}

	Map<String, Object> restartControlCenterAsync() throws IOException {
		if (!closing.compareAndSet(false, true)) {
			Map<String, Object> already = new LinkedHashMap<>();
			already.put("accepted", true);
			already.put("alreadyRestarting", true);
			already.put("message", "控制中心已在关闭或重启过程中");
			return already;
		}
		boolean velocityWasRunning = velocity.isRunning();
		try {
			if (velocityWasRunning) {
				velocity.markRestartRestore();
			}
			ManagerRestart.scheduleSelfRestart(
					rootConfig.path(),
					agentJar,
					initialRoot,
					controlRoot.resolve("logs"),
					controlRoot.resolve("control.pid"),
					true
			);
		} catch (IOException e) {
			closing.set(false);
			if (velocityWasRunning) {
				velocity.clearRestartRestore();
			}
			throw e;
		}
		Thread.ofVirtual().name("primebackup-control-self-restart").start(() -> {
			if (velocityWasRunning) {
				try {
					velocity.stop(velocityBackends(), reservedNonProxyPorts());
				} catch (Exception e) {
					appendControlError("velocity", e);
				}
			}
			try {
				Thread.sleep(250);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			ManagerMain.requestShutdown();
		});
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("restarting", true);
		output.put("preservedInstances", true);
		output.put("velocityRestored", velocityWasRunning);
		output.put("message", velocityWasRunning
				? "控制中心正在重启；Minecraft 与 MCDR 保持运行，Velocity 将在重启后恢复"
				: "控制中心正在重启；运行中的 Minecraft 与 MCDR 不会被停止");
		return output;
	}

	Map<String, Object> shutdownAllAsync() {
		if (closing.compareAndSet(false, true)) {
			Thread.ofVirtual().name("primebackup-control-shutdown").start(() -> {
				try {
					shutdownAll();
				} finally {
					ManagerMain.requestShutdown();
				}
			});
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("message", "正在安全停止所有实例并关闭控制中心");
		return output;
	}

	void proxyHttp(HttpExchange exchange, String instanceId) throws IOException, InterruptedException {
		InstanceRecord record = requireInstance(instanceId);
		String path = exchange.getRequestURI().getRawPath();
		if (path == null || path.isBlank()) path = "/";
		String rawQuery = exchange.getRequestURI().getRawQuery();
		URI target = URI.create("http://127.0.0.1:" + record.managerPort + path
				+ (rawQuery == null || rawQuery.isBlank() ? "" : "?" + rawQuery));
		byte[] requestBody = exchange.getRequestBody().readAllBytes();
		HttpRequest.Builder builder = HttpRequest.newBuilder(target)
				.timeout(CHILD_REQUEST_TIMEOUT)
				.header("X-PrimeBackup-Token", record.token)
				.header("Accept", "application/json");
		String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
		if (contentType != null && !contentType.isBlank()) {
			builder.header("Content-Type", contentType);
		}
		String method = exchange.getRequestMethod();
		if (method.equals("GET")) {
			builder.GET();
		} else {
			builder.method(method, requestBody.length == 0
					? HttpRequest.BodyPublishers.noBody()
					: HttpRequest.BodyPublishers.ofByteArray(requestBody));
		}
		HttpResponse<byte[]> response;
		try {
			response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
		} catch (IOException e) {
			sendJson(exchange, 502, Map.of(
					"error", "instance_unavailable",
					"message", "实例 " + record.name + " 的控制代理未运行，请先启动该实例"
			));
			return;
		}
		byte[] body = response.body();
		if (response.statusCode() == 401) {
			sendJson(exchange, 502, Map.of(
					"error", "instance_bridge_auth_failed",
					"message", "实例 " + record.name + " 的控制代理或 Bridge 认证不一致，请重启该实例代理；浏览器会话未被注销"
			));
			return;
		}
		Headers headers = exchange.getResponseHeaders();
		headers.set("Content-Type", response.headers().firstValue("Content-Type")
				.orElse("application/json; charset=utf-8"));
		applySecurityHeaders(headers);
		exchange.sendResponseHeaders(response.statusCode(), body.length);
		try (OutputStream output = exchange.getResponseBody()) {
			output.write(body);
		}
	}

	boolean hasInstance(String id) {
		return records.containsKey(id);
	}

	String defaultInstanceId() {
		return defaultInstanceId;
	}

	String resolveInstanceId(String requested) {
		if (requested != null && !requested.isBlank() && records.containsKey(requested)) {
			return requested;
		}
		if (defaultInstanceId != null && !defaultInstanceId.isBlank() && records.containsKey(defaultInstanceId)) {
			return defaultInstanceId;
		}
		return records.keySet().stream().findFirst().orElse("");
	}

	static boolean isInstanceScopedPath(String path) {
		return path.equals("/api/v1/status")
				|| path.equals("/api/v1/config")
				|| path.startsWith("/api/v1/config/")
				|| path.equals("/api/v1/setup/eula")
				|| path.startsWith("/api/v1/server/")
				|| path.equals("/api/v1/services/action")
				|| path.equals("/api/v1/logs")
				|| path.startsWith("/api/v1/runtime")
				|| path.startsWith("/api/v1/minecraft/")
				|| path.startsWith("/api/v1/ports")
				|| path.startsWith("/api/v1/backups")
				|| path.startsWith("/api/v1/pb/")
				|| path.startsWith("/api/v1/database/")
				|| path.startsWith("/api/v1/plugins")
				|| path.startsWith("/api/v1/players")
				|| path.startsWith("/api/v1/whitelist")
				|| path.startsWith("/api/v1/mcdr/")
				|| path.startsWith("/api/v1/mods")
				|| path.startsWith("/api/v1/commands/")
				|| path.startsWith("/api/v1/audit/")
				|| path.startsWith("/api/v1/messages")
				|| path.startsWith("/api/v1/attached/")
				|| path.startsWith("/api/v1/control/");
	}

	private Map<String, Object> startInstanceServices(InstanceRecord record) throws IOException, InterruptedException {
		if (!record.primary) {
			prepareInstanceComponents(record);
		}
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		if (effectiveServerJar(record) == null) {
			throw new IllegalStateException(
					"缺少 Fabric 服务端启动 JAR。请把服务端文件放入 "
							+ record.serverDirectory
							+ " 或点击“从主服补齐”后再启动"
			);
		}
		if (findFabricMod(serverDir) == null) {
			throw new IllegalStateException(
					"缺少 PrimeBackup Porting Fabric 模组。请把模组放入 mods/ 或点击“从主服补齐”后再启动"
			);
		}
		startChildManager(record);
		syncVelocityConfig();
		Map<String, Object> status = fetchInstanceStatus(record);
		if (Boolean.TRUE.equals(status.get("minecraftOnline"))
				|| Boolean.TRUE.equals(status.get("minecraftActive"))) {
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("accepted", true);
			output.put("id", record.id);
			output.put("externalRunning", true);
			output.put("message", "检测到 Minecraft 已由外部启动，未重复启动");
			return output;
		}
		HttpResponse<byte[]> response = childRequest(
				record, "POST", "/api/v1/services/action", "{\"action\":\"start_all\"}"
		);
		if (response.statusCode() >= 400) {
			throw new IllegalStateException(extractMessage(response.body(), "启动实例失败"));
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("id", record.id);
		output.put("message", "实例 " + record.name + " 启动请求已提交");
		return output;
	}

	private Map<String, Object> stopInstanceServices(InstanceRecord record) throws IOException, InterruptedException {
		if (!isManagerHealthy(record)) {
			return Map.of("accepted", true, "id", record.id, "message", "实例代理尚未运行");
		}
		HttpResponse<byte[]> response = childRequest(
				record, "POST", "/api/v1/services/action", "{\"action\":\"stop_all\"}"
		);
		if (response.statusCode() >= 400) {
			throw new IllegalStateException(extractMessage(response.body(), "停止实例失败"));
		}
		return Map.of("accepted", true, "id", record.id, "message", "实例 " + record.name + " 停止请求已提交");
	}

	private Map<String, Object> restartInstanceServices(InstanceRecord record)
			throws IOException, InterruptedException {
		startChildManager(record);
		HttpResponse<byte[]> response = childRequest(
				record, "POST", "/api/v1/services/action", "{\"action\":\"restart_all\"}"
		);
		if (response.statusCode() >= 400) {
			throw new IllegalStateException(extractMessage(response.body(), "重启实例失败"));
		}
		return Map.of("accepted", true, "id", record.id, "message", "实例 " + record.name + " 重启请求已提交");
	}

	private Map<String, Object> prepareInstanceComponents(InstanceRecord record) throws IOException {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("id", record.id);
		if (record.primary) {
			output.put("message", "当前就是主服核心实例，无需从其他实例补齐组件");
			output.put("copied", List.of());
			output.put("skipped", List.of());
			return output;
		}
		Path mainServer = rootConfig.serverDirectory().toAbsolutePath().normalize();
		Path targetServer = resolveInsideRoot(record.serverDirectory);
		List<String> copied = new ArrayList<>();
		List<String> skipped = new ArrayList<>();

		Path mainJar = rootConfig.serverJar();
		if (mainJar == null || !Files.isRegularFile(mainJar)) {
			mainJar = ManagerConfig.discoverServerJar(mainServer);
		}
		if (effectiveServerJar(record) != null) {
			skipped.add("目标实例已有 Fabric 服务端启动 JAR，未覆盖");
		} else if (mainJar == null) {
			skipped.add("主服未检测到已安装的 Fabric 服务端启动 JAR");
		} else if (copyIfMissing(mainJar, targetServer.resolve(mainJar.getFileName()))) {
			copied.add("服务端 JAR：" + mainJar.getFileName());
		}

		List<Path> mainMods = listModJars(mainServer.resolve("mods"));
		if (mainMods.isEmpty()) {
			skipped.add("主服 mods 目录未检测到可用的 Fabric 模组");
		} else {
			boolean foundPrimeBackup = false;
			Set<String> targetModFamilies = new LinkedHashSet<>();
			for (Path targetJar : listModJars(targetServer.resolve("mods"))) {
				targetModFamilies.add(modFamilyKey(targetJar.getFileName().toString()));
			}
			for (Path sourceMod : mainMods) {
				String fileName = sourceMod.getFileName().toString();
				if (fileName.toLowerCase(java.util.Locale.ROOT).contains("primebackup")) {
					foundPrimeBackup = true;
				}
				String family = modFamilyKey(fileName);
				if (targetModFamilies.contains(family)) {
					continue;
				}
				Path targetMod = targetServer.resolve("mods").resolve(fileName);
				if (copyIfMissing(sourceMod, targetMod)) {
					copied.add("Fabric 模组：" + fileName);
					targetModFamilies.add(family);
				}
			}
			if (!foundPrimeBackup) {
				skipped.add("主服 mods 目录未检测到 PrimeBackup Porting 模组");
			}
		}
		skipped.add("MCDR Bridge 与 Prime Backup 插件由实例首次启动自动准备");

		output.put("copied", copied);
		output.put("skipped", skipped);
		output.put("message", copied.isEmpty()
				? "未复制文件；已保留现有组件"
				: "已从主服补齐 " + copied.size() + " 个缺失组件，现有文件未覆盖");
		return output;
	}

	private static List<Path> listModJars(Path mods) {
		if (!Files.isDirectory(mods)) return List.of();
		try (var stream = Files.list(mods)) {
			return stream
					.filter(Files::isRegularFile)
					.filter(path -> path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar"))
					.sorted(Comparator.comparing(path -> path.getFileName().toString()))
					.toList();
		} catch (IOException ignored) {
			return List.of();
		}
	}

	private static String modFamilyKey(String fileName) {
		String stem = fileName.toLowerCase(java.util.Locale.ROOT);
		if (stem.endsWith(".jar")) stem = stem.substring(0, stem.length() - 4);
		java.util.regex.Matcher matcher = java.util.regex.Pattern
				.compile("^(.+?)-v?\\d+(?:[._+\\-].*)?$")
				.matcher(stem);
		return matcher.matches() ? matcher.group(1) : stem;
	}

	private static Path findFabricMod(Path serverDir) {
		Path mods = serverDir.resolve("mods");
		if (!Files.isDirectory(mods)) return null;
		try (var stream = Files.list(mods)) {
			return stream
					.filter(Files::isRegularFile)
					.filter(path -> {
						String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
						return name.endsWith(".jar") && name.contains("primebackup");
					})
					.max(Comparator.comparingLong(path -> path.toFile().lastModified()))
					.orElse(null);
		} catch (IOException ignored) {
			return null;
		}
	}

	private static boolean copyIfMissing(Path source, Path target) throws IOException {
		if (Files.exists(target)) return false;
		Files.createDirectories(target.getParent());
		Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES);
		return true;
	}

	private void startChildManager(InstanceRecord record) throws IOException {
		if (!record.enabled) {
			throw new IOException("实例已禁用：" + record.id);
		}
		synchronized (children) {
			ChildProcess current = children.get(record.id);
			if (isManagerHealthy(record)) return;
			if (current != null && current.process.isAlive()) {
				waitForHealth(record, 25_000L);
				return;
			}
			Path config = resolveInsideRoot(record.configPath);
			if (!Files.isRegularFile(config)) {
				throw new IOException("实例配置文件不存在：" + record.configPath);
			}
			Path logDir = controlRoot.resolve("logs").resolve("instances");
			Files.createDirectories(logDir);
			ProcessBuilder builder = new ProcessBuilder(
					javaExecutable(),
					"-Xms32M",
					"-Xmx256M",
					"-jar",
					agentJar.toString(),
					"--config",
					config.toString()
			);
			builder.directory(initialRoot.toFile());
			builder.redirectOutput(ProcessBuilder.Redirect.appendTo(
					logDir.resolve(record.id + ".out.log").toFile()
			));
			builder.redirectError(ProcessBuilder.Redirect.appendTo(
					logDir.resolve(record.id + ".err.log").toFile()
			));
			Process process = builder.start();
			ChildProcess child = new ChildProcess(record.id, process, System.currentTimeMillis());
			children.put(record.id, child);
			process.onExit().thenRun(() -> children.remove(record.id, child));
			waitForHealth(record, 30_000L);
		}
	}

	private void stopChildManager(InstanceRecord record) throws IOException, InterruptedException {
		if (isManagerHealthy(record)) {
			try {
				childRequest(record, "POST", "/api/v1/manager/shutdown", "{\"confirm\":\"shutdown\"}");
			} catch (IOException ignored) {
			}
		}
		ChildProcess child = children.get(record.id);
		if (child != null && child.process.isAlive()) {
			if (!child.process.waitFor(65, TimeUnit.SECONDS)) {
				child.process.destroy();
				if (!child.process.waitFor(5, TimeUnit.SECONDS)) {
					child.process.destroyForcibly();
				}
			}
			children.remove(record.id, child);
		}
	}

	private void shutdownAll() {
		velocity.clearRestartRestore();
		try {
			velocity.stop(velocityBackends(), reservedNonProxyPorts());
		} catch (Exception e) {
			appendControlError("velocity", e);
		}
		for (InstanceRecord record : snapshotRecords()) {
			try {
				stopChildManager(record);
			} catch (Exception e) {
				appendControlError(record.id, e);
			}
		}
	}

	private Map<String, Object> instanceSummary(InstanceRecord record) {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("id", record.id);
		output.put("name", record.name);
		output.put("role", record.role);
		output.put("description", record.description);
		output.put("primary", record.primary);
		output.put("enabled", record.enabled);
		output.put("autoStart", record.autoStart);
		output.put("gamePort", effectiveGamePort(record));
		output.put("acceptsTransfers", acceptsTransfers(record));
		output.put("managerPort", record.managerPort);
		output.put("bridgePort", record.bridgePort);
		output.put("configPath", record.configPath);
		output.put("serverDirectory", record.serverDirectory);
		output.put("workspaceDirectory", record.workspaceDirectory);
		output.put("sharedRuntime", !record.primary);
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		Path serverJar = effectiveServerJar(record);
		Path fabricMod = findFabricMod(serverDir);
		output.put("hasServerJar", serverJar != null);
		output.put("serverJarName", serverJar == null ? null : serverJar.getFileName().toString());
		output.put("hasFabricMod", fabricMod != null);
		output.put("fabricModName", fabricMod == null ? null : fabricMod.getFileName().toString());
		Path fabricProxyMod = findFabricProxyMod(serverDir);
		output.put("hasFabricProxyMod", fabricProxyMod != null);
		output.put(
				"fabricProxyModName",
				fabricProxyMod == null ? null : fabricProxyMod.getFileName().toString()
		);
		String serverIp = property(serverDir.resolve("server.properties"), "server-ip", "");
		output.put("serverIp", serverIp);
		output.put("backendExposed", serverIp.isBlank() || serverIp.equals("0.0.0.0") || serverIp.equals("::"));
		output.put("mcdrComponentsManaged", true);
		boolean agentOnline = isManagerHealthy(record);
		output.put("agentOnline", agentOnline);
		if (agentOnline) {
			Map<String, Object> status = fetchInstanceStatus(record);
			output.put("mcdrOnline", status.getOrDefault("mcdrOnline", false));
			output.put("minecraftOnline", status.getOrDefault("minecraftOnline", false));
			output.put("minecraftActive", status.getOrDefault("minecraftActive", false));
			output.put("minecraftStarting", status.getOrDefault("minecraftStarting", false));
			Object instanceError = status.get("lastStartupError");
			if ((instanceError == null || String.valueOf(instanceError).isBlank())
					&& status.get("processError") != null) {
				instanceError = status.get("processError");
			}
			output.put("lastStartupError", instanceError);
			output.put("state", status.get("minecraftOnline") != null && Boolean.TRUE.equals(status.get("minecraftOnline"))
					? "running"
					: status.get("minecraftStarting") != null && Boolean.TRUE.equals(status.get("minecraftStarting"))
						? "starting"
						: status.get("mcdrOnline") != null && Boolean.TRUE.equals(status.get("mcdrOnline"))
							? "idle"
							: "stopped");
		} else {
			output.put("mcdrOnline", false);
			output.put("minecraftOnline", false);
			output.put("minecraftActive", false);
			output.put("minecraftStarting", false);
			output.put("state", "agent-offline");
		}
		return output;
	}

	private Map<String, Object> fetchInstanceStatus(InstanceRecord record) {
		try {
			HttpResponse<byte[]> response = childRequest(
					record,
					"GET",
					"/api/v1/status",
					null,
					Duration.ofSeconds(2)
			);
			if (response.statusCode() >= 400) return Map.of();
			JsonObject root = JsonParser.parseString(new String(response.body(), StandardCharsets.UTF_8))
					.getAsJsonObject();
			Map<String, Object> output = new LinkedHashMap<>();
			for (String key : List.of("mcdrOnline", "minecraftOnline", "minecraftActive", "minecraftStarting")) {
				for (String camel : List.of(key)) {
					if (root.has(camel) && root.get(camel).isJsonPrimitive()) {
						output.put(camel, root.get(camel).getAsBoolean());
					}
				}
			}
			if (root.has("lastStartupError")) {
				output.put("lastStartupError", root.get("lastStartupError").isJsonNull()
						? null
						: root.get("lastStartupError").getAsString());
			}
			if (root.has("process") && root.get("process").isJsonObject()) {
				JsonObject process = root.getAsJsonObject("process");
				if (process.has("lastError") && !process.get("lastError").isJsonNull()) {
					output.put("processError", process.get("lastError").getAsString());
				}
			}
			return output;
		} catch (Exception e) {
			return Map.of();
		}
	}

	private HttpResponse<byte[]> childRequest(InstanceRecord record, String method, String path, String body)
			throws IOException, InterruptedException {
		return childRequest(record, method, path, body, CHILD_REQUEST_TIMEOUT);
	}

	private HttpResponse<byte[]> childRequest(
			InstanceRecord record,
			String method,
			String path,
			String body,
			Duration timeout
	) throws IOException, InterruptedException {
		URI uri = URI.create("http://127.0.0.1:" + record.managerPort + path);
		HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
				.timeout(timeout)
				.header("X-PrimeBackup-Token", record.token)
				.header("Accept", "application/json");
		if (body != null) {
			builder.header("Content-Type", "application/json")
					.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
		} else {
			builder.method(method, HttpRequest.BodyPublishers.noBody());
		}
		return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
	}

	private boolean isManagerHealthy(InstanceRecord record) {
		try {
			HttpRequest request = HttpRequest.newBuilder(
							URI.create("http://127.0.0.1:" + record.managerPort + "/health")
					)
					.timeout(Duration.ofMillis(900))
					.GET()
					.build();
			return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
		} catch (Exception ignored) {
			return false;
		}
	}

	private void waitForHealth(InstanceRecord record, long timeoutMillis) throws IOException {
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
		while (System.nanoTime() < deadline) {
			if (isManagerHealthy(record)) return;
			ChildProcess child = children.get(record.id);
			if (child != null && !child.process.isAlive()) {
				throw new IOException("实例控制代理启动后立即退出，请查看控制中心日志");
			}
			try {
				Thread.sleep(300);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException("等待实例控制代理启动时被中断", e);
			}
		}
		throw new IOException("等待实例控制代理启动超时：" + record.name);
	}

	private void ensureDefaultInstance() throws IOException {
		if (!records.isEmpty()) {
			String initialServer = relative(initialRoot, rootConfig.serverDirectory());
			InstanceRecord primary = records.values().stream()
					.filter(record -> initialServer.equals(normalizeRelativePath(record.serverDirectory)))
					.findFirst()
					.orElseGet(() -> records.values().stream()
							.filter(record -> record.primary)
							.findFirst()
							.orElseGet(() -> records.values().iterator().next()));
			for (InstanceRecord record : records.values()) {
				record.primary = record.id.equals(primary.id);
			}
			primary.autoStart = rootConfig.autoStartServer();
			defaultInstanceId = primary.id;
			if (!primary.id.equals(rootConfig.instanceId())) {
				rootConfig.setInstanceId(primary.id);
			}
			saveRegistry();
			return;
		}
		String id = rootConfig.instanceId().isBlank() ? "survival" : normalizeInstanceId(rootConfig.instanceId());
		Path instanceDir = controlRoot.resolve("instances").resolve(id).normalize();
		Path configFile = instanceDir.resolve("manager.properties");
		Path workspaceDir = rootConfig.workspaceDirectory().toAbsolutePath().normalize();
		if (!workspaceDir.startsWith(initialRoot)) {
			workspaceDir = instanceDir.resolve("workspace").normalize();
		}
		ensureInsideRoot(workspaceDir);
		ensureInsideRoot(configFile);
		Files.createDirectories(instanceDir);
		Set<Integer> usedPorts = usedPorts();
		InstanceRecord record = new InstanceRecord();
		record.id = id;
		record.name = rootConfig.instanceName().isBlank() ? "生存主服" : rootConfig.instanceName();
		record.role = "survival";
		record.description = "初始 Minecraft 服务端目录，作为默认主服";
		record.primary = true;
		record.enabled = true;
		record.autoStart = rootConfig.autoStartServer();
		record.gamePort = serverPropertyInt(initialRoot, "server-port", 25565);
		record.configPath = relative(initialRoot, configFile);
		record.serverDirectory = relative(initialRoot, rootConfig.serverDirectory());
		record.workspaceDirectory = relative(initialRoot, workspaceDir);
		record.managerPort = Files.isRegularFile(configFile)
				? integerProperty(configFile, "port", choosePort(usedPorts, MANAGER_PORT_START))
				: choosePort(usedPorts, MANAGER_PORT_START);
		record.bridgePort = Files.isRegularFile(configFile)
				? integerProperty(configFile, "bridgePort", choosePort(usedPorts, BRIDGE_PORT_START))
				: choosePort(usedPorts, BRIDGE_PORT_START);
		record.token = Files.isRegularFile(configFile)
				? property(configFile, "token", randomToken())
				: randomToken();
		record.bridgeToken = Files.isRegularFile(configFile)
				? property(configFile, "bridgeToken", randomToken())
				: randomToken();
		if (Files.isRegularFile(configFile)) {
			String configuredWorkspace = property(configFile, "workspaceDirectory", "");
			if (!configuredWorkspace.isBlank()) {
				Path existing = Path.of(configuredWorkspace);
				if (!existing.isAbsolute()) existing = initialRoot.resolve(existing);
				existing = existing.toAbsolutePath().normalize();
				if (existing.startsWith(initialRoot)) {
					record.workspaceDirectory = relative(initialRoot, existing);
				}
			}
		} else {
			writeChildConfig(record);
		}
		records.put(id, record);
		defaultInstanceId = id;
		rootConfig.setInstanceId(id);
		saveRegistry();
	}

	private void ensureChildInstanceConfigs() throws IOException {
		for (InstanceRecord record : records.values()) {
			Path config = resolveInsideRoot(record.configPath);
			if (!Files.isRegularFile(config)) {
				writeChildConfig(record);
				continue;
			}
			Properties properties = new Properties();
			try (InputStream input = Files.newInputStream(config)) {
				properties.load(input);
			}
			boolean changed = false;
			if (properties.getProperty("publicUrl", "").isBlank() && !rootConfig.publicUrl().isBlank()) {
				properties.setProperty("publicUrl", rootConfig.publicUrl());
				changed = true;
			}
			if (!Boolean.parseBoolean(properties.getProperty("controlChild", "false"))) {
				properties.setProperty("controlChild", "true");
				changed = true;
			}
			if (!Integer.toString(record.managerPort).equals(properties.getProperty("port", ""))) {
				properties.setProperty("port", Integer.toString(record.managerPort));
				changed = true;
			}
			if (!Integer.toString(record.bridgePort).equals(properties.getProperty("bridgePort", ""))) {
				properties.setProperty("bridgePort", Integer.toString(record.bridgePort));
				changed = true;
			}
			if (!record.token.equals(properties.getProperty("token", ""))) {
				properties.setProperty("token", record.token);
				changed = true;
			}
			if (!record.bridgeToken.equals(properties.getProperty("bridgeToken", ""))) {
				properties.setProperty("bridgeToken", record.bridgeToken);
				changed = true;
			}
			String sharedRuntime = relative(initialRoot, rootConfig.workspaceDirectory().toAbsolutePath().normalize());
			if (!sharedRuntime.equals(properties.getProperty("sharedRuntimeDirectory", ""))) {
				properties.setProperty("sharedRuntimeDirectory", sharedRuntime);
				changed = true;
			}
			if (changed) {
				try (OutputStream output = Files.newOutputStream(
						config,
						StandardOpenOption.CREATE,
						StandardOpenOption.TRUNCATE_EXISTING,
						StandardOpenOption.WRITE
				)) {
					properties.store(output, "PrimeBackup Porting managed instance");
				}
			}
		}
	}

	private void writeChildConfig(InstanceRecord record) throws IOException {
		Path config = resolveInsideRoot(record.configPath);
		Files.createDirectories(config.getParent());
		Properties properties = new Properties();
		properties.setProperty("host", "127.0.0.1");
		properties.setProperty("port", Integer.toString(record.managerPort));
		properties.setProperty("publicUrl", rootConfig.publicUrl());
		properties.setProperty("token", record.token);
		properties.setProperty("bridgePort", Integer.toString(record.bridgePort));
		properties.setProperty("bridgeToken", record.bridgeToken);
		properties.setProperty("mode", "MANAGED");
		properties.setProperty("runtimeBackend", rootConfig.runtimeBackend().name());
		properties.setProperty("workspaceDirectory", record.workspaceDirectory);
		properties.setProperty(
				"sharedRuntimeDirectory",
				relative(initialRoot, rootConfig.workspaceDirectory().toAbsolutePath().normalize())
		);
		properties.setProperty("serverDirectory", record.serverDirectory);
		properties.setProperty("serverJar", "");
		properties.setProperty("pythonCommand", rootConfig.pythonCommand());
		properties.setProperty("memoryMb", Integer.toString(rootConfig.memoryMb()));
		properties.setProperty("minecraftVersion", rootConfig.minecraftVersion());
		properties.setProperty("uiLocale", rootConfig.uiLocale());
		properties.setProperty("eulaAccepted", Boolean.toString(rootConfig.eulaAccepted()));
		properties.setProperty("autoStartServer", "false");
		properties.setProperty("trustedNetworkAdmin", Boolean.toString(rootConfig.trustedNetworkAdmin()));
		properties.setProperty("remoteLoginEnabled", "false");
		properties.setProperty("instanceName", record.name);
		properties.setProperty("instanceId", record.id);
		properties.setProperty("controlMode", "false");
		properties.setProperty("controlChild", "true");
		properties.setProperty("authUsername", "admin");
		try (OutputStream output = Files.newOutputStream(
				config,
				StandardOpenOption.CREATE,
				StandardOpenOption.TRUNCATE_EXISTING,
				StandardOpenOption.WRITE
		)) {
			properties.store(output, "PrimeBackup Porting managed instance");
		}
	}

	private void writeChildRuntimeDescriptor(InstanceRecord record) throws IOException {
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		ensureInsideRoot(serverDir);
		Path configDir = serverDir.resolve("config").resolve("primebackup");
		Files.createDirectories(configDir);
		Path descriptor = configDir.resolve("manager.properties");
		Properties properties = new Properties();
		properties.setProperty("host", rootConfig.host());
		properties.setProperty("port", Integer.toString(rootConfig.port()));
		properties.setProperty("token", rootConfig.token());
		properties.setProperty("instanceId", record.id);
		properties.setProperty("trustedNetworkAdmin", Boolean.toString(rootConfig.trustedNetworkAdmin()));
		try (OutputStream output = Files.newOutputStream(
				descriptor,
				StandardOpenOption.CREATE,
				StandardOpenOption.TRUNCATE_EXISTING,
				StandardOpenOption.WRITE
		)) {
			properties.store(output, "PrimeBackup Porting control client descriptor");
		}
		Files.writeString(
				configDir.resolve("control-child.properties"),
				"instanceId=" + record.id + "\n",
				StandardCharsets.UTF_8
		);
	}

	private void writeInitialServerProperties(InstanceRecord record) throws IOException {
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		Path serverProperties = serverDir.resolve("server.properties");
		if (Files.isRegularFile(serverProperties)) return;
		Properties properties = new Properties();
		properties.setProperty("server-port", Integer.toString(record.gamePort));
		properties.setProperty("accepts-transfers", "true");
		properties.setProperty("enable-rcon", "false");
		properties.setProperty("motd", record.name);
		Files.createDirectories(serverDir);
		try (OutputStream output = Files.newOutputStream(serverProperties)) {
			properties.store(output, "PrimeBackup Porting instance defaults");
		}
	}

	private void loadRegistry() throws IOException {
		if (!Files.isRegularFile(registryFile)) return;
		Registry registry;
		try (InputStream input = Files.newInputStream(registryFile)) {
			registry = GSON.fromJson(new String(input.readAllBytes(), StandardCharsets.UTF_8), Registry.class);
		} catch (Exception e) {
			throw new IOException("无法读取多实例注册表：" + registryFile, e);
		}
		if (registry == null) return;
		defaultInstanceId = registry.defaultInstanceId == null ? "" : registry.defaultInstanceId;
		if (registry.instances == null) return;
		Set<Integer> seenPorts = new LinkedHashSet<>();
		for (InstanceRecord record : registry.instances) {
			if (record == null || record.id == null || record.id.isBlank()) continue;
			record.id = normalizeInstanceId(record.id);
			if (record.name == null || record.name.isBlank()) record.name = record.id;
			if (record.role == null || record.role.isBlank()) record.role = "custom";
			if (record.description == null) record.description = "";
			record.configPath = normalizeRelativePath(record.configPath);
			record.serverDirectory = normalizeRelativePath(record.serverDirectory);
			record.workspaceDirectory = normalizeRelativePath(record.workspaceDirectory);
			ensureInsideRoot(resolveInsideRoot(record.configPath));
			ensureInsideRoot(resolveInsideRoot(record.serverDirectory));
			ensureInsideRoot(resolveInsideRoot(record.workspaceDirectory));
			if (record.managerPort < 1024 || !seenPorts.add(record.managerPort)) {
				record.managerPort = choosePort(seenPorts, MANAGER_PORT_START);
			}
			if (record.bridgePort < 1024 || record.bridgePort == record.managerPort || !seenPorts.add(record.bridgePort)) {
				record.bridgePort = choosePort(seenPorts, BRIDGE_PORT_START);
			}
			if (record.token == null || record.token.isBlank()) record.token = randomToken();
			if (record.bridgeToken == null || record.bridgeToken.isBlank()) record.bridgeToken = randomToken();
			records.put(record.id, record);
		}
	}

	private void saveRegistry() throws IOException {
		Registry registry = new Registry();
		registry.defaultInstanceId = defaultInstanceId;
		registry.instances = new ArrayList<>(records.values());
		Path temp = registryFile.resolveSibling(registryFile.getFileName() + ".tmp");
		Files.writeString(temp, GSON.toJson(registry), StandardCharsets.UTF_8);
		Files.move(temp, registryFile, StandardCopyOption.REPLACE_EXISTING);
	}

	private List<InstanceRecord> snapshotRecords() {
		synchronized (this) {
			return records.values().stream()
					.sorted(Comparator.comparing((InstanceRecord record) -> !record.primary)
							.thenComparing(record -> record.name))
					.toList();
		}
	}

	private InstanceRecord requireInstance(String id) {
		String resolved = id == null || id.isBlank() ? resolveInstanceId("") : id.trim();
		InstanceRecord record = resolved == null || resolved.isBlank() ? null : records.get(resolved);
		if (record == null) throw new IllegalArgumentException("未知实例：" + id);
		return record;
	}

	private Set<Integer> usedPorts() {
		Set<Integer> used = new LinkedHashSet<>();
		used.addAll(reservedNonProxyPorts());
		if (velocity.isEnabled()) {
			used.add(velocity.port());
		}
		return used;
	}

	private Set<Integer> reservedNonProxyPorts() {
		Set<Integer> used = new LinkedHashSet<>();
		used.add(rootConfig.port());
		used.add(rootConfig.bridgePort());
		used.add(serverPropertyInt(initialRoot, "server-port", 25565));
		for (InstanceRecord record : records.values()) {
			int gamePort = effectiveGamePort(record);
			if (gamePort > 0) used.add(gamePort);
			used.add(record.managerPort);
			used.add(record.bridgePort);
		}
		return used;
	}

	private int effectiveGamePort(InstanceRecord record) {
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		return serverPropertyInt(serverDir, "server-port", record.gamePort > 0 ? record.gamePort : 25565);
	}

	private Path effectiveServerJar(InstanceRecord record) {
		if (record.primary
				&& rootConfig.serverJar() != null
				&& Files.isRegularFile(rootConfig.serverJar())) {
			return rootConfig.serverJar();
		}
		return ManagerConfig.discoverServerJar(resolveInsideRoot(record.serverDirectory));
	}

	private boolean acceptsTransfers(InstanceRecord record) {
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		return Boolean.parseBoolean(property(serverDir.resolve("server.properties"), "accepts-transfers", "false"));
	}

	private String transferHost() {
		try {
			String host = URI.create(rootConfig.publicUrl()).getHost();
			if (host != null && !host.isBlank() && !host.equals("0.0.0.0") && !host.equals("::")) {
				return host;
			}
		} catch (Exception ignored) {
		}
		String host = rootConfig.host();
		return host == null || host.isBlank() || host.equals("0.0.0.0") || host.equals("::")
				? "127.0.0.1"
				: host;
	}

	private Properties loadProperties(Path file) {
		Properties properties = new Properties();
		if (Files.isRegularFile(file)) {
			try (InputStream input = Files.newInputStream(file)) {
				properties.load(input);
			} catch (IOException ignored) {
			}
		}
		return properties;
	}

	private int serverPropertyInt(Path serverDir, String key, int fallback) {
		try {
			return Integer.parseInt(property(
					serverDir.resolve("server.properties"),
					key,
					Integer.toString(fallback)
			));
		} catch (NumberFormatException ignored) {
			return fallback;
		}
	}

	private int parseInt(String value, int fallback) {
		try {
			return Integer.parseInt(value);
		} catch (NumberFormatException ignored) {
			return fallback;
		}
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

	private int choosePort(Set<Integer> used, int start) {
		for (int port = start; port < 65000; port++) {
			if (used.contains(port) || !PortRegistry.canBind(port, "127.0.0.1")) continue;
			used.add(port);
			return port;
		}
		throw new IllegalStateException("无法分配内部管理端口");
	}

	private Path resolveInsideRoot(String configured) {
		if (configured == null || configured.isBlank()) {
			throw new IllegalArgumentException("路径不能为空");
		}
		Path path = Path.of(configured);
		if (!path.isAbsolute()) path = initialRoot.resolve(path);
		path = path.toAbsolutePath().normalize();
		ensureInsideRoot(path);
		return path;
	}

	private void ensureInsideRoot(Path path) {
		Path normalized = path.toAbsolutePath().normalize();
		if (!normalized.startsWith(initialRoot)) {
			throw new IllegalArgumentException("路径超出初始 Minecraft 服务端目录：" + normalized);
		}
	}

	private static String normalizeRelativePath(String value) {
		if (value == null || value.isBlank()) return ".";
		return value.replace('\\', '/');
	}

	private static String relative(Path root, Path path) {
		Path normalizedRoot = root.toAbsolutePath().normalize();
		Path normalizedPath = path.toAbsolutePath().normalize();
		if (!normalizedPath.startsWith(normalizedRoot)) {
			throw new IllegalArgumentException("路径超出初始目录：" + normalizedPath);
		}
		String relative = normalizedRoot.relativize(normalizedPath).toString().replace('\\', '/');
		return relative.isBlank() ? "." : relative;
	}

	private Path resolveAgentJar() throws IOException {
		Path staged = controlRoot.resolve("primebackup-agent.jar");
		try {
			Path located = Path.of(ControlCenter.class.getProtectionDomain().getCodeSource().getLocation().toURI())
					.toAbsolutePath()
					.normalize();
			if (Files.isRegularFile(located) && Files.isRegularFile(staged)) {
				boolean sameFile = Files.isSameFile(located, staged);
				if (sameFile) return staged;
				boolean locatedNewer = Files.getLastModifiedTime(located)
						.compareTo(Files.getLastModifiedTime(staged)) >= 0;
				if (locatedNewer && Files.mismatch(staged, located) != -1L) {
					Files.copy(located, staged, StandardCopyOption.REPLACE_EXISTING);
				}
				return staged;
			}
			if (Files.isRegularFile(located)) {
				Files.createDirectories(staged.getParent());
				Files.copy(located, staged, StandardCopyOption.REPLACE_EXISTING);
				return staged;
			}
		} catch (Exception ignored) {
		}
		if (Files.isRegularFile(staged)) return staged;
		throw new IOException("未找到 PrimeBackup control agent JAR");
	}

	private CopyStats copyMigrationServer(Path source, Path target, Path migrationDir) throws IOException {
		CopyStats stats = new CopyStats();
		Files.createDirectories(target);
		Set<String> excludedTop = Set.of("logs", "crash-reports");
		Files.walkFileTree(source, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
				if (Files.isSymbolicLink(dir)) {
					stats.skipped++;
					return FileVisitResult.SKIP_SUBTREE;
				}
				Path relative = source.relativize(dir);
				if (relative.getNameCount() > 0
						&& excludedTop.contains(relative.getName(0).toString().toLowerCase(java.util.Locale.ROOT))) {
					stats.excluded.add(relative.toString().replace('\\', '/') + "/");
					return FileVisitResult.SKIP_SUBTREE;
				}
				Path destination = target.resolve(relative.toString()).normalize();
				ensureInsideRoot(destination);
				Files.createDirectories(destination);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				if (Files.isSymbolicLink(file)) {
					stats.skipped++;
					return FileVisitResult.CONTINUE;
				}
				String relative = source.relativize(file).toString().replace('\\', '/');
				if (relative.equalsIgnoreCase("config/primebackup/manager.properties")) {
					Files.createDirectories(migrationDir);
					Files.copy(
							file,
							migrationDir.resolve("original-manager.properties"),
							StandardCopyOption.REPLACE_EXISTING,
							StandardCopyOption.COPY_ATTRIBUTES
					);
					stats.excluded.add(relative);
					stats.skipped++;
					return FileVisitResult.CONTINUE;
				}
				if (relative.equalsIgnoreCase("config/primebackup/control-child.properties")) {
					stats.excluded.add(relative);
					stats.skipped++;
					return FileVisitResult.CONTINUE;
				}
				Path destination = target.resolve(relative).normalize();
				ensureInsideRoot(destination);
				Files.createDirectories(destination.getParent());
				Files.copy(
						file,
						destination,
						StandardCopyOption.REPLACE_EXISTING,
						StandardCopyOption.COPY_ATTRIBUTES
				);
				stats.copied++;
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFileFailed(Path file, IOException exc) {
				stats.skipped++;
				stats.excluded.add("无法读取：" + source.relativize(file).getFileName());
				return FileVisitResult.CONTINUE;
			}
		});
		return stats;
	}

	private static boolean isPortListening(int port, String configuredHost) {
		if (port < 1 || port > 65535) return false;
		List<String> hosts = new ArrayList<>();
		hosts.add("127.0.0.1");
		hosts.add("::1");
		if (configuredHost != null
				&& !configuredHost.isBlank()
				&& !configuredHost.equals("0.0.0.0")
				&& !configuredHost.equals("::")) {
			hosts.add(0, configuredHost);
		}
		for (String host : hosts) {
			try (Socket socket = new Socket()) {
				socket.connect(new InetSocketAddress(host, port), 350);
				return true;
			} catch (IOException ignored) {
			}
		}
		return false;
	}

	private static void deleteTree(Path root) {
		if (root == null || !Files.exists(root)) return;
		try {
			Files.walkFileTree(root, new SimpleFileVisitor<>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
					Files.deleteIfExists(file);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
					Files.deleteIfExists(dir);
					return FileVisitResult.CONTINUE;
				}
			});
		} catch (IOException ignored) {
		}
	}

	private static String javaExecutable() {
		Path bin = Path.of(System.getProperty("java.home"), "bin");
		return bin.resolve(System.getProperty("os.name", "").toLowerCase().contains("win")
				? "java.exe"
				: "java").toString();
	}

	private void appendControlError(String id, Throwable error) {
		try {
			Path log = controlRoot.resolve("logs").resolve("control-error.log");
			Files.createDirectories(log.getParent());
			Files.writeString(
					log,
					"[" + id + "] " + rootMessage(error) + System.lineSeparator(),
					StandardCharsets.UTF_8,
					StandardOpenOption.CREATE,
					StandardOpenOption.APPEND
			);
		} catch (IOException ignored) {
		}
	}

	private String normalizeInstanceId(String value) {
		String id = value == null ? "" : value.trim().toLowerCase();
		if (!id.matches("[a-z0-9][a-z0-9_-]{0,31}")) {
			throw new IllegalArgumentException("实例 ID 只能包含小写字母、数字、下划线和短横线，长度 1-32");
		}
		return id;
	}

	private static String normalizeRole(String value) {
		String role = value == null ? "" : value.trim().toLowerCase();
		if (!Set.of("survival", "creative", "lobby", "mirror", "custom").contains(role)) {
			return "custom";
		}
		return role;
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
		return Boolean.parseBoolean(String.valueOf(value));
	}

	private static int integerProperty(Path file, String key, int fallback) {
		try {
			return Integer.parseInt(property(file, key, Integer.toString(fallback)));
		} catch (NumberFormatException ignored) {
			return fallback;
		}
	}

	private static String property(Path file, String key, String fallback) {
		Properties properties = new Properties();
		try (InputStream input = Files.newInputStream(file)) {
			properties.load(input);
			return properties.getProperty(key, fallback);
		} catch (IOException ignored) {
			return fallback;
		}
	}

	private static String extractMessage(byte[] body, String fallback) {
		try {
			JsonObject object = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
			if (object.has("message") && !object.get("message").isJsonNull()) {
				return object.get("message").getAsString();
			}
			if (object.has("error") && !object.get("error").isJsonNull()) {
				return object.get("error").getAsString();
			}
		} catch (Exception ignored) {
		}
		return fallback;
	}

	private static void applySecurityHeaders(Headers headers) {
		headers.set("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0");
		headers.set("Pragma", "no-cache");
		headers.set("Expires", "0");
		headers.set("X-Content-Type-Options", "nosniff");
		headers.set("X-Frame-Options", "DENY");
		headers.set("Referrer-Policy", "no-referrer");
	}

	private static void sendJson(HttpExchange exchange, int status, Object payload) throws IOException {
		byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
		Headers headers = exchange.getResponseHeaders();
		headers.set("Content-Type", "application/json; charset=utf-8");
		applySecurityHeaders(headers);
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream output = exchange.getResponseBody()) {
			output.write(bytes);
		}
	}

	private static String randomToken() {
		byte[] bytes = new byte[24];
		RANDOM.nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}

	private static String rootMessage(Throwable error) {
		Throwable current = error;
		while (current.getCause() != null) current = current.getCause();
		return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
	}

	@Override
	public void close() {
		if (closing.compareAndSet(false, true)) {
			shutdownAll();
		}
	}

	static final class Registry {
		int schemaVersion = 1;
		String defaultInstanceId = "";
		List<InstanceRecord> instances = new ArrayList<>();
	}

	static final class InstanceRecord {
		String id = "";
		String name = "";
		String role = "custom";
		String description = "";
		boolean primary;
		boolean enabled = true;
		boolean autoStart;
		String configPath = "";
		String serverDirectory = ".";
		String workspaceDirectory = ".";
		int managerPort;
		int bridgePort;
		int gamePort;
		String token = "";
		String bridgeToken = "";
	}

	private record ChildProcess(String id, Process process, long startedAt) {
	}

	private static final class MigrationCandidate {
		String scanId;
		String instanceId;
		String name;
		String role;
		String description;
		Path sourceRoot;
		Path serverDirectory;
		String sourceLabel;
		boolean mcdrRoot;
		int gamePort;
		String serverIp = "";
		boolean runningAtScan;
		boolean portConflict;
		boolean hasServerJar;
		String serverJarName;
		boolean hasFabricMod;
		String fabricModName;
		long scannedAt;
	}

	private static final class CopyStats {
		int copied;
		int skipped;
		List<String> excluded = new ArrayList<>();
	}

	private static final class AccessSnapshot {
		String instanceId = "";
		String instanceName = "";
		boolean primary;
		boolean minecraftOnline;
		boolean mcdrOnline;
		boolean whitelistEnabled;
		boolean enforceWhitelist;
		boolean onlineMode = true;
		Path permissionsPath;
		JsonArray whitelist = new JsonArray();
		JsonArray operators = new JsonArray();
		JsonArray bannedPlayers = new JsonArray();
		JsonArray fabricMods = new JsonArray();
		JsonArray mcdrPlugins = new JsonArray();
		String defaultPermission = "user";
		Map<String, String> mcdrPermissions = new LinkedHashMap<>();
		String fingerprint = "";
	}

	private static final class AccessSyncPlan {
		String previewId = "";
		String sourceId = "";
		String sourceName = "";
		String mode = "add_missing";
		List<String> sections = List.of();
		List<String> targetIds = List.of();
		Map<String, AccessSnapshot> targetSnapshots = Map.of();
		AccessSnapshot sourceSnapshot;
		AccessSelection selection = new AccessSelection();
		long createdAt;
	}

	private static final class AccessSelection {
		boolean selective;
		List<String> players = List.of();
		List<String> unmatched = List.of();
		Set<String> names = new LinkedHashSet<>();
		Set<String> uuids = new LinkedHashSet<>();

		boolean matchesName(String player) {
			return !selective || names.contains(String.valueOf(player).toLowerCase(java.util.Locale.ROOT));
		}

		boolean matchesEntry(JsonObject entry) {
			if (!selective) return true;
			String name = jsonString(entry.get("name")).trim().toLowerCase(java.util.Locale.ROOT);
			String uuid = jsonString(entry.get("uuid")).trim().toLowerCase(java.util.Locale.ROOT);
			return (!name.isBlank() && names.contains(name))
					|| (!uuid.isBlank() && uuids.contains(uuid));
		}
	}

	private record FabricProxyRelease(
			String version,
			String filename,
			String url,
			String sha512,
			long size
	) {
	}

	private record CachedFabricProxyRelease(FabricProxyRelease release, long expiresAt) {
	}
}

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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

final class ControlCenter implements AutoCloseable {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final Duration CHILD_REQUEST_TIMEOUT = Duration.ofSeconds(70);
	private static final int MANAGER_PORT_START = 30000;
	private static final int BRIDGE_PORT_START = 31000;
	private static final String FABRICPROXY_MODRINTH_URL =
			"https://api.modrinth.com/v2/project/fabricproxy-lite/version";
	private static final long MAX_PROXY_MOD_BYTES = 64L * 1024L * 1024L;
	private static final long IMPORTANT_BACKUP_MAX_FILE_BYTES = 16L * 1024L * 1024L;
	private static final long IMPORTANT_BACKUP_MAX_TOTAL_BYTES = 128L * 1024L * 1024L;
	private static final Set<String> ACCESS_SYNC_SECTIONS = Set.of(
			"whitelist", "operators", "bannedPlayers", "mcdrPermissions", "serverSwitches",
			"fabricMods", "mcdrPlugins"
	);
	private static final Set<String> ACCESS_SYNC_MODES = Set.of("add_missing", "replace");
	private static final Set<String> ACCESS_RESTART_SECTIONS = Set.of(
			"operators", "bannedPlayers", "serverSwitches", "fabricMods"
	);
	private static final Set<String> MCDR_PERMISSION_LEVELS = Set.of(
			"guest", "user", "helper", "admin", "owner"
	);
	private static final long ACCESS_PREVIEW_TTL_MS = 15L * 60L * 1000L;

	private final ManagerConfig rootConfig;
	private final Path initialRoot;
	private final Path controlRoot;
	private final Path registryFile;
	private final Path syncScheduleFile;
	private final Path agentJar;
	private final ManagerMessages controlMessages;
	private final ReentrantLock operationLock = new ReentrantLock();
	private final AtomicBoolean scheduledSyncRunPending = new AtomicBoolean();
	private final ScheduledExecutorService syncScheduler = Executors.newSingleThreadScheduledExecutor(
			runnable -> {
				Thread thread = new Thread(runnable, "primebackup-sync-scheduler");
				thread.setDaemon(true);
				return thread;
			}
	);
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
	private final Map<String, WorldSyncPlan> pendingWorldSyncs = new ConcurrentHashMap<>();
	private final Map<String, BackupSyncPlan> pendingBackupSyncs = new ConcurrentHashMap<>();
	private final VelocityProxyManager velocity;
	private final AtomicBoolean closing = new AtomicBoolean();
	private String defaultInstanceId = "";
	private int registrySchemaVersion = 1;
	private volatile String activeOperation = "";
	private volatile long activeOperationStartedAt;
	private SyncSchedule syncSchedule = new SyncSchedule();

	ControlCenter(ManagerConfig rootConfig) throws IOException {
		this(rootConfig, null);
	}

	ControlCenter(ManagerConfig rootConfig, ManagerMessages controlMessages) throws IOException {
		this.rootConfig = rootConfig;
		this.controlMessages = controlMessages != null
				? controlMessages
				: ManagerMessages.load(rootConfig.path().resolveSibling("manager-messages.json"));
		Path launchRoot = Path.of("").toAbsolutePath().normalize();
		Path configPath = rootConfig.path().toAbsolutePath().normalize();
		Path configuredServer = rootConfig.serverDirectory().toAbsolutePath().normalize();
		Path configuredWorkspace = rootConfig.workspaceDirectory().toAbsolutePath().normalize();
		this.initialRoot = resolveInitialRoot(configPath, configuredServer, configuredWorkspace, launchRoot);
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
		this.syncScheduleFile = controlRoot.resolve("sync-schedule.json");
		this.agentJar = resolveAgentJar();
		this.velocity = new VelocityProxyManager(initialRoot, controlRoot);
		Files.createDirectories(controlRoot.resolve("instances"));
		Files.createDirectories(controlRoot.resolve("logs").resolve("instances"));
		loadRegistry();
		ensureDefaultInstance();
		ensureChildInstanceConfigs();
		loadSyncSchedule();
	}

	static Path resolveInitialRoot(
			Path configPath,
			Path configuredServer,
			Path workspace,
			Path launchRoot
	) {
		Path config = configPath.toAbsolutePath().normalize();
		Path server = configuredServer.toAbsolutePath().normalize();
		Path work = workspace.toAbsolutePath().normalize();
		Path launch = launchRoot.toAbsolutePath().normalize();
		// The server root remains authoritative even when a helper restarts the
		// Manager from the config/primebackup directory.
		if (config.startsWith(server) && work.startsWith(server)) {
			return server;
		}
		if (config.startsWith(launch) && server.startsWith(launch) && work.startsWith(launch)) {
			return launch;
		}
		return server;
	}

	void start() {
		List<InstanceRecord> startupRecords = snapshotRecords().stream()
				.filter(record -> record.enabled && !isInstanceDeleted(record))
				.toList();
		Map<Integer, InstanceRecord> claimedPorts = new ConcurrentHashMap<>();
		for (InstanceRecord record : startupRecords) {
			if (record.primary) {
				claimedPorts.put(effectiveGamePort(record), record);
			}
		}
		for (InstanceRecord record : startupRecords) {
			Thread.ofVirtual().name("primebackup-control-launch-" + record.id).start(() -> {
				try {
					startChildManager(record);
					if (record.autoStart) {
						startInstanceServices(record, claimedPorts);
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
		syncScheduler.scheduleWithFixedDelay(
				this::runScheduledSyncTick,
				30L,
				30L,
				TimeUnit.SECONDS
		);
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
		output.put("operation", operationStatus());
		output.put("instances", items);
		return output;
	}

	Map<String, Object> pluginsAvailability(String instanceId) {
		InstanceRecord record = requireInstance(instanceId);
		return PluginAvailability.scan(resolveInsideRoot(record.workspaceDirectory));
	}

	boolean primeBackupEnabled(String instanceId) {
		InstanceRecord record = requireInstance(instanceId);
		return PluginAvailability.primeBackupEnabled(resolveInsideRoot(record.workspaceDirectory));
	}

	Map<String, Object> browseDirectories(String requestedPath) throws IOException {
		Path defaultStart = initialRoot.getParent() == null ? initialRoot : initialRoot.getParent();
		Path current;
		if (requestedPath == null || requestedPath.isBlank()) {
			current = defaultStart.toAbsolutePath().normalize();
		} else {
			current = Path.of(requestedPath.trim()).toAbsolutePath().normalize();
		}
		if (!Files.exists(current)) {
			throw new IllegalArgumentException("目录不存在：" + current);
		}
		if (!Files.isDirectory(current)) {
			throw new IllegalArgumentException("所选路径不是目录：" + current);
		}
		if (!Files.isReadable(current)) {
			throw new IllegalArgumentException("没有权限读取目录：" + current);
		}

		List<Path> children = new ArrayList<>();
		try (var stream = Files.newDirectoryStream(current)) {
			for (Path child : stream) {
				String name = child.getFileName() == null ? "" : child.getFileName().toString();
				if (name.startsWith(".")) continue;
				try {
					if (Files.isDirectory(child)) {
						children.add(child);
					}
				} catch (SecurityException ignored) {
				}
			}
		}
		children.sort(Comparator
				.comparing((Path child) -> !looksLikeMigrationSource(child), Boolean::compare)
				.thenComparing(
						path -> path.getFileName() == null
								? ""
								: path.getFileName().toString().toLowerCase(Locale.ROOT)
				));

		List<Map<String, Object>> entries = new ArrayList<>();
		boolean truncated = false;
		for (Path child : children) {
			if (entries.size() >= 500) {
				truncated = true;
				break;
			}
			boolean rawServer = Files.isRegularFile(child.resolve("server.properties"));
			boolean mcdrRoot = Files.isRegularFile(child.resolve("server").resolve("server.properties"));
			Path serverDir = mcdrRoot ? child.resolve("server") : child;
			Map<String, Object> entry = new LinkedHashMap<>();
			entry.put("name", child.getFileName() == null ? child.toString() : child.getFileName().toString());
			entry.put("path", child.toAbsolutePath().normalize().toString());
			entry.put("serverCandidate", rawServer || mcdrRoot);
			entry.put("mcdrRoot", mcdrRoot);
			entry.put("hasMods", Files.isDirectory(serverDir.resolve("mods")));
			entry.put("hasWorld", Files.isDirectory(serverDir.resolve("world")));
			entry.put("hasPrimeBackup", Files.isRegularFile(
					serverDir.resolve("pb_files").resolve("prime_backup.db")
			));
			entries.add(entry);
		}

		List<Map<String, Object>> shortcuts = new ArrayList<>();
		addDirectoryShortcut(shortcuts, "home", "用户目录", Path.of(System.getProperty("user.home", "")));
		addDirectoryShortcut(shortcuts, "serverParent", "服务器上级目录", defaultStart);
		addDirectoryShortcut(shortcuts, "initialRoot", "当前主服目录", initialRoot);
		for (File root : File.listRoots()) {
			addDirectoryShortcut(shortcuts, "root", root.getPath(), root.toPath());
		}

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("path", current.toString());
		output.put("name", current.getFileName() == null ? current.toString() : current.getFileName().toString());
		output.put("parent", current.getParent() == null ? null : current.getParent().toString());
		output.put("entries", entries);
		output.put("shortcuts", shortcuts);
		output.put("truncated", truncated);
		return output;
	}

	private static boolean looksLikeMigrationSource(Path directory) {
		return Files.isRegularFile(directory.resolve("server.properties"))
				|| Files.isRegularFile(directory.resolve("server").resolve("server.properties"));
	}

	private static void addDirectoryShortcut(
			List<Map<String, Object>> shortcuts,
			String key,
			String label,
			Path path
	) {
		if (path == null) return;
		Path normalized;
		try {
			normalized = path.toAbsolutePath().normalize();
		} catch (RuntimeException ignored) {
			return;
		}
		if (!Files.isDirectory(normalized)) return;
		boolean duplicate = shortcuts.stream()
				.anyMatch(item -> String.valueOf(item.get("path")).equals(normalized.toString()));
		if (duplicate) return;
		Map<String, Object> item = new LinkedHashMap<>();
		item.put("key", key);
		item.put("label", label);
		item.put("path", normalized.toString());
		shortcuts.add(item);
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

	synchronized Map<String, Object> updateInstance(Map<String, Object> body) throws IOException {
		String id = stringValue(body.get("id")).trim();
		if (id.isBlank()) throw new IllegalArgumentException("缺少实例 ID");
		InstanceRecord record = requireInstance(id);
		Map<String, String> rootChanges = new LinkedHashMap<>();
		if (body.containsKey("autoStart")) {
			boolean autoStart = boolValue(body.get("autoStart"), record.autoStart);
			record.autoStart = autoStart;
			rootChanges.put("autoStartServer", Boolean.toString(autoStart));
		}
		if (body.containsKey("name")) {
			String name = stringValue(body.get("name")).trim();
			if (name.isBlank()) throw new IllegalArgumentException("实例名称不能为空");
			if (name.length() > 80) throw new IllegalArgumentException("实例名称不能超过 80 个字符");
			record.name = name;
			rootChanges.put("instanceName", name);
		}
		if (body.containsKey("description")) {
			String description = stringValue(body.get("description")).trim();
			if (description.length() > 400) throw new IllegalArgumentException("实例说明不能超过 400 个字符");
			record.description = description;
		}
		if (body.containsKey("role")) {
			record.role = normalizeRole(stringValue(body.get("role")));
		}
		if (body.containsKey("transferAddress")) {
			record.transferAddress = normalizeTransferAddress(stringValue(body.get("transferAddress")));
		}
		if (body.containsKey("enabled")) {
			record.enabled = boolValue(body.get("enabled"), record.enabled);
		}
		if (record.primary && !rootChanges.isEmpty()) {
			rootConfig.update(rootChanges);
		}
		saveRegistry();
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("updated", true);
		output.put("instance", instanceSummary(record));
		return output;
	}

	Map<String, Object> deleteInstance(Map<String, Object> body)
			throws IOException, InterruptedException {
		return withOperation("删除实例", () -> deleteInstanceInternal(body));
	}

	private Map<String, Object> deleteInstanceInternal(Map<String, Object> body)
			throws IOException, InterruptedException {
		String id = stringValue(body.get("id")).trim();
		if (id.isBlank()) {
			throw new IllegalArgumentException("缺少实例 ID");
		}
		InstanceRecord record = records.get(id);
		if (record == null) {
			throw ErrorCatalog.coded(
					ErrorCatalog.E_INSTANCE_NOT_FOUND,
					404,
					ErrorCatalog.params("id", id),
					null
			);
		}
		if (record.primary) {
			throw ErrorCatalog.primaryInstanceProtected();
		}
		String confirm = stringValue(body.get("confirm")).trim();
		String confirmName = stringValue(body.get("confirmName")).trim();
		boolean deleteData = boolValue(body.get("deleteData"), false);
		boolean deleteDataConfirmed = boolValue(body.get("deleteDataConfirmed"), false);
		if (!"delete-instance".equals(confirm)
				|| confirmName.isBlank()
				|| !confirmName.equals(record.name)) {
			throw ErrorCatalog.deleteConfirmationRequired();
		}
		if (deleteData && !deleteDataConfirmed) {
			throw ErrorCatalog.deleteDataConfirmationRequired();
		}

		Path serverDir = resolveInsideRoot(record.serverDirectory);
		Path workspaceDir = resolveInsideRoot(record.workspaceDirectory);
		Path configFile = resolveInsideRoot(record.configPath);
		Path instanceDir = controlRoot.resolve("instances").resolve(record.id).normalize();
		ensureInsideRoot(instanceDir);

		boolean managerOnline = isManagerHealthy(record);
		if (managerOnline) {
			Map<String, Object> status = fetchInstanceStatus(record);
			if (boolValue(status.get("mcdrOnline"), false)
					|| boolValue(status.get("minecraftOnline"), false)
					|| boolValue(status.get("minecraftActive"), false)
					|| boolValue(status.get("minecraftStarting"), false)) {
				throw ErrorCatalog.instanceRunning(record.name);
			}
		}
		String worldName = property(
				serverDir.resolve("server.properties"),
				"level-name",
				"world"
		);
		if (isMinecraftServerDirectoryRunning(serverDir, worldName)) {
			throw ErrorCatalog.instanceRunning(record.name);
		}

		if (deleteData) {
			if (record.primary
					|| serverDir.equals(initialRoot)
					|| !serverDir.startsWith(instanceDir)
					|| !workspaceDir.startsWith(instanceDir)
					|| !configFile.startsWith(instanceDir)) {
				throw ErrorCatalog.deleteDataUnsafe(record.name);
			}
		}

		ImportantFileBackup backup;
		try {
			backup = backupImportantFiles(record, deleteData);
		} catch (IOException | RuntimeException e) {
			throw ErrorCatalog.deleteBackupFailed(e);
		}

		stopChildManager(record);
		if (deleteData) {
			deleteTreeStrict(instanceDir);
			if (Files.exists(instanceDir)) {
				throw ErrorCatalog.coded(
						ErrorCatalog.E_DELETE_DATA_UNSAFE,
						409,
						ErrorCatalog.params("instance", record.name),
						"实例数据目录未能完全删除，实例登记已保留，请检查文件占用或权限后重试",
						null
				);
			}
		}

		synchronized (this) {
			records.remove(record.id);
			if (record.id.equals(defaultInstanceId)) {
				defaultInstanceId = records.values().stream()
						.filter(item -> item.primary)
						.map(item -> item.id)
						.findFirst()
						.orElseGet(() -> records.keySet().stream().findFirst().orElse(""));
			}
			saveRegistry();
		}
		syncVelocityConfig();

		String message = "实例 " + record.name + " 已删除；关键文件已备份到 "
				+ backup.relativePath();
		if (deleteData) {
			message += "，实例全部数据已永久删除";
		} else {
			message += "，实例文件保留在磁盘";
		}
		List<Map<String, String>> details = new ArrayList<>();
		details.add(Map.of("label", "实例 ID", "value", record.id));
		details.add(Map.of("label", "数据目录", "value",
				deleteData ? "已删除全部实例数据" : "仅移除登记，文件保留"));
		details.add(Map.of("label", "重要文件备份", "value", backup.relativePath()));
		details.add(Map.of("label", "备份文件数", "value",
				Integer.toString(backup.copied().size())));
		if (!backup.skipped().isEmpty()) {
			details.add(Map.of("label", "跳过项", "value",
					String.join("；", backup.skipped())));
		}
		try {
			controlMessages.add(
					"server",
					"warning",
					"实例已删除：" + record.name,
					message,
					deleteData
							? "实例已从控制中心注册表移除，且实例目录下的世界、模组、插件和备份数据已永久删除。"
							: "实例已从控制中心注册表移除，但实例文件仍保留在原目录中，可由管理员手动处理。",
					details,
					null
			);
		} catch (IOException ignored) {
		}

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("deleted", true);
		output.put("id", record.id);
		output.put("name", record.name);
		output.put("dataDeleted", deleteData);
		output.put("filesRetained", !deleteData);
		output.put("backupPath", backup.relativePath());
		output.put("copiedFiles", backup.copied());
		output.put("skippedFiles", backup.skipped());
		output.put("message", message);
		return output;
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
		Properties serverProperties = loadProperties(serverDir.resolve("server.properties"));
		int gamePort = parseInt(serverProperties.getProperty("server-port", ""), 25565);
		String serverIp = serverProperties.getProperty("server-ip", "");
		String worldName = serverProperties.getProperty("level-name", "world").trim();
		if (worldName.isBlank()) worldName = "world";
		boolean running = isMinecraftServerDirectoryRunning(serverDir, worldName);
		boolean portListening = isPortListening(gamePort, serverIp);
		boolean existingInstanceConflict = false;
		for (InstanceRecord record : snapshotRecords()) {
			if (effectiveGamePort(record) == gamePort) {
				existingInstanceConflict = true;
				break;
			}
		}
		boolean portConflict = portListening || existingInstanceConflict;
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
		output.put("directoryLocked", running);
		output.put("worldName", worldName);
		output.put("worldExists", Files.isDirectory(serverDir.resolve(worldName)));
		output.put("portListening", portListening);
		output.put("existingInstanceConflict", existingInstanceConflict);
		output.put("portConflict", portConflict);
		output.put("modCount", countJarFiles(serverDir.resolve("mods")));
		output.put("primeBackupDatabase", Files.isRegularFile(
				serverDir.resolve("pb_files").resolve("prime_backup.db")
		));
		List<String> warnings = new ArrayList<>();
		if (running) {
			warnings.add("该源目录的 " + worldName + "/session.lock 正被占用，说明此目录中的 Minecraft 正在运行");
		}
		if (portListening) {
			warnings.add("配置端口 " + gamePort + " 正被其他进程占用；可能是原服务器或同机其他程序");
		}
		if (existingInstanceConflict) {
			warnings.add("端口 " + gamePort + " 与现有控制中心实例冲突，导入后需要修改副本端口");
		}
		if (serverJar == null) {
			warnings.add("未检测到 Fabric 服务端启动 JAR，导入后需要补齐");
		}
		if (fabricMod == null) {
			warnings.add("未检测到 PrimeBackup Porting Fabric 模组，导入后可从主服补齐");
		}
		if (mcdrRoot) {
			warnings.add("检测到 MCDR 根目录结构：本次只复制 server/，原 MCDR 配置与第三方插件保持不动");
		}
		output.put("warnings", warnings);
		output.put("canImport", !running);
		output.put("message", running
				? "检测到所选目录仍被 Minecraft 占用。请在该服务器执行 save-all flush 并完全停服后再预检。"
				: portListening
					? "所选副本目录本身未被占用，但配置端口正被其他程序使用。可以导入；启动副本前请先在“网络与端口”中修改端口。"
					: existingInstanceConflict
						? "源目录已停止，但端口与现有实例冲突。导入后需先修改副本端口再启动。"
						: "预检通过，可以导入。源目录不会被修改，导入的实例默认保持停止状态。");
		return output;
	}

	Map<String, Object> importMigration(Map<String, Object> body) throws IOException {
		String migrationId = stringValue(body.get("migrationId")).trim();
		MigrationCandidate candidate = pendingMigrations.get(migrationId);
		if (candidate == null) {
			throw new IllegalArgumentException("迁移预检已过期，请重新预检");
		}
		if (candidate.runningAtScan || isMinecraftServerDirectoryRunning(
				candidate.serverDirectory,
				property(candidate.serverDirectory.resolve("server.properties"), "level-name", "world")
		)) {
			throw new IllegalStateException("所选源目录仍被 Minecraft 占用，控制中心不会复制正在写入的世界；请先完成停服");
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
		String action = stringValue(body.get("action"));
		String label = action.endsWith("_all") ? "批量实例启停操作" : "实例启停操作";
		return withOperation(label, () -> actionInternal(body));
	}

	private Map<String, Object> actionInternal(Map<String, Object> body)
			throws IOException, InterruptedException {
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
			Map<Integer, InstanceRecord> claimedPorts = new LinkedHashMap<>();
			if (action.equals("start_all")) {
				for (InstanceRecord record : snapshotRecords()) {
					if (record.enabled && record.primary) {
						claimedPorts.put(effectiveGamePort(record), record);
					}
				}
			}
			List<Map<String, Object>> results = new ArrayList<>();
			int succeeded = 0;
			int failed = 0;
			List<String> failureDetails = new ArrayList<>();
			for (InstanceRecord record : snapshotRecords()) {
				if (!record.enabled) continue;
				Map<String, Object> item = new LinkedHashMap<>();
				item.put("id", record.id);
				item.put("name", record.name);
				item.put("gamePort", effectiveGamePort(record));
				if (action.equals("start_all") && isInstanceDeleted(record)) {
					ErrorCatalog.Problem problem = ErrorCatalog.problem(
							ErrorCatalog.E_INSTANCE_DELETED,
							ErrorCatalog.params("instance", record.name)
					);
					item.put("ok", false);
					item.put("error", problem.message());
					item.put("errorCode", problem.code());
					item.put("errorParams", problem.params());
					failed++;
					failureDetails.add(record.name + "：" + problem.display());
					publishControlFailure(action, record.name, problem);
					results.add(item);
					continue;
				}
				try {
					item.putAll(action.equals("start_all")
							? startInstanceServices(record, claimedPorts)
							: stopInstanceServices(record));
					item.put("ok", true);
					succeeded++;
				} catch (Exception e) {
					ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
					item.put("ok", false);
					item.put("error", problem.message());
					item.put("errorCode", problem.code());
					item.put("errorParams", problem.params());
					failed++;
					failureDetails.add(
							record.name + "：[" + problem.code() + "] " + problem.message()
					);
					publishControlFailure(action, record.name, problem);
				}
				results.add(item);
			}
			if (action.equals("start_all") && velocity.isEnabled()) {
				try {
					proxyResult = velocity.start(velocityBackends(), reservedNonProxyPorts());
					proxyResult.put("ok", true);
				} catch (Exception e) {
					ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
					proxyResult = new LinkedHashMap<>();
					proxyResult.put("ok", false);
					proxyResult.put("error", problem.message());
					proxyResult.put("errorCode", problem.code());
					proxyResult.put("errorParams", problem.params());
					failed++;
					failureDetails.add("Velocity 代理：" + problem.display());
					publishControlFailure(action, "Velocity 代理", problem);
				}
			}
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("action", action);
			output.put("results", results);
			output.put("succeeded", succeeded);
			output.put("failed", failed);
			output.put(
					"message",
					batchActionSummary(action, succeeded, failed, failureDetails)
			);
			if (!proxyResult.isEmpty()) output.put("velocity", proxyResult);
			return output;
		}
		if (id.isBlank()) {
			throw new IllegalArgumentException("该操作需要实例 ID");
		}
		InstanceRecord record = requireInstance(id);
		if (isInstanceDeleted(record)
				&& !action.equals("stop")
				&& !action.equals("stop_agent")) {
			throw ErrorCatalog.instanceDeleted(record.name);
		}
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
		return withOperation("玩家切服", () -> switchPlayerInternal(body));
	}

	private Map<String, Object> switchPlayerInternal(Map<String, Object> body)
			throws IOException, InterruptedException {
		String sourceId = stringValue(body.get("sourceInstanceId")).trim();
		String targetId = stringValue(body.get("id")).trim();
		String player = stringValue(body.get("player")).trim();
		String playerUuid = normalizeCompactUuid(stringValue(body.get("uuid")));
		if (targetId.isBlank() || player.isBlank()) {
			throw new IllegalArgumentException("目标实例和玩家不能为空");
		}
		if (!sourceId.isBlank() && sourceId.equals(targetId)) {
			throw new IllegalStateException("玩家已经在该实例中");
		}
		InstanceRecord target = requireInstance(targetId);
		assertInstanceUsable(target);
		if (!target.enabled) {
			throw new IllegalStateException("目标实例已禁用：" + target.name);
		}
		String whitelistDenied = targetWhitelistDenial(target, player, playerUuid);
		if (whitelistDenied != null) {
			throw new IllegalStateException(whitelistDenied);
		}
		TransferTarget transferTarget = transferTarget(target);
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
		if (!acceptsTransfers(target)) {
			throw new IllegalStateException(
					"目标实例尚未在 server.properties 中启用 accepts-transfers=true"
			);
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("proxy", false);
		output.put("id", target.id);
		output.put("name", target.name);
		output.put("host", transferTarget.host());
		output.put("port", transferTarget.port());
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

	Map<String, Object> syncSource(String instanceId) throws IOException {
		InstanceRecord record = requireInstance(instanceId);
		Map<String, Object> output = accessSyncSource(instanceId);
		WorldSnapshot world = loadWorldSnapshot(record);
		output.put("world", world.toMap());
		BackupDatabase.Result backups = BackupDatabase.read(backupDatabasePath(record), 500);
		output.put("backups", backups.backups());
		output.put("backupStorage", backups.summary());
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		Path workspace = resolveInsideRoot(record.workspaceDirectory);
		Map<String, Object> contentCounts = new LinkedHashMap<>();
		contentCounts.put("fabricMods", scanFabricMods(serverDir.resolve("mods")).size());
		contentCounts.put("mcdrPlugins", scanMcdrPlugins(workspace.resolve("mcdr").resolve("plugins")).size());
		output.put("contentCounts", contentCounts);
		output.put("plugins", PluginAvailability.scan(workspace));
		return output;
	}

	Map<String, Object> instanceStorage(String instanceId) throws IOException {
		InstanceRecord record = requireInstance(instanceId);
		WorldSnapshot world = loadWorldSnapshot(record);
		BackupDatabase.Result backups = BackupDatabase.read(backupDatabasePath(record), 1);
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("instance", Map.of(
				"id", record.id,
				"name", record.name,
				"role", record.role,
				"primary", record.primary
		));
		output.put("world", world.toMap());
		output.put("backups", backups.summary());
		output.put("serverDirectory", record.serverDirectory);
		output.put("workspaceDirectory", record.workspaceDirectory);
		output.put("pbFilesDirectory", relative(
				initialRoot,
				resolveInsideRoot(record.serverDirectory).resolve("pb_files")
		));
		output.put("plugins", PluginAvailability.scan(resolveInsideRoot(record.workspaceDirectory)));
		return output;
	}

	Map<String, Object> backupSchedule(String instanceId) throws IOException {
		InstanceRecord record = requireInstance(instanceId);
		if (!PluginAvailability.primeBackupEnabled(resolveInsideRoot(record.workspaceDirectory))) {
			throw new IllegalStateException("PrimeBackup 插件未安装或已禁用，无法配置定时备份");
		}
		if (isManagerHealthy(record)) {
			try {
				HttpResponse<byte[]> response = childRequest(
						record,
						"GET",
						"/api/v1/pb/scheduled",
						null,
						Duration.ofSeconds(10)
				);
				if (response.statusCode() == 200) {
					return parseJsonMap(response.body());
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (Exception ignored) {
			}
		}
		Map<String, Object> output = new LinkedHashMap<>(
				BackupScheduleStore.read(backupScheduleConfigFile(record))
		);
		output.put("runtimeAvailable", false);
		output.put("mcdrOnline", isPortListening(record.bridgePort, "127.0.0.1"));
		output.put("reloadRequired", false);
		return output;
	}

	synchronized Map<String, Object> updateBackupSchedule(Map<String, Object> body)
			throws IOException, InterruptedException {
		String instanceId = stringValue(body.get("instanceId")).trim();
		if (instanceId.isBlank()) throw new IllegalArgumentException("缺少实例 ID");
		InstanceRecord record = requireInstance(instanceId);
		if (!PluginAvailability.primeBackupEnabled(resolveInsideRoot(record.workspaceDirectory))) {
			throw new IllegalStateException("PrimeBackup 插件未安装或已禁用，无法配置定时备份");
		}
		Map<String, Object> payload = new LinkedHashMap<>(body);
		payload.remove("instanceId");
		if (isManagerHealthy(record)) {
			HttpResponse<byte[]> response = null;
			try {
				response = childRequest(
						record,
						"POST",
						"/api/v1/pb/scheduled",
						GSON.toJson(payload),
						Duration.ofSeconds(30)
				);
			} catch (IOException ignored) {
				// Fall back to writing the shared config file when the child agent is unavailable.
			}
			if (response != null) {
				if (response.statusCode() == 200) {
					return parseJsonMap(response.body());
				}
				String message = extractMessage(response.body(), "保存定时备份配置失败");
				if (response.statusCode() >= 400 && response.statusCode() < 500) {
					throw new IllegalArgumentException(message);
				}
				throw new IOException(message);
			}
		}
		Map<String, Object> output = new LinkedHashMap<>(BackupScheduleStore.write(
				backupScheduleConfigFile(record),
				payload,
				resolveInsideRoot(record.serverDirectory).resolve("pb_files")
		));
		output.put("runtimeAvailable", false);
		output.put("mcdrOnline", isPortListening(record.bridgePort, "127.0.0.1"));
		output.put("reloadRequested", false);
		output.put("reloadRequired", true);
		output.put(
				"message",
				"定时备份配置已保存；实例控制代理离线，配置将在下次启动时生效"
		);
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
			Map<String, Object> changes = accessChanges(
					effectiveSource, targetSnapshot, plan.sections, mode, selection
			);
			boolean hasChanges = accessChangesPresent(changes);
			AccessSyncDecision decision = evaluateAccessSync(targetSnapshot, changes);
			Map<String, Object> targetResult = new LinkedHashMap<>();
			targetResult.put("id", target.id);
			targetResult.put("name", target.name);
			targetResult.put("primary", target.primary);
			targetResult.put("blocked", !decision.blockedReason.isBlank());
			targetResult.put("blockedReason", decision.blockedReason);
			targetResult.put("minecraftOnline", targetSnapshot.minecraftOnline);
			targetResult.put("mcdrOnline", targetSnapshot.mcdrOnline);
			targetResult.put("changes", changes);
			targetResult.put("hasChanges", hasChanges);
			targetResult.put("backupWillBeCreated", true);
			targetResult.put("runtimeMode", decision.runtimeMode);
			targetResult.put("runtimeNote", decision.runtimeNote);
			targetResult.put("requiresRestart", decision.requiresRestart);
			targetResult.put("hotReload", decision.hotReload);
			targetResult.put("hotReloadCommands", decision.hotReloadSteps.stream()
					.map(HotReloadStep::command)
					.toList());
			if (!decision.blockedReason.isBlank()) canApply = false;
			targetOutputs.add(targetResult);
		}
		output.put("targets", targetOutputs);
		output.put("canApply", canApply);
		output.put("warnings", accessSyncWarnings(plan.sections, mode, selection));
		return output;
	}

	Map<String, Object> applyAccessSync(Map<String, Object> body) throws IOException {
		return withOperationIo("玩家与权限同步", () -> applyAccessSyncInternal(body));
	}

	private Map<String, Object> applyAccessSyncInternal(Map<String, Object> body) throws IOException {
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
		Map<String, AccessSyncDecision> decisions = new LinkedHashMap<>();
		for (String targetId : plan.targetIds) {
			InstanceRecord target = requireInstance(targetId);
			AccessSnapshot fresh = loadAccessSnapshot(target);
			AccessSnapshot previewSnapshot = plan.targetSnapshots.get(targetId);
			if (previewSnapshot == null || !fresh.fingerprint.equals(previewSnapshot.fingerprint)) {
				throw new IllegalStateException("目标实例 " + target.name + " 的配置在预览后发生变化，请重新预览");
			}
			Map<String, Object> changes = accessChanges(
					effectiveSource, fresh, plan.sections, plan.mode, plan.selection
			);
			AccessSyncDecision decision = evaluateAccessSync(fresh, changes);
			if (!decision.blockedReason.isBlank()) {
				throw new IllegalStateException("目标实例 " + target.name + "：" + decision.blockedReason);
			}
			freshTargets.put(targetId, fresh);
			decisions.put(targetId, decision);
		}

		String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
				.withZone(ZoneOffset.UTC)
				.format(java.time.Instant.now());
		Path backupRoot = controlRoot.resolve("backups").resolve("access-sync")
				.resolve(stamp + "-" + previewId.substring(0, 8));
		ensureInsideRoot(backupRoot);
		Files.createDirectories(backupRoot);
		List<Map<String, Object>> results = new ArrayList<>();
		List<Map<String, Object>> hotReloadResults = new ArrayList<>();
		List<String> hotReloadWarnings = new ArrayList<>();
		for (String targetId : plan.targetIds) {
			InstanceRecord target = requireInstance(targetId);
			AccessSnapshot targetSnapshot = freshTargets.get(targetId);
			AccessSyncDecision decision = decisions.get(targetId);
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
			item.put("runtimeMode", decision.runtimeMode);
			item.put("runtimeNote", decision.runtimeNote);
			item.put("hotReload", decision.hotReload);
			List<String> targetReloadWarnings = new ArrayList<>();
			List<String> appliedCommands = new ArrayList<>();
			for (HotReloadStep step : decision.hotReloadSteps) {
				Map<String, Object> commandResult = runInstanceCommand(target, step.kind, step.command);
				if (Boolean.TRUE.equals(commandResult.get("accepted"))) {
					appliedCommands.add(step.command);
					Map<String, Object> hotEntry = new LinkedHashMap<>();
					hotEntry.put("instanceId", target.id);
					hotEntry.put("instanceName", target.name);
					hotEntry.put("command", step.command);
					hotReloadResults.add(hotEntry);
				} else {
					String warning = "目标实例 " + target.name + " 的自动热重载命令未提交："
							+ stringValue(commandResult.get("message"))
							+ "（文件已更新，可手动执行 " + step.command + "）";
					targetReloadWarnings.add(warning);
					hotReloadWarnings.add(warning);
				}
			}
			item.put("hotReloadedCommands", appliedCommands);
			if (!targetReloadWarnings.isEmpty()) item.put("warnings", targetReloadWarnings);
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
		output.put("hotReloaded", hotReloadResults);
		if (!hotReloadWarnings.isEmpty()) output.put("warnings", hotReloadWarnings);
		output.put("message", hotReloadResults.isEmpty()
				? "跨实例玩家与权限配置已按预览完成同步；修改前的文件已备份"
				: "跨实例玩家与权限配置已同步，并已提交在线热重载；修改前的文件已备份");
		return output;
	}

	Map<String, Object> previewWorldSync(Map<String, Object> body) throws IOException {
		String sourceId = stringValue(body.get("sourceInstanceId")).trim();
		if (sourceId.isBlank()) throw new IllegalArgumentException("请选择来源实例");
		InstanceRecord source = requireInstance(sourceId);
		List<String> requestedTargets = stringList(body.get("targetInstanceIds"));
		if (requestedTargets.isEmpty()) throw new IllegalArgumentException("至少选择一个目标实例");

		WorldSnapshot sourceWorld = loadWorldSnapshot(source);
		if (!sourceWorld.exists) {
			throw new IllegalArgumentException("来源实例没有可同步的地图目录：" + sourceWorld.worldName);
		}
		long now = System.currentTimeMillis();
		pendingWorldSyncs.entrySet().removeIf(entry -> now - entry.getValue().createdAt > ACCESS_PREVIEW_TTL_MS);

		List<String> targetIds = new ArrayList<>();
		List<Map<String, Object>> targets = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		boolean canApply = true;
		if (sourceWorld.minecraftOnline || sourceWorld.minecraftStarting) {
			canApply = false;
			warnings.add("来源实例 Minecraft 正在运行，请先停止来源实例后再同步地图");
		}
		if (sourceWorld.symlinkCount > 0) {
			canApply = false;
			warnings.add("来源地图包含符号链接，无法安全同步");
		}
		for (String targetId : requestedTargets) {
			if (targetId.equals(source.id) || targetIds.contains(targetId)) continue;
			InstanceRecord target = requireInstance(targetId);
			WorldSnapshot targetWorld = loadWorldSnapshot(target);
			String blockedReason = null;
			if (targetWorld.minecraftOnline || targetWorld.minecraftStarting) {
				blockedReason = "目标 Minecraft 正在运行，请先停止该实例后再同步地图";
			} else if (targetWorld.symlinkCount > 0) {
				blockedReason = "目标地图包含符号链接，无法安全备份和替换";
			} else if (targetWorld.absoluteWorldPath.equals(sourceWorld.absoluteWorldPath)) {
				blockedReason = "来源与目标指向同一个世界目录";
			}
			Map<String, Object> targetResult = new LinkedHashMap<>();
			targetResult.put("id", target.id);
			targetResult.put("name", target.name);
			targetResult.put("primary", target.primary);
			targetResult.put("blocked", blockedReason != null);
			targetResult.put("blockedReason", blockedReason == null ? "" : blockedReason);
			targetResult.put("minecraftOnline", targetWorld.minecraftOnline);
			targetResult.put("minecraftStarting", targetWorld.minecraftStarting);
			targetResult.put("mcdrOnline", targetWorld.mcdrOnline);
			targetResult.put("targetWorld", targetWorld.toMap());
			targetResult.put("hasChanges", true);
			Map<String, Object> changes = new LinkedHashMap<>();
			changes.put("sourceWorldName", sourceWorld.worldName);
			changes.put("targetWorldName", targetWorld.worldName);
			changes.put("sourceFileCount", sourceWorld.fileCount);
			changes.put("sourceTotalBytes", sourceWorld.totalBytes);
			changes.put("targetExists", targetWorld.exists);
			changes.put("targetFileCount", targetWorld.fileCount);
			changes.put("targetTotalBytes", targetWorld.totalBytes);
			changes.put("backupWillBeCreated", true);
			targetResult.put("changes", changes);
			if (blockedReason != null) canApply = false;
			targetIds.add(target.id);
			targets.add(targetResult);
		}
		if (targetIds.isEmpty()) throw new IllegalArgumentException("目标实例不能与来源实例相同");
		warnings.add("覆盖前会把目标实例现有地图备份到控制中心备份目录");
		warnings.add("只同步世界目录；目标实例的 server.properties、端口、权限、Mod 与插件保持不变");

		String previewId = UUID.randomUUID().toString();
		WorldSyncPlan plan = new WorldSyncPlan();
		plan.previewId = previewId;
		plan.sourceId = source.id;
		plan.sourceName = source.name;
		plan.sourceFingerprint = sourceWorld.fingerprint;
		plan.sourceWorldName = sourceWorld.worldName;
		plan.targetIds = List.copyOf(targetIds);
		plan.createdAt = now;
		pendingWorldSyncs.put(previewId, plan);

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("previewId", previewId);
		output.put("source", Map.of(
				"id", source.id,
				"name", source.name,
				"primary", source.primary,
				"minecraftOnline", sourceWorld.minecraftOnline,
				"mcdrOnline", sourceWorld.mcdrOnline
		));
		output.put("world", sourceWorld.toMap());
		output.put("targets", targets);
		output.put("canApply", canApply);
		output.put("warnings", warnings);
		output.put("createdAt", java.time.Instant.ofEpochMilli(now).toString());
		output.put("expiresAt", java.time.Instant.ofEpochMilli(now + ACCESS_PREVIEW_TTL_MS).toString());
		return output;
	}

	Map<String, Object> applyWorldSync(Map<String, Object> body) throws IOException {
		return withOperationIo("地图同步", () -> applyWorldSyncInternal(body));
	}

	private Map<String, Object> applyWorldSyncInternal(Map<String, Object> body) throws IOException {
		String previewId = stringValue(body.get("previewId")).trim();
		if (previewId.isBlank()) throw new IllegalArgumentException("缺少预览 ID，请先执行预览");
		if (!boolValue(body.get("confirm"), false)) {
			throw new IllegalArgumentException("跨实例地图同步需要明确确认");
		}
		WorldSyncPlan plan = pendingWorldSyncs.get(previewId);
		if (plan == null || System.currentTimeMillis() - plan.createdAt > ACCESS_PREVIEW_TTL_MS) {
			pendingWorldSyncs.remove(previewId);
			throw new IllegalStateException("地图同步预览已过期或不存在，请重新预览");
		}
		InstanceRecord source = requireInstance(plan.sourceId);
		WorldSnapshot freshSource = loadWorldSnapshot(source);
		if (!freshSource.exists || !freshSource.fingerprint.equals(plan.sourceFingerprint)) {
			throw new IllegalStateException("来源地图在预览后发生变化，请重新预览");
		}
		if (freshSource.minecraftOnline || freshSource.minecraftStarting) {
			throw new IllegalStateException("来源实例 Minecraft 正在运行，请先停止来源实例");
		}
		if (freshSource.symlinkCount > 0) {
			throw new IllegalStateException("来源地图包含符号链接，无法安全同步");
		}

		String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
				.withZone(ZoneOffset.UTC)
				.format(java.time.Instant.now());
		Path backupRoot = controlRoot.resolve("backups").resolve("world-sync")
				.resolve(stamp + "-" + previewId.substring(0, 8));
		ensureInsideRoot(backupRoot);
		Files.createDirectories(backupRoot);
		List<Map<String, Object>> results = new ArrayList<>();
		Path sourceWorldPath = freshSource.absoluteWorldPath;
		for (String targetId : plan.targetIds) {
			InstanceRecord target = requireInstance(targetId);
			WorldSnapshot targetWorld = loadWorldSnapshot(target);
			if (targetWorld.minecraftOnline || targetWorld.minecraftStarting) {
				throw new IllegalStateException("目标实例 " + target.name + " 的 Minecraft 正在运行，请先停止");
			}
			if (targetWorld.symlinkCount > 0) {
				throw new IllegalStateException("目标实例 " + target.name + " 的地图包含符号链接");
			}
			if (targetWorld.absoluteWorldPath.equals(sourceWorldPath)) {
				throw new IllegalStateException("来源与目标指向同一个世界目录");
			}
			Path targetWorldPath = targetWorld.absoluteWorldPath;
			Path targetBackup = backupRoot.resolve(target.id).resolve(targetWorld.worldName);
			boolean targetExisted = Files.isDirectory(targetWorldPath);
			if (targetExisted) {
				copyPath(targetWorldPath, targetBackup);
			}
			Path staging = targetWorldPath.resolveSibling(
					"." + targetWorldPath.getFileName() + ".primebackup-sync-" + previewId.substring(0, 8) + ".tmp"
			);
			ensureInsideRoot(staging);
			try {
				deleteTree(staging);
				copyPath(sourceWorldPath, staging);
				deleteTree(targetWorldPath);
				try {
					Files.move(staging, targetWorldPath, StandardCopyOption.ATOMIC_MOVE);
				} catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
					Files.move(staging, targetWorldPath, StandardCopyOption.REPLACE_EXISTING);
				}
			} catch (Exception e) {
				deleteTree(staging);
				if (targetExisted) {
					try {
						deleteTree(targetWorldPath);
						copyPath(targetBackup, targetWorldPath);
					} catch (Exception restoreError) {
						e.addSuppressed(restoreError);
					}
				}
				throw new IOException(
						"同步地图到 " + target.name + " 失败，已尝试恢复目标原地图：" + rootMessage(e),
						e
				);
			}
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("id", target.id);
			item.put("name", target.name);
			item.put("sourceWorldName", freshSource.worldName);
			item.put("targetWorldName", targetWorld.worldName);
			item.put("fileCount", freshSource.fileCount);
			item.put("totalBytes", freshSource.totalBytes);
			item.put("replacedExisting", targetExisted);
			item.put("backupDirectory", targetExisted ? relative(initialRoot, targetBackup) : "");
			results.add(item);
		}
		Map<String, Object> manifest = new LinkedHashMap<>();
		manifest.put("schemaVersion", 1);
		manifest.put("createdAt", java.time.Instant.now().toString());
		manifest.put("sourceInstanceId", source.id);
		manifest.put("sourceInstanceName", source.name);
		manifest.put("sourceWorldName", freshSource.worldName);
		manifest.put("targetInstanceIds", plan.targetIds);
		manifest.put("results", results);
		Files.writeString(
				backupRoot.resolve("manifest.json"),
				GSON.toJson(manifest),
				StandardCharsets.UTF_8
		);
		pendingWorldSyncs.remove(previewId);
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("previewId", previewId);
		output.put("backupDirectory", relative(initialRoot, backupRoot));
		output.put("results", results);
		output.put("message", "跨实例地图同步完成；目标原地图已备份，未修改目标服务器配置");
		return output;
	}

	Map<String, Object> previewBackupSync(Map<String, Object> body) throws IOException {
		String sourceId = stringValue(body.get("sourceInstanceId")).trim();
		if (sourceId.isBlank()) throw new IllegalArgumentException("请选择来源实例");
		InstanceRecord source = requireInstance(sourceId);
		if (!PluginAvailability.primeBackupEnabled(resolveInsideRoot(source.workspaceDirectory))) {
			throw new IllegalArgumentException("来源实例未安装或未启用 PrimeBackup 插件");
		}
		List<String> requestedTargets = stringList(body.get("targetInstanceIds"));
		if (requestedTargets.isEmpty()) throw new IllegalArgumentException("至少选择一个目标实例");
		List<Long> backupIds = longList(body.get("backupIds"));
		if (backupIds.isEmpty()) throw new IllegalArgumentException("至少选择一个要同步的备份快照");

		BackupDatabase.Result sourceDb = BackupDatabase.read(backupDatabasePath(source), 2000);
		if (!sourceDb.available()) {
			throw new IllegalArgumentException("来源实例的 PrimeBackup 数据库不可用：" + sourceDb.error());
		}
		Map<Long, Map<String, Object>> sourceById = backupsById(sourceDb.backups());
		Map<Long, Map<String, Object>> selectedBackups = new LinkedHashMap<>();
		Map<String, String> sourceKeys = new LinkedHashMap<>();
		for (Long id : backupIds) {
			Map<String, Object> backup = sourceById.get(id);
			if (backup == null) throw new IllegalArgumentException("来源实例不存在备份 #" + id);
			selectedBackups.put(id, backup);
			sourceKeys.put(Long.toString(id), BackupDatabase.syncKey(backup));
		}
		InstanceActivity sourceActivity = loadInstanceActivity(source);
		long now = System.currentTimeMillis();
		pendingBackupSyncs.entrySet().removeIf(entry -> now - entry.getValue().createdAt > ACCESS_PREVIEW_TTL_MS);

		List<Map<String, Object>> targets = new ArrayList<>();
		List<String> targetIds = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		boolean canApply = true;
		if (sourceActivity.minecraftOnline || sourceActivity.minecraftStarting || sourceActivity.mcdrOnline) {
			canApply = false;
			warnings.add("来源实例正在运行，请先停止来源实例的 Minecraft 与 MCDR 后再导出备份快照");
		}
		for (String targetId : requestedTargets) {
			if (targetId.equals(source.id) || targetIds.contains(targetId)) continue;
			InstanceRecord target = requireInstance(targetId);
			boolean targetPluginEnabled = PluginAvailability.primeBackupEnabled(
					resolveInsideRoot(target.workspaceDirectory)
			);
			InstanceActivity targetActivity = loadInstanceActivity(target);
			BackupDatabase.Result targetDb = BackupDatabase.read(backupDatabasePath(target), 2000);
			Set<String> targetKeys = new LinkedHashSet<>();
			for (Map<String, Object> existing : targetDb.backups()) {
				targetKeys.add(BackupDatabase.syncKey(existing));
			}
			List<Map<String, Object>> willImport = new ArrayList<>();
			List<Map<String, Object>> skippedDuplicates = new ArrayList<>();
			for (Map<String, Object> backup : selectedBackups.values()) {
				if (targetKeys.contains(BackupDatabase.syncKey(backup))) {
					skippedDuplicates.add(backup);
				} else {
					willImport.add(backup);
				}
			}
			String blockedReason = null;
			if (!targetPluginEnabled) {
				blockedReason = "目标实例未安装或未启用 PrimeBackup 插件";
			} else if (targetActivity.minecraftOnline || targetActivity.minecraftStarting || targetActivity.mcdrOnline) {
				blockedReason = "目标实例正在运行，请先停止 Minecraft 与 MCDR 后再导入备份快照";
			} else if (sourceActivity.minecraftOnline || sourceActivity.minecraftStarting || sourceActivity.mcdrOnline) {
				blockedReason = "来源实例正在运行，无法安全导出备份快照";
			}
			Map<String, Object> targetResult = new LinkedHashMap<>();
			targetResult.put("id", target.id);
			targetResult.put("name", target.name);
			targetResult.put("primary", target.primary);
			targetResult.put("blocked", blockedReason != null);
			targetResult.put("blockedReason", blockedReason == null ? "" : blockedReason);
			targetResult.put("minecraftOnline", targetActivity.minecraftOnline);
			targetResult.put("mcdrOnline", targetActivity.mcdrOnline);
			targetResult.put("pluginAvailable", targetPluginEnabled);
			targetResult.put("targetDatabaseExists", targetDb.available());
			targetResult.put("targetBackupCount", targetDb.total());
			targetResult.put("willImport", willImport);
			targetResult.put("skippedDuplicates", skippedDuplicates);
			targetResult.put("hasChanges", !willImport.isEmpty());
			targetResult.put("databaseBackupWillBeCreated", targetDb.available());
			if (blockedReason != null) canApply = false;
			targetIds.add(target.id);
			targets.add(targetResult);
		}
		if (targetIds.isEmpty()) throw new IllegalArgumentException("目标实例不能与来源实例相同");
		warnings.add("导入到目标实例会生成新的备份编号，不会覆盖目标已有备份");
		warnings.add("目标实例已存在相同时间、备注、文件数与原始大小的快照会自动跳过");
		warnings.add("导入前会备份目标实例的 PrimeBackup 数据库文件");
		warnings.add("同步过程中不会自动启动或重启目标实例");

		String previewId = UUID.randomUUID().toString();
		BackupSyncPlan plan = new BackupSyncPlan();
		plan.previewId = previewId;
		plan.sourceId = source.id;
		plan.sourceName = source.name;
		plan.sourceKeys = new LinkedHashMap<>(sourceKeys);
		plan.backupIds = List.copyOf(selectedBackups.keySet());
		plan.targetIds = List.copyOf(targetIds);
		plan.createdAt = now;
		pendingBackupSyncs.put(previewId, plan);

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("previewId", previewId);
		output.put("source", Map.of(
				"id", source.id,
				"name", source.name,
				"primary", source.primary,
				"minecraftOnline", sourceActivity.minecraftOnline,
				"mcdrOnline", sourceActivity.mcdrOnline
		));
		output.put("backups", selectedBackups.values().stream().toList());
		output.put("targets", targets);
		output.put("canApply", canApply);
		output.put("warnings", warnings);
		output.put("createdAt", java.time.Instant.ofEpochMilli(now).toString());
		output.put("expiresAt", java.time.Instant.ofEpochMilli(now + ACCESS_PREVIEW_TTL_MS).toString());
		return output;
	}

	Map<String, Object> applyBackupSync(Map<String, Object> body) throws IOException {
		return withOperationIo("备份快照同步", () -> applyBackupSyncInternal(body));
	}

	private Map<String, Object> applyBackupSyncInternal(Map<String, Object> body) throws IOException {
		String previewId = stringValue(body.get("previewId")).trim();
		if (previewId.isBlank()) throw new IllegalArgumentException("缺少预览 ID，请先执行预览");
		if (!boolValue(body.get("confirm"), false)) {
			throw new IllegalArgumentException("跨实例备份快照同步需要明确确认");
		}
		BackupSyncPlan plan = pendingBackupSyncs.get(previewId);
		if (plan == null || System.currentTimeMillis() - plan.createdAt > ACCESS_PREVIEW_TTL_MS) {
			pendingBackupSyncs.remove(previewId);
			throw new IllegalStateException("备份同步预览已过期或不存在，请重新预览");
		}
		InstanceRecord source = requireInstance(plan.sourceId);
		if (!PluginAvailability.primeBackupEnabled(resolveInsideRoot(source.workspaceDirectory))) {
			throw new IllegalStateException("来源实例未安装或未启用 PrimeBackup 插件");
		}
		InstanceActivity sourceActivity = loadInstanceActivity(source);
		if (sourceActivity.minecraftOnline || sourceActivity.minecraftStarting || sourceActivity.mcdrOnline) {
			throw new IllegalStateException("来源实例正在运行，请先停止 Minecraft 与 MCDR");
		}
		BackupDatabase.Result sourceDb = BackupDatabase.read(backupDatabasePath(source), 2000);
		if (!sourceDb.available()) {
			throw new IllegalStateException("来源实例的 PrimeBackup 数据库不可用：" + sourceDb.error());
		}
		Map<Long, Map<String, Object>> sourceById = backupsById(sourceDb.backups());
		List<Map<String, Object>> selectedBackups = new ArrayList<>();
		for (Long id : plan.backupIds) {
			Map<String, Object> backup = sourceById.get(id);
			String expectedKey = plan.sourceKeys.get(Long.toString(id));
			if (backup == null || expectedKey == null || !expectedKey.equals(BackupDatabase.syncKey(backup))) {
				throw new IllegalStateException("来源备份 #" + id + " 在预览后发生变化，请重新预览");
			}
			selectedBackups.add(backup);
		}

		Map<String, List<Map<String, Object>>> pendingByTarget = new LinkedHashMap<>();
		for (String targetId : plan.targetIds) {
			InstanceRecord target = requireInstance(targetId);
			if (!PluginAvailability.primeBackupEnabled(resolveInsideRoot(target.workspaceDirectory))) {
				throw new IllegalStateException("目标实例 " + target.name + " 未安装或未启用 PrimeBackup 插件");
			}
			InstanceActivity targetActivity = loadInstanceActivity(target);
			if (targetActivity.minecraftOnline || targetActivity.minecraftStarting || targetActivity.mcdrOnline) {
				throw new IllegalStateException("目标实例 " + target.name + " 正在运行，请先停止 Minecraft 与 MCDR");
			}
			BackupDatabase.Result targetDb = BackupDatabase.read(backupDatabasePath(target), 2000);
			Set<String> targetKeys = new LinkedHashSet<>();
			for (Map<String, Object> existing : targetDb.backups()) {
				targetKeys.add(BackupDatabase.syncKey(existing));
			}
			List<Map<String, Object>> pending = new ArrayList<>();
			for (Map<String, Object> backup : selectedBackups) {
				if (!targetKeys.contains(BackupDatabase.syncKey(backup))) {
					pending.add(backup);
				}
			}
			pendingByTarget.put(target.id, pending);
		}
		Set<Long> neededIds = new LinkedHashSet<>();
		for (List<Map<String, Object>> pending : pendingByTarget.values()) {
			for (Map<String, Object> backup : pending) {
				neededIds.add(((Number) backup.get("id")).longValue());
			}
		}
		if (neededIds.isEmpty()) {
			pendingBackupSyncs.remove(previewId);
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("accepted", true);
			output.put("previewId", previewId);
			output.put("results", List.of());
			output.put("message", "目标实例已存在所选备份快照，无需重复导入");
			return output;
		}

		ManagerConfig sourceConfig = ManagerConfig.loadInspection(resolveInsideRoot(source.configPath));
		RuntimeManager sourceRuntime = prepareTransferRuntime(sourceConfig, "来源实例 " + source.name);
		Path sourceTransferScript = sourceConfig.sharedRuntimeDirectory()
				.resolve("vendor").resolve("bridge").resolve("primebackup_transfer.py");
		if (!Files.isRegularFile(sourceTransferScript)) {
			throw new IOException("PrimeBackup 快照转移工具尚未准备完成，请先启动一次控制中心或实例运行时");
		}
		String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
				.withZone(ZoneOffset.UTC)
				.format(java.time.Instant.now());
		Path backupRoot = controlRoot.resolve("backups").resolve("backup-sync")
				.resolve(stamp + "-" + previewId.substring(0, 8));
		ensureInsideRoot(backupRoot);
		Path exportsDir = backupRoot.resolve("exports");
		Files.createDirectories(exportsDir);
		Map<Long, Path> exported = new LinkedHashMap<>();
		List<Map<String, Object>> results = new ArrayList<>();
		Map<String, Object> manifest = new LinkedHashMap<>();
		manifest.put("schemaVersion", 1);
		manifest.put("createdAt", java.time.Instant.now().toString());
		manifest.put("sourceInstanceId", source.id);
		manifest.put("sourceInstanceName", source.name);
		manifest.put("backupIds", plan.backupIds);
		manifest.put("targetInstanceIds", plan.targetIds);
		manifest.put("results", results);
		try {
			for (Long id : neededIds) {
				Path zip = exportsDir.resolve("source-backup-" + id + ".zip");
				runPrimeBackupTransfer(
						sourceRuntime,
						sourceTransferScript,
						List.of("export", "--backup-id", Long.toString(id), "--output", zip.toString()),
						"导出来源备份 #" + id
				);
				exported.put(id, zip);
			}
			for (String targetId : plan.targetIds) {
				InstanceRecord target = requireInstance(targetId);
				List<Map<String, Object>> pending = pendingByTarget.getOrDefault(targetId, List.of());
				if (pending.isEmpty()) continue;
				Path targetBackupDir = backupRoot.resolve(targetId);
				Files.createDirectories(targetBackupDir);
				Path targetDbPath = backupDatabasePath(target);
				if (Files.isRegularFile(targetDbPath)) {
					copyPath(targetDbPath, targetBackupDir.resolve("prime_backup.db"));
				}
				ManagerConfig targetConfig = ManagerConfig.loadInspection(resolveInsideRoot(target.configPath));
				RuntimeManager targetRuntime = prepareTransferRuntime(targetConfig, "目标实例 " + target.name);
				Path targetTransferScript = targetConfig.sharedRuntimeDirectory()
						.resolve("vendor").resolve("bridge").resolve("primebackup_transfer.py");
				if (!Files.isRegularFile(targetTransferScript)) {
					throw new IOException("目标实例的 PrimeBackup 快照转移工具尚未准备完成");
				}
				List<Map<String, Object>> imported = new ArrayList<>();
				for (Map<String, Object> backup : pending) {
					long sourceBackupId = ((Number) backup.get("id")).longValue();
					Path zip = exported.get(sourceBackupId);
					if (zip == null || !Files.isRegularFile(zip)) {
						throw new IOException("缺少来源备份 #" + sourceBackupId + " 的临时导出包");
					}
					Map<String, Object> importResult = runPrimeBackupTransfer(
							targetRuntime,
							targetTransferScript,
							List.of("import", "--input", zip.toString()),
							"导入备份 #" + sourceBackupId + " 到 " + target.name
					);
					Map<String, Object> item = new LinkedHashMap<>();
					item.put("sourceBackupId", sourceBackupId);
					item.put("targetBackupId", importResult.get("backupId"));
					item.put("comment", backup.get("comment"));
					item.put("date", backup.get("date"));
					item.put("fileCount", importResult.getOrDefault("fileCount", backup.get("fileCount")));
					item.put("rawSize", importResult.getOrDefault("rawSize", backup.get("rawSize")));
					item.put("storedSize", importResult.getOrDefault("storedSize", backup.get("storedSize")));
					imported.add(item);
				}
				List<Map<String, Object>> skipped = new ArrayList<>();
				for (Map<String, Object> backup : selectedBackups) {
					if (pending.stream().noneMatch(item -> String.valueOf(item.get("syncKey"))
							.equals(BackupDatabase.syncKey(backup)))) {
						skipped.add(backup);
					}
				}
				Map<String, Object> targetResult = new LinkedHashMap<>();
				targetResult.put("id", target.id);
				targetResult.put("name", target.name);
				targetResult.put("imported", imported);
				targetResult.put("skippedDuplicates", skipped);
				targetResult.put("databaseBackupDirectory", relative(initialRoot, targetBackupDir));
				results.add(targetResult);
			}
			manifest.put("results", results);
			Files.writeString(
					backupRoot.resolve("manifest.json"),
					GSON.toJson(manifest),
					StandardCharsets.UTF_8
			);
			deleteTree(exportsDir);
		} catch (Exception e) {
			manifest.put("error", rootMessage(e));
			manifest.put("results", results);
			try {
				Files.writeString(
						backupRoot.resolve("manifest.json"),
						GSON.toJson(manifest),
						StandardCharsets.UTF_8
				);
			} catch (IOException ignored) {
			}
			throw e instanceof IOException io
					? io
					: new IOException("跨实例备份快照同步失败：" + rootMessage(e), e);
		}
		pendingBackupSyncs.remove(previewId);
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("previewId", previewId);
		output.put("backupDirectory", relative(initialRoot, backupRoot));
		output.put("results", results);
		output.put("message", "跨实例备份快照同步完成；目标实例已生成新的备份编号");
		return output;
	}

	private RuntimeManager prepareTransferRuntime(ManagerConfig config, String label) throws IOException {
		RuntimeManager runtime = new RuntimeManager(config);
		try {
			runtime.prepare();
			runtime.pythonCommand();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException(label + " 的 PrimeBackup 运行环境准备被中断", e);
		} catch (IOException e) {
			throw new IOException(label + " 的 PrimeBackup 运行环境不可用：" + rootMessage(e), e);
		}
		return runtime;
	}

	private Map<String, Object> runPrimeBackupTransfer(
			RuntimeManager runtime,
			Path script,
			List<String> transferArgs,
			String operation
	) throws IOException {
		List<String> command = new ArrayList<>(runtime.pythonCommand());
		command.add(script.toString());
		command.addAll(transferArgs);
		ProcessBuilder builder = new ProcessBuilder(command);
		builder.directory(initialRoot.toFile());
		builder.environment().putAll(runtime.pythonEnvironment());
		builder.redirectErrorStream(true);
		Process process = builder.start();
		StringBuilder output = new StringBuilder();
		Thread reader = Thread.ofVirtual().name("primebackup-transfer-output").start(() -> {
			try (var input = process.inputReader(StandardCharsets.UTF_8)) {
				String line;
				while ((line = input.readLine()) != null) {
					synchronized (output) {
						output.append(line).append('\n');
					}
				}
			} catch (IOException ignored) {
			}
		});
		boolean finished;
		try {
			finished = process.waitFor(30, TimeUnit.MINUTES);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			process.destroyForcibly();
			throw new IOException(operation + " 被中断", e);
		}
		if (!finished) {
			process.destroyForcibly();
			throw new IOException(operation + " 超时");
		}
		try {
			reader.join(2_000L);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		String text;
		synchronized (output) {
			text = output.toString().trim();
		}
		if (process.exitValue() != 0) {
			throw new IOException(operation + " 失败：" + transferErrorTail(text));
		}
		String[] lines = text.split("\\R");
		for (int index = lines.length - 1; index >= 0; index--) {
			String line = lines[index].trim();
			if (line.startsWith("{") && line.endsWith("}")) {
				try {
					@SuppressWarnings("unchecked")
					Map<String, Object> parsed = GSON.fromJson(line, LinkedHashMap.class);
					if (parsed != null) return parsed;
				} catch (Exception ignored) {
				}
			}
		}
		return Map.of();
	}

	private String transferErrorTail(String output) {
		String sanitized = PathPrivacy.sanitizeText(output == null ? "" : output, rootConfig);
		String[] lines = sanitized.split("\\R");
		StringBuilder tail = new StringBuilder();
		int start = Math.max(0, lines.length - 10);
		for (int i = start; i < lines.length; i++) {
			if (lines[i].isBlank()) continue;
			if (!tail.isEmpty()) tail.append(" | ");
			tail.append(lines[i].trim());
		}
		if (tail.length() > 800) tail.setLength(800);
		return tail.isEmpty() ? "未返回详细错误" : tail.toString();
	}

	private static Map<Long, Map<String, Object>> backupsById(List<Map<String, Object>> backups) {
		Map<Long, Map<String, Object>> output = new LinkedHashMap<>();
		for (Map<String, Object> backup : backups) {
			Object id = backup.get("id");
			if (id instanceof Number number) output.put(number.longValue(), backup);
		}
		return output;
	}

	private static List<Long> longList(Object value) {
		List<Long> output = new ArrayList<>();
		if (value instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Number number) {
					output.add(number.longValue());
				} else if (item != null) {
					try {
						output.add(Long.parseLong(String.valueOf(item).trim()));
					} catch (NumberFormatException ignored) {
					}
				}
			}
		} else if (value != null) {
			for (String item : String.valueOf(value).split(",")) {
				try {
					long parsed = Long.parseLong(item.trim());
					output.add(parsed);
				} catch (NumberFormatException ignored) {
				}
			}
		}
		return output;
	}

	private WorldSnapshot loadWorldSnapshot(InstanceRecord record) throws IOException {
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		Properties properties = loadProperties(serverDir.resolve("server.properties"));
		String worldName = resolveWorldName(properties.getProperty("level-name", "world"));
		Path worldPath = serverDir.resolve(worldName).normalize();
		ensureInsideRoot(worldPath);
		if (worldPath.equals(serverDir)) {
			throw new IllegalArgumentException("世界目录不能指向服务器根目录");
		}
		InstanceActivity activity = loadInstanceActivity(record, serverDir, properties);
		WorldSnapshot snapshot = new WorldSnapshot();
		snapshot.instanceId = record.id;
		snapshot.instanceName = record.name;
		snapshot.primary = record.primary;
		snapshot.worldName = worldName;
		snapshot.absoluteWorldPath = worldPath;
		snapshot.relativeWorldPath = relative(initialRoot, worldPath);
		snapshot.exists = Files.isDirectory(worldPath);
		snapshot.minecraftOnline = activity.minecraftOnline;
		snapshot.minecraftStarting = activity.minecraftStarting;
		snapshot.mcdrOnline = activity.mcdrOnline;
		if (!snapshot.exists) {
			if (Files.exists(worldPath)) {
				throw new IllegalArgumentException("世界路径不是目录：" + worldName);
			}
			snapshot.fingerprint = "missing";
			return snapshot;
		}
		List<String> fingerprintEntries = new ArrayList<>();
		try {
			Files.walkFileTree(worldPath, new SimpleFileVisitor<>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
					Path relativePath = worldPath.relativize(file);
					String normalized = relativePath.toString().replace('\\', '/');
					if (attrs.isSymbolicLink()) {
						snapshot.symlinkCount++;
						fingerprintEntries.add(normalized + "|link");
						return FileVisitResult.CONTINUE;
					}
					if (attrs.isRegularFile()) {
						snapshot.fileCount++;
						snapshot.totalBytes += attrs.size();
						long modified = attrs.lastModifiedTime().toMillis();
						if (modified > snapshot.lastModifiedMs) snapshot.lastModifiedMs = modified;
						fingerprintEntries.add(normalized + "|" + attrs.size() + "|" + modified);
					}
					return FileVisitResult.CONTINUE;
				}
			});
		} catch (IOException e) {
			throw new IOException("读取地图文件失败：" + e.getMessage(), e);
		}
		Collections.sort(fingerprintEntries);
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			for (String entry : fingerprintEntries) {
				digest.update(entry.getBytes(StandardCharsets.UTF_8));
				digest.update((byte) '\n');
			}
			snapshot.fingerprint = HexFormat.of().formatHex(digest.digest());
		} catch (Exception ignored) {
			snapshot.fingerprint = snapshot.fileCount + ":" + snapshot.totalBytes + ":" + snapshot.lastModifiedMs;
		}
		return snapshot;
	}

	private InstanceActivity loadInstanceActivity(InstanceRecord record) throws IOException {
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		Properties properties = loadProperties(serverDir.resolve("server.properties"));
		return loadInstanceActivity(record, serverDir, properties);
	}

	private InstanceActivity loadInstanceActivity(
			InstanceRecord record,
			Path serverDir,
			Properties properties
	) throws IOException {
		Map<String, Object> status = fetchInstanceStatus(record);
		boolean gamePortListening = isPortListening(effectiveGamePort(record), properties.getProperty("server-ip", ""));
		boolean bridgeListening = isPortListening(record.bridgePort, "127.0.0.1");
		InstanceActivity activity = new InstanceActivity();
		activity.minecraftOnline = gamePortListening
				|| boolValue(status.get("minecraftOnline"), false)
				|| boolValue(status.get("minecraftActive"), false);
		activity.minecraftStarting = boolValue(status.get("minecraftStarting"), false);
		activity.mcdrOnline = boolValue(status.get("mcdrOnline"), false) || bridgeListening;
		return activity;
	}

	private Path backupDatabasePath(InstanceRecord record) {
		return resolveInsideRoot(record.serverDirectory).resolve("pb_files").resolve("prime_backup.db");
	}

	private Path backupScheduleConfigFile(InstanceRecord record) {
		Path workspace = resolveInsideRoot(record.workspaceDirectory);
		Path configFile = workspace.resolve("mcdr").resolve("config").resolve("prime_backup").resolve("config.json");
		ensureInsideRoot(configFile);
		return configFile;
	}

	private Map<String, Object> parseJsonMap(byte[] body) throws IOException {
		try {
			@SuppressWarnings("unchecked")
			Map<String, Object> parsed = GSON.fromJson(
					new String(body, StandardCharsets.UTF_8),
					LinkedHashMap.class
			);
			if (parsed == null) throw new IOException("控制代理返回了空响应");
			return parsed;
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			throw new IOException("无法解析控制代理响应", e);
		}
	}

	private static String resolveWorldName(String configured) {
		String value = configured == null ? "" : configured.trim();
		if (value.isEmpty()) value = "world";
		try {
			Path path = Path.of(value);
			if (path.isAbsolute() || path.getNameCount() == 0 || value.contains("..")) {
				throw new IllegalArgumentException("世界目录名必须是服务器目录内的相对路径");
			}
		} catch (java.nio.file.InvalidPathException e) {
			throw new IllegalArgumentException("世界目录名无效", e);
		}
		return value.replace('\\', '/');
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
		InstanceActivity activity = loadInstanceActivity(record, serverDir, properties);
		snapshot.minecraftOnline = activity.minecraftOnline;
		snapshot.minecraftStarting = activity.minecraftStarting;
		snapshot.mcdrOnline = activity.mcdrOnline;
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
		filtered.minecraftStarting = source.minecraftStarting;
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
		McdrPermissions.Snapshot permissions = McdrPermissions.read(file);
		snapshot.defaultPermission = permissions.defaultLevel;
		snapshot.mcdrPermissions = new LinkedHashMap<>(permissions.players);
	}

	private static void writeMcdrPermissions(Path file, String defaultLevel, Map<String, String> players)
			throws IOException {
		McdrPermissions.write(file, defaultLevel, players, ".primebackup-sync.tmp");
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

	private static AccessSyncDecision evaluateAccessSync(
			AccessSnapshot target,
			Map<String, Object> changes
	) {
		AccessSyncDecision decision = new AccessSyncDecision();
		boolean anyChanges = accessChangesPresent(changes);
		if (!anyChanges) {
			decision.runtimeMode = "no_changes";
			decision.runtimeNote = "没有需要写入的变更";
			return decision;
		}
		boolean whitelistChanged = accessSectionChanged(changes, "whitelist");
		boolean operatorsChanged = accessSectionChanged(changes, "operators");
		boolean bannedChanged = accessSectionChanged(changes, "bannedPlayers");
		boolean permissionsChanged = accessSectionChanged(changes, "mcdrPermissions");
		boolean switchesChanged = accessSectionChanged(changes, "serverSwitches");
		boolean modsChanged = accessSectionChanged(changes, "fabricMods");
		boolean pluginsChanged = accessSectionChanged(changes, "mcdrPlugins");
		decision.requiresRestart = operatorsChanged || bannedChanged || switchesChanged || modsChanged;

		if (target.minecraftStarting) {
			decision.runtimeMode = "blocked";
			decision.blockedReason = "目标实例正在启动，请等待启动完成或停止后再同步";
			decision.runtimeNote = decision.blockedReason;
			return decision;
		}

		if (target.minecraftOnline) {
			List<String> blockers = new ArrayList<>();
			if (operatorsChanged) {
				blockers.add("OP 列表由 Minecraft 缓存在内存中，无法不停止服务端安全重载");
			}
			if (bannedChanged) {
				blockers.add("封禁列表由 Minecraft 缓存在内存中，需要停止实例后写入");
			}
			if (switchesChanged) {
				blockers.add("正版验证与强制白名单写入 server.properties 需要停止实例");
			}
			if (modsChanged) {
				blockers.add("Fabric Mod 变更需要使用新模组重新启动 Minecraft");
			}
			if (whitelistChanged && !target.mcdrOnline) {
				blockers.add("Minecraft 在线但 MCDR Bridge 未连接，无法自动执行 whitelist reload");
			}
			if (!blockers.isEmpty()) {
				decision.runtimeMode = "blocked";
				decision.blockedReason = String.join("；", blockers);
				decision.runtimeNote = "需要停止目标实例后再同步：" + decision.blockedReason;
				return decision;
			}
			if (whitelistChanged) {
				decision.hotReloadSteps.add(new HotReloadStep("server", "whitelist reload"));
			}
			if (permissionsChanged && target.mcdrOnline) {
				decision.hotReloadSteps.add(new HotReloadStep("mcdr", "!!MCDR reload permission"));
			}
			if (pluginsChanged && target.mcdrOnline) {
				decision.hotReloadSteps.add(new HotReloadStep("mcdr", "!!MCDR reload plugin"));
			}
			decision.hotReload = !decision.hotReloadSteps.isEmpty();
			if (decision.hotReload) {
				decision.runtimeMode = "hot_reload";
				decision.runtimeNote = "实例运行中，将自动执行热重载：" + String.join(
						"、",
						decision.hotReloadSteps.stream().map(HotReloadStep::command).toList()
				);
			} else {
				decision.runtimeMode = "online_write";
				decision.runtimeNote = "实例运行中，将安全写入未缓存在内存中的配置文件";
			}
			return decision;
		}

		if (target.mcdrOnline && permissionsChanged) {
			decision.hotReloadSteps.add(new HotReloadStep("mcdr", "!!MCDR reload permission"));
		}
		if (target.mcdrOnline && pluginsChanged) {
			decision.hotReloadSteps.add(new HotReloadStep("mcdr", "!!MCDR reload plugin"));
		}
		decision.hotReload = !decision.hotReloadSteps.isEmpty();
		if (decision.hotReload) {
			decision.runtimeMode = "hot_reload";
			decision.runtimeNote = "Minecraft 已停止，MCDR 将自动热重载："
					+ String.join("、", decision.hotReloadSteps.stream().map(HotReloadStep::command).toList());
		} else {
			decision.runtimeMode = "offline";
			decision.runtimeNote = decision.requiresRestart
					? "实例已停止，将直接写入配置并在下次启动 Minecraft 时生效"
					: "实例已停止，将直接写入配置文件";
		}
		return decision;
	}

	private static boolean accessSectionChanged(Map<String, Object> changes, String section) {
		Object value = changes.get(section);
		if (!(value instanceof Map<?, ?> map)) return false;
		Object changed = map.get("changed");
		if (Boolean.TRUE.equals(changed)) return true;
		Object defaultChanged = map.get("defaultChanged");
		if (Boolean.TRUE.equals(defaultChanged)) return true;
		for (Object nested : map.values()) {
			if (nested instanceof Map<?, ?> detail && Boolean.TRUE.equals(detail.get("changed"))) {
				return true;
			}
		}
		for (String field : List.of("added", "updated", "removed")) {
			Object count = map.get(field);
			if (count instanceof Number number && number.intValue() > 0) return true;
		}
		return false;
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
			warnings.add("MCDR 权限通过官方 permissions.yml 格式同步；MCDR 在线时自动执行 !!MCDR reload permission 热重载");
		}
		if (sections.contains("serverSwitches")) {
			warnings.add("正版验证、白名单开关与强制白名单会改变目标实例的登录和准入规则");
		}
		if (sections.contains("fabricMods")) {
			warnings.add("Fabric Mod 同步会复制模组文件；Fabric API 与 PrimeBackup Porting 受保护，不会被删除或覆盖");
		}
		if (sections.contains("mcdrPlugins")) {
			warnings.add("MCDR 插件同步会复制插件文件；MCDR 在线时自动执行 !!MCDR reload plugin 热重载，PrimeBackup 与 Bridge 插件受保护");
		}
		warnings.add("白名单、MCDR 权限与 MCDR 插件支持在线热重载，无需停止实例");
		warnings.add("OP、封禁列表、server.properties 开关与 Fabric Mod 仍需停服；实例运行时会被阻止");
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

	Map<String, Object> velocityAction(Map<String, Object> body)
			throws IOException, InterruptedException {
		return withOperation("Velocity 代理操作", () -> velocityActionInternal(body));
	}

	private Map<String, Object> velocityActionInternal(Map<String, Object> body)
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
			if (isInstanceDeleted(record)) continue;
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
		if (operationLock.isLocked()) {
			throw new IllegalStateException(
					"控制中心正在执行「" + (activeOperation.isBlank() ? "实例或同步操作" : activeOperation)
							+ "」，请等待完成后再重启控制中心"
			);
		}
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
		if (operationLock.isLocked()) {
			throw new IllegalStateException(
					"控制中心正在执行「" + (activeOperation.isBlank() ? "实例或同步操作" : activeOperation)
							+ "」，请等待完成后再关闭控制中心"
			);
		}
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
		String method = exchange.getRequestMethod();
		if (isInstanceDeleted(record)
				&& !"GET".equals(method)
				&& (path.equals("/api/v1/services/action")
				|| path.startsWith("/api/v1/config")
				|| path.startsWith("/api/v1/server/"))) {
			ErrorCatalog.Problem problem = ErrorCatalog.problem(
					ErrorCatalog.E_INSTANCE_DELETED,
					ErrorCatalog.params("instance", record.name)
			);
			sendJson(
					exchange,
					409,
					ErrorCatalog.payload(problem, "instance_deleted")
			);
			return;
		}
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
			ErrorCatalog.Problem problem = ErrorCatalog.problem(
					ErrorCatalog.E_INSTANCE_NOT_RUNNING,
					ErrorCatalog.params("instance", record.name)
			);
			sendJson(exchange, 409, ErrorCatalog.payload(problem, problem.code()));
			return;
		}
		byte[] body = response.body();
		if (response.statusCode() == 401) {
			String message;
			if (isManagerHealthy(record)) {
				message = "实例 " + record.name
						+ " 的控制代理返回认证失败，请重启该实例代理；浏览器会话未被注销";
			} else {
				message = "实例 " + record.name + " 的控制端口 " + record.managerPort
						+ " 可能被其他 PrimeBackup 进程或程序占用，代理身份与令牌不一致。"
						+ "请关闭重复的实例/管理服务，或在实例管理中修改端口后重启控制中心；浏览器会话未被注销";
			}
			sendJson(exchange, 502, Map.of(
					"error", "instance_bridge_auth_failed",
					"message", message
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

	@FunctionalInterface
	interface OperationCallback<T> {
		T run() throws Exception;
	}

	<T> T withOperation(String label, OperationCallback<T> callback)
			throws IOException, InterruptedException {
		if (!operationLock.tryLock()) {
			String current = activeOperation;
			throw new IllegalStateException(
					"控制中心正在执行「" + (current == null || current.isBlank() ? "实例或同步操作" : current)
							+ "」，请等待任务完成后再操作"
			);
		}
		String previousLabel = activeOperation;
		boolean outermost = previousLabel == null || previousLabel.isBlank();
		if (outermost) {
			activeOperation = label;
			activeOperationStartedAt = System.currentTimeMillis();
		}
		try {
			return callback.run();
		} catch (IOException | InterruptedException | RuntimeException e) {
			throw e;
		} catch (Exception e) {
			throw new IOException(label + "失败：" + rootMessage(e), e);
		} finally {
			if (outermost) {
				activeOperation = "";
				activeOperationStartedAt = 0L;
			}
			operationLock.unlock();
		}
	}

	private <T> T withOperationIo(String label, OperationCallback<T> callback) throws IOException {
		try {
			return withOperation(label, callback);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException(label + "被中断", e);
		}
	}

	Map<String, Object> operationStatus() {
		Map<String, Object> output = new LinkedHashMap<>();
		boolean active = operationLock.isLocked();
		output.put("active", active);
		output.put("label", active ? activeOperation : "");
		output.put("startedAt", active ? activeOperationStartedAt : 0L);
		output.put(
				"elapsedMs",
				active && activeOperationStartedAt > 0L
						? Math.max(0L, System.currentTimeMillis() - activeOperationStartedAt)
						: 0L
		);
		return output;
	}

	Map<String, Object> listMessages(int requestedLimit) {
		int limit = Math.max(1, Math.min(500, requestedLimit));
		List<Map<String, Object>> combined = new ArrayList<>();
		int total = 0;
		int unread = 0;
		Map<String, Object> controlPage = controlMessages.list(limit);
		total += (int) longValue(controlPage.get("total"), 0);
		unread += (int) longValue(controlPage.get("unreadCount"), 0);
		appendMessageSummaries(
				combined,
				controlPage.get("messages"),
				"control",
				"控制中心"
		);
		for (InstanceRecord record : snapshotRecords()) {
			Map<String, Object> page = readInstanceMessages(record, limit);
			total += (int) longValue(page.get("total"), 0);
			unread += (int) longValue(page.get("unreadCount"), 0);
			appendMessageSummaries(combined, page.get("messages"), record.id, record.name);
		}
		combined.sort(Comparator.comparingLong(
				(Map<String, Object> message) -> longValue(message.get("createdAt"), 0L)
		).reversed());
		if (combined.size() > limit) {
			combined = new ArrayList<>(combined.subList(0, limit));
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("messages", combined);
		output.put("unreadCount", unread);
		output.put("total", total);
		output.put("limit", limit);
		return output;
	}

	Map<String, Object> messageDetail(String id) {
		Map<String, Object> controlDetail = controlMessages.detail(id);
		if (controlDetail != null) {
			return annotateMessage(controlDetail, "control", "控制中心");
		}
		for (InstanceRecord record : snapshotRecords()) {
			Map<String, Object> remote = childMessageRequest(
					record,
					"GET",
					"/api/v1/messages/detail?id=" + URLEncoder.encode(
							id == null ? "" : id,
							StandardCharsets.UTF_8
					),
					null
			);
			if (remote != null && remote.get("id") != null) {
				return annotateMessage(remote, record.id, record.name);
			}
			if (!isManagerHealthy(record)) {
				Map<String, Object> local = instanceMessages(record).detail(id);
				if (local != null) return annotateMessage(local, record.id, record.name);
			}
		}
		return null;
	}

	Map<String, Object> markMessageRead(String id) throws IOException {
		Map<String, Object> detail = controlMessages.markRead(id);
		if (detail != null) return messageMutation("read", detail, "control", "控制中心");
		for (InstanceRecord record : snapshotRecords()) {
			Map<String, Object> remote = childMessageRequest(
					record,
					"POST",
					"/api/v1/messages/read",
					Map.of("id", id)
			);
			if (remote != null && remote.get("message") instanceof Map<?, ?> message) {
				return messageMutation(
						"read",
						castMessage(message),
						record.id,
						record.name
				);
			}
			if (!isManagerHealthy(record)) {
				Map<String, Object> local = instanceMessages(record).markRead(id);
				if (local != null) return messageMutation("read", local, record.id, record.name);
			}
		}
		return null;
	}

	Map<String, Object> markAllMessagesRead() throws IOException {
		int changed = controlMessages.markAllRead();
		for (InstanceRecord record : snapshotRecords()) {
			Map<String, Object> remote = childMessageRequest(
					record,
					"POST",
					"/api/v1/messages/read-all",
					Map.of()
			);
			if (remote != null) {
				changed += (int) longValue(remote.get("updated"), 0);
			} else if (!isManagerHealthy(record)) {
				changed += instanceMessages(record).markAllRead();
			}
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("updated", changed);
		output.put("unreadCount", aggregateUnreadCount());
		return output;
	}

	Map<String, Object> deleteMessage(String id) throws IOException {
		if (controlMessages.delete(id)) {
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("deleted", true);
			output.put("unreadCount", aggregateUnreadCount());
			return output;
		}
		for (InstanceRecord record : snapshotRecords()) {
			Map<String, Object> remote = childMessageRequest(
					record,
					"POST",
					"/api/v1/messages/delete",
					Map.of("id", id)
			);
			if (remote != null && Boolean.TRUE.equals(remote.get("deleted"))) {
				Map<String, Object> output = new LinkedHashMap<>();
				output.put("deleted", true);
				output.put("unreadCount", aggregateUnreadCount());
				return output;
			}
			if (!isManagerHealthy(record) && instanceMessages(record).delete(id)) {
				Map<String, Object> output = new LinkedHashMap<>();
				output.put("deleted", true);
				output.put("unreadCount", aggregateUnreadCount());
				return output;
			}
		}
		return null;
	}

	private Map<String, Object> messageMutation(
			String action,
			Map<String, Object> detail,
			String instanceId,
			String instanceName
	) {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put(action, true);
		output.put("message", annotateMessage(detail, instanceId, instanceName));
		output.put("unreadCount", aggregateUnreadCount());
		return output;
	}

	private int aggregateUnreadCount() {
		int unread = controlMessages.unreadCount();
		for (InstanceRecord record : snapshotRecords()) {
			unread += (int) longValue(readInstanceMessages(record, 1).get("unreadCount"), 0);
		}
		return unread;
	}

	private Map<String, Object> readInstanceMessages(InstanceRecord record, int limit) {
		Map<String, Object> remote = childMessageRequest(
				record,
				"GET",
				"/api/v1/messages?limit=" + limit,
				null
		);
		if (remote != null) return remote;
		return instanceMessages(record).list(limit);
	}

	private ManagerMessages instanceMessages(InstanceRecord record) {
		try {
			Path config = resolveInsideRoot(record.configPath);
			Path file = config.getParent() == null
					? config.resolveSibling("manager-messages.json")
					: config.getParent().resolve("manager-messages.json");
			return ManagerMessages.load(file);
		} catch (Exception e) {
			throw new IllegalStateException("无法读取实例消息：" + rootMessage(e), e);
		}
	}

	private Map<String, Object> childMessageRequest(
			InstanceRecord record,
			String method,
			String path,
			Object body
	) {
		if (!isManagerHealthy(record)) return null;
		try {
			String json = body == null ? null : GSON.toJson(body);
			HttpResponse<byte[]> response = childRequest(
					record,
					method,
					path,
					json,
					Duration.ofSeconds(3)
			);
			if (response.statusCode() != 200) return null;
			@SuppressWarnings("unchecked")
			Map<String, Object> parsed = GSON.fromJson(
					new String(response.body(), StandardCharsets.UTF_8),
					LinkedHashMap.class
			);
			return parsed == null ? null : parsed;
		} catch (Exception ignored) {
			return null;
		}
	}

	private static void appendMessageSummaries(
			List<Map<String, Object>> target,
			Object rawMessages,
			String instanceId,
			String instanceName
	) {
		if (!(rawMessages instanceof List<?> messages)) return;
		for (Object raw : messages) {
			if (raw instanceof Map<?, ?> map) {
				target.add(annotateMessage(castMessage(map), instanceId, instanceName));
			}
		}
	}

	private static Map<String, Object> annotateMessage(
			Map<String, Object> message,
			String instanceId,
			String instanceName
	) {
		Map<String, Object> copy = new LinkedHashMap<>(message);
		copy.remove("path");
		copy.put("instanceId", instanceId);
		copy.put("instanceName", instanceName);
		return copy;
	}

	private static Map<String, Object> castMessage(Map<?, ?> map) {
		Map<String, Object> output = new LinkedHashMap<>();
		for (Map.Entry<?, ?> entry : map.entrySet()) {
			if (entry.getKey() != null) {
				output.put(String.valueOf(entry.getKey()), entry.getValue());
			}
		}
		return output;
	}

	Map<String, Object> globalSearch(String query, String scope, int limit) {
		List<GlobalSearch.InstanceDescriptor> descriptors = new ArrayList<>();
		for (InstanceRecord record : snapshotRecords()) {
			GlobalSearch.InstanceDescriptor descriptor = new GlobalSearch.InstanceDescriptor();
			descriptor.id = record.id;
			descriptor.name = record.name;
			descriptor.role = record.role;
			descriptor.description = record.description;
			descriptor.primary = record.primary;
			Path serverDir = resolveInsideRoot(record.serverDirectory);
			Path workspace = resolveInsideRoot(record.workspaceDirectory);
			descriptor.serverDirectory = serverDir;
			descriptor.workspaceDirectory = workspace;
			descriptor.relativeServerDirectory = relative(initialRoot, serverDir);
			descriptor.gamePort = effectiveGamePort(record);
			descriptor.managerPort = record.managerPort;
			descriptor.bridgePort = record.bridgePort;
			// Search stays read-only and fast: avoid HTTP health probes per keystroke.
			descriptor.state = "unknown";
			descriptors.add(descriptor);
		}
		return GlobalSearch.search(initialRoot, descriptors, query, scope, limit);
	}

	Map<String, Object> syncScheduleStatus() {
		SyncSchedule schedule = syncSchedule;
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("schemaVersion", schedule.schemaVersion);
		output.put("enabled", schedule.enabled);
		output.put("intervalMinutes", schedule.intervalMinutes);
		output.put("stopRunningInstances", schedule.stopRunningInstances);
		output.put("restoreRunningInstances", schedule.restoreRunningInstances);
		output.put(
				"tasks",
				schedule.tasks == null ? List.of() : new ArrayList<>(schedule.tasks)
		);
		output.put("lastRunAt", schedule.lastRunAt);
		output.put("lastCompletedAt", schedule.lastCompletedAt);
		output.put("nextRunAt", schedule.nextRunAt);
		output.put("lastStatus", schedule.lastStatus == null ? "idle" : schedule.lastStatus);
		output.put("lastMessage", schedule.lastMessage == null ? "" : schedule.lastMessage);
		output.put(
				"lastResults",
				schedule.lastResults == null ? List.of() : new ArrayList<>(schedule.lastResults)
		);
		output.put("running", scheduledSyncRunPending.get() || schedule.running);
		output.put("currentTask", schedule.currentTask == null ? "" : schedule.currentTask);
		output.put("currentTrigger", schedule.currentTrigger == null ? "" : schedule.currentTrigger);
		output.put("operation", operationStatus());
		output.put("serverTime", System.currentTimeMillis());
		return output;
	}

	Map<String, Object> updateSyncSchedule(Map<String, Object> body) throws IOException {
		if (scheduledSyncRunPending.get()) {
			throw new IllegalStateException("自动同步任务正在执行，暂时不能修改计划");
		}
		SyncSchedule current = syncSchedule;
		SyncSchedule candidate = new SyncSchedule();
		candidate.enabled = boolValue(body.get("enabled"), current.enabled);
		candidate.intervalMinutes = (int) Math.max(
				1L,
				Math.min(
						10080L,
						longValue(body.get("intervalMinutes"), current.intervalMinutes)
				)
		);
		candidate.stopRunningInstances = boolValue(body.get("stopRunningInstances"), true);
		candidate.restoreRunningInstances = boolValue(body.get("restoreRunningInstances"), true);
		candidate.lastRunAt = current.lastRunAt;
		candidate.lastCompletedAt = current.lastCompletedAt;
		candidate.lastStatus = current.lastStatus == null ? "idle" : current.lastStatus;
		candidate.lastMessage = current.lastMessage == null ? "" : current.lastMessage;
		candidate.lastResults = current.lastResults == null
				? new ArrayList<>()
				: new ArrayList<>(current.lastResults);
		Object rawTasks = body.get("tasks");
		if (rawTasks instanceof List<?> taskList) {
			for (Object raw : taskList) {
				if (!(raw instanceof Map<?, ?> map)) continue;
				SyncTask parsed = GSON.fromJson(GSON.toJson(map), SyncTask.class);
				candidate.tasks.add(normalizeSyncTask(parsed));
			}
		} else if (rawTasks == null) {
			candidate.tasks.addAll(current.tasks == null ? List.of() : current.tasks);
		}
		if (candidate.tasks.size() > 30) {
			throw new IllegalArgumentException("定时同步任务最多保留 30 个");
		}
		if (candidate.enabled
				&& candidate.tasks.stream().noneMatch(task -> task.enabled)) {
			throw new IllegalArgumentException("启用定时同步前至少需要添加一个启用的同步任务");
		}
		long now = System.currentTimeMillis();
		candidate.nextRunAt = candidate.enabled
				? now + candidate.intervalMinutes * 60_000L
				: 0L;
		syncSchedule = candidate;
		saveSyncSchedule();
		return syncScheduleStatus();
	}

	Map<String, Object> runSyncScheduleNow() {
		if (!scheduledSyncRunPending.compareAndSet(false, true)) {
			throw new IllegalStateException("自动同步任务已在执行，请等待当前任务完成");
		}
		if (operationLock.isLocked()) {
			scheduledSyncRunPending.set(false);
			String current = activeOperation;
			throw new IllegalStateException(
					"控制中心正在执行「" + (current == null || current.isBlank() ? "实例或同步操作" : current)
							+ "」，请等待完成后再执行自动同步"
			);
		}
		Thread.ofVirtual()
				.name("primebackup-sync-manual")
				.start(() -> runSyncScheduleInternal("manual"));
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("started", true);
		output.put("message", "自动同步任务已开始执行；期间实例启停操作会被暂时锁定");
		output.put("schedule", syncScheduleStatus());
		return output;
	}

	private void loadSyncSchedule() {
		if (!Files.isRegularFile(syncScheduleFile)) {
			syncSchedule = new SyncSchedule();
			return;
		}
		try {
			SyncSchedule loaded = GSON.fromJson(
					Files.readString(syncScheduleFile, StandardCharsets.UTF_8),
					SyncSchedule.class
			);
			if (loaded == null) {
				syncSchedule = new SyncSchedule();
				return;
			}
			if (loaded.tasks == null) loaded.tasks = new ArrayList<>();
			if (loaded.intervalMinutes < 1 || loaded.intervalMinutes > 10080) {
				loaded.intervalMinutes = 360;
			}
			if (loaded.lastStatus == null || loaded.lastStatus.isBlank()) loaded.lastStatus = "idle";
			if (loaded.lastMessage == null) loaded.lastMessage = "";
			if (loaded.lastResults == null) loaded.lastResults = new ArrayList<>();
			loaded.running = false;
			loaded.currentTask = "";
			loaded.currentTrigger = "";
			if (loaded.enabled && loaded.nextRunAt <= 0L) {
				loaded.nextRunAt = System.currentTimeMillis() + loaded.intervalMinutes * 60_000L;
			}
			syncSchedule = loaded;
		} catch (Exception e) {
			syncSchedule = new SyncSchedule();
			appendControlError("sync", e);
		}
	}

	private void saveSyncSchedule() {
		try {
			Files.createDirectories(controlRoot);
			Path temp = syncScheduleFile.resolveSibling(syncScheduleFile.getFileName() + ".tmp");
			Files.writeString(temp, GSON.toJson(syncSchedule), StandardCharsets.UTF_8);
			Files.move(temp, syncScheduleFile, StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			appendControlError("sync", e);
		}
	}

	private SyncTask normalizeSyncTask(SyncTask raw) {
		if (raw == null) throw new IllegalArgumentException("定时同步任务内容无效");
		String sourceId = stringValue(raw.sourceInstanceId).trim();
		if (sourceId.isBlank()) throw new IllegalArgumentException("定时同步任务缺少来源实例");
		InstanceRecord source = requireInstance(sourceId);
		Set<String> targetIds = new LinkedHashSet<>();
		for (String targetId : raw.targetInstanceIds == null ? List.<String>of() : raw.targetInstanceIds) {
			String normalized = stringValue(targetId).trim();
			if (normalized.isBlank() || normalized.equals(source.id)) continue;
			requireInstance(normalized);
			targetIds.add(normalized);
		}
		if (targetIds.isEmpty()) {
			throw new IllegalArgumentException("定时同步任务至少需要一个与来源不同的目标实例");
		}
		String type = stringValue(raw.type).trim().toLowerCase(Locale.ROOT);
		if (!List.of("access", "content", "world", "backup").contains(type)) {
			throw new IllegalArgumentException("不支持的定时同步类型：" + type);
		}
		String mode = stringValue(raw.mode).trim();
		if (mode.isBlank()) mode = "add_missing";
		if (!ACCESS_SYNC_MODES.contains(mode)) {
			throw new IllegalArgumentException("定时同步模式只能为 add_missing 或 replace");
		}
		List<String> sections = new ArrayList<>();
		for (String section : raw.sections == null ? List.<String>of() : raw.sections) {
			String normalized = stringValue(section).trim();
			if (normalized.isBlank()) continue;
			if (!ACCESS_SYNC_SECTIONS.contains(normalized)) {
				throw new IllegalArgumentException("不支持的同步项目：" + normalized);
			}
			if (type.equals("content") && !List.of("fabricMods", "mcdrPlugins").contains(normalized)) {
				throw new IllegalArgumentException("内容同步任务只支持 Fabric Mod 与 MCDR 插件");
			}
			if (!sections.contains(normalized)) sections.add(normalized);
		}
		if ((type.equals("access") || type.equals("content")) && sections.isEmpty()) {
			throw new IllegalArgumentException("玩家、权限或内容同步任务至少选择一项同步项目");
		}
		List<String> selectedPlayers = new ArrayList<>();
		for (String player : raw.selectedPlayers == null ? List.<String>of() : raw.selectedPlayers) {
			String normalized = stringValue(player).trim();
			if (!normalized.isBlank() && !selectedPlayers.contains(normalized)) selectedPlayers.add(normalized);
		}
		List<String> permissionLevels = new ArrayList<>();
		for (String level : raw.permissionLevels == null ? List.<String>of() : raw.permissionLevels) {
			String normalized = stringValue(level).trim().toLowerCase(Locale.ROOT);
			if (MCDR_PERMISSION_LEVELS.contains(normalized) && !permissionLevels.contains(normalized)) {
				permissionLevels.add(normalized);
			}
		}
		if (type.equals("access") && !selectedPlayers.isEmpty()
				&& sections.contains("serverSwitches")) {
			throw new IllegalArgumentException("按玩家选择性同步时不能同时同步服务器访问开关");
		}
		String backupSelection = stringValue(raw.backupSelection).trim().toLowerCase(Locale.ROOT);
		if (backupSelection.isBlank()) backupSelection = "latest";
		if (!List.of("latest", "selected").contains(backupSelection)) {
			throw new IllegalArgumentException("备份同步方式只能为 latest 或 selected");
		}
		int backupCount = Math.max(1, Math.min(50, raw.backupCount <= 0 ? 1 : raw.backupCount));
		List<Long> backupIds = longList(raw.backupIds);
		if (type.equals("backup") && backupSelection.equals("selected") && backupIds.isEmpty()) {
			throw new IllegalArgumentException("按指定快照同步时至少选择一个备份快照");
		}
		SyncTask task = new SyncTask();
		task.id = stringValue(raw.id).trim();
		if (task.id.isBlank()) task.id = UUID.randomUUID().toString();
		task.type = type;
		task.sourceInstanceId = source.id;
		task.targetInstanceIds = new ArrayList<>(targetIds);
		task.sections = sections;
		task.mode = mode;
		task.selectedPlayers = selectedPlayers;
		task.permissionLevels = permissionLevels;
		task.backupSelection = backupSelection;
		task.backupCount = backupCount;
		task.backupIds = backupIds;
		task.enabled = raw.enabled;
		task.name = stringValue(raw.name).trim();
		if (task.name.isBlank()) {
			String targetNames = targetIds.stream()
					.map(id -> records.get(id) == null ? id : records.get(id).name)
					.collect(java.util.stream.Collectors.joining("、"));
			task.name = source.name + " → " + targetNames + " · " + syncTaskTypeLabel(type);
		}
		return task;
	}

	private static String syncTaskTypeLabel(String type) {
		return switch (type) {
			case "content" -> "Mod / 插件";
			case "world" -> "地图";
			case "backup" -> "备份快照";
			default -> "玩家与权限";
		};
	}

	private void runScheduledSyncTick() {
		if (closing.get()) return;
		SyncSchedule schedule = syncSchedule;
		if (!schedule.enabled || schedule.tasks == null) return;
		if (schedule.tasks.stream().noneMatch(task -> task.enabled)) return;
		long now = System.currentTimeMillis();
		if (schedule.nextRunAt > now) return;
		if (!scheduledSyncRunPending.compareAndSet(false, true)) return;
		runSyncScheduleInternal("scheduled");
	}

	private void runSyncScheduleInternal(String trigger) {
		SyncSchedule schedule = syncSchedule;
		if (schedule.tasks == null || schedule.tasks.isEmpty()) {
			scheduledSyncRunPending.set(false);
			return;
		}
		if (!operationLock.tryLock()) {
			scheduledSyncRunPending.set(false);
			schedule.lastStatus = "skipped";
			schedule.lastMessage = "控制中心正在执行「"
					+ (activeOperation.isBlank() ? "其他操作" : activeOperation)
					+ "」，定时同步已顺延 1 分钟";
			schedule.nextRunAt = System.currentTimeMillis() + 60_000L;
			saveSyncSchedule();
			return;
		}
		String previousLabel = activeOperation;
		boolean outermost = previousLabel == null || previousLabel.isBlank();
		if (outermost) {
			activeOperation = trigger.equals("manual") ? "手动执行自动同步" : "定时自动同步";
			activeOperationStartedAt = System.currentTimeMillis();
		}
		long startedAt = System.currentTimeMillis();
		List<Map<String, Object>> results = new ArrayList<>();
		List<String> stopped = new ArrayList<>();
		String fatalError = "";
		List<SyncTask> tasks = schedule.tasks == null
				? List.of()
				: schedule.tasks.stream().filter(task -> task.enabled).toList();
		try {
			schedule.running = true;
			schedule.currentTrigger = trigger;
			schedule.currentTask = "";
			saveSyncSchedule();

			Map<String, Boolean> originallyRunning = new LinkedHashMap<>();
			if (schedule.stopRunningInstances) {
				Set<String> involved = scheduledStopInstanceIds(tasks);
				for (String id : involved) {
					InstanceRecord record = records.get(id);
					if (record == null) continue;
					InstanceActivity activity = loadInstanceActivity(record);
					if (activity.minecraftOnline || activity.minecraftStarting || activity.mcdrOnline) {
						originallyRunning.put(id, true);
					}
				}
				for (String id : originallyRunning.keySet()) {
					InstanceRecord record = requireInstance(id);
					schedule.currentTask = "停止实例 " + record.name;
					saveSyncSchedule();
					stopInstanceServicesAndWait(record, 90);
					stopped.add(id);
				}
			}

			boolean anyFailed = false;
			boolean anySuccess = false;
			for (SyncTask task : tasks) {
				schedule.currentTask = task.name;
				saveSyncSchedule();
				Map<String, Object> item = new LinkedHashMap<>();
				item.put("taskId", task.id);
				item.put("name", task.name);
				item.put("type", task.type);
				try {
					Map<String, Object> result = executeScheduledSyncTask(task);
					String status = stringValue(result.get("status"));
					if (status.isBlank()) status = "success";
					item.put("status", status);
					item.put("message", stringValue(result.get("message")));
					if (status.equals("success")) anySuccess = true;
				} catch (Exception e) {
					anyFailed = true;
					item.put("status", "failed");
					item.put("message", rootMessage(e));
					appendControlError("sync", e);
				}
				results.add(item);
			}
			fatalError = anyFailed
					? (anySuccess ? "部分定时同步任务失败" : "定时同步任务全部失败")
					: "";
		} catch (Exception e) {
			fatalError = rootMessage(e);
			appendControlError("sync", e);
		} finally {
			List<String> restored = new ArrayList<>();
			List<String> restoreErrors = new ArrayList<>();
			if (schedule.restoreRunningInstances && !closing.get()) {
				for (String id : stopped) {
					try {
						InstanceRecord record = requireInstance(id);
						startInstanceServices(record);
						restored.add(record.name);
					} catch (Exception e) {
						restoreErrors.add(id + "：" + rootMessage(e));
						appendControlError(id, e);
					}
				}
			}
			long completedAt = System.currentTimeMillis();
			boolean anyTaskSuccess = results.stream()
					.anyMatch(item -> "success".equals(item.get("status")));
			boolean anyTaskFailed = results.stream()
					.anyMatch(item -> "failed".equals(item.get("status")));
			schedule.lastRunAt = startedAt;
			schedule.lastCompletedAt = completedAt;
			schedule.lastResults = results;
			if (!fatalError.isBlank()) {
				schedule.lastStatus = anyTaskSuccess ? "partial" : "failed";
				schedule.lastMessage = fatalError + (restoreErrors.isEmpty() ? "" : "；恢复实例失败：" + String.join("；", restoreErrors));
			} else if (anyTaskFailed) {
				schedule.lastStatus = anyTaskSuccess ? "partial" : "failed";
				schedule.lastMessage = anyTaskSuccess ? "部分同步任务完成，部分任务失败" : "同步任务全部失败";
			} else if (anyTaskSuccess) {
				schedule.lastStatus = "success";
				schedule.lastMessage = "自动同步完成"
						+ (restored.isEmpty() ? "" : "；已恢复运行实例：" + String.join("、", restored));
			} else {
				schedule.lastStatus = "skipped";
				schedule.lastMessage = "自动同步已执行，但没有需要同步的变更";
			}
			if (!restoreErrors.isEmpty()) {
				schedule.lastMessage += "；恢复实例失败：" + String.join("；", restoreErrors);
			}
			schedule.nextRunAt = schedule.enabled
					? completedAt + schedule.intervalMinutes * 60_000L
					: 0L;
			schedule.running = false;
			schedule.currentTask = "";
			schedule.currentTrigger = "";
			saveSyncSchedule();
			if (outermost) {
				activeOperation = "";
				activeOperationStartedAt = 0L;
			}
			operationLock.unlock();
			scheduledSyncRunPending.set(false);
		}
	}

	private Set<String> scheduledStopInstanceIds(List<SyncTask> tasks) {
		Set<String> involved = new LinkedHashSet<>();
		for (SyncTask task : tasks) {
			String type = task.type == null ? "access" : task.type;
			boolean fullServiceStop = type.equals("world") || type.equals("backup");
			if (fullServiceStop && task.sourceInstanceId != null && records.containsKey(task.sourceInstanceId)) {
				involved.add(task.sourceInstanceId);
			}
			boolean targetMinecraftStop = fullServiceStop
					|| type.equals("content") && task.sections != null && task.sections.contains("fabricMods")
					|| type.equals("access") && task.sections != null
							&& task.sections.stream().anyMatch(ACCESS_RESTART_SECTIONS::contains);
			if (targetMinecraftStop && task.targetInstanceIds != null) {
				for (String id : task.targetInstanceIds) {
					if (id != null && records.containsKey(id)) involved.add(id);
				}
			}
		}
		return involved;
	}

	private void stopInstanceServicesAndWait(InstanceRecord record, int timeoutSeconds)
			throws IOException, InterruptedException {
		stopInstanceServices(record);
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.max(1, timeoutSeconds));
		while (System.nanoTime() < deadline) {
			InstanceActivity activity = loadInstanceActivity(record);
			if (!activity.minecraftOnline && !activity.minecraftStarting && !activity.mcdrOnline) {
				return;
			}
			Thread.sleep(500L);
		}
		throw new IllegalStateException(
				"实例 " + record.name + " 未能在 " + timeoutSeconds + " 秒内完全停止，已取消本次自动同步"
		);
	}

	private Map<String, Object> executeScheduledSyncTask(SyncTask task) throws IOException {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("sourceInstanceId", task.sourceInstanceId);
		body.put("targetInstanceIds", task.targetInstanceIds);
		Map<String, Object> preview;
		String type = task.type == null ? "access" : task.type;
		if (type.equals("world")) {
			preview = previewWorldSync(body);
		} else if (type.equals("backup")) {
			List<Long> backupIds = task.backupIds == null ? List.of() : task.backupIds;
			if (!"selected".equals(task.backupSelection) || backupIds.isEmpty()) {
				BackupDatabase.Result sourceDb = BackupDatabase.read(
						backupDatabasePath(requireInstance(task.sourceInstanceId)),
						500
				);
				if (!sourceDb.available()) {
					throw new IOException("来源实例的 PrimeBackup 数据库不可用：" + sourceDb.error());
				}
				int count = Math.max(1, Math.min(50, task.backupCount));
				backupIds = sourceDb.backups().stream()
						.limit(count)
						.map(item -> ((Number) item.get("id")).longValue())
						.toList();
				if (backupIds.isEmpty()) {
					throw new IllegalStateException("来源实例没有可供定时同步的备份快照");
				}
			}
			body.put("backupIds", backupIds);
			preview = previewBackupSync(body);
		} else {
			body.put("sections", task.sections);
			body.put("mode", task.mode);
			if (task.selectedPlayers != null && !task.selectedPlayers.isEmpty()) {
				body.put("selectedPlayers", task.selectedPlayers);
			}
			if (task.permissionLevels != null && !task.permissionLevels.isEmpty()) {
				body.put("permissionLevels", task.permissionLevels);
			}
			preview = previewAccessSync(body);
		}
		if (!boolValue(preview.get("canApply"), false)) {
			String reason = firstBlockedReason(preview);
			throw new IllegalStateException(
					reason.isBlank() ? "同步预览存在阻止项，未执行写入" : reason
			);
		}
		boolean anyChanges = false;
		if (preview.get("targets") instanceof List<?> targets) {
			for (Object target : targets) {
				if (target instanceof Map<?, ?> map && Boolean.TRUE.equals(map.get("hasChanges"))) {
					anyChanges = true;
					break;
				}
			}
		}
		if (!anyChanges) {
			Map<String, Object> skipped = new LinkedHashMap<>();
			skipped.put("status", "skipped");
			skipped.put("message", "没有需要同步的变更");
			return skipped;
		}
		Map<String, Object> applyBody = new LinkedHashMap<>();
		applyBody.put("previewId", preview.get("previewId"));
		applyBody.put("confirm", true);
		Map<String, Object> applied = switch (type) {
			case "world" -> applyWorldSync(applyBody);
			case "backup" -> applyBackupSync(applyBody);
			default -> applyAccessSync(applyBody);
		};
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("status", "success");
		output.put("message", stringValue(applied.get("message")));
		return output;
	}

	private static String firstBlockedReason(Map<String, Object> preview) {
		if (preview == null) return "";
		if (preview.get("targets") instanceof List<?> targets) {
			for (Object target : targets) {
				if (target instanceof Map<?, ?> map) {
					String reason = stringValue(map.get("blockedReason"));
					if (!reason.isBlank()) return reason;
				}
			}
		}
		if (preview.get("warnings") instanceof List<?> warnings) {
			for (Object warning : warnings) {
				String text = stringValue(warning);
				if (text.contains("无法") || text.contains("正在运行")) return text;
			}
		}
		return "";
	}

	private Map<String, Object> startInstanceServices(InstanceRecord record) throws IOException, InterruptedException {
		return startInstanceServices(record, new LinkedHashMap<>());
	}

	private Map<String, Object> startInstanceServices(
			InstanceRecord record,
			Map<Integer, InstanceRecord> claimedPorts
	) throws IOException, InterruptedException {
		assertInstanceUsable(record);
		Map<String, Object> initialState = fetchInstanceStatus(record);
		if (Boolean.TRUE.equals(initialState.get("minecraftOnline"))
				|| Boolean.TRUE.equals(initialState.get("minecraftActive"))
				|| Boolean.TRUE.equals(initialState.get("minecraftStarting"))) {
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("accepted", true);
			output.put("id", record.id);
			output.put("externalRunning", true);
			output.put("message", "检测到 Minecraft 已由外部启动，未重复启动");
			return output;
		}
		claimMinecraftPort(record, claimedPorts);
		try {
			if (!record.primary) {
				prepareInstanceComponents(record);
			}
			Path serverDir = resolveInsideRoot(record.serverDirectory);
			if (effectiveServerJar(record) == null) {
				throw ErrorCatalog.serverJarMissing();
			}
			if (findFabricMod(serverDir) == null) {
				throw ErrorCatalog.fabricModMissing();
			}
			startChildManager(record);
			syncVelocityConfig();
			Map<String, Object> status = fetchInstanceStatus(record);
			if (Boolean.TRUE.equals(status.get("minecraftOnline"))
					|| Boolean.TRUE.equals(status.get("minecraftActive"))
					|| Boolean.TRUE.equals(status.get("minecraftStarting"))) {
				releaseMinecraftPortClaim(record, claimedPorts);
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
				throw childProblem(response.body(), "启动实例失败");
			}
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("accepted", true);
			output.put("id", record.id);
			output.put("message", "实例 " + record.name + " 启动请求已提交");
			return output;
		} catch (IOException | InterruptedException e) {
			releaseMinecraftPortClaim(record, claimedPorts);
			throw e;
		} catch (RuntimeException e) {
			releaseMinecraftPortClaim(record, claimedPorts);
			throw e;
		}
	}

	private Map<String, Object> stopInstanceServices(InstanceRecord record) throws IOException, InterruptedException {
		if (!isManagerHealthy(record)) {
			return Map.of("accepted", true, "id", record.id, "message", "实例代理尚未运行");
		}
		HttpResponse<byte[]> response = childRequest(
				record, "POST", "/api/v1/services/action", "{\"action\":\"stop_all\"}"
		);
		if (response.statusCode() >= 400) {
			throw childProblem(response.body(), "停止实例失败");
		}
		return Map.of("accepted", true, "id", record.id, "message", "实例 " + record.name + " 停止请求已提交");
	}

	private Map<String, Object> restartInstanceServices(InstanceRecord record)
			throws IOException, InterruptedException {
		assertInstanceUsable(record);
		assertConfiguredMinecraftPort(record);
		startChildManager(record);
		HttpResponse<byte[]> response = childRequest(
				record, "POST", "/api/v1/services/action", "{\"action\":\"restart_all\"}"
		);
		if (response.statusCode() >= 400) {
			throw childProblem(response.body(), "重启实例失败");
		}
		return Map.of("accepted", true, "id", record.id, "message", "实例 " + record.name + " 重启请求已提交");
	}

	private void assertConfiguredMinecraftPort(InstanceRecord record) {
		if (record.primary) {
			return;
		}
		int port = effectiveGamePort(record);
		List<String> primaryConflicts = snapshotRecords().stream()
				.filter(peer -> peer.enabled && peer.primary && !peer.id.equals(record.id))
				.filter(peer -> effectiveGamePort(peer) == port)
				.map(this::instanceDisplayName)
				.toList();
		if (!primaryConflicts.isEmpty()) {
			throw ErrorCatalog.portConflict(
					record.name,
					port,
					String.join("、", primaryConflicts)
			);
		}
	}

	private void claimMinecraftPort(
			InstanceRecord record,
			Map<Integer, InstanceRecord> claimedPorts
	) throws IOException {
		assertConfiguredMinecraftPort(record);
		int port = effectiveGamePort(record);
		if (port < 1 || port > 65535) {
			throw ErrorCatalog.invalidPort(port);
		}
		List<InstanceRecord> enabledPeers = snapshotRecords().stream()
				.filter(peer -> peer.enabled && !peer.id.equals(record.id))
				.toList();
		synchronized (claimedPorts) {
			InstanceRecord owner = claimedPorts.get(port);
			if (owner != null && !owner.id.equals(record.id)) {
				throw ErrorCatalog.portConflict(
						record.name,
						port,
						instanceDisplayName(owner)
				);
			}
			List<String> activeConflicts = new ArrayList<>();
			for (InstanceRecord peer : enabledPeers) {
				if (effectiveGamePort(peer) != port) {
					continue;
				}
				Path peerServer = resolveInsideRoot(peer.serverDirectory);
				String peerIp = property(peerServer.resolve("server.properties"), "server-ip", "");
				if (isPortListening(port, peerIp)) {
					activeConflicts.add(instanceDisplayName(peer));
				}
			}
			if (!activeConflicts.isEmpty()) {
				throw ErrorCatalog.portConflict(
						record.name,
						port,
						String.join("、", activeConflicts)
				);
			}
			Path serverDir = resolveInsideRoot(record.serverDirectory);
			String serverIp = property(serverDir.resolve("server.properties"), "server-ip", "");
			if (!PortRegistry.canBind(port, normalizedBindHost(serverIp))) {
				throw ErrorCatalog.minecraftPortInUse(port);
			}
			claimedPorts.put(port, record);
		}
	}

	private void releaseMinecraftPortClaim(
			InstanceRecord record,
			Map<Integer, InstanceRecord> claimedPorts
	) {
		int port = effectiveGamePort(record);
		synchronized (claimedPorts) {
			claimedPorts.remove(port, record);
		}
	}

	private String instanceDisplayName(InstanceRecord record) {
		return record.name + "（" + record.id + "）";
	}

	private List<String> instanceMissingPaths(InstanceRecord record) {
		List<String> missing = new ArrayList<>();
		Path serverDirectory = resolveInsideRoot(record.serverDirectory);
		if (!Files.isDirectory(serverDirectory)) {
			missing.add("服务端目录");
		}
		Path config = resolveInsideRoot(record.configPath);
		if (!Files.isRegularFile(config)) {
			missing.add("实例配置");
		}
		if (!record.primary) {
			Path workspace = resolveInsideRoot(record.workspaceDirectory);
			if (!Files.isDirectory(workspace)) {
				missing.add("工作区目录");
			}
		}
		return missing;
	}

	private boolean isInstanceDeleted(InstanceRecord record) {
		return !instanceMissingPaths(record).isEmpty();
	}

	private void assertInstanceUsable(InstanceRecord record) {
		if (isInstanceDeleted(record)) {
			throw ErrorCatalog.instanceDeleted(record.name);
		}
	}

	private static String normalizedBindHost(String host) {
		String value = host == null ? "" : host.trim();
		if (value.isBlank() || value.equals("0.0.0.0") || value.equals("::")) {
			return "0.0.0.0";
		}
		return value;
	}

	private Map<String, Object> prepareInstanceComponents(InstanceRecord record) throws IOException {
		assertInstanceUsable(record);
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
		assertInstanceUsable(record);
		synchronized (children) {
			ChildProcess current = children.get(record.id);
			if (isManagerHealthy(record)) return;
			if (current != null && current.process.isAlive()) {
				waitForHealth(record, 25_000L);
				return;
			}
			if (!PortRegistry.canBind(record.managerPort, "127.0.0.1")) {
				throw ErrorCatalog.ioCoded(
						ErrorCatalog.E_MANAGER_PORT_IN_USE,
						409,
						ErrorCatalog.params(
								"instance", record.name,
								"port", Integer.toString(record.managerPort)
						)
				);
			}
			if (!PortRegistry.canBind(record.bridgePort, "127.0.0.1")) {
				throw ErrorCatalog.ioCoded(
						ErrorCatalog.E_BRIDGE_PORT_IN_USE,
						409,
						ErrorCatalog.params("port", Integer.toString(record.bridgePort))
				);
			}
			Path config = resolveInsideRoot(record.configPath);
			if (!Files.isRegularFile(config)) {
				throw ErrorCatalog.coded(
						ErrorCatalog.E_OPERATION_FAILED,
						409,
						ErrorCatalog.params("detail", "实例配置文件不存在：" + record.configPath),
						null
				);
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
		TransferTarget transferTarget;
		try {
			transferTarget = transferTarget(record);
		} catch (RuntimeException ignored) {
			transferTarget = new TransferTarget(
					"127.0.0.1",
					record.gamePort > 0 && record.gamePort <= 65535 ? record.gamePort : 25565
			);
		}
		output.put("transferAddress", record.transferAddress == null ? "" : record.transferAddress);
		output.put("transferTarget", transferTarget.display());
		output.put("acceptsTransfers", acceptsTransfers(record));
		output.put("managerPort", record.managerPort);
		output.put("bridgePort", record.bridgePort);
		output.put("configPath", record.configPath);
		output.put("serverDirectory", record.serverDirectory);
		output.put("workspaceDirectory", record.workspaceDirectory);
		output.put("sharedRuntime", !record.primary);
		List<String> missingPaths = instanceMissingPaths(record);
		boolean deleted = !missingPaths.isEmpty();
		output.put("deleted", deleted);
		output.put("missingPaths", missingPaths);
		output.put("canDelete", !record.primary);
		if (deleted) {
			boolean agentOnline = isManagerHealthy(record);
			Map<String, Object> status = agentOnline ? fetchInstanceStatus(record) : Map.of();
			output.put(
					"missingReason",
					"检测到" + String.join("、", missingPaths) + "不存在或不完整"
			);
			output.put("hasServerJar", false);
			output.put("serverJarName", null);
			output.put("hasFabricMod", false);
			output.put("fabricModName", null);
			output.put("hasFabricProxyMod", false);
			output.put("fabricProxyModName", null);
			output.put("serverIp", "");
			output.put("backendExposed", false);
			output.put("mcdrComponentsManaged", true);
			output.put("plugins", Map.of());
			output.put("agentOnline", agentOnline);
			output.put("mcdrOnline", boolValue(status.get("mcdrOnline"), false));
			output.put("minecraftOnline", boolValue(status.get("minecraftOnline"), false));
			output.put("minecraftActive", boolValue(status.get("minecraftActive"), false));
			output.put("minecraftStarting", boolValue(status.get("minecraftStarting"), false));
			output.put("lastStartupError", status.get("lastStartupError"));
			output.put("lastErrorCode", status.get("lastStopCode"));
			output.put("lastErrorParams", status.get("lastStopParams"));
			output.put("state", "deleted");
			output.put("portConflict", false);
			output.put("portConflictCode", null);
			output.put("portConflictReason", null);
			output.put("portConflictParams", null);
			return output;
		}
		output.put("missingReason", null);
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
		output.put("plugins", PluginAvailability.scan(resolveInsideRoot(record.workspaceDirectory)));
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
			output.put("lastErrorCode", status.get("lastStopCode"));
			output.put("lastErrorParams", status.get("lastStopParams"));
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
		boolean runningOrStarting = boolValue(output.get("minecraftOnline"), false)
				|| boolValue(output.get("minecraftActive"), false)
				|| boolValue(output.get("minecraftStarting"), false);
		Map<String, Object> portIssue = portConflictInfo(record, runningOrStarting);
		output.put("portConflict", portIssue.get("conflict"));
		output.put("portConflictCode", portIssue.get("code"));
		output.put("portConflictReason", portIssue.get("reason"));
		output.put("portConflictParams", portIssue.get("params"));
		return output;
	}

	private Map<String, Object> portConflictInfo(InstanceRecord record, boolean runningOrStarting) {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("conflict", false);
		output.put("code", null);
		output.put("reason", null);
		output.put("params", null);
		int port = effectiveGamePort(record);
		if (port < 1 || port > 65535) {
			ErrorCatalog.Problem problem = ErrorCatalog.problem(
					ErrorCatalog.E_INVALID_PORT,
					ErrorCatalog.params("port", Integer.toString(port))
			);
			output.put("conflict", true);
			output.put("code", problem.code());
			output.put("reason", problem.message());
			output.put("params", problem.params());
			return output;
		}
		List<String> samePortPeers = snapshotRecords().stream()
				.filter(peer -> peer.enabled && !peer.id.equals(record.id))
				.filter(peer -> effectiveGamePort(peer) == port)
				.map(this::instanceDisplayName)
				.toList();
		if (!samePortPeers.isEmpty()) {
			ErrorCatalog.Problem problem = ErrorCatalog.problem(
					ErrorCatalog.E_PORT_CONFLICT,
					ErrorCatalog.params(
							"instance", record.name,
							"port", Integer.toString(port),
							"conflicts", String.join("、", samePortPeers)
					)
			);
			output.put("conflict", true);
			output.put("code", problem.code());
			output.put("reason", problem.message());
			output.put("params", problem.params());
			return output;
		}
		if (!runningOrStarting) {
			Path serverDir = resolveInsideRoot(record.serverDirectory);
			String serverIp = property(serverDir.resolve("server.properties"), "server-ip", "");
			if (isPortListening(port, serverIp)) {
				ErrorCatalog.Problem problem = ErrorCatalog.problem(
						ErrorCatalog.E_MINECRAFT_PORT_IN_USE,
						ErrorCatalog.params("port", Integer.toString(port))
				);
				output.put("conflict", true);
				output.put("code", problem.code());
				output.put("reason", problem.message());
				output.put("params", problem.params());
			}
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
			if (root.has("lastStopCode") && !root.get("lastStopCode").isJsonNull()) {
				output.put("lastStopCode", root.get("lastStopCode").getAsString());
			}
			if (root.has("lastStopParams") && root.get("lastStopParams").isJsonObject()) {
				Map<String, String> params = new LinkedHashMap<>();
				for (Map.Entry<String, JsonElement> entry
						: root.getAsJsonObject("lastStopParams").entrySet()) {
					if (entry.getValue() != null && entry.getValue().isJsonPrimitive()) {
						params.put(entry.getKey(), entry.getValue().getAsString());
					}
				}
				output.put("lastStopParams", params);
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

	private Map<String, Object> runInstanceCommand(InstanceRecord record, String kind, String command) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("kind", kind);
		body.put("source", "console");
		body.put("command", command);
		Map<String, Object> output = new LinkedHashMap<>();
		try {
			HttpResponse<byte[]> response = childRequest(
					record,
					"POST",
					"/api/v1/commands/execute",
					GSON.toJson(body),
					Duration.ofSeconds(8)
			);
			if (response.statusCode() >= 400) {
				output.put("accepted", false);
				output.put("message", extractMessage(response.body(), "实例控制代理未执行命令"));
				return output;
			}
			output.put("accepted", true);
			output.put("message", "命令已提交");
			return output;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			output.put("accepted", false);
			output.put("message", "热重载命令被中断");
			return output;
		} catch (Exception e) {
			output.put("accepted", false);
			output.put("message", rootMessage(e));
			return output;
		}
	}

	private boolean isManagerHealthy(InstanceRecord record) {
		try {
			HttpRequest request = HttpRequest.newBuilder(
							URI.create("http://127.0.0.1:" + record.managerPort + "/api/v1/manager/info")
					)
					.timeout(Duration.ofMillis(900))
					.header("X-PrimeBackup-Token", record.token)
					.header("Accept", "application/json")
					.GET()
					.build();
			HttpResponse<String> response = http.send(
					request,
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
			);
			if (response.statusCode() != 200) return false;
			JsonObject info = JsonParser.parseString(response.body()).getAsJsonObject();
			if (info.has("controlCenter") && info.get("controlCenter").getAsBoolean()) {
				return false;
			}
			String instanceId = info.has("instanceId") && !info.get("instanceId").isJsonNull()
					? info.get("instanceId").getAsString()
					: "";
			return !instanceId.isBlank() && instanceId.equals(record.id);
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
			if (registrySchemaVersion < 2) {
				primary.autoStart = true;
				registrySchemaVersion = 2;
			}
			if (primary.autoStart != rootConfig.autoStartServer()) {
				rootConfig.update(Map.of("autoStartServer", Boolean.toString(primary.autoStart)));
			}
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
		record.autoStart = true;
		registrySchemaVersion = 2;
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
			if (isInstanceDeleted(record)) {
				continue;
			}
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
			if (!"false".equals(properties.getProperty("autoStartServer", ""))) {
				properties.setProperty("autoStartServer", "false");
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
		registrySchemaVersion = registry.schemaVersion;
		defaultInstanceId = registry.defaultInstanceId == null ? "" : registry.defaultInstanceId;
		if (registry.instances == null) return;
		Set<Integer> seenPorts = new LinkedHashSet<>();
		for (InstanceRecord record : registry.instances) {
			if (record == null || record.id == null || record.id.isBlank()) continue;
			record.id = normalizeInstanceId(record.id);
			if (record.name == null || record.name.isBlank()) record.name = record.id;
			if (record.role == null || record.role.isBlank()) record.role = "custom";
			if (record.description == null) record.description = "";
			record.transferAddress = normalizeTransferAddress(record.transferAddress);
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
		registry.schemaVersion = registrySchemaVersion;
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

	private String targetWhitelistDenial(
			InstanceRecord record,
			String player,
			String playerUuid
	) throws IOException {
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		JsonArray bannedPlayers = readJsonArrayFile(serverDir.resolve("banned-players.json"));
		for (JsonElement element : bannedPlayers) {
			if (!element.isJsonObject()) continue;
			JsonObject entry = element.getAsJsonObject();
			String name = jsonString(entry.get("name")).trim();
			String uuid = normalizeCompactUuid(jsonString(entry.get("uuid")));
			if (name.equalsIgnoreCase(player)
					|| (!playerUuid.isBlank() && !uuid.isBlank() && uuid.equals(playerUuid))) {
				return "玩家 " + player + " 已被目标实例 " + record.name + " 封禁";
			}
		}
		Properties properties = loadProperties(serverDir.resolve("server.properties"));
		if (!Boolean.parseBoolean(properties.getProperty("white-list", "false"))) return null;
		JsonArray whitelist = readJsonArrayFile(serverDir.resolve("whitelist.json"));
		for (JsonElement element : whitelist) {
			if (!element.isJsonObject()) continue;
			JsonObject entry = element.getAsJsonObject();
			String name = jsonString(entry.get("name")).trim();
			String uuid = normalizeCompactUuid(jsonString(entry.get("uuid")));
			if (name.equalsIgnoreCase(player)
					|| (!playerUuid.isBlank() && !uuid.isBlank() && uuid.equals(playerUuid))) {
				return null;
			}
		}
		return "玩家 " + player + " 不在目标实例 " + record.name + " 的白名单中";
	}

	private static String normalizeCompactUuid(String value) {
		return value == null ? "" : value.replace("-", "").trim().toLowerCase(Locale.ROOT);
	}

	private TransferTarget transferTarget(InstanceRecord record) {
		int defaultPort = effectiveGamePort(record);
		if (defaultPort < 1 || defaultPort > 65535) {
			throw new IllegalStateException("目标实例 Minecraft 端口无效");
		}
		String configured = record.transferAddress == null ? "" : record.transferAddress.trim();
		if (configured.isEmpty()) {
			return new TransferTarget(transferHost(), defaultPort);
		}
		return parseTransferAddress(configured, defaultPort);
	}

	private static String normalizeTransferAddress(String value) {
		String raw = value == null ? "" : value.trim();
		if (raw.isEmpty()) return "";
		if (raw.length() > 300
				|| raw.contains("/")
				|| raw.contains("\\")
				|| raw.contains("?")
				|| raw.contains("#")
				|| raw.chars().anyMatch(Character::isWhitespace)) {
			throw new IllegalArgumentException(
					"对外切服地址格式无效：请填写域名或 IP，可带端口，例如 mc.example.com 或 mc.example.com:25567"
			);
		}
		parseTransferAddress(raw, 25565);
		return raw;
	}

	private static TransferTarget parseTransferAddress(String raw, int defaultPort) {
		String value = raw == null ? "" : raw.trim();
		if (value.isEmpty() || value.length() > 300) {
			throw new IllegalArgumentException("对外切服地址不能为空且不能超过 300 个字符");
		}
		if (value.startsWith("[")) {
			int close = value.indexOf(']');
			if (close <= 1) {
				throw new IllegalArgumentException("IPv6 对外地址格式无效，应类似 [2001:db8::1]:25567");
			}
			String ip = value.substring(1, close);
			if (!ip.matches("[0-9A-Fa-f:.]+")) {
				throw new IllegalArgumentException("IPv6 对外地址格式无效");
			}
			if (close == value.length() - 1) {
				return new TransferTarget(value.substring(0, close + 1), defaultPort);
			}
			if (value.charAt(close + 1) != ':') {
				throw new IllegalArgumentException("IPv6 对外地址端口格式无效");
			}
			return new TransferTarget(
					value.substring(0, close + 1),
					parseTransferPort(value.substring(close + 2))
			);
		}
		int firstColon = value.indexOf(':');
		int lastColon = value.lastIndexOf(':');
		if (firstColon >= 0 && firstColon == lastColon) {
			String host = value.substring(0, firstColon);
			if (!validTransferHost(host)) {
				throw new IllegalArgumentException("对外切服地址主机名无效");
			}
			return new TransferTarget(host, parseTransferPort(value.substring(firstColon + 1)));
		}
		if (firstColon >= 0) {
			if (!value.matches("[0-9A-Fa-f:.]+")) {
				throw new IllegalArgumentException("IPv6 对外地址格式无效");
			}
			return new TransferTarget(value, defaultPort);
		}
		if (!validTransferHost(value)) {
			throw new IllegalArgumentException("对外切服地址主机名无效");
		}
		return new TransferTarget(value, defaultPort);
	}

	private static boolean validTransferHost(String host) {
		return host != null
				&& !host.isBlank()
				&& host.length() <= 253
				&& host.matches("[A-Za-z0-9._-]+");
	}

	private static int parseTransferPort(String value) {
		try {
			int port = Integer.parseInt(value);
			if (port < 1 || port > 65535) throw new NumberFormatException();
			return port;
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("对外切服端口必须是 1-65535 之间的整数");
		}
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

	private ImportantFileBackup backupImportantFiles(
			InstanceRecord record,
			boolean deleteData
	) throws IOException {
		String timestamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
				.withZone(ZoneOffset.UTC)
				.format(java.time.Instant.now())
				+ "-"
				+ String.format("%04x", RANDOM.nextInt(0x10000));
		Path backupDir = controlRoot.resolve("backups")
				.resolve("deleted-instances")
				.resolve(record.id)
				.resolve(timestamp)
				.normalize();
		ensureInsideRoot(backupDir);
		Files.createDirectories(backupDir);

		List<String> copied = new ArrayList<>();
		List<String> skipped = new ArrayList<>();
		long[] totalBytes = new long[] {0L};
		Path configFile = resolveInsideRoot(record.configPath);
		Path serverDir = resolveInsideRoot(record.serverDirectory);
		Path workspaceDir = resolveInsideRoot(record.workspaceDirectory);

		copyImportantFile(
				configFile,
				backupDir.resolve("config").resolve("manager.properties"),
				copied,
				skipped,
				totalBytes
		);
		for (String name : List.of(
				"server.properties",
				"eula.txt",
				"whitelist.json",
				"ops.json",
				"banned-players.json",
				"banned-ips.json",
				"usercache.json",
				"server-icon.png"
		)) {
			copyImportantFile(
					serverDir.resolve(name),
					backupDir.resolve("server").resolve(name),
					copied,
					skipped,
					totalBytes
			);
		}
		copyImportantDirectory(
				serverDir.resolve("config"),
				backupDir.resolve("server").resolve("config"),
				copied,
				skipped,
				totalBytes
		);
		for (String relativeName : List.of("mcdr/config.yml", "mcdr/permissions.yml")) {
			Path source = workspaceDir.resolve(relativeName);
			copyImportantFile(
					source,
					backupDir.resolve("workspace").resolve(relativeName),
					copied,
					skipped,
					totalBytes
			);
		}
		copyImportantDirectory(
				workspaceDir.resolve("mcdr").resolve("config"),
				backupDir.resolve("workspace").resolve("mcdr").resolve("config"),
				copied,
				skipped,
				totalBytes
		);
		Path migrationManifest = controlRoot.resolve("instances")
				.resolve(record.id)
				.resolve("migration")
				.resolve("migration.json");
		copyImportantFile(
				migrationManifest,
				backupDir.resolve("migration").resolve("migration.json"),
				copied,
				skipped,
				totalBytes
		);

		Map<String, Object> manifest = new LinkedHashMap<>();
		manifest.put("schemaVersion", 1);
		manifest.put("backupAt", java.time.Instant.now().toString());
		manifest.put("deleteDataRequested", deleteData);
		manifest.put("id", record.id);
		manifest.put("name", record.name);
		manifest.put("role", record.role);
		manifest.put("description", record.description);
		manifest.put("primary", record.primary);
		manifest.put("enabled", record.enabled);
		manifest.put("autoStart", record.autoStart);
		manifest.put("configPath", record.configPath);
		manifest.put("serverDirectory", record.serverDirectory);
		manifest.put("workspaceDirectory", record.workspaceDirectory);
		manifest.put("managerPort", record.managerPort);
		manifest.put("bridgePort", record.bridgePort);
		manifest.put("gamePort", effectiveGamePort(record));
		manifest.put("copiedFiles", copied);
		manifest.put("skippedFiles", skipped);
		manifest.put("notes", List.of(
				"已备份实例配置、server.properties、玩家名单/OP/封禁列表、MCDR 配置与权限配置等关键文件",
				"未复制完整世界、pb_files、Mod/Plugin 二进制和日志；勾选删除全部数据时这些内容会一并删除"
		));
		Files.writeString(
				backupDir.resolve("manifest.json"),
				GSON.toJson(manifest) + System.lineSeparator(),
				StandardCharsets.UTF_8
		);
		return new ImportantFileBackup(
				backupDir,
				relative(initialRoot, backupDir),
				List.copyOf(copied),
				List.copyOf(skipped)
		);
	}

	private void copyImportantFile(
			Path source,
			Path target,
			List<String> copied,
			List<String> skipped,
			long[] totalBytes
	) throws IOException {
		if (source == null || !Files.isRegularFile(source) || Files.isSymbolicLink(source)) {
			return;
		}
		String label = relative(initialRoot, source);
		long size = Files.size(source);
		if (size > IMPORTANT_BACKUP_MAX_FILE_BYTES
				|| totalBytes[0] + size > IMPORTANT_BACKUP_MAX_TOTAL_BYTES) {
			skipped.add(label + "（超过关键文件备份大小限制）");
			return;
		}
		if (target.getParent() != null) {
			Files.createDirectories(target.getParent());
		}
		Files.copy(
				source,
				target,
				StandardCopyOption.REPLACE_EXISTING,
				StandardCopyOption.COPY_ATTRIBUTES
		);
		totalBytes[0] += size;
		copied.add(label);
	}

	private void copyImportantDirectory(
			Path source,
			Path target,
			List<String> copied,
			List<String> skipped,
			long[] totalBytes
	) throws IOException {
		if (source == null || !Files.isDirectory(source) || Files.isSymbolicLink(source)) {
			return;
		}
		Files.walkFileTree(source, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
				if (Files.isSymbolicLink(dir)) {
					skipped.add(relative(initialRoot, dir) + "（符号链接目录）");
					return FileVisitResult.SKIP_SUBTREE;
				}
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
					throws IOException {
				Path destination = target.resolve(source.relativize(file));
				copyImportantFile(file, destination, copied, skipped, totalBytes);
				return FileVisitResult.CONTINUE;
			}
		});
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

	private static boolean isMinecraftServerDirectoryRunning(Path serverDir, String worldName) {
		Path normalizedServer = serverDir.toAbsolutePath().normalize();
		Path world;
		try {
			world = normalizedServer.resolve(worldName == null ? "world" : worldName).normalize();
		} catch (RuntimeException ignored) {
			world = normalizedServer.resolve("world");
		}
		if (!world.startsWith(normalizedServer)) {
			world = normalizedServer.resolve("world");
		}
		Path sessionLock = world.resolve("session.lock");
		if (!Files.isRegularFile(sessionLock)) return false;
		try (FileChannel channel = FileChannel.open(
				sessionLock,
				StandardOpenOption.READ,
				StandardOpenOption.WRITE
		)) {
			try (FileLock lock = channel.tryLock()) {
				return lock == null;
			}
		} catch (OverlappingFileLockException e) {
			return true;
		} catch (IOException e) {
			try (FileChannel readOnly = FileChannel.open(sessionLock, StandardOpenOption.READ)) {
				try (FileLock shared = readOnly.tryLock(0L, Long.MAX_VALUE, true)) {
					return shared == null;
				}
			} catch (OverlappingFileLockException overlapping) {
				return true;
			} catch (IOException ignored) {
				return false;
			}
		}
	}

	private static int countJarFiles(Path directory) {
		if (directory == null || !Files.isDirectory(directory)) return 0;
		try (var stream = Files.list(directory)) {
			return (int) stream
					.filter(Files::isRegularFile)
					.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
					.count();
		} catch (IOException ignored) {
			return 0;
		}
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

	private static void deleteTreeStrict(Path root) throws IOException {
		if (root == null || !Files.exists(root)) {
			return;
		}
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
					throws IOException {
				Files.deleteIfExists(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException exc)
					throws IOException {
				if (exc != null) {
					throw exc;
				}
				Files.deleteIfExists(dir);
				return FileVisitResult.CONTINUE;
			}
		});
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

	private static ErrorCatalog.CodedException childProblem(byte[] body, String fallback) {
		try {
			JsonObject object = JsonParser.parseString(
					new String(body, StandardCharsets.UTF_8)
			).getAsJsonObject();
			String code = object.has("code") && !object.get("code").isJsonNull()
					? jsonString(object.get("code")).trim()
					: "";
			if (code.isBlank()
					&& object.has("error")
					&& !object.get("error").isJsonNull()) {
				String rawError = jsonString(object.get("error")).trim();
				if (rawError.startsWith("E_")) {
					code = rawError;
				}
			}
			LinkedHashMap<String, String> params = new LinkedHashMap<>();
			if (object.has("params")
					&& object.get("params").isJsonObject()) {
				for (Map.Entry<String, JsonElement> entry
						: object.getAsJsonObject("params").entrySet()) {
					if (entry.getValue() != null && entry.getValue().isJsonPrimitive()) {
						params.put(entry.getKey(), entry.getValue().getAsString());
					}
				}
			}
			String message = object.has("message") && !object.get("message").isJsonNull()
					? jsonString(object.get("message")).trim()
					: "";
			if (!code.isBlank()) {
				return ErrorCatalog.coded(
						code,
						409,
						params,
						message.isBlank() ? ErrorCatalog.message(code, params) : message,
						null
				);
			}
			if (!message.isBlank()) {
				return ErrorCatalog.coded(
						ErrorCatalog.E_OPERATION_FAILED,
						409,
						ErrorCatalog.params("detail", message),
						message,
						null
				);
			}
		} catch (Exception ignored) {
		}
		return ErrorCatalog.coded(
				ErrorCatalog.E_OPERATION_FAILED,
				409,
				ErrorCatalog.params("detail", fallback),
				fallback,
				null
		);
	}

	private static String batchActionSummary(
			String action,
			int succeeded,
			int failed,
			List<String> failureDetails
	) {
		String label = action.equals("start_all") ? "批量启动" : "批量停止";
		if (failed <= 0) {
			return label + "完成：成功 " + succeeded + " 个实例";
		}
		String details = failureDetails == null || failureDetails.isEmpty()
				? ""
				: " " + String.join("；", failureDetails);
		return label + "完成：成功 " + succeeded + " 个，失败 " + failed + " 个。" + details;
	}

	private void publishControlFailure(
			String action,
			String targetName,
			ErrorCatalog.Problem problem
	) {
		if (problem == null) {
			return;
		}
		String actionLabel = action.equals("stop_all") ? "停止" : "启动";
		String suggestion = controlFailureSuggestion(problem.code());
		List<Map<String, String>> details = new ArrayList<>();
		details.add(Map.of("label", "目标", "value", targetName == null ? "-" : targetName));
		details.add(Map.of("label", "错误码", "value", problem.code()));
		details.add(Map.of("label", "原因摘要", "value", problem.message()));
		details.add(Map.of("label", "处理建议", "value", suggestion));
		try {
			controlMessages.add(
					"server",
					"error",
					(targetName == null || targetName.isBlank() ? "服务" : targetName)
							+ " " + actionLabel + "失败",
					problem.display(),
					"批量操作中该目标未能完成" + actionLabel + "，其他实例会继续执行。"
							+ suggestion,
					details,
					null
			);
		} catch (IOException ignored) {
		}
	}

	private static String controlFailureSuggestion(String code) {
		if (code == null) {
			return "请查看该实例的消息详情和控制台日志后重试。";
		}
		return switch (code) {
			case ErrorCatalog.E_PORT_CONFLICT ->
					"前往该实例的“实例管理 → 网络与端口”修改 server-port；冲突端口不会被自动修改。";
			case ErrorCatalog.E_MINECRAFT_PORT_IN_USE ->
					"停止占用该端口的程序，或在“实例管理 → 网络与端口”中修改端口后重试。";
			case ErrorCatalog.E_BRIDGE_PORT_IN_USE, ErrorCatalog.E_MANAGER_PORT_IN_USE ->
					"停止占用内部端口的程序，或调整该实例配置中的端口后重试。";
			case ErrorCatalog.E_EULA_NOT_ACCEPTED ->
					"在首次设置或实例管理中确认接受 Minecraft EULA 后再启动。";
			case ErrorCatalog.E_SERVER_JAR_MISSING, ErrorCatalog.E_SERVER_JAR_NOT_CONFIGURED ->
					"将 Fabric 服务端启动 JAR 放入实例目录，或点击“从主服补齐”后再启动。";
			case ErrorCatalog.E_FABRIC_MOD_MISSING ->
					"将 PrimeBackup Porting 模组放入该实例的 mods/ 目录，或点击“从主服补齐”后再启动。";
			case ErrorCatalog.E_LIFECYCLE_BUSY ->
					"等待当前生命周期操作结束后再重试。";
			default -> "请查看消息详情、实例控制台和日志，确认原因后重试。";
		};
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
			syncScheduler.shutdownNow();
			boolean locked = false;
			try {
				locked = operationLock.tryLock(120, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			try {
				shutdownAll();
			} finally {
				if (locked) {
					activeOperation = "";
					activeOperationStartedAt = 0L;
					operationLock.unlock();
				}
			}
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
		String transferAddress = "";
		String token = "";
		String bridgeToken = "";
	}

	private record TransferTarget(String host, int port) {
		String display() {
			return host + ":" + port;
		}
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

	private record ImportantFileBackup(
			Path directory,
			String relativePath,
			List<String> copied,
			List<String> skipped
	) {
	}

	private static final class AccessSnapshot {
		String instanceId = "";
		String instanceName = "";
		boolean primary;
		boolean minecraftOnline;
		boolean minecraftStarting;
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

	private static final class AccessSyncDecision {
		String runtimeMode = "offline";
		String runtimeNote = "";
		String blockedReason = "";
		boolean requiresRestart;
		boolean hotReload;
		List<HotReloadStep> hotReloadSteps = new ArrayList<>();
	}

	private record HotReloadStep(String kind, String command) {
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

	private static final class InstanceActivity {
		boolean minecraftOnline;
		boolean minecraftStarting;
		boolean mcdrOnline;
	}

	private static final class WorldSnapshot {
		String instanceId = "";
		String instanceName = "";
		boolean primary;
		String worldName = "world";
		Path absoluteWorldPath;
		String relativeWorldPath = "";
		boolean exists;
		long fileCount;
		long totalBytes;
		long lastModifiedMs;
		int symlinkCount;
		String fingerprint = "";
		boolean minecraftOnline;
		boolean minecraftStarting;
		boolean mcdrOnline;

		Map<String, Object> toMap() {
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("instanceId", instanceId);
			output.put("instanceName", instanceName);
			output.put("primary", primary);
			output.put("worldName", worldName);
			output.put("relativePath", relativeWorldPath);
			output.put("exists", exists);
			output.put("fileCount", fileCount);
			output.put("totalBytes", totalBytes);
			output.put("lastModifiedMs", lastModifiedMs);
			output.put("symlinkCount", symlinkCount);
			output.put("fingerprint", fingerprint);
			output.put("minecraftOnline", minecraftOnline);
			output.put("minecraftStarting", minecraftStarting);
			output.put("mcdrOnline", mcdrOnline);
			return output;
		}
	}

	private static final class WorldSyncPlan {
		String previewId = "";
		String sourceId = "";
		String sourceName = "";
		String sourceFingerprint = "";
		String sourceWorldName = "";
		List<String> targetIds = List.of();
		long createdAt;
	}

	private static final class BackupSyncPlan {
		String previewId = "";
		String sourceId = "";
		String sourceName = "";
		List<Long> backupIds = List.of();
		Map<String, String> sourceKeys = new LinkedHashMap<>();
		List<String> targetIds = List.of();
		long createdAt;
	}

	static final class SyncSchedule {
		int schemaVersion = 1;
		boolean enabled;
		int intervalMinutes = 360;
		boolean stopRunningInstances = true;
		boolean restoreRunningInstances = true;
		List<SyncTask> tasks = new ArrayList<>();
		long lastRunAt;
		long lastCompletedAt;
		long nextRunAt;
		String lastStatus = "idle";
		String lastMessage = "";
		List<Map<String, Object>> lastResults = new ArrayList<>();
		transient boolean running;
		transient String currentTrigger = "";
		transient String currentTask = "";
	}

	static final class SyncTask {
		String id = "";
		String name = "";
		boolean enabled = true;
		String type = "access";
		String sourceInstanceId = "";
		List<String> targetInstanceIds = new ArrayList<>();
		List<String> sections = new ArrayList<>();
		String mode = "add_missing";
		List<String> selectedPlayers = new ArrayList<>();
		List<String> permissionLevels = new ArrayList<>();
		String backupSelection = "latest";
		int backupCount = 1;
		List<Long> backupIds = new ArrayList<>();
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

/*
 * PrimeBackup Porting - Prepares isolated workspaces, Python runtimes, MCDR/PB configuration, and cross-platform start scripts.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

final class RuntimeManager {
	private static final String VENDOR_ZIP_RESOURCE = "/primebackup/vendor.zip";
	private static final String EMBEDDED_RUNTIME_RESOURCE = "/primebackup/primebackup-venv.zip";

	private final ManagerConfig config;
	private final Path workspace;
	private final Path sharedRuntime;
	private final Path vendorRoot;
	private Path backupRoot;

	RuntimeManager(ManagerConfig config) {
		this.config = config;
		this.workspace = config.workspaceDirectory();
		this.sharedRuntime = config.sharedRuntimeDirectory();
		this.vendorRoot = sharedRuntime.resolve("vendor");
	}

	Path workspace() {
		return workspace;
	}

	Path mcdrDirectory() {
		return workspace.resolve("mcdr");
	}

	Path bridgeConfigPath() {
		return mcdrDirectory().resolve("config").resolve("prime_backup").resolve("config.json");
	}

	Path pythonLibraries() {
		return sharedRuntime.resolve("python-libs");
	}

	Path startupDiscoveryPath() {
		return workspace.resolve("startup-discovery.json");
	}

	void prepare() throws IOException, InterruptedException {
		Files.createDirectories(workspace);
		Files.createDirectories(sharedRuntime);
		backupRoot = null;
		Path runtimeRoot = sharedRuntime.resolve("runtime");
		Files.createDirectories(runtimeRoot);
		try (FileChannel channel = FileChannel.open(
				runtimeRoot.resolve(".primebackup-prepare.lock"),
				StandardOpenOption.CREATE,
				StandardOpenOption.WRITE
		); FileLock ignored = channel.lock()) {
			prepareLocked();
		}
	}

	private void prepareLocked() throws IOException, InterruptedException {
		if (config.runtimeBackend() == RuntimeBackend.BUNDLED_CPYTHON) {
			installEmbeddedRuntime();
		}
		extractVendor();
		Files.createDirectories(mcdrDirectory().resolve("plugins"));
		Files.createDirectories(mcdrDirectory().resolve("config").resolve("prime_backup"));
		Files.createDirectories(config.serverDirectory());
		Files.createDirectories(config.serverDirectory().resolve("pb_files"));
		Files.createDirectories(pythonLibraries());
		writeMcdrConfig();
		writePermissionConfig();
		writePrimeBackupConfig();
		writeServerEula();
		packagePrimeBackupPlugin();
		installBridgePlugin();
		if (!config.controlChild()) {
			writeStartScripts();
		}
		ensurePythonDependencies();
	}

	List<String> pythonCommand() throws IOException {
		List<String> command = switch (effectiveRuntimeBackend()) {
			case BUNDLED_CPYTHON -> bundledPython();
			case SYSTEM_PYTHON -> parseCommand(config.pythonCommand().isBlank() ? defaultSystemPython() : config.pythonCommand());
			case GRAALPY -> graalPython();
		};
		if (command.isEmpty()) {
			throw new IOException(pythonUnavailableMessage());
		}
		return command;
	}

	Map<String, String> pythonEnvironment() {
		Map<String, String> environment = new LinkedHashMap<>();
		RuntimeBackend effectiveBackend = effectiveRuntimeBackend();
		if (effectiveBackend == RuntimeBackend.SYSTEM_PYTHON) {
			environment.put("PYTHONPATH", pythonLibraries().toString());
		}
		environment.put("PYTHONUTF8", "1");
		environment.put("PYTHONUNBUFFERED", "1");
		environment.put("PRIMEBACKUP_BRIDGE_HOST", "127.0.0.1");
		environment.put("PRIMEBACKUP_BRIDGE_PORT", Integer.toString(config.bridgePort()));
		environment.put("PRIMEBACKUP_BRIDGE_TOKEN", config.bridgeToken());
		environment.put("PRIMEBACKUP_PB_CONFIG", bridgeConfigPath().toString());
		environment.put("PRIMEBACKUP_SOURCE_ROOT", config.serverDirectory().toString());
		environment.put("PRIMEBACKUP_DATA_ROOT", config.serverDirectory().resolve("pb_files").toString());
		environment.put("PRIMEBACKUP_PB_SOURCE", vendorRoot.resolve("PrimeBackup").toString());
		environment.put("PRIMEBACKUP_PORTABLE_MODE",
				effectiveBackend == RuntimeBackend.GRAALPY ? "1" : "0");
		return environment;
	}

	Map<String, Object> status() {
		Map<String, Object> output = new LinkedHashMap<>();
		RuntimeBackend effectiveBackend = effectiveRuntimeBackend();
		output.put("backend", config.runtimeBackend().name());
		output.put("configuredBackend", config.runtimeBackend().name());
		output.put("effectiveBackend", effectiveBackend.name());
		output.put("fallbackActive", effectiveBackend != config.runtimeBackend());
		output.put("hostPlatform", hostPlatform());
		output.put("workspace", workspace.toString());
		output.put("sharedRuntime", sharedRuntime.toString());
		output.put("vendor", vendorRoot.toString());
		output.put("mcdrDirectory", mcdrDirectory().toString());
		output.put("pythonLibraries", pythonLibraries().toString());
		output.put("embeddedVenv", embeddedVenvDirectory().toString());
		output.put("portableMode", effectiveBackend == RuntimeBackend.GRAALPY);
		if (effectiveBackend != config.runtimeBackend()) {
			output.put("fallbackReason",
					"当前平台 " + hostPlatform()
							+ " 没有匹配 JAR 的内置运行时，已回退到系统 Python；也可在设置中安装对应平台的运行时包。");
		}
		output.put("startupDiscovery", startupDiscovery());
		try {
			output.put("pythonCommand", String.join(" ", pythonCommand()));
		} catch (IOException e) {
			output.put("pythonCommand", null);
			output.put("error", e.getMessage());
		}
		return output;
	}

	Map<String, Object> startupDiscovery() {
		Path file = startupDiscoveryPath();
		if (!Files.isRegularFile(file)) {
			return Map.of();
		}
		try {
			Map<String, Object> parsed = new com.google.gson.Gson().fromJson(
					Files.readString(file, StandardCharsets.UTF_8),
					new com.google.gson.reflect.TypeToken<Map<String, Object>>() { }.getType()
			);
			return parsed == null ? Map.of() : parsed;
		} catch (Exception e) {
			Map<String, Object> error = new LinkedHashMap<>();
			error.put("error", "无法读取启动脚本发现结果：" + e.getMessage());
			return error;
		}
	}

	Map<String, Object> portStatus(
			int managerListeningPort,
			boolean bridgeOnline,
			boolean minecraftOnline
	) {
		int minecraftPort = minecraftServerPort();
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("managerPort", config.port());
		output.put("managerListeningPort", managerListeningPort);
		output.put("managerPortAvailable", config.port() == managerListeningPort
				|| PortRegistry.canBind(config.port(), config.host()));
		output.put("bridgePort", config.bridgePort());
		output.put("bridgePortAvailable", bridgeOnline
				|| PortRegistry.canBind(config.bridgePort(), "127.0.0.1"));
		output.put("minecraftPort", minecraftPort);
		output.put("minecraftPortAvailable", minecraftOnline
				|| PortRegistry.canBind(minecraftPort, "0.0.0.0"));
		output.put("minecraftOnline", minecraftOnline);
		output.put("managerConfigPath", config.path().toString());
		output.put("serverPropertiesPath", config.serverDirectory().resolve("server.properties").toString());
		return output;
	}

	int setMinecraftServerPort(int requested) throws IOException {
		if (requested < 1 || requested > 65535) {
			throw new IllegalArgumentException("Minecraft 端口必须在 1-65535 之间");
		}
		int current = minecraftServerPort();
		if (requested == current) {
			return current;
		}
		if (!PortRegistry.canBind(requested, "0.0.0.0")) {
			throw new IllegalStateException(
					"Minecraft 端口 " + requested + " 已被其他进程占用，请先关闭占用端口的程序或选择其他端口"
			);
		}
		Path properties = config.serverDirectory().resolve("server.properties");
		backupFile(properties);
		if (Files.isRegularFile(properties)) {
			List<String> lines = new ArrayList<>(Files.readAllLines(properties, StandardCharsets.UTF_8));
			boolean updated = false;
			for (int i = 0; i < lines.size(); i++) {
				if (lines.get(i).trim().startsWith("server-port=")) {
					lines.set(i, "server-port=" + requested);
					updated = true;
					break;
				}
			}
			if (!updated) {
				lines.add("server-port=" + requested);
			}
			Files.writeString(properties, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
		} else {
			Files.writeString(properties, "server-port=" + requested + "\n", StandardCharsets.UTF_8);
		}
		return requested;
	}

	void assertMinecraftPortAvailable() throws IOException {
		int port = minecraftServerPort();
		if (!PortRegistry.canBind(port, "0.0.0.0")) {
			throw new IOException(
					"Minecraft server port " + port + " is already in use. "
							+ "Open Settings while the server is offline and edit port " + port
							+ ", or edit " + config.serverDirectory().resolve("server.properties")
							+ " property 'server-port'. No files were modified automatically."
			);
		}
	}

	void assertBridgePortAvailable() throws IOException {
		int port = config.bridgePort();
		if (!PortRegistry.canBind(port, "127.0.0.1")) {
			throw new IOException(
					"MCDR Bridge port " + port + " is already in use. "
							+ "Edit " + config.path() + " property 'bridgePort' while the server is offline, "
							+ "or stop the conflicting process. Configured ports were not changed automatically."
			);
		}
	}

	void installRuntimePack(Path archive, RuntimeBackend backend) throws IOException {
		if (!Files.isRegularFile(archive)) {
			throw new IOException("Runtime pack does not exist: " + archive);
		}
		Path runtimeRoot = sharedRuntime.resolve("runtime");
		Path target = switch (backend) {
			case BUNDLED_CPYTHON -> runtimeRoot.resolve("manual");
			case GRAALPY -> runtimeRoot.resolve("graalpy");
			case SYSTEM_PYTHON -> throw new IOException("System Python does not use a runtime pack");
		};
		Path staging = runtimeRoot.resolve(".install-" + System.currentTimeMillis());
		Files.createDirectories(staging);
		try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive), StandardCharsets.UTF_8)) {
			ZipEntry entry;
			while ((entry = zip.getNextEntry()) != null) {
				String entryName = normalizedZipEntryName(entry);
				Path destination = staging.resolve(entryName).normalize();
				if (!destination.startsWith(staging)) {
					throw new IOException("Unsafe runtime pack entry: " + entry.getName());
				}
				if (isZipDirectory(entry)) {
					Files.createDirectories(destination);
				} else {
					Files.createDirectories(destination.getParent());
					Files.copy(zip, destination, StandardCopyOption.REPLACE_EXISTING);
				}
			}
		}
		if (!Files.isRegularFile(staging.resolve("primebackup-runtime.json"))) {
			deleteTree(staging);
			throw new IOException("Runtime pack is missing primebackup-runtime.json");
		}
		try {
			com.google.gson.JsonObject manifest = com.google.gson.JsonParser.parseString(
					Files.readString(staging.resolve("primebackup-runtime.json"), StandardCharsets.UTF_8)
			).getAsJsonObject();
			String platform = manifest.has("platform")
					? manifest.get("platform").getAsString()
					: "";
			if (!hostPlatform().equals(platform)) {
				throw new IOException(
						"Runtime pack platform '" + platform
								+ "' does not match current host '" + hostPlatform()
								+ "'. Download or build the runtime pack for this operating system."
				);
			}
			String entrypoint = manifest.get("entrypoint").getAsString();
			Path executable = staging.resolve(entrypoint).normalize();
			if (!executable.startsWith(staging) || !Files.isRegularFile(executable)) {
				throw new IOException("Runtime pack entrypoint is invalid: " + entrypoint);
			}
			markRuntimeExecutable(executable);
		} catch (RuntimeException e) {
			deleteTree(staging);
			throw new IOException("Runtime pack manifest is invalid", e);
		} catch (IOException e) {
			deleteTree(staging);
			throw e;
		}
		Files.createDirectories(runtimeRoot);
		if (Files.exists(target)) {
			deleteTree(target);
		}
		Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
	}

	private Path embeddedRuntimeRoot() {
		return sharedRuntime.resolve("runtime").resolve("embedded");
	}

	private Path embeddedVenvDirectory() {
		return embeddedRuntimeRoot().resolve("venv");
	}

	private void installEmbeddedRuntime() throws IOException {
		Path target = embeddedRuntimeRoot();
		Path marker = target.resolve(".primebackup-venv");
		String markerValue = "venv-" + ManagerMain.VERSION;
		String incompatibleMarker = "incompatible:" + markerValue + ":" + hostPlatform();
		if (Files.isRegularFile(marker)) {
			String existingMarker = Files.readString(marker, StandardCharsets.UTF_8).trim();
			if (markerValue.equals(existingMarker)
					&& Files.isRegularFile(embeddedPythonExecutable())) {
				return;
			}
			if (incompatibleMarker.equals(existingMarker)) {
				return;
			}
		}
		String embeddedPlatform = embeddedRuntimePlatform();
		if (embeddedPlatform != null && !hostPlatform().equals(embeddedPlatform)) {
			Files.createDirectories(target);
			Files.writeString(marker, incompatibleMarker + "\n", StandardCharsets.UTF_8);
			return;
		}
		Path runtimeRoot = sharedRuntime.resolve("runtime");
		Path staging = runtimeRoot.resolve(".embedded-" + System.currentTimeMillis());
		Files.createDirectories(staging);
		try (InputStream resource = RuntimeManager.class.getResourceAsStream(EMBEDDED_RUNTIME_RESOURCE)) {
			if (resource == null) {
				throw new IOException("Embedded venv runtime archive is missing: " + EMBEDDED_RUNTIME_RESOURCE);
			}
			try (ZipInputStream zip = new ZipInputStream(resource, StandardCharsets.UTF_8)) {
				ZipEntry entry;
				while ((entry = zip.getNextEntry()) != null) {
					String entryName = normalizedZipEntryName(entry);
					Path destination = staging.resolve(entryName).normalize();
					if (!destination.startsWith(staging)) {
						throw new IOException("Unsafe embedded runtime entry: " + entry.getName());
					}
					if (isZipDirectory(entry)) {
						Files.createDirectories(destination);
					} else {
						Files.createDirectories(destination.getParent());
						Files.copy(zip, destination, StandardCopyOption.REPLACE_EXISTING);
					}
				}
			}
			Path manifest = staging.resolve("primebackup-runtime.json");
			if (!Files.isRegularFile(manifest)) {
				throw new IOException("Embedded runtime manifest is missing");
			}
			if (Files.exists(target)) {
				deleteTree(target);
			}
			Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
			if (!Files.isRegularFile(embeddedPythonExecutable())) {
				throw new IOException("Embedded venv Python executable is missing");
			}
			markRuntimeExecutable(embeddedPythonExecutable());
			Files.writeString(marker, markerValue + "\n", StandardCharsets.UTF_8);
		} finally {
			if (Files.exists(staging)) {
				deleteTree(staging);
			}
		}
	}

	private Path embeddedPythonExecutable() {
		Path installed = installedRuntimeEntrypoint(embeddedRuntimeRoot());
		if (installed != null) {
			return installed;
		}
		if (isWindows()) {
			return embeddedVenvDirectory().resolve("Scripts").resolve("python.exe");
		}
		return embeddedVenvDirectory().resolve("bin").resolve("python3");
	}

	private static String embeddedRuntimePlatform() throws IOException {
		try (InputStream resource = RuntimeManager.class.getResourceAsStream(EMBEDDED_RUNTIME_RESOURCE)) {
			if (resource == null) {
				throw new IOException("Embedded venv runtime archive is missing: " + EMBEDDED_RUNTIME_RESOURCE);
			}
			try (ZipInputStream zip = new ZipInputStream(resource, StandardCharsets.UTF_8)) {
				ZipEntry entry;
				while ((entry = zip.getNextEntry()) != null) {
					if (!"primebackup-runtime.json".equals(normalizedZipEntryName(entry))) {
						continue;
					}
					com.google.gson.JsonObject manifest = com.google.gson.JsonParser.parseString(
							new String(zip.readAllBytes(), StandardCharsets.UTF_8)
					).getAsJsonObject();
					return manifest.has("platform") ? manifest.get("platform").getAsString() : "";
				}
			}
		} catch (RuntimeException e) {
			throw new IOException("Embedded runtime manifest is invalid", e);
		}
		return null;
	}

	private static String normalizedZipEntryName(ZipEntry entry) {
		return entry.getName().replace('\\', '/');
	}

	private static boolean isZipDirectory(ZipEntry entry) {
		return entry.isDirectory() || entry.getName().endsWith("\\");
	}

	private void extractVendor() throws IOException {
		Path marker = vendorRoot.resolve(".primebackup-vendor");
		String markerValue = "vendor-" + ManagerMain.VERSION + "-" + vendorArchiveRevision();
		if (Files.isRegularFile(marker)
				&& markerValue.equals(Files.readString(marker, StandardCharsets.UTF_8).trim())) {
			return;
		}
		Files.createDirectories(vendorRoot);
		try (InputStream resource = RuntimeManager.class.getResourceAsStream(VENDOR_ZIP_RESOURCE)) {
			if (resource == null) {
				throw new IOException("Missing embedded vendor archive: " + VENDOR_ZIP_RESOURCE);
			}
			try (ZipInputStream zip = new ZipInputStream(resource, StandardCharsets.UTF_8)) {
				ZipEntry entry;
				while ((entry = zip.getNextEntry()) != null) {
					Path destination = sharedRuntime.resolve(entry.getName()).normalize();
					if (!destination.startsWith(sharedRuntime)) {
						throw new IOException("Unsafe vendor entry: " + entry.getName());
					}
					if (entry.isDirectory()) {
						Files.createDirectories(destination);
					} else {
						Files.createDirectories(destination.getParent());
						Files.copy(zip, destination, StandardCopyOption.REPLACE_EXISTING);
					}
				}
			}
		}
		Files.writeString(marker, markerValue + "\n", StandardCharsets.UTF_8);
	}

	private static String vendorArchiveRevision() throws IOException {
		try (InputStream resource = RuntimeManager.class.getResourceAsStream(VENDOR_ZIP_RESOURCE)) {
			if (resource == null) {
				throw new IOException("Missing embedded vendor archive: " + VENDOR_ZIP_RESOURCE);
			}
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] buffer = new byte[16384];
			int read;
			while ((read = resource.read(buffer)) >= 0) {
				if (read > 0) {
					digest.update(buffer, 0, read);
				}
			}
			return HexFormat.of().formatHex(digest.digest()).substring(0, 16);
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IOException("SHA-256 is unavailable", e);
		}
	}

	private void writeMcdrConfig() throws IOException {
		Path target = mcdrDirectory().resolve("config.yml");
		if (Files.isRegularFile(target)) {
			Map<String, Object> existingDiscovery = startupDiscovery();
			Object discoveredDirectory = existingDiscovery.get("serverDirectory");
			if (discoveredDirectory == null
					|| !config.serverDirectory().toAbsolutePath().normalize().toString()
					.equals(String.valueOf(discoveredDirectory))) {
				StartupScriptDiscovery.Result result =
						StartupScriptDiscovery.discover(config.serverDirectory());
				writeStartupDiscovery(
						result,
						false,
						"检测到已有 MCDR 配置，已保留现有启动命令，未自动替换"
				);
			}
			return;
		}
		if (config.serverJar() == null || !Files.isRegularFile(config.serverJar())) {
			throw new IOException("Fabric server launcher JAR is not configured");
		}
		List<String> command = new ArrayList<>(defaultStartCommand());
		StartupScriptDiscovery.Result discovery =
				StartupScriptDiscovery.discover(config.serverDirectory());
		boolean used = false;
		String reason;
		if (discovery.usable()) {
			command = new ArrayList<>(discovery.command());
			used = true;
			reason = "首次初始化已自动采用原启动脚本提取出的 Java 启动参数";
		} else if (discovery.scriptPath() != null) {
			reason = "检测到原启动脚本，但无法可靠解析或置信度不足，已使用默认启动参数";
		} else {
			reason = "服务器目录未发现可识别的原启动脚本，已使用默认启动参数";
		}
		writeStartupDiscovery(discovery, used, reason);
		Files.createDirectories(mcdrDirectory());
		StringBuilder yaml = new StringBuilder();
		yaml.append("language: zh_cn\n");
		yaml.append("working_directory: ").append(yamlQuote(config.serverDirectory().toString())).append('\n');
		yaml.append("start_command:\n");
		for (String part : command) {
			yaml.append("  - ").append(yamlQuote(part)).append('\n');
		}
		yaml.append("handler: vanilla_handler\n");
		yaml.append("encoding: utf8\n");
		yaml.append("decoding: utf8\n");
		yaml.append("environment: null\n");
		yaml.append("environment_inherit: true\n");
		yaml.append("rcon:\n");
		yaml.append("  enable: false\n");
		yaml.append("  address: 127.0.0.1\n");
		yaml.append("  port: 25575\n");
		yaml.append("  password: primebackup\n");
		yaml.append("plugin_directories:\n");
		yaml.append("  - plugins\n");
		yaml.append("catalogue_meta_cache_ttl: 1200\n");
		yaml.append("catalogue_meta_fetch_timeout: 15\n");
		yaml.append("catalogue_meta_url: null\n");
		yaml.append("plugin_download_url: null\n");
		yaml.append("plugin_download_timeout: 15\n");
		yaml.append("plugin_pip_install_extra_args: null\n");
		yaml.append("check_update: false\n");
		yaml.append("advanced_console: false\n");
		yaml.append("http_proxy: null\n");
		yaml.append("https_proxy: null\n");
		yaml.append("telemetry: false\n");
		yaml.append("disable_console_thread: false\n");
		yaml.append("disable_console_color: true\n");
		yaml.append("custom_handlers: null\n");
		yaml.append("custom_info_reactors: null\n");
		yaml.append("watchdog_threshold: 10\n");
		yaml.append("handler_detection: false\n");
		yaml.append("debug:\n");
		for (String name : List.of(
				"all", "mcdr", "process", "handler", "reactor", "plugin",
				"permission", "command", "task_executor", "telemetry"
		)) {
			yaml.append("  ").append(name).append(": false\n");
		}
		yaml.append("write_server_output_to_log_file: false\n");
		Files.writeString(target, yaml, StandardCharsets.UTF_8);
	}

	synchronized Map<String, Object> minecraftConfigSnapshot() throws IOException {
		Path propertiesPath = config.serverDirectory().resolve("server.properties");
		Map<String, String> raw = readServerProperties(propertiesPath);
		String levelName = propertyLevelName(raw.get("level-name"));
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("motd", raw.getOrDefault("motd", "A Minecraft Server"));
		values.put("difficulty", propertyChoice(
				raw.get("difficulty"),
				List.of("peaceful", "easy", "normal", "hard"),
				"easy"
		));
		values.put("gamemode", propertyChoice(
				raw.get("gamemode"),
				List.of("survival", "creative", "adventure", "spectator"),
				"survival"
		));
		values.put("max-players", propertyIntegerInRange(raw, "max-players", 20, 1, 10000));
		values.put("view-distance", propertyIntegerInRange(raw, "view-distance", 10, 3, 32));
		values.put("simulation-distance", propertyIntegerInRange(raw, "simulation-distance", 10, 3, 32));
		values.put("spawn-protection", propertyIntegerInRange(raw, "spawn-protection", 16, 0, 1000));
		values.put("server-port", propertyIntegerInRange(raw, "server-port", 25565, 1, 65535));
		values.put("server-ip", raw.getOrDefault("server-ip", ""));
		values.put("level-name", levelName);
		values.put("level-seed", raw.getOrDefault("level-seed", ""));
		values.put("pause-when-empty-seconds",
				propertyIntegerInRange(raw, "pause-when-empty-seconds", 60, 0, 86400));
		values.put("online-mode", propertyBoolean(raw, "online-mode", true));
		values.put("white-list", propertyBoolean(raw, "white-list", false));
		values.put("pvp", propertyBoolean(raw, "pvp", true));
		values.put("allow-flight", propertyBoolean(raw, "allow-flight", false));
		values.put("hardcore", propertyBoolean(raw, "hardcore", false));
		values.put("enforce-whitelist", propertyBoolean(raw, "enforce-whitelist", false));
		List<String> lockedFields = new ArrayList<>();
		Map<String, String> lockedReasons = new LinkedHashMap<>();
		lockedFields.add("level-seed");
		lockedReasons.put("level-seed", "世界种子在已有世界创建后不能通过 server.properties 安全修改");
		Path worldDirectory = config.serverDirectory().resolve(levelName);
		if (Files.exists(worldDirectory)) {
			lockedFields.add("level-name");
			lockedReasons.put("level-name", "当前世界目录已存在，切换目录可能创建新世界；请在确认后手动调整");
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("propertiesPath", propertiesPath.toString());
		output.put("mcdrConfigPath", mcdrDirectory().resolve("config.yml").toString());
		output.put("exists", Files.isRegularFile(propertiesPath));
		output.put("values", values);
		output.put("lockedFields", lockedFields);
		output.put("lockedReasons", lockedReasons);
		return output;
	}

	synchronized Map<String, Object> updateMinecraftConfig(Map<String, Object> body) throws IOException {
		Map<String, Object> before = minecraftConfigSnapshot();
		@SuppressWarnings("unchecked")
		Map<String, Object> currentValues = (Map<String, Object>) before.get("values");
		@SuppressWarnings("unchecked")
		Map<String, String> lockedReasons = (Map<String, String>) before.get("lockedReasons");
		for (String lockedField : lockedReasons.keySet()) {
			if (!body.containsKey(lockedField)) {
				continue;
			}
			String requested = stringValue(body.get(lockedField));
			String current = stringValue(currentValues.get(lockedField));
			if (!requested.equals(current)) {
				throw new IllegalArgumentException(
						"该配置不可在网页中修改：" + lockedReasons.get(lockedField)
				);
			}
		}
		Map<String, String> updates = validateMinecraftConfigChanges(body);
		if (updates.isEmpty()) {
			Map<String, Object> unchanged = minecraftConfigSnapshot();
			unchanged.put("updated", List.of());
			return unchanged;
		}
		Path propertiesPath = config.serverDirectory().resolve("server.properties");
		backupFile(propertiesPath);
		List<String> lines = Files.isRegularFile(propertiesPath)
				? new ArrayList<>(Files.readAllLines(propertiesPath, StandardCharsets.UTF_8))
				: new ArrayList<>();
		Set<String> applied = new HashSet<>();
		for (int i = 0; i < lines.size(); i++) {
			String line = lines.get(i);
			String trimmed = line.trim();
			if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
				continue;
			}
			int separator = line.indexOf('=');
			if (separator < 1) {
				separator = line.indexOf(':');
			}
			if (separator < 1) {
				continue;
			}
			String key = line.substring(0, separator).trim();
			if (updates.containsKey(key)) {
				lines.set(i, key + "=" + escapePropertyValue(updates.get(key)));
				applied.add(key);
			}
		}
		for (Map.Entry<String, String> entry : updates.entrySet()) {
			if (!applied.contains(entry.getKey())) {
				lines.add(entry.getKey() + "=" + escapePropertyValue(entry.getValue()));
			}
		}
		writeUtf8Atomic(propertiesPath, String.join("\n", lines) + "\n");
		Map<String, Object> snapshot = minecraftConfigSnapshot();
		snapshot.put("updated", new ArrayList<>(updates.keySet()));
		return snapshot;
	}

	synchronized Map<String, Object> minecraftStartupSnapshot() throws IOException {
		List<String> command = readMcdrStartCommand();
		StartupExtras extras = readStartupExtras();
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("configPath", mcdrDirectory().resolve("config.yml").toString());
		output.put("command", command);
		output.put("commandDisplay", formatArgumentList(command));
		output.put("memoryMb", readMemoryLimitMb(command));
		output.put("extraJvmArgs", formatArgumentList(extras.jvmArgs()));
		output.put("extraServerArgs", formatArgumentList(extras.serverArgs()));
		output.put("startupDiscovery", startupDiscovery());
		return output;
	}

	synchronized boolean updateMinecraftMemoryLimit(int memoryMb) throws IOException {
		Path configFile = mcdrDirectory().resolve("config.yml");
		if (!Files.isRegularFile(configFile)) {
			return false;
		}
		List<String> current = readMcdrStartCommand();
		List<String> updated = replaceMemoryArgs(current, memoryMb);
		if (updated.equals(current)) {
			return false;
		}
		writeMcdrStartCommand(updated);
		return true;
	}

	synchronized Map<String, Object> updateMinecraftStartup(Map<String, Object> body) throws IOException {
		List<String> newJvmArgs = validateStartupTokens(
				"附加 JVM 参数",
				parseStartupArguments(stringValue(body.get("extraJvmArgs"))),
				true
		);
		List<String> newServerArgs = validateStartupTokens(
				"附加服务端参数",
				parseStartupArguments(stringValue(body.get("extraServerArgs"))),
				false
		);
		List<String> command = new ArrayList<>(readMcdrStartCommand());
		StartupExtras previous = readStartupExtras();
		removeSequence(command, previous.jvmArgs());
		removeSequence(command, previous.serverArgs());
		int jarIndex = command.indexOf("-jar");
		if (jarIndex < 0 || jarIndex + 1 >= command.size()) {
			throw new IOException("当前 MCDR start_command 缺少 '-jar <服务器 JAR>'，无法安全追加参数");
		}
		int serverInsertIndex = jarIndex + 2;
		if (!command.isEmpty() && command.get(command.size() - 1).equalsIgnoreCase("nogui")) {
			serverInsertIndex = command.size() - 1;
		}
		command.addAll(jarIndex, newJvmArgs);
		serverInsertIndex += newJvmArgs.size();
		command.addAll(serverInsertIndex, newServerArgs);
		writeMcdrStartCommand(command);
		writeStartupExtras(new StartupExtras(newJvmArgs, newServerArgs));
		Map<String, Object> snapshot = minecraftStartupSnapshot();
		snapshot.put("updated", true);
		return snapshot;
	}

	private Map<String, String> validateMinecraftConfigChanges(Map<String, Object> body) {
		Set<String> allowed = Set.of(
				"motd", "difficulty", "gamemode", "max-players", "view-distance",
				"simulation-distance", "spawn-protection", "server-port", "server-ip",
				"level-name", "level-seed", "pause-when-empty-seconds", "online-mode",
				"white-list", "pvp", "allow-flight", "hardcore", "enforce-whitelist"
		);
		Map<String, String> updates = new LinkedHashMap<>();
		for (Map.Entry<String, Object> entry : body.entrySet()) {
			String key = entry.getKey();
			if (!allowed.contains(key)) {
				throw new IllegalArgumentException("未知的 Minecraft 配置项: " + key);
			}
			Object value = entry.getValue();
			switch (key) {
				case "motd" -> {
					String text = strictPropertyText(value, "MOTD", 256, true);
					updates.put(key, text);
				}
				case "level-seed" -> updates.put(key, strictPropertyText(value, "世界种子", 256, true));
				case "server-ip" -> {
					String text = strictPropertyText(value, "服务端监听地址", 255, true).trim();
					if (!text.isEmpty() && !text.matches("[A-Za-z0-9._:%-]+")) {
						throw new IllegalArgumentException("服务端监听地址格式无效");
					}
					updates.put(key, text);
				}
				case "level-name" -> {
					String text = strictPropertyText(value, "世界目录名", 128, false);
					if (text.equals(".") || text.equals("..")
							|| text.contains("/") || text.contains("\\") || text.contains("..")) {
						throw new IllegalArgumentException("世界目录名不能包含路径分隔符或 ..");
					}
					updates.put(key, text);
				}
				case "difficulty" -> {
					String text = strictPropertyText(value, "难度", 16, false).toLowerCase(Locale.ROOT);
					if (!List.of("peaceful", "easy", "normal", "hard").contains(text)) {
						throw new IllegalArgumentException("难度只能是 peaceful、easy、normal 或 hard");
					}
					updates.put(key, text);
				}
				case "gamemode" -> {
					String text = strictPropertyText(value, "默认游戏模式", 16, false).toLowerCase(Locale.ROOT);
					if (!List.of("survival", "creative", "adventure", "spectator").contains(text)) {
						throw new IllegalArgumentException("游戏模式只能是 survival、creative、adventure 或 spectator");
					}
					updates.put(key, text);
				}
				case "max-players" -> updates.put(key, Integer.toString(
						strictPropertyInteger(value, "最大玩家数", 1, 10000)));
				case "view-distance", "simulation-distance" -> updates.put(key, Integer.toString(
						strictPropertyInteger(value, "视距", 3, 32)));
				case "spawn-protection" -> updates.put(key, Integer.toString(
						strictPropertyInteger(value, "出生点保护半径", 0, 1000)));
				case "server-port" -> updates.put(key, Integer.toString(
						strictPropertyInteger(value, "Minecraft 服务端端口", 1, 65535)));
				case "pause-when-empty-seconds" -> updates.put(key, Integer.toString(
						strictPropertyInteger(value, "空服暂停时间", 0, 86400)));
				default -> updates.put(key, Boolean.toString(strictPropertyBoolean(value, key)));
			}
		}
		return updates;
	}

	private static boolean strictPropertyBoolean(Object value, String key) {
		if (value instanceof Boolean bool) {
			return bool;
		}
		String text = String.valueOf(value == null ? "" : value).trim().toLowerCase(Locale.ROOT);
		if (text.equals("true") || text.equals("on") || text.equals("1")) {
			return true;
		}
		if (text.equals("false") || text.equals("off") || text.equals("0")) {
			return false;
		}
		throw new IllegalArgumentException("配置项 " + key + " 必须是 true 或 false");
	}

	private static int strictPropertyInteger(Object value, String label, int minimum, int maximum) {
		int parsed;
		try {
			parsed = value instanceof Number number
					? number.intValue()
					: Integer.parseInt(String.valueOf(value).trim());
		} catch (RuntimeException e) {
			throw new IllegalArgumentException(label + "必须是整数");
		}
		if (parsed < minimum || parsed > maximum) {
			throw new IllegalArgumentException(label + "必须在 " + minimum + "-" + maximum + " 之间");
		}
		return parsed;
	}

	private static String strictPropertyText(Object value, String label, int maxLength, boolean allowEmpty) {
		String text = String.valueOf(value == null ? "" : value);
		if (text.indexOf('\0') >= 0 || text.indexOf('\r') >= 0 || text.indexOf('\n') >= 0) {
			throw new IllegalArgumentException(label + "不能包含控制字符或换行");
		}
		if (text.length() > maxLength) {
			throw new IllegalArgumentException(label + "长度不能超过 " + maxLength);
		}
		if (!allowEmpty && text.isBlank()) {
			throw new IllegalArgumentException(label + "不能为空");
		}
		return text;
	}

	private static Map<String, String> readServerProperties(Path file) throws IOException {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("motd", "A Minecraft Server");
		values.put("difficulty", "easy");
		values.put("gamemode", "survival");
		values.put("max-players", "20");
		values.put("view-distance", "10");
		values.put("simulation-distance", "10");
		values.put("spawn-protection", "16");
		values.put("server-port", "25565");
		values.put("server-ip", "");
		values.put("level-name", "world");
		values.put("level-seed", "");
		values.put("pause-when-empty-seconds", "60");
		values.put("online-mode", "true");
		values.put("white-list", "false");
		values.put("pvp", "true");
		values.put("allow-flight", "false");
		values.put("hardcore", "false");
		values.put("enforce-whitelist", "false");
		if (!Files.isRegularFile(file)) {
			return values;
		}
		for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
			String trimmed = line.trim();
			if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
				continue;
			}
			int separator = line.indexOf('=');
			if (separator < 1) {
				separator = line.indexOf(':');
			}
			if (separator < 1) {
				continue;
			}
			String key = line.substring(0, separator).trim();
			if (!values.containsKey(key)) {
				continue;
			}
			String raw = line.substring(separator + 1).stripLeading();
			values.put(key, unescapePropertyValue(raw));
		}
		return values;
	}

	private static int propertyIntegerInRange(
			Map<String, String> values,
			String key,
			int fallback,
			int minimum,
			int maximum
	) {
		try {
			int parsed = Integer.parseInt(values.getOrDefault(key, Integer.toString(fallback)).trim());
			return parsed >= minimum && parsed <= maximum ? parsed : fallback;
		} catch (RuntimeException e) {
			return fallback;
		}
	}

	private static String propertyChoice(String value, List<String> allowed, String fallback) {
		String normalized = String.valueOf(value == null ? "" : value).trim().toLowerCase(Locale.ROOT);
		return allowed.contains(normalized) ? normalized : fallback;
	}

	private static String propertyLevelName(String value) {
		String text = String.valueOf(value == null ? "" : value).trim();
		if (text.isEmpty()
				|| text.equals(".")
				|| text.equals("..")
				|| text.contains("/")
				|| text.contains("\\")
				|| text.contains("..")) {
			return "world";
		}
		return text.length() > 128 ? "world" : text;
	}

	private static boolean propertyBoolean(Map<String, String> values, String key, boolean fallback) {
		String value = values.get(key);
		if (value == null) {
			return fallback;
		}
		return switch (value.trim().toLowerCase(Locale.ROOT)) {
			case "true", "on", "1" -> true;
			case "false", "off", "0" -> false;
			default -> fallback;
		};
	}

	private static String escapePropertyValue(String value) {
		StringBuilder output = new StringBuilder();
		for (int i = 0; i < value.length(); i++) {
			char character = value.charAt(i);
			switch (character) {
				case '\\' -> output.append("\\\\");
				case '\t' -> output.append("\\t");
				case '\f' -> output.append("\\f");
				case '\r' -> output.append("\\r");
				case '\n' -> output.append("\\n");
				case ' ' -> {
					if (i == 0 || i == value.length() - 1) {
						output.append("\\ ");
					} else {
						output.append(' ');
					}
				}
				default -> {
					if (character < 0x20 || character > 0x7e) {
						output.append(String.format("\\u%04x", (int) character));
					} else {
						output.append(character);
					}
				}
			}
		}
		return output.toString();
	}

	private static String unescapePropertyValue(String value) {
		StringBuilder output = new StringBuilder();
		for (int i = 0; i < value.length(); i++) {
			char character = value.charAt(i);
			if (character != '\\' || i + 1 >= value.length()) {
				output.append(character);
				continue;
			}
			char next = value.charAt(++i);
			switch (next) {
				case 't' -> output.append('\t');
				case 'n' -> output.append('\n');
				case 'r' -> output.append('\r');
				case 'f' -> output.append('\f');
				case 'u' -> {
					if (i + 4 < value.length()) {
						try {
							output.append((char) Integer.parseInt(value.substring(i + 1, i + 5), 16));
							i += 4;
						} catch (NumberFormatException e) {
							output.append("\\u");
						}
					} else {
						output.append("\\u");
					}
				}
				default -> output.append(next);
			}
		}
		return output.toString();
	}

	private List<String> readMcdrStartCommand() throws IOException {
		Path file = mcdrDirectory().resolve("config.yml");
		if (!Files.isRegularFile(file)) {
			return config.serverJar() == null ? List.of() : defaultStartCommand();
		}
		List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
		List<String> command = new ArrayList<>();
		boolean found = false;
		for (int i = 0; i < lines.size(); i++) {
			String trim = lines.get(i).trim();
			if (!trim.equals("start_command:") && !trim.startsWith("start_command:")) {
				continue;
			}
			if (!trim.equals("start_command:")) {
				String inline = trim.substring("start_command:".length()).trim();
				if (!inline.isEmpty() && !inline.equals("[]")) {
					throw new IOException("暂不支持内联 YAML start_command，请使用列表格式");
				}
			}
			found = true;
			for (int j = i + 1; j < lines.size(); j++) {
				String item = lines.get(j).trim();
				if (item.isEmpty()) {
					continue;
				}
				if (!item.startsWith("-")) {
					break;
				}
				command.add(parseYamlScalar(item.substring(1).trim()));
			}
			break;
		}
		return found ? command : List.of();
	}

	private void writeMcdrStartCommand(List<String> command) throws IOException {
		Path file = mcdrDirectory().resolve("config.yml");
		backupFile(file);
		List<String> lines = Files.isRegularFile(file)
				? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8))
				: new ArrayList<>();
		List<String> block = new ArrayList<>();
		block.add("start_command:");
		for (String part : command) {
			block.add("  - " + yamlQuote(part));
		}
		int start = -1;
		for (int i = 0; i < lines.size(); i++) {
			String trim = lines.get(i).trim();
			if (trim.equals("start_command:") || trim.startsWith("start_command:")) {
				start = i;
				break;
			}
		}
		if (start < 0) {
			lines.addAll(block);
		} else {
			int end = start + 1;
			while (end < lines.size()) {
				String trim = lines.get(end).trim();
				if (trim.startsWith("-")) {
					end++;
					continue;
				}
				if (trim.isEmpty()) {
					int next = end + 1;
					while (next < lines.size() && lines.get(next).trim().isEmpty()) {
						next++;
					}
					if (next < lines.size() && lines.get(next).trim().startsWith("-")) {
						end++;
						continue;
					}
				}
				break;
			}
			lines.subList(start, end).clear();
			lines.addAll(start, block);
		}
		writeUtf8Atomic(file, String.join("\n", lines) + "\n");
	}

	private StartupExtras readStartupExtras() {
		Path file = workspace.resolve("minecraft-startup.json");
		if (!Files.isRegularFile(file)) {
			return new StartupExtras(List.of(), List.of());
		}
		try {
			com.google.gson.JsonObject root = com.google.gson.JsonParser.parseString(
					Files.readString(file, StandardCharsets.UTF_8)
			).getAsJsonObject();
			return new StartupExtras(
					jsonStringList(root, "jvmArgs"),
					jsonStringList(root, "serverArgs")
			);
		} catch (Exception e) {
			return new StartupExtras(List.of(), List.of());
		}
	}

	private static List<String> jsonStringList(com.google.gson.JsonObject root, String key) {
		if (!root.has(key) || !root.get(key).isJsonArray()) {
			return List.of();
		}
		List<String> result = new ArrayList<>();
		for (com.google.gson.JsonElement element : root.getAsJsonArray(key)) {
			if (element != null && element.isJsonPrimitive()) {
				result.add(element.getAsString());
			}
		}
		return result;
	}

	private void writeStartupExtras(StartupExtras extras) throws IOException {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("jvmArgs", extras.jvmArgs());
		output.put("serverArgs", extras.serverArgs());
		output.put("updatedAt", java.time.Instant.now().toString());
		String json = new com.google.gson.GsonBuilder()
				.setPrettyPrinting()
				.create()
				.toJson(output) + "\n";
		writeUtf8Atomic(workspace.resolve("minecraft-startup.json"), json);
	}

	private static List<String> parseStartupArguments(String value) {
		if (value == null || value.isBlank()) {
			return List.of();
		}
		List<String> tokens = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		char quote = 0;
		boolean tokenStarted = false;
		for (int i = 0; i < value.length(); i++) {
			char character = value.charAt(i);
			if (quote != 0) {
				if (character == quote) {
					quote = 0;
				} else if (character == '\\' && quote == '"' && i + 1 < value.length()
						&& (value.charAt(i + 1) == '"' || value.charAt(i + 1) == '\\')) {
					current.append(value.charAt(++i));
				} else {
					current.append(character);
				}
				continue;
			}
			if (character == '"' || character == '\'') {
				quote = character;
				tokenStarted = true;
			} else if (Character.isWhitespace(character)) {
				if (tokenStarted) {
					tokens.add(current.toString());
					current.setLength(0);
					tokenStarted = false;
				}
			} else {
				current.append(character);
				tokenStarted = true;
			}
		}
		if (quote != 0) {
			throw new IllegalArgumentException("启动参数中的引号未闭合");
		}
		if (tokenStarted) {
			tokens.add(current.toString());
		}
		return tokens;
	}

	private static List<String> validateStartupTokens(String label, List<String> tokens, boolean jvm) {
		if (tokens.size() > 64) {
			throw new IllegalArgumentException(label + "最多允许 64 个参数");
		}
		int totalLength = 0;
		for (String token : tokens) {
			if (token.indexOf('\0') >= 0 || token.indexOf('\r') >= 0 || token.indexOf('\n') >= 0) {
				throw new IllegalArgumentException(label + "不能包含控制字符或换行");
			}
			totalLength += token.length() + 1;
			if (totalLength > 4096) {
				throw new IllegalArgumentException(label + "总长度不能超过 4096");
			}
		}
		if (jvm) {
			for (String token : tokens) {
				String lower = token.toLowerCase(Locale.ROOT);
				if (lower.equals("-jar") || lower.equals("-cp") || lower.equals("-classpath")
						|| lower.equals("--class-path") || lower.equals("-m") || lower.equals("--module")) {
					throw new IllegalArgumentException("附加 JVM 参数不能覆盖 -jar 或类路径参数");
				}
				if (lower.startsWith("-xms") || lower.startsWith("-xmx")) {
					throw new IllegalArgumentException("请在基础运行设置中调整 Java 内存，不要重复填写 -Xms/-Xmx");
				}
			}
		}
		return List.copyOf(tokens);
	}

	static List<String> replaceMemoryArgs(List<String> command, int memoryMb) throws IOException {
		if (memoryMb < 512 || memoryMb > 65536) {
			throw new IllegalArgumentException("Java 内存上限必须在 512-65536 MiB 之间");
		}
		int jarIndex = command.indexOf("-jar");
		if (jarIndex < 0 || jarIndex + 1 >= command.size()) {
			throw new IOException("当前 MCDR start_command 缺少 '-jar <服务器 JAR>'，无法安全调整内存参数");
		}
		List<String> result = new ArrayList<>();
		for (String token : command) {
			String lower = token.toLowerCase(Locale.ROOT);
			if (lower.startsWith("-xms") || lower.startsWith("-xmx")) {
				continue;
			}
			result.add(token);
		}
		int updatedJarIndex = result.indexOf("-jar");
		result.add(updatedJarIndex, "-Xmx" + memoryMb + "M");
		result.add(updatedJarIndex, "-Xms" + Math.min(1024, memoryMb) + "M");
		return result;
	}

	static Integer readMemoryLimitMb(List<String> command) {
		for (String token : command) {
			String lower = token.toLowerCase(Locale.ROOT);
			if (!lower.startsWith("-xmx")) {
				continue;
			}
			String value = token.substring(4).trim();
			if (value.toLowerCase(Locale.ROOT).endsWith("m")) {
				value = value.substring(0, value.length() - 1);
			}
			try {
				return Integer.parseInt(value);
			} catch (NumberFormatException ignored) {
				return null;
			}
		}
		return null;
	}

	private static boolean removeSequence(List<String> values, List<String> sequence) {
		if (sequence.isEmpty() || values.size() < sequence.size()) {
			return false;
		}
		for (int i = 0; i <= values.size() - sequence.size(); i++) {
			if (values.subList(i, i + sequence.size()).equals(sequence)) {
				values.subList(i, i + sequence.size()).clear();
				return true;
			}
		}
		return false;
	}

	private static String formatArgumentList(List<String> values) {
		List<String> formatted = new ArrayList<>();
		for (String value : values) {
			if (value.isEmpty()) {
				formatted.add("\"\"");
			} else if (value.chars().anyMatch(Character::isWhitespace) || value.indexOf('"') >= 0) {
				formatted.add("\"" + value.replace("\"", "\\\"") + "\"");
			} else {
				formatted.add(value);
			}
		}
		return String.join(" ", formatted);
	}

	private static String parseYamlScalar(String value) {
		if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
			return value.substring(1, value.length() - 1).replace("''", "'");
		}
		if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
			return value.substring(1, value.length() - 1)
					.replace("\\\"", "\"")
					.replace("\\\\", "\\");
		}
		return value;
	}

	private static String stringValue(Object value) {
		return value == null ? "" : String.valueOf(value);
	}

	private static void writeUtf8Atomic(Path target, String content) throws IOException {
		Path parent = target.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Path temporary = target.resolveSibling(target.getFileName() + ".primebackup.tmp");
		try {
			Files.writeString(temporary, content, StandardCharsets.UTF_8);
			try {
				Files.move(
						temporary,
						target,
						StandardCopyOption.REPLACE_EXISTING,
						StandardCopyOption.ATOMIC_MOVE
				);
			} catch (java.nio.file.AtomicMoveNotSupportedException e) {
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	private record StartupExtras(List<String> jvmArgs, List<String> serverArgs) {
	}

	private List<String> defaultStartCommand() {
		String java = Path.of(
				System.getProperty("java.home"),
				"bin",
				System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")
						? "java.exe"
						: "java"
		).toString();
		if (!Files.isRegularFile(Path.of(java))) {
			java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
		}
		return List.of(
				java,
				"-Xms" + Math.min(1024, config.memoryMb()) + "M",
				"-Xmx" + config.memoryMb() + "M",
				"-jar",
				config.serverJar().toString(),
				"nogui"
		);
	}

	private void writeStartupDiscovery(
			StartupScriptDiscovery.Result result,
			boolean used,
			String reason
	) throws IOException {
		Map<String, Object> report = result.toReport(used, reason);
		report.put("serverDirectory", config.serverDirectory().toAbsolutePath().normalize().toString());
		Files.createDirectories(workspace);
		Files.writeString(
				startupDiscoveryPath(),
				new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(report) + "\n",
				StandardCharsets.UTF_8
		);
	}

	private void writePermissionConfig() throws IOException {
		Path target = mcdrDirectory().resolve("permissions.yml");
		if (Files.isRegularFile(target)) {
			return;
		}
		String yaml = """
				default_level: user
				players: {}
				""";
		Files.writeString(target, yaml, StandardCharsets.UTF_8);
	}

	private void writePrimeBackupConfig() throws IOException {
		if (Files.isRegularFile(bridgeConfigPath())) {
			return;
		}
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("enabled", true);
		root.put("debug", false);
		root.put("storage_root", config.serverDirectory().resolve("pb_files").toString());
		root.put("concurrency", 1);
		root.put("backup", Map.of(
				"source_root_use_mcdr_working_directory", true,
				"source_root", "./server",
				"targets", List.of("world")
		));
		root.put("scheduled_backup", Map.of("enabled", false));
		Files.writeString(
				bridgeConfigPath(),
				Json.write(root),
				StandardCharsets.UTF_8
		);
	}

	private int minecraftServerPort() {
		Path properties = config.serverDirectory().resolve("server.properties");
		if (Files.isRegularFile(properties)) {
			try {
				for (String line : Files.readAllLines(properties, StandardCharsets.UTF_8)) {
					String value = line.trim();
					if (value.startsWith("server-port=")) {
						return Integer.parseInt(value.substring("server-port=".length()).trim());
					}
				}
			} catch (IOException | NumberFormatException ignored) {
			}
		}
		return 25565;
	}

	private void backupFile(Path file) throws IOException {
		if (!Files.isRegularFile(file)) {
			return;
		}
		if (backupRoot == null) {
			String stamp = java.time.LocalDateTime.now()
					.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
			backupRoot = workspace.resolve("backups").resolve("pre-change-" + stamp);
		}
		String name = Integer.toHexString(file.toAbsolutePath().normalize().toString().hashCode())
				+ "-" + file.getFileName();
		Path target = backupRoot.resolve(name);
		Files.createDirectories(target.getParent());
		if (!Files.exists(target)) {
			Files.copy(file, target, StandardCopyOption.COPY_ATTRIBUTES);
		}
	}

	private void writeServerEula() throws IOException {
		Path eula = config.serverDirectory().resolve("eula.txt");
		config.refreshEulaFromFile();
		if (Files.isRegularFile(eula)) {
			boolean accepted = false;
			for (String line : Files.readAllLines(eula, StandardCharsets.UTF_8)) {
				String value = line.trim();
				if (!value.startsWith("#") && value.contains("=")) {
					String[] parts = value.split("=", 2);
					if (parts[0].trim().equalsIgnoreCase("eula")
							&& parts[1].trim().equalsIgnoreCase("true")) {
						accepted = true;
						break;
					}
				}
			}
			if (accepted || !config.eulaAccepted()) {
				return;
			}
		}
		backupFile(eula);
		String text = "# Accepted through PrimeBackup Porting setup\n"
				+ "eula=" + (config.eulaAccepted() ? "true" : "false") + "\n";
		Files.writeString(eula, text, StandardCharsets.UTF_8);
	}

	private void packagePrimeBackupPlugin() throws IOException {
		Path source = vendorRoot.resolve("PrimeBackup");
		Path destination = mcdrDirectory().resolve("plugins").resolve("PrimeBackup.pyz");
		if (!Files.isDirectory(source)) {
			throw new IOException("Vendored PrimeBackup source is missing: " + source);
		}
		Files.createDirectories(destination.getParent());
		Path temporary = Files.createTempFile(destination.getParent(), "PrimeBackup-", ".pyz.tmp");
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temporary))) {
			try (var stream = Files.walk(source)) {
				for (Path file : stream.filter(Files::isRegularFile)
						.sorted(Comparator.comparing(Path::toString))
						.toList()) {
					String name = source.relativize(file).toString().replace('\\', '/');
					ZipEntry entry = new ZipEntry(name);
					entry.setTime(0L);
					zip.putNextEntry(entry);
					Files.copy(file, zip);
					zip.closeEntry();
				}
			}
		}
		if (Files.isRegularFile(destination)
				&& java.util.Arrays.equals(Files.readAllBytes(temporary), Files.readAllBytes(destination))) {
			Files.deleteIfExists(temporary);
			return;
		}
		backupFile(destination);
		Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
	}

	private void installBridgePlugin() throws IOException {
		Path source = vendorRoot.resolve("bridge").resolve("primebackup_bridge.py");
		if (!Files.isRegularFile(source)) {
			throw new IOException("Vendored PrimeBackup bridge is missing: " + source);
		}
		Path destination = mcdrDirectory().resolve("plugins").resolve("primebackup_bridge.py");
		if (Files.isRegularFile(destination)
				&& java.util.Arrays.equals(Files.readAllBytes(source), Files.readAllBytes(destination))) {
			return;
		}
		backupFile(destination);
		Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
	}

	private void ensurePythonDependencies() throws IOException, InterruptedException {
		List<String> python = pythonCommand();
		RuntimeBackend effectiveBackend = effectiveRuntimeBackend();
		List<String> check = new ArrayList<>(python);
		check.add("-c");
		check.add("import mcdreforged, sqlalchemy, pydantic, pathspec, psutil, ruamel.yaml");
		ProcessBuilder builder = new ProcessBuilder(check);
		builder.environment().putAll(pythonEnvironment());
		builder.redirectErrorStream(true);
		Process process;
		try {
			process = builder.start();
		} catch (IOException e) {
			throw new IOException(pythonUnavailableMessage(), e);
		}
		String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		if (process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) {
			return;
		}
		if (process.isAlive()) {
			process.destroyForcibly();
		}
		if (config.runtimeBackend() == RuntimeBackend.BUNDLED_CPYTHON
				&& Files.isRegularFile(embeddedPythonExecutable())) {
			throw new IOException("Embedded CPython venv dependencies are incomplete:\n" + output);
		}
		if (config.runtimeBackend() == RuntimeBackend.BUNDLED_CPYTHON
				&& effectiveBackend == RuntimeBackend.SYSTEM_PYTHON) {
			throw new IOException(
					"当前平台 " + hostPlatform()
							+ " 没有匹配此 JAR 的内置 CPython，系统 Python 回退也缺少 MCDR/PB 依赖。"
							+ "请在设置中导入当前平台的运行时 ZIP 包，或切换到系统 Python 并确认安装依赖：\n"
							+ output
			);
		}
		if (config.runtimeBackend() == RuntimeBackend.GRAALPY) {
			throw new IOException("GraalPy portable runtime dependencies are incomplete: " + output);
		}
		List<String> pip = new ArrayList<>(python);
		pip.add("-m");
		pip.add("pip");
		pip.add("install");
		pip.add("--disable-pip-version-check");
		pip.add("--target");
		pip.add(pythonLibraries().toString());
		pip.add(vendorRoot.resolve("MCDReforged").toString());
		pip.add("-r");
		pip.add(vendorRoot.resolve("MCDReforged").resolve("requirements.txt").toString());
		pip.add("-r");
		pip.add(vendorRoot.resolve("PrimeBackup").resolve("requirements.txt").toString());
		pip.add("-r");
		pip.add(vendorRoot.resolve("PrimeBackup").resolve("requirements.optional.txt").toString());
		ProcessBuilder installer = new ProcessBuilder(pip);
		installer.environment().putAll(pythonEnvironment());
		installer.redirectErrorStream(true);
		Process installProcess = installer.start();
		String installOutput = new String(installProcess.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		if (!installProcess.waitFor(15, TimeUnit.MINUTES) || installProcess.exitValue() != 0) {
			installProcess.destroyForcibly();
			throw new IOException("Failed to install Python dependencies:\n" + installOutput);
		}
	}

	private void writeStartScripts() throws IOException {
		Path home = config.path().getParent();
		Path serverRoot = config.serverDirectory();
		String url = config.publicUrl();
		String ps = """
				$ErrorActionPreference = 'Stop'
				$baseDir = Split-Path -Parent $MyInvocation.MyCommand.Path
				$agent = Join-Path $baseDir 'primebackup-agent.jar'
				$pendingAgent = Join-Path $baseDir 'primebackup-agent.next.jar'
				if (Test-Path -LiteralPath $pendingAgent) {
				    Copy-Item -LiteralPath $pendingAgent -Destination $agent -Force
				    Remove-Item -LiteralPath $pendingAgent -Force
				}
				$config = Join-Path $baseDir 'manager.properties'
				$managerPort = 25580
				if (Test-Path -LiteralPath $config) {
				    $portLine = Select-String -LiteralPath $config -Pattern '^port=(\\d+)$' | Select-Object -First 1
				    if ($portLine) { $managerPort = [int]$portLine.Matches[0].Groups[1].Value }
				}
				try {
				    Invoke-WebRequest -Uri "http://127.0.0.1:$managerPort/health" -UseBasicParsing -TimeoutSec 1 | Out-Null
				    exit 0
				} catch { }
				$mcdrConfig = Join-Path $baseDir 'workspace\\mcdr\\config.yml'
				$logs = Join-Path $baseDir 'logs'
				New-Item -ItemType Directory -Force -Path $logs | Out-Null
				$startupError = Join-Path $baseDir 'STARTUP-ERROR.txt'
				$java = $null
				if (Test-Path -LiteralPath $mcdrConfig) {
				    $line = Select-String -LiteralPath $mcdrConfig -Pattern "^\\s*-\\s*'(.*java(?:\\.exe)?)'" | Select-Object -First 1
				    if ($line) { $java = $line.Matches[0].Groups[1].Value.Replace("''", "'") }
				}
				if (-not $java -and $env:JAVA_HOME) {
				    $candidate = Join-Path $env:JAVA_HOME 'bin\\javaw.exe'
				    if (-not (Test-Path -LiteralPath $candidate)) { $candidate = Join-Path $env:JAVA_HOME 'bin\\java.exe' }
				    if (Test-Path -LiteralPath $candidate) { $java = $candidate }
				}
				if (-not $java) {
				    $command = Get-Command java.exe -ErrorAction SilentlyContinue
				    if ($command) { $java = $command.Source }
				}
				if (-not $java -or -not (Test-Path -LiteralPath $java)) {
				    throw 'Java 25 or newer was not found. Set JAVA_HOME or add java.exe to PATH.'
				}
				if (-not (Test-Path -LiteralPath $agent)) { throw "Agent JAR not found: $agent" }
				if (-not (Test-Path -LiteralPath $config)) { throw "Manager config not found: $config" }
				$agentArg = '"' + $agent + '"'
				$configArg = '"' + $config + '"'
				$process = Start-Process -FilePath $java -ArgumentList @(
				    '-Xms64M', '-Xmx384M', '-jar', $agentArg, '--config', $configArg
				) -WorkingDirectory $baseDir -WindowStyle Hidden -PassThru `
				    -RedirectStandardOutput (Join-Path $logs 'manager.out.log') `
				    -RedirectStandardError (Join-Path $logs 'manager.err.log')
				Set-Content -LiteralPath (Join-Path $baseDir 'manager.pid') -Value $process.Id -Encoding ascii
				Start-Sleep -Milliseconds 800
				if ($process.HasExited) {
				    $detail = Get-Content -LiteralPath (Join-Path $logs 'manager.err.log') -Tail 40 -ErrorAction SilentlyContinue
				    throw "Manager exited during startup.`n$($detail -join "`n")"
				}
				""";
		Files.writeString(home.resolve("start-primebackup.ps1"), ps, StandardCharsets.UTF_8);
		String sh = """
				#!/usr/bin/env sh
				set -eu
				home=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
				agent="$home/primebackup-agent.jar"
				if [ -f "$home/primebackup-agent.next.jar" ]; then
				    mv -f "$home/primebackup-agent.next.jar" "$agent"
				fi
				config="$home/manager.properties"
				manager_port=25580
				if [ -f "$config" ]; then
				    port_line=$(sed -n 's/^port=\\([0-9][0-9]*\\)$/\\1/p' "$config" | head -n 1)
				    if [ -n "$port_line" ]; then manager_port="$port_line"; fi
				fi
				if command -v curl >/dev/null 2>&1; then
				    if curl -fsS "http://127.0.0.1:$manager_port/health" >/dev/null 2>&1; then exit 0; fi
				elif command -v wget >/dev/null 2>&1; then
				    if wget -q -O /dev/null "http://127.0.0.1:$manager_port/health" >/dev/null 2>&1; then exit 0; fi
				fi
				mcdr_config="$home/workspace/mcdr/config.yml"
				java_path=""
				if [ -f "$mcdr_config" ]; then
				    java_path=$(sed -n "s/^[[:space:]]*-[[:space:]]*'\\(.*java[^']*\\)'.*/\\1/p" "$mcdr_config" | head -n 1)
				fi
				if [ -z "$java_path" ] && [ -n "${JAVA_HOME:-}" ]; then
				    if [ -x "$JAVA_HOME/bin/java" ]; then java_path="$JAVA_HOME/bin/java"; fi
				fi
				if [ -z "$java_path" ]; then java_path=$(command -v java || true); fi
				if [ -z "$java_path" ] || [ ! -x "$java_path" ]; then
				    echo "Java 25 or newer was not found. Set JAVA_HOME or add java to PATH." >&2
				    exit 1
				fi
				cd "$home"
				exec "$java_path" -Xms64M -Xmx384M -jar "$agent" --config "$config"
				""";
		Path startSh = home.resolve("start-primebackup.sh");
		Files.writeString(startSh, sh, StandardCharsets.UTF_8);
		try {
			startSh.toFile().setExecutable(true);
		} catch (Exception ignored) {
		}
		Files.writeString(
				home.resolve("runtime-environment.txt"),
				"PRIMEBACKUP_RUNTIME_BACKEND=" + config.runtimeBackend().name() + "\n"
						+ "PRIMEBACKUP_PORTABLE_MODE="
						+ (config.runtimeBackend() == RuntimeBackend.GRAALPY ? "true" : "false") + "\n",
				StandardCharsets.UTF_8
		);

		String batch = "@echo off\r\n"
				+ "setlocal\r\n"
				+ "start \"\" powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \""
				+ "%~dp0Start-PrimeBackup.ps1"
				+ "\"\r\n"
				+ "endlocal\r\n";
		String quickPs = "$root = $PSScriptRoot\n"
				+ "$launcher = Join-Path $root 'config\\primebackup\\start-primebackup.ps1'\n"
				+ "$launcherArg = '\"' + $launcher + '\"'\n"
				+ "$errorFile = Join-Path $root 'STARTUP-ERROR.txt'\n"
				+ "$launcherOut = Join-Path $root 'config\\primebackup\\launcher.out.log'\n"
				+ "$launcherErr = Join-Path $root 'config\\primebackup\\launcher.err.log'\n"
				+ "$port = 25580\n"
				+ "$properties = Join-Path $root 'config\\primebackup\\manager.properties'\n"
				+ "if (Test-Path -LiteralPath $properties) {\n"
				+ "    $line = Select-String -LiteralPath $properties -Pattern '^port=(\\d+)$' | Select-Object -First 1\n"
				+ "    if ($line) { $port = [int]$line.Matches[0].Groups[1].Value }\n"
				+ "}\n"
				+ "if ($port -eq 25580 -and '" + escapePs(url) + "' -match ':(\\d+)/$') { $port = [int]$matches[1] }\n"
				+ "function Test-PrimeBackupHealth {\n"
				+ "    try { Invoke-WebRequest -Uri \"http://127.0.0.1:$port/health\" -UseBasicParsing -TimeoutSec 1 | Out-Null; return $true } catch { return $false }\n"
				+ "}\n"
				+ "$mutexFactory = [Security.Cryptography.SHA256]::Create()\n"
				+ "$mutexHash = [BitConverter]::ToString($mutexFactory.ComputeHash([Text.Encoding]::UTF8.GetBytes($root.ToLowerInvariant()))).Replace('-', '').Substring(0, 24)\n"
				+ "$mutexFactory.Dispose()\n"
				+ "$launchMutex = New-Object -TypeName System.Threading.Mutex -ArgumentList $false, (\"Local\\PrimeBackupPorting-$mutexHash\")\n"
				+ "$ownsLaunchMutex = $false\n"
				+ "try { $ownsLaunchMutex = $launchMutex.WaitOne(0, $false) } catch [System.Threading.AbandonedMutexException] { $ownsLaunchMutex = $true }\n"
				+ "if (-not $ownsLaunchMutex) {\n"
				+ "    for ($i = 0; $i -lt 240; $i++) { if (Test-PrimeBackupHealth) { break }; Start-Sleep -Milliseconds 500 }\n"
				+ "    if (Test-PrimeBackupHealth) { try { Start-Process -FilePath 'cmd.exe' -ArgumentList @('/c', 'start', '\"\"', \"http://127.0.0.1:$port/#console\") -WindowStyle Hidden } catch { } }\n"
				+ "    $launchMutex.Dispose()\n"
				+ "    exit 0\n"
				+ "}\n"
				+ "try {\n"
				+ "$start = $null\n"
				+ "if (-not (Test-PrimeBackupHealth)) {\n"
				+ "    try {\n"
				+ "        $start = Start-Process powershell.exe -ArgumentList @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $launcherArg) -WindowStyle Hidden -PassThru -RedirectStandardOutput $launcherOut -RedirectStandardError $launcherErr\n"
				+ "    } catch {\n"
				+ "        Set-Content -LiteralPath $errorFile -Value $_ -Encoding utf8\n"
				+ "        Start-Process notepad.exe -ArgumentList $errorFile\n"
				+ "        exit 1\n"
				+ "    }\n"
				+ "}\n"
				+ "$healthy = $false\n"
				+ "for ($i = 0; $i -lt 240; $i++) {\n"
				+ "    if (Test-PrimeBackupHealth) { $healthy = $true; break }\n"
				+ "    if ($start -and $start.HasExited -and $start.ExitCode -ne 0) { break }\n"
				+ "    Start-Sleep -Milliseconds 500\n"
				+ "}\n"
				+ "if (-not $healthy) {\n"
				+ "    $detail = if ($start -and $start.HasExited -and $start.ExitCode -ne 0) { Get-Content -LiteralPath $launcherErr -Tail 60 -ErrorAction SilentlyContinue } else { Get-Content -LiteralPath (Join-Path $root 'config\\primebackup\\logs\\manager.err.log') -Tail 60 -ErrorAction SilentlyContinue }\n"
				+ "    Set-Content -LiteralPath $errorFile -Value @('PrimeBackup manager did not become healthy within 120 seconds.', $detail) -Encoding utf8\n"
				+ "    Start-Process notepad.exe -ArgumentList $errorFile\n"
				+ "    exit 1\n"
				+ "}\n"
				+ "try { Start-Process -FilePath 'cmd.exe' -ArgumentList @('/c', 'start', '\"\"', \"http://127.0.0.1:$port/#console\") -WindowStyle Hidden } catch { }\n"
				+ "$token = ''\n"
				+ "if (Test-Path -LiteralPath $properties) {\n"
				+ "    $tokenLine = Select-String -LiteralPath $properties -Pattern '^token=(.+)$' | Select-Object -First 1\n"
				+ "    if ($tokenLine) { $token = $tokenLine.Matches[0].Groups[1].Value }\n"
				+ "}\n"
				+ "$servicesReady = $false\n"
				+ "$lastStatus = $null\n"
				+ "if ($token) {\n"
				+ "    $headers = @{ 'X-PrimeBackup-Token' = $token }\n"
				+ "    for ($i = 0; $i -lt 240; $i++) {\n"
				+ "        try {\n"
				+ "            $lastStatus = Invoke-RestMethod -Uri \"http://127.0.0.1:$port/api/v1/status\" -Headers $headers -TimeoutSec 5\n"
				+ "            if ($lastStatus.mcdrOnline -and $lastStatus.minecraftOnline) { $servicesReady = $true; break }\n"
				+ "            if ($i -ge 20 -and $i % 20 -eq 0 -and $lastStatus.process.state -eq 'STOPPED' -and -not $lastStatus.process.lifecyclePending) {\n"
				+ "                try { Invoke-RestMethod -Method Post -Uri \"http://127.0.0.1:$port/api/v1/server/start\" -Headers $headers -ContentType 'application/json' -Body '{}' -TimeoutSec 10 | Out-Null } catch { }\n"
				+ "            }\n"
				+ "        } catch { }\n"
				+ "        Start-Sleep -Milliseconds 500\n"
				+ "    }\n"
				+ "}\n"
				+ "if (-not $servicesReady) {\n"
				+ "    $state = if ($lastStatus) { $lastStatus | ConvertTo-Json -Compress } else { 'Manager status unavailable' }\n"
				+ "    Set-Content -LiteralPath $errorFile -Value @('PrimeBackup manager started, but MCDR/Minecraft did not become ready within 120 seconds.', $state) -Encoding utf8\n"
				+ "    Start-Process notepad.exe -ArgumentList $errorFile\n"
				+ "    exit 1\n"
				+ "}\n"
				+ "} finally {\n"
				+ "    try { $launchMutex.ReleaseMutex() } catch { }\n"
				+ "    $launchMutex.Dispose()\n"
				+ "}\n";
		String quickSh = """
				#!/usr/bin/env sh
				set -eu
				root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
				launcher="$root/config/primebackup/start-primebackup.sh"
				port=25580
				properties="$root/config/primebackup/manager.properties"
				if [ -f "$properties" ]; then
				    configured_port=$(sed -n 's/^port=\\([0-9][0-9]*\\)$/\\1/p' "$properties" | head -n 1)
				    if [ -n "$configured_port" ]; then port="$configured_port"; fi
				fi
				token=$(sed -n 's/^token=//p' "$properties" 2>/dev/null | head -n 1 || true)
				healthy() {
				    if command -v curl >/dev/null 2>&1; then
				        curl -fsS "http://127.0.0.1:$port/health" >/dev/null 2>&1
				        return $?
				    fi
				    if command -v wget >/dev/null 2>&1; then
				        wget -q -O /dev/null "http://127.0.0.1:$port/health" >/dev/null 2>&1
				        return $?
				    fi
				    return 1
				}
				fetch_status() {
				    if command -v curl >/dev/null 2>&1; then
				        curl -fsS -H "X-PrimeBackup-Token: $token" "http://127.0.0.1:$port/api/v1/status" 2>/dev/null || true
				    elif command -v wget >/dev/null 2>&1; then
				        wget -q -O - --header="X-PrimeBackup-Token: $token" "http://127.0.0.1:$port/api/v1/status" 2>/dev/null || true
				    fi
				}
				lock_dir="$root/.primebackup-launch.lock"
				if ! mkdir "$lock_dir" 2>/dev/null; then
				    lock_pid=$(cat "$lock_dir/pid" 2>/dev/null || true)
				    if [ -n "$lock_pid" ] && ! kill -0 "$lock_pid" 2>/dev/null; then
				        rm -f "$lock_dir/pid"
				        rmdir "$lock_dir" 2>/dev/null || true
				    fi
				fi
				if ! mkdir "$lock_dir" 2>/dev/null; then
				    i=1
				    while [ "$i" -le 240 ]; do
				        if healthy; then break; fi
				        sleep 0.5
				        i=$((i + 1))
				    done
				    if healthy; then
				        if command -v xdg-open >/dev/null 2>&1; then xdg-open "http://127.0.0.1:$port/#console" >/dev/null 2>&1 || true
				        elif command -v open >/dev/null 2>&1; then open "http://127.0.0.1:$port/#console" >/dev/null 2>&1 || true
				        fi
				    fi
				    exit 0
				fi
				printf '%s\n' "$$" > "$lock_dir/pid"
				trap 'rm -f "$lock_dir/pid"; rmdir "$lock_dir" 2>/dev/null || true' EXIT HUP INT TERM
				if ! healthy; then
				    nohup "$launcher" > "$root/manager-console.log" 2>&1 &
				fi
				ok=false
				i=1
				while [ "$i" -le 120 ]; do
				    if healthy; then ok=true; break; fi
				    sleep 1
				    i=$((i + 1))
				done
				if [ "$ok" != true ]; then
				    printf '%s\n' 'PrimeBackup manager did not become healthy within 120 seconds.' > "$root/STARTUP-ERROR.txt"
				    if command -v xdg-open >/dev/null 2>&1; then xdg-open "$root/STARTUP-ERROR.txt"
				    elif command -v open >/dev/null 2>&1; then open "$root/STARTUP-ERROR.txt"
				    fi
				    exit 1
				fi
				if command -v xdg-open >/dev/null 2>&1; then xdg-open "http://127.0.0.1:$port/#console" >/dev/null 2>&1 || true
				elif command -v open >/dev/null 2>&1; then open "http://127.0.0.1:$port/#console" >/dev/null 2>&1 || true
				fi
				services_ready=false
				last_status=""
				if [ -n "$token" ]; then
				    i=1
				    while [ "$i" -le 240 ]; do
				        last_status=$(fetch_status)
				        if printf '%s' "$last_status" | grep -q '"mcdrOnline":true' && printf '%s' "$last_status" | grep -q '"minecraftOnline":true'; then
				            services_ready=true
				            break
				        fi
				        if [ "$i" -ge 20 ] && [ $((i % 20)) -eq 0 ] && printf '%s' "$last_status" | grep -q '"state":"STOPPED"' && printf '%s' "$last_status" | grep -q '"lifecyclePending":false'; then
				            if command -v curl >/dev/null 2>&1; then
				                curl -fsS -X POST -H "X-PrimeBackup-Token: $token" -H 'Content-Type: application/json' -d '{}' "http://127.0.0.1:$port/api/v1/server/start" >/dev/null 2>&1 || true
				            fi
				        fi
				        sleep 0.5
				        i=$((i + 1))
				    done
				fi
				if [ "$services_ready" != true ]; then
				    printf '%s\n%s\n' 'PrimeBackup manager started, but MCDR/Minecraft did not become ready within 120 seconds.' "$last_status" > "$root/STARTUP-ERROR.txt"
				    if command -v xdg-open >/dev/null 2>&1; then xdg-open "$root/STARTUP-ERROR.txt"
				    elif command -v open >/dev/null 2>&1; then open "$root/STARTUP-ERROR.txt"
				    fi
				    exit 1
				fi
				""";

		Files.createDirectories(serverRoot);
		Files.writeString(serverRoot.resolve("Start-PrimeBackup.bat"), batch, StandardCharsets.UTF_8);
		Files.writeString(serverRoot.resolve("启动PrimeBackup.bat"), batch, StandardCharsets.UTF_8);
		Files.writeString(serverRoot.resolve("Start-PrimeBackup.ps1"), quickPs, StandardCharsets.UTF_8);
		Path quickShell = serverRoot.resolve("Start-PrimeBackup.sh");
		Files.writeString(quickShell, quickSh, StandardCharsets.UTF_8);
		try {
			quickShell.toFile().setExecutable(true);
		} catch (Exception ignored) {
		}
		Files.writeString(
				serverRoot.resolve("START-HERE.txt"),
				"PrimeBackup quick start\n\n"
						+ "Windows: double-click Start-PrimeBackup.bat or 启动PrimeBackup.bat\n"
						+ "PowerShell: run Start-PrimeBackup.ps1\n"
						+ "Linux/macOS: run ./Start-PrimeBackup.sh\n\n"
						+ "Management UI: " + url + "#console\n"
						+ "The launcher starts the isolated manager and opens the console view immediately.\n",
				StandardCharsets.UTF_8
		);
	}

	private List<String> bundledPython() {
		List<Path> candidates = new ArrayList<>();
		Path runtimeRoot = sharedRuntime.resolve("runtime");
		Path manualEntrypoint = installedRuntimeEntrypoint(runtimeRoot.resolve("manual"));
		if (manualEntrypoint != null) {
			candidates.add(manualEntrypoint);
		}
		candidates.addAll(List.of(
				embeddedPythonExecutable(),
				embeddedRuntimeRoot().resolve("venv").resolve("Scripts").resolve("python.exe"),
				embeddedRuntimeRoot().resolve("venv").resolve("bin").resolve("python3"),
				runtimeRoot.resolve("manual").resolve("venv").resolve("Scripts").resolve("python.exe"),
				runtimeRoot.resolve("manual").resolve("venv").resolve("bin").resolve("python3"),
				runtimeRoot.resolve("manual").resolve("python").resolve("bin").resolve("python3"),
				runtimeRoot.resolve("manual").resolve("python.exe"),
				runtimeRoot.resolve("python").resolve("python.exe"),
				runtimeRoot.resolve("python").resolve("bin").resolve("python3")
		));
		for (Path candidate : candidates) {
			if (Files.isRegularFile(candidate)) {
				markRuntimeExecutable(candidate);
				return List.of(candidate.toString());
			}
		}
		return List.of();
	}

	private List<String> graalPython() {
		Path runtimeRoot = sharedRuntime.resolve("runtime");
		Path runtime = runtimeRoot.resolve("graalpy");
		Path entrypoint = installedRuntimeEntrypoint(runtime);
		if (entrypoint != null) {
			return List.of(entrypoint.toString());
		}
		for (Path candidate : List.of(
				runtime.resolve("bin").resolve("graalpy.exe"),
				runtime.resolve("bin").resolve("graalpy"),
				runtime.resolve("bin").resolve("python.exe"),
				runtime.resolve("bin").resolve("python"),
				runtimeRoot.resolve("graalpy.exe"),
				runtimeRoot.resolve("bin").resolve("graalpy")
		)) {
			if (Files.isRegularFile(candidate)) {
				return List.of(candidate.toString());
			}
		}
		return List.of();
	}

	private RuntimeBackend effectiveRuntimeBackend() {
		RuntimeBackend configured = config.runtimeBackend();
		if (configured == RuntimeBackend.BUNDLED_CPYTHON && bundledPython().isEmpty()) {
			return RuntimeBackend.SYSTEM_PYTHON;
		}
		return configured;
	}

	private String pythonUnavailableMessage() {
		RuntimeBackend effective = effectiveRuntimeBackend();
		if (config.runtimeBackend() == RuntimeBackend.BUNDLED_CPYTHON
				&& effective == RuntimeBackend.SYSTEM_PYTHON) {
			return "当前平台 " + hostPlatform()
					+ " 没有匹配此 JAR 的内置 CPython 运行时。已尝试回退到系统 Python（"
					+ (config.pythonCommand().isBlank() ? defaultSystemPython() : config.pythonCommand())
					+ "），但未找到可用命令。请安装 Python 3.9+，或在设置中导入当前平台的运行时 ZIP 包。";
		}
		return "No Python command configured for " + config.runtimeBackend();
	}

	private static Path installedRuntimeEntrypoint(Path runtimeRoot) {
		Path manifestPath = runtimeRoot.resolve("primebackup-runtime.json");
		if (!Files.isRegularFile(manifestPath)) {
			return null;
		}
		try {
			com.google.gson.JsonObject manifest = com.google.gson.JsonParser.parseString(
					Files.readString(manifestPath, StandardCharsets.UTF_8)
			).getAsJsonObject();
			if (!manifest.has("entrypoint")) {
				return null;
			}
			Path entrypoint = runtimeRoot.resolve(manifest.get("entrypoint").getAsString()).normalize();
			if (!entrypoint.startsWith(runtimeRoot) || !Files.isRegularFile(entrypoint)) {
				return null;
			}
			markRuntimeExecutable(entrypoint);
			return entrypoint;
		} catch (Exception e) {
			return null;
		}
	}

	private static void markRuntimeExecutable(Path executable) {
		try {
			executable.toFile().setExecutable(true, false);
			Path bin = executable.getParent();
			if (bin == null || !Files.isDirectory(bin)) {
				return;
			}
			try (var stream = Files.list(bin)) {
				for (Path file : stream.filter(Files::isRegularFile).toList()) {
					file.toFile().setExecutable(true, false);
				}
			}
		} catch (Exception ignored) {
		}
	}

	static String hostPlatform() {
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
		boolean arm64 = arch.equals("aarch64") || arch.equals("arm64");
		if (os.contains("win")) {
			return arm64 ? "win-arm64" : "win-x64";
		}
		if (os.contains("mac") || os.contains("darwin")) {
			return arm64 ? "macos-arm64" : "macos-x64";
		}
		if (os.contains("linux")) {
			return arm64 ? "linux-arm64" : "linux-x64";
		}
		return os.replaceAll("[^a-z0-9]+", "-") + "-" + arch;
	}

	private static boolean isWindows() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
	}

	private static String defaultSystemPython() {
		return isWindows() ? "py" : "python3";
	}

	private static List<String> parseCommand(String value) {
		if (value == null || value.isBlank()) {
			return List.of();
		}
		List<String> result = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < value.length(); i++) {
			char character = value.charAt(i);
			if (character == '"') {
				quoted = !quoted;
			} else if (Character.isWhitespace(character) && !quoted) {
				if (!current.isEmpty()) {
					result.add(current.toString());
					current.setLength(0);
				}
			} else {
				current.append(character);
			}
		}
		if (!current.isEmpty()) {
			result.add(current.toString());
		}
		return result;
	}

	private static String yamlQuote(String value) {
		return "'" + value.replace("'", "''") + "'";
	}

	private static String escapePs(String value) {
		return value.replace("'", "''");
	}

	private static String psArg(String value) {
		return "'" + escapePs(value) + "'";
	}

	private static String shellQuote(String value) {
		return value.replace("'", "'\"'\"'");
	}

	private static String shellArg(String value) {
		return "'" + shellQuote(value) + "'";
	}

	private static String batchEscape(String value) {
		return value.replace("%", "%%");
	}

	private static void deleteTree(Path root) throws IOException {
		try (var stream = Files.walk(root)) {
			for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
				Files.deleteIfExists(path);
			}
		}
	}
}


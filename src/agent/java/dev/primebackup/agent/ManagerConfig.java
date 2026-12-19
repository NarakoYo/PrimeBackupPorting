/*
 * PrimeBackup Porting - Loads, validates, migrates, and persists isolated manager configuration.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

final class ManagerConfig {
	private final Path path;
	private String host;
	private int port;
	private String publicUrl;
	private String token;
	private int bridgePort;
	private String bridgeToken;
	private RunMode mode;
	private String bootstrapMode;
	private RuntimeBackend runtimeBackend;
	private Path workspaceDirectory;
	private Path sharedRuntimeDirectory;
	private Path serverDirectory;
	private Path serverJar;
	private String pythonCommand;
	private int memoryMb;
	private String minecraftVersion;
	private String uiLocale;
	private boolean eulaAccepted;
	private boolean autoStartServer;
	private boolean trustedNetworkAdmin;
	private boolean remoteLoginEnabled;
	private String instanceName;
	private String instanceId;
	private boolean controlMode;
	private boolean controlChild;
	private String authUsername;
	private String authPasswordSalt;
	private String authPasswordHash;
	private int authPasswordIterations;

	private ManagerConfig(Path path) {
		this.path = path.toAbsolutePath().normalize();
	}

	static ManagerConfig load(Path path) throws IOException {
		return load(path, true);
	}

	static ManagerConfig loadInspection(Path path) throws IOException {
		return load(path, false);
	}

	private static ManagerConfig load(Path path, boolean persist) throws IOException {
		ManagerConfig config = new ManagerConfig(path);
		Properties properties = new Properties();
		if (Files.isRegularFile(path)) {
			try (InputStream input = Files.newInputStream(path)) {
				properties.load(input);
			}
		}

		Path home = config.path.getParent();
		if (home == null) {
			home = Path.of(".").toAbsolutePath().normalize();
		}
		config.host = properties.getProperty("host", "127.0.0.1");
		config.port = integer(properties, "port", 25580, 1, 65535);
		config.publicUrl = normalizePublicUrl(properties.getProperty("publicUrl", ""));
		config.token = properties.getProperty("token", randomToken());
		config.bridgePort = integer(properties, "bridgePort", 25581, 1, 65535);
		config.bridgeToken = properties.getProperty("bridgeToken", randomToken());
		config.mode = RunMode.parse(properties.getProperty("mode", "MANAGED"));
		config.bootstrapMode = properties.getProperty("bootstrapMode", "").trim();
		config.runtimeBackend = RuntimeBackend.parse(properties.getProperty("runtimeBackend", "BUNDLED_CPYTHON"));
		config.workspaceDirectory = path(properties.getProperty("workspaceDirectory"), home.resolve("workspace"));
		config.sharedRuntimeDirectory = path(
				properties.getProperty("sharedRuntimeDirectory"),
				config.workspaceDirectory
		);
		config.serverDirectory = path(properties.getProperty("serverDirectory"), discoverServerDirectory(home));
		config.serverJar = path(properties.getProperty("serverJar"), discoverServerJar(config.serverDirectory));
		config.pythonCommand = properties.getProperty("pythonCommand", "");
		config.memoryMb = integer(properties, "memoryMb", 2048, 512, 65536);
		config.minecraftVersion = properties.getProperty("minecraftVersion", "26.3");
		config.uiLocale = LocalizationManager.normalizeLocale(
				properties.getProperty("uiLocale", LocalizationManager.DEFAULT_LOCALE)
		);
		if (config.uiLocale.isBlank()) {
			config.uiLocale = LocalizationManager.DEFAULT_LOCALE;
		}
		config.eulaAccepted = bool(properties, "eulaAccepted", false);
		boolean controlChild = bool(properties, "controlChild", false);
		config.autoStartServer = bool(properties, "autoStartServer", !controlChild);
		config.trustedNetworkAdmin = bool(properties, "trustedNetworkAdmin", true);
		config.remoteLoginEnabled = bool(properties, "remoteLoginEnabled", false);
		config.instanceName = properties.getProperty("instanceName", "").trim();
		if (config.instanceName.isEmpty()) {
			Path fileName = config.serverDirectory.getFileName();
			config.instanceName = fileName == null ? "Minecraft Server" : fileName.toString();
		}
		config.instanceId = properties.getProperty("instanceId", "").trim();
		config.controlMode = bool(properties, "controlMode", false);
		config.controlChild = controlChild;
		config.authUsername = properties.getProperty("authUsername", "admin").trim();
		config.authPasswordSalt = properties.getProperty("authPasswordSalt", "");
		config.authPasswordHash = properties.getProperty("authPasswordHash", "");
		config.authPasswordIterations = integer(properties, "authPasswordIterations", 210000, 50000, 1000000);
		if (!config.eulaAccepted) {
			config.eulaAccepted = readEulaAcceptance(config.serverDirectory);
		}
		if (persist) {
			config.save();
		}
		return config;
	}

	Path path() {
		return path;
	}

	String host() {
		return host;
	}

	int port() {
		return port;
	}

	String publicUrl() {
		if (!publicUrl.isBlank()) {
			return publicUrl;
		}
		String browserHost = host;
		if (host.equals("0.0.0.0") || host.equals("::")) {
			browserHost = "127.0.0.1";
		}
		if (browserHost.contains(":") && !browserHost.startsWith("[")) {
			browserHost = "[" + browserHost + "]";
		}
		return "http://" + browserHost + ":" + port + "/";
	}

	String token() {
		return token;
	}

	int bridgePort() {
		return bridgePort;
	}

	String bridgeToken() {
		return bridgeToken;
	}

	RunMode mode() {
		return mode;
	}

	boolean attachedBootstrap() {
		return "ATTACHED_FROM_FABRIC".equalsIgnoreCase(bootstrapMode);
	}

	boolean usesManagedRuntime() {
		return mode == RunMode.MANAGED && !attachedBootstrap();
	}

	RuntimeBackend runtimeBackend() {
		return runtimeBackend;
	}

	Path workspaceDirectory() {
		return workspaceDirectory;
	}

	Path sharedRuntimeDirectory() {
		return sharedRuntimeDirectory;
	}

	Path serverDirectory() {
		return serverDirectory;
	}

	Path serverJar() {
		return serverJar;
	}

	String pythonCommand() {
		return pythonCommand;
	}

	int memoryMb() {
		return memoryMb;
	}

	String minecraftVersion() {
		return minecraftVersion;
	}

	String uiLocale() {
		return uiLocale;
	}

	boolean eulaAccepted() {
		return eulaAccepted;
	}

	boolean autoStartServer() {
		return autoStartServer;
	}

	boolean trustedNetworkAdmin() {
		return trustedNetworkAdmin;
	}

	boolean remoteLoginEnabled() {
		return remoteLoginEnabled;
	}

	String instanceName() {
		return instanceName;
	}

	String instanceId() {
		return instanceId;
	}

	boolean controlMode() {
		return controlMode;
	}

	boolean controlChild() {
		return controlChild;
	}

	synchronized void setInstanceId(String value) throws IOException {
		String normalized = value == null ? "" : value.trim();
		if (!normalized.isEmpty() && !normalized.matches("[a-z0-9][a-z0-9_-]{0,31}")) {
			throw new IllegalArgumentException("instanceId must match [a-z0-9][a-z0-9_-]{0,31}");
		}
		instanceId = normalized;
		save();
	}

	synchronized void markControlMode() throws IOException {
		controlMode = true;
		save();
	}

	synchronized void setSharedRuntimeDirectory(Path value) throws IOException {
		sharedRuntimeDirectory = value == null ? workspaceDirectory : value.toAbsolutePath().normalize();
		save();
	}

	String authUsername() {
		return authUsername;
	}

	String legacyAuthUsername() {
		return authUsername;
	}

	String legacyAuthPasswordSalt() {
		return authPasswordSalt;
	}

	String legacyAuthPasswordHash() {
		return authPasswordHash;
	}

	int legacyAuthPasswordIterations() {
		return authPasswordIterations;
	}

	boolean legacyAuthConfigured() {
		return !authUsername.isBlank() && !authPasswordSalt.isBlank() && !authPasswordHash.isBlank();
	}

	boolean remoteAuthConfigured() {
		return legacyAuthConfigured();
	}

	static final Set<String> IMPORTANT_FIELDS = Set.of(
			"host", "port", "bridgePort", "mode", "runtimeBackend",
			"workspaceDirectory", "serverDirectory", "serverJar",
			"memoryMb", "minecraftVersion", "trustedNetworkAdmin",
			"remoteLoginEnabled", "autoStartServer", "pythonCommand"
	);
	private static final Set<String> MANAGER_RESTART_FIELDS = Set.of(
			"host", "port", "bridgePort", "mode", "runtimeBackend",
			"workspaceDirectory", "pythonCommand"
	);
	private static final Set<String> SERVICE_RESTART_FIELDS = Set.of(
			"serverDirectory", "serverJar", "memoryMb", "minecraftVersion",
			"autoStartServer", "trustedNetworkAdmin"
	);

	synchronized Map<String, Object> validateChanges(Map<String, String> changes) {
		List<String> errors = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		List<Map<String, Object>> changed = new ArrayList<>();
		boolean important = false;
		boolean requiresRestart = false;
		boolean requiresServiceRestart = false;

		String proposedHost = host;
		if (changes.containsKey("host")) {
			String value = changes.get("host") == null ? "" : changes.get("host").trim();
			if (value.isEmpty() || value.length() > 255
					|| !value.matches("[A-Za-z0-9._:%\\-]+")) {
				errors.add("管理监听地址格式无效，请填写 127.0.0.1、0.0.0.0、:: 或有效主机名/IP");
			} else {
				proposedHost = value;
				if (!value.equalsIgnoreCase("localhost")
						&& !value.equals("127.0.0.1")
						&& !value.equals("::1")
						&& !value.startsWith("127.")) {
					warnings.add("管理后台将监听非回环地址，请确认防火墙、账号认证和访问范围配置正确");
				}
			}
			recordChange(changed, "host", host, proposedHost, errors.isEmpty());
		}

		Integer proposedPort = port;
		if (changes.containsKey("port")) {
			try {
				proposedPort = strictInteger(changes.get("port"), "Manager 端口", 1, 65535);
			} catch (IllegalArgumentException e) {
				errors.add(e.getMessage());
				proposedPort = null;
			}
			if (proposedPort != null) {
				if (proposedPort != port
						&& !PortRegistry.canBind(proposedPort, proposedHost)) {
					errors.add("Manager 端口 " + proposedPort + " 当前已被占用，请选择其他端口或先释放该端口");
				}
				recordChange(changed, "port", port, proposedPort, true);
			}
		}

		Integer proposedBridgePort = bridgePort;
		if (changes.containsKey("bridgePort")) {
			try {
				proposedBridgePort = strictInteger(changes.get("bridgePort"), "MCDR Bridge 端口", 1, 65535);
			} catch (IllegalArgumentException e) {
				errors.add(e.getMessage());
				proposedBridgePort = null;
			}
			if (proposedBridgePort != null) {
				if (proposedPort != null && proposedBridgePort.equals(proposedPort)) {
					errors.add("Manager 端口和 MCDR Bridge 端口不能相同");
				} else if (proposedBridgePort != bridgePort
						&& !PortRegistry.canBind(proposedBridgePort, "127.0.0.1")) {
					errors.add("MCDR Bridge 端口 " + proposedBridgePort + " 当前已被占用");
				}
				recordChange(changed, "bridgePort", bridgePort, proposedBridgePort, true);
			}
		}

		if (changes.containsKey("publicUrl")) {
			try {
				String normalised = normalizePublicUrl(changes.get("publicUrl"));
				recordChange(changed, "publicUrl", publicUrl, normalised, true);
			} catch (IllegalArgumentException e) {
				errors.add(e.getMessage());
			}
		}

		RunMode proposedMode = mode;
		if (changes.containsKey("mode")) {
			try {
				proposedMode = RunMode.valueOf(
						changes.get("mode").trim().toUpperCase(java.util.Locale.ROOT)
				);
				recordChange(changed, "mode", mode.name(), proposedMode.name(), true);
			} catch (RuntimeException e) {
				errors.add("运行模式无效，只能为 MANAGED 或 ATTACHED");
			}
		}

		RuntimeBackend proposedRuntime = runtimeBackend;
		if (changes.containsKey("runtimeBackend")) {
			try {
				proposedRuntime = RuntimeBackend.valueOf(
						changes.get("runtimeBackend").trim().toUpperCase(java.util.Locale.ROOT)
				);
				recordChange(changed, "runtimeBackend", runtimeBackend.name(), proposedRuntime.name(), true);
			} catch (RuntimeException e) {
				errors.add("Python 运行时无效，只能为 BUNDLED_CPYTHON、SYSTEM_PYTHON 或 GRAALPY");
			}
		}

		Path proposedWorkspace = workspaceDirectory;
		if (changes.containsKey("workspaceDirectory")) {
			try {
				String value = changes.get("workspaceDirectory");
				if (value == null || value.isBlank()) {
					errors.add("工作区目录不能为空");
				} else {
					proposedWorkspace = Path.of(value).toAbsolutePath().normalize();
					if (Files.exists(proposedWorkspace) && !Files.isDirectory(proposedWorkspace)) {
						errors.add("工作区目录指向了文件，必须为文件夹路径");
					} else if (!Files.exists(proposedWorkspace)) {
						warnings.add("工作区目录尚不存在，将在服务启动时创建");
					}
					recordChange(changed, "workspaceDirectory", workspaceDirectory, proposedWorkspace, true);
				}
			} catch (RuntimeException e) {
				errors.add("工作区目录路径格式无效");
			}
		}

		Path proposedServerDirectory = serverDirectory;
		if (changes.containsKey("serverDirectory")) {
			try {
				String value = changes.get("serverDirectory");
				if (value == null || value.isBlank()) {
					errors.add("服务器目录不能为空");
				} else {
					proposedServerDirectory = Path.of(value).toAbsolutePath().normalize();
					if (!Files.isDirectory(proposedServerDirectory)) {
						errors.add("服务器目录不存在或不是文件夹");
					}
					if (proposedWorkspace != null
							&& proposedWorkspace.equals(proposedServerDirectory)) {
						errors.add("工作区目录不能与服务器目录相同");
					}
					recordChange(changed, "serverDirectory", serverDirectory, proposedServerDirectory, true);
				}
			} catch (RuntimeException e) {
				errors.add("服务器目录路径格式无效");
			}
		}

		Path proposedServerJar = serverJar;
		if (changes.containsKey("serverJar")) {
			try {
				String value = changes.get("serverJar");
				if (value == null || value.isBlank()) {
					proposedServerJar = null;
				} else {
					Path configured = Path.of(value.trim());
					proposedServerJar = (configured.isAbsolute()
							? configured
							: proposedServerDirectory.resolve(configured)).toAbsolutePath().normalize();
					if (!Files.isRegularFile(proposedServerJar)) {
						errors.add("服务器 JAR 不存在：" + proposedServerJar.getFileName());
					} else if (!proposedServerJar.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
						errors.add("服务器 JAR 必须是 .jar 文件");
					}
				}
				if (proposedMode == RunMode.MANAGED && proposedServerJar == null) {
					errors.add("托管模式的服务器 JAR 不能为空");
				}
				recordChange(changed, "serverJar", serverJar, proposedServerJar, true);
			} catch (RuntimeException e) {
				errors.add("服务器 JAR 路径格式无效");
			}
		}

		Integer proposedMemory = memoryMb;
		if (changes.containsKey("memoryMb")) {
			try {
				proposedMemory = strictInteger(changes.get("memoryMb"), "Java 内存上限", 512, 65536);
				recordChange(changed, "memoryMb", memoryMb, proposedMemory, true);
				if (!proposedMemory.equals(memoryMb)) {
					warnings.add("将同步更新 MCDR config.yml 中 Minecraft 的 -Xms/-Xmx 参数，并备份原文件；需重启 MCDR 与 Minecraft 后生效");
				}
			} catch (IllegalArgumentException e) {
				errors.add(e.getMessage());
			}
		}

		if (changes.containsKey("minecraftVersion")) {
			String value = changes.get("minecraftVersion") == null ? "" : changes.get("minecraftVersion").trim();
			if (value.isEmpty() || value.length() > 32 || value.matches(".*\\s+.*")) {
				errors.add("Minecraft 版本不能为空且不能包含空白字符");
			} else {
				recordChange(changed, "minecraftVersion", minecraftVersion, value, true);
			}
		}
		if (changes.containsKey("uiLocale")) {
			String normalized = LocalizationManager.normalizeLocale(changes.get("uiLocale"));
			if (normalized.isBlank()) {
				errors.add("界面语言代码格式无效，例如 zh_cn、en_us 或自定义 locale");
			} else {
				recordChange(changed, "uiLocale", uiLocale, normalized, true);
			}
		}
		if (changes.containsKey("pythonCommand")) {
			String value = changes.get("pythonCommand") == null
					? ""
					: changes.get("pythonCommand").trim();
			if (value.length() > 512 || value.contains("\r") || value.contains("\n")) {
				errors.add("系统 Python 命令格式无效");
			} else {
				recordChange(changed, "pythonCommand", pythonCommand, value, true);
			}
		}
		if (changes.containsKey("instanceName")) {
			String value = changes.get("instanceName") == null ? "" : changes.get("instanceName").trim();
			if (value.isEmpty() || value.length() > 80) {
				errors.add("实例名称长度必须为 1-80 个字符");
			} else {
				recordChange(changed, "instanceName", instanceName, value, true);
			}
		}
		for (String field : List.of(
				"eulaAccepted", "autoStartServer", "trustedNetworkAdmin", "remoteLoginEnabled"
		)) {
			if (!changes.containsKey(field)) {
				continue;
			}
			try {
				boolean value = strictBoolean(changes.get(field));
				boolean current = switch (field) {
					case "eulaAccepted" -> eulaAccepted;
					case "autoStartServer" -> autoStartServer;
					case "trustedNetworkAdmin" -> trustedNetworkAdmin;
					default -> remoteLoginEnabled;
				};
				recordChange(changed, field, current, value, true);
				if (field.equals("trustedNetworkAdmin") && value && !current) {
					warnings.add("内网玩家加入时将自动获得 MCDR owner 权限与 Minecraft OP");
				}
				if (field.equals("remoteLoginEnabled") && value && !current) {
					warnings.add("外部用户登录将被开放，请确认所有启用账号、密码和 SSH 公钥均正确");
				}
			} catch (IllegalArgumentException e) {
				errors.add(e.getMessage());
			}
		}

		for (Map<String, Object> change : changed) {
			String field = String.valueOf(change.get("field"));
			if (Boolean.TRUE.equals(change.get("changed"))) {
				important |= IMPORTANT_FIELDS.contains(field);
				requiresRestart |= MANAGER_RESTART_FIELDS.contains(field);
				requiresServiceRestart |= SERVICE_RESTART_FIELDS.contains(field);
			}
		}

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("valid", errors.isEmpty());
		output.put("errors", errors);
		output.put("warnings", warnings);
		output.put("changes", changed.stream()
				.filter(item -> Boolean.TRUE.equals(item.get("changed")))
				.toList());
		output.put("important", important);
		output.put("requiresRestart", requiresRestart);
		output.put("requiresServiceRestart", requiresServiceRestart);
		return output;
	}

	private static void recordChange(
			List<Map<String, Object>> changed,
			String field,
			Object before,
			Object after,
			boolean allowed
	) {
		Map<String, Object> item = new LinkedHashMap<>();
		item.put("field", field);
		item.put("before", before);
		item.put("after", after);
		item.put("changed", allowed && !java.util.Objects.equals(
				before == null ? null : String.valueOf(before),
				after == null ? null : String.valueOf(after)
		));
		item.put("important", IMPORTANT_FIELDS.contains(field));
		changed.add(item);
	}

	private static int strictInteger(String value, String label, int min, int max) {
		int parsed;
		try {
			parsed = Integer.parseInt(String.valueOf(value).trim());
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(label + "必须为整数");
		}
		if (parsed < min || parsed > max) {
			throw new IllegalArgumentException(label + "必须在 " + min + "-" + max + " 之间");
		}
		return parsed;
	}

	private static boolean strictBoolean(String value) {
		String normalised = String.valueOf(value).trim().toLowerCase(java.util.Locale.ROOT);
		if (!normalised.equals("true") && !normalised.equals("false")) {
			throw new IllegalArgumentException("布尔配置值必须为 true 或 false");
		}
		return Boolean.parseBoolean(normalised);
	}

	synchronized void update(Map<String, String> changes) throws IOException {
		Map<String, Object> validation = validateChanges(changes);
		if (!Boolean.TRUE.equals(validation.get("valid"))) {
			@SuppressWarnings("unchecked")
			List<String> errors = (List<String>) validation.get("errors");
			throw new IllegalArgumentException(errors.isEmpty() ? "配置校验失败" : errors.get(0));
		}
		if (changes.containsKey("host") && !changes.get("host").isBlank()) {
			host = changes.get("host").trim();
		}
		if (changes.containsKey("port")) {
			port = clamp(parseInt(changes.get("port"), port), 1, 65535);
		}
		if (changes.containsKey("publicUrl")) {
			publicUrl = normalizePublicUrl(changes.get("publicUrl"));
		}
		if (changes.containsKey("bridgePort")) {
			bridgePort = clamp(parseInt(changes.get("bridgePort"), bridgePort), 1, 65535);
		}
		if (changes.containsKey("mode")) {
			mode = RunMode.parse(changes.get("mode"));
		}
		if (changes.containsKey("runtimeBackend")) {
			runtimeBackend = RuntimeBackend.parse(changes.get("runtimeBackend"));
		}
		if (changes.containsKey("workspaceDirectory")) {
			workspaceDirectory = path(changes.get("workspaceDirectory"), workspaceDirectory);
		}
		if (changes.containsKey("serverDirectory")) {
			serverDirectory = path(changes.get("serverDirectory"), serverDirectory);
		}
		if (changes.containsKey("serverJar")) {
			String value = changes.get("serverJar");
			if (value == null || value.isBlank()) {
				serverJar = null;
			} else {
				Path configured = Path.of(value.trim());
				serverJar = (configured.isAbsolute() ? configured : serverDirectory.resolve(configured))
						.toAbsolutePath()
						.normalize();
			}
		}
		if (changes.containsKey("pythonCommand")) {
			pythonCommand = changes.get("pythonCommand");
		}
		if (changes.containsKey("memoryMb")) {
			memoryMb = clamp(parseInt(changes.get("memoryMb"), memoryMb), 512, 65536);
		}
		if (changes.containsKey("minecraftVersion")) {
			minecraftVersion = changes.get("minecraftVersion");
		}
		if (changes.containsKey("uiLocale")) {
			String normalized = LocalizationManager.normalizeLocale(changes.get("uiLocale"));
			if (!normalized.isBlank()) {
				uiLocale = normalized;
			}
		}
		if (changes.containsKey("eulaAccepted")) {
			eulaAccepted = Boolean.parseBoolean(changes.get("eulaAccepted"));
		}
		if (changes.containsKey("autoStartServer")) {
			autoStartServer = Boolean.parseBoolean(changes.get("autoStartServer"));
		}
		if (changes.containsKey("trustedNetworkAdmin")) {
			trustedNetworkAdmin = Boolean.parseBoolean(changes.get("trustedNetworkAdmin"));
		}
		if (changes.containsKey("remoteLoginEnabled")) {
			remoteLoginEnabled = Boolean.parseBoolean(changes.get("remoteLoginEnabled"));
		}
		if (changes.containsKey("instanceName") && !changes.get("instanceName").isBlank()) {
			instanceName = changes.get("instanceName").trim();
		}
		save();
	}

	synchronized void setAuthPassword(String username, String password) throws IOException {
		byte[] salt = new byte[16];
		new SecureRandom().nextBytes(salt);
		byte[] hash = passwordHash(password, salt, authPasswordIterations);
		authUsername = username.trim();
		authPasswordSalt = Base64.getEncoder().encodeToString(salt);
		authPasswordHash = Base64.getEncoder().encodeToString(hash);
		save();
	}

	boolean verifyPassword(String username, String password) {
		if (!remoteAuthConfigured() || username == null || password == null) {
			return false;
		}
		if (!MessageDigest.isEqual(
				authUsername.getBytes(StandardCharsets.UTF_8),
				username.trim().getBytes(StandardCharsets.UTF_8))) {
			return false;
		}
		try {
			byte[] salt = Base64.getDecoder().decode(authPasswordSalt);
			byte[] expected = Base64.getDecoder().decode(authPasswordHash);
			byte[] actual = passwordHash(password, salt, authPasswordIterations);
			return MessageDigest.isEqual(expected, actual);
		} catch (RuntimeException e) {
			return false;
		}
	}

	synchronized void acceptEula() throws IOException {
		eulaAccepted = true;
		save();
	}

	synchronized boolean refreshEulaFromFile() throws IOException {
		if (eulaAccepted) {
			return true;
		}
		if (!readEulaAcceptance(serverDirectory)) {
			return false;
		}
		eulaAccepted = true;
		save();
		return true;
	}

	synchronized void setServerJar(Path jar) throws IOException {
		serverJar = jar.toAbsolutePath().normalize();
		save();
	}

	synchronized Map<String, Object> json() {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("host", host);
		output.put("port", port);
		output.put("publicUrl", publicUrl());
		output.put("bridgePort", bridgePort);
		output.put("mode", mode.name());
		output.put("runtimeBackend", runtimeBackend.name());
		output.put("workspaceDirectory", workspaceDirectory.toString());
		output.put("sharedRuntimeDirectory", sharedRuntimeDirectory.toString());
		output.put("serverDirectory", serverDirectory.toString());
		output.put("serverJar", serverJar == null ? null : serverJar.toString());
		output.put("pythonCommand", pythonCommand);
		output.put("memoryMb", memoryMb);
		output.put("minecraftVersion", minecraftVersion);
		output.put("uiLocale", uiLocale);
		output.put("eulaAccepted", eulaAccepted);
		output.put("autoStartServer", autoStartServer);
		output.put("trustedNetworkAdmin", trustedNetworkAdmin);
		output.put("remoteLoginEnabled", remoteLoginEnabled);
		output.put("instanceName", instanceName);
		output.put("instanceId", instanceId);
		return output;
	}

	synchronized void save() throws IOException {
		Path parent = path.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Properties properties = new Properties();
		properties.setProperty("host", host);
		properties.setProperty("port", Integer.toString(port));
		properties.setProperty("publicUrl", publicUrl);
		properties.setProperty("token", token);
		properties.setProperty("bridgePort", Integer.toString(bridgePort));
		properties.setProperty("bridgeToken", bridgeToken);
		properties.setProperty("mode", mode.name());
		properties.setProperty("runtimeBackend", runtimeBackend.name());
		properties.setProperty("workspaceDirectory", workspaceDirectory.toString());
		properties.setProperty("sharedRuntimeDirectory", sharedRuntimeDirectory.toString());
		properties.setProperty("serverDirectory", serverDirectory.toString());
		properties.setProperty("serverJar", serverJar == null ? "" : serverJar.toString());
		properties.setProperty("pythonCommand", pythonCommand);
		properties.setProperty("memoryMb", Integer.toString(memoryMb));
		properties.setProperty("minecraftVersion", minecraftVersion);
		properties.setProperty("uiLocale", uiLocale);
		properties.setProperty("eulaAccepted", Boolean.toString(eulaAccepted));
		properties.setProperty("autoStartServer", Boolean.toString(autoStartServer));
		properties.setProperty("trustedNetworkAdmin", Boolean.toString(trustedNetworkAdmin));
		properties.setProperty("remoteLoginEnabled", Boolean.toString(remoteLoginEnabled));
		properties.setProperty("instanceName", instanceName);
		properties.setProperty("instanceId", instanceId);
		properties.setProperty("controlMode", Boolean.toString(controlMode));
		properties.setProperty("controlChild", Boolean.toString(controlChild));
		properties.setProperty("authUsername", authUsername);
		properties.setProperty("authPasswordSalt", authPasswordSalt);
		properties.setProperty("authPasswordHash", authPasswordHash);
		properties.setProperty("authPasswordIterations", Integer.toString(authPasswordIterations));
		Path temp = path.resolveSibling(path.getFileName() + ".tmp");
		try (OutputStream output = Files.newOutputStream(temp)) {
			properties.store(output, "PrimeBackup Porting manager");
		}
		Files.move(temp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
	}

	private static Path discoverServerDirectory(Path home) {
		Path current = Path.of("").toAbsolutePath().normalize();
		Path homeServer = home.resolve("server").toAbsolutePath().normalize();
		for (Path candidate : new Path[]{current, homeServer, home.toAbsolutePath().normalize()}) {
			if (Files.isDirectory(candidate) && looksLikeServerDirectory(candidate)) {
				return candidate;
			}
		}
		return homeServer;
	}

	private static boolean looksLikeServerDirectory(Path directory) {
		for (String marker : new String[]{"server.properties", "eula.txt", "world", "mods"}) {
			if (Files.exists(directory.resolve(marker))) {
				return true;
			}
		}
		return discoverServerJar(directory) != null;
	}

	static Path discoverServerJar(Path serverDirectory) {
		if (serverDirectory == null || !Files.isDirectory(serverDirectory)) {
			return null;
		}
		try (var stream = Files.list(serverDirectory)) {
			return stream
					.filter(Files::isRegularFile)
					.filter(path -> path.getFileName().toString().endsWith(".jar"))
					.filter(path -> {
						String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
						return name.startsWith("fabric-server")
								&& !name.contains("installer");
					})
					.findFirst()
					.orElse(null);
		} catch (IOException ignored) {
			return null;
		}
	}

	private static int integer(Properties properties, String key, int fallback, int min, int max) {
		return clamp(parseInt(properties.getProperty(key), fallback), min, max);
	}

	private static int parseInt(String value, int fallback) {
		try {
			return Integer.parseInt(value);
		} catch (Exception ignored) {
			return fallback;
		}
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	private static boolean bool(Properties properties, String key, boolean fallback) {
		String value = properties.getProperty(key);
		return value == null ? fallback : Boolean.parseBoolean(value);
	}

	private static boolean readEulaAcceptance(Path serverDirectory) {
		if (serverDirectory == null) {
			return false;
		}
		Path eula = serverDirectory.resolve("eula.txt");
		if (!Files.isRegularFile(eula)) {
			return false;
		}
		try {
			for (String line : Files.readAllLines(eula, StandardCharsets.UTF_8)) {
				String value = line.trim();
				if (value.startsWith("#") || !value.contains("=")) {
					continue;
				}
				String[] parts = value.split("=", 2);
				if (parts[0].trim().equalsIgnoreCase("eula")
						&& parts[1].trim().equalsIgnoreCase("true")) {
					return true;
				}
			}
		} catch (IOException ignored) {
		}
		return false;
	}

	private static byte[] passwordHash(String password, byte[] salt, int iterations) {
		try {
			PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
			return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
		} catch (Exception e) {
			throw new IllegalStateException("PBKDF2 is unavailable", e);
		}
	}

	private static Path path(String configured, Path fallback) {
		if (configured == null || configured.isBlank()) {
			return fallback == null ? null : fallback.toAbsolutePath().normalize();
		}
		return Path.of(configured).toAbsolutePath().normalize();
	}

	private static String normalizePublicUrl(String configured) {
		if (configured == null || configured.isBlank()) {
			return "";
		}
		String value = configured.trim();
		if (!value.contains("://")) {
			value = "http://" + value;
		}
		URI uri = URI.create(value);
		if (uri.getScheme() == null
				|| (!uri.getScheme().equalsIgnoreCase("http") && !uri.getScheme().equalsIgnoreCase("https"))
				|| uri.getHost() == null
				|| (uri.getPath() != null && !uri.getPath().isBlank() && !uri.getPath().equals("/"))) {
			throw new IllegalArgumentException("publicUrl must be an HTTP(S) origin such as http://192.168.1.10:25580/");
		}
		return uri.getScheme().toLowerCase() + "://" + uri.getRawAuthority() + "/";
	}

	private static String randomToken() {
		byte[] bytes = new byte[24];
		new SecureRandom().nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}
}


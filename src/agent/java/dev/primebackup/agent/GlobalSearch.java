/*
 * PrimeBackup Porting - Read-only global search across instances, configuration, players, permissions, worlds, and backups.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

final class GlobalSearch {
	private static final List<String> GROUP_ORDER = List.of(
			"servers", "config", "players", "permissions", "worlds", "backups", "mods", "plugins"
	);
	private static final Map<String, String> GROUP_TITLES = Map.of(
			"servers", "服务器与实例",
			"config", "配置",
			"players", "玩家",
			"permissions", "权限",
			"worlds", "存档与世界",
			"backups", "备份快照",
			"mods", "Fabric Mod",
			"plugins", "MCDR 插件"
	);
	private static final Map<String, String> SCOPE_ALIASES = Map.ofEntries(
			Map.entry("all", ""),
			Map.entry("servers", "servers"),
			Map.entry("server", "servers"),
			Map.entry("instances", "servers"),
			Map.entry("instance", "servers"),
			Map.entry("服务器", "servers"),
			Map.entry("实例", "servers"),
			Map.entry("config", "config"),
			Map.entry("settings", "pages"),
			Map.entry("配置", "config"),
			Map.entry("players", "players"),
			Map.entry("player", "players"),
			Map.entry("玩家", "players"),
			Map.entry("permissions", "permissions"),
			Map.entry("permission", "permissions"),
			Map.entry("权限", "permissions"),
			Map.entry("worlds", "worlds"),
			Map.entry("world", "worlds"),
			Map.entry("saves", "worlds"),
			Map.entry("世界", "worlds"),
			Map.entry("存档", "worlds"),
			Map.entry("backups", "backups"),
			Map.entry("backup", "backups"),
			Map.entry("snapshots", "backups"),
			Map.entry("备份", "backups"),
			Map.entry("mods", "mods"),
			Map.entry("mod", "mods"),
			Map.entry("模组", "mods"),
			Map.entry("plugins", "plugins"),
			Map.entry("plugin", "plugins"),
			Map.entry("插件", "plugins"),
			Map.entry("commands", "commands"),
			Map.entry("command", "commands"),
			Map.entry("命令", "commands"),
			Map.entry("pages", "pages"),
			Map.entry("page", "pages"),
			Map.entry("功能", "pages"),
			Map.entry("页面", "pages")
	);
	private static final Map<String, String> CONFIG_LABELS = Map.ofEntries(
			Map.entry("motd", "服务器 MOTD"),
			Map.entry("difficulty", "难度"),
			Map.entry("gamemode", "默认游戏模式"),
			Map.entry("max-players", "最大玩家数"),
			Map.entry("view-distance", "视距"),
			Map.entry("simulation-distance", "模拟距离"),
			Map.entry("spawn-protection", "出生点保护半径"),
			Map.entry("server-port", "Minecraft 端口"),
			Map.entry("server-ip", "服务端监听地址"),
			Map.entry("level-name", "世界目录名"),
			Map.entry("level-seed", "世界种子"),
			Map.entry("pause-when-empty-seconds", "空服暂停时间"),
			Map.entry("online-mode", "正版验证"),
			Map.entry("white-list", "白名单"),
			Map.entry("enforce-whitelist", "强制白名单"),
			Map.entry("pvp", "玩家对战"),
			Map.entry("allow-flight", "允许飞行"),
			Map.entry("hardcore", "极限模式"),
			Map.entry("accepts-transfers", "允许跨服 Transfer"),
			Map.entry("enable-rcon", "启用 RCON"),
			Map.entry("rcon.port", "RCON 端口"),
			Map.entry("rcon.password", "RCON 密码"),
			Map.entry("enable-status", "启用状态查询"),
			Map.entry("hide-online-players", "隐藏在线玩家"),
			Map.entry("require-resource-pack", "强制资源包"),
			Map.entry("resource-pack", "资源包地址")
	);

	private GlobalSearch() {
	}

	static final class InstanceDescriptor {
		String id = "";
		String name = "";
		String role = "custom";
		String description = "";
		boolean primary;
		Path serverDirectory;
		Path workspaceDirectory;
		int gamePort;
		int managerPort;
		int bridgePort;
		String state = "stopped";
		boolean minecraftOnline;
		boolean mcdrOnline;
		String relativeServerDirectory = ".";
	}

	private static final class Candidate {
		String id;
		String type;
		String group;
		String title;
		String subtitle;
		String badge;
		String icon;
		String instanceId;
		String instanceName;
		Map<String, Object> action;
		List<String> keywords;
		int score;
	}

	static Map<String, Object> search(
			Path initialRoot,
			List<InstanceDescriptor> instances,
			String rawQuery,
			String rawScope,
			int limit
	) {
		long startedAt = System.nanoTime();
		ParsedQuery parsed = parseQuery(rawQuery, rawScope);
		String query = parsed.query;
		String scope = parsed.scope;
		List<String> tokens = query.isBlank()
				? List.of()
				: List.of(query.toLowerCase(Locale.ROOT).trim().split("\\s+"));
		int safeLimit = Math.max(1, Math.min(limit, 200));
		List<Candidate> candidates = new ArrayList<>();

		if (!tokens.isEmpty() && !scope.equals("commands") && !scope.equals("pages")) {
			if (scope.isBlank() || scope.equals("servers")) {
				collectInstances(candidates, instances);
			}
			if (scope.isBlank() || scope.equals("config")) {
				collectConfigs(candidates, initialRoot, instances);
			}
			if (scope.isBlank() || scope.equals("players")) {
				collectPlayers(candidates, initialRoot, instances, false);
			}
			if (scope.isBlank() || scope.equals("permissions")) {
				collectPlayers(candidates, initialRoot, instances, true);
			}
			if (scope.isBlank() || scope.equals("worlds")) {
				collectWorlds(candidates, initialRoot, instances);
			}
			if (scope.isBlank() || scope.equals("backups")) {
				collectBackups(candidates, initialRoot, instances);
			}
			if (scope.isBlank() || scope.equals("mods")) {
				collectMods(candidates, initialRoot, instances);
			}
			if (scope.isBlank() || scope.equals("plugins")) {
				collectPlugins(candidates, initialRoot, instances);
			}
		}

		for (Candidate candidate : candidates) {
			candidate.score = score(candidate, tokens, query);
		}
		List<Candidate> filtered = candidates.stream()
				.filter(candidate -> candidate.score > 0)
				.sorted(Comparator
						.comparingInt((Candidate candidate) -> -candidate.score)
						.thenComparing(candidate -> candidate.title.toLowerCase(Locale.ROOT))
						.thenComparing(candidate -> candidate.instanceName.toLowerCase(Locale.ROOT)))
				.toList();
		boolean truncated = filtered.size() > safeLimit;
		List<Candidate> selected = truncated ? filtered.subList(0, safeLimit) : filtered;

		Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
		for (String group : GROUP_ORDER) grouped.put(group, new ArrayList<>());
		List<Map<String, Object>> flat = new ArrayList<>();
		for (Candidate candidate : selected) {
			Map<String, Object> item = toMap(candidate);
			grouped.computeIfAbsent(candidate.group, key -> new ArrayList<>()).add(item);
			flat.add(item);
		}
		List<Map<String, Object>> groups = new ArrayList<>();
		for (String group : GROUP_ORDER) {
			List<Map<String, Object>> items = grouped.get(group);
			if (items == null || items.isEmpty()) continue;
			Map<String, Object> groupMap = new LinkedHashMap<>();
			groupMap.put("id", group);
			groupMap.put("title", GROUP_TITLES.getOrDefault(group, group));
			groupMap.put("items", items);
			groups.add(groupMap);
		}

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("query", query);
		output.put("scope", scope);
		output.put("groups", groups);
		output.put("items", flat);
		output.put("total", filtered.size());
		output.put("truncated", truncated);
		output.put("tookMs", Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L));
		return output;
	}

	private static ParsedQuery parseQuery(String rawQuery, String rawScope) {
		String scope = normalizeScope(rawScope);
		String query = rawQuery == null ? "" : rawQuery.trim();
		if (query.startsWith(">")) {
			query = query.substring(1).trim();
			if (scope.isBlank() && !query.isBlank()) {
				int space = query.indexOf(' ');
				String first = (space < 0 ? query : query.substring(0, space)).trim();
				String mapped = normalizeScope(first);
				if (!mapped.isBlank()) {
					scope = mapped;
					query = space < 0 ? "" : query.substring(space + 1).trim();
				} else {
					scope = "commands";
				}
			}
		}
		return new ParsedQuery(scope, query);
	}

	private static String normalizeScope(String raw) {
		String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
		if (value.startsWith(">")) value = value.substring(1).trim();
		if (value.isBlank()) return "";
		String mapped = SCOPE_ALIASES.get(value);
		return mapped == null ? "" : mapped;
	}

	private static int score(Candidate candidate, List<String> tokens, String query) {
		if (tokens.isEmpty()) return 0;
		String title = candidate.title == null ? "" : candidate.title.toLowerCase(Locale.ROOT);
		StringBuilder haystackBuilder = new StringBuilder(title)
				.append(' ')
				.append(candidate.subtitle == null ? "" : candidate.subtitle.toLowerCase(Locale.ROOT))
				.append(' ')
				.append(candidate.instanceName == null ? "" : candidate.instanceName.toLowerCase(Locale.ROOT));
		if (candidate.keywords != null) {
			for (String keyword : candidate.keywords) {
				if (keyword != null) haystackBuilder.append(' ').append(keyword.toLowerCase(Locale.ROOT));
			}
		}
		String haystack = haystackBuilder.toString();
		for (String token : tokens) {
			if (!haystack.contains(token)) return 0;
		}
		int result = 20;
		String normalizedQuery = query.toLowerCase(Locale.ROOT).trim();
		if (title.equals(normalizedQuery)) result += 200;
		else if (title.startsWith(normalizedQuery)) result += 100;
		else if (title.contains(normalizedQuery)) result += 60;
		if (candidate.group.equals("servers")) result += 15;
		if (candidate.group.equals("players") || candidate.group.equals("permissions")) result += 5;
		return result;
	}

	private static void collectInstances(List<Candidate> candidates, List<InstanceDescriptor> instances) {
		for (InstanceDescriptor instance : instances) {
			String state = stateLabel(instance);
			Candidate candidate = candidate(
					"instance:" + instance.id,
					"instance",
					"servers",
					instance.name + (instance.primary ? "（主服）" : ""),
					instance.id + " · " + roleLabel(instance.role) + " · 端口 " + instance.gamePort
							+ (state.isBlank() ? "" : " · " + state),
					instance.primary ? "主服" : "实例",
					"server",
					instance
			);
			candidate.keywords = List.of(
					instance.id,
					instance.name,
					instance.role == null ? "" : instance.role,
					roleLabel(instance.role),
					instance.description == null ? "" : instance.description,
					Integer.toString(instance.gamePort),
					Integer.toString(instance.managerPort),
					Integer.toString(instance.bridgePort),
					instance.relativeServerDirectory == null ? "" : instance.relativeServerDirectory
			);
			candidate.action = action("navigate", "instance-manage", instance, null, instance.name);
			candidates.add(candidate);
		}
	}

	private static void collectConfigs(
			List<Candidate> candidates,
			Path initialRoot,
			List<InstanceDescriptor> instances
	) {
		for (InstanceDescriptor instance : instances) {
			Properties properties = loadProperties(instance.serverDirectory.resolve("server.properties"));
			List<String> keys = properties.stringPropertyNames().stream().sorted().toList();
			for (String key : keys) {
				String rawValue = safe(properties.getProperty(key));
				boolean masked = sensitiveConfig(key);
				String displayValue = masked ? "已隐藏（请在实例设置中查看）" : rawValue;
				String label = CONFIG_LABELS.getOrDefault(key, key);
				Candidate candidate = candidate(
						"config:" + instance.id + ":" + key,
						"config",
						"config",
						label,
						instance.name + " · " + key + " = " + displayValue,
						"配置",
						"settings-2",
						instance
				);
				candidate.keywords = List.of(label, key, masked ? "" : rawValue, "server.properties");
				candidate.action = action(
						"navigate",
						"instance-manage",
						instance,
						instanceDetailTabForConfig(key),
						key
				);
				candidates.add(candidate);
			}
			addRuntimeConfigCandidate(
					candidates,
					instance,
					"manager.port",
					"控制中心代理端口",
					"Manager 端口",
					Integer.toString(instance.managerPort),
					"general"
			);
			addRuntimeConfigCandidate(
					candidates,
					instance,
					"bridge.port",
					"MCDR Bridge 端口",
					"Bridge 端口",
					Integer.toString(instance.bridgePort),
					"network"
			);
		}
	}

	private static void addRuntimeConfigCandidate(
			List<Candidate> candidates,
			InstanceDescriptor instance,
			String key,
			String label,
			String shortLabel,
			String value,
			String detailTab
	) {
		Candidate candidate = candidate(
				"config:" + instance.id + ":" + key,
				"config",
				"config",
				label,
				instance.name + " · " + shortLabel + " = " + value,
				"配置",
				"settings-2",
				instance
		);
		candidate.keywords = List.of(label, shortLabel, key, value);
		candidate.action = action("navigate", "instance-manage", instance, detailTab, key);
		candidates.add(candidate);
	}

	private static void collectPlayers(
			List<Candidate> candidates,
			Path initialRoot,
			List<InstanceDescriptor> instances,
			boolean permissionsOnly
	) {
		for (InstanceDescriptor instance : instances) {
			Map<String, Map<String, Object>> players = loadPlayers(instance);
			for (Map<String, Object> player : players.values()) {
				String name = safe(player.get("name"));
				if (name.isBlank()) continue;
				String uuid = safe(player.get("uuid"));
				String permission = safe(player.get("mcdrPermission"));
				List<String> flags = new ArrayList<>();
				if (Boolean.TRUE.equals(player.get("whitelist"))) flags.add("白名单");
				if (Boolean.TRUE.equals(player.get("operator"))) flags.add("OP");
				if (Boolean.TRUE.equals(player.get("banned"))) flags.add("封禁");
				if (!permission.isBlank()) flags.add("MCDR " + permission);
				if (!permissionsOnly) {
					String subtitle = instance.name
							+ (flags.isEmpty() ? " · 已记录玩家" : " · " + String.join(" · ", flags))
							+ (uuid.isBlank() ? "" : " · " + uuid);
					Candidate candidate = candidate(
							"player:" + instance.id + ":" + name.toLowerCase(Locale.ROOT),
							"player",
							"players",
							name,
							subtitle,
							"玩家",
							"user",
							instance
					);
					candidate.keywords = List.of(
							name,
							uuid,
							permission,
							"玩家",
							"白名单",
							"whitelist",
							"op",
							"管理员",
							"封禁",
							"ban",
							"权限",
							"permission"
					);
					candidate.action = action("navigate", "players", instance, null, name);
					candidates.add(candidate);
				}
				if (!permission.isBlank()) {
					Candidate permissionCandidate = candidate(
							"permission:" + instance.id + ":" + name.toLowerCase(Locale.ROOT),
							"permission",
							"permissions",
							name,
							instance.name + " · MCDR 权限等级：" + permission,
							"MCDR " + permission,
							"shield-check",
							instance
					);
					permissionCandidate.keywords = List.of(name, uuid, permission, "MCDR", "权限", "permission");
					permissionCandidate.action = action("navigate", "permissions", instance, null, name);
					candidates.add(permissionCandidate);
				}
			}
			Path permissionsFile = instance.workspaceDirectory.resolve("mcdr").resolve("permissions.yml");
			String defaultLevel = readDefaultPermission(permissionsFile);
			Candidate defaultCandidate = candidate(
					"permission-default:" + instance.id,
					"permission",
					"permissions",
					instance.name + " · 默认权限等级",
					"未单独配置的玩家默认使用 MCDR " + defaultLevel + " 权限",
					"默认 " + defaultLevel,
					"shield-check",
					instance
			);
			defaultCandidate.keywords = List.of("default", "默认", "权限", "permission", defaultLevel);
			defaultCandidate.action = action("navigate", "permissions", instance, null, "default");
			candidates.add(defaultCandidate);
		}
	}

	private static void collectWorlds(
			List<Candidate> candidates,
			Path initialRoot,
			List<InstanceDescriptor> instances
	) {
		for (InstanceDescriptor instance : instances) {
			Properties properties = loadProperties(instance.serverDirectory.resolve("server.properties"));
			String configured = safe(properties.getProperty("level-name", "world"));
			if (configured.isBlank()) configured = "world";
			Set<String> names = new LinkedHashSet<>();
			names.add(configured);
			try (Stream<Path> stream = Files.list(instance.serverDirectory)) {
				stream.filter(Files::isDirectory)
						.filter(path -> Files.isRegularFile(path.resolve("level.dat"))
								|| Files.isDirectory(path.resolve("region")))
						.forEach(path -> names.add(path.getFileName().toString()));
			} catch (IOException ignored) {
			}
			for (String name : names) {
				Path worldPath = instance.serverDirectory.resolve(name).normalize();
				boolean exists = Files.isDirectory(worldPath);
				Candidate candidate = candidate(
						"world:" + instance.id + ":" + name,
						"world",
						"worlds",
						name,
						instance.name + " · 世界目录 · " + (exists ? "存在" : "尚未生成")
								+ " · " + relative(initialRoot, worldPath),
						"存档",
						"map",
						instance
				);
				candidate.keywords = List.of(name, configured, "world", "世界", "存档", "地图", "level-name");
				candidate.action = action("navigate", "instance-manage", instance, "storage", name);
				candidates.add(candidate);
			}
		}
	}

	private static void collectBackups(
			List<Candidate> candidates,
			Path initialRoot,
			List<InstanceDescriptor> instances
	) {
		for (InstanceDescriptor instance : instances) {
			if (!PluginAvailability.primeBackupEnabled(instance.workspaceDirectory)) continue;
			Path database = instance.serverDirectory.resolve("pb_files").resolve("prime_backup.db");
			BackupDatabase.Result result = BackupDatabase.read(database, 300);
			if (!result.available()) continue;
			for (Map<String, Object> backup : result.backups()) {
				long id = backup.get("id") instanceof Number number ? number.longValue() : 0L;
				String comment = safe(backup.get("comment"));
				String creator = safe(backup.get("creator"));
				String date = safe(backup.get("date"));
				long fileCount = backup.get("fileCount") instanceof Number number ? number.longValue() : 0L;
				long rawSize = backup.get("rawSize") instanceof Number number ? number.longValue() : 0L;
				String title = "#" + id + (comment.isBlank() ? "" : " · " + comment);
				String subtitle = instance.name + " · " + date
						+ (creator.isBlank() ? "" : " · " + creator)
						+ " · " + fileCount + " 个文件 · " + formatBytes(rawSize);
				Candidate candidate = candidate(
						"backup:" + instance.id + ":" + id,
						"backup",
						"backups",
						title,
						subtitle,
						"#" + id,
						"archive-restore",
						instance
				);
				candidate.keywords = List.of(
						"#" + id,
						Long.toString(id),
						comment,
						creator,
						date,
						"备份",
						"快照",
						"backup",
						"snapshot",
						JsonValue.toText(backup.get("tags"))
				);
				candidate.action = action("navigate", "backups", instance, null, "#" + id);
				candidates.add(candidate);
			}
		}
	}

	private static void collectMods(
			List<Candidate> candidates,
			Path initialRoot,
			List<InstanceDescriptor> instances
	) {
		for (InstanceDescriptor instance : instances) {
			Path mods = instance.serverDirectory.resolve("mods");
			if (!Files.isDirectory(mods)) continue;
			try (Stream<Path> stream = Files.list(mods)) {
				stream.filter(Files::isRegularFile)
						.filter(path -> {
							String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
							return lower.endsWith(".jar") || lower.endsWith(".jar.disabled");
						})
						.sorted(Comparator.comparing(path -> path.getFileName().toString().toLowerCase(Locale.ROOT)))
						.forEach(path -> {
							String fileName = path.getFileName().toString();
							boolean disabled = fileName.toLowerCase(Locale.ROOT).endsWith(".disabled");
							String displayName = disabled
									? fileName.substring(0, fileName.length() - ".disabled".length())
									: fileName;
							Candidate candidate = candidate(
									"mod:" + instance.id + ":" + fileName.toLowerCase(Locale.ROOT),
									"mod",
									"mods",
									displayName,
									instance.name + " · Fabric Mod · " + (disabled ? "已禁用" : "已启用"),
									"Mod",
									"package",
									instance
							);
							candidate.keywords = List.of(fileName, displayName, "fabric", "mod", "模组");
							candidate.action = action("navigate", "mods", instance, null, displayName);
							candidates.add(candidate);
						});
			} catch (IOException ignored) {
			}
		}
	}

	private static void collectPlugins(
			List<Candidate> candidates,
			Path initialRoot,
			List<InstanceDescriptor> instances
	) {
		for (InstanceDescriptor instance : instances) {
			Path plugins = instance.workspaceDirectory.resolve("mcdr").resolve("plugins");
			if (!Files.isDirectory(plugins)) continue;
			try (Stream<Path> stream = Files.list(plugins)) {
				stream.filter(path -> !path.getFileName().toString().startsWith("."))
						.filter(path -> !path.getFileName().toString().equals("__pycache__"))
						.sorted(Comparator.comparing(path -> path.getFileName().toString().toLowerCase(Locale.ROOT)))
						.forEach(path -> {
							String name = path.getFileName().toString();
							boolean directory = Files.isDirectory(path);
							Candidate candidate = candidate(
									"plugin:" + instance.id + ":" + name.toLowerCase(Locale.ROOT),
									"plugin",
									"plugins",
									name,
									instance.name + " · MCDR 插件 · " + (directory ? "目录" : "文件"),
									"插件",
									"blocks",
									instance
							);
							candidate.keywords = List.of(name, "mcdr", "plugin", "插件");
							candidate.action = action("navigate", "plugins", instance, null, name);
							candidates.add(candidate);
						});
			} catch (IOException ignored) {
			}
		}
	}

	private static Map<String, Map<String, Object>> loadPlayers(InstanceDescriptor instance) {
		Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
		readPlayerArray(
				instance.serverDirectory.resolve("whitelist.json"),
				byName,
				"whitelist"
		);
		readPlayerArray(
				instance.serverDirectory.resolve("ops.json"),
				byName,
				"operator"
		);
		readPlayerArray(
				instance.serverDirectory.resolve("banned-players.json"),
				byName,
				"banned"
		);
		readUserCache(instance.serverDirectory.resolve("usercache.json"), byName);
		Path permissionsFile = instance.workspaceDirectory.resolve("mcdr").resolve("permissions.yml");
		if (Files.isRegularFile(permissionsFile)) {
			try {
				McdrPermissions.Snapshot permissions = McdrPermissions.read(permissionsFile);
				for (Map.Entry<String, String> entry : permissions.players.entrySet()) {
					String name = entry.getKey();
					String level = entry.getValue();
					if (name.isBlank() || level.isBlank()) continue;
					Map<String, Object> player = byName.computeIfAbsent(
							name.toLowerCase(Locale.ROOT),
							key -> newPlayer(name)
					);
					player.put("mcdrPermission", level);
					player.put("name", name);
				}
			} catch (IOException ignored) {
			}
		}
		return byName;
	}

	private static Map<String, Object> newPlayer(String name) {
		Map<String, Object> player = new LinkedHashMap<>();
		player.put("name", name);
		player.put("uuid", "");
		player.put("whitelist", false);
		player.put("operator", false);
		player.put("banned", false);
		player.put("mcdrPermission", "");
		return player;
	}

	private static void readPlayerArray(
			Path file,
			Map<String, Map<String, Object>> byName,
			String flag
	) {
		if (!Files.isRegularFile(file)) return;
		try {
			JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
			if (!parsed.isJsonArray()) return;
			for (JsonElement element : parsed.getAsJsonArray()) {
				if (!element.isJsonObject()) continue;
				JsonObject entry = element.getAsJsonObject();
				String name = jsonString(entry, "name");
				if (name.isBlank()) continue;
				Map<String, Object> player = byName.computeIfAbsent(
						name.toLowerCase(Locale.ROOT),
						key -> newPlayer(name)
				);
				String uuid = jsonString(entry, "uuid");
				if (!uuid.isBlank()) player.put("uuid", uuid);
				player.put(flag, true);
				player.put("name", name);
			}
		} catch (Exception ignored) {
		}
	}

	private static void readUserCache(Path file, Map<String, Map<String, Object>> byName) {
		if (!Files.isRegularFile(file)) return;
		try {
			JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
			if (!parsed.isJsonArray()) return;
			for (JsonElement element : parsed.getAsJsonArray()) {
				if (!element.isJsonObject()) continue;
				JsonObject entry = element.getAsJsonObject();
				String name = jsonString(entry, "name");
				if (name.isBlank()) continue;
				Map<String, Object> player = byName.computeIfAbsent(
						name.toLowerCase(Locale.ROOT),
						key -> newPlayer(name)
				);
				String uuid = jsonString(entry, "uuid");
				if (safe(player.get("uuid")).isBlank() && !uuid.isBlank()) {
					player.put("uuid", uuid);
				}
			}
		} catch (Exception ignored) {
		}
	}

	private static String readDefaultPermission(Path file) {
		if (!Files.isRegularFile(file)) return "user";
		try {
			return McdrPermissions.read(file).defaultLevel;
		} catch (IOException ignored) {
		}
		return "user";
	}

	private static Candidate candidate(
			String id,
			String type,
			String group,
			String title,
			String subtitle,
			String badge,
			String icon,
			InstanceDescriptor instance
	) {
		Candidate candidate = new Candidate();
		candidate.id = id;
		candidate.type = type;
		candidate.group = group;
		candidate.title = safe(title);
		candidate.subtitle = safe(subtitle);
		candidate.badge = safe(badge);
		candidate.icon = safe(icon);
		candidate.instanceId = instance == null ? "" : instance.id;
		candidate.instanceName = instance == null ? "" : instance.name;
		return candidate;
	}

	private static Map<String, Object> action(
			String kind,
			String view,
			InstanceDescriptor instance,
			String detailTab,
			String query
	) {
		Map<String, Object> action = new LinkedHashMap<>();
		action.put("kind", kind);
		action.put("view", view);
		if (instance != null) action.put("instanceId", instance.id);
		if (detailTab != null && !detailTab.isBlank()) action.put("detailTab", detailTab);
		if (query != null && !query.isBlank()) action.put("query", query);
		return action;
	}

	private static Map<String, Object> toMap(Candidate candidate) {
		Map<String, Object> item = new LinkedHashMap<>();
		item.put("id", candidate.id);
		item.put("type", candidate.type);
		item.put("group", candidate.group);
		item.put("title", candidate.title);
		item.put("subtitle", candidate.subtitle);
		item.put("badge", candidate.badge);
		item.put("icon", candidate.icon);
		item.put("instanceId", candidate.instanceId);
		item.put("instanceName", candidate.instanceName);
		item.put("action", candidate.action == null ? Map.of() : candidate.action);
		return item;
	}

	private static Properties loadProperties(Path file) {
		Properties properties = new Properties();
		if (!Files.isRegularFile(file)) return properties;
		try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			properties.load(reader);
		} catch (Exception ignored) {
		}
		return properties;
	}

	private static boolean sensitiveConfig(String key) {
		String lower = key.toLowerCase(Locale.ROOT);
		return lower.contains("password")
				|| lower.contains("secret")
				|| lower.contains("token")
				|| lower.contains("seed");
	}

	private static String instanceDetailTabForConfig(String key) {
		String lower = key.toLowerCase(Locale.ROOT);
		if (lower.equals("server-port") || lower.equals("server-ip") || lower.startsWith("rcon.")) {
			return "network";
		}
		if (lower.equals("online-mode") || lower.equals("white-list") || lower.equals("enforce-whitelist")) {
			return "general";
		}
		return "minecraft";
	}

	private static String roleLabel(String role) {
		if (role == null) return "自定义";
		return switch (role) {
			case "survival" -> "生存";
			case "creative" -> "创造";
			case "lobby" -> "大厅";
			case "minigame" -> "小游戏";
			default -> "自定义";
		};
	}

	private static String stateLabel(InstanceDescriptor instance) {
		if (instance.minecraftOnline) return "Minecraft 运行中";
		if (instance.mcdrOnline) return "MCDR 在线";
		return switch (instance.state == null ? "" : instance.state) {
			case "starting" -> "启动中";
			case "agent-offline" -> "控制代理离线";
			case "running" -> "Minecraft 运行中";
			case "idle" -> "MCDR 在线";
			case "stopped" -> "已停止";
			default -> "";
		};
	}

	private static String jsonString(JsonObject object, String key) {
		if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
		try {
			return object.get(key).getAsString();
		} catch (Exception e) {
			return "";
		}
	}

	private static String relative(Path root, Path path) {
		if (path == null) return "";
		try {
			Path normalizedRoot = root.toAbsolutePath().normalize();
			Path normalizedPath = path.toAbsolutePath().normalize();
			if (normalizedPath.startsWith(normalizedRoot)) {
				String value = normalizedRoot.relativize(normalizedPath).toString().replace('\\', '/');
				return value.isBlank() ? "." : value;
			}
			return path.getFileName() == null ? "" : path.getFileName().toString();
		} catch (Exception e) {
			return "";
		}
	}

	private static String formatBytes(long bytes) {
		if (bytes < 1024) return bytes + " B";
		double value = bytes;
		for (String unit : new String[]{"KiB", "MiB", "GiB", "TiB"}) {
			value /= 1024.0;
			if (value < 1024.0 || unit.equals("TiB")) {
				return String.format(Locale.ROOT, "%.1f %s", value, unit);
			}
		}
		return bytes + " B";
	}

	private static String safe(Object value) {
		return value == null ? "" : String.valueOf(value).trim();
	}

	private record ParsedQuery(String scope, String query) {
	}

	private static final class JsonValue {
		static String toText(Object value) {
			if (value == null) return "";
			if (value instanceof Map<?, ?> map) {
				StringBuilder builder = new StringBuilder();
				for (Map.Entry<?, ?> entry : map.entrySet()) {
					builder.append(entry.getKey()).append('=').append(entry.getValue()).append(' ');
				}
				return builder.toString();
			}
			if (value instanceof List<?> list) {
				StringBuilder builder = new StringBuilder();
				for (Object item : list) builder.append(item).append(' ');
				return builder.toString();
			}
			return String.valueOf(value);
		}
	}
}

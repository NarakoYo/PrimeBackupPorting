/*
 * PrimeBackup Porting - File-based player and MCDR permission snapshots used when MCDR is offline.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

final class OfflineAccessStore {
	private static final Set<String> LEVELS = Set.of("guest", "user", "helper", "admin", "owner");

	private OfflineAccessStore() {
	}

	static Map<String, Object> players(ManagerConfig config) {
		Path root = config.serverDirectory();
		Properties properties = properties(root.resolve("server.properties"));
		boolean onlineMode = Boolean.parseBoolean(properties.getProperty("online-mode", "true"));
		JsonArray whitelist = readArray(root.resolve("whitelist.json"));
		JsonArray operators = readArray(root.resolve("ops.json"));
		JsonArray banned = readArray(root.resolve("banned-players.json"));
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("serverOnline", false);
		output.put("offlineSnapshot", true);
		output.put("online", List.of());
		output.put("onlineIdentities", List.of());
		output.put("onlineMode", onlineMode);
		output.put("whitelistEnabled", Boolean.parseBoolean(properties.getProperty("white-list", "false")));
		output.put("enforceWhitelist", Boolean.parseBoolean(properties.getProperty("enforce-whitelist", "false")));
		output.put("whitelist", enrich(whitelist, onlineMode));
		output.put("operators", enrich(operators, onlineMode));
		output.put("bannedPlayers", enrich(banned, onlineMode));
		output.put("onlineModeChangesRequireRestart", true);
		output.put("permissions", permissions(config));
		return output;
	}

	static Map<String, Object> permissions(ManagerConfig config) {
		PermissionFile file = readPermissions(permissionsFile(config));
		Map<String, List<String>> byLevel = new LinkedHashMap<>();
		for (String level : List.of("guest", "user", "helper", "admin", "owner")) {
			byLevel.put(level, new ArrayList<>());
		}
		for (Map.Entry<String, String> entry : file.players.entrySet()) {
			byLevel.computeIfAbsent(entry.getValue(), ignored -> new ArrayList<>()).add(entry.getKey());
		}
		List<Map<String, Object>> levels = new ArrayList<>();
		int index = 0;
		for (String level : List.of("guest", "user", "helper", "admin", "owner")) {
			List<String> players = byLevel.getOrDefault(level, List.of());
			players.sort(String.CASE_INSENSITIVE_ORDER);
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("name", level);
			item.put("level", index++);
			item.put("players", players);
			levels.add(item);
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("defaultLevel", file.defaultLevel);
		output.put("levels", levels);
		output.put("offlineSnapshot", true);
		return output;
	}

	static Map<String, Object> permissionAction(ManagerConfig config, Map<String, Object> body)
			throws IOException {
		String action = String.valueOf(body.getOrDefault("action", "")).trim().toLowerCase(Locale.ROOT);
		Path file = permissionsFile(config);
		PermissionFile permissions = readPermissions(file);
		if (action.equals("reload")) {
			return Map.of("accepted", true, "offlineSnapshot", true);
		}
		if (action.equals("setdefault")) {
			String level = validLevel(body.get("level"));
			backupOnce(file);
			writePermissions(file, level, permissions.players);
			return Map.of("accepted", true, "defaultLevel", level, "offlineSnapshot", true);
		}
		String player = String.valueOf(body.getOrDefault("player", "")).trim();
		if (!player.matches("[A-Za-z0-9_]{1,16}")) {
			throw new IllegalArgumentException("invalid_player");
		}
		if (action.equals("set")) {
			String level = validLevel(body.get("level"));
			backupOnce(file);
			permissions.players.put(player, level);
			writePermissions(file, permissions.defaultLevel, permissions.players);
			return Map.of("accepted", true, "level", level, "offlineSnapshot", true);
		}
		if (action.equals("remove")) {
			backupOnce(file);
			permissions.players.keySet().removeIf(name -> name.equalsIgnoreCase(player));
			writePermissions(file, permissions.defaultLevel, permissions.players);
			return Map.of("accepted", true, "offlineSnapshot", true);
		}
		throw new IllegalArgumentException("invalid_action");
	}

	private static String validLevel(Object value) {
		String level = String.valueOf(value == null ? "" : value).trim().toLowerCase(Locale.ROOT);
		if (!LEVELS.contains(level)) throw new IllegalArgumentException("invalid_permission_level");
		return level;
	}

	private static List<Map<String, Object>> enrich(JsonArray entries, boolean onlineMode) {
		List<Map<String, Object>> output = new ArrayList<>();
		for (JsonElement element : entries) {
			if (!element.isJsonObject()) continue;
			JsonObject entry = element.getAsJsonObject().deepCopy();
			String name = jsonString(entry.get("name"));
			String uuid = jsonString(entry.get("uuid"));
			Map<String, Object> identity = new LinkedHashMap<>();
			identity.put("name", name);
			identity.put("uuid", uuid);
			identity.put("kind", onlineMode ? "unverified" : "offline");
			identity.put("verified", false);
			identity.put("possibleCarpet", false);
			identity.put("offlineSnapshot", true);
			entry.add("identity", new com.google.gson.Gson().toJsonTree(identity));
			@SuppressWarnings("unchecked")
			Map<String, Object> map = new com.google.gson.Gson().fromJson(entry, LinkedHashMap.class);
			output.add(map);
		}
		return output;
	}

	private static JsonArray readArray(Path file) {
		if (!Files.isRegularFile(file)) return new JsonArray();
		try {
			String text = Files.readString(file, StandardCharsets.UTF_8).trim();
			if (text.isEmpty()) return new JsonArray();
			JsonElement parsed = JsonParser.parseString(text);
			return parsed.isJsonArray() ? parsed.getAsJsonArray() : new JsonArray();
		} catch (Exception ignored) {
			return new JsonArray();
		}
	}

	private static Properties properties(Path file) {
		Properties properties = new Properties();
		if (Files.isRegularFile(file)) {
			try (InputStream input = Files.newInputStream(file)) {
				properties.load(input);
			} catch (IOException ignored) {
			}
		}
		return properties;
	}

	private static Path permissionsFile(ManagerConfig config) {
		return config.workspaceDirectory().resolve("mcdr").resolve("permissions.yml");
	}

	private static PermissionFile readPermissions(Path file) {
		PermissionFile permissions = new PermissionFile();
		if (!Files.isRegularFile(file)) return permissions;
		boolean inPlayers = false;
		try {
			for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
				if (raw.isBlank() || raw.trim().startsWith("#")) continue;
				int indent = raw.length() - raw.stripLeading().length();
				String line = raw.trim();
				if (indent == 0) {
					if (line.startsWith("default_level:")) {
						String value = yamlUnquote(line.substring("default_level:".length())).toLowerCase(Locale.ROOT);
						permissions.defaultLevel = LEVELS.contains(value) ? value : "user";
						inPlayers = false;
					} else if (line.equals("players:") || line.startsWith("players: ")) {
						inPlayers = true;
					} else {
						inPlayers = false;
					}
					continue;
				}
				if (!inPlayers) continue;
				int colon = line.indexOf(':');
				if (colon <= 0) continue;
				String player = yamlUnquote(line.substring(0, colon));
				String level = yamlUnquote(line.substring(colon + 1)).toLowerCase(Locale.ROOT);
				if (!player.isBlank() && LEVELS.contains(level)) permissions.players.put(player, level);
			}
		} catch (IOException ignored) {
		}
		return permissions;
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

	private static void writePermissions(Path file, String defaultLevel, Map<String, String> players)
			throws IOException {
		Files.createDirectories(file.getParent());
		StringBuilder yaml = new StringBuilder();
		yaml.append("default_level: ").append(yamlScalar(defaultLevel)).append('\n');
		yaml.append("players:");
		if (players.isEmpty()) {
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
		Path temp = file.resolveSibling(file.getFileName() + ".primebackup-offline.tmp");
		Files.writeString(temp, yaml.toString(), StandardCharsets.UTF_8);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
	}

	private static String yamlScalar(String value) {
		String text = value == null ? "" : value;
		return text.matches("[A-Za-z0-9_.-]+")
				? text
				: "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

	private static void backupOnce(Path file) throws IOException {
		if (!Files.isRegularFile(file)) return;
		Path backup = file.resolveSibling("permissions.yml.pre-offline-edit.bak");
		if (!Files.exists(backup)) {
			Files.copy(file, backup, StandardCopyOption.COPY_ATTRIBUTES);
		}
	}

	private static String jsonString(JsonElement element) {
		if (element == null || element.isJsonNull()) return "";
		return element.isJsonPrimitive() ? element.getAsString() : element.toString();
	}

	private static final class PermissionFile {
		String defaultLevel = "user";
		Map<String, String> players = new LinkedHashMap<>();
	}
}

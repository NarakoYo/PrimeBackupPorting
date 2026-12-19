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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

final class OfflineAccessStore {
	private static final Set<String> LEVELS = Set.of("guest", "user", "helper", "admin", "owner");
	private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");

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
		output.put("mcdrOnline", false);
		output.put("editable", false);
		output.put("readOnly", true);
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
		McdrPermissions.Snapshot file;
		try {
			file = McdrPermissions.read(permissionsFile(config));
		} catch (IOException ignored) {
			file = new McdrPermissions.Snapshot();
		}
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
		output.put("editable", false);
		output.put("readOnly", true);
		output.put("mcdrOnline", false);
		output.put("offlineSnapshot", true);
		return output;
	}

	static String resolvePermissionPlayer(ManagerConfig config, Object rawValue) {
		String input = String.valueOf(rawValue == null ? "" : rawValue).trim();
		if (PLAYER_NAME.matcher(input).matches()) return input;
		String compactUuid = input.replace("-", "").toLowerCase(Locale.ROOT);
		if (compactUuid.matches("[0-9a-f]{32}")) {
			String resolved = findPlayerNameByUuid(config.serverDirectory(), compactUuid);
			if (resolved != null && !resolved.isBlank()) return resolved;
			throw new IllegalArgumentException(
					"未在本地玩家记录中找到该 UUID 对应的昵称；MCDR 权限按 Minecraft 玩家昵称保存"
			);
		}
		throw new IllegalArgumentException(
				"MCDR 权限需要 Minecraft 玩家昵称（字母、数字、下划线，1-16 位），不支持 UUID 或其他格式"
		);
	}

	private static String findPlayerNameByUuid(Path serverDirectory, String compactUuid) {
		for (String fileName : List.of("usercache.json", "whitelist.json", "ops.json", "banned-players.json")) {
			JsonArray entries = readArray(serverDirectory.resolve(fileName));
			for (JsonElement element : entries) {
				if (!element.isJsonObject()) continue;
				JsonObject entry = element.getAsJsonObject();
				String uuid = jsonString(entry.get("uuid")).replace("-", "").toLowerCase(Locale.ROOT);
				String name = jsonString(entry.get("name")).trim();
				if (uuid.equals(compactUuid) && PLAYER_NAME.matcher(name).matches()) return name;
			}
		}
		return null;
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

	private static String jsonString(JsonElement element) {
		if (element == null || element.isJsonNull()) return "";
		return element.isJsonPrimitive() ? element.getAsString() : element.toString();
	}
}

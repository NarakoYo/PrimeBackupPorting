/*
 * PrimeBackup Porting - Reader and writer for the official MCDReforged permissions.yml schema.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class McdrPermissions {
	static final List<String> LEVELS = List.of("guest", "user", "helper", "admin", "owner");
	private static final List<String> LEVEL_ORDER = List.of("owner", "admin", "helper", "user", "guest");
	private static final Set<String> LEVEL_SET = Set.copyOf(LEVELS);

	private McdrPermissions() {
	}

	static Snapshot read(Path file) throws IOException {
		Snapshot snapshot = new Snapshot();
		if (!Files.isRegularFile(file)) return snapshot;
		String currentLevel = null;
		boolean legacyPlayers = false;
		for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
			if (raw == null || raw.isBlank()) continue;
			String line = raw.trim();
			if (line.startsWith("#")) continue;
			int indent = raw.length() - raw.stripLeading().length();
			if (currentLevel != null && (line.startsWith("- ") || line.equals("-"))) {
				String player = yamlUnquote(line.substring(1).trim());
				if (!player.isBlank()) addPlayer(snapshot, currentLevel, player);
				continue;
			}
			if (indent > 0 && legacyPlayers) {
				int colon = line.indexOf(':');
				if (colon <= 0) continue;
				String player = yamlUnquote(line.substring(0, colon).trim());
				String level = normalizeLevel(yamlUnquote(line.substring(colon + 1).trim()));
				if (!player.isBlank() && level != null) addPlayer(snapshot, level, player);
				continue;
			}
			if (indent != 0) continue;

			int colon = line.indexOf(':');
			if (colon <= 0) continue;
			String key = yamlUnquote(line.substring(0, colon).trim()).toLowerCase(Locale.ROOT);
			String value = line.substring(colon + 1).trim();
			currentLevel = null;
			legacyPlayers = false;

			if (key.equals("default_level")) {
				String level = normalizeLevel(yamlUnquote(value));
				if (level != null) snapshot.defaultLevel = level;
				continue;
			}
			if (key.equals("players")) {
				legacyPlayers = true;
				continue;
			}
			if (!LEVEL_SET.contains(key)) continue;
			currentLevel = key;
			if (value.startsWith("[") && value.endsWith("]")) {
				for (String item : parseFlowList(value)) {
					if (!item.isBlank()) addPlayer(snapshot, key, item);
				}
			}
		}
		return snapshot;
	}

	static void write(Path file, String defaultLevel, Map<String, String> players, String tempSuffix)
			throws IOException {
		String normalizedDefault = normalizeLevel(defaultLevel);
		if (normalizedDefault == null) normalizedDefault = "user";
		Map<String, List<String>> byLevel = new LinkedHashMap<>();
		for (String level : LEVELS) byLevel.put(level, new ArrayList<>());
		if (players != null) {
			for (Map.Entry<String, String> entry : players.entrySet()) {
				String player = String.valueOf(entry.getKey() == null ? "" : entry.getKey()).trim();
				String level = normalizeLevel(entry.getValue());
				if (player.isBlank() || level == null) continue;
				byLevel.computeIfAbsent(level, ignored -> new ArrayList<>()).add(player);
			}
		}

		StringBuilder yaml = new StringBuilder();
		yaml.append("# MCDReforged permission file managed by PrimeBackup Porting\n");
		yaml.append("default_level: ").append(yamlScalar(normalizedDefault)).append("\n\n");
		for (String level : LEVEL_ORDER) {
			yaml.append(level).append(":");
			List<String> names = byLevel.getOrDefault(level, List.of());
			names.sort(String.CASE_INSENSITIVE_ORDER);
			if (names.isEmpty()) {
				yaml.append('\n');
				continue;
			}
			yaml.append('\n');
			for (String name : names) {
				yaml.append("- ").append(yamlScalar(name)).append('\n');
			}
		}

		Files.createDirectories(file.getParent());
		Path temp = file.resolveSibling(file.getFileName() + tempSuffix);
		Files.writeString(temp, yaml.toString(), StandardCharsets.UTF_8);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
	}

	private static void addPlayer(Snapshot snapshot, String level, String player) {
		String normalizedLevel = normalizeLevel(level);
		if (normalizedLevel == null) return;
		String existing = snapshot.players.get(player);
		if (existing == null || levelRank(normalizedLevel) > levelRank(existing)) {
			snapshot.players.put(player, normalizedLevel);
		}
	}

	private static int levelRank(String level) {
		return LEVELS.indexOf(level);
	}

	private static String normalizeLevel(String value) {
		String level = yamlUnquote(value).toLowerCase(Locale.ROOT);
		return LEVEL_SET.contains(level) ? level : null;
	}

	private static List<String> parseFlowList(String raw) {
		String inner = raw.substring(1, raw.length() - 1).trim();
		if (inner.isEmpty()) return List.of();
		List<String> items = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		char quote = 0;
		boolean escaped = false;
		for (int index = 0; index < inner.length(); index += 1) {
			char character = inner.charAt(index);
			if (escaped) {
				current.append(character);
				escaped = false;
				continue;
			}
			if (character == '\\' && quote == '"') {
				current.append(character);
				escaped = true;
				continue;
			}
			if (quote != 0) {
				current.append(character);
				if (character == quote) quote = 0;
				continue;
			}
			if (character == '"' || character == '\'') {
				quote = character;
				current.append(character);
				continue;
			}
			if (character == ',') {
				String item = yamlUnquote(current.toString());
				if (!item.isBlank()) items.add(item);
				current.setLength(0);
				continue;
			}
			current.append(character);
		}
		String tail = yamlUnquote(current.toString());
		if (!tail.isBlank()) items.add(tail);
		return items;
	}

	private static String yamlUnquote(String value) {
		String text = value == null ? "" : value.trim();
		if (text.equals("~") || text.equalsIgnoreCase("null")) return "";
		if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
			return text.substring(1, text.length() - 1)
					.replace("\\\"", "\"")
					.replace("\\\\", "\\");
		}
		if (text.length() >= 2 && text.startsWith("'") && text.endsWith("'")) {
			return text.substring(1, text.length() - 1).replace("''", "'");
		}
		return text;
	}

	private static String yamlScalar(String value) {
		String text = value == null ? "" : value;
		if (text.matches("[A-Za-z0-9_.-]+")) return text;
		return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

	static final class Snapshot {
		String defaultLevel = "user";
		Map<String, String> players = new LinkedHashMap<>();
	}
}

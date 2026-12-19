/*
 * PrimeBackup Porting - Detects plugin-dependent UI availability without relying on MCDR being online.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

final class PluginAvailability {
	private static final String DISABLED_SUFFIX = ".disabled";
	private static final List<String> SOLO_SUFFIXES = List.of(".py");
	private static final List<String> PACKED_SUFFIXES = List.of(".pyz", ".mcdr");
	private static final Pattern PRIME_BACKUP_NAME = Pattern.compile(
			"^(?:prime[_-]?backup)(?:[_-]?v?\\d+(?:[._-]\\d+)*)?$"
	);

	private PluginAvailability() {
	}

	static Map<String, Object> scan(Path workspace) {
		Path pluginsDirectory = workspace.resolve("mcdr").resolve("plugins");
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("prime_backup", scanPlugin(pluginsDirectory, "prime_backup"));
		return output;
	}

	static boolean primeBackupEnabled(Path workspace) {
		Path pluginsDirectory = workspace.resolve("mcdr").resolve("plugins");
		return enabled(scanPlugin(pluginsDirectory, "prime_backup"));
	}

	private static Map<String, Object> scanPlugin(Path pluginsDirectory, String pluginId) {
		boolean installed = false;
		boolean enabled = false;
		if (Files.isDirectory(pluginsDirectory)) {
			try (var stream = Files.list(pluginsDirectory)) {
				for (Path path : stream.toList()) {
					String name = path.getFileName().toString();
					PluginEntry entry = inspectEntry(path);
					if (entry == null || !matchesPluginName(entry.logicalName(), pluginId)) continue;
					installed = true;
					if (!entry.disabled()) {
						enabled = true;
					}
				}
			} catch (IOException ignored) {
			}
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("installed", installed);
		result.put("enabled", enabled);
		result.put("state", enabled ? "enabled" : installed ? "disabled" : "missing");
		return result;
	}

	@SuppressWarnings("unchecked")
	private static boolean enabled(Map<String, Object> plugin) {
		return Boolean.TRUE.equals(plugin.get("enabled"));
	}

	private static PluginEntry inspectEntry(Path path) {
		String fileName = path.getFileName().toString();
		if (fileName.startsWith(".") || fileName.equals("__pycache__")) return null;
		String normalized = fileName.toLowerCase(Locale.ROOT);
		boolean disabled = normalized.endsWith(DISABLED_SUFFIX);
		String logicalName = disabled
				? fileName.substring(0, fileName.length() - DISABLED_SUFFIX.length())
				: fileName;
		String logicalLower = logicalName.toLowerCase(Locale.ROOT);
		if (Files.isRegularFile(path)) {
			boolean valid = PACKED_SUFFIXES.stream().anyMatch(logicalLower::endsWith)
					|| SOLO_SUFFIXES.stream().anyMatch(logicalLower::endsWith);
			return valid ? new PluginEntry(logicalName, disabled) : null;
		}
		if (Files.isDirectory(path)) {
			boolean valid = Files.isRegularFile(path.resolve("mcdreforged.plugin.json"))
					|| Files.isRegularFile(path.resolve("mcdreforged.linked_directory_plugin.json"));
			return valid ? new PluginEntry(logicalName, disabled) : null;
		}
		return null;
	}

	private static boolean matchesPluginName(String logicalName, String pluginId) {
		String lower = logicalName.toLowerCase(Locale.ROOT);
		if (PACKED_SUFFIXES.stream().anyMatch(lower::endsWith)) {
			lower = lower.substring(0, lower.lastIndexOf('.'));
		} else if (SOLO_SUFFIXES.stream().anyMatch(lower::endsWith)) {
			lower = lower.substring(0, lower.lastIndexOf('.'));
		}
		String compact = lower.replaceAll("[-_.\\s]+", "_");
		if (pluginId.equals("prime_backup")) {
			return PRIME_BACKUP_NAME.matcher(compact).matches();
		}
		String expected = pluginId.toLowerCase(Locale.ROOT).replaceAll("[-_.\\s]+", "_");
		return compact.equals(expected);
	}

	private record PluginEntry(String logicalName, boolean disabled) {
	}
}

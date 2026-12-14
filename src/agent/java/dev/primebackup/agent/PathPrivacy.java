/*
 * PrimeBackup Porting
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * Removes host-specific absolute paths from browser-facing API and event payloads.
 */

package dev.primebackup.agent;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class PathPrivacy {
	private static final Gson GSON = new Gson();
	private static final Pattern WINDOWS_ABSOLUTE = Pattern.compile(
			"(?i)(?<![A-Za-z0-9_])[A-Za-z]:\\\\[^\\s\"'<>|]+"
	);
	private static final Pattern POSIX_USER_ABSOLUTE = Pattern.compile(
			"(?<![A-Za-z0-9:/])/(?:Users|home|root|opt|tmp|mnt|srv|var)/[^\\s\"'<>|]+"
	);

	private PathPrivacy() {
	}

	static String sanitizeJson(String json, ManagerConfig config) {
		if (json == null || json.isBlank() || config == null) {
			return json;
		}
		try {
			JsonElement tree = JsonParser.parseString(json);
			sanitize(tree, config);
			return GSON.toJson(tree);
		} catch (Exception e) {
			return sanitizeText(json, config);
		}
	}

	static void sanitize(JsonElement element, ManagerConfig config) {
		if (element == null || config == null) {
			return;
		}
		if (element.isJsonArray()) {
			JsonArray array = element.getAsJsonArray();
			for (int i = 0; i < array.size(); i++) {
				JsonElement item = array.get(i);
				if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
					array.set(i, new JsonPrimitive(sanitizeText(item.getAsString(), config)));
				} else {
					sanitize(item, config);
				}
			}
			return;
		}
		if (element.isJsonObject()) {
			JsonObject object = element.getAsJsonObject();
			for (String key : new ArrayList<>(object.keySet())) {
				JsonElement item = object.get(key);
				if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
					object.addProperty(key, sanitizeText(item.getAsString(), config));
				} else {
					sanitize(item, config);
				}
			}
		}
	}

	static String sanitizeText(String text, ManagerConfig config) {
		if (text == null || text.isBlank() || config == null) {
			return text;
		}
		List<Replacement> replacements = new ArrayList<>();
		addReplacement(replacements, config.serverJar(), config.serverJar() == null
				? ""
				: config.serverJar().getFileName().toString());
		addReplacement(replacements, config.workspaceDirectory(), "config/primebackup/workspace");
		Path configPath = config.path().toAbsolutePath().normalize();
		addReplacement(replacements, configPath, "config/primebackup/manager.properties");
		Path configDirectory = configPath.getParent();
		addReplacement(replacements, configDirectory, "config/primebackup");
		addReplacement(replacements, config.serverDirectory(), "当前实例目录");
		replacements.sort(Comparator.comparingInt((Replacement item) -> item.source().length()).reversed());

		String value = text;
		for (Replacement replacement : replacements) {
			value = value.replace(replacement.source(), replacement.display());
		}
		value = value
				.replace("当前实例目录\\", "当前实例目录/")
				.replace("config/primebackup\\", "config/primebackup/");
		value = replaceAbsoluteMatches(value, WINDOWS_ABSOLUTE);
		value = replaceAbsoluteMatches(value, POSIX_USER_ABSOLUTE);
		return value;
	}

	private static void addReplacement(List<Replacement> replacements, Path path, String display) {
		if (path == null || display == null || display.isBlank() || !path.isAbsolute()) {
			return;
		}
		String source = path.toAbsolutePath().normalize().toString();
		if (source.length() > 2) {
			replacements.add(new Replacement(source, display));
		}
	}

	private static String replaceAbsoluteMatches(String value, Pattern pattern) {
		Matcher matcher = pattern.matcher(value);
		StringBuilder output = new StringBuilder();
		while (matcher.find()) {
			String basename = basename(matcher.group());
			matcher.appendReplacement(output, Matcher.quoteReplacement("…/" + basename));
		}
		matcher.appendTail(output);
		return output.toString();
	}

	private static String basename(String path) {
		String normalized = path.replace('\\', '/');
		int index = normalized.lastIndexOf('/');
		String name = index >= 0 ? normalized.substring(index + 1) : normalized;
		return name.isBlank() ? "hidden" : name;
	}

	private record Replacement(String source, String display) {
	}
}

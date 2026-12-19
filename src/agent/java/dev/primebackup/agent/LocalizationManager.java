/*
 * PrimeBackup Porting - Loads built-in and external versioned localization packs with schema validation and fallback merging.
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

final class LocalizationManager {
	static final int SCHEMA_VERSION = 1;
	static final String DEFAULT_LOCALE = "zh_cn";
	private static final int MAX_PACK_BYTES = 512 * 1024;
	private static final int MAX_ENTRIES = 6000;
	private static final int MAX_PATTERNS = 256;
	private static final int MAX_KEY_LENGTH = 256;
	private static final int MAX_VALUE_LENGTH = 8192;
	private static final Pattern LOCALE_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{1,31}$");

	private final ManagerConfig config;
	private final Path localesDirectory;

	LocalizationManager(ManagerConfig config) {
		this.config = config;
		Path home = config.path().getParent();
		this.localesDirectory = home == null
				? Path.of("locales").toAbsolutePath().normalize()
				: home.resolve("locales");
	}

	synchronized Map<String, Object> bundle() {
		return bundle(config.uiLocale());
	}

	synchronized Map<String, Object> bundle(String requestedLocale) {
		LoadedPacks loaded = loadPacks();
		String requested = normalizeLocale(requestedLocale);
		if (requested.isBlank()) {
			requested = normalizeLocale(config.uiLocale());
		}
		if (requested.isBlank()) {
			requested = DEFAULT_LOCALE;
		}
		boolean missing = !loaded.packs().containsKey(requested);
		String selected = missing ? DEFAULT_LOCALE : requested;
		MergedPack merged = merge(loaded.packs(), selected);

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("schemaVersion", SCHEMA_VERSION);
		output.put("locale", selected);
		output.put("requestedLocale", requested);
		output.put("missingLocale", missing);
		output.put("fallbackLocale", merged.fallback());
		output.put("name", merged.name());
		output.put("htmlLang", merged.htmlLang());
		output.put("packVersion", merged.packVersion());
		output.put("text", merged.text());
		output.put("messages", merged.messages());
		output.put("patterns", merged.patterns().stream().map(PatternRule::toMap).toList());
		output.put("available", available(loaded.packs()));
		output.put("warnings", loaded.warnings());
		return output;
	}

	synchronized Map<String, Object> install(String fileName, String content) throws IOException {
		String locale = localeFromFileName(fileName);
		if (content == null || content.isBlank()) {
			throw new IllegalArgumentException("语言包内容不能为空");
		}
		byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
		if (bytes.length > MAX_PACK_BYTES) {
			throw new IllegalArgumentException("语言包不能超过 " + (MAX_PACK_BYTES / 1024) + " KiB");
		}
		LocalePack pack = parsePack(content, locale, false);
		Files.createDirectories(localesDirectory);
		Path target = localesDirectory.resolve(locale + ".json");
		Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
		try {
			Files.writeString(temporary, content.endsWith("\n") ? content : content + "\n", StandardCharsets.UTF_8);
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
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("installed", true);
		result.put("locale", pack.locale());
		result.put("name", pack.name());
		result.put("packVersion", pack.packVersion());
		result.put("bundle", bundle(pack.locale()));
		return result;
	}

	private static String localeFromFileName(String fileName) {
		String value = fileName == null ? "" : fileName.trim();
		if (value.isEmpty()
				|| value.contains("/")
				|| value.contains("\\")
				|| value.contains("..")
				|| !value.toLowerCase(Locale.ROOT).endsWith(".json")) {
			throw new IllegalArgumentException("语言包文件名必须是不含目录的 .json 文件");
		}
		String base = value.substring(0, value.length() - ".json".length());
		String locale = normalizeLocale(base);
		if (locale.isBlank()) {
			throw new IllegalArgumentException("语言包文件名必须是有效的 locale，例如 zh_cn.json 或 en_us.json");
		}
		return locale;
	}

	private LoadedPacks loadPacks() {
		LinkedHashMap<String, LocalePack> packs = new LinkedHashMap<>();
		List<String> warnings = new ArrayList<>();
		for (String builtin : List.of(DEFAULT_LOCALE, "en_us")) {
			try {
				LocalePack pack = loadResource(builtin);
				if (pack != null) {
					packs.put(pack.locale(), pack);
				}
			} catch (RuntimeException e) {
				warnings.add("内置语言包 " + builtin + " 加载失败：" + rootMessage(e));
			}
		}
		if (!packs.containsKey(DEFAULT_LOCALE)) {
			packs.put(DEFAULT_LOCALE, new LocalePack(
					DEFAULT_LOCALE,
					"简体中文",
					"zh-CN",
					"1",
					"",
					true,
					Map.of(),
					Map.of(),
					List.of()
			));
		}
		if (Files.isDirectory(localesDirectory)) {
			List<Path> files;
			try (var stream = Files.list(localesDirectory)) {
				files = stream
						.filter(Files::isRegularFile)
						.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
						.sorted(Comparator.comparing(path -> path.getFileName().toString().toLowerCase(Locale.ROOT)))
						.toList();
			} catch (IOException e) {
				warnings.add("无法读取外置语言包目录：" + rootMessage(e));
				files = List.of();
			}
			for (Path file : files) {
				String fileName = file.getFileName().toString();
				String locale = normalizeLocale(fileName.substring(0, fileName.length() - ".json".length()));
				if (locale.isBlank()) {
					warnings.add(fileName + "：文件名不是有效的 locale");
					continue;
				}
				try {
					long size = Files.size(file);
					if (size > MAX_PACK_BYTES) {
						throw new IllegalArgumentException("文件超过 " + (MAX_PACK_BYTES / 1024) + " KiB");
					}
					LocalePack pack = parsePack(Files.readString(file, StandardCharsets.UTF_8), locale, false);
					packs.put(pack.locale(), pack);
					if (!pack.text().isEmpty()) {
						warnings.add(fileName + "：text 为旧版兼容字段，新文案请使用 messages 语义 ID");
					}
				} catch (Exception e) {
					warnings.add(fileName + "：" + rootMessage(e));
				}
			}
		}
		return new LoadedPacks(packs, warnings);
	}

	private LocalePack loadResource(String locale) {
		String resource = "/i18n/" + locale + ".json";
		try (InputStream input = LocalizationManager.class.getResourceAsStream(resource)) {
			if (input == null) {
				return null;
			}
			return parsePack(new String(input.readAllBytes(), StandardCharsets.UTF_8), locale, true);
		} catch (IOException e) {
			throw new IllegalStateException(rootMessage(e), e);
		}
	}

	private static LocalePack parsePack(String content, String expectedLocale, boolean builtin) {
		JsonElement parsed;
		try {
			parsed = JsonParser.parseString(content);
		} catch (RuntimeException e) {
			throw new IllegalArgumentException("JSON 格式无效");
		}
		if (parsed == null || !parsed.isJsonObject()) {
			throw new IllegalArgumentException("语言包根节点必须是 JSON 对象");
		}
		JsonObject root = parsed.getAsJsonObject();
		int schemaVersion = root.has("schemaVersion")
				? integer(root.get("schemaVersion"), "schemaVersion")
				: 1;
		if (schemaVersion != SCHEMA_VERSION) {
			throw new IllegalArgumentException(
					"不支持的 schemaVersion=" + schemaVersion + "，当前支持 " + SCHEMA_VERSION
			);
		}
		String locale = normalizeLocale(string(root, "locale", expectedLocale));
		if (locale.isBlank()) {
			locale = expectedLocale;
		}
		if (!locale.equals(expectedLocale)) {
			throw new IllegalArgumentException(
					"语言包 locale 必须与文件名一致，期望 " + expectedLocale + "，实际 " + locale
			);
		}
		String name = boundedText(root, "name", locale, 80);
		String htmlLang = boundedText(root, "htmlLang", locale.replace('_', '-'), 32);
		String packVersion = boundedText(root, "packVersion", "1", 32);
		String fallback = normalizeLocale(string(root, "fallback", ""));
		if (fallback.equals(locale)) {
			fallback = "";
		}
		Map<String, String> text = stringMap(root.get("text"), "text");
		Map<String, String> messages = stringMap(root.get("messages"), "messages");
		List<PatternRule> patterns = patternRules(root.get("patterns"));
		if (text.size() + messages.size() > MAX_ENTRIES) {
			throw new IllegalArgumentException("语言包条目总数不能超过 " + MAX_ENTRIES);
		}
		return new LocalePack(locale, name, htmlLang, packVersion, fallback, builtin, text, messages, patterns);
	}

	private static Map<String, String> stringMap(JsonElement element, String field) {
		if (element == null || element.isJsonNull()) {
			return Map.of();
		}
		if (!element.isJsonObject()) {
			throw new IllegalArgumentException(field + " 必须是键值对象");
		}
		Map<String, String> output = new LinkedHashMap<>();
		for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
			if (entry.getKey().length() > MAX_KEY_LENGTH) {
				throw new IllegalArgumentException(field + " 的键过长");
			}
			if (!entry.getValue().isJsonPrimitive()
					|| !entry.getValue().getAsJsonPrimitive().isString()) {
				throw new IllegalArgumentException(field + "." + entry.getKey() + " 必须是字符串");
			}
			String value = entry.getValue().getAsString();
			if (value.length() > MAX_VALUE_LENGTH) {
				throw new IllegalArgumentException(field + "." + entry.getKey() + " 的文本过长");
			}
			output.put(entry.getKey(), value);
		}
		return output;
	}

	private static List<PatternRule> patternRules(JsonElement element) {
		if (element == null || element.isJsonNull()) {
			return List.of();
		}
		if (!element.isJsonArray()) {
			throw new IllegalArgumentException("patterns 必须是数组");
		}
		JsonArray array = element.getAsJsonArray();
		if (array.size() > MAX_PATTERNS) {
			throw new IllegalArgumentException("patterns 不能超过 " + MAX_PATTERNS + " 条");
		}
		List<PatternRule> output = new ArrayList<>();
		for (JsonElement item : array) {
			if (!item.isJsonObject()) {
				throw new IllegalArgumentException("patterns 的每一项必须是对象");
			}
			JsonObject object = item.getAsJsonObject();
			String pattern = string(object, "pattern", "");
			String replacement = string(object, "replacement", "");
			String flags = string(object, "flags", "");
			if (pattern.isBlank() || pattern.length() > 256) {
				throw new IllegalArgumentException("patterns.pattern 不能为空且不能超过 256 字符");
			}
			if (replacement.length() > MAX_VALUE_LENGTH) {
				throw new IllegalArgumentException("patterns.replacement 过长");
			}
			if (!flags.matches("[ims]{0,3}")) {
				throw new IllegalArgumentException("patterns.flags 仅支持 i/m/s");
			}
			try {
				int flagBits = 0;
				if (flags.contains("i")) flagBits |= Pattern.CASE_INSENSITIVE;
				if (flags.contains("m")) flagBits |= Pattern.MULTILINE;
				if (flags.contains("s")) flagBits |= Pattern.DOTALL;
				Pattern.compile(pattern, flagBits);
			} catch (PatternSyntaxException e) {
				throw new IllegalArgumentException("patterns 正则表达式无效：" + pattern);
			}
			output.add(new PatternRule(pattern, flags, replacement));
		}
		return List.copyOf(output);
	}

	private static MergedPack merge(Map<String, LocalePack> packs, String selected) {
		List<String> chain = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		String current = selected;
		while (!current.isBlank() && packs.containsKey(current) && seen.add(current)) {
			chain.add(current);
			String fallback = packs.get(current).fallback();
			if (fallback.isBlank() || fallback.equals(current)) {
				break;
			}
			current = fallback;
		}
		seen.add(DEFAULT_LOCALE);
		if (!chain.contains(DEFAULT_LOCALE)) {
			chain.add(DEFAULT_LOCALE);
		}
		java.util.Collections.reverse(chain);

		Map<String, String> text = new LinkedHashMap<>();
		Map<String, String> messages = new LinkedHashMap<>();
		List<PatternRule> patterns = new ArrayList<>();
		LocalePack selectedPack = packs.get(selected);
		for (String locale : chain) {
			LocalePack pack = packs.get(locale);
			if (pack == null) {
				continue;
			}
			text.putAll(pack.text());
			messages.putAll(pack.messages());
			patterns.addAll(pack.patterns());
		}
		return new MergedPack(
				selected,
				selectedPack == null ? selected : selectedPack.name(),
				selectedPack == null ? selected.replace('_', '-') : selectedPack.htmlLang(),
				selectedPack == null ? "1" : selectedPack.packVersion(),
				selectedPack == null ? DEFAULT_LOCALE : selectedPack.fallback(),
				text,
				messages,
				patterns
		);
	}

	private static List<Map<String, Object>> available(Map<String, LocalePack> packs) {
		return packs.values().stream()
				.sorted(Comparator
						.comparingInt((LocalePack pack) -> switch (pack.locale()) {
							case DEFAULT_LOCALE -> 0;
							case "en_us" -> 1;
							default -> 2;
						})
						.thenComparing(LocalePack::locale))
				.map(pack -> {
					Map<String, Object> item = new LinkedHashMap<>();
					item.put("locale", pack.locale());
					item.put("name", pack.name());
					item.put("htmlLang", pack.htmlLang());
					item.put("packVersion", pack.packVersion());
					item.put("fallbackLocale", pack.fallback());
					item.put("builtin", pack.builtin());
					return item;
				})
				.toList();
	}

	static String normalizeLocale(String value) {
		if (value == null) {
			return "";
		}
		String normalized = value.trim().toLowerCase(Locale.ROOT).replace('-', '_');
		return LOCALE_PATTERN.matcher(normalized).matches() ? normalized : "";
	}

	private static int integer(JsonElement element, String field) {
		if (element == null || !element.isJsonPrimitive()) {
			throw new IllegalArgumentException(field + " 必须是整数");
		}
		try {
			double value = element.getAsDouble();
			if (!Double.isFinite(value) || value != Math.rint(value)) {
				throw new IllegalArgumentException(field + " 必须是整数");
			}
			return (int) value;
		} catch (RuntimeException e) {
			throw new IllegalArgumentException(field + " 必须是整数");
		}
	}

	private static String boundedText(JsonObject root, String key, String fallback, int maxLength) {
		String value = string(root, key, fallback).trim();
		if (value.isEmpty()) {
			value = fallback;
		}
		if (value.length() > maxLength) {
			throw new IllegalArgumentException(key + " 长度不能超过 " + maxLength);
		}
		return value;
	}

	private static String string(JsonObject root, String key, String fallback) {
		if (root == null || !root.has(key) || root.get(key).isJsonNull()) {
			return fallback;
		}
		if (!root.get(key).isJsonPrimitive()) {
			throw new IllegalArgumentException(key + " 必须是字符串");
		}
		return root.get(key).getAsString();
	}

	private static String rootMessage(Throwable error) {
		Throwable current = error;
		while (current.getCause() != null) {
			current = current.getCause();
		}
		return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
	}

	record PatternRule(String pattern, String flags, String replacement) {
		Map<String, Object> toMap() {
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("pattern", pattern);
			output.put("flags", flags);
			output.put("replacement", replacement);
			return output;
		}
	}

	record LocalePack(
			String locale,
			String name,
			String htmlLang,
			String packVersion,
			String fallback,
			boolean builtin,
			Map<String, String> text,
			Map<String, String> messages,
			List<PatternRule> patterns
	) {
	}

	record MergedPack(
			String locale,
			String name,
			String htmlLang,
			String packVersion,
			String fallback,
			Map<String, String> text,
			Map<String, String> messages,
			List<PatternRule> patterns
	) {
	}

	record LoadedPacks(Map<String, LocalePack> packs, List<String> warnings) {
	}
}

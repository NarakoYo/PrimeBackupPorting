/*
 * PrimeBackup Porting - Reads and writes Prime Backup scheduled-backup configuration with validation and backups.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

final class BackupScheduleStore {
	private static final Gson GSON = new GsonBuilder()
			.setPrettyPrinting()
			.disableHtmlEscaping()
			.serializeNulls()
			.create();
	private static final String DISPLAY_PATH = "mcdr/config/prime_backup/config.json";
	private static final Pattern DURATION = Pattern.compile(
			"^([0-9]+(?:\\.[0-9]+)?)(ms|s|sec|m|min|h|hour|d|day|mon|month|y|year)$",
			Pattern.CASE_INSENSITIVE
	);
	private static final Map<String, Integer> MONTH_NAMES = Map.ofEntries(
			Map.entry("jan", 1), Map.entry("feb", 2), Map.entry("mar", 3),
			Map.entry("apr", 4), Map.entry("may", 5), Map.entry("jun", 6),
			Map.entry("jul", 7), Map.entry("aug", 8), Map.entry("sep", 9),
			Map.entry("oct", 10), Map.entry("nov", 11), Map.entry("dec", 12)
	);
	private static final Map<String, Integer> WEEKDAY_NAMES = Map.of(
			"sun", 6, "mon", 0, "tue", 1, "wed", 2,
			"thu", 3, "fri", 4, "sat", 5
	);

	private BackupScheduleStore() {
	}

	static Map<String, Object> read(Path configFile) throws IOException {
		JsonObject root = Files.isRegularFile(configFile) ? parseObject(configFile) : null;
		JsonObject scheduled = object(root, "scheduled_backup");
		boolean enabled = boolValue(scheduled, "enabled", false);
		String interval = stringOrNull(scheduled, "interval");
		String crontab = stringOrNull(scheduled, "crontab");
		if (scheduled == null
				|| (!scheduled.has("interval") && !scheduled.has("crontab"))
				|| (interval == null && crontab == null)) {
			interval = "12h";
			crontab = null;
		}
		String jitter = stringValue(scheduled, "jitter", "10s");
		List<String> blacklist = stringList(scheduled == null ? null : scheduled.get("require_online_players_blacklist"));
		JsonObject prune = object(root, "prune");
		JsonObject pruneScheduled = object(prune, "scheduled_backup");

		Map<String, Object> output = new LinkedHashMap<>();
		output.put("configPath", DISPLAY_PATH);
		output.put("configExists", root != null);
		output.put("enabled", enabled);
		output.put("mode", crontab != null && interval == null ? "crontab" : "interval");
		output.put("interval", interval);
		output.put("crontab", crontab);
		output.put("jitter", jitter);
		output.put("reset_timer_on_backup", boolValue(scheduled, "reset_timer_on_backup", true));
		output.put("require_online_players", boolValue(scheduled, "require_online_players", false));
		output.put("require_online_players_blacklist", blacklist);
		output.put("pre_backup_notice", boolValue(scheduled, "pre_backup_notice", false));
		output.put("pre_backup_notice_delay", stringValue(scheduled, "pre_backup_notice_delay", "10s"));
		Map<String, Object> pruneOutput = new LinkedHashMap<>();
		pruneOutput.put("enabled", boolValue(pruneScheduled, "enabled", false));
		pruneOutput.put("max_amount", intValue(pruneScheduled, "max_amount", 0));
		pruneOutput.put("max_lifetime", stringValue(pruneScheduled, "max_lifetime", "0s"));
		output.put("prune", pruneOutput);
		return output;
	}

	static Map<String, Object> write(Path configFile, Map<String, Object> body, Path pbFilesDirectory)
			throws IOException {
		JsonObject root = Files.isRegularFile(configFile)
				? parseObject(configFile)
				: createBaseConfig(pbFilesDirectory);

		boolean enabled = bool(body.get("enabled"), false);
		String mode = stringValue(body.get("mode"), "").trim().toLowerCase(Locale.ROOT);
		String interval = stringOrNull(body.get("interval"));
		String crontab = stringOrNull(body.get("crontab"));
		if (mode.isBlank()) {
			mode = (crontab != null && interval == null) ? "crontab" : "interval";
		}
		if (!mode.equals("interval") && !mode.equals("crontab")) {
			throw new IllegalArgumentException("计划模式只能为 interval 或 crontab");
		}
		if (mode.equals("interval")) {
			if (interval == null || interval.isBlank()) {
				throw new IllegalArgumentException("固定间隔模式必须填写间隔时间");
			}
			if (durationSeconds(interval, "间隔时间") <= 0) {
				throw new IllegalArgumentException("间隔时间必须大于 0");
			}
			crontab = null;
		} else {
			if (crontab == null || crontab.isBlank()) {
				throw new IllegalArgumentException("Crontab 模式必须填写 5 段表达式");
			}
			crontab = crontab.trim().replaceAll("\\s+", " ");
			validateCrontab(crontab);
			interval = null;
		}

		String jitter = stringValue(body.get("jitter"), "10s").trim();
		if (durationSeconds(jitter, "随机延迟") < 0) {
			throw new IllegalArgumentException("随机延迟不能小于 0");
		}
		boolean resetTimer = bool(body.get("reset_timer_on_backup"), true);
		boolean requireOnline = bool(body.get("require_online_players"), false);
		List<String> blacklist = normalizeBlacklist(body.get("require_online_players_blacklist"));
		boolean preNotice = bool(body.get("pre_backup_notice"), false);
		String preNoticeDelay = stringValue(body.get("pre_backup_notice_delay"), "10s").trim();
		if (durationSeconds(preNoticeDelay, "备份前提示延迟") <= 0) {
			throw new IllegalArgumentException("备份前提示延迟必须大于 0");
		}

		JsonObject scheduled = object(root, "scheduled_backup");
		if (scheduled == null) {
			scheduled = new JsonObject();
			root.add("scheduled_backup", scheduled);
		}
		scheduled.addProperty("enabled", enabled);
		if (interval == null) scheduled.add("interval", JsonNull.INSTANCE);
		else scheduled.addProperty("interval", interval);
		if (crontab == null) scheduled.add("crontab", JsonNull.INSTANCE);
		else scheduled.addProperty("crontab", crontab);
		scheduled.addProperty("jitter", jitter);
		scheduled.addProperty("reset_timer_on_backup", resetTimer);
		scheduled.addProperty("require_online_players", requireOnline);
		JsonArray blacklistArray = new JsonArray();
		for (String pattern : blacklist) blacklistArray.add(pattern);
		scheduled.add("require_online_players_blacklist", blacklistArray);
		scheduled.addProperty("pre_backup_notice", preNotice);
		scheduled.addProperty("pre_backup_notice_delay", preNoticeDelay);

		Object pruneValue = body.get("prune");
		if (pruneValue instanceof Map<?, ?> pruneInput) {
			JsonObject prune = object(root, "prune");
			if (prune == null) {
				prune = new JsonObject();
				root.add("prune", prune);
			}
			JsonObject pruneScheduled = object(prune, "scheduled_backup");
			if (pruneScheduled == null) {
				pruneScheduled = new JsonObject();
				prune.add("scheduled_backup", pruneScheduled);
			}
			if (pruneInput.containsKey("enabled")) {
				pruneScheduled.addProperty("enabled", bool(pruneInput.get("enabled"), false));
			}
			if (pruneInput.containsKey("max_amount")) {
				int maxAmount = integer(pruneInput.get("max_amount"), 0);
				if (maxAmount < 0) throw new IllegalArgumentException("计划备份最大保留份数不能小于 0");
				pruneScheduled.addProperty("max_amount", maxAmount);
			}
			if (pruneInput.containsKey("max_lifetime")) {
				String maxLifetime = stringValue(pruneInput.get("max_lifetime"), "0s").trim();
				if (durationSeconds(maxLifetime, "计划备份最长保留时间") < 0) {
					throw new IllegalArgumentException("计划备份最长保留时间不能小于 0");
				}
				pruneScheduled.addProperty("max_lifetime", maxLifetime);
			}
		}

		Files.createDirectories(configFile.getParent());
		if (Files.isRegularFile(configFile)) {
			Files.copy(
					configFile,
					configFile.resolveSibling(configFile.getFileName() + ".pre-schedule-edit.bak"),
					StandardCopyOption.REPLACE_EXISTING
			);
		}
		Path temporary = configFile.resolveSibling(configFile.getFileName() + ".primebackup.tmp");
		Files.writeString(temporary, GSON.toJson(root), StandardCharsets.UTF_8);
		try {
			Files.move(temporary, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException ignored) {
			Files.move(temporary, configFile, StandardCopyOption.REPLACE_EXISTING);
		}
		Map<String, Object> output = new LinkedHashMap<>(read(configFile));
		output.put("saved", true);
		return output;
	}

	private static JsonObject createBaseConfig(Path pbFilesDirectory) {
		JsonObject root = new JsonObject();
		root.addProperty("enabled", true);
		root.addProperty("debug", false);
		if (pbFilesDirectory != null) {
			root.addProperty("storage_root", pbFilesDirectory.toAbsolutePath().normalize().toString());
		}
		root.addProperty("concurrency", 1);
		JsonObject backup = new JsonObject();
		backup.addProperty("source_root_use_mcdr_working_directory", true);
		backup.addProperty("source_root", "./server");
		JsonArray targets = new JsonArray();
		targets.add("world");
		backup.add("targets", targets);
		root.add("backup", backup);
		root.add("scheduled_backup", new JsonObject());
		return root;
	}

	private static JsonObject parseObject(Path configFile) throws IOException {
		try {
			JsonElement parsed = JsonParser.parseString(Files.readString(configFile, StandardCharsets.UTF_8));
			if (!parsed.isJsonObject()) {
				throw new IOException("PrimeBackup config.json 根节点不是 JSON 对象");
			}
			return parsed.getAsJsonObject();
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			throw new IOException("无法解析 PrimeBackup config.json：" + e.getMessage(), e);
		}
	}

	private static JsonObject object(JsonObject parent, String key) {
		if (parent == null || !parent.has(key) || !parent.get(key).isJsonObject()) return null;
		return parent.getAsJsonObject(key);
	}

	private static boolean boolValue(JsonObject object, String key, boolean fallback) {
		if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()) return fallback;
		try {
			return object.get(key).getAsBoolean();
		} catch (Exception ignored) {
			return fallback;
		}
	}

	private static int intValue(JsonObject object, String key, int fallback) {
		if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()) return fallback;
		try {
			return object.get(key).getAsInt();
		} catch (Exception ignored) {
			return fallback;
		}
	}

	private static String stringOrNull(JsonObject object, String key) {
		if (object == null || !object.has(key) || object.get(key).isJsonNull()) return null;
		JsonElement value = object.get(key);
		if (!value.isJsonPrimitive()) return null;
		String text = value.getAsString();
		return text.isBlank() ? null : text;
	}

	private static String stringValue(JsonObject object, String key, String fallback) {
		String value = stringOrNull(object, key);
		return value == null ? fallback : value;
	}

	private static String stringOrNull(Object value) {
		if (value == null) return null;
		String text = String.valueOf(value).trim();
		return text.isEmpty() ? null : text;
	}

	private static String stringValue(Object value, String fallback) {
		String text = stringOrNull(value);
		return text == null ? fallback : text;
	}

	private static boolean bool(Object value, boolean fallback) {
		if (value == null) return fallback;
		if (value instanceof Boolean bool) return bool;
		String text = String.valueOf(value).trim();
		if (text.equalsIgnoreCase("true") || text.equals("1")) return true;
		if (text.equalsIgnoreCase("false") || text.equals("0")) return false;
		return fallback;
	}

	private static int integer(Object value, int fallback) {
		if (value instanceof Number number) return number.intValue();
		try {
			return Integer.parseInt(String.valueOf(value).trim());
		} catch (Exception ignored) {
			return fallback;
		}
	}

	private static List<String> stringList(Object value) {
		List<String> output = new ArrayList<>();
		if (value instanceof JsonArray array) {
			for (JsonElement item : array) {
				if (item.isJsonPrimitive()) {
					String text = item.getAsString().trim();
					if (!text.isEmpty()) output.add(text);
				}
			}
		} else if (value instanceof List<?> list) {
			for (Object item : list) {
				if (item != null) {
					String text = String.valueOf(item).trim();
					if (!text.isEmpty()) output.add(text);
				}
			}
		} else if (value instanceof String text) {
			for (String line : text.split("\\R")) {
				if (!line.trim().isEmpty()) output.add(line.trim());
			}
		}
		return output;
	}

	private static List<String> normalizeBlacklist(Object value) {
		List<String> raw = stringList(value);
		if (raw.size() > 200) throw new IllegalArgumentException("在线玩家排除规则不能超过 200 条");
		List<String> output = new ArrayList<>();
		for (String pattern : raw) {
			if (pattern.length() > 200) {
				throw new IllegalArgumentException("在线玩家排除规则长度不能超过 200 个字符");
			}
			try {
				Pattern.compile(pattern);
			} catch (Exception e) {
				throw new IllegalArgumentException("在线玩家排除规则不是有效正则：" + pattern);
			}
			output.add(pattern);
		}
		return output;
	}

	private static double durationSeconds(String raw, String field) {
		if (raw == null || raw.isBlank()) {
			throw new IllegalArgumentException(field + "不能为空");
		}
		java.util.regex.Matcher matcher = DURATION.matcher(raw.trim());
		if (!matcher.matches()) {
			throw new IllegalArgumentException(
					field + "格式无效，应类似 30s、10m、6h、2d"
			);
		}
		double value;
		try {
			value = Double.parseDouble(matcher.group(1));
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(field + "数值无效");
		}
		if (!Double.isFinite(value)) {
			throw new IllegalArgumentException(field + "数值无效");
		}
		String unit = matcher.group(2).toLowerCase(Locale.ROOT);
		double multiplier = switch (unit) {
			case "ms" -> 0.001;
			case "s", "sec" -> 1;
			case "m", "min" -> 60;
			case "h", "hour" -> 3600;
			case "d", "day" -> 86400;
			case "mon", "month" -> 86400 * 30;
			case "y", "year" -> 86400 * 365;
			default -> throw new IllegalArgumentException(field + "单位无效");
		};
		return value * multiplier;
	}

	private static void validateCrontab(String crontab) {
		String[] fields = crontab.trim().split("\\s+");
		if (fields.length != 5) {
			throw new IllegalArgumentException("Crontab 必须包含 5 段：分 时 日 月 星期");
		}
		validateCronField(fields[0], 0, 59, Map.of(), "分钟");
		validateCronField(fields[1], 0, 23, Map.of(), "小时");
		validateCronField(fields[2], 1, 31, Map.of(), "日期");
		validateCronField(fields[3], 1, 12, MONTH_NAMES, "月份");
		validateCronField(fields[4], 0, 6, WEEKDAY_NAMES, "星期");
	}

	private static void validateCronField(
			String field,
			int min,
			int max,
			Map<String, Integer> names,
			String label
	) {
		for (String token : field.split(",", -1)) {
			if (token.isEmpty()) throw new IllegalArgumentException("Crontab " + label + "包含空项");
			String basis = token;
			String stepPart = null;
			int slash = token.indexOf('/');
			if (slash >= 0) {
				basis = token.substring(0, slash);
				stepPart = token.substring(slash + 1);
				if (stepPart.isEmpty()) throw new IllegalArgumentException("Crontab " + label + "步长无效");
			}
			if (stepPart != null) {
				int step = parseCronNumber(stepPart, 0, 9999, Map.of(), label + "步长");
				if (step <= 0) throw new IllegalArgumentException("Crontab " + label + "步长必须大于 0");
			}
			if (basis.equals("*")) continue;
			int dash = basis.indexOf('-');
			if (dash >= 0) {
				int start = parseCronNumber(basis.substring(0, dash), min, max, names, label);
				int end = parseCronNumber(basis.substring(dash + 1), min, max, names, label);
				if (start > end) {
					throw new IllegalArgumentException("Crontab " + label + "范围起点不能大于终点");
				}
			} else {
				parseCronNumber(basis, min, max, names, label);
			}
		}
	}

	private static int parseCronNumber(
			String raw,
			int min,
			int max,
			Map<String, Integer> names,
			String label
	) {
		String text = raw.trim().toLowerCase(Locale.ROOT);
		if (text.isEmpty()) throw new IllegalArgumentException("Crontab " + label + "为空");
		Integer named = names.get(text);
		int number;
		try {
			number = named != null ? named : Integer.parseInt(text);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("Crontab " + label + "包含无效值：" + raw);
		}
		if (number < min || number > max) {
			throw new IllegalArgumentException("Crontab " + label + "超出范围 " + min + "-" + max + "：" + raw);
		}
		return number;
	}
}

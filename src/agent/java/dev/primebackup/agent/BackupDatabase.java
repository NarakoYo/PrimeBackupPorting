/*
 * PrimeBackup Porting - Read-only SQLite access for Prime Backup snapshot metadata while instances are offline.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class BackupDatabase {
	private static final Gson GSON = new Gson();
	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter
			.ofPattern("yyyy-MM-dd HH:mm:ss")
			.withZone(ZoneId.systemDefault());

	private BackupDatabase() {
	}

	static Result read(Path database, int limit) {
		int safeLimit = Math.max(1, Math.min(limit, 2000));
		if (!Files.isRegularFile(database)) {
			return new Result(false, "尚未生成 PrimeBackup 备份数据库", 0, 0L, 0L, List.of());
		}
		try {
			org.sqlite.SQLiteConfig config = new org.sqlite.SQLiteConfig();
			config.setReadOnly(true);
			String url = "jdbc:sqlite:" + database.toAbsolutePath().normalize();
			try (Connection connection = config.createConnection(url)) {
				long total = 0L;
				long totalRawSize = 0L;
				long totalStoredSize = 0L;
				try (Statement statement = connection.createStatement();
						ResultSet aggregate = statement.executeQuery("""
								SELECT COUNT(*),
								       COALESCE(SUM(file_raw_size_sum), 0),
								       COALESCE(SUM(file_stored_size_sum), 0)
								FROM backup
								""")) {
					if (aggregate.next()) {
						total = aggregate.getLong(1);
						totalRawSize = aggregate.getLong(2);
						totalStoredSize = aggregate.getLong(3);
					}
				} catch (Exception missingTable) {
					return new Result(true, "", 0, 0L, 0L, List.of());
				}
				List<Map<String, Object>> backups = new ArrayList<>();
				String sql = """
						SELECT id, timestamp, timestamp_ns_part, creator, comment, targets, tags,
						       file_count, file_raw_size_sum, file_stored_size_sum
						FROM backup
						ORDER BY timestamp DESC, timestamp_ns_part DESC, id DESC
						LIMIT ?
						""";
				try (PreparedStatement select = connection.prepareStatement(sql)) {
					select.setInt(1, safeLimit);
					try (ResultSet rows = select.executeQuery()) {
						while (rows.next()) {
							long id = rows.getLong("id");
							long timestampSeconds = rows.getLong("timestamp");
							long timestampNanos = rows.getLong("timestamp_ns_part");
							long timestampNs = timestampSeconds * 1_000_000_000L + timestampNanos;
							long timestampMs = timestampSeconds * 1_000L + timestampNanos / 1_000_000L;
							long fileCount = rows.getLong("file_count");
							long rawSize = rows.getLong("file_raw_size_sum");
							long storedSize = rows.getLong("file_stored_size_sum");
							Map<String, Object> backup = new LinkedHashMap<>();
							backup.put("id", id);
							backup.put("timestamp", timestampMs);
							backup.put("timestampMs", timestampMs);
							backup.put("timestampNs", Long.toString(timestampNs));
							backup.put("date", DATE_FORMAT.format(Instant.ofEpochMilli(timestampMs)));
							backup.put("creator", safeString(rows.getString("creator")));
							backup.put("comment", safeString(rows.getString("comment")));
							backup.put("targets", parseJsonList(rows.getString("targets")));
							backup.put("tags", parseJsonMap(rows.getString("tags")));
							backup.put("fileCount", fileCount);
							backup.put("rawSize", rawSize);
							backup.put("storedSize", storedSize);
							backup.put("syncKey", syncKey(
									Long.toString(timestampNs),
									safeString(rows.getString("comment")),
									fileCount,
									rawSize
							));
							backups.add(backup);
						}
					}
				}
				return new Result(true, "", Math.toIntExact(total), totalRawSize, totalStoredSize, backups);
			}
		} catch (Exception e) {
			String message = e.getMessage();
			return new Result(
					false,
					message == null || message.isBlank() ? "读取 PrimeBackup 数据库失败" : message,
					0,
					0L,
					0L,
					List.of()
			);
		}
	}

	static String syncKey(Map<String, Object> backup) {
		return backup == null ? "" : String.valueOf(backup.getOrDefault("syncKey", ""));
	}

	private static String syncKey(String timestampNs, String comment, long fileCount, long rawSize) {
		try {
			byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(
					(timestampNs + "|" + comment + "|" + fileCount + "|" + rawSize)
							.getBytes(java.nio.charset.StandardCharsets.UTF_8)
			);
			return java.util.HexFormat.of().formatHex(digest);
		} catch (Exception ignored) {
			return timestampNs + "|" + comment + "|" + fileCount + "|" + rawSize;
		}
	}

	private static String safeString(String value) {
		return value == null ? "" : value;
	}

	private static List<String> parseJsonList(String value) {
		if (value == null || value.isBlank()) {
			return List.of();
		}
		try {
			List<String> parsed = GSON.fromJson(value, new TypeToken<List<String>>() { }.getType());
			return parsed == null ? List.of() : parsed;
		} catch (Exception ignored) {
			return List.of();
		}
	}

	private static Map<String, Object> parseJsonMap(String value) {
		if (value == null || value.isBlank()) {
			return Map.of();
		}
		try {
			Map<String, Object> parsed = GSON.fromJson(value, new TypeToken<LinkedHashMap<String, Object>>() { }.getType());
			return parsed == null ? Map.of() : parsed;
		} catch (Exception ignored) {
			return Map.of();
		}
	}

	record Result(
			boolean available,
			String error,
			int total,
			long totalRawSize,
			long totalStoredSize,
			List<Map<String, Object>> backups
	) {
		Map<String, Object> summary() {
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("available", available);
			output.put("error", error);
			output.put("total", total);
			output.put("totalRawSize", totalRawSize);
			output.put("totalStoredSize", totalStoredSize);
			return output;
		}
	}
}

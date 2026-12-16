/*
 * PrimeBackup Porting - Read-only SQLite access for command audit history while instances are offline.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.Gson;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class AuditDatabase {
	private static final Gson GSON = new Gson();
	private static final int RETENTION = 5000;

	private AuditDatabase() {
	}

	static Result read(Path database, int limit) {
		int safeLimit = Math.max(1, Math.min(limit, 1000));
		if (!Files.isRegularFile(database)) {
			return new Result(List.of(), 0, RETENTION, false, "尚未生成命令审计数据库");
		}
		try {
			org.sqlite.SQLiteConfig config = new org.sqlite.SQLiteConfig();
			config.setReadOnly(true);
			String url = "jdbc:sqlite:" + database.toAbsolutePath().normalize();
			try (Connection connection = config.createConnection(url)) {
				int total = 0;
				try (Statement statement = connection.createStatement();
						ResultSet count = statement.executeQuery("SELECT COUNT(*) FROM command_audit")) {
					if (count.next()) total = count.getInt(1);
				} catch (Exception missingTable) {
					return new Result(List.of(), 0, RETENTION, true, "");
				}
				List<Map<String, Object>> events = new ArrayList<>();
				String sql = """
						SELECT id, timestamp_utc, actor, source, category, command,
						       dimension, x, y, z, result, metadata
						FROM command_audit
						ORDER BY id DESC
						LIMIT ?
						""";
				try (PreparedStatement select = connection.prepareStatement(sql)) {
					select.setInt(1, safeLimit);
					try (ResultSet rows = select.executeQuery()) {
						while (rows.next()) {
							Map<String, Object> event = new LinkedHashMap<>();
							event.put("id", rows.getLong("id"));
							event.put("timestampUtc", rows.getString("timestamp_utc"));
							event.put("actor", rows.getString("actor"));
							event.put("source", rows.getString("source"));
							event.put("category", rows.getString("category"));
							event.put("command", rows.getString("command"));
							event.put("dimension", rows.getString("dimension"));
							event.put("x", rows.getObject("x"));
							event.put("y", rows.getObject("y"));
							event.put("z", rows.getObject("z"));
							event.put("result", rows.getString("result"));
							String metadata = rows.getString("metadata");
							if (metadata != null && !metadata.isBlank()) {
								try {
									event.put("metadata", GSON.fromJson(metadata, Object.class));
								} catch (Exception ignored) {
									event.put("metadata", metadata);
								}
							}
							events.add(event);
						}
					}
				}
				return new Result(events, total, RETENTION, true, "");
			}
		} catch (Exception e) {
			String message = e.getMessage();
			return new Result(
					List.of(),
					0,
					RETENTION,
					false,
					message == null || message.isBlank() ? "读取审计数据库失败" : message
			);
		}
	}

	record Result(
			List<Map<String, Object>> events,
			int total,
			int retention,
			boolean available,
			String error
	) {
	}
}

/*
 * PrimeBackup Porting - Regression tests for read-only Prime Backup snapshot inspection.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupDatabaseTest {
	@TempDir
	Path tempDirectory;

	@Test
	void readsSnapshotMetadataAndSummaryWithoutWritingDatabase() throws Exception {
		Path database = tempDirectory.resolve("prime_backup.db");
		try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
				PreparedStatement create = connection.prepareStatement("""
						CREATE TABLE backup (
							id INTEGER PRIMARY KEY AUTOINCREMENT,
							timestamp INTEGER NOT NULL,
							timestamp_ns_part INTEGER NOT NULL,
							creator TEXT NOT NULL,
							comment TEXT NOT NULL,
							targets TEXT NOT NULL,
							tags TEXT NOT NULL,
							fileset_id_base INTEGER NOT NULL,
							fileset_id_delta INTEGER NOT NULL,
							file_count INTEGER NOT NULL,
							file_raw_size_sum INTEGER NOT NULL,
							file_stored_size_sum INTEGER NOT NULL
						)
						""")) {
			create.execute();
			try (PreparedStatement insert = connection.prepareStatement("""
					INSERT INTO backup (
						id, timestamp, timestamp_ns_part, creator, comment, targets, tags,
						fileset_id_base, fileset_id_delta, file_count, file_raw_size_sum, file_stored_size_sum
					) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
					""")) {
				insert.setLong(1, 1);
				insert.setLong(2, 1_700_000_000L);
				insert.setLong(3, 123_000_000L);
				insert.setString(4, "console");
				insert.setString(5, "before update");
				insert.setString(6, "[\"world\"]");
				insert.setString(7, "{\"protected\":true}");
				insert.setLong(8, 1);
				insert.setLong(9, 2);
				insert.setLong(10, 12);
				insert.setLong(11, 4096);
				insert.setLong(12, 1024);
				insert.executeUpdate();
				insert.setLong(1, 2);
				insert.setLong(2, 1_700_000_100L);
				insert.setLong(3, 0);
				insert.setString(4, "scheduled");
				insert.setString(5, "daily backup");
				insert.setString(6, "[\"world\"]");
				insert.setString(7, "{\"temporary\":true}");
				insert.setLong(8, 2);
				insert.setLong(9, 3);
				insert.setLong(10, 3);
				insert.setLong(11, 2048);
				insert.setLong(12, 512);
				insert.executeUpdate();
			}
		}

		BackupDatabase.Result result = BackupDatabase.read(database, 10);

		assertTrue(result.available());
		assertEquals(2, result.total());
		assertEquals(6144L, result.totalRawSize());
		assertEquals(1536L, result.totalStoredSize());
		List<Map<String, Object>> backups = result.backups();
		assertEquals(2, backups.size());
		assertEquals(2L, ((Number) backups.get(0).get("id")).longValue());
		assertEquals("daily backup", backups.get(0).get("comment"));
		assertEquals(List.of("world"), backups.get(0).get("targets"));
		Map<?, ?> tags = (Map<?, ?>) backups.get(0).get("tags");
		assertEquals(true, tags.get("temporary"));
		assertEquals(3L, ((Number) backups.get(0).get("fileCount")).longValue());
		assertFalse(String.valueOf(backups.get(0).get("syncKey")).isBlank());
		assertTrue(String.valueOf(backups.get(1).get("timestampNs")).endsWith("123000000"));
	}

	@Test
	void reportsMissingDatabaseWithoutCreatingIt() {
		Path database = tempDirectory.resolve("missing").resolve("prime_backup.db");

		BackupDatabase.Result result = BackupDatabase.read(database, 10);

		assertFalse(result.available());
		assertEquals(0, result.total());
		assertFalse(Files.exists(database));
	}
}

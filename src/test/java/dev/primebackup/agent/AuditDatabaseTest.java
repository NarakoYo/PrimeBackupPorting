/*
 * PrimeBackup Porting - Regression tests for offline SQLite command-audit reads.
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
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditDatabaseTest {
	@TempDir
	Path tempDirectory;

	@Test
	void readsHistoryFromClosedInstanceDatabase() throws Exception {
		Path database = tempDirectory.resolve("command-audit.sqlite3");
		try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
				Statement statement = connection.createStatement()) {
			statement.executeUpdate("""
					CREATE TABLE command_audit (
					  id INTEGER PRIMARY KEY AUTOINCREMENT,
					  timestamp_utc TEXT NOT NULL,
					  actor TEXT NOT NULL,
					  source TEXT NOT NULL,
					  category TEXT NOT NULL,
					  command TEXT NOT NULL,
					  dimension TEXT,
					  x REAL,
					  y REAL,
					  z REAL,
					  result TEXT NOT NULL,
					  metadata TEXT
					)
					""");
			statement.executeUpdate("""
					INSERT INTO command_audit(
					  timestamp_utc, actor, source, category, command,
					  dimension, x, y, z, result, metadata
					) VALUES (
					  '2026-12-16T00:00:00.000Z', 'Steve', 'player:player',
					  'prime_backup', '!!pb make test', 'minecraft:overworld',
					  1.5, 64, -3.5, 'accepted', '{"instance":"test"}'
					)
					""");
		}
		AuditDatabase.Result result = AuditDatabase.read(database, 50);
		assertTrue(result.available());
		assertEquals(1, result.total());
		assertEquals(1, result.events().size());
		assertEquals("Steve", result.events().get(0).get("actor"));
		assertEquals("!!pb make test", result.events().get(0).get("command"));

		AuditDatabase.Result missing = AuditDatabase.read(
				tempDirectory.resolve("missing.sqlite3"),
				50
		);
		assertFalse(missing.available());
		assertTrue(Files.notExists(tempDirectory.resolve("missing.sqlite3")));
	}
}

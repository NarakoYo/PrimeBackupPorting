/*
 * PrimeBackup Porting - Regression tests for Prime Backup scheduled-backup visual configuration.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupScheduleStoreTest {
	@TempDir
	Path tempDirectory;

	@Test
	void readsDefaultsWhenPrimeBackupConfigIsMissing() throws Exception {
		Map<String, Object> schedule = BackupScheduleStore.read(
				tempDirectory.resolve("mcdr/config/prime_backup/config.json")
		);

		assertEquals(false, schedule.get("configExists"));
		assertEquals(false, schedule.get("enabled"));
		assertEquals("interval", schedule.get("mode"));
		assertEquals("12h", schedule.get("interval"));
		assertEquals("10s", schedule.get("jitter"));
		assertEquals(true, schedule.get("reset_timer_on_backup"));
		assertEquals(List.of(), schedule.get("require_online_players_blacklist"));
	}

	@Test
	void writesIntervalSchedulePreservesExistingConfigAndCreatesBackup() throws Exception {
		Path workspace = tempDirectory.resolve("instance-workspace");
		Path configFile = workspace.resolve("mcdr/config/prime_backup/config.json");
		Files.createDirectories(configFile.getParent());
		Files.writeString(configFile, """
				{
				  "enabled": true,
				  "storage_root": "instance/pb_files",
				  "backup": { "targets": ["world"], "source_root": "./server" },
				  "scheduled_backup": { "custom_unknown": "keep-me" },
				  "prune": {
				    "enabled": true,
				    "crontab": "0 4 * * *",
				    "scheduled_backup": { "last": 2, "keep_extra": true }
				  }
				}
				""");

		Map<String, Object> body = new LinkedHashMap<>();
		body.put("enabled", true);
		body.put("mode", "interval");
		body.put("interval", "6h");
		body.put("crontab", "");
		body.put("jitter", "30s");
		body.put("reset_timer_on_backup", true);
		body.put("require_online_players", true);
		body.put("require_online_players_blacklist", List.of("bot_.*"));
		body.put("pre_backup_notice", true);
		body.put("pre_backup_notice_delay", "15s");
		body.put("prune", Map.of(
				"enabled", true,
				"max_amount", 12,
				"max_lifetime", "30d"
		));
		Map<String, Object> saved = BackupScheduleStore.write(
				configFile,
				body,
				workspace.resolve("../pb_files")
		);

		assertEquals(true, saved.get("saved"));
		assertEquals(true, saved.get("enabled"));
		assertEquals("interval", saved.get("mode"));
		assertEquals("6h", saved.get("interval"));
		assertEquals("30s", saved.get("jitter"));
		assertEquals(List.of("bot_.*"), saved.get("require_online_players_blacklist"));
		@SuppressWarnings("unchecked")
		Map<String, Object> prune = (Map<String, Object>) saved.get("prune");
		assertEquals(true, prune.get("enabled"));
		assertEquals(12, ((Number) prune.get("max_amount")).intValue());
		assertEquals("30d", prune.get("max_lifetime"));

		JsonObject root = JsonParser.parseString(Files.readString(configFile)).getAsJsonObject();
		assertEquals("keep-me", root.getAsJsonObject("scheduled_backup").get("custom_unknown").getAsString());
		assertEquals("0 4 * * *", root.getAsJsonObject("prune").get("crontab").getAsString());
		assertEquals(true, root.getAsJsonObject("prune").getAsJsonObject("scheduled_backup")
				.get("keep_extra").getAsBoolean());
		assertTrue(Files.isRegularFile(configFile.resolveSibling("config.json.pre-schedule-edit.bak")));
		assertTrue(Files.readString(configFile.resolveSibling("config.json.pre-schedule-edit.bak"))
				.contains("custom_unknown"));
	}

	@Test
	void createsUsableBaseConfigBeforeFirstInstanceStart() throws Exception {
		Path workspace = tempDirectory.resolve("fresh-workspace");
		Path pbFiles = tempDirectory.resolve("fresh-pb-files");
		Path configFile = workspace.resolve("mcdr/config/prime_backup/config.json");

		BackupScheduleStore.write(
				configFile,
				Map.of(
						"enabled", true,
						"mode", "crontab",
						"crontab", "0 3 * * mon",
						"jitter", "0s",
						"pre_backup_notice_delay", "10s"
				),
				pbFiles
		);

		JsonObject root = JsonParser.parseString(Files.readString(configFile)).getAsJsonObject();
		assertEquals(true, root.get("enabled").getAsBoolean());
		assertEquals(pbFiles.toAbsolutePath().normalize().toString(), root.get("storage_root").getAsString());
		assertEquals("world", root.getAsJsonObject("backup").getAsJsonArray("targets").get(0).getAsString());
		assertEquals("0 3 * * mon", root.getAsJsonObject("scheduled_backup").get("crontab").getAsString());
		assertTrue(root.getAsJsonObject("scheduled_backup").get("interval").isJsonNull());
	}

	@Test
	void rejectsInvalidScheduleValuesBeforeWriting() throws Exception {
		Path configFile = tempDirectory.resolve("config.json");
		Map<String, Object> base = Map.of(
				"enabled", true,
				"mode", "crontab",
				"crontab", "0 3 * *",
				"jitter", "10s",
				"pre_backup_notice_delay", "10s"
		);

		assertThrows(IllegalArgumentException.class, () -> BackupScheduleStore.write(
				configFile,
				Map.of(
						"enabled", true,
						"mode", "crontab",
						"crontab", "0 25 * * *",
						"jitter", "10s",
						"pre_backup_notice_delay", "10s"
				),
				tempDirectory.resolve("pb_files")
		));
		assertFalse(Files.exists(configFile));
		assertThrows(IllegalArgumentException.class, () -> BackupScheduleStore.write(
				configFile,
				base,
				tempDirectory.resolve("pb_files")
		));
		assertThrows(IllegalArgumentException.class, () -> BackupScheduleStore.write(
				configFile,
				Map.of(
						"enabled", true,
						"mode", "interval",
						"interval", "0m",
						"jitter", "10s",
						"pre_backup_notice_delay", "10s"
				),
				tempDirectory.resolve("pb_files")
		));
		assertThrows(IllegalArgumentException.class, () -> BackupScheduleStore.write(
				configFile,
				Map.of(
						"enabled", true,
						"mode", "interval",
						"interval", "6h",
						"jitter", "10s",
						"require_online_players_blacklist", List.of("[invalid"),
						"pre_backup_notice_delay", "10s"
				),
				tempDirectory.resolve("pb_files")
		));
	}
}

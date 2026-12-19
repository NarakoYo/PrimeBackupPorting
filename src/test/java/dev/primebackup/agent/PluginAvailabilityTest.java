/*
 * PrimeBackup Porting - Regression tests for plugin-dependent UI availability detection.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginAvailabilityTest {
	@TempDir
	Path tempDirectory;

	@Test
	void detectsInstalledEnabledAndDisabledPrimeBackupPlugin() throws Exception {
		Path workspace = tempDirectory.resolve("workspace");
		Path plugins = workspace.resolve("mcdr").resolve("plugins");
		assertEquals("missing", primeBackup(workspace).get("state"));
		assertFalse(PluginAvailability.primeBackupEnabled(workspace));

		Files.createDirectories(plugins);
		Files.writeString(plugins.resolve("PrimeBackup.pyz"), "plugin");
		Map<String, Object> enabled = primeBackup(workspace);
		assertEquals(true, enabled.get("installed"));
		assertEquals(true, enabled.get("enabled"));
		assertEquals("enabled", enabled.get("state"));
		assertTrue(PluginAvailability.primeBackupEnabled(workspace));

		Files.move(plugins.resolve("PrimeBackup.pyz"), plugins.resolve("PrimeBackup.pyz.disabled"));
		Map<String, Object> disabled = primeBackup(workspace);
		assertEquals(true, disabled.get("installed"));
		assertEquals(false, disabled.get("enabled"));
		assertEquals("disabled", disabled.get("state"));
		assertFalse(PluginAvailability.primeBackupEnabled(workspace));

		Files.delete(plugins.resolve("PrimeBackup.pyz.disabled"));
		assertEquals("missing", primeBackup(workspace).get("state"));
	}

	@Test
	void doesNotMistakeBridgeOrUnrelatedFilesForPrimeBackup() throws Exception {
		Path workspace = tempDirectory.resolve("workspace");
		Path plugins = workspace.resolve("mcdr").resolve("plugins");
		Files.createDirectories(plugins);

		Files.writeString(plugins.resolve("primebackup_bridge.py"), "bridge");
		Files.writeString(plugins.resolve("PrimeBackupHelper.py"), "unrelated");
		Files.writeString(plugins.resolve("PrimeBackup.txt"), "not a plugin");
		assertFalse(PluginAvailability.primeBackupEnabled(workspace));
		assertEquals("missing", primeBackup(workspace).get("state"));

		Files.writeString(plugins.resolve("PrimeBackup-v1.15.0.pyz"), "plugin");
		assertTrue(PluginAvailability.primeBackupEnabled(workspace));
		assertEquals("enabled", primeBackup(workspace).get("state"));
	}

	@Test
	void recognizesSupportedPluginFormatsAndDirectoryMetadata() throws Exception {
		Path workspace = tempDirectory.resolve("workspace");
		Path plugins = workspace.resolve("mcdr").resolve("plugins");
		Files.createDirectories(plugins.resolve("prime_backup"));
		assertFalse(PluginAvailability.primeBackupEnabled(workspace));

		Files.writeString(plugins.resolve("prime_backup").resolve("mcdreforged.plugin.json"), "{}");
		assertTrue(PluginAvailability.primeBackupEnabled(workspace));
		assertEquals("enabled", primeBackup(workspace).get("state"));

		Files.move(plugins.resolve("prime_backup"), plugins.resolve("prime_backup.disabled"));
		assertFalse(PluginAvailability.primeBackupEnabled(workspace));
		assertEquals("disabled", primeBackup(workspace).get("state"));
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> primeBackup(Path workspace) {
		Map<String, Object> all = PluginAvailability.scan(workspace);
		return (Map<String, Object>) all.get("prime_backup");
	}
}

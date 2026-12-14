/*
 * PrimeBackup Porting
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * Verifies browser-facing payloads never expose host-specific absolute paths.
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PathPrivacyTest {
	@TempDir
	Path tempDirectory;

	@Test
	void sanitizesApiPayloadsAndPreservesUrls() throws Exception {
		Path server = tempDirectory.resolve("server");
		Path workspace = tempDirectory.resolve("workspace");
		Files.createDirectories(server);
		Files.createDirectories(workspace);
		Path jar = server.resolve("fabric-server-mc.26.3.jar");
		Files.writeString(jar, "test");
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("config").resolve("manager.properties"));
		config.update(Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", workspace.toString(),
				"serverJar", jar.getFileName().toString()
		));

		String genericWindowsPath = "C" + ":" + (char) 92 + "Example"
				+ (char) 92 + "secret.txt";
		String json = new com.google.gson.Gson().toJson(Map.of(
				"properties", server.resolve("server.properties").toString(),
				"workspace", workspace.resolve("mcdr").resolve("config.yml").toString(),
				"jar", jar.toString(),
				"log", "trace " + workspace.resolve("runtime").resolve("python.exe")
						+ " and " + genericWindowsPath,
				"url", "https://github.com/NarakoYo/PrimeBackupPorting"
		));
		String sanitized = PathPrivacy.sanitizeJson(json, config);

		assertFalse(sanitized.contains(tempDirectory.toAbsolutePath().normalize().toString()
				.replace("\\", "\\\\")));
		assertFalse(sanitized.contains("Example"));
		assertTrue(sanitized.contains("https://github.com/NarakoYo/PrimeBackupPorting"));
		assertTrue(sanitized.contains("fabric-server-mc.26.3.jar"));
	}
}

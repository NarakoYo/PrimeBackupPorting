/*
 * PrimeBackup Porting - Regression tests for official MCDR permissions.yml parsing and offline UUID lookup.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McdrPermissionsTest {
	@TempDir
	Path tempDirectory;

	@Test
	void readsOfficialMcdrGroupListsAndWritesCompatibleYaml() throws Exception {
		Path file = tempDirectory.resolve("permissions.yml");
		Files.writeString(file, """
				# MCDR permission file
				default_level: helper

				owner:
				- Steve
				admin:
				  - Alex
				helper:
				user: [Bob, "Carol"]
				guest:
				""");

		McdrPermissions.Snapshot parsed = McdrPermissions.read(file);
		assertEquals("helper", parsed.defaultLevel);
		assertEquals("owner", parsed.players.get("Steve"));
		assertEquals("admin", parsed.players.get("Alex"));
		assertEquals("user", parsed.players.get("Bob"));
		assertEquals("user", parsed.players.get("Carol"));

		Map<String, String> players = new LinkedHashMap<>(parsed.players);
		players.put("Dave", "guest");
		McdrPermissions.write(file, "helper", players, ".test.tmp");
		String written = Files.readString(file);
		assertTrue(written.contains("default_level: helper"));
		assertTrue(written.contains("owner:\n- Steve"));
		assertTrue(written.contains("guest:\n- Dave"));
		assertFalse(written.contains("players:"));

		McdrPermissions.Snapshot roundTrip = McdrPermissions.read(file);
		assertEquals(parsed.players.size() + 1, roundTrip.players.size());
		assertEquals("guest", roundTrip.players.get("Dave"));
	}

	@Test
	void migratesLegacyMapFormatAndKeepsHighestDuplicateLevel() throws Exception {
		Path file = tempDirectory.resolve("legacy-permissions.yml");
		Files.writeString(file, """
				default_level: user
				players:
				  Steve: user
				  Alex: admin
				owner:
				- Steve
				""");
		McdrPermissions.Snapshot parsed = McdrPermissions.read(file);
		assertEquals("owner", parsed.players.get("Steve"));
		assertEquals("admin", parsed.players.get("Alex"));
	}

	@Test
	void resolvesLocalUuidToPlayerNameAndRejectsUnknownFormats() throws Exception {
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server);
		Files.writeString(server.resolve("usercache.json"), """
				[{"name":"Steve","uuid":"11111111-1111-1111-1111-111111111111"}]
				""");
		Path configFile = tempDirectory.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(configFile);
		config.update(Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", tempDirectory.resolve("workspace").toString()
		));

		assertEquals("Steve", OfflineAccessStore.resolvePermissionPlayer(config, "11111111111111111111111111111111"));
		IllegalArgumentException unknownUuid = assertThrows(
				IllegalArgumentException.class,
				() -> OfflineAccessStore.resolvePermissionPlayer(config, "22222222-2222-2222-2222-222222222222")
		);
		assertTrue(unknownUuid.getMessage().contains("UUID"));
		assertThrows(
				IllegalArgumentException.class,
				() -> OfflineAccessStore.resolvePermissionPlayer(config, "Steve!")
		);
	}
}

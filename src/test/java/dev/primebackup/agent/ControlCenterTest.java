/*
 * PrimeBackup Porting - Regression tests for confined multi-instance control-plane registration and paths.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlCenterTest {
	@TempDir
	Path tempDirectory;

	@Test
	void createsConfinedDefaultAndAdditionalInstances() throws Exception {
		Path initialRoot = tempDirectory.resolve("initial-server");
		Files.createDirectories(initialRoot);
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=25565\n");
		Files.createDirectories(initialRoot.resolve("mods"));
		Files.writeString(initialRoot.resolve("mods").resolve("primebackup-server-porting-test.jar"), "main-mod");
		Files.writeString(initialRoot.resolve("mods").resolve("fabric-api-test.jar"), "fabric-api");
		Files.writeString(initialRoot.resolve("fabric-server-launch.jar"), "main-server");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", "26680",
				"bridgePort", "26681",
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString()
		));
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");

		try (ControlCenter center = new ControlCenter(rootConfig)) {
			Map<String, Object> initial = center.listInstances();
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> initialItems = (List<Map<String, Object>>) initial.get("instances");
			assertEquals(1, initialItems.size());
			assertEquals("survival", initialItems.get(0).get("id"));
			assertEquals(".", initialItems.get(0).get("serverDirectory"));

			Map<String, Object> created = center.createInstance(Map.of(
					"id", "creative",
					"name", "创造服",
					"role", "creative",
					"description", "独立创造实例",
					"autoStart", false,
					"primary", true
			));
			assertEquals("creative", created.get("id"));
			assertEquals(false, created.get("primary"));
			assertTrue(((Number) created.get("gamePort")).intValue() > 0);
			assertEquals(true, created.get("acceptsTransfers"));
			Path childConfig = initialRoot.resolve("PrimeBackupControl")
					.resolve("instances").resolve("creative").resolve("manager.properties");
			assertTrue(Files.isRegularFile(childConfig));
			java.util.Properties childProperties = new java.util.Properties();
			try (var input = Files.newInputStream(childConfig)) {
				childProperties.load(input);
			}
			assertEquals("workspace", childProperties.getProperty("sharedRuntimeDirectory"));
			assertEquals("true", childProperties.getProperty("controlChild"));
			assertTrue(Files.readString(initialRoot.resolve("PrimeBackupControl")
					.resolve("instances").resolve("creative").resolve("server")
					.resolve("server.properties")).contains("accepts-transfers=true"));
			assertTrue(childConfig.toAbsolutePath().normalize().startsWith(initialRoot.toAbsolutePath().normalize()));
			assertTrue(Files.isRegularFile(initialRoot.resolve("PrimeBackupControl")
					.resolve("instances").resolve("creative").resolve("server")
					.resolve("config").resolve("primebackup").resolve("control-child.properties")));

			Map<String, Object> prepared = center.action(Map.of(
					"id", "creative",
					"action", "prepare_components"
			));
			assertEquals(3, ((List<?>) prepared.get("copied")).size());
			Path childMod = initialRoot.resolve("PrimeBackupControl").resolve("instances")
					.resolve("creative").resolve("server").resolve("mods")
					.resolve("primebackup-server-porting-test.jar");
			assertEquals("main-mod", Files.readString(childMod));
			Path childFabricApi = initialRoot.resolve("PrimeBackupControl").resolve("instances")
					.resolve("creative").resolve("server").resolve("mods")
					.resolve("fabric-api-test.jar");
			assertEquals("fabric-api", Files.readString(childFabricApi));
			Files.writeString(childMod, "child-mod");
			Map<String, Object> preparedAgain = center.action(Map.of(
					"id", "creative",
					"action", "prepare_components"
			));
			assertEquals(0, ((List<?>) preparedAgain.get("copied")).size());
			assertEquals("child-mod", Files.readString(childMod));

			Map<String, Object> proxyPrepared = center.velocityAction(Map.of(
					"action", "prepare_backends",
					"restrictLoopback", true
			));
			assertEquals(true, proxyPrepared.get("accepted"));
			Path primaryProxyConfig = initialRoot.resolve("config").resolve("FabricProxy-Lite.toml");
			Path childProxyConfig = initialRoot.resolve("PrimeBackupControl").resolve("instances")
					.resolve("creative").resolve("server").resolve("config").resolve("FabricProxy-Lite.toml");
			String forwardingSecret = Files.readString(
					initialRoot.resolve("PrimeBackupControl").resolve("velocity").resolve("forwarding.secret")
			).trim();
			assertTrue(forwardingSecret.length() >= 32);
			assertTrue(Files.readString(primaryProxyConfig).contains("secret = \"" + forwardingSecret + "\""));
			assertTrue(Files.readString(childProxyConfig).contains("hackOnlineMode = true"));
			assertTrue(Files.readString(initialRoot.resolve("server.properties")).contains("server-ip=127.0.0.1"));
			assertTrue(Files.isRegularFile(initialRoot.resolve("server.properties.pre-velocity.bak")));
			assertTrue(Files.readString(initialRoot.resolve("PrimeBackupControl").resolve("velocity").resolve("velocity.toml"))
					.contains("player-info-forwarding-mode = \"modern\""));

			Map<String, Object> payload = center.listInstances();
			assertNotNull(payload.get("velocity"));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> items = (List<Map<String, Object>>) payload.get("instances");
			assertEquals(2, items.size());
			assertEquals("survival", center.resolveInstanceId(""));
			assertTrue(center.hasInstance("creative"));
			assertEquals(true, items.stream()
					.filter(item -> "creative".equals(item.get("id")))
					.findFirst()
					.orElseThrow()
					.get("sharedRuntime"));
			assertThrows(IllegalStateException.class, () -> center.switchPlayer(Map.of(
					"sourceInstanceId", "creative",
					"id", "creative",
					"player", "player"
			)));
			assertThrows(IllegalArgumentException.class, () -> center.createInstance(Map.of(
					"id", "../escape",
					"name", "invalid"
			)));
			Path occupied = initialRoot.resolve("PrimeBackupControl").resolve("instances").resolve("occupied");
			Files.createDirectories(occupied);
			Files.writeString(occupied.resolve("keep.txt"), "do-not-overwrite");
			assertThrows(IllegalArgumentException.class, () -> center.createInstance(Map.of(
					"id", "occupied",
					"name", "occupied"
			)));
			assertEquals("do-not-overwrite", Files.readString(occupied.resolve("keep.txt")));
		}
	}

	@Test
	void rejectsRegistryPathsOutsideInitialServerRoot() throws Exception {
		Path initialRoot = tempDirectory.resolve("initial-server");
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", "26780",
				"bridgePort", "26781",
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString()
		));
		Files.writeString(
				initialRoot.resolve("PrimeBackupControl").resolve("instances.json"),
				"""
				{
				  "schemaVersion": 1,
				  "defaultInstanceId": "escape",
				  "instances": [{
				    "id": "escape",
				    "name": "escape",
				    "role": "custom",
				    "enabled": true,
				    "configPath": "../outside.properties",
				    "serverDirectory": "../outside",
				    "workspaceDirectory": "../outside-workspace",
				    "managerPort": 30000,
				    "bridgePort": 31000,
				    "token": "test",
				    "bridgeToken": "test"
				  }]
				}
				"""
		);
		assertThrows(IllegalArgumentException.class, () -> new ControlCenter(rootConfig));
	}

	@Test
	void scansAndImportsParallelServerWithoutModifyingSource() throws Exception {
		Path initialRoot = tempDirectory.resolve("initial-server");
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=25575\n");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", "26880",
				"bridgePort", "26881",
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString()
		));

		int parallelPort;
		try (var probe = new java.net.ServerSocket(0)) {
			parallelPort = probe.getLocalPort();
		}
		Path external = tempDirectory.resolve("parallel-creative");
		Files.createDirectories(external.resolve("world"));
		Files.createDirectories(external.resolve("mods"));
		Files.createDirectories(external.resolve("config").resolve("primebackup"));
		Files.createDirectories(external.resolve("logs"));
		Files.writeString(external.resolve("server.properties"), "server-port=" + parallelPort + "\n");
		Files.writeString(external.resolve("fabric-server-launch.jar"), "parallel-server");
		Files.writeString(external.resolve("mods").resolve("primebackup-server-porting.jar"), "parallel-mod");
		Files.writeString(external.resolve("world").resolve("level.dat"), "parallel-world");
		Files.writeString(external.resolve("logs").resolve("latest.log"), "do-not-copy");
		Path originalManager = external.resolve("config").resolve("primebackup").resolve("manager.properties");
		Files.writeString(originalManager, "port=25580\n");

		try (ControlCenter center = new ControlCenter(rootConfig)) {
			Map<String, Object> scan = center.scanMigration(Map.of(
					"id", "creative",
					"name", "平行创造服",
					"role", "creative",
					"sourceDirectory", external.toString()
			));
			assertEquals(true, scan.get("canImport"));
			assertEquals(true, scan.get("hasServerJar"));
			assertEquals(true, scan.get("hasFabricMod"));
			assertEquals(parallelPort, scan.get("gamePort"));

			Map<String, Object> imported = center.importMigration(Map.of(
					"migrationId", scan.get("migrationId")
			));
			assertEquals(true, imported.get("accepted"));
			Path targetRoot = initialRoot.resolve("PrimeBackupControl").resolve("instances").resolve("creative");
			assertEquals("parallel-world", Files.readString(targetRoot.resolve("server").resolve("world").resolve("level.dat")));
			assertFalse(Files.exists(targetRoot.resolve("server").resolve("logs")));
			assertTrue(Files.isRegularFile(targetRoot.resolve("migration").resolve("original-manager.properties")));
			assertEquals("port=25580\n", Files.readString(originalManager));
			assertTrue(Files.isRegularFile(targetRoot.resolve("migration").resolve("migration.json")));
			assertTrue(Files.readString(targetRoot.resolve("server").resolve("config")
					.resolve("primebackup").resolve("manager.properties")).contains("instanceId=creative"));
		}
	}

	@Test
	void classifiesInstanceScopedApiPaths() {
		assertTrue(ControlCenter.isInstanceScopedPath("/api/v1/status"));
		assertTrue(ControlCenter.isInstanceScopedPath("/api/v1/backups/restore"));
		assertTrue(ControlCenter.isInstanceScopedPath("/api/v1/attached/heartbeat"));
		assertTrue(ControlCenter.isInstanceScopedPath("/api/v1/messages"));
		assertFalse(ControlCenter.isInstanceScopedPath("/api/v1/instances"));
		assertFalse(ControlCenter.isInstanceScopedPath("/api/v1/auth/status"));
		assertFalse(ControlCenter.isInstanceScopedPath("/api/v1/update/check"));
	}

	@Test
	void previewsAndAppliesCrossInstanceAccessSyncWithBackups() throws Exception {
		Path initialRoot = tempDirectory.resolve("access-sync-root");
		Files.createDirectories(initialRoot.resolve("workspace").resolve("mcdr"));
		Files.createDirectories(initialRoot.resolve("mods"));
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");
		Files.writeString(initialRoot.resolve("fabric-server-launch.jar"), "server");
		Files.writeString(initialRoot.resolve("mods").resolve("primebackup-porting.jar"), "mod");
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=25790\nwhite-list=false\nenforce-whitelist=false\nonline-mode=true\n");
		Files.writeString(initialRoot.resolve("whitelist.json"), """
				[{"uuid":"11111111-1111-1111-1111-111111111111","name":"Steve"}]
				""");
		Files.writeString(initialRoot.resolve("ops.json"), """
				[{"uuid":"11111111-1111-1111-1111-111111111111","name":"Steve","level":4,"bypassesPlayerLimit":false}]
				""");
		Files.writeString(initialRoot.resolve("banned-players.json"), """
				[{"uuid":"22222222-2222-2222-2222-222222222222","name":"Griefer","reason":"test"}]
				""");
		Files.writeString(initialRoot.resolve("workspace").resolve("mcdr").resolve("permissions.yml"), """
				default_level: user
				players:
				  Steve: admin
				""");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", "26980",
				"bridgePort", "26981",
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString()
		));

		try (ControlCenter center = new ControlCenter(rootConfig)) {
			center.createInstance(Map.of("id", "creative", "name", "Creative Lab", "role", "creative"));
			Path childDir = initialRoot.resolve("PrimeBackupControl").resolve("instances").resolve("creative");
			Path childServer = childDir.resolve("server");
			Files.writeString(childServer.resolve("server.properties"), """
					server-port=25791
					white-list=true
					enforce-whitelist=true
					online-mode=false
					""");
			Files.writeString(childServer.resolve("whitelist.json"), """
					[{"uuid":"33333333-3333-3333-3333-333333333333","name":"Alex"}]
					""");
			Files.writeString(childServer.resolve("ops.json"), "[]");
			Files.writeString(childServer.resolve("banned-players.json"), "[]");
			Files.createDirectories(childDir.resolve("workspace").resolve("mcdr"));
			Files.writeString(childDir.resolve("workspace").resolve("mcdr").resolve("permissions.yml"), """
					default_level: helper
					players:
					  Alex: user
					""");

			Map<String, Object> preview = center.previewAccessSync(Map.of(
					"sourceInstanceId", "survival",
					"targetInstanceIds", List.of("creative"),
					"sections", List.of(
							"whitelist", "operators", "bannedPlayers",
							"mcdrPermissions", "serverSwitches"
					),
					"mode", "add_missing"
			));
			assertEquals(true, preview.get("canApply"));
			String previewId = String.valueOf(preview.get("previewId"));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> targetPreviews = (List<Map<String, Object>>) preview.get("targets");
			assertEquals(false, targetPreviews.get(0).get("blocked"));
			assertEquals(true, targetPreviews.get(0).get("hasChanges"));

			assertThrows(IllegalArgumentException.class, () -> center.applyAccessSync(Map.of(
					"previewId", previewId,
					"confirm", false
			)));
			Map<String, Object> applied = center.applyAccessSync(Map.of(
					"previewId", previewId,
					"confirm", true
			));
			assertEquals(true, applied.get("accepted"));
			String whitelist = Files.readString(childServer.resolve("whitelist.json"));
			assertTrue(whitelist.contains("Alex"));
			assertTrue(whitelist.contains("Steve"));
			assertTrue(Files.readString(childServer.resolve("ops.json")).contains("Steve"));
			assertTrue(Files.readString(childServer.resolve("banned-players.json")).contains("Griefer"));
			String permissions = Files.readString(childDir.resolve("workspace").resolve("mcdr").resolve("permissions.yml"));
			assertTrue(permissions.contains("Alex: user"));
			assertTrue(permissions.contains("Steve: admin"));
			assertTrue(permissions.contains("default_level: helper"));
			String properties = Files.readString(childServer.resolve("server.properties"));
			assertTrue(properties.contains("white-list=false"));
			assertTrue(properties.contains("online-mode=true"));
			String backupDirectory = String.valueOf(applied.get("backupDirectory"));
			assertTrue(Files.isDirectory(initialRoot.resolve(backupDirectory)));
			assertTrue(Files.isRegularFile(initialRoot.resolve(backupDirectory).resolve("manifest.json")));
			assertTrue(Files.isRegularFile(
					initialRoot.resolve(backupDirectory).resolve("creative").resolve("whitelist.json")
			));

			Files.writeString(initialRoot.resolve("whitelist.json"), """
					[
					  {"uuid":"11111111-1111-1111-1111-111111111111","name":"Steve"},
					  {"uuid":"44444444-4444-4444-4444-444444444444","name":"Bob"}
					]
					""");
			Files.writeString(initialRoot.resolve("workspace").resolve("mcdr").resolve("permissions.yml"), """
					default_level: user
					players:
					  Steve: admin
					  Bob: helper
					""");
			Files.writeString(childServer.resolve("whitelist.json"), """
					[{"uuid":"33333333-3333-3333-3333-333333333333","name":"Alex"}]
					""");
			Files.writeString(childServer.resolve("ops.json"), "[]");
			Files.writeString(childDir.resolve("workspace").resolve("mcdr").resolve("permissions.yml"), """
					default_level: helper
					players:
					  Alex: user
					""");
			assertThrows(IllegalArgumentException.class, () -> center.previewAccessSync(Map.of(
					"sourceInstanceId", "survival",
					"targetInstanceIds", List.of("creative"),
					"sections", List.of("whitelist", "serverSwitches"),
					"selectedPlayers", List.of("Steve")
			)));
			Map<String, Object> selectivePreview = center.previewAccessSync(Map.of(
					"sourceInstanceId", "survival",
					"targetInstanceIds", List.of("creative"),
					"sections", List.of("whitelist", "operators", "mcdrPermissions"),
					"selectedPlayers", List.of("Steve"),
					"mode", "replace"
			));
			assertEquals(true, selectivePreview.get("selective"));
			Map<String, Object> selectiveApplied = center.applyAccessSync(Map.of(
					"previewId", String.valueOf(selectivePreview.get("previewId")),
					"confirm", true
			));
			assertEquals(true, selectiveApplied.get("accepted"));
			String selectiveWhitelist = Files.readString(childServer.resolve("whitelist.json"));
			assertTrue(selectiveWhitelist.contains("Alex"));
			assertTrue(selectiveWhitelist.contains("Steve"));
			assertTrue(!selectiveWhitelist.contains("Bob"));
			String selectivePermissions = Files.readString(
					childDir.resolve("workspace").resolve("mcdr").resolve("permissions.yml")
			);
			assertTrue(selectivePermissions.contains("Alex: user"));
			assertTrue(selectivePermissions.contains("Steve: admin"));
			assertTrue(!selectivePermissions.contains("Bob:"));
			assertTrue(selectivePermissions.contains("default_level: helper"));
		}
	}
}

/*
 * PrimeBackup Porting - Regression tests for confined multi-instance control-plane registration and paths.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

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
	void migrationUsesDirectoryLockInsteadOfSharedPortAndListsDirectories() throws Exception {
		Path initialRoot = tempDirectory.resolve("lock-check-root");
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=25575\n");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", "26890",
				"bridgePort", "26891",
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString()
		));

		try (ServerSocket occupiedPort = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			int sharedPort = occupiedPort.getLocalPort();
			Path copiedSource = tempDirectory.resolve("copied-server");
			Files.createDirectories(copiedSource.resolve("world"));
			Files.createDirectories(copiedSource.resolve("mods"));
			Files.writeString(
					copiedSource.resolve("server.properties"),
					"server-port=" + sharedPort + "\nlevel-name=world\n"
			);
			Files.writeString(copiedSource.resolve("fabric-server-launch.jar"), "server");
			Files.writeString(copiedSource.resolve("mods").resolve("primebackup-server-porting.jar"), "mod");
			Files.writeString(copiedSource.resolve("world").resolve("level.dat"), "copied-world");
			Path sessionLock = copiedSource.resolve("world").resolve("session.lock");
			Files.writeString(sessionLock, "unlocked-copy");

			try (ControlCenter center = new ControlCenter(rootConfig)) {
				Map<String, Object> scanned = center.scanMigration(Map.of(
						"id", "copied",
						"name", "Copied World",
						"role", "creative",
						"sourceDirectory", copiedSource.toString()
				));
				assertEquals(false, scanned.get("running"));
				assertEquals(true, scanned.get("portListening"));
				assertEquals(true, scanned.get("portConflict"));
				assertEquals(true, scanned.get("canImport"));
				assertEquals(1, scanned.get("modCount"));
				assertEquals("world", scanned.get("worldName"));

				Map<String, Object> imported = center.importMigration(Map.of(
						"migrationId", scanned.get("migrationId")
				));
				assertEquals(true, imported.get("accepted"));
				assertEquals("copied-world", Files.readString(
						initialRoot.resolve("PrimeBackupControl").resolve("instances")
								.resolve("copied").resolve("server").resolve("world").resolve("level.dat")
				));

				try (FileChannel channel = FileChannel.open(
						sessionLock,
						StandardOpenOption.READ,
						StandardOpenOption.WRITE
				); FileLock ignored = channel.lock()) {
					Map<String, Object> blocked = center.scanMigration(Map.of(
							"id", "locked-copy",
							"name", "Locked Copy",
							"role", "creative",
							"sourceDirectory", copiedSource.toString()
					));
					assertEquals(true, blocked.get("running"));
					assertEquals(false, blocked.get("canImport"));
					assertEquals(true, blocked.get("directoryLocked"));
				}

				Map<String, Object> browser = center.browseDirectories(tempDirectory.toString());
				@SuppressWarnings("unchecked")
				List<Map<String, Object>> entries = (List<Map<String, Object>>) browser.get("entries");
				assertTrue(entries.stream().anyMatch(entry -> "copied-server".equals(entry.get("name"))
						&& Boolean.TRUE.equals(entry.get("serverCandidate"))));
				assertEquals("copied-server", entries.get(0).get("name"));
			}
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
	void hotReloadsAccessSyncWithoutStoppingRunningMinecraft() throws Exception {
		Path initialRoot = tempDirectory.resolve("hot-sync-root");
		Files.createDirectories(initialRoot.resolve("workspace").resolve("mcdr").resolve("plugins"));
		Files.createDirectories(initialRoot.resolve("mods"));
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		int sourceGamePort = freeLoopbackPort();
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=" + sourceGamePort + "\n");
		Files.writeString(initialRoot.resolve("whitelist.json"), """
				[{"uuid":"11111111-1111-1111-1111-111111111111","name":"Steve"}]
				""");
		Files.writeString(initialRoot.resolve("workspace").resolve("mcdr").resolve("permissions.yml"), """
				default_level: user
				owner:
				admin:
				- Steve
				helper:
				user:
				guest:
				""");
		Files.writeString(
				initialRoot.resolve("workspace").resolve("mcdr").resolve("plugins").resolve("HotPlugin.pyz"),
				"plugin"
		);
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", Integer.toString(freeLoopbackPort()),
				"bridgePort", Integer.toString(freeLoopbackPort()),
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString()
		));

		List<String> commands = new java.util.concurrent.CopyOnWriteArrayList<>();
		HttpServer fakeChildServer = null;
		ServerSocket gamePortSocket = null;
		try (ControlCenter center = new ControlCenter(rootConfig)) {
			Map<String, Object> created = center.createInstance(Map.of(
					"id", "creative",
					"name", "Creative Lab",
					"role", "creative"
			));
			int managerPort = ((Number) created.get("managerPort")).intValue();
			Path childDir = initialRoot.resolve("PrimeBackupControl").resolve("instances").resolve("creative");
			Path targetServer = childDir.resolve("server");
			Files.writeString(targetServer.resolve("server.properties"), """
					server-port=25797
					white-list=true
					enforce-whitelist=false
					online-mode=true
					""");
			Files.writeString(targetServer.resolve("whitelist.json"), """
					[{"uuid":"33333333-3333-3333-3333-333333333333","name":"Alex"}]
					""");
			Files.writeString(targetServer.resolve("ops.json"), "[]");
			Files.writeString(targetServer.resolve("banned-players.json"), "[]");
			Files.createDirectories(childDir.resolve("workspace").resolve("mcdr").resolve("plugins"));
			Files.writeString(childDir.resolve("workspace").resolve("mcdr").resolve("permissions.yml"), """
					default_level: user
					owner:
					admin:
					helper:
					user:
					- Alex
					guest:
					""");

			gamePortSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
			int gamePort = gamePortSocket.getLocalPort();
			Files.writeString(targetServer.resolve("server.properties"), """
					server-port=%d
					white-list=true
					enforce-whitelist=false
					online-mode=true
					accepts-transfers=true
					""".formatted(gamePort));

			fakeChildServer = HttpServer.create(new InetSocketAddress("127.0.0.1", managerPort), 0);
			fakeChildServer.createContext("/api/v1/manager/info", exchange -> {
				byte[] body = "{\"ok\":true,\"controlCenter\":false,\"instanceId\":\"creative\"}"
						.getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
				exchange.close();
			});
			fakeChildServer.createContext("/api/v1/status", exchange -> {
				byte[] body = "{\"mcdrOnline\":true,\"minecraftOnline\":true,\"minecraftActive\":true,\"minecraftStarting\":false}"
						.getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
				exchange.close();
			});
			fakeChildServer.createContext("/api/v1/commands/execute", exchange -> {
				commands.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
				byte[] body = "{\"accepted\":true}".getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(202, body.length);
				exchange.getResponseBody().write(body);
				exchange.close();
			});
			fakeChildServer.start();

			Map<String, Object> preview = center.previewAccessSync(Map.of(
					"sourceInstanceId", "survival",
					"targetInstanceIds", List.of("creative"),
					"sections", List.of("whitelist", "mcdrPermissions", "mcdrPlugins"),
					"mode", "add_missing"
			));
			assertEquals(true, preview.get("canApply"));
			@SuppressWarnings("unchecked")
			Map<String, Object> targetPreview = ((List<Map<String, Object>>) preview.get("targets")).get(0);
			assertEquals(false, targetPreview.get("blocked"));
			assertEquals("hot_reload", targetPreview.get("runtimeMode"));
			@SuppressWarnings("unchecked")
			List<String> plannedCommands = (List<String>) targetPreview.get("hotReloadCommands");
			assertTrue(plannedCommands.contains("whitelist reload"));
			assertTrue(plannedCommands.contains("!!MCDR reload permission"));
			assertTrue(plannedCommands.contains("!!MCDR reload plugin"));

			Map<String, Object> applied = center.applyAccessSync(Map.of(
					"previewId", preview.get("previewId"),
					"confirm", true
			));
			assertEquals(true, applied.get("accepted"));
			assertEquals(3, ((List<?>) applied.get("hotReloaded")).size());
			assertTrue(commands.stream().anyMatch(body -> body.contains("whitelist reload")));
			assertTrue(commands.stream().anyMatch(body -> body.contains("!!MCDR reload permission")));
			assertTrue(commands.stream().anyMatch(body -> body.contains("!!MCDR reload plugin")));
			assertTrue(Files.isRegularFile(
					childDir.resolve("workspace").resolve("mcdr").resolve("plugins").resolve("HotPlugin.pyz")
			));
			McdrPermissions.Snapshot synced = McdrPermissions.read(
					childDir.resolve("workspace").resolve("mcdr").resolve("permissions.yml")
			);
			assertEquals("admin", synced.players.get("Steve"));
			assertEquals("user", synced.players.get("Alex"));
			assertTrue(Files.readString(targetServer.resolve("server.properties")).contains("white-list=true"));
			assertFalse(Files.readString(targetServer.resolve("whitelist.json")).contains("Bob"));

			center.updateInstance(Map.of(
					"id", "creative",
					"transferAddress", "play.example.com:25570"
			));
			Map<String, Object> switched = center.switchPlayer(Map.of(
					"sourceInstanceId", "survival",
					"id", "creative",
					"player", "Alex"
			));
			assertEquals("play.example.com", switched.get("host"));
			assertEquals(25570, switched.get("port"));
			IllegalStateException whitelistError = assertThrows(
					IllegalStateException.class,
					() -> center.switchPlayer(Map.of(
							"sourceInstanceId", "survival",
							"id", "creative",
							"player", "Bob"
					))
			);
			assertTrue(whitelistError.getMessage().contains("白名单"));
			assertThrows(IllegalArgumentException.class, () -> center.updateInstance(Map.of(
					"id", "creative",
					"transferAddress", "http://bad-address/path"
			)));
		} finally {
			if (fakeChildServer != null) fakeChildServer.stop(0);
			if (gamePortSocket != null) gamePortSocket.close();
		}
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
			McdrPermissions.Snapshot permissions = McdrPermissions.read(
					childDir.resolve("workspace").resolve("mcdr").resolve("permissions.yml")
			);
			assertEquals("user", permissions.players.get("Alex"));
			assertEquals("admin", permissions.players.get("Steve"));
			assertEquals("helper", permissions.defaultLevel);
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
			McdrPermissions.Snapshot selectivePermissions = McdrPermissions.read(
					childDir.resolve("workspace").resolve("mcdr").resolve("permissions.yml")
			);
			assertEquals("user", selectivePermissions.players.get("Alex"));
			assertEquals("admin", selectivePermissions.players.get("Steve"));
			assertFalse(selectivePermissions.players.containsKey("Bob"));
			assertEquals("helper", selectivePermissions.defaultLevel);
		}
	}

	@Test
	void previewsAndAppliesWorldSyncWithTargetBackup() throws Exception {
		Path initialRoot = tempDirectory.resolve("world-sync-root");
		Files.createDirectories(initialRoot.resolve("world").resolve("region"));
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.createDirectories(initialRoot.resolve("mods"));
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");
		Files.writeString(initialRoot.resolve("fabric-server-launch.jar"), "server");
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=27490\nlevel-name=world\n");
		Files.writeString(initialRoot.resolve("world").resolve("level.dat"), "source-level");
		Files.writeString(initialRoot.resolve("world").resolve("region").resolve("r.0.0.mca"), "source-region");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", "27480",
				"bridgePort", "27481",
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString()
		));

		try (ControlCenter center = new ControlCenter(rootConfig)) {
			center.createInstance(Map.of("id", "creative", "name", "Creative Lab", "role", "creative"));
			Path childDir = initialRoot.resolve("PrimeBackupControl").resolve("instances").resolve("creative");
			Path childServer = childDir.resolve("server");
			Path targetWorld = childServer.resolve("creative_world");
			Files.createDirectories(targetWorld.resolve("region"));
			Files.writeString(
					childServer.resolve("server.properties"),
					"server-port=27491\nlevel-name=creative_world\nmotd=keep-me\n"
			);
			Files.writeString(targetWorld.resolve("old.dat"), "old-target-world");
			Files.writeString(targetWorld.resolve("region").resolve("old.mca"), "old-region");

			Map<String, Object> preview = center.previewWorldSync(Map.of(
					"sourceInstanceId", "survival",
					"targetInstanceIds", List.of("creative")
			));
			assertEquals(true, preview.get("canApply"));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> targets = (List<Map<String, Object>>) preview.get("targets");
			assertEquals(false, targets.get(0).get("blocked"));
			@SuppressWarnings("unchecked")
			Map<String, Object> changes = (Map<String, Object>) targets.get(0).get("changes");
			assertEquals("world", changes.get("sourceWorldName"));
			assertEquals("creative_world", changes.get("targetWorldName"));
			assertEquals(true, changes.get("targetExists"));

			Map<String, Object> applied = center.applyWorldSync(Map.of(
					"previewId", String.valueOf(preview.get("previewId")),
					"confirm", true
			));
			assertEquals(true, applied.get("accepted"));
			assertEquals("source-level", Files.readString(targetWorld.resolve("level.dat")));
			assertEquals("source-region", Files.readString(targetWorld.resolve("region").resolve("r.0.0.mca")));
			assertFalse(Files.exists(targetWorld.resolve("old.dat")));
			String properties = Files.readString(childServer.resolve("server.properties"));
			assertTrue(properties.contains("level-name=creative_world"));
			assertTrue(properties.contains("motd=keep-me"));
			String backupDirectory = String.valueOf(applied.get("backupDirectory"));
			assertTrue(Files.isRegularFile(initialRoot.resolve(backupDirectory).resolve("manifest.json")));
			assertTrue(Files.isRegularFile(
					initialRoot.resolve(backupDirectory).resolve("creative")
							.resolve("creative_world").resolve("old.dat")
			));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> results = (List<Map<String, Object>>) applied.get("results");
			assertTrue(String.valueOf(results.get(0).get("backupDirectory")).contains("creative"));
		}
	}

	@Test
	void previewsBackupSnapshotSyncAndSkipsExistingSnapshots() throws Exception {
		Path initialRoot = tempDirectory.resolve("backup-sync-root");
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.createDirectories(initialRoot.resolve("pb_files"));
		Files.createDirectories(initialRoot.resolve("workspace").resolve("mcdr").resolve("plugins"));
		Files.writeString(initialRoot.resolve("workspace").resolve("mcdr").resolve("plugins").resolve("PrimeBackup.pyz"), "test");
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=27590\n");
		writeBackupDatabase(initialRoot.resolve("pb_files").resolve("prime_backup.db"), 1, "source snapshot");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", "27580",
				"bridgePort", "27581",
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString()
		));

		try (ControlCenter center = new ControlCenter(rootConfig)) {
			center.createInstance(Map.of("id", "creative", "name", "Creative Lab", "role", "creative"));
			Path childDir = initialRoot.resolve("PrimeBackupControl").resolve("instances").resolve("creative");
			Files.createDirectories(childDir.resolve("workspace").resolve("mcdr").resolve("plugins"));
			Files.writeString(childDir.resolve("workspace").resolve("mcdr").resolve("plugins").resolve("PrimeBackup.pyz"), "test");
			Files.writeString(childDir.resolve("server").resolve("server.properties"), "server-port=27591\n");

			Map<String, Object> preview = center.previewBackupSync(Map.of(
					"sourceInstanceId", "survival",
					"targetInstanceIds", List.of("creative"),
					"backupIds", List.of(1)
			));
			assertEquals(true, preview.get("canApply"));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> targets = (List<Map<String, Object>>) preview.get("targets");
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> willImport = (List<Map<String, Object>>) targets.get(0).get("willImport");
			assertEquals(1, willImport.size());
			assertEquals(true, targets.get(0).get("hasChanges"));
			assertThrows(IllegalArgumentException.class, () -> center.applyBackupSync(Map.of(
					"previewId", String.valueOf(preview.get("previewId")),
					"confirm", false
			)));

			Path targetDb = childDir.resolve("server").resolve("pb_files").resolve("prime_backup.db");
			Files.createDirectories(targetDb.getParent());
			writeBackupDatabase(targetDb, 1, "source snapshot");
			Map<String, Object> duplicatePreview = center.previewBackupSync(Map.of(
					"sourceInstanceId", "survival",
					"targetInstanceIds", List.of("creative"),
					"backupIds", List.of(1)
			));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> duplicateTargets = (List<Map<String, Object>>) duplicatePreview.get("targets");
			assertEquals(false, duplicateTargets.get(0).get("hasChanges"));
			assertEquals(1, ((List<?>) duplicateTargets.get(0).get("skippedDuplicates")).size());
		}
	}

	@Test
	void primaryDefaultsToAutoStartWhileChildrenDefaultOffAndRemainConfigurable() throws Exception {
		Path initialRoot = tempDirectory.resolve("auto-start-server");
		Files.createDirectories(initialRoot.resolve("mods"));
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=25565\n");
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", "26890",
				"bridgePort", "26891",
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString()
		));
		try (ControlCenter center = new ControlCenter(rootConfig)) {
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> initial =
					(List<Map<String, Object>>) center.listInstances().get("instances");
			assertEquals(true, initial.get(0).get("autoStart"));
			center.createInstance(Map.of(
					"id", "creative",
					"name", "创造服",
					"role", "creative",
					"description", "默认不自动启动",
					"autoStart", false
			));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> afterCreate =
					(List<Map<String, Object>>) center.listInstances().get("instances");
			Map<String, Object> creative = afterCreate.stream()
					.filter(item -> "creative".equals(item.get("id")))
					.findFirst()
					.orElseThrow();
			assertEquals(false, creative.get("autoStart"));
			center.updateInstance(Map.of("id", "survival", "autoStart", false));
			center.updateInstance(Map.of("id", "creative", "autoStart", true));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> afterUpdate =
					(List<Map<String, Object>>) center.listInstances().get("instances");
			assertEquals(false, afterUpdate.stream()
					.filter(item -> "survival".equals(item.get("id")))
					.findFirst()
					.orElseThrow()
					.get("autoStart"));
			assertEquals(true, afterUpdate.stream()
					.filter(item -> "creative".equals(item.get("id")))
					.findFirst()
					.orElseThrow()
					.get("autoStart"));
			assertEquals(false, ManagerConfig.loadInspection(rootConfigFile).autoStartServer());
		}
		ManagerConfig reloaded = ManagerConfig.loadInspection(rootConfigFile);
		try (ControlCenter reloadedCenter = new ControlCenter(reloaded)) {
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> items =
					(List<Map<String, Object>>) reloadedCenter.listInstances().get("instances");
			assertEquals(false, items.stream()
					.filter(item -> "survival".equals(item.get("id")))
					.findFirst()
					.orElseThrow()
					.get("autoStart"));
			assertEquals(true, items.stream()
					.filter(item -> "creative".equals(item.get("id")))
					.findFirst()
					.orElseThrow()
					.get("autoStart"));
		}
	}

	@Test
	void persistsSyncScheduleAcrossReloadAndRejectsInvalidTasks() throws Exception {
		Path initialRoot = tempDirectory.resolve("scheduled-sync-server");
		Files.createDirectories(initialRoot.resolve("mods"));
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=25565\n");
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", "26880",
				"bridgePort", "26881",
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString()
		));
		try (ControlCenter center = new ControlCenter(rootConfig)) {
			center.createInstance(Map.of(
					"id", "creative",
					"name", "创造服",
					"role", "creative",
					"description", "定时同步目标",
					"autoStart", false
			));
			Map<String, Object> task = new java.util.LinkedHashMap<>();
			task.put("id", "sync-access");
			task.put("name", "玩家白名单同步");
			task.put("enabled", true);
			task.put("type", "access");
			task.put("sourceInstanceId", "survival");
			task.put("targetInstanceIds", List.of("creative"));
			task.put("sections", List.of("whitelist"));
			task.put("mode", "add_missing");
			Map<String, Object> updated = center.updateSyncSchedule(Map.of(
					"enabled", false,
					"intervalMinutes", 30,
					"stopRunningInstances", true,
					"restoreRunningInstances", true,
					"tasks", List.of(task)
			));
			assertEquals(false, updated.get("enabled"));
			assertEquals(1, ((List<?>) updated.get("tasks")).size());
			assertEquals(false, center.operationStatus().get("active"));
			center.withOperation("定时自动同步", () -> {
				java.util.concurrent.atomic.AtomicReference<Throwable> failure =
						new java.util.concurrent.atomic.AtomicReference<>();
				Thread concurrentAction = new Thread(() -> {
					try {
						center.action(Map.of("id", "creative", "action", "start"));
					} catch (Throwable error) {
						failure.set(error);
					}
				});
				concurrentAction.start();
				concurrentAction.join(5000);
				assertTrue(failure.get() instanceof IllegalStateException);
				assertTrue(failure.get().getMessage().contains("定时自动同步"));
				return null;
			});
			assertTrue(Files.isRegularFile(initialRoot.resolve("PrimeBackupControl").resolve("sync-schedule.json")));
		}
		ManagerConfig reloaded = ManagerConfig.loadInspection(rootConfigFile);
		try (ControlCenter reloadedCenter = new ControlCenter(reloaded)) {
			Map<String, Object> status = reloadedCenter.syncScheduleStatus();
			assertEquals(1, ((List<?>) status.get("tasks")).size());
			Map<String, Object> invalidTask = new java.util.LinkedHashMap<>();
			invalidTask.put("type", "access");
			invalidTask.put("sourceInstanceId", "survival");
			invalidTask.put("targetInstanceIds", List.of("survival"));
			invalidTask.put("sections", List.of("whitelist"));
			assertThrows(IllegalArgumentException.class, () -> reloadedCenter.updateSyncSchedule(Map.of(
					"enabled", false,
					"intervalMinutes", 30,
					"tasks", List.of(invalidTask)
			)));
		}
	}

	@Test
	void aggregatesMessagesAcrossControlCenterAndAllInstances() throws Exception {
		Path initialRoot = tempDirectory.resolve("unified-messages-server");
		Files.createDirectories(initialRoot.resolve("mods"));
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=25565\n");
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", "26960",
				"bridgePort", "26961",
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString(),
				"controlMode", "true",
				"autoStartServer", "false"
		));
		ManagerMessages controlMessages = ManagerMessages.load(
				rootConfigFile.getParent().resolve("manager-messages.json")
		);
		Map<String, Object> rootMessage = controlMessages.add(
				"system",
				"info",
				"控制中心消息",
				"控制中心启动",
				"",
				List.of(),
				null
		).message();
		try (ControlCenter center = new ControlCenter(rootConfig, controlMessages)) {
			center.createInstance(Map.of(
					"id", "creative",
					"name", "创造服",
					"role", "creative",
					"description", "",
					"autoStart", false
			));
			Path childMessagesFile = initialRoot.resolve("PrimeBackupControl")
					.resolve("instances").resolve("creative").resolve("manager-messages.json");
			Map<String, Object> childMessage = ManagerMessages.load(childMessagesFile).add(
					"backup",
					"warning",
					"创造服备份消息",
					"备份完成",
					"",
					List.of(),
					null
			).message();
			Map<String, Object> listed = center.listMessages(200);
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> messages = (List<Map<String, Object>>) listed.get("messages");
			assertEquals(2, messages.size());
			assertEquals(2, ((Number) listed.get("unreadCount")).intValue());
			assertTrue(messages.stream().anyMatch(item -> "控制中心".equals(item.get("instanceName"))));
			assertTrue(messages.stream().anyMatch(item -> "创造服".equals(item.get("instanceName"))));
			Map<String, Object> rootRead = center.markMessageRead(String.valueOf(rootMessage.get("id")));
			assertEquals(true, rootRead.get("read"));
			Map<String, Object> childRead = center.markMessageRead(String.valueOf(childMessage.get("id")));
			assertEquals(true, childRead.get("read"));
			assertEquals(0, ((Number) childRead.get("unreadCount")).intValue());
			Map<String, Object> detail = center.messageDetail(String.valueOf(childMessage.get("id")));
			assertEquals("创造服", detail.get("instanceName"));
			assertEquals(true, center.deleteMessage(String.valueOf(childMessage.get("id"))).get("deleted"));
		}
	}

	@Test
	void resolvesInitialRootFromConfiguredServerWhenHelperRestartsFromConfigDirectory() {
		Path server = tempDirectory.resolve("server-root");
		Path config = server.resolve("config").resolve("primebackup").resolve("manager.properties");
		Path workspace = server.resolve("config").resolve("primebackup").resolve("workspace");
		assertEquals(server, ControlCenter.resolveInitialRoot(
				config,
				server,
				workspace,
				config.getParent()
		));
		assertEquals(server, ControlCenter.resolveInitialRoot(
				config,
				server,
				workspace,
				Path.of("").toAbsolutePath().normalize()
		));
	}

	@Test
	void rejectsForeignManagerPortInsteadOfTreatingItAsOwnInstance() throws Exception {
		int occupiedPort = freeLoopbackPort();
		int bridgePort = freeLoopbackPort();
		int controlPort = freeLoopbackPort();
		int controlBridgePort = freeLoopbackPort();
		Path initialRoot = tempDirectory.resolve("port-conflict-server");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", Integer.toString(controlPort),
				"bridgePort", Integer.toString(controlBridgePort),
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString(),
				"controlMode", "true",
				"autoStartServer", "false"
		));
		Path controlRoot = initialRoot.resolve("PrimeBackupControl");
		Path childDir = controlRoot.resolve("instances").resolve("survival");
		Files.createDirectories(initialRoot.resolve("mods"));
		Files.createDirectories(childDir.resolve("workspace"));
		Files.createDirectories(controlRoot);
		Files.writeString(initialRoot.resolve("server.properties"), "server-port=25565\n");
		Files.writeString(initialRoot.resolve("fabric-server-launch.jar"), "server");
		Files.writeString(initialRoot.resolve("mods").resolve("primebackup-server-porting-test.jar"), "mod");
		Files.writeString(controlRoot.resolve("primebackup-agent.jar"), "test");
		Files.writeString(childDir.resolve("manager.properties"), """
				host=127.0.0.1
				port=%d
				bridgePort=%d
				token=foreign-token
				bridgeToken=foreign-bridge-token
				serverDirectory=.
				workspaceDirectory=PrimeBackupControl/instances/survival/workspace
				controlChild=true
				controlMode=false
				""".formatted(occupiedPort, bridgePort));
		Files.writeString(controlRoot.resolve("instances.json"), """
				{
				  "schemaVersion": 2,
				  "defaultInstanceId": "survival",
				  "instances": [
				    {
				      "id": "survival",
				      "name": "Testing",
				      "role": "survival",
				      "description": "",
				      "primary": true,
				      "enabled": true,
				      "autoStart": false,
				      "configPath": "PrimeBackupControl/instances/survival/manager.properties",
				      "serverDirectory": ".",
				      "workspaceDirectory": "PrimeBackupControl/instances/survival/workspace",
				      "managerPort": %d,
				      "bridgePort": %d,
				      "gamePort": 25565,
				      "token": "registry-token",
				      "bridgeToken": "registry-bridge-token"
				    }
				  ]
				}
				""".formatted(occupiedPort, bridgePort));
		HttpServer foreign = HttpServer.create(new InetSocketAddress("127.0.0.1", occupiedPort), 0);
		foreign.createContext("/health", exchange -> {
			byte[] body = "{\"ok\":true,\"version\":\"foreign\"}".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		foreign.createContext("/api/v1/manager/info", exchange -> {
			String supplied = exchange.getRequestHeaders().getFirst("X-PrimeBackup-Token");
			byte[] body = (supplied != null && supplied.equals("foreign-token")
					? "{\"ok\":true,\"controlCenter\":false}"
					: "{\"error\":\"unauthorized\"}").getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(supplied != null && supplied.equals("foreign-token") ? 200 : 401, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		foreign.start();
		try (ControlCenter center = new ControlCenter(rootConfig)) {
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> items =
					(List<Map<String, Object>>) center.listInstances().get("instances");
			assertEquals(false, items.get(0).get("agentOnline"));
			IOException error = assertThrows(
					IOException.class,
					() -> center.action(Map.of("id", "survival", "action", "start"))
			);
			assertTrue(error.getMessage().contains("Manager 端口"));
			assertTrue(error.getMessage().contains("占用"));
		} finally {
			foreign.stop(0);
		}
	}

	@Test
	void shutdownDoesNotContactUnidentifiedManagerOnSamePortAndToken() throws Exception {
		int managerPort = freeLoopbackPort();
		int bridgePort = freeLoopbackPort();
		Path initialRoot = tempDirectory.resolve("foreign-shutdown-root");
		ManagerConfig rootConfig = prepareMultiInstanceRoot(
				initialRoot,
				freeLoopbackPort(),
				freeLoopbackPort()
		);
		Path controlRoot = initialRoot.resolve("PrimeBackupControl");
		Path instanceDir = controlRoot.resolve("instances").resolve("survival");
		Files.createDirectories(instanceDir.resolve("workspace"));
		Files.writeString(
				instanceDir.resolve("manager.properties"),
				"""
				host=127.0.0.1
				port=%d
				bridgePort=%d
				token=shared-token
				bridgeToken=shared-bridge-token
				serverDirectory=.
				workspaceDirectory=PrimeBackupControl/instances/survival/workspace
				controlChild=true
				controlMode=false
				""".formatted(managerPort, bridgePort),
				StandardCharsets.UTF_8
		);
		Files.writeString(
				controlRoot.resolve("instances.json"),
				"""
				{
				  "schemaVersion": 2,
				  "defaultInstanceId": "survival",
				  "instances": [
				    {
				      "id": "survival",
				      "name": "Testing",
				      "role": "survival",
				      "description": "",
				      "primary": true,
				      "enabled": true,
				      "autoStart": false,
				      "configPath": "PrimeBackupControl/instances/survival/manager.properties",
				      "serverDirectory": ".",
				      "workspaceDirectory": "PrimeBackupControl/instances/survival/workspace",
				      "managerPort": %d,
				      "bridgePort": %d,
				      "gamePort": 25565,
				      "token": "shared-token",
				      "bridgeToken": "shared-bridge-token"
				    }
				  ]
				}
				""".formatted(managerPort, bridgePort),
				StandardCharsets.UTF_8
		);
		AtomicBoolean shutdownRequested = new AtomicBoolean(false);
		HttpServer foreign = HttpServer.create(new InetSocketAddress("127.0.0.1", managerPort), 0);
		foreign.createContext("/api/v1/manager/info", exchange -> {
			byte[] body = "{\"ok\":true,\"controlCenter\":false}"
					.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		foreign.createContext("/api/v1/manager/shutdown", exchange -> {
			shutdownRequested.set(true);
			byte[] body = "{\"accepted\":true}".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(202, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		foreign.start();
		try (ControlCenter center = new ControlCenter(rootConfig)) {
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> items =
					(List<Map<String, Object>>) center.listInstances().get("instances");
			assertEquals(false, items.get(0).get("agentOnline"));
			center.close();
			assertFalse(shutdownRequested.get());
		} finally {
			foreign.stop(0);
		}
	}

	@Test
	void reportsPortConflictAndRejectsConflictingSecondaryDuringBatchStart() throws Exception {
		int gamePort = freeLoopbackPort();
		int controlPort = freeLoopbackPort();
		int controlBridgePort = freeLoopbackPort();
		Path initialRoot = tempDirectory.resolve("port-conflict-warning");
		Path mods = initialRoot.resolve("mods");
		Files.createDirectories(mods);
		Files.writeString(
				initialRoot.resolve("server.properties"),
				"server-port=" + gamePort + "\n",
				StandardCharsets.UTF_8
		);
		Files.writeString(mods.resolve("primebackup-server-porting-test.jar"), "mod");
		Files.writeString(initialRoot.resolve("fabric-server-launch.jar"), "server");
		Path rootConfigFile = initialRoot.resolve("config").resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", Integer.toString(controlPort),
				"bridgePort", Integer.toString(controlBridgePort),
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString(),
				"autoStartServer", "false"
		));
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.writeString(initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"), "test");

		try (ControlCenter center = new ControlCenter(rootConfig)) {
			center.createInstance(Map.of(
					"id", "creative",
					"name", "创造服",
					"role", "creative",
					"autoStart", false
			));
			Path childProperties = initialRoot.resolve("PrimeBackupControl")
					.resolve("instances").resolve("creative").resolve("server")
					.resolve("server.properties");
			Files.writeString(
					childProperties,
					"server-port=" + gamePort + "\n",
					StandardCharsets.UTF_8
			);

			Map<String, Object> list = center.listInstances();
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> items = (List<Map<String, Object>>) list.get("instances");
			Map<String, Object> creative = items.stream()
					.filter(item -> "creative".equals(item.get("id")))
					.findFirst()
					.orElseThrow();
			assertEquals(true, creative.get("portConflict"));
			assertEquals(ErrorCatalog.E_PORT_CONFLICT, creative.get("portConflictCode"));
			String reason = String.valueOf(creative.get("portConflictReason"));
			String primaryName = String.valueOf(items.stream()
					.filter(item -> Boolean.TRUE.equals(item.get("primary")))
					.findFirst()
					.orElseThrow()
					.get("name"));
			assertTrue(reason.contains(primaryName));
			assertTrue(reason.contains(Integer.toString(gamePort)));
			assertFalse(reason.contains(initialRoot.toString()));

			ErrorCatalog.CodedException error = assertThrows(
					ErrorCatalog.CodedException.class,
					() -> center.action(Map.of("id", "creative", "action", "start"))
			);
			assertEquals(ErrorCatalog.E_PORT_CONFLICT, error.code());
			assertFalse(error.getMessage().contains(initialRoot.toString()));

			Files.delete(initialRoot.resolve("fabric-server-launch.jar"));
			Map<String, Object> batch = center.action(Map.of("action", "start_all"));
			assertEquals(0, ((Number) batch.get("succeeded")).intValue());
			assertEquals(2, ((Number) batch.get("failed")).intValue());
			assertTrue(String.valueOf(batch.get("message")).contains(ErrorCatalog.E_PORT_CONFLICT));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> results = (List<Map<String, Object>>) batch.get("results");
			Map<String, Object> creativeResult = results.stream()
					.filter(item -> "creative".equals(item.get("id")))
					.findFirst()
					.orElseThrow();
			assertEquals(false, creativeResult.get("ok"));
			assertEquals(ErrorCatalog.E_PORT_CONFLICT, creativeResult.get("errorCode"));
			assertTrue(String.valueOf(creativeResult.get("error")).contains("网络与端口"));

			Map<String, Object> messages = center.listMessages(50);
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> messageItems =
					(List<Map<String, Object>>) messages.get("messages");
			assertTrue(messageItems.stream().anyMatch(item ->
					String.valueOf(item.get("summary")).contains(ErrorCatalog.E_PORT_CONFLICT)
			));
		}
	}

	@Test
	void deletesSecondaryInstanceOnlyAfterStrictConfirmationAndBacksUpImportantFiles() throws Exception {
		Path initialRoot = tempDirectory.resolve("delete-instance-root");
		ManagerConfig rootConfig = prepareMultiInstanceRoot(
				initialRoot,
				freeLoopbackPort(),
				freeLoopbackPort()
		);
		try (ControlCenter center = new ControlCenter(rootConfig)) {
			Map<String, Object> created = center.createInstance(Map.of(
					"id", "creative",
					"name", "创造服",
					"role", "creative",
					"autoStart", false
			));
			String primaryName = String.valueOf(center.listInstances().get("instances") instanceof List<?> list
					? ((Map<?, ?>) list.stream()
							.filter(item -> Boolean.TRUE.equals(((Map<?, ?>) item).get("primary")))
							.findFirst()
							.orElseThrow()).get("name")
					: "");
			ErrorCatalog.CodedException primaryError = assertThrows(
					ErrorCatalog.CodedException.class,
					() -> center.deleteInstance(Map.of(
							"id", "survival",
							"confirm", "delete-instance",
							"confirmName", primaryName,
							"deleteData", false
					))
			);
			assertEquals(ErrorCatalog.E_PRIMARY_INSTANCE_PROTECTED, primaryError.code());

			ErrorCatalog.CodedException noConfirmation = assertThrows(
					ErrorCatalog.CodedException.class,
					() -> center.deleteInstance(Map.of(
							"id", "creative",
							"confirm", "delete-instance",
							"confirmName", "错误名称",
							"deleteData", false
					))
			);
			assertEquals(ErrorCatalog.E_DELETE_CONFIRMATION_REQUIRED, noConfirmation.code());

			ErrorCatalog.CodedException noDataConfirmation = assertThrows(
					ErrorCatalog.CodedException.class,
					() -> center.deleteInstance(Map.of(
							"id", "creative",
							"confirm", "delete-instance",
							"confirmName", "创造服",
							"deleteData", true,
							"deleteDataConfirmed", false
					))
			);
			assertEquals(ErrorCatalog.E_DELETE_DATA_CONFIRMATION_REQUIRED, noDataConfirmation.code());

			Path instanceDir = initialRoot.resolve("PrimeBackupControl")
					.resolve("instances").resolve("creative");
			Path childServer = instanceDir.resolve("server");
			Files.writeString(
					childServer.resolve("whitelist.json"),
					"[]\n",
					StandardCharsets.UTF_8
			);
			Files.createDirectories(instanceDir.resolve("workspace").resolve("mcdr"));
			Files.writeString(
					instanceDir.resolve("workspace").resolve("mcdr").resolve("config.yml"),
					"language: zh_cn\n",
					StandardCharsets.UTF_8
			);

			Map<String, Object> result = center.deleteInstance(Map.of(
					"id", "creative",
					"confirm", "delete-instance",
					"confirmName", "创造服",
					"deleteData", false
			));
			assertEquals(true, result.get("deleted"));
			assertEquals(false, result.get("dataDeleted"));
			assertTrue(Files.isDirectory(childServer));
			assertTrue(Files.isRegularFile(childServer.resolve("whitelist.json")));
			String backupPath = String.valueOf(result.get("backupPath"));
			assertTrue(backupPath.startsWith(
					"PrimeBackupControl/backups/deleted-instances/creative/"
			));
			assertFalse(backupPath.contains(initialRoot.toString()));
			Path backupDir = initialRoot.resolve(backupPath);
			assertTrue(Files.isRegularFile(backupDir.resolve("manifest.json")));
			assertTrue(Files.isRegularFile(
					backupDir.resolve("server").resolve("whitelist.json")
			));
			assertTrue(Files.isRegularFile(
					backupDir.resolve("workspace").resolve("mcdr").resolve("config.yml")
			));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> items =
					(List<Map<String, Object>>) center.listInstances().get("instances");
			assertFalse(items.stream().anyMatch(item -> "creative".equals(item.get("id"))));
		}
	}

	@Test
	void deletesAllInstanceDataOnlyWithAdditionalConfirmation() throws Exception {
		Path initialRoot = tempDirectory.resolve("delete-all-data-root");
		ManagerConfig rootConfig = prepareMultiInstanceRoot(
				initialRoot,
				freeLoopbackPort(),
				freeLoopbackPort()
		);
		try (ControlCenter center = new ControlCenter(rootConfig)) {
			center.createInstance(Map.of(
					"id", "lobby",
					"name", "大厅服",
					"role", "lobby",
					"autoStart", false
			));
			Path instanceDir = initialRoot.resolve("PrimeBackupControl")
					.resolve("instances").resolve("lobby");
			Files.writeString(
					instanceDir.resolve("server").resolve("world-marker.txt"),
					"delete-me",
					StandardCharsets.UTF_8
			);
			Map<String, Object> result = center.deleteInstance(Map.of(
					"id", "lobby",
					"confirm", "delete-instance",
					"confirmName", "大厅服",
					"deleteData", true,
					"deleteDataConfirmed", true
			));
			assertEquals(true, result.get("dataDeleted"));
			assertTrue(Files.notExists(instanceDir));
			Path backupDir = initialRoot.resolve(String.valueOf(result.get("backupPath")));
			assertTrue(Files.isRegularFile(backupDir.resolve("manifest.json")));
			assertTrue(Files.isRegularFile(
					backupDir.resolve("server").resolve("server.properties")
			));
		}
	}

	@Test
	void rejectsDeletingRunningInstance() throws Exception {
		Path initialRoot = tempDirectory.resolve("delete-running-root");
		ManagerConfig rootConfig = prepareMultiInstanceRoot(
				initialRoot,
				freeLoopbackPort(),
				freeLoopbackPort()
		);
		HttpServer fakeChild = null;
		try (ControlCenter center = new ControlCenter(rootConfig)) {
			Map<String, Object> created = center.createInstance(Map.of(
					"id", "running",
					"name", "运行中实例",
					"role", "custom",
					"autoStart", false
			));
			int managerPort = ((Number) created.get("managerPort")).intValue();
			fakeChild = HttpServer.create(new InetSocketAddress("127.0.0.1", managerPort), 0);
			fakeChild.createContext("/api/v1/manager/info", exchange -> {
				byte[] body = "{\"ok\":true,\"controlCenter\":false,\"instanceId\":\"running\"}"
						.getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
				exchange.close();
			});
			fakeChild.createContext("/api/v1/status", exchange -> {
				byte[] body = (
						"{\"mcdrOnline\":true,\"minecraftOnline\":true,"
								+ "\"minecraftActive\":true,\"minecraftStarting\":false}"
				).getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
				exchange.close();
			});
			fakeChild.start();

			ErrorCatalog.CodedException error = assertThrows(
					ErrorCatalog.CodedException.class,
					() -> center.deleteInstance(Map.of(
							"id", "running",
							"confirm", "delete-instance",
							"confirmName", "运行中实例",
							"deleteData", false
					))
			);
			assertEquals(ErrorCatalog.E_INSTANCE_RUNNING, error.code());
			assertTrue(Files.isDirectory(
					initialRoot.resolve("PrimeBackupControl").resolve("instances").resolve("running")
			));
		} finally {
			if (fakeChild != null) {
				fakeChild.stop(0);
			}
		}
	}

	@Test
	void marksManuallyDeletedInstanceAndBlocksStartupWithoutRecreatingItsFiles() throws Exception {
		Path initialRoot = tempDirectory.resolve("manual-delete-root");
		ManagerConfig rootConfig = prepareMultiInstanceRoot(
				initialRoot,
				freeLoopbackPort(),
				freeLoopbackPort()
		);
		Path instanceDir = initialRoot.resolve("PrimeBackupControl")
				.resolve("instances").resolve("mirror");
		try (ControlCenter center = new ControlCenter(rootConfig)) {
			center.createInstance(Map.of(
					"id", "mirror",
					"name", "镜像服",
					"role", "mirror",
					"autoStart", false
			));
			deleteRecursively(instanceDir);

			@SuppressWarnings("unchecked")
			List<Map<String, Object>> items =
					(List<Map<String, Object>>) center.listInstances().get("instances");
			Map<String, Object> mirror = items.stream()
					.filter(item -> "mirror".equals(item.get("id")))
					.findFirst()
					.orElseThrow();
			assertEquals(true, mirror.get("deleted"));
			assertEquals("deleted", mirror.get("state"));
			assertEquals(true, mirror.get("canDelete"));
			assertTrue(((List<?>) mirror.get("missingPaths")).contains("服务端目录"));
			assertTrue(String.valueOf(mirror.get("missingReason")).contains("不存在"));
			assertFalse(String.valueOf(mirror.get("portConflictReason")).contains(initialRoot.toString()));

			ErrorCatalog.CodedException blocked = assertThrows(
					ErrorCatalog.CodedException.class,
					() -> center.action(Map.of("id", "mirror", "action", "start"))
			);
			assertEquals(ErrorCatalog.E_INSTANCE_DELETED, blocked.code());
		}

		try (ControlCenter reloaded = new ControlCenter(rootConfig)) {
			assertTrue(Files.notExists(instanceDir));
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> items =
					(List<Map<String, Object>>) reloaded.listInstances().get("instances");
			Map<String, Object> mirror = items.stream()
					.filter(item -> "mirror".equals(item.get("id")))
					.findFirst()
					.orElseThrow();
			assertEquals(true, mirror.get("deleted"));
			Map<String, Object> deleted = reloaded.deleteInstance(Map.of(
					"id", "mirror",
					"confirm", "delete-instance",
					"confirmName", "镜像服",
					"deleteData", false
			));
			assertEquals(true, deleted.get("deleted"));
			assertTrue(Files.isRegularFile(
					initialRoot.resolve(String.valueOf(deleted.get("backupPath")))
							.resolve("manifest.json")
			));
		}
	}

	private static ManagerConfig prepareMultiInstanceRoot(
			Path initialRoot,
			int controlPort,
			int controlBridgePort
	) throws Exception {
		Files.createDirectories(initialRoot.resolve("mods"));
		Files.writeString(
				initialRoot.resolve("server.properties"),
				"server-port=" + freeLoopbackPort() + "\n",
				StandardCharsets.UTF_8
		);
		Files.writeString(
				initialRoot.resolve("mods").resolve("primebackup-server-porting-test.jar"),
				"mod",
				StandardCharsets.UTF_8
		);
		Files.writeString(
				initialRoot.resolve("fabric-server-launch.jar"),
				"server",
				StandardCharsets.UTF_8
		);
		Path rootConfigFile = initialRoot.resolve("config")
				.resolve("primebackup").resolve("manager.properties");
		ManagerConfig rootConfig = ManagerConfig.load(rootConfigFile);
		rootConfig.update(Map.of(
				"port", Integer.toString(controlPort),
				"bridgePort", Integer.toString(controlBridgePort),
				"serverDirectory", initialRoot.toString(),
				"workspaceDirectory", initialRoot.resolve("workspace").toString(),
				"autoStartServer", "false"
		));
		Files.createDirectories(initialRoot.resolve("PrimeBackupControl"));
		Files.writeString(
				initialRoot.resolve("PrimeBackupControl").resolve("primebackup-agent.jar"),
				"test",
				StandardCharsets.UTF_8
		);
		return rootConfig;
	}

	private static void deleteRecursively(Path target) throws IOException {
		if (target == null || Files.notExists(target)) {
			return;
		}
		try (var stream = Files.walk(target)) {
			List<Path> paths = stream.sorted(java.util.Comparator.reverseOrder()).toList();
			for (Path path : paths) {
				Files.deleteIfExists(path);
			}
		}
	}

	private static int freeLoopbackPort() throws IOException {
		try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
			return socket.getLocalPort();
		}
	}

	private static void writeBackupDatabase(Path database, long id, String comment) throws Exception {
		Files.createDirectories(database.getParent());
		try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
				PreparedStatement create = connection.prepareStatement("""
						CREATE TABLE IF NOT EXISTS backup (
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
				insert.setLong(1, id);
				insert.setLong(2, 1_700_000_000L + id);
				insert.setLong(3, 0);
				insert.setString(4, "console");
				insert.setString(5, comment);
				insert.setString(6, "[\"world\"]");
				insert.setString(7, "{}");
				insert.setLong(8, 1);
				insert.setLong(9, 2);
				insert.setLong(10, 4);
				insert.setLong(11, 2048);
				insert.setLong(12, 512);
				insert.executeUpdate();
			}
		}
	}
}

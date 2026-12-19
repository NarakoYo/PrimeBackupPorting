/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.net.ServerSocket;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagerConfigTest {
	@TempDir
	Path tempDirectory;

	@Test
	void defaultsToManagedMcDrFirstMode() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(file);

		assertEquals(RunMode.MANAGED, config.mode());
		assertEquals(RuntimeBackend.BUNDLED_CPYTHON, config.runtimeBackend());
		assertEquals(config.workspaceDirectory(), config.sharedRuntimeDirectory());
		assertEquals(24 * 2, config.token().length());
		assertTrue(config.autoStartServer());
		assertTrue(Files.isRegularFile(file));
	}

	@Test
	void childInstancesDoNotDefaultToAutoStart() throws Exception {
		Path file = tempDirectory.resolve("child.properties");
		Files.writeString(file, "controlChild=true\n", java.nio.charset.StandardCharsets.UTF_8);
		ManagerConfig config = ManagerConfig.load(file);
		assertFalse(config.autoStartServer());
	}

	@Test
	void consumesOneShotFabricBootstrapProtection() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		Files.writeString(file, "mode=MANAGED\nbootstrapMode=ATTACHED_FROM_FABRIC\n");

		ManagerConfig first = ManagerConfig.load(file);
		assertTrue(first.attachedBootstrap());
		assertFalse(first.usesManagedRuntime());
		assertFalse(Files.readString(file).contains("bootstrapMode"));

		ManagerConfig second = ManagerConfig.load(file);
		assertFalse(second.attachedBootstrap());
		assertTrue(second.usesManagedRuntime());
	}

	@Test
	void persistsEulaAndRuntimeChanges() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(file);

		config.update(java.util.Map.of(
				"runtimeBackend", "SYSTEM_PYTHON",
				"pythonCommand", "py",
				"autoStartServer", "true"
		));
		config.acceptEula();

		ManagerConfig reloaded = ManagerConfig.load(file);
		assertEquals(RuntimeBackend.SYSTEM_PYTHON, reloaded.runtimeBackend());
		assertEquals("py", reloaded.pythonCommand());
		assertTrue(reloaded.eulaAccepted());
		assertTrue(reloaded.autoStartServer());
		assertFalse(reloaded.json().isEmpty());
	}

	@Test
	void persistsCustomListenerAndPublicUrl() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(file);

		config.update(java.util.Map.of(
				"host", "0.0.0.0",
				"port", "26680",
				"publicUrl", "https://backup.example.test:26680/",
				"bridgePort", "26681"
		));

		ManagerConfig reloaded = ManagerConfig.load(file);
		assertEquals("0.0.0.0", reloaded.host());
		assertEquals(26680, reloaded.port());
		assertEquals("https://backup.example.test:26680/", reloaded.publicUrl());
		assertEquals(26681, reloaded.bridgePort());
	}

	@Test
	void persistsControlPlaneInstanceIdentity() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(file);
		config.setInstanceId("creative");
		config.markControlMode();

		ManagerConfig reloaded = ManagerConfig.load(file);
		assertEquals("creative", reloaded.instanceId());
		assertTrue(reloaded.controlMode());
		assertFalse(reloaded.controlChild());
	}

	@Test
	void persistsSharedMainRuntimeDirectory() throws Exception {
		Path file = tempDirectory.resolve("child-manager.properties");
		Path mainRuntime = tempDirectory.resolve("main-workspace");
		ManagerConfig config = ManagerConfig.load(file);
		config.setSharedRuntimeDirectory(mainRuntime);

		assertEquals(mainRuntime.toAbsolutePath().normalize(), config.sharedRuntimeDirectory());
		assertEquals(mainRuntime.toAbsolutePath().normalize(), ManagerConfig.load(file).sharedRuntimeDirectory());
	}

	@Test
	void discoversFabricServerLauncherButIgnoresInstaller() throws Exception {
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server);
		Files.writeString(server.resolve("fabric-server-installer-1.1.2.jar"), "installer");
		assertEquals(null, ManagerConfig.discoverServerJar(server));

		Path launcher = server.resolve("fabric-server-mc.26.3-loader.0.20.1-launcher.1.1.2.jar");
		Files.writeString(launcher, "launcher");
		assertEquals(launcher, ManagerConfig.discoverServerJar(server));
	}

	@Test
	void derivesSafeUrlForWildcardListener() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(file);

		config.update(java.util.Map.of("host", "0.0.0.0", "port", "25590"));

		assertEquals("http://127.0.0.1:25590/", config.publicUrl());
		assertThrows(IllegalArgumentException.class,
				() -> config.update(java.util.Map.of("publicUrl", "file:///tmp/ui")));
	}

	@Test
	void importsManualEulaAcceptanceDuringConfigLoad() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server);
		Files.writeString(server.resolve("eula.txt"), "eula=true\n");

		ManagerConfig config = ManagerConfig.load(file);
		config.update(java.util.Map.of(
				"serverDirectory", server.toString(),
				"eulaAccepted", "false"
		));

		ManagerConfig reloaded = ManagerConfig.load(file);
		assertTrue(reloaded.eulaAccepted());
	}

	@Test
	void refreshesEulaStateWithoutRestartingManager() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server);
		ManagerConfig config = ManagerConfig.load(file);
		config.update(java.util.Map.of(
				"serverDirectory", server.toString(),
				"eulaAccepted", "false"
		));
		assertFalse(config.eulaAccepted());

		Files.writeString(server.resolve("eula.txt"), "eula = TRUE\n");

		assertTrue(config.refreshEulaFromFile());
		assertTrue(ManagerConfig.load(file).eulaAccepted());
	}

	@Test
	void storesRemoteCredentialsAsSaltedPbkdf2Hash() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(file);
		config.setAuthPassword("admin", "correct-horse-battery");

		assertTrue(config.remoteAuthConfigured());
		assertTrue(config.verifyPassword("admin", "correct-horse-battery"));
		assertFalse(config.verifyPassword("admin", "wrong-password"));
		assertFalse(config.verifyPassword("other", "correct-horse-battery"));
		assertFalse(config.remoteLoginEnabled());
		assertFalse(config.json().containsKey("authPasswordHash"));
		assertFalse(config.json().containsKey("authPasswordSalt"));
		assertFalse(config.json().containsKey("remoteAuthConfigured"));
		assertTrue(ManagerConfig.load(file).verifyPassword("admin", "correct-horse-battery"));
	}

	@Test
	void remoteLoginIsDisabledByDefaultAndCanBePersisted() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(file);

		assertFalse(config.remoteLoginEnabled());
		config.update(java.util.Map.of("remoteLoginEnabled", "true"));

		assertTrue(config.remoteLoginEnabled());
		assertTrue(ManagerConfig.load(file).remoteLoginEnabled());
		assertEquals(true, config.json().get("remoteLoginEnabled"));
	}

	@Test
	void persistsAndValidatesUiLocale() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(file);

		assertEquals("zh_cn", config.uiLocale());
		Map<String, Object> validation = config.validateChanges(Map.of("uiLocale", "EN-us"));
		assertEquals(true, validation.get("valid"));
		config.update(Map.of("uiLocale", "EN-us"));
		assertEquals("en_us", config.uiLocale());
		assertEquals("en_us", ManagerConfig.load(file).uiLocale());

		Map<String, Object> invalid = config.validateChanges(Map.of("uiLocale", "../escape"));
		assertEquals(false, invalid.get("valid"));
	}

	@Test
	void validatesImportantChangesWithoutPartiallyWritingThem() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(file);

		Map<String, Object> validation = config.validateChanges(Map.of(
				"memoryMb", "4096",
				"autoStartServer", "true"
		));
		assertEquals(true, validation.get("valid"));
		assertEquals(true, validation.get("important"));
		assertEquals(true, validation.get("requiresServiceRestart"));
		assertTrue(((java.util.List<?>) validation.get("warnings")).stream()
				.anyMatch(item -> String.valueOf(item).contains("-Xms/-Xmx")));
		assertEquals(2048, config.memoryMb());

		assertThrows(IllegalArgumentException.class,
				() -> config.update(Map.of("port", "70000")));
		assertEquals(25580, config.port());
		assertThrows(IllegalArgumentException.class,
				() -> config.update(Map.of("serverDirectory", tempDirectory.resolve("missing").toString())));
		assertEquals(25580, ManagerConfig.load(file).port());
		assertFalse(tempDirectory.resolve("missing").toFile().exists());
	}

	@Test
	void rejectsOccupiedManagerPortDuringValidation() throws Exception {
		Path file = tempDirectory.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(file);
		try (ServerSocket occupied = new ServerSocket(0)) {
			Map<String, Object> validation = config.validateChanges(Map.of(
					"port", Integer.toString(occupied.getLocalPort())
			));
			assertEquals(false, validation.get("valid"));
			assertTrue(((java.util.List<?>) validation.get("errors")).stream()
					.anyMatch(item -> String.valueOf(item).contains("已被占用")));
		}
	}
}


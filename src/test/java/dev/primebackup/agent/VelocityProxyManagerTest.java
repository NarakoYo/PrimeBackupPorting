/*
 * PrimeBackup Porting - Regression tests for optional Velocity proxy settings and modern forwarding config.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityProxyManagerTest {
	@TempDir
	Path tempDirectory;

	@Test
	void savesSettingsAndGeneratesModernForwardingConfig() throws Exception {
		Path root = tempDirectory.resolve("server");
		Path control = root.resolve("PrimeBackupControl");
		Files.createDirectories(control);
		int proxyPort = freePort();
		int backendPort = proxyPort == 25565 ? proxyPort + 1 : 25565;
		List<VelocityProxyManager.Backend> backends = List.of(
				backend("primary", "主服", backendPort, true),
				backend("creative", "创造服", backendPort + 1, false)
		);

		VelocityProxyManager manager = new VelocityProxyManager(root, control);
		Map<String, Object> configured = manager.configure(Map.of(
				"enabled", true,
				"autoStart", true,
				"bindHost", "127.0.0.1",
				"port", proxyPort,
				"memoryMb", 768,
				"motd", "Test \"Proxy\"",
				"onlineMode", true
		), backends, Set.of(25580, 30000, 31000));

		assertEquals(true, configured.get("saved"));
		assertEquals(true, configured.get("enabled"));
		String config = Files.readString(control.resolve("velocity").resolve("velocity.toml"), StandardCharsets.UTF_8);
		assertTrue(config.contains("bind = \"127.0.0.1:" + proxyPort + "\""));
		assertTrue(config.contains("motd = \"Test \\\"Proxy\\\"\""));
		assertTrue(config.contains("player-info-forwarding-mode = \"modern\""));
		assertTrue(config.contains("forwarding-secret-file = \"forwarding.secret\""));
		assertTrue(config.contains("primary = \"127.0.0.1:" + backendPort + "\""));
		assertTrue(config.contains("try = [\"primary\"]"));
		assertTrue(config.contains("accepts-transfers = true"));

		String secret = Files.readString(control.resolve("velocity").resolve("forwarding.secret"), StandardCharsets.UTF_8);
		assertFalse(secret.isBlank());
		assertFalse(String.valueOf(manager.status(backends, Set.of())).contains(secret));

		VelocityProxyManager reloaded = new VelocityProxyManager(root, control);
		assertTrue(reloaded.isEnabled());
		assertTrue(reloaded.isAutoStart());
		assertEquals(proxyPort, reloaded.port());
		assertEquals("127.0.0.1", reloaded.bindHost());
	}

	@Test
	void backsUpExistingUserVelocityConfigBeforeManagingIt() throws Exception {
		Path root = tempDirectory.resolve("server");
		Path control = root.resolve("PrimeBackupControl");
		Path proxyRoot = control.resolve("velocity");
		Files.createDirectories(proxyRoot);
		Files.writeString(proxyRoot.resolve("velocity.toml"), "# user config\nbind = \"0.0.0.0:25599\"\n");

		VelocityProxyManager manager = new VelocityProxyManager(root, control);
		manager.syncConfig(List.of(backend("primary", "主服", 25565, true)));

		assertTrue(Files.readString(proxyRoot.resolve("velocity.user.toml.bak")).contains("# user config"));
		assertTrue(Files.readString(proxyRoot.resolve("velocity.toml")).contains("player-info-forwarding-mode = \"modern\""));
		assertEquals("# user config\nbind = \"0.0.0.0:25599\"\n",
				Files.readString(proxyRoot.resolve("velocity.user.toml.bak")));
	}

	@Test
	void rejectsBackendPortConflictsAndReportsSuggestedPort() throws Exception {
		Path root = tempDirectory.resolve("server");
		Path control = root.resolve("PrimeBackupControl");
		Files.createDirectories(control);
		List<VelocityProxyManager.Backend> backends = List.of(
				backend("primary", "主服", 25565, true)
		);
		VelocityProxyManager manager = new VelocityProxyManager(root, control);

		IllegalArgumentException error = assertThrows(
				IllegalArgumentException.class,
				() -> manager.configure(
						Map.of("enabled", true, "port", 25565, "bindHost", "127.0.0.1"),
						backends,
						Set.of()
				)
		);
		assertTrue(error.getMessage().contains("25565"));

		Map<String, Object> status = manager.status(backends, Set.of(25580, 30000, 31000));
		int suggested = ((Number) status.get("suggestedPort")).intValue();
		assertTrue(suggested > 0);
		assertFalse(suggested == 25565);
		assertFalse(suggested == 25580);
	}

	@Test
	void rejectsUnsafeJarPathAndInvalidBindHost() throws Exception {
		Path root = tempDirectory.resolve("server");
		Path control = root.resolve("PrimeBackupControl");
		Files.createDirectories(control);
		VelocityProxyManager manager = new VelocityProxyManager(root, control);
		List<VelocityProxyManager.Backend> backends = List.of(
				backend("primary", "主服", 25565, true)
		);

		assertThrows(IllegalArgumentException.class, () -> manager.configure(
				Map.of("bindHost", "127.0.0.1; rm -rf /"),
				backends,
				Set.of()
		));
		assertThrows(IllegalArgumentException.class, () -> manager.configure(
				Map.of("jarFile", "../velocity.jar"),
				backends,
				Set.of()
		));
	}

	@Test
	void remembersVelocityRestoreIntentAcrossControlCenterRestart() throws Exception {
		Path root = tempDirectory.resolve("server");
		Path control = root.resolve("PrimeBackupControl");
		Files.createDirectories(control);
		VelocityProxyManager manager = new VelocityProxyManager(root, control);
		int proxyPort = freePort();
		int backendPort = proxyPort == 25565 ? proxyPort + 1 : 25565;
		manager.configure(
				Map.of("enabled", true, "autoStart", false, "port", proxyPort),
				List.of(backend("primary", "主服", backendPort, true)),
				Set.of()
		);

		manager.markRestartRestore();
		VelocityProxyManager reloaded = new VelocityProxyManager(root, control);

		assertTrue(reloaded.consumeRestartRestore());
		assertFalse(reloaded.consumeRestartRestore());
		assertFalse(Files.exists(control.resolve("velocity").resolve(".restore-on-start")));
	}

	private static VelocityProxyManager.Backend backend(
			String id,
			String name,
			int port,
			boolean primary
	) {
		return new VelocityProxyManager.Backend(
				id,
				name,
				"127.0.0.1",
				port,
				primary,
				true,
				"FabricProxy-Lite-test.jar",
				true,
				"127.0.0.1"
		);
	}

	private static int freePort() throws Exception {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
	}
}

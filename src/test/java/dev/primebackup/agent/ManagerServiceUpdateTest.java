/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagerServiceUpdateTest {
	@TempDir
	Path tempDirectory;

	@Test
	void throttlesEventDrivenUpdateChecksButAllowsScheduledChecks() {
		long now = 10_000_000L;
		assertTrue(ManagerService.shouldRunBackgroundUpdateCheck(now, 0L, false));
		assertFalse(ManagerService.shouldRunBackgroundUpdateCheck(
				now,
				now - 5L * 60L * 1000L,
				false
		));
		assertTrue(ManagerService.shouldRunBackgroundUpdateCheck(
				now,
				now - 5L * 60L * 1000L,
				true
		));
		assertTrue(ManagerService.shouldRunBackgroundUpdateCheck(
				now,
				now - 11L * 60L * 1000L,
				false
		));
	}

	@Test
	void stagedUpdateSchedulesManagerRestart() throws Exception {
		Path configDir = tempDirectory.resolve("config");
		Path server = tempDirectory.resolve("server");
		Path workspace = tempDirectory.resolve("workspace");
		Path mods = server.resolve("mods");
		Path updates = workspace.resolve("updates");
		Files.createDirectories(configDir);
		Files.createDirectories(mods);
		Files.createDirectories(updates);

		ManagerConfig config = ManagerConfig.load(configDir.resolve("manager.properties"));
		config.update(Map.of(
				"workspaceDirectory", workspace.toString(),
				"serverDirectory", server.toString()
		));
		Path stagedMod = mods.resolve("primebackup-server-porting-9.9.9.jar");
		Path nextAgent = configDir.resolve("primebackup-agent.next.jar");
		Files.writeString(stagedMod, "staged-mod", StandardCharsets.UTF_8);
		Files.writeString(nextAgent, "next-agent", StandardCharsets.UTF_8);
		Map<String, Object> pending = new LinkedHashMap<>();
		pending.put("version", "9.9.9");
		pending.put("status", "staged");
		pending.put("modPath", stagedMod.toString());
		pending.put("agentNextPath", nextAgent.toString());
		Files.writeString(
				updates.resolve("pending-update.json"),
				Json.write(pending),
				StandardCharsets.UTF_8
		);

		AtomicReference<Path> scheduledConfig = new AtomicReference<>();
		AtomicReference<Path> scheduledAgent = new AtomicReference<>();
		ManagerService service = new ManagerService(
				config,
				new EventHub(config),
				(path, agent) -> {
					scheduledConfig.set(path);
					scheduledAgent.set(agent);
				}
		);
		try {
			Map<String, Object> result = service.applyUpdate();
			assertEquals(true, result.get("restarting"));
			assertEquals(config.path(), scheduledConfig.get());
			assertEquals(nextAgent, scheduledAgent.get());
			assertTrue(String.valueOf(result.get("message")).contains("自动重启"));
		} finally {
			service.close();
		}
	}
}

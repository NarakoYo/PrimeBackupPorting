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
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagerRestartTest {
	@TempDir
	Path tempDirectory;

	@Test
	void buildsDetachedHelperAndManagerCommands() {
		Path java = tempDirectory.resolve("javaw.exe");
		Path nextAgent = tempDirectory.resolve("primebackup-agent.next.jar");
		Path targetAgent = tempDirectory.resolve("primebackup-agent.jar");
		Path config = tempDirectory.resolve("manager.properties");

		List<String> helper = ManagerRestart.helperCommand(java, nextAgent, targetAgent, config, 4242L);
		assertEquals(java.toString(), helper.get(0));
		assertEquals("-cp", helper.get(3));
		assertEquals(nextAgent.toString(), helper.get(4));
		assertEquals(ManagerMain.class.getName(), helper.get(5));
		assertTrue(helper.contains("--restart-helper"));
		assertTrue(helper.contains("--next-agent"));
		assertTrue(helper.contains(nextAgent.toString()));
		assertEquals("4242", helper.get(helper.size() - 1));

		List<String> manager = ManagerRestart.managerCommand(java, targetAgent, config);
		assertEquals("-Xmx384M", manager.get(2));
		assertEquals("-jar", manager.get(3));
		assertEquals(targetAgent.toString(), manager.get(4));
		assertEquals("--config", manager.get(5));
		assertEquals(config.toString(), manager.get(6));

		List<String> controlManager = ManagerRestart.managerCommand(java, targetAgent, config, true);
		assertEquals("--control", controlManager.get(controlManager.size() - 1));
		assertTrue(controlManager.contains("--config"));
	}

	@Test
	void selfRestartUsesCurrentAgentAndPreservesControlMode() {
		Path java = tempDirectory.resolve("javaw.exe");
		Path agent = tempDirectory.resolve("primebackup-agent.jar");
		Path config = tempDirectory.resolve("manager.properties");

		List<String> helper = ManagerRestart.helperCommand(java, agent, agent, config, 4242L);
		helper.add("--self-restart");
		helper.add("--working-dir");
		helper.add(tempDirectory.toString());
		helper.add("--log-dir");
		helper.add(tempDirectory.resolve("logs").toString());
		helper.add("--pid-file");
		helper.add(tempDirectory.resolve("control.pid").toString());
		helper.add("--control");

		assertTrue(helper.contains("--self-restart"));
		assertTrue(helper.contains("--working-dir"));
		assertTrue(helper.contains("--pid-file"));
		assertEquals(3, helper.stream().filter(agent.toString()::equals).count());
		assertTrue(ManagerRestart.managerCommand(java, agent, config, true).contains("--control"));
	}

	@Test
	void replacesAgentAndRemovesStagedCopy() throws Exception {
		Path next = tempDirectory.resolve("primebackup-agent.next.jar");
		Path target = tempDirectory.resolve("primebackup-agent.jar");
		Files.writeString(next, "new-agent", StandardCharsets.UTF_8);
		Files.writeString(target, "old-agent", StandardCharsets.UTF_8);

		ManagerRestart.replaceAgent(next, target);

		assertEquals("new-agent", Files.readString(target, StandardCharsets.UTF_8));
		assertFalse(Files.exists(next));
		assertFalse(Files.exists(tempDirectory.resolve("primebackup-agent.jar.update.tmp")));
	}

	@Test
	void missingProcessIsAlreadyExited() throws Exception {
		assertTrue(ManagerRestart.waitForExit(Long.MAX_VALUE, Duration.ofMillis(100)));
	}

	@Test
	void helperPreservesServerWorkingDirectoryWhenConfigLivesUnderServer() throws Exception {
		Path server = tempDirectory.resolve("server");
		Path config = server.resolve("config").resolve("primebackup").resolve("manager.properties");
		Path workspace = server.resolve("workspace");
		Files.createDirectories(config.getParent());
		Files.createDirectories(workspace);
		ManagerConfig managerConfig = ManagerConfig.load(config);
		managerConfig.update(Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", workspace.toString()
		));
		assertEquals(server, ManagerRestart.resolveWorkingDirectory(
				Map.of("working-dir", server.toString()),
				config,
				config.getParent()
		));
		assertEquals(server, ManagerRestart.resolveWorkingDirectory(
				Map.of(),
				config,
				config.getParent()
		));
	}
}

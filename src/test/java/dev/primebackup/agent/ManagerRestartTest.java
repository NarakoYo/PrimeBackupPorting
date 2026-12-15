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
}

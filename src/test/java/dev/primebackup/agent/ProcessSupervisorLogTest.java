/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ProcessSupervisorLogTest {
	@Test
	void distinguishesMcDrAndMinecraftLogLines() {
		assertEquals(
				ProcessSupervisor.LOG_SOURCE_MCDR,
				ProcessSupervisor.classifyLogLine("[MCDR] [12:00:00] [TaskExecutor/INFO]: ready")
		);
		assertEquals(
				ProcessSupervisor.LOG_SOURCE_MCDR,
				ProcessSupervisor.classifyLogLine("[manager] requested server stop")
		);
		assertEquals(
				ProcessSupervisor.LOG_SOURCE_MINECRAFT,
				ProcessSupervisor.classifyLogLine("[Server] [12:00:01] [Server thread/INFO]: Done")
		);
		assertNull(ProcessSupervisor.classifyLogLine("    at example.Stack.trace(Stack.java:1)"));
	}
}

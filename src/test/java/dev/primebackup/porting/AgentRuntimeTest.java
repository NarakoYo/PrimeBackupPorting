/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.porting;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentRuntimeTest {
	@Test
	void trustsLoopbackAndRfc1918Networks() throws Exception {
		assertTrue(AgentRuntime.isTrustedLocalAddress(InetAddress.getByName("127.0.0.1")));
		assertTrue(AgentRuntime.isTrustedLocalAddress(InetAddress.getByName("10.10.2.3")));
		assertTrue(AgentRuntime.isTrustedLocalAddress(InetAddress.getByName("172.16.8.9")));
		assertTrue(AgentRuntime.isTrustedLocalAddress(InetAddress.getByName("192.168.1.50")));
		assertTrue(AgentRuntime.isTrustedLocalAddress(InetAddress.getByName("169.254.2.3")));
		assertTrue(AgentRuntime.isTrustedLocalAddress(InetAddress.getByName("fe80::1234")));
		assertTrue(AgentRuntime.isTrustedLocalAddress(InetAddress.getByName("fd00::1234")));
	}

	@Test
	void rejectsPublicAddresses() throws Exception {
		assertFalse(AgentRuntime.isTrustedLocalAddress(InetAddress.getByName("8.8.8.8")));
		assertFalse(AgentRuntime.isTrustedLocalAddress(InetAddress.getByName("2001:4860:4860::8888")));
	}

	@Test
	void buildsPlayerMcdrCommandRequest() {
		assertEquals(
				"{\"kind\":\"mcdr\",\"source\":\"player\",\"player\":\"Steve\",\"command\":\"!!pb confirm\"}",
				AgentRuntime.mcdrCommandBody("Steve", "!!pb confirm")
		);
	}

	@Test
	void buildsConsoleMcdrCommandRequestWithEscaping() {
		assertEquals(
				"{\"kind\":\"mcdr\",\"source\":\"console\",\"player\":\"\",\"command\":\"!!pb tag 1 note \\\"quoted\\\"\"}",
				AgentRuntime.mcdrCommandBody(null, "!!pb tag 1 note \"quoted\"")
		);
	}
}


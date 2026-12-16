/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PortRegistryTest {
	@TempDir
	Path tempDirectory;

	@Test
	void allowsOnlyOneManagerPerConfigPath() throws Exception {
		Path config = tempDirectory.resolve("manager.properties");
		Path locks = tempDirectory.resolve("locks");
		try (PortRegistry first = new PortRegistry(locks)) {
			assertTrue(first.reserveInstance(config));
			try (PortRegistry second = new PortRegistry(locks)) {
				assertFalse(second.reserveInstance(config));
			}
		}
		try (PortRegistry afterClose = new PortRegistry(locks)) {
			assertTrue(afterClose.reserveInstance(config));
		}
	}

	@Test
	void rejectsPortAlreadyReservedByAnotherInstance() throws Exception {
		Path firstConfig = tempDirectory.resolve("first.properties");
		Path secondConfig = tempDirectory.resolve("second.properties");
		int port;
		try (ServerSocket probe = new ServerSocket(0)) {
			port = probe.getLocalPort();
		}
		Path locks = tempDirectory.resolve("locks");
		try (PortRegistry first = new PortRegistry(locks); PortRegistry second = new PortRegistry(locks)) {
			assertTrue(first.reserveInstance(firstConfig));
			assertTrue(second.reserveInstance(secondConfig));
			first.reserveConfigured(port, "127.0.0.1");
			assertThrows(Exception.class, () -> second.reserveConfigured(port, "127.0.0.1"));
		}
	}

	@Test
	void detectsAnOccupiedTcpPort() throws Exception {
		try (ServerSocket socket = new ServerSocket(0)) {
			int port = socket.getLocalPort();
			assertFalse(PortRegistry.canBind(port, "127.0.0.1"));
		}
		try (ServerSocket probe = new ServerSocket(0)) {
			int port = probe.getLocalPort();
			probe.close();
			assertTrue(PortRegistry.canBind(port, "127.0.0.1"));
		}
	}
}

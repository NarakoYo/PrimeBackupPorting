/*
 * PrimeBackup Porting - Regression tests for stable error codes and legacy error classification.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorCatalogTest {
	@Test
	void classifiesLegacyEnglishMinecraftPortError() {
		ErrorCatalog.Problem problem = ErrorCatalog.classify(new IllegalStateException(
				"Minecraft server port 25565 is already in use. Open Settings while the server is offline."
		));

		assertEquals(ErrorCatalog.E_MINECRAFT_PORT_IN_USE, problem.code());
		assertEquals("25565", problem.params().get("port"));
		assertTrue(problem.message().contains("25565"));
		assertTrue(problem.message().contains("已被其他进程占用"));
		assertFalse(problem.message().contains("Open Settings"));
	}

	@Test
	void formatsCodedErrorsAndExposesStablePayload() {
		ErrorCatalog.CodedException error = ErrorCatalog.portConflict(
				"创造服",
				25565,
				"测试迁移（csqy）"
		);
		ErrorCatalog.Problem problem = ErrorCatalog.classify(error);
		Map<String, Object> payload = ErrorCatalog.payload(problem, problem.code());

		assertEquals(ErrorCatalog.E_PORT_CONFLICT, problem.code());
		assertEquals("创造服", problem.params().get("instance"));
		assertEquals("25565", problem.params().get("port"));
		assertEquals("测试迁移（csqy）", problem.params().get("conflicts"));
		assertTrue(problem.message().contains("网络与端口"));
		assertTrue(problem.display().startsWith("[E_PORT_CONFLICT]"));
		assertEquals(ErrorCatalog.E_PORT_CONFLICT, payload.get("code"));
		assertTrue(payload.containsKey("params"));
	}

	@Test
	void classifiesLifecycleAndAgentErrors() {
		assertEquals(
				ErrorCatalog.E_EULA_NOT_ACCEPTED,
				ErrorCatalog.classify(new IllegalStateException(
						"The Minecraft EULA must be accepted in setup first"
				)).code()
		);
		assertEquals(
				ErrorCatalog.E_LIFECYCLE_BUSY,
				ErrorCatalog.classify(new IllegalStateException(
						"Another server lifecycle operation is pending: restart_all"
				)).code()
		);
		assertEquals(
				ErrorCatalog.E_AGENT_OFFLINE,
				ErrorCatalog.classify(new IllegalStateException(
						"Connection refused: getsockopt"
				)).code()
		);
	}

	@Test
	void explainsWhenMcdrOrInstanceMustBeStarted() {
		ErrorCatalog.Problem mcdr = ErrorCatalog.classify(
				ErrorCatalog.mcdrNotRunning("创造服", "立即备份")
		);
		assertEquals(ErrorCatalog.E_MCDR_NOT_RUNNING, mcdr.code());
		assertEquals("创造服", mcdr.params().get("instance"));
		assertEquals("立即备份", mcdr.params().get("operation"));
		assertTrue(mcdr.message().contains("请先启动 MCDR"));
		assertFalse(mcdr.message().contains("自动重试"));

		ErrorCatalog.Problem instance = ErrorCatalog.classify(
				ErrorCatalog.instanceNotRunning("创造服")
		);
		assertEquals(ErrorCatalog.E_INSTANCE_NOT_RUNNING, instance.code());
		assertTrue(instance.message().contains("请先启动该实例"));
		assertFalse(instance.message().contains("自动重试"));
	}

	@Test
	void reportsLocalOwnerOnlySecurityBoundary() {
		ErrorCatalog.Problem problem = ErrorCatalog.problem(
				ErrorCatalog.E_LOCAL_ADMIN_REQUIRED,
				Map.of()
		);
		assertEquals(403, problem.status());
		assertEquals(ErrorCatalog.E_LOCAL_ADMIN_REQUIRED, problem.code());
		assertTrue(problem.message().contains("SSH"));
	}
}

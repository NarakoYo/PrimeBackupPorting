/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagerHttpApiTest {
	@Test
	void normalizesIntegralJsonNumbersBeforeConfigValidation() {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("memoryMb", 2304.0);
		body.put("port", 25580.0);
		body.put("ratio", 1.5);
		body.put("enabled", true);
		body.put("empty", null);

		Map<String, String> normalized = ManagerHttpApi.strings(body);

		assertEquals("2304", normalized.get("memoryMb"));
		assertEquals("25580", normalized.get("port"));
		assertEquals("1.5", normalized.get("ratio"));
		assertEquals("true", normalized.get("enabled"));
		assertEquals("", normalized.get("empty"));
	}

	@Test
	void bundlesHolidayThemeAssets() throws IOException {
		List<String> resources = List.of(
				"/ui/theme-core.js",
				"/ui/holiday/santa-hat.svg",
				"/ui/holiday/snowflake.svg",
				"/ui/holiday/holly.svg",
				"/ui/holiday/ornament.svg"
		);
		for (String resource : resources) {
			try (InputStream input = ManagerHttpApi.class.getResourceAsStream(resource)) {
				assertNotNull(input, "Missing UI resource " + resource);
				assertTrue(input.readAllBytes().length > 0, "Empty UI resource " + resource);
			}
		}
	}

	@Test
	void labelsOperationsForMcdrOfflineMessages() {
		assertEquals("立即备份", ManagerHttpApi.bridgeOperationLabel("/api/v1/backups/create"));
		assertEquals("恢复备份", ManagerHttpApi.bridgeOperationLabel("/api/v1/backups/restore"));
		assertEquals("验证数据库备份", ManagerHttpApi.bridgeOperationLabel("/api/v1/database/validate"));
		assertEquals("执行服务器命令", ManagerHttpApi.bridgeOperationLabel("/api/v1/commands/execute"));
		assertEquals("控制 Minecraft/MCDR 服务", ManagerHttpApi.bridgeOperationLabel("/api/v1/mcdr/server/action"));
	}

	@Test
	void restrictsUserAndPublicKeyManagementToLocalOwner() {
		assertTrue(ManagerHttpApi.isLocalOwnerOnlyAuthPath("/api/v1/auth/credentials"));
		assertTrue(ManagerHttpApi.isLocalOwnerOnlyAuthPath("/api/v1/auth/users"));
		assertTrue(ManagerHttpApi.isLocalOwnerOnlyAuthPath("/api/v1/auth/public-keys/preview"));
		assertTrue(ManagerHttpApi.isLocalOwnerOnlyAuthPath("/api/v1/auth/settings"));
		assertTrue(ManagerHttpApi.isLocalOwnerOnlyAuthPath("/api/v1/auth/users/action"));
		assertTrue(ManagerHttpApi.isLocalOwnerOnlyAuthPath("/api/v1/auth/authorized-keys"));
		assertFalse(ManagerHttpApi.isLocalOwnerOnlyAuthPath("/api/v1/auth/status"));
		assertFalse(ManagerHttpApi.isLocalOwnerOnlyAuthPath("/api/v1/auth/login"));
		assertFalse(ManagerHttpApi.isLocalOwnerOnlyAuthPath("/api/v1/auth/logout"));
	}
}

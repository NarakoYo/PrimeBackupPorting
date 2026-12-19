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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalizationManagerTest {
	@TempDir
	Path tempDirectory;

	@Test
	void loadsBuiltInBundlesAndUsesFallbackChain() throws Exception {
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		LocalizationManager localization = new LocalizationManager(config);

		Map<String, Object> zh = localization.bundle();
		assertEquals("zh_cn", zh.get("locale"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> available = (List<Map<String, Object>>) zh.get("available");
		assertTrue(available.stream().anyMatch(item -> "en_us".equals(item.get("locale"))));

		config.update(Map.of("uiLocale", "en_us"));
		Map<String, Object> en = localization.bundle();
		assertEquals("en_us", en.get("locale"));
		@SuppressWarnings("unchecked")
		Map<String, String> text = (Map<String, String>) en.get("text");
		assertEquals("Overview", text.get("概览"));
		@SuppressWarnings("unchecked")
		Map<String, String> messages = (Map<String, String>) en.get("messages");
		assertEquals("Overview", messages.get("nav.overview"));
		assertEquals("5", en.get("packVersion"));
		assertEquals("zh_cn", en.get("fallbackLocale"));
	}

	@Test
	void installsExternalPackWithSchemaValidationAndFallbackMerge() throws Exception {
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		LocalizationManager localization = new LocalizationManager(config);
		String pack = """
				{
				  "schemaVersion": 1,
				  "locale": "xx_test",
				  "name": "Test Locale",
				  "packVersion": "2",
				  "fallback": "en_us",
				  "text": {
				    "概览": "Test Overview",
				    "新文本": "New Text"
				  }
				}
				""";
		Map<String, Object> installed = localization.install("xx_test.json", pack);
		assertEquals(true, installed.get("installed"));
		assertEquals("xx_test", installed.get("locale"));
		assertTrue(Files.isRegularFile(
				tempDirectory.resolve("locales").resolve("xx_test.json")
		));

		Map<String, Object> bundle = localization.bundle("xx_test");
		@SuppressWarnings("unchecked")
		Map<String, String> text = (Map<String, String>) bundle.get("text");
		assertEquals("Test Overview", text.get("概览"));
		assertEquals("New Text", text.get("新文本"));
		assertEquals("Messages", text.get("消息"));
		assertEquals("en_us", bundle.get("fallbackLocale"));
		@SuppressWarnings("unchecked")
		List<String> warnings = (List<String>) bundle.get("warnings");
		assertTrue(warnings.stream().anyMatch(item -> item.contains("messages")));

		String broken = "{\"schemaVersion\":2,\"locale\":\"yy_bad\",\"text\":{}}";
		IllegalArgumentException error = assertThrows(
				IllegalArgumentException.class,
				() -> localization.install("yy_bad.json", broken)
		);
		assertTrue(error.getMessage().contains("schemaVersion"));
		assertThrows(
				IllegalArgumentException.class,
				() -> localization.install("../escape.json", pack)
		);
	}

	@Test
	void reportsInvalidExternalPacksAsWarningsWithoutBreakingBundle() throws Exception {
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		LocalizationManager localization = new LocalizationManager(config);
		Path locales = tempDirectory.resolve("locales");
		Files.createDirectories(locales);
		Files.writeString(locales.resolve("broken_pack.json"), "{bad json", StandardCharsets.UTF_8);

		Map<String, Object> bundle = localization.bundle();
		@SuppressWarnings("unchecked")
		List<String> warnings = (List<String>) bundle.get("warnings");
		assertTrue(warnings.stream().anyMatch(item -> item.contains("broken_pack.json")));
		assertEquals("zh_cn", bundle.get("locale"));
	}
}

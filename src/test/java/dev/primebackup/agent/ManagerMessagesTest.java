/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagerMessagesTest {
	@TempDir
	Path tempDirectory;

	@Test
	void persistsReadStateDetailsAndDeduplicatesRepeatedMessages() throws Exception {
		Path file = tempDirectory.resolve("manager-messages.json");
		ManagerMessages messages = ManagerMessages.load(file);

		ManagerMessages.AddResult first = messages.add(
				"startup",
				"info",
				"已采用原启动脚本",
				"摘要",
				"完整正文",
				List.of(Map.of("label", "脚本", "value", "start.bat")),
				"startup:key"
		);
		ManagerMessages.AddResult duplicate = messages.add(
				"startup",
				"info",
				"重复标题",
				"重复摘要",
				"重复正文",
				List.of(),
				"startup:key"
		);
		assertTrue(first.created());
		assertFalse(duplicate.created());
		assertEquals(first.message().get("id"), duplicate.message().get("id"));

		Map<String, Object> list = messages.list(100);
		assertEquals(1, list.get("total"));
		assertEquals(1, list.get("unreadCount"));
		String id = String.valueOf(first.message().get("id"));
		Map<String, Object> detail = messages.detail(id);
		assertNotNull(detail);
		assertEquals("完整正文", detail.get("body"));
		assertEquals(1, ((List<?>) detail.get("details")).size());

		Map<String, Object> read = messages.markRead(id);
		assertNotNull(read.get("readAt"));
		assertEquals(0, messages.unreadCount());

		ManagerMessages reloaded = ManagerMessages.load(file);
		assertEquals(1, reloaded.list(100).get("total"));
		assertEquals(0, reloaded.unreadCount());
		assertNotNull(reloaded.detail(id).get("readAt"));

		assertTrue(reloaded.delete(id));
		assertNull(reloaded.detail(id));
		assertEquals(0, reloaded.list(100).get("total"));
	}

	@Test
	void marksAllReadAndCapsHistoryAtFiveHundredMessages() throws Exception {
		ManagerMessages messages = ManagerMessages.load(tempDirectory.resolve("manager-messages.json"));
		for (int i = 0; i < 505; i++) {
			messages.add(
					"server",
					"info",
					"消息 " + i,
					"摘要 " + i,
					"正文",
					List.of(),
					null
			);
		}
		Map<String, Object> list = messages.list(500);
		assertEquals(500, list.get("total"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> items = (List<Map<String, Object>>) list.get("messages");
		assertEquals("消息 504", items.getFirst().get("title"));
		assertEquals(500, messages.markAllRead());
		assertEquals(0, messages.unreadCount());
	}
}

/*
 * PrimeBackup Porting - Stores persistent mail-style manager notifications with read state and deduplication.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class ManagerMessages {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final int MAX_MESSAGES = 500;
	private static final Set<String> SEVERITIES = Set.of("info", "warning", "error");

	private final Path path;
	private Store state;

	private ManagerMessages(Path path) {
		this.path = path;
	}

	static ManagerMessages load(Path path) throws IOException {
		ManagerMessages store = new ManagerMessages(path.toAbsolutePath().normalize());
		store.loadState();
		return store;
	}

	private void loadState() throws IOException {
		if (!Files.isRegularFile(path)) {
			state = new Store();
			return;
		}
		try {
			Store parsed = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), Store.class);
			state = parsed == null ? new Store() : parsed;
			if (state.messages == null) {
				state.messages = new ArrayList<>();
			}
			for (Message message : state.messages) {
				if (message.details == null) {
					message.details = new ArrayList<>();
				}
			}
		} catch (JsonParseException e) {
			Path corrupt = path.resolveSibling(
					path.getFileName() + ".corrupt-" + Instant.now().toEpochMilli()
			);
			try {
				Files.move(path, corrupt, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException ignored) {
			}
			state = new Store();
		}
	}

	synchronized AddResult add(
			String category,
			String severity,
			String title,
			String summary,
			String body,
			List<Map<String, String>> details,
			String dedupeKey
	) throws IOException {
		String cleanTitle = truncate(title, 200, "系统消息");
		String cleanCategory = normalizeCategory(category);
		String cleanSeverity = normalizeSeverity(severity);
		String cleanSummary = truncate(summary, 600, "");
		String cleanBody = truncate(body, 20000, "");
		String cleanDedupe = truncate(dedupeKey, 256, "");
		if (!cleanDedupe.isBlank()) {
			for (Message existing : state.messages) {
				if (cleanDedupe.equals(existing.dedupeKey)) {
					return new AddResult(false, toSummaryMap(existing));
				}
			}
		}

		Message message = new Message();
		message.id = UUID.randomUUID().toString();
		message.category = cleanCategory;
		message.severity = cleanSeverity;
		message.title = cleanTitle;
		message.summary = cleanSummary;
		message.body = cleanBody;
		message.createdAt = System.currentTimeMillis();
		message.dedupeKey = cleanDedupe.isBlank() ? null : cleanDedupe;
		message.details = new ArrayList<>();
		if (details != null) {
			for (Map<String, String> detail : details) {
				if (detail == null || message.details.size() >= 50) {
					continue;
				}
				String label = truncate(detail.get("label"), 120, "");
				String value = truncate(detail.get("value"), 8000, "");
				if (label.isBlank() && value.isBlank()) {
					continue;
				}
				Detail entry = new Detail();
				entry.label = label;
				entry.value = value;
				message.details.add(entry);
			}
		}
		state.messages.addFirst(message);
		while (state.messages.size() > MAX_MESSAGES) {
			state.messages.removeLast();
		}
		saveUnlocked();
		return new AddResult(true, toSummaryMap(message));
	}

	synchronized Map<String, Object> list(int requestedLimit) {
		int limit = Math.max(1, Math.min(MAX_MESSAGES, requestedLimit));
		List<Map<String, Object>> items = new ArrayList<>();
		for (int i = 0; i < state.messages.size() && i < limit; i++) {
			items.add(toSummaryMap(state.messages.get(i)));
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("messages", items);
		output.put("unreadCount", unreadCountUnlocked());
		output.put("total", state.messages.size());
		output.put("limit", limit);
		output.put("path", path.toString());
		return output;
	}

	synchronized int unreadCount() {
		return unreadCountUnlocked();
	}

	synchronized Map<String, Object> detail(String id) {
		Message message = findUnlocked(id);
		return message == null ? null : toDetailMap(message);
	}

	synchronized Map<String, Object> markRead(String id) throws IOException {
		Message message = findUnlocked(id);
		if (message == null) {
			return null;
		}
		if (message.readAt == null) {
			message.readAt = System.currentTimeMillis();
			saveUnlocked();
		}
		return toDetailMap(message);
	}

	synchronized int markAllRead() throws IOException {
		long now = System.currentTimeMillis();
		int changed = 0;
		for (Message message : state.messages) {
			if (message.readAt == null) {
				message.readAt = now;
				changed++;
			}
		}
		if (changed > 0) {
			saveUnlocked();
		}
		return changed;
	}

	synchronized boolean delete(String id) throws IOException {
		Message message = findUnlocked(id);
		if (message == null) {
			return false;
		}
		state.messages.remove(message);
		saveUnlocked();
		return true;
	}

	private int unreadCountUnlocked() {
		int count = 0;
		for (Message message : state.messages) {
			if (message.readAt == null) {
				count++;
			}
		}
		return count;
	}

	private Message findUnlocked(String id) {
		if (id == null || id.isBlank()) {
			return null;
		}
		for (Message message : state.messages) {
			if (id.equals(message.id)) {
				return message;
			}
		}
		return null;
	}

	private Map<String, Object> toSummaryMap(Message message) {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("id", message.id);
		output.put("category", message.category);
		output.put("severity", message.severity);
		output.put("title", message.title);
		output.put("summary", message.summary);
		output.put("createdAt", message.createdAt);
		output.put("readAt", message.readAt);
		output.put("hasDetails", message.details != null && !message.details.isEmpty());
		return output;
	}

	private Map<String, Object> toDetailMap(Message message) {
		Map<String, Object> output = toSummaryMap(message);
		output.put("body", message.body == null ? "" : message.body);
		List<Map<String, String>> details = new ArrayList<>();
		if (message.details != null) {
			for (Detail detail : message.details) {
				Map<String, String> item = new LinkedHashMap<>();
				item.put("label", detail.label == null ? "" : detail.label);
				item.put("value", detail.value == null ? "" : detail.value);
				details.add(item);
			}
		}
		output.put("details", details);
		return output;
	}

	private void saveUnlocked() throws IOException {
		Path parent = path.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
		Files.writeString(temporary, GSON.toJson(state) + "\n", StandardCharsets.UTF_8);
		try {
			Files.move(
					temporary,
					path,
					StandardCopyOption.REPLACE_EXISTING,
					StandardCopyOption.ATOMIC_MOVE
			);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private static String normalizeCategory(String value) {
		String category = truncate(value, 32, "system")
				.trim()
				.toLowerCase(Locale.ROOT)
				.replaceAll("[^a-z0-9_-]", "_");
		return category.isBlank() ? "system" : category;
	}

	private static String normalizeSeverity(String value) {
		String severity = value == null ? "info" : value.trim().toLowerCase(Locale.ROOT);
		return SEVERITIES.contains(severity) ? severity : "info";
	}

	private static String truncate(String value, int max, String fallback) {
		if (value == null) {
			return fallback;
		}
		String clean = value.strip();
		if (clean.length() <= max) {
			return clean;
		}
		return clean.substring(0, Math.max(0, max - 1)) + "…";
	}

	record AddResult(boolean created, Map<String, Object> message) {
	}

	private static final class Store {
		private int version = 1;
		private List<Message> messages = new ArrayList<>();
	}

	private static final class Message {
		private String id;
		private String category;
		private String severity;
		private String title;
		private String summary;
		private String body;
		private List<Detail> details = new ArrayList<>();
		private long createdAt;
		private Long readAt;
		private String dedupeKey;
	}

	private static final class Detail {
		private String label;
		private String value;
	}
}

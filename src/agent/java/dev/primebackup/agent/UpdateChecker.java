/*
 * PrimeBackup Porting - Checks GitHub Releases for newer public project versions.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class UpdateChecker {
	private static final Pattern REPOSITORY_PATTERN =
			Pattern.compile("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+");
	private static final Pattern VERSION_PATTERN =
			Pattern.compile("^[vV]?([0-9]+(?:\\.[0-9]+)*)(?:-([0-9A-Za-z.-]+))?(?:\\+.*)?$");
	private static final HttpClient HTTP = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(8))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.build();

	private final String repository;
	private final String repositoryUrl;
	private volatile Map<String, Object> cached;

	UpdateChecker() {
		this(System.getenv().getOrDefault("PRIMEBACKUP_GITHUB_REPOSITORY", ManagerMain.GITHUB_REPOSITORY));
	}

	UpdateChecker(String repository) {
		String candidate = repository == null ? "" : repository.trim();
		if (!REPOSITORY_PATTERN.matcher(candidate).matches()) {
			candidate = ManagerMain.GITHUB_REPOSITORY;
		}
		this.repository = candidate;
		this.repositoryUrl = "https://github.com/" + candidate;
	}

	synchronized Map<String, Object> status() {
		if (cached != null) {
			return cached;
		}
		Map<String, Object> output = baseResult();
		output.put("checked", false);
		output.put("message", "尚未检查更新");
		return output;
	}

	synchronized Map<String, Object> check() {
		String token = githubToken();
		Map<String, Object> output = baseResult();
		output.put("checked", true);
		output.put("authenticated", !token.isBlank());
		output.put("checkedAt", Instant.now().toString());
		try {
			HttpRequest.Builder request = HttpRequest.newBuilder()
					.uri(URI.create(
							"https://api.github.com/repos/" + repository + "/releases?per_page=30"
					))
					.timeout(Duration.ofSeconds(15))
					.header("Accept", "application/vnd.github+json")
					.header("User-Agent", "PrimeBackupPorting/" + ManagerMain.VERSION)
					.GET();
			if (!token.isBlank()) {
				request.header("Authorization", "Bearer " + token);
			}
			HttpResponse<String> response = HTTP.send(
					request.build(),
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
			);
			if (response.statusCode() != 200) {
				output.put("updateAvailable", false);
				output.put("error", "http_" + response.statusCode());
				output.put("message", errorMessage(response.statusCode(), !token.isBlank()));
				cached = output;
				return output;
			}
			JsonElement parsed = JsonParser.parseString(response.body());
			if (!parsed.isJsonArray()) {
				output.put("updateAvailable", false);
				output.put("message", "GitHub 返回了无法识别的发布信息");
				cached = output;
				return output;
			}
			JsonObject latest = selectLatestRelease(parsed.getAsJsonArray());
			if (latest == null) {
				output.put("updateAvailable", false);
				output.put("message", "仓库中还没有可用的 GitHub Release");
				cached = output;
				return output;
			}
			String tag = string(latest, "tag_name");
			String latestVersion = normalizeVersion(tag);
			boolean updateAvailable = compareVersions(latestVersion, ManagerMain.VERSION) > 0;
			output.put("latestVersion", latestVersion);
			output.put("tagName", tag);
			output.put("releaseName", string(latest, "name"));
			output.put("prerelease", booleanValue(latest.get("prerelease")));
			output.put("htmlUrl", string(latest, "html_url"));
			output.put("publishedAt", string(latest, "published_at"));
			output.put("notes", abbreviate(string(latest, "body"), 4000));
			JsonObject jarAsset = selectJarAsset(latest, latestVersion);
			if (jarAsset != null) {
				String assetName = string(jarAsset, "name");
				output.put("assetName", assetName);
				output.put("assetUrl", string(jarAsset, "browser_download_url"));
				output.put("assetApiUrl", string(jarAsset, "url"));
				output.put("assetSize", longValue(jarAsset.get("size")));
				output.put("assetDigest", string(jarAsset, "digest"));
				JsonObject checksumAsset = findChecksumAsset(latest, assetName);
				if (checksumAsset != null) {
					output.put("checksumName", string(checksumAsset, "name"));
					output.put("checksumUrl", string(checksumAsset, "browser_download_url"));
					output.put("checksumApiUrl", string(checksumAsset, "url"));
				}
			}
			output.put("updateAvailable", updateAvailable);
			output.put("message", updateAvailable
					? "发现新版本 " + latestVersion + "，下载后请重启更新"
					: "当前已是最新版本");
			cached = output;
			return output;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			output.put("updateAvailable", false);
			output.put("message", "更新检查被中断");
			return output;
		} catch (IOException | RuntimeException e) {
			output.put("updateAvailable", false);
			output.put("message", "无法连接 GitHub 检查更新：" + rootMessage(e));
			return output;
		}
	}

	private Map<String, Object> baseResult() {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("currentVersion", ManagerMain.VERSION);
		output.put("repository", repository);
		output.put("repositoryUrl", repositoryUrl);
		output.put("latestVersion", null);
		output.put("updateAvailable", false);
		output.put("prerelease", false);
		output.put("authenticated", !githubToken().isBlank());
		return output;
	}

	private static String githubToken() {
		String token = System.getenv("PRIMEBACKUP_GITHUB_TOKEN");
		if (token == null || token.isBlank()) {
			token = System.getenv("GITHUB_TOKEN");
		}
		return token == null ? "" : token.trim();
	}

	private static String errorMessage(int status, boolean authenticated) {
		if (status == 404) {
			return authenticated
					? "GitHub 仓库或 Release 不存在，或当前令牌没有访问权限"
					: "仓库为私有或不可访问。请在服务器环境变量 GITHUB_TOKEN 或 PRIMEBACKUP_GITHUB_TOKEN 中提供具有只读权限的 GitHub 令牌";
		}
		if (status == 401) {
			return "GitHub 令牌无效或已过期";
		}
		if (status == 403) {
			return "GitHub API 拒绝访问，可能是速率限制或令牌权限不足";
		}
		return "GitHub API 返回 HTTP " + status;
	}

	static JsonObject selectLatestRelease(JsonArray releases) {
		JsonObject best = null;
		String bestVersion = null;
		for (JsonElement element : releases) {
			if (!element.isJsonObject()) {
				continue;
			}
			JsonObject release = element.getAsJsonObject();
			if (booleanValue(release.get("draft"))) {
				continue;
			}
			String tag = string(release, "tag_name");
			String version = normalizeVersion(tag);
			if (version.isBlank()) {
				continue;
			}
			if (best == null || compareVersions(version, bestVersion) > 0) {
				best = release;
				bestVersion = version;
			}
		}
		return best;
	}

	static int compareVersions(String left, String right) {
		ParsedVersion first = parseVersion(left);
		ParsedVersion second = parseVersion(right);
		int max = Math.max(first.core.size(), second.core.size());
		for (int i = 0; i < max; i++) {
			int a = i < first.core.size() ? first.core.get(i) : 0;
			int b = i < second.core.size() ? second.core.get(i) : 0;
			if (a != b) {
				return Integer.compare(a, b);
			}
		}
		if (first.prerelease.isEmpty() && second.prerelease.isEmpty()) {
			return 0;
		}
		if (first.prerelease.isEmpty()) {
			return 1;
		}
		if (second.prerelease.isEmpty()) {
			return -1;
		}
		int count = Math.max(first.prerelease.size(), second.prerelease.size());
		for (int i = 0; i < count; i++) {
			if (i >= first.prerelease.size()) {
				return -1;
			}
			if (i >= second.prerelease.size()) {
				return 1;
			}
			String a = first.prerelease.get(i);
			String b = second.prerelease.get(i);
			boolean aNumeric = a.matches("[0-9]+");
			boolean bNumeric = b.matches("[0-9]+");
			if (aNumeric && bNumeric) {
				int comparison = Long.compare(Long.parseLong(a), Long.parseLong(b));
				if (comparison != 0) {
					return comparison;
				}
			} else if (aNumeric != bNumeric) {
				return aNumeric ? -1 : 1;
			} else {
				int comparison = a.compareToIgnoreCase(b);
				if (comparison != 0) {
					return comparison;
				}
			}
		}
		return Integer.compare(first.prerelease.size(), second.prerelease.size());
	}

	private static ParsedVersion parseVersion(String raw) {
		String value = raw == null ? "" : raw.trim();
		Matcher matcher = VERSION_PATTERN.matcher(value);
		if (!matcher.matches()) {
			Matcher prefix = Pattern.compile("^[vV]?([0-9]+(?:\\.[0-9]+)*)").matcher(value);
			if (prefix.find()) {
				value = prefix.group(1);
				matcher = VERSION_PATTERN.matcher(value);
			} else {
				return new ParsedVersion(java.util.List.of(0), java.util.List.of());
			}
		}
		if (!matcher.matches()) {
			return new ParsedVersion(java.util.List.of(0), java.util.List.of());
		}
		java.util.List<Integer> core = new java.util.ArrayList<>();
		for (String part : matcher.group(1).split("\\.")) {
			try {
				core.add(Integer.parseInt(part));
			} catch (NumberFormatException e) {
				core.add(0);
			}
		}
		java.util.List<String> prerelease = new java.util.ArrayList<>();
		String suffix = matcher.group(2);
		if (suffix != null && !suffix.isBlank()) {
			for (String part : suffix.toLowerCase(Locale.ROOT).split("[.-]")) {
				if (!part.isBlank()) {
					prerelease.add(part);
				}
			}
		}
		return new ParsedVersion(core, prerelease);
	}

	static String normalizeVersion(String raw) {
		if (raw == null) {
			return "";
		}
		String value = raw.trim();
		if (value.startsWith("v") || value.startsWith("V")) {
			value = value.substring(1);
		}
		return value;
	}

	private static boolean booleanValue(JsonElement element) {
		return element != null && !element.isJsonNull() && element.getAsBoolean();
	}

	private static long longValue(JsonElement element) {
		try {
			return element == null || element.isJsonNull() ? 0L : element.getAsLong();
		} catch (RuntimeException ignored) {
			return 0L;
		}
	}

	static JsonObject selectJarAsset(JsonObject release, String version) {
		JsonElement assetsElement = release.get("assets");
		if (assetsElement == null || !assetsElement.isJsonArray()) {
			return null;
		}
		String expected = "primebackup-server-porting-" + version + ".jar";
		JsonObject fallback = null;
		for (JsonElement element : assetsElement.getAsJsonArray()) {
			if (!element.isJsonObject()) {
				continue;
			}
			JsonObject asset = element.getAsJsonObject();
			String name = string(asset, "name");
			if (!name.endsWith(".jar") || name.endsWith("-sources.jar")) {
				continue;
			}
			if (name.equals(expected)) {
				return asset;
			}
			if (name.contains("primebackup-server-porting") && fallback == null) {
				fallback = asset;
			}
		}
		return fallback;
	}

	static JsonObject findChecksumAsset(JsonObject release, String jarName) {
		JsonElement assetsElement = release.get("assets");
		if (assetsElement == null || !assetsElement.isJsonArray() || jarName == null) {
			return null;
		}
		String expected = jarName + ".sha256";
		JsonObject fallback = null;
		for (JsonElement element : assetsElement.getAsJsonArray()) {
			if (!element.isJsonObject()) {
				continue;
			}
			JsonObject asset = element.getAsJsonObject();
			String name = string(asset, "name");
			if (name.equals(expected)) {
				return asset;
			}
			if (name.endsWith(".sha256") && name.startsWith(jarName) && fallback == null) {
				fallback = asset;
			}
		}
		return fallback;
	}

	private static String string(JsonObject object, String key) {
		JsonElement value = object.get(key);
		return value == null || value.isJsonNull() ? "" : value.getAsString();
	}

	private static String abbreviate(String value, int max) {
		if (value == null) {
			return "";
		}
		return value.length() <= max ? value : value.substring(0, Math.max(0, max - 1)) + "…";
	}

	private static String rootMessage(Throwable error) {
		Throwable current = error;
		while (current.getCause() != null) {
			current = current.getCause();
		}
		return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
	}

	private record ParsedVersion(java.util.List<Integer> core, java.util.List<String> prerelease) {
	}
}

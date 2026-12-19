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
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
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
		int apiStatus = -1;
		String apiError = "";
		try {
			HttpResponse<String> response = fetchReleasesApi(token);
			apiStatus = response.statusCode();
			if (apiStatus == 200) {
				return applyApiSuccess(output, response.body(), !token.isBlank());
			}
			// A stale/ambient token must never break public repository checks.
			if (!token.isBlank() && isCredentialFailure(apiStatus)) {
				output.put("tokenRejected", true);
				output.put("authenticated", false);
				response = fetchReleasesApi("");
				apiStatus = response.statusCode();
				if (apiStatus == 200) {
					return applyApiSuccess(output, response.body(), false);
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			output.put("updateAvailable", false);
			output.put("message", "更新检查被中断");
			return output;
		} catch (IOException | RuntimeException e) {
			apiError = rootMessage(e);
		}
		try {
			AtomRelease atom = fetchAtomRelease();
			if (atom != null) {
				return applyAtomSuccess(output, atom);
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			output.put("updateAvailable", false);
			output.put("message", "更新检查被中断");
			return output;
		} catch (Exception ignored) {
		}
		output.put("updateAvailable", false);
		if (apiStatus > 0) {
			output.put("error", "http_" + apiStatus);
			boolean tokenMayApply = !token.isBlank() && !Boolean.TRUE.equals(output.get("tokenRejected"));
			output.put("message", errorMessage(apiStatus, tokenMayApply)
					+ "；公开 Release 订阅源也不可用，请检查网络或稍后重试");
		} else {
			output.put("error", "network_error");
			output.put("message", "无法连接 GitHub 检查更新：" + apiError);
		}
		cached = output;
		return output;
	}

	private HttpResponse<String> fetchReleasesApi(String token)
			throws IOException, InterruptedException {
		HttpRequest.Builder request = HttpRequest.newBuilder()
				.uri(URI.create(
						"https://api.github.com/repos/" + repository + "/releases?per_page=30"
				))
				.timeout(Duration.ofSeconds(15))
				.header("Accept", "application/vnd.github+json")
				.header("User-Agent", "PrimeBackupPorting/" + ManagerMain.VERSION)
				.GET();
		if (token != null && !token.isBlank()) {
			request.header("Authorization", "Bearer " + token);
		}
		return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
	}

	private Map<String, Object> applyApiSuccess(
			Map<String, Object> output,
			String body,
			boolean authenticated
	) {
		output.put("authenticated", authenticated);
		output.put("source", "github-api");
		try {
			JsonElement parsed = JsonParser.parseString(body);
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
		} catch (RuntimeException e) {
			output.put("updateAvailable", false);
			output.put("message", "无法解析 GitHub Release 响应：" + rootMessage(e));
		}
		cached = output;
		return output;
	}

	private static boolean isCredentialFailure(int status) {
		return status == 401 || status == 403 || status == 404;
	}

	private AtomRelease fetchAtomRelease() throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create("https://github.com/" + repository + "/releases.atom"))
				.timeout(Duration.ofSeconds(15))
				.header("Accept", "application/atom+xml")
				.header("User-Agent", "PrimeBackupPorting/" + ManagerMain.VERSION)
				.GET()
				.build();
		HttpResponse<String> response = HTTP.send(
				request,
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
		);
		if (response.statusCode() != 200) {
			return null;
		}
		return parseAtomRelease(response.body());
	}

	static AtomRelease parseAtomRelease(String xml) {
		try {
			DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
			factory.setNamespaceAware(false);
			factory.setXIncludeAware(false);
			factory.setExpandEntityReferences(false);
			try {
				factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			} catch (Exception ignored) {
			}
			Document document = factory.newDocumentBuilder().parse(
					new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))
			);
			NodeList entries = document.getElementsByTagName("entry");
			AtomRelease best = null;
			for (int i = 0; i < entries.getLength(); i++) {
				if (!(entries.item(i) instanceof Element entry)) continue;
				String htmlUrl = "";
				NodeList links = entry.getElementsByTagName("link");
				for (int linkIndex = 0; linkIndex < links.getLength(); linkIndex++) {
					if (!(links.item(linkIndex) instanceof Element link)) continue;
					String href = link.getAttribute("href").trim();
					if (href.isBlank()) continue;
					if (htmlUrl.isBlank() || href.contains("/releases/tag/")) {
						htmlUrl = href;
					}
					if (href.contains("/releases/tag/")) break;
				}
				String tag = tagFromReleaseLink(htmlUrl);
				String version = normalizeVersion(tag);
				if (version.isBlank()) continue;
				String title = firstText(entry, "title");
				String updated = firstText(entry, "updated");
				if (updated.isBlank()) updated = firstText(entry, "published");
				String content = firstText(entry, "content");
				if (content.isBlank()) content = firstText(entry, "summary");
				AtomRelease candidate = new AtomRelease(
						tag,
						version,
						title,
						htmlUrl,
						updated,
						content,
						looksLikePrerelease(version, title, content)
				);
				if (best == null || compareVersions(candidate.version(), best.version()) > 0) {
					best = candidate;
				}
			}
			return best;
		} catch (Exception ignored) {
			return null;
		}
	}

	private Map<String, Object> applyAtomSuccess(Map<String, Object> output, AtomRelease atom) {
		String version = atom.version();
		boolean updateAvailable = compareVersions(version, ManagerMain.VERSION) > 0;
		String assetName = "primebackup-server-porting-" + version + ".jar";
		String base = "https://github.com/" + repository + "/releases/download/"
				+ encodePathSegment(atom.tag()) + "/";
		output.put("authenticated", false);
		output.put("source", "github-release-feed");
		output.put("latestVersion", version);
		output.put("tagName", atom.tag());
		output.put("releaseName", atom.title());
		output.put("prerelease", atom.prerelease());
		output.put("htmlUrl", atom.htmlUrl());
		output.put("publishedAt", atom.publishedAt());
		output.put("notes", abbreviate(htmlToText(atom.content()), 4000));
		output.put("assetName", assetName);
		output.put("assetUrl", base + assetName);
		output.put("assetSize", 0L);
		output.put("assetDigest", "");
		output.put("checksumName", assetName + ".sha256");
		output.put("checksumUrl", base + assetName + ".sha256");
		output.put("updateAvailable", updateAvailable);
		output.put("message", updateAvailable
				? "发现新版本 " + version + "，下载后请重启更新"
				: "当前已是最新版本");
		cached = output;
		return output;
	}

	private static String tagFromReleaseLink(String link) {
		if (link == null) return "";
		String marker = "/releases/tag/";
		int index = link.indexOf(marker);
		if (index < 0) return "";
		String tag = link.substring(index + marker.length());
		int query = tag.indexOf('?');
		if (query >= 0) tag = tag.substring(0, query);
		int hash = tag.indexOf('#');
		if (hash >= 0) tag = tag.substring(0, hash);
		try {
			return URLDecoder.decode(tag.replace("+", "%2B"), StandardCharsets.UTF_8);
		} catch (Exception ignored) {
			return tag;
		}
	}

	private static String encodePathSegment(String value) {
		return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
				.replace("+", "%20");
	}

	private static String firstText(Element parent, String tagName) {
		NodeList nodes = parent.getElementsByTagName(tagName);
		if (nodes.getLength() == 0) return "";
		String text = nodes.item(0).getTextContent();
		return text == null ? "" : text.trim();
	}

	private static boolean looksLikePrerelease(String version, String title, String content) {
		String lower = (version + " " + title).toLowerCase(Locale.ROOT);
		return lower.contains("-alpha")
				|| lower.contains("-beta")
				|| lower.contains("-rc")
				|| lower.contains("-pre")
				|| lower.contains("prerelease")
				|| (content != null && content.toLowerCase(Locale.ROOT).contains("prerelease"));
	}

	static String htmlToText(String html) {
		if (html == null || html.isBlank()) return "";
		String text = html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", "");
		text = text.replaceAll("(?i)<br\\s*/?>", "\n");
		text = text.replaceAll("(?i)</(p|div|li|tr|h[1-6])>", "\n");
		text = text.replaceAll("(?s)<[^>]+>", "");
		text = decodeHtmlEntities(text);
		return text
				.replace('\u00a0', ' ')
				.replaceAll("[ \\t]+", " ")
				.replaceAll(" *\\n *", "\n")
				.replaceAll("\\n{3,}", "\n\n")
				.trim();
	}

	private static String decodeHtmlEntities(String input) {
		String value = input
				.replace("&nbsp;", " ")
				.replace("&lt;", "<")
				.replace("&gt;", ">")
				.replace("&quot;", "\"")
				.replace("&#39;", "'")
				.replace("&#x27;", "'")
				.replace("&amp;", "&");
		Matcher matcher = Pattern.compile("&#(x?)([0-9A-Fa-f]+);").matcher(value);
		StringBuilder output = new StringBuilder();
		while (matcher.find()) {
			try {
				int code = Integer.parseInt(matcher.group(2), matcher.group(1).isEmpty() ? 10 : 16);
				matcher.appendReplacement(output, Matcher.quoteReplacement(
						new String(Character.toChars(code))
				));
			} catch (Exception ignored) {
				matcher.appendReplacement(output, Matcher.quoteReplacement(matcher.group()));
			}
		}
		matcher.appendTail(output);
		return output.toString();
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
					? "GitHub Release 地址不存在，或环境中的令牌无权访问；公开仓库可匿名访问"
					: "GitHub Release 地址不存在或仓库不可访问";
		}
		if (status == 401) {
			return "环境中的 GitHub 令牌无效或已过期；公开仓库无需令牌";
		}
		if (status == 403 || status == 429) {
			return "GitHub API 当前限流或拒绝访问；公开仓库会自动尝试匿名 Release 订阅源";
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

	record AtomRelease(
			String tag,
			String version,
			String title,
			String htmlUrl,
			String publishedAt,
			String content,
			boolean prerelease
	) {
	}
}

/*
 * PrimeBackup Porting - Downloads, verifies, stages, and applies update archives safely.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class UpdateInstaller {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Pattern SHA256_PATTERN = Pattern.compile("(?i)\\b([0-9a-f]{64})\\b");
	private static final Pattern SAFE_ASSET_NAME = Pattern.compile("[A-Za-z0-9._-]+\\.jar");
	private static final HttpClient HTTP = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(10))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.build();

	private final ManagerConfig config;
	private final RuntimeManager runtime;
	private final Path updatesDirectory;
	private final Path pendingFile;

	UpdateInstaller(ManagerConfig config, RuntimeManager runtime) {
		this.config = config;
		this.runtime = runtime;
		this.updatesDirectory = runtime.workspace().resolve("updates");
		this.pendingFile = updatesDirectory.resolve("pending-update.json");
	}

	Path updatesDirectory() {
		return updatesDirectory;
	}

	synchronized void markAppliedIfCurrent() {
		Map<String, Object> pending = pending();
		if (pending.isEmpty()) {
			return;
		}
		if (ManagerMain.VERSION.equals(string(pending.get("version")))) {
			try {
				Files.deleteIfExists(pendingFile);
			} catch (IOException ignored) {
			}
		}
	}

	synchronized Map<String, Object> pending() {
		if (!Files.isRegularFile(pendingFile)) {
			return Map.of();
		}
		try {
			Map<String, Object> value = GSON.fromJson(
					Files.readString(pendingFile, StandardCharsets.UTF_8),
					new TypeToken<Map<String, Object>>() { }.getType()
			);
			if (value == null) {
				return Map.of();
			}
			String version = string(value.get("version"));
			if (!version.isBlank() && version.equals(ManagerMain.VERSION)) {
				Files.deleteIfExists(pendingFile);
				return Map.of();
			}
			return value;
		} catch (Exception e) {
			return Map.of();
		}
	}

	synchronized Map<String, Object> download(Map<String, Object> release)
			throws IOException, InterruptedException {
		String version = string(release.get("latestVersion"));
		String assetName = string(release.get("assetName"));
		if (version.isBlank() || !SAFE_ASSET_NAME.matcher(assetName).matches()) {
			throw new IOException("GitHub Release 未提供可下载的 PrimeBackup Porting JAR");
		}
		Files.createDirectories(updatesDirectory);
		Map<String, Object> existing = pending();
		if (!existing.isEmpty()
				&& version.equals(string(existing.get("version")))
				&& Files.isRegularFile(Path.of(string(existing.get("jarPath"))))) {
			Path existingJar = Path.of(string(existing.get("jarPath")));
			String expectedSha = string(existing.get("sha256"));
			if (expectedSha.isBlank() || expectedSha.equalsIgnoreCase(sha256(existingJar))) {
				return existing;
			}
		}

		Path finalJar = updatesDirectory.resolve(assetName);
		Path partialJar = updatesDirectory.resolve(assetName + ".part");
		Files.deleteIfExists(partialJar);
		try {
			downloadBinary(release, partialJar);
			long expectedSize = longValue(release.get("assetSize"));
			if (expectedSize > 0 && Files.size(partialJar) != expectedSize) {
				throw new IOException(
						"更新包大小不一致，期望 " + expectedSize + "，实际 " + Files.size(partialJar)
				);
			}
			String actualSha = sha256(partialJar);
			String expectedSha = expectedChecksum(release);
			if (!expectedSha.isBlank() && !expectedSha.equalsIgnoreCase(actualSha)) {
				throw new IOException("更新包 SHA-256 校验失败");
			}
			moveReplacing(partialJar, finalJar);
			Path agentJar = extractAgent(finalJar, version);
			Map<String, Object> pending = new LinkedHashMap<>();
			pending.put("version", version);
			pending.put("tagName", string(release.get("tagName")));
			pending.put("releaseName", string(release.get("releaseName")));
			pending.put("releaseUrl", string(release.get("htmlUrl")));
			pending.put("repository", ManagerMain.GITHUB_REPOSITORY);
			pending.put("assetName", assetName);
			pending.put("jarPath", finalJar.toString());
			pending.put("agentJarPath", agentJar.toString());
			pending.put("sha256", actualSha);
			pending.put("size", Files.size(finalJar));
			pending.put("downloadedAt", Instant.now().toString());
			pending.put("status", "downloaded");
			pending.put("message", "更新包已下载，等待应用并重启相关服务");
			writePending(pending);
			return pending;
		} catch (IOException | InterruptedException | RuntimeException e) {
			Files.deleteIfExists(partialJar);
			throw e;
		}
	}

	synchronized Map<String, Object> stage(Map<String, Object> pending) throws IOException {
		if (pending == null || pending.isEmpty()) {
			throw new IOException("没有已下载的更新包");
		}
		String status = string(pending.get("status"));
		if ("staged".equals(status) && Files.isRegularFile(Path.of(string(pending.get("modPath"))))) {
			return pending;
		}
		Path jar = Path.of(string(pending.get("jarPath")));
		Path agentJar = Path.of(string(pending.get("agentJarPath")));
		if (!Files.isRegularFile(jar) || !Files.isRegularFile(agentJar)) {
			throw new IOException("更新包或内嵌 Agent 不存在，请重新下载更新");
		}
		String expectedSha = string(pending.get("sha256"));
		if (!expectedSha.isBlank() && !expectedSha.equalsIgnoreCase(sha256(jar))) {
			throw new IOException("已下载更新包的 SHA-256 发生变化，请重新下载");
		}

		Path modsDirectory = config.serverDirectory().resolve("mods");
		Files.createDirectories(modsDirectory);
		String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
				.withZone(java.time.ZoneOffset.UTC)
				.format(Instant.now());
		Path backupDirectory = runtime.workspace()
				.resolve("backups")
				.resolve("pre-update-" + stamp);
		Files.createDirectories(backupDirectory);

		List<String> previousMods = new ArrayList<>();
		String assetName = string(pending.get("assetName"));
		Path targetMod = modsDirectory.resolve(assetName);
		List<Path> existingMods;
		try (var stream = Files.list(modsDirectory)) {
			existingMods = stream.filter(Files::isRegularFile)
					.filter(file -> {
						String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
						return name.startsWith("primebackup-server-porting") && name.endsWith(".jar");
					})
					.toList();
		}
		for (Path file : existingMods) {
			Path backup = backupDirectory.resolve(file.getFileName());
			Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
			previousMods.add(file.toString());
			if (!file.toAbsolutePath().normalize().equals(targetMod.toAbsolutePath().normalize())) {
				Files.delete(file);
			}
		}
		Files.copy(jar, targetMod, StandardCopyOption.REPLACE_EXISTING);

		Path managerHome = config.path().getParent();
		Path nextAgent = managerHome.resolve("primebackup-agent.next.jar");
		Files.copy(agentJar, nextAgent, StandardCopyOption.REPLACE_EXISTING);

		Map<String, Object> staged = new LinkedHashMap<>(pending);
		staged.put("status", "staged");
		staged.put("modPath", targetMod.toString());
		staged.put("agentNextPath", nextAgent.toString());
		staged.put("modsDirectory", modsDirectory.toString());
		staged.put("previousMods", previousMods);
		staged.put("backupDirectory", backupDirectory.toString());
		staged.put("stagedAt", Instant.now().toString());
		staged.put("message", "更新已暂存，请重新运行 PrimeBackup 启动脚本以切换到最新版本");
		writePending(staged);
		return staged;
	}

	private void downloadBinary(Map<String, Object> release, Path destination)
			throws IOException, InterruptedException {
		String token = githubToken();
		String url = !token.isBlank() && !string(release.get("assetApiUrl")).isBlank()
				? string(release.get("assetApiUrl"))
				: string(release.get("assetUrl"));
		if (url.isBlank()) {
			throw new IOException("GitHub Release 缺少更新包下载地址");
		}
		HttpRequest.Builder request = HttpRequest.newBuilder()
				.uri(URI.create(url))
				.timeout(Duration.ofMinutes(5))
				.header("User-Agent", "PrimeBackupPorting/" + ManagerMain.VERSION)
				.header("Accept", !token.isBlank() ? "application/octet-stream" : "application/java-archive")
				.GET();
		if (!token.isBlank()) {
			request.header("Authorization", "Bearer " + token);
		}
		HttpResponse<Path> response = HTTP.send(
				request.build(),
				HttpResponse.BodyHandlers.ofFile(destination)
		);
		if (response.statusCode() != 200) {
			Files.deleteIfExists(destination);
			throw new IOException("下载更新包失败：HTTP " + response.statusCode());
		}
	}

	private String expectedChecksum(Map<String, Object> release)
			throws IOException, InterruptedException {
		String checksum = "";
		String token = githubToken();
		String checksumUrl = !token.isBlank() && !string(release.get("checksumApiUrl")).isBlank()
				? string(release.get("checksumApiUrl"))
				: string(release.get("checksumUrl"));
		if (!checksumUrl.isBlank()) {
			HttpRequest.Builder request = HttpRequest.newBuilder()
					.uri(URI.create(checksumUrl))
					.timeout(Duration.ofSeconds(20))
					.header("User-Agent", "PrimeBackupPorting/" + ManagerMain.VERSION)
					.header("Accept", !token.isBlank() ? "application/octet-stream" : "text/plain")
					.GET();
			if (!token.isBlank()) {
				request.header("Authorization", "Bearer " + token);
			}
			HttpResponse<String> response = HTTP.send(
					request.build(),
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
			);
			if (response.statusCode() == 200) {
				Matcher matcher = SHA256_PATTERN.matcher(response.body());
				if (matcher.find()) {
					checksum = matcher.group(1);
				}
			}
		}
		if (checksum.isBlank()) {
			String digest = string(release.get("assetDigest"));
			if (digest.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
				checksum = digest.substring("sha256:".length());
			}
		}
		return checksum.trim().toLowerCase(Locale.ROOT);
	}

	private Path extractAgent(Path releaseJar, String version) throws IOException {
		Path target = updatesDirectory.resolve("primebackup-agent-" + safeVersion(version) + ".jar");
		Path temporary = updatesDirectory.resolve(target.getFileName() + ".part");
		try (ZipFile zip = new ZipFile(releaseJar.toFile())) {
			ZipEntry entry = zip.getEntry("primebackup/primebackup-agent.jar");
			if (entry == null) {
				throw new IOException("更新包中缺少内嵌 Agent JAR");
			}
			try (InputStream input = zip.getInputStream(entry)) {
				Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
			}
		}
		if (!Files.isRegularFile(temporary) || Files.size(temporary) == 0L) {
			Files.deleteIfExists(temporary);
			throw new IOException("提取内嵌 Agent JAR 失败");
		}
		moveReplacing(temporary, target);
		return target;
	}

	private void writePending(Map<String, Object> pending) throws IOException {
		Files.createDirectories(updatesDirectory);
		Path temporary = updatesDirectory.resolve("pending-update.json.tmp");
		Files.writeString(temporary, GSON.toJson(pending) + "\n", StandardCharsets.UTF_8);
		moveReplacing(temporary, pendingFile);
	}

	private static void moveReplacing(Path source, Path target) throws IOException {
		try {
			Files.move(
					source,
					target,
					StandardCopyOption.REPLACE_EXISTING,
					StandardCopyOption.ATOMIC_MOVE
			);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private static String safeVersion(String version) {
		return version.replaceAll("[^A-Za-z0-9._-]", "_");
	}

	private static String githubToken() {
		String token = System.getenv("PRIMEBACKUP_GITHUB_TOKEN");
		if (token == null || token.isBlank()) {
			token = System.getenv("GITHUB_TOKEN");
		}
		return token == null ? "" : token.trim();
	}

	private static String sha256(Path file) throws IOException {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			try (InputStream input = Files.newInputStream(file)) {
				byte[] buffer = new byte[16384];
				int read;
				while ((read = input.read(buffer)) >= 0) {
					if (read > 0) {
						digest.update(buffer, 0, read);
					}
				}
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IOException("SHA-256 is unavailable", e);
		}
	}

	private static String string(Object value) {
		return value == null ? "" : String.valueOf(value).trim();
	}

	private static long longValue(Object value) {
		if (value instanceof Number number) {
			return number.longValue();
		}
		try {
			return Long.parseLong(string(value));
		} catch (NumberFormatException ignored) {
			return 0L;
		}
	}
}

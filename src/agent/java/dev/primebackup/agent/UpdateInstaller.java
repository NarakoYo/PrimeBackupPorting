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
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class UpdateInstaller {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Pattern SHA256_PATTERN = Pattern.compile("(?i)\\b([0-9a-f]{64})\\b");
	private static final Pattern SAFE_ASSET_NAME = Pattern.compile("[A-Za-z0-9._-]+\\.jar");
	private static final Duration MOD_REPLACE_RETRY = Duration.ofSeconds(3);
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
		Map<String, Object> value = readPendingRaw();
		if (value.isEmpty()) {
			return;
		}
		String version = string(value.get("version"));
		if (!version.isBlank() && version.equals(ManagerMain.VERSION)) {
			if (needsDeferredReplacement(value)) {
				value = finishDeferredReplacementLocked(5);
				if (needsDeferredReplacement(value)) {
					return;
				}
			}
			deletePendingFileQuietly();
			String nextAgentPath = string(value.get("agentNextPath"));
			if (!nextAgentPath.isBlank()) {
				try {
					Files.deleteIfExists(Path.of(nextAgentPath));
				} catch (IOException ignored) {
				}
			}
		}
	}

	synchronized Map<String, Object> pending() {
		Map<String, Object> value = readPendingRaw();
		if (value.isEmpty()) {
			return Map.of();
		}
		String version = string(value.get("version"));
		if (!version.isBlank() && version.equals(ManagerMain.VERSION)) {
			if (needsDeferredReplacement(value)) {
				return value;
			}
			deletePendingFileQuietly();
			String nextAgentPath = string(value.get("agentNextPath"));
			if (!nextAgentPath.isBlank()) {
				try {
					Files.deleteIfExists(Path.of(nextAgentPath));
				} catch (IOException ignored) {
				}
			}
			return Map.of();
		}
		return value;
	}

	private Map<String, Object> readPendingRaw() {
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
			return value;
		} catch (Exception e) {
			return Map.of();
		}
	}

	private void deletePendingFileQuietly() {
		try {
			Files.deleteIfExists(pendingFile);
		} catch (IOException ignored) {
		}
	}

	synchronized boolean hasDeferredReplacement() {
		return needsDeferredReplacement(readPendingRaw());
	}

	synchronized Map<String, Object> finishDeferredReplacement(long timeoutSeconds) {
		Map<String, Object> pending = readPendingRaw();
		if (pending.isEmpty() || !needsDeferredReplacement(pending)) {
			return pending;
		}
		long seconds = Math.max(1L, timeoutSeconds);
		return finishDeferredReplacementLocked(seconds);
	}

	private Map<String, Object> finishDeferredReplacementLocked(long timeoutSeconds) {
		Map<String, Object> pending = readPendingRaw();
		if (pending.isEmpty() || !needsDeferredReplacement(pending)) {
			return pending;
		}
		Path jar = Path.of(string(pending.get("jarPath")));
		Path targetMod = Path.of(string(pending.get("targetModPath")));
		Path modsDirectory = targetMod.getParent() == null
				? config.serverDirectory().resolve("mods")
				: targetMod.getParent();
		Path backupDirectory = string(pending.get("backupDirectory")).isBlank()
				? updatesDirectory.resolve("mod-backups")
				: Path.of(string(pending.get("backupDirectory")));
		if (!Files.isRegularFile(jar) || targetMod.getFileName() == null) {
			Map<String, Object> failed = new LinkedHashMap<>(pending);
			failed.put("message", "待切换的更新包不存在，请重新下载更新");
			writePendingQuietly(failed);
			return failed;
		}
		try {
			Files.createDirectories(modsDirectory);
			Files.createDirectories(backupDirectory);
			List<Path> existingMods = findPrimeBackupMods(modsDirectory);
			boolean installed = installModJarWithRetry(
					jar,
					modsDirectory,
					targetMod,
					existingMods,
					backupDirectory,
					Duration.ofSeconds(Math.max(1L, timeoutSeconds))
			);
			Map<String, Object> updated = new LinkedHashMap<>(pending);
			if (installed) {
				updated.put("status", "staged");
				updated.put("modReplaced", true);
				updated.put("deferredModReplacement", false);
				updated.put("modPath", targetMod.toString());
				updated.put("message", "旧模组文件已释放并完成替换，等待 Manager 重启后加载新版本");
			} else {
				updated.put("modReplaced", false);
				updated.put("deferredModReplacement", true);
				updated.put("status", "awaiting_file_release");
				updated.put(
						"message",
						"旧模组文件仍被其他进程占用；新版本已保留在更新目录，释放占用后会自动完成替换"
				);
			}
			writePendingQuietly(updated);
			return updated;
		} catch (Exception e) {
			Map<String, Object> failed = new LinkedHashMap<>(pending);
			failed.put("status", "awaiting_file_release");
			failed.put("deferredModReplacement", true);
			failed.put("message", "等待旧模组文件释放失败：" + shortMessage(e));
			writePendingQuietly(failed);
			return failed;
		}
	}

	private static boolean needsDeferredReplacement(Map<String, Object> pending) {
		if (pending == null || pending.isEmpty()) return false;
		String targetModPath = string(pending.get("targetModPath"));
		String jarPath = string(pending.get("jarPath"));
		if (targetModPath.isBlank() || jarPath.isBlank()) return false;
		if (Boolean.TRUE.equals(pending.get("modReplaced"))) return false;
		return Boolean.TRUE.equals(pending.get("deferredModReplacement"));
	}

	private static String shortMessage(Throwable error) {
		Throwable current = error;
		while (current.getCause() != null) current = current.getCause();
		String message = current.getMessage();
		return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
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
			pending.put("message", "更新包已下载并校验，等待应用并自动重启管理服务");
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
		List<String> backupWarnings = new ArrayList<>();
		String assetName = string(pending.get("assetName"));
		Path targetMod = modsDirectory.resolve(assetName);
		List<Path> existingMods = findPrimeBackupMods(modsDirectory);
		for (Path file : existingMods) {
			Path backup = backupDirectory.resolve(file.getFileName());
			try {
				Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException e) {
				backupWarnings.add(file.getFileName() + "：" + shortMessage(e));
			}
			previousMods.add(file.toString());
		}
		boolean modReplaced = installModJarWithRetry(
				jar,
				modsDirectory,
				targetMod,
				existingMods,
				backupDirectory,
				MOD_REPLACE_RETRY
		);

		Path managerHome = config.path().getParent();
		Path nextAgent = prepareNextAgent(managerHome, agentJar, stamp);

		Map<String, Object> staged = new LinkedHashMap<>(pending);
		staged.put("status", "staged");
		staged.put("targetModPath", targetMod.toString());
		if (modReplaced) {
			staged.put("modPath", targetMod.toString());
		}
		staged.put("modReplaced", modReplaced);
		staged.put("deferredModReplacement", !modReplaced);
		staged.put("agentNextPath", nextAgent.toString());
		staged.put("modsDirectory", modsDirectory.toString());
		staged.put("previousMods", previousMods);
		staged.put("backupDirectory", backupDirectory.toString());
		if (!backupWarnings.isEmpty()) {
			staged.put("backupWarnings", backupWarnings);
		}
		staged.put("stagedAt", Instant.now().toString());
		staged.put(
				"message",
				modReplaced
						? "更新已暂存，等待 Manager 自动重启并加载新版本"
						: "更新包已暂存；旧模组文件仍被占用，将在管理服务退出后自动完成替换"
		);
		writePending(staged);
		return staged;
	}

	private static List<Path> findPrimeBackupMods(Path modsDirectory) throws IOException {
		if (!Files.isDirectory(modsDirectory)) return List.of();
		try (var stream = Files.list(modsDirectory)) {
			return stream.filter(Files::isRegularFile)
					.filter(file -> {
						String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
						return name.startsWith("primebackup-server-porting") && name.endsWith(".jar");
					})
					.toList();
		}
	}

	private static Path prepareNextAgent(Path managerHome, Path agentJar, String stamp) throws IOException {
		Files.createDirectories(managerHome);
		Path preferred = managerHome.resolve("primebackup-agent.next.jar");
		try {
			copyReplacingWithRetry(agentJar, preferred, MOD_REPLACE_RETRY);
			return preferred;
		} catch (IOException ignored) {
			Path alternate = managerHome.resolve("primebackup-agent.next-" + stamp + ".jar");
			copyReplacingWithRetry(agentJar, alternate, MOD_REPLACE_RETRY);
			return alternate;
		}
	}

	private static void copyReplacingWithRetry(Path source, Path target, Duration timeout) throws IOException {
		IOException last = null;
		long deadline = System.nanoTime() + timeout.toNanos();
		while (System.nanoTime() < deadline) {
			try {
				Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
				return;
			} catch (IOException e) {
				last = e;
				try {
					TimeUnit.MILLISECONDS.sleep(200L);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new IOException("等待文件释放时被中断", interrupted);
				}
			}
		}
		throw last == null ? new IOException("复制文件失败：" + target.getFileName()) : last;
	}

	private static boolean installModJarWithRetry(
			Path jar,
			Path modsDirectory,
			Path targetMod,
			List<Path> existingMods,
			Path backupDirectory,
			Duration timeout
	) throws IOException {
		long deadline = System.nanoTime() + timeout.toNanos();
		while (true) {
			try {
				installModJarOnce(jar, modsDirectory, targetMod, existingMods, backupDirectory);
				return true;
			} catch (IOException e) {
				if (System.nanoTime() >= deadline) {
					return false;
				}
				try {
					TimeUnit.MILLISECONDS.sleep(250L);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new IOException("等待旧模组文件释放时被中断", interrupted);
				}
			}
		}
	}

	private static void installModJarOnce(
			Path jar,
			Path modsDirectory,
			Path targetMod,
			List<Path> existingMods,
			Path backupDirectory
	) throws IOException {
		Path temporary = modsDirectory.resolve(
				".primebackup-update-" + ProcessHandle.current().pid() + "-" + System.nanoTime() + ".tmp"
		);
		Files.copy(jar, temporary, StandardCopyOption.REPLACE_EXISTING);
		List<Path> removed = new ArrayList<>();
		try {
			Path normalizedTarget = targetMod.toAbsolutePath().normalize();
			for (Path file : existingMods) {
				if (!file.toAbsolutePath().normalize().equals(normalizedTarget)) {
					Files.deleteIfExists(file);
					removed.add(file);
				}
			}
			if (Files.exists(targetMod)) {
				Files.delete(targetMod);
				removed.add(targetMod);
			}
			moveReplacing(temporary, targetMod);
		} catch (IOException e) {
			Files.deleteIfExists(temporary);
			for (Path file : removed) {
				Path backup = backupDirectory.resolve(file.getFileName());
				if (Files.isRegularFile(backup)) {
					try {
						Files.copy(backup, file, StandardCopyOption.REPLACE_EXISTING);
					} catch (IOException restoreError) {
						e.addSuppressed(restoreError);
					}
				}
			}
			throw e;
		}
	}

	private void writePendingQuietly(Map<String, Object> pending) {
		try {
			writePending(pending);
		} catch (IOException ignored) {
		}
	}

	private void downloadBinary(Map<String, Object> release, Path destination)
			throws IOException, InterruptedException {
		String token = githubToken();
		String apiUrl = string(release.get("assetApiUrl"));
		String publicUrl = string(release.get("assetUrl"));
		String primaryUrl;
		boolean apiRequest;
		if (!token.isBlank() && !apiUrl.isBlank()) {
			primaryUrl = apiUrl;
			apiRequest = true;
		} else {
			primaryUrl = !publicUrl.isBlank() ? publicUrl : apiUrl;
			apiRequest = false;
		}
		if (primaryUrl.isBlank()) {
			throw new IOException("GitHub Release 缺少更新包下载地址");
		}
		HttpResponse<Path> response = sendDownload(
				primaryUrl,
				apiRequest ? token : "",
				apiRequest,
				destination
		);
		if (response.statusCode() == 200) {
			return;
		}
		Files.deleteIfExists(destination);
		int status = response.statusCode();
		if (!token.isBlank() && apiRequest && isCredentialFailure(status)) {
			String fallbackUrl = !publicUrl.isBlank() ? publicUrl : apiUrl;
			if (!fallbackUrl.isBlank()) {
				response = sendDownload(fallbackUrl, "", false, destination);
				if (response.statusCode() == 200) {
					return;
				}
				Files.deleteIfExists(destination);
				status = response.statusCode();
			}
		}
		throw new IOException("下载更新包失败：HTTP " + status);
	}

	private static HttpResponse<Path> sendDownload(
			String url,
			String token,
			boolean apiRequest,
			Path destination
	) throws IOException, InterruptedException {
		HttpRequest.Builder request = HttpRequest.newBuilder()
				.uri(URI.create(url))
				.timeout(Duration.ofMinutes(5))
				.header("User-Agent", "PrimeBackupPorting/" + ManagerMain.VERSION)
				.header("Accept", apiRequest ? "application/octet-stream" : "application/java-archive")
				.GET();
		if (apiRequest && !token.isBlank()) {
			request.header("Authorization", "Bearer " + token);
		}
		return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofFile(destination));
	}

	private static boolean isCredentialFailure(int status) {
		return status == 401 || status == 403 || status == 404 || status == 429;
	}

	private String expectedChecksum(Map<String, Object> release)
			throws IOException, InterruptedException {
		String checksum = "";
		String token = githubToken();
		String apiUrl = string(release.get("checksumApiUrl"));
		String publicUrl = string(release.get("checksumUrl"));
		if (!token.isBlank() && !apiUrl.isBlank()) {
			checksum = fetchChecksum(apiUrl, token, true);
			if (checksum.isBlank()) {
				checksum = fetchChecksum(!publicUrl.isBlank() ? publicUrl : apiUrl, "", false);
			}
		} else {
			checksum = fetchChecksum(!publicUrl.isBlank() ? publicUrl : apiUrl, "", false);
		}
		if (checksum.isBlank()) {
			String digest = string(release.get("assetDigest"));
			if (digest.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
				checksum = digest.substring("sha256:".length());
			}
		}
		return checksum.trim().toLowerCase(Locale.ROOT);
	}

	private static String fetchChecksum(String url, String token, boolean apiRequest)
			throws IOException, InterruptedException {
		if (url == null || url.isBlank()) return "";
		HttpRequest.Builder request = HttpRequest.newBuilder()
				.uri(URI.create(url))
				.timeout(Duration.ofSeconds(20))
				.header("User-Agent", "PrimeBackupPorting/" + ManagerMain.VERSION)
				.header("Accept", apiRequest ? "application/octet-stream" : "text/plain")
				.GET();
		if (apiRequest && !token.isBlank()) {
			request.header("Authorization", "Bearer " + token);
		}
		HttpResponse<String> response = HTTP.send(
				request.build(),
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
		);
		if (response.statusCode() != 200) return "";
		Matcher matcher = SHA256_PATTERN.matcher(response.body());
		return matcher.find() ? matcher.group(1) : "";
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

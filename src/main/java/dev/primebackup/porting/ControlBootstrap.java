/*
 * PrimeBackup Porting - Startup bootstrap that synchronizes the isolated management agent from the newest mod JAR.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.porting;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class ControlBootstrap {
	static final int EXIT_CURRENT = 0;
	static final int EXIT_STAGED = 10;
	static final int EXIT_UNAVAILABLE = 2;
	static final int EXIT_FAILED = 3;
	static final String EMBEDDED_AGENT = "primebackup/primebackup-agent.jar";
	static final String AGENT_FILE = "primebackup-agent.jar";
	static final String PENDING_FILE = "primebackup-agent.next.tmp";
	static final String VERSION_FILE = "primebackup-agent.mod-version.txt";
	private static final long MAX_AGENT_BYTES = 512L * 1024L * 1024L;
	private static final Pattern VERSION_PATTERN = Pattern.compile(
			"\"version\"\\s*:\\s*\"([^\"]+)\""
	);

	private ControlBootstrap() {
	}

	public static void main(String[] args) {
		int exitCode;
		try {
			exitCode = run(args);
		} catch (Exception e) {
			String message = e.getMessage();
			System.err.println("PrimeBackup bootstrap failed: "
					+ (message == null || message.isBlank() ? e.getClass().getSimpleName() : message));
			exitCode = EXIT_FAILED;
		}
		if (exitCode != EXIT_CURRENT) {
			System.exit(exitCode);
		}
	}

	static int run(String[] args) {
		if (args == null || args.length < 3) {
			System.err.println("Usage: ControlBootstrap <stage|apply|install-launchers> <server-root> <control-home>");
			return EXIT_UNAVAILABLE;
		}
		String command = args[0].trim().toLowerCase(Locale.ROOT);
		Path root = Path.of(args[1]).toAbsolutePath().normalize();
		Path controlHome = Path.of(args[2]).toAbsolutePath().normalize();
		if (!root.equals(controlHome) && !controlHome.startsWith(root)) {
			System.err.println("Control home must be inside the server root");
			return EXIT_UNAVAILABLE;
		}
		return switch (command) {
			case "stage" -> stage(root, controlHome);
			case "apply" -> apply(root, controlHome);
			case "install-launchers" -> installLaunchers(root, controlHome);
			default -> {
				System.err.println("Unknown bootstrap command: " + command);
				yield EXIT_UNAVAILABLE;
			}
		};
	}

	static int stage(Path root, Path controlHome) {
		try {
			Files.createDirectories(controlHome);
			Path pending = controlHome.resolve(PENDING_FILE);
			Files.deleteIfExists(pending);
			Optional<ModCandidate> candidate = findNewestModJar(root.resolve("mods"));
			if (candidate.isEmpty()) {
				System.out.println("未在 mods 目录找到包含管理服务的新版 PrimeBackup Porting 模组");
				return EXIT_UNAVAILABLE;
			}
			ModCandidate selected = candidate.get();
			Path versionFile = controlHome.resolve(VERSION_FILE);
			writeTextAtomically(versionFile, selected.version() == null ? "" : selected.version());
			try (ZipFile zip = new ZipFile(selected.path().toFile())) {
				ZipEntry entry = zip.getEntry(EMBEDDED_AGENT);
				if (entry == null || entry.isDirectory()) return EXIT_UNAVAILABLE;
				try (InputStream input = zip.getInputStream(entry);
						OutputStream output = Files.newOutputStream(pending)) {
					byte[] buffer = new byte[64 * 1024];
					long total = 0;
					int read;
					while ((read = input.read(buffer)) >= 0) {
						if (read == 0) continue;
						total += read;
						if (total > MAX_AGENT_BYTES) {
							throw new IOException("Embedded agent exceeds size limit");
						}
						output.write(buffer, 0, read);
					}
				}
			}
			if (Files.size(pending) < 1024L) {
				Files.deleteIfExists(pending);
				return EXIT_UNAVAILABLE;
			}
			Path agent = controlHome.resolve(AGENT_FILE);
			if (Files.isRegularFile(agent) && Files.mismatch(agent, pending) == -1L) {
				Files.deleteIfExists(pending);
				System.out.println("管理服务已是最新版本：" + (selected.version() == null ? "unknown" : selected.version()));
				return EXIT_CURRENT;
			}
			System.out.println("已暂存新版管理服务：" + (selected.version() == null ? "unknown" : selected.version()));
			return EXIT_STAGED;
		} catch (Exception e) {
			System.err.println("暂存新版管理服务失败：" + message(e));
			return EXIT_FAILED;
		}
	}

	static int apply(Path root, Path controlHome) {
		try {
			Path pending = controlHome.resolve(PENDING_FILE);
			if (!Files.isRegularFile(pending) || Files.size(pending) < 1024L) {
				System.err.println("没有可应用的待更新管理服务");
				return EXIT_UNAVAILABLE;
			}
			Path agent = controlHome.resolve(AGENT_FILE);
			Files.move(pending, agent, StandardCopyOption.REPLACE_EXISTING);
			ControlScriptGenerator.write(root, controlHome);
			System.out.println("管理控制中心已更新到最新内嵌版本");
			return EXIT_CURRENT;
		} catch (Exception e) {
			System.err.println("应用管理服务更新失败：" + message(e));
			return EXIT_FAILED;
		}
	}

	static int installLaunchers(Path root, Path controlHome) {
		try {
			ControlScriptGenerator.write(root, controlHome);
			System.out.println("PrimeBackup 启动脚本已刷新");
			return EXIT_CURRENT;
		} catch (Exception e) {
			System.err.println("刷新启动脚本失败：" + message(e));
			return EXIT_FAILED;
		}
	}

	private static Optional<ModCandidate> findNewestModJar(Path mods) {
		if (!Files.isDirectory(mods)) return Optional.empty();
		List<ModCandidate> candidates = new ArrayList<>();
		try (var stream = Files.list(mods)) {
			List<Path> jars = stream
					.filter(Files::isRegularFile)
					.filter(path -> {
						String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
						return name.endsWith(".jar")
								&& name.contains("primebackup")
								&& !name.contains("sources")
								&& !name.contains("javadoc");
					})
					.toList();
			for (Path jar : jars) {
				try (ZipFile zip = new ZipFile(jar.toFile())) {
					ZipEntry agent = zip.getEntry(EMBEDDED_AGENT);
					if (agent == null || agent.isDirectory()) continue;
					String version = readFabricVersion(zip);
					long modified = Files.getLastModifiedTime(jar).toMillis();
					candidates.add(new ModCandidate(jar, version, modified));
				} catch (IOException ignored) {
					// Ignore malformed or non-mod jars in the directory.
				}
			}
		} catch (IOException ignored) {
			return Optional.empty();
		}
		return candidates.stream().max(ControlBootstrap::compareCandidates);
	}

	private static String readFabricVersion(ZipFile zip) {
		ZipEntry metadata = zip.getEntry("fabric.mod.json");
		if (metadata == null || metadata.isDirectory()) return null;
		try (InputStream input = zip.getInputStream(metadata)) {
			String json = new String(input.readAllBytes(), StandardCharsets.UTF_8);
			Matcher matcher = VERSION_PATTERN.matcher(json);
			return matcher.find() ? matcher.group(1).trim() : null;
		} catch (IOException ignored) {
			return null;
		}
	}

	private static int compareCandidates(ModCandidate left, ModCandidate right) {
		if (left.version() != null && right.version() != null) {
			int versionOrder = compareVersions(left.version(), right.version());
			if (versionOrder != 0) return versionOrder;
		} else if (left.version() != null) {
			return 1;
		} else if (right.version() != null) {
			return -1;
		}
		return Long.compare(left.modifiedAt(), right.modifiedAt());
	}

	static int compareVersions(String left, String right) {
		List<BigInteger> leftNumbers = versionNumbers(left);
		List<BigInteger> rightNumbers = versionNumbers(right);
		int count = Math.max(leftNumbers.size(), rightNumbers.size());
		for (int index = 0; index < count; index++) {
			BigInteger a = index < leftNumbers.size() ? leftNumbers.get(index) : BigInteger.ZERO;
			BigInteger b = index < rightNumbers.size() ? rightNumbers.get(index) : BigInteger.ZERO;
			int order = a.compareTo(b);
			if (order != 0) return order;
		}
		boolean leftPre = hasPrereleaseSuffix(left);
		boolean rightPre = hasPrereleaseSuffix(right);
		if (leftPre != rightPre) return leftPre ? -1 : 1;
		return left.compareToIgnoreCase(right);
	}

	private static List<BigInteger> versionNumbers(String value) {
		List<BigInteger> numbers = new ArrayList<>();
		Matcher matcher = Pattern.compile("\\d+").matcher(value == null ? "" : value);
		while (matcher.find()) {
			try {
				numbers.add(new BigInteger(matcher.group()));
			} catch (NumberFormatException ignored) {
			}
		}
		return numbers;
	}

	private static boolean hasPrereleaseSuffix(String value) {
		if (value == null) return false;
		String lower = value.toLowerCase(Locale.ROOT);
		return lower.contains("alpha") || lower.contains("beta") || lower.contains("snapshot");
	}

	private static void writeTextAtomically(Path target, String value) throws IOException {
		Files.createDirectories(target.getParent());
		Path temp = target.resolveSibling(target.getFileName() + ".tmp");
		Files.writeString(temp, value + System.lineSeparator(), StandardCharsets.UTF_8);
		Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
	}

	private static String message(Throwable error) {
		String message = error.getMessage();
		return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
	}

	private record ModCandidate(Path path, String version, long modifiedAt) {
	}
}

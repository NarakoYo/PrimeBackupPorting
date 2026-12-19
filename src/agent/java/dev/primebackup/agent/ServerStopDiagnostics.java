/*
 * PrimeBackup Porting - Classifies unexpected Minecraft/MCDR stops from recent logs and crash reports.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class ServerStopDiagnostics {
	private static final int MAX_LOG_TAIL_BYTES = 96 * 1024;
	private static final Pattern STARTING_PORT = Pattern.compile(
			"Starting Minecraft server on .*?:(\\d{2,5})\\b",
			Pattern.CASE_INSENSITIVE
	);
	private static final Pattern BIND_FAILURE = Pattern.compile(
			"FAILED TO BIND TO PORT|java\\.net\\.BindException|Address already in use",
			Pattern.CASE_INSENSITIVE
	);
	private static final Pattern BRIDGE_FAILURE = Pattern.compile(
			"(?:MCDR Bridge port|MCDR Bridge 端口|Configured TCP port)\\s*(\\d+)?.*?"
					+ "(?:already in use|已被)",
			Pattern.CASE_INSENSITIVE
	);
	private static final Pattern OUT_OF_MEMORY = Pattern.compile(
			"OutOfMemoryError|Java heap space|GC overhead limit exceeded|"
					+ "Cannot allocate memory|paging file is too small|内存不足",
			Pattern.CASE_INSENSITIVE
	);
	private static final Pattern CRASH_MARKER = Pattern.compile(
			"Encountered an unexpected exception|crash report has been saved|"
					+ "---- Minecraft Crash Report ----|Minecraft 异常崩溃",
			Pattern.CASE_INSENSITIVE
	);
	private static final Pattern CRASH_DESCRIPTION = Pattern.compile(
			"^\\s*Description:\\s*(.+)$",
			Pattern.CASE_INSENSITIVE
	);
	private static final Pattern EXCEPTION_LINE = Pattern.compile(
			"^(?:Caused by:\\s*)?((?:[A-Za-z_$][\\w$]*\\.)+[A-Za-z_$][\\w$]*(?:Exception|Error))"
					+ "(?::\\s*(.*))?$"
	);
	private static final Pattern WINDOWS_PATH = Pattern.compile(
			"[A-Za-z]:\\\\[^\\r\\n,;]+"
	);
	private static final Pattern POSIX_HOME_PATH = Pattern.compile(
			"(?:/home/|/root/|/Users/|/tmp/|/var/)[^\\s,;\"'<>|]+"
	);

	private ServerStopDiagnostics() {
	}

	record Diagnosis(
			String code,
			String title,
			String severity,
			String message,
			String body,
			Map<String, String> params,
			List<Map<String, String>> details
	) {
		Diagnosis {
			code = code == null ? "" : code;
			title = title == null ? "" : title;
			severity = severity == null ? "info" : severity;
			message = message == null ? "" : message;
			body = body == null ? "" : body;
			params = params == null ? Map.of() : Map.copyOf(params);
			details = details == null ? List.of() : List.copyOf(details);
		}

		String display() {
			return code.isBlank() ? message : "[" + code + "] " + message;
		}
	}

	static Diagnosis expectedStop(
			boolean attached,
			Integer exitCode,
			String stopReason
	) {
		String title = attached ? "旁挂 Bridge 已停止" : "MCDR 已停止";
		String summary = "已按管理请求安全停止";
		String body = attached
				? "旁挂模式下的 PrimeBackup Bridge 已按管理请求停止，管理后台继续运行。"
				: "Minecraft 与 MCDR 已按管理请求停止，管理后台继续运行，可继续管理配置、备份与日志。";
		List<Map<String, String>> details = new ArrayList<>();
		details.add(detail("停止方式", "主动停止"));
		if (stopReason != null && !stopReason.isBlank()) {
			details.add(detail("触发来源", stopReasonLabel(stopReason)));
		}
		if (exitCode != null) {
			details.add(detail("退出码", Integer.toString(exitCode)));
		}
		String severity = exitCode != null && exitCode != 0 ? "warning" : "info";
		return new Diagnosis("", title, severity, summary, body, Map.of(), details);
	}

	static Diagnosis unexpectedProcessStop(
			boolean attached,
			Path serverDirectory,
			int configuredMinecraftPort,
			List<String> processLogs,
			Integer exitCode,
			long processStartedAt
	) {
		LogEvidence evidence = collectEvidence(
				serverDirectory,
				processLogs,
				processStartedAt
		);
		Diagnosis diagnosis = classifyEvidence(
				evidence,
				configuredMinecraftPort,
				exitCode,
				false
		);
		if (diagnosis != null) {
			return withStopContext(diagnosis, attached, false);
		}
		Map<String, String> params = exitCode == null
				? Map.of()
				: ErrorCatalog.params("exitCode", Integer.toString(exitCode));
		String code = exitCode != null && exitCode != 0
				? ErrorCatalog.E_PROCESS_UNEXPECTED_EXIT
				: ErrorCatalog.E_STOP_REASON_UNKNOWN;
		String message = ErrorCatalog.message(code, params);
		String title = attached
				? (exitCode != null && exitCode != 0
						? "旁挂 Bridge 异常退出"
						: "旁挂 Bridge 已停止（原因未记录）")
				: (exitCode != null && exitCode != 0
						? "MCDR 异常退出"
						: "MCDR 已停止（原因未记录）");
		String body = (attached
				? "旁挂模式下的 PrimeBackup Bridge 未经管理请求即退出。"
				: "Minecraft 或 MCDR 未经管理请求即退出。")
				+ "管理后台仍然在线，可查看控制台日志确认原因后重新启动。";
		return new Diagnosis(
				code,
				title,
				exitCode != null && exitCode != 0 ? "error" : "warning",
				message,
				body,
				params,
				details(code, message, exitCode, null, List.of())
		);
	}

	static Diagnosis unexpectedMinecraftStop(
			Path serverDirectory,
			int configuredMinecraftPort,
			List<String> processLogs,
			long processStartedAt
	) {
		LogEvidence evidence = collectEvidence(serverDirectory, processLogs, processStartedAt);
		Diagnosis diagnosis = classifyEvidence(
				evidence,
				configuredMinecraftPort,
				null,
				true
		);
		if (diagnosis != null) {
			return withStopContext(diagnosis, false, true);
		}
		Map<String, String> params = Map.of();
		String message = ErrorCatalog.message(ErrorCatalog.E_MINECRAFT_STOPPED_UNEXPECTEDLY, params);
		return new Diagnosis(
				ErrorCatalog.E_MINECRAFT_STOPPED_UNEXPECTEDLY,
				"Minecraft 意外停止",
				"warning",
				message,
				"Minecraft 子进程已经停止，但 MCDR 仍在运行，且最近日志中没有识别到明确错误。"
						+ "如果并非手动停服，请查看服务端最新日志。",
				params,
				details(
						ErrorCatalog.E_MINECRAFT_STOPPED_UNEXPECTEDLY,
						message,
						null,
						null,
						List.of()
				)
		);
	}

	private static Diagnosis classifyEvidence(
			LogEvidence evidence,
			int configuredMinecraftPort,
			Integer exitCode,
			boolean minecraftOnly
	) {
		String text = evidence.combinedText();
		Matcher bridgeMatcher = BRIDGE_FAILURE.matcher(text);
		if (bridgeMatcher.find()) {
			String port = bridgeMatcher.group(1);
			if (port == null || port.isBlank()) {
				port = "?";
			}
			Map<String, String> params = ErrorCatalog.params("port", port);
			String message = ErrorCatalog.message(ErrorCatalog.E_BRIDGE_PORT_IN_USE, params);
			return new Diagnosis(
					ErrorCatalog.E_BRIDGE_PORT_IN_USE,
					"MCDR Bridge 端口冲突",
					"error",
					message,
					"MCDR Bridge 端口被占用，隔离服务无法继续提供管理与备份接口。"
							+ "请停止占用端口的程序或调整 bridgePort 后重新启动。",
					params,
					details(
							ErrorCatalog.E_BRIDGE_PORT_IN_USE,
							message,
							exitCode,
							null,
							List.of()
					)
			);
		}
		boolean bindFailure = BIND_FAILURE.matcher(text).find();
		boolean hasStartingPort = STARTING_PORT.matcher(text).find();
		if (bindFailure && (hasStartingPort || text.toLowerCase(Locale.ROOT).contains("failed to bind to port"))) {
			int port = configuredMinecraftPort;
			Matcher portMatcher = STARTING_PORT.matcher(text);
			if (portMatcher.find()) {
				try {
					port = Integer.parseInt(portMatcher.group(1));
				} catch (NumberFormatException ignored) {
				}
			}
			Map<String, String> params = ErrorCatalog.params("port", Integer.toString(port));
			String message = ErrorCatalog.message(ErrorCatalog.E_MINECRAFT_BIND_FAILED, params);
			return new Diagnosis(
					ErrorCatalog.E_MINECRAFT_BIND_FAILED,
					"Minecraft 因端口冲突停止",
					"error",
					message,
					"Minecraft 在绑定服务端端口时失败并退出。"
							+ "请在实例的“网络与端口”中修改 server-port，或停止占用该端口的程序后重新启动；"
							+ "控制中心不会自动改写已有端口配置。",
					params,
					details(
							ErrorCatalog.E_MINECRAFT_BIND_FAILED,
							message,
							exitCode,
							null,
							List.of(detail("配置文件", "server.properties"))
					)
			);
		}
		if (OUT_OF_MEMORY.matcher(text).find()) {
			Map<String, String> params = Map.of();
			String message = ErrorCatalog.message(ErrorCatalog.E_MINECRAFT_OUT_OF_MEMORY, params);
			return new Diagnosis(
					ErrorCatalog.E_MINECRAFT_OUT_OF_MEMORY,
					"Minecraft 因内存不足停止",
					"error",
					message,
					"Minecraft 的 Java 进程因可用内存不足退出。"
							+ "请检查实例的内存上限、系统剩余内存和启动参数后重新启动。",
					params,
					details(
							ErrorCatalog.E_MINECRAFT_OUT_OF_MEMORY,
							message,
							exitCode,
							null,
							List.of(detail("相关配置", "Java 内存参数 / 系统可用内存"))
					)
			);
		}
		boolean hasCrashReport = evidence.crashReportName != null;
		if (hasCrashReport || CRASH_MARKER.matcher(text).find()) {
			String reason = evidence.crashReason();
			if (reason.isBlank()) {
				reason = "未知异常";
			}
			String report = evidence.crashReportName == null
					? "logs/latest.log"
					: "crash-reports/" + evidence.crashReportName;
			Map<String, String> params = ErrorCatalog.params(
					"reason", reason,
					"report", report
			);
			String message = ErrorCatalog.message(ErrorCatalog.E_MINECRAFT_CRASHED, params);
			String title = minecraftOnly ? "Minecraft 异常崩溃" : "Minecraft 崩溃导致服务停止";
			return new Diagnosis(
					ErrorCatalog.E_MINECRAFT_CRASHED,
					title,
					"error",
					message,
					"Minecraft 发生未处理异常并停止。请优先查看最新崩溃报告，"
							+ "确认最近的模组、世界或启动参数变更后再重新启动。",
					params,
					details(
							ErrorCatalog.E_MINECRAFT_CRASHED,
							message,
							exitCode,
							evidence.crashReportName,
							List.of(detail("异常摘要", reason))
					)
			);
		}
		return null;
	}

	private static Diagnosis withStopContext(
			Diagnosis diagnosis,
			boolean attached,
			boolean minecraftOnly
	) {
		String body = diagnosis.body;
		if (minecraftOnly) {
			body += " MCDR 仍在运行，修正原因后可直接重新启动 Minecraft。";
		} else if (!attached) {
			body += " Minecraft 停止后 MCDR 也随之退出，管理后台仍在运行，修正原因后可重新启动。";
		}
		return new Diagnosis(
				diagnosis.code,
				diagnosis.title,
				diagnosis.severity.equals("info") ? "error" : diagnosis.severity,
				diagnosis.message,
				body,
				diagnosis.params,
				diagnosis.details
		);
	}

	private static List<Map<String, String>> details(
			String code,
			String message,
			Integer exitCode,
			String crashReportName,
			List<Map<String, String>> extra
	) {
		List<Map<String, String>> details = new ArrayList<>();
		if (!code.isBlank()) {
			details.add(detail("错误码", code));
		}
		if (message != null && !message.isBlank()) {
			details.add(detail("原因摘要", message));
		}
		if (exitCode != null) {
			details.add(detail("退出码", Integer.toString(exitCode)));
		}
		if (crashReportName != null && !crashReportName.isBlank()) {
			details.add(detail("崩溃报告", "crash-reports/" + crashReportName));
		}
		if (extra != null) {
			details.addAll(extra);
		}
		return details;
	}

	private static Map<String, String> detail(String label, String value) {
		Map<String, String> output = new LinkedHashMap<>();
		output.put("label", label);
		output.put("value", value == null ? "" : value);
		return output;
	}

	private static String stopReasonLabel(String reason) {
		String value = reason == null ? "" : reason.trim().toLowerCase(Locale.ROOT);
		return switch (value) {
			case "user_stop" -> "控制台或网页停止实例";
			case "user_stop_all" -> "控制台或网页停止全部服务";
			case "manager_shutdown" -> "关闭管理服务";
			case "update" -> "应用更新前的安全停服";
			case "console_stop" -> "MCDR 控制台停止命令";
			default -> reason == null || reason.isBlank() ? "主动停止" : reason;
		};
	}

	private static LogEvidence collectEvidence(
			Path serverDirectory,
			List<String> processLogs,
			long processStartedAt
	) {
		StringBuilder combined = new StringBuilder();
		if (processLogs != null) {
			int from = Math.max(0, processLogs.size() - 350);
			for (int i = from; i < processLogs.size(); i++) {
				String line = processLogs.get(i);
				if (line != null) {
					combined.append(line).append('\n');
				}
			}
		}
		if (serverDirectory != null) {
			String latest = readTail(serverDirectory.resolve("logs").resolve("latest.log"));
			if (!latest.isBlank()) {
				combined.append(latest).append('\n');
			}
			Path crashReport = latestCrashReport(serverDirectory.resolve("crash-reports"), processStartedAt);
			String crashTail = crashReport == null ? "" : readTail(crashReport);
			if (!crashTail.isBlank()) {
				combined.append(crashTail).append('\n');
			}
			return new LogEvidence(
					combined.toString(),
					crashReport == null || crashReport.getFileName() == null
							? null
							: crashReport.getFileName().toString(),
					crashTail,
					serverDirectory
			);
		}
		return new LogEvidence(combined.toString(), null, "", null);
	}

	private static Path latestCrashReport(Path crashDirectory, long processStartedAt) {
		if (crashDirectory == null || !Files.isDirectory(crashDirectory)) {
			return null;
		}
		try (Stream<Path> stream = Files.list(crashDirectory)) {
			return stream
					.filter(Files::isRegularFile)
					.filter(path -> path.getFileName().toString().endsWith(".txt"))
					.filter(path -> {
						try {
							long modified = Files.getLastModifiedTime(path).toMillis();
							return processStartedAt <= 0L || modified >= processStartedAt - 5000L;
						} catch (IOException e) {
							return false;
						}
					})
					.max(Comparator.comparingLong(ServerStopDiagnostics::lastModifiedMillis))
					.orElse(null);
		} catch (IOException ignored) {
			return null;
		}
	}

	private static long lastModifiedMillis(Path path) {
		try {
			return Files.getLastModifiedTime(path).toMillis();
		} catch (IOException e) {
			return 0L;
		}
	}

	private static String readTail(Path file) {
		if (file == null || !Files.isRegularFile(file)) {
			return "";
		}
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
			long size = channel.size();
			long start = Math.max(0L, size - MAX_LOG_TAIL_BYTES);
			int length = (int) Math.min(MAX_LOG_TAIL_BYTES, size);
			ByteBuffer buffer = ByteBuffer.allocate(length);
			channel.position(start);
			while (buffer.hasRemaining()) {
				int read = channel.read(buffer);
				if (read < 0) {
					break;
				}
			}
			buffer.flip();
			return StandardCharsets.UTF_8.decode(buffer).toString();
		} catch (IOException ignored) {
			return "";
		}
	}

	private record LogEvidence(
			String combinedText,
			String crashReportName,
			String crashReportText,
			Path serverDirectory
	) {
		String crashReason() {
			String description = "";
			String exception = "";
			for (String line : splitLines(crashReportText)) {
				Matcher descriptionMatcher = CRASH_DESCRIPTION.matcher(line);
				if (descriptionMatcher.matches()) {
					description = sanitizeReason(descriptionMatcher.group(1), serverDirectory);
					break;
				}
				if (exception.isBlank()) {
					Matcher exceptionMatcher = EXCEPTION_LINE.matcher(line.trim());
					if (exceptionMatcher.matches()) {
						String type = simpleName(exceptionMatcher.group(1));
						String detailText = exceptionMatcher.group(2);
						exception = detailText == null || detailText.isBlank()
								? type
								: type + ": " + detailText;
					}
				}
			}
			if (!description.isBlank()) {
				return description;
			}
			if (!exception.isBlank()) {
				return sanitizeReason(exception, serverDirectory);
			}
			for (String line : splitLines(combinedText)) {
				String trimmed = line.trim();
				if (trimmed.startsWith("at ")
						|| trimmed.startsWith("...")
						|| trimmed.contains("crash report has been saved")) {
					continue;
				}
				Matcher matcher = EXCEPTION_LINE.matcher(trimmed);
				if (matcher.matches()) {
					String type = simpleName(matcher.group(1));
					String detailText = matcher.group(2);
					return sanitizeReason(detailText == null || detailText.isBlank()
							? type
							: type + ": " + detailText, serverDirectory);
				}
			}
			return "";
		}

		private static List<String> splitLines(String value) {
			if (value == null || value.isBlank()) {
				return List.of();
			}
			return List.of(value.split("\\R"));
		}

		private static String simpleName(String qualified) {
			if (qualified == null || qualified.isBlank()) {
				return "未知异常";
			}
			int dot = qualified.lastIndexOf('.');
			return dot >= 0 && dot + 1 < qualified.length()
					? qualified.substring(dot + 1)
					: qualified;
		}

		private static String sanitizeReason(String value, Path serverDirectory) {
			String output = value == null ? "" : value.trim();
			if (serverDirectory != null) {
				String absolute = serverDirectory.toAbsolutePath().normalize().toString();
				String forward = absolute.replace('\\', '/');
				output = output.replace(absolute, "<服务器目录>");
				output = output.replace(forward, "<服务器目录>");
			}
			output = WINDOWS_PATH.matcher(output).replaceAll("<路径>");
			output = POSIX_HOME_PATH.matcher(output).replaceAll("<路径>");
			output = output.replace('\r', ' ').replace('\n', ' ').trim();
			if (output.length() > 240) {
				output = output.substring(0, 237) + "...";
			}
			return output;
		}
	}
}

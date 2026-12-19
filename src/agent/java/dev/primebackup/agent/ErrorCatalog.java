/*
 * PrimeBackup Porting - Stable error codes, localized default messages, and legacy error classification.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ErrorCatalog {
	static final String E_PORT_CONFLICT = "E_PORT_CONFLICT";
	static final String E_MINECRAFT_PORT_IN_USE = "E_MINECRAFT_PORT_IN_USE";
	static final String E_BRIDGE_PORT_IN_USE = "E_BRIDGE_PORT_IN_USE";
	static final String E_MANAGER_PORT_IN_USE = "E_MANAGER_PORT_IN_USE";
	static final String E_INVALID_PORT = "E_INVALID_PORT";
	static final String E_NETWORK_PORT_IN_USE = "E_NETWORK_PORT_IN_USE";
	static final String E_NETWORK_PORT_RESERVED = "E_NETWORK_PORT_RESERVED";
	static final String E_EULA_NOT_ACCEPTED = "E_EULA_NOT_ACCEPTED";
	static final String E_EULA_READ_FAILED = "E_EULA_READ_FAILED";
	static final String E_SERVER_JAR_MISSING = "E_SERVER_JAR_MISSING";
	static final String E_SERVER_JAR_NOT_CONFIGURED = "E_SERVER_JAR_NOT_CONFIGURED";
	static final String E_FABRIC_MOD_MISSING = "E_FABRIC_MOD_MISSING";
	static final String E_BRIDGE_SCRIPT_MISSING = "E_BRIDGE_SCRIPT_MISSING";
	static final String E_LIFECYCLE_BUSY = "E_LIFECYCLE_BUSY";
	static final String E_SERVICE_ACTION_INVALID = "E_SERVICE_ACTION_INVALID";
	static final String E_PROCESS_NOT_RUNNING = "E_PROCESS_NOT_RUNNING";
	static final String E_MCDR_OFFLINE = "E_MCDR_OFFLINE";
	static final String E_INSTANCE_NOT_RUNNING = "E_INSTANCE_NOT_RUNNING";
	static final String E_MCDR_NOT_RUNNING = "E_MCDR_NOT_RUNNING";
	static final String E_MINECRAFT_NOT_RUNNING = "E_MINECRAFT_NOT_RUNNING";
	static final String E_MINECRAFT_MUST_STOP = "E_MINECRAFT_MUST_STOP";
	static final String E_MINECRAFT_BIND_FAILED = "E_MINECRAFT_BIND_FAILED";
	static final String E_MINECRAFT_OUT_OF_MEMORY = "E_MINECRAFT_OUT_OF_MEMORY";
	static final String E_MINECRAFT_CRASHED = "E_MINECRAFT_CRASHED";
	static final String E_PROCESS_UNEXPECTED_EXIT = "E_PROCESS_UNEXPECTED_EXIT";
	static final String E_MINECRAFT_STOPPED_UNEXPECTEDLY = "E_MINECRAFT_STOPPED_UNEXPECTEDLY";
	static final String E_STOP_REASON_UNKNOWN = "E_STOP_REASON_UNKNOWN";
	static final String E_AGENT_OFFLINE = "E_AGENT_OFFLINE";
	static final String E_REQUEST_TOO_LARGE = "E_REQUEST_TOO_LARGE";
	static final String E_OPERATION_FAILED = "E_OPERATION_FAILED";
	static final String E_PRIMARY_INSTANCE_PROTECTED = "E_PRIMARY_INSTANCE_PROTECTED";
	static final String E_INSTANCE_DELETED = "E_INSTANCE_DELETED";
	static final String E_INSTANCE_RUNNING = "E_INSTANCE_RUNNING";
	static final String E_DELETE_CONFIRMATION_REQUIRED = "E_DELETE_CONFIRMATION_REQUIRED";
	static final String E_DELETE_DATA_CONFIRMATION_REQUIRED = "E_DELETE_DATA_CONFIRMATION_REQUIRED";
	static final String E_DELETE_DATA_UNSAFE = "E_DELETE_DATA_UNSAFE";
	static final String E_DELETE_BACKUP_FAILED = "E_DELETE_BACKUP_FAILED";
	static final String E_INSTANCE_NOT_FOUND = "E_INSTANCE_NOT_FOUND";
	static final String E_LOCAL_ADMIN_REQUIRED = "E_LOCAL_ADMIN_REQUIRED";

	private static final Map<String, String> TEMPLATES = Map.ofEntries(
			Map.entry(E_PORT_CONFLICT,
					"实例“{instance}”使用的 Minecraft 端口 {port} 与实例 {conflicts} 冲突。"
							+ "请在“网络与端口”中修改 server-port 后再启动，系统不会自动改写已有配置。"),
			Map.entry(E_MINECRAFT_PORT_IN_USE,
					"Minecraft 服务端端口 {port} 已被其他进程占用。"
							+ "请关闭占用该端口的程序，或在“网络与端口”中修改端口后再启动。"),
			Map.entry(E_BRIDGE_PORT_IN_USE,
					"MCDR Bridge 端口 {port} 已被占用。请停止占用该端口的程序，"
							+ "或修改该实例配置中的 bridgePort 后重试。"),
			Map.entry(E_MANAGER_PORT_IN_USE,
					"实例“{instance}”的 Manager 端口 {port} 已被占用。"
							+ "请修改实例配置中的 port，或停止冲突程序后重试。"),
			Map.entry(E_INVALID_PORT, "端口 {port} 无效，必须在 1-65535 之间。"),
			Map.entry(E_NETWORK_PORT_IN_USE,
					"TCP 端口 {port} 已被占用。请修改对应配置或停止占用端口的程序后重试。"),
			Map.entry(E_NETWORK_PORT_RESERVED,
					"TCP 端口 {port} 已被另一个 PrimeBackup 实例占用，系统不会自动改写端口配置。"),
			Map.entry(E_EULA_NOT_ACCEPTED,
					"尚未接受 Minecraft EULA。请先完成首次设置并确认 EULA，再启动服务。"),
			Map.entry(E_EULA_READ_FAILED,
					"读取 Minecraft EULA 状态失败，请检查 eula.txt 是否存在且可读。"),
			Map.entry(E_SERVER_JAR_MISSING,
					"未找到 Fabric 服务端启动 JAR。请将服务端启动文件放入实例目录，"
							+ "或在“实例管理”中点击“从主服补齐”。"),
			Map.entry(E_SERVER_JAR_NOT_CONFIGURED,
					"尚未配置 Fabric 服务端启动 JAR。请先完成实例初始化并选择服务端启动文件。"),
			Map.entry(E_FABRIC_MOD_MISSING,
					"缺少 PrimeBackup Porting Fabric 模组。请将模组放入实例的 mods/ 目录，"
							+ "或点击“从主服补齐”后再启动。"),
			Map.entry(E_BRIDGE_SCRIPT_MISSING,
					"PrimeBackup Bridge 脚本缺失，请检查管理器内置运行文件是否完整。"),
			Map.entry(E_LIFECYCLE_BUSY,
					"另一个服务生命周期操作正在执行（{operation}），请等待其完成后再试。"),
			Map.entry(E_SERVICE_ACTION_INVALID, "不支持的服务操作：{action}"),
			Map.entry(E_PROCESS_NOT_RUNNING, "服务进程当前未运行，无法执行该操作。"),
			Map.entry(E_MCDR_OFFLINE, "MCDR 当前未运行，请先启动 MCDR。"),
			Map.entry(E_INSTANCE_NOT_RUNNING,
					"实例“{instance}”尚未启动或控制代理未运行，请先启动该实例后再执行此操作。"),
			Map.entry(E_MCDR_NOT_RUNNING,
					"无法执行{operation}：实例“{instance}”的 MCDR 尚未运行或尚未就绪，"
							+ "请先启动 MCDR 并等待准备完成后再试。"),
			Map.entry(E_MINECRAFT_NOT_RUNNING,
					"无法执行{operation}：实例“{instance}”的 Minecraft 服务器尚未运行，"
							+ "请先启动 Minecraft 后再试。"),
			Map.entry(E_MINECRAFT_MUST_STOP,
					"无法执行{operation}：请先停止 Minecraft 服务器后再试。"),
			Map.entry(E_MINECRAFT_BIND_FAILED,
					"Minecraft 已因端口 {port} 绑定失败而停止：端口已被其他进程占用。"
							+ "请修改实例的 server-port，或关闭占用端口的程序后重试。"),
			Map.entry(E_MINECRAFT_OUT_OF_MEMORY,
					"Minecraft 因 Java 内存不足而停止。请检查内存参数和系统可用内存后重试。"),
			Map.entry(E_MINECRAFT_CRASHED,
					"Minecraft 异常崩溃并已停止：{reason}。崩溃报告：{report}。"),
			Map.entry(E_PROCESS_UNEXPECTED_EXIT,
					"服务进程意外退出（退出码 {exitCode}）。请查看控制台和 MCDR 日志了解原因。"),
			Map.entry(E_MINECRAFT_STOPPED_UNEXPECTEDLY,
					"Minecraft 已意外停止，但日志中没有识别到明确原因。请查看服务端最新日志。"),
			Map.entry(E_STOP_REASON_UNKNOWN,
					"服务进程意外停止，但日志中没有识别到明确原因。请查看控制台和服务端最新日志。"),
			Map.entry(E_AGENT_OFFLINE, "实例管理代理暂时未响应，正在自动重试。"),
			Map.entry(E_REQUEST_TOO_LARGE, "请求内容超过大小限制。"),
			Map.entry(E_OPERATION_FAILED, "{detail}"),
			Map.entry(E_PRIMARY_INSTANCE_PROTECTED,
					"主实例是控制中心核心，受保护，不能删除。"),
			Map.entry(E_INSTANCE_DELETED,
					"实例“{instance}”的文件已不存在或不完整，已禁止启动、重启、控制台等操作；"
							+ "当前只能删除实例登记。"),
			Map.entry(E_INSTANCE_RUNNING,
					"实例“{instance}”仍在运行。请先停止 Minecraft 与 MCDR，再删除实例。"),
			Map.entry(E_DELETE_CONFIRMATION_REQUIRED,
					"删除实例需要完成二次确认，并输入完整实例名称。"),
			Map.entry(E_DELETE_DATA_CONFIRMATION_REQUIRED,
					"已勾选删除实例全部数据，需要再次确认后才能永久删除。"),
			Map.entry(E_DELETE_DATA_UNSAFE,
					"实例“{instance}”的部分注册路径不在受控实例目录内，"
							+ "出于安全考虑不能自动删除全部数据；请取消勾选“删除全部数据”，改为仅删除实例登记。"),
			Map.entry(E_DELETE_BACKUP_FAILED,
					"删除前备份重要文件失败，已中止删除。请检查磁盘空间和文件权限。"),
			Map.entry(E_INSTANCE_NOT_FOUND, "实例不存在或已被删除：{id}"),
			Map.entry(E_LOCAL_ADMIN_REQUIRED,
					"用户与公钥管理仅允许在服务器本机或已验证的 SSH 隧道中操作；"
							+ "远程账号不能查看或修改登录用户与 SSH 公钥。")
	);

	private static final Pattern LEGACY_MINECRAFT_PORT = Pattern.compile(
			"Minecraft (?:server )?port\\s+(\\d+)\\s+(?:is already in use|已被)",
			Pattern.CASE_INSENSITIVE
	);
	private static final Pattern LEGACY_CHINESE_MINECRAFT_PORT = Pattern.compile(
			"Minecraft 端口\\s+(\\d+)\\s+已被"
	);
	private static final Pattern LEGACY_BRIDGE_PORT = Pattern.compile(
			"(?:MCDR Bridge port|MCDR Bridge 端口)\\s+(\\d+).*?(?:already in use|已被)",
			Pattern.CASE_INSENSITIVE
	);
	private static final Pattern LEGACY_CONFIGURED_PORT = Pattern.compile(
			"Configured TCP port\\s+(\\d+)\\s+is already (reserved by another PrimeBackup instance|in use)",
			Pattern.CASE_INSENSITIVE
	);
	private static final Pattern LEGACY_LIFECYCLE_BUSY = Pattern.compile(
			"Another server lifecycle operation is pending:\\s*(.*)",
			Pattern.CASE_INSENSITIVE
	);
	private static final Pattern LEGACY_PORT_SUFFIX = Pattern.compile(":(\\d{2,5})\\b");

	private ErrorCatalog() {
	}

	static final class CodedException extends IllegalStateException {
		private final String code;
		private final int status;
		private final Map<String, String> params;

		CodedException(
				String code,
				int status,
				Map<String, String> params,
				String message,
				Throwable cause
		) {
			super(message == null || message.isBlank() ? ErrorCatalog.message(code, params) : message, cause);
			this.code = code == null ? E_OPERATION_FAILED : code;
			this.status = status > 0 ? status : 409;
			this.params = immutableParams(params);
		}

		String code() {
			return code;
		}

		int status() {
			return status;
		}

		Map<String, String> params() {
			return params;
		}
	}

	static final class IoCodedException extends IOException {
		private final String code;
		private final int status;
		private final Map<String, String> params;

		IoCodedException(String code, int status, Map<String, String> params) {
			super(ErrorCatalog.message(code, params));
			this.code = code == null ? E_OPERATION_FAILED : code;
			this.status = status > 0 ? status : 409;
			this.params = immutableParams(params);
		}

		String code() {
			return code;
		}

		int status() {
			return status;
		}

		Map<String, String> params() {
			return params;
		}
	}

	record Problem(String code, String message, Map<String, String> params, int status) {
		Problem {
			code = code == null ? "" : code;
			message = message == null ? "" : message;
			params = immutableParams(params);
			status = status > 0 ? status : 500;
		}

		String display() {
			return code.isBlank() ? message : "[" + code + "] " + message;
		}
	}

	static Map<String, String> params(String... keyValues) {
		LinkedHashMap<String, String> output = new LinkedHashMap<>();
		if (keyValues != null) {
			for (int i = 0; i + 1 < keyValues.length; i += 2) {
				if (keyValues[i] != null && !keyValues[i].isBlank()) {
					output.put(keyValues[i], keyValues[i + 1] == null ? "" : keyValues[i + 1]);
				}
			}
		}
		return output;
	}

	static String message(String code, Map<String, String> params) {
		String template = TEMPLATES.getOrDefault(
				code == null ? "" : code,
				params != null && params.containsKey("detail") ? "{detail}" : (code == null ? "" : code)
		);
		return interpolate(template, params);
	}

	static Problem problem(String code, Map<String, String> params) {
		Map<String, String> safe = immutableParams(params);
		return new Problem(code, message(code, safe), safe, statusFor(code));
	}

	static CodedException coded(
			String code,
			int status,
			Map<String, String> params,
			Throwable cause
	) {
		return new CodedException(code, status, params, null, cause);
	}

	static CodedException coded(
			String code,
			int status,
			Map<String, String> params,
			String message,
			Throwable cause
	) {
		return new CodedException(code, status, params, message, cause);
	}

	static IoCodedException ioCoded(String code, int status, Map<String, String> params) {
		return new IoCodedException(code, status, params);
	}

	static CodedException portConflict(String instance, int port, String conflicts) {
		return coded(E_PORT_CONFLICT, 409, params(
				"instance", instance,
				"port", Integer.toString(port),
				"conflicts", conflicts == null || conflicts.isBlank() ? "其他实例" : conflicts
		), null);
	}

	static CodedException minecraftPortInUse(int port) {
		return coded(E_MINECRAFT_PORT_IN_USE, 409, params("port", Integer.toString(port)), null);
	}

	static CodedException bridgePortInUse(int port) {
		return coded(E_BRIDGE_PORT_IN_USE, 409, params("port", Integer.toString(port)), null);
	}

	static CodedException managerPortInUse(String instance, int port) {
		return coded(E_MANAGER_PORT_IN_USE, 409, params(
				"instance", instance,
				"port", Integer.toString(port)
		), null);
	}

	static CodedException invalidPort(int port) {
		return coded(E_INVALID_PORT, 400, params("port", Integer.toString(port)), null);
	}

	static CodedException networkPortInUse(int port) {
		return coded(E_NETWORK_PORT_IN_USE, 409, params("port", Integer.toString(port)), null);
	}

	static CodedException networkPortReserved(int port) {
		return coded(E_NETWORK_PORT_RESERVED, 409, params("port", Integer.toString(port)), null);
	}

	static CodedException eulaNotAccepted() {
		return coded(E_EULA_NOT_ACCEPTED, 409, Map.of(), null);
	}

	static CodedException eulaReadFailed(Throwable cause) {
		return coded(E_EULA_READ_FAILED, 500, Map.of(), cause);
	}

	static CodedException serverJarMissing() {
		return coded(E_SERVER_JAR_MISSING, 409, Map.of(), null);
	}

	static CodedException serverJarNotConfigured() {
		return coded(E_SERVER_JAR_NOT_CONFIGURED, 409, Map.of(), null);
	}

	static CodedException fabricModMissing() {
		return coded(E_FABRIC_MOD_MISSING, 409, Map.of(), null);
	}

	static CodedException bridgeScriptMissing() {
		return coded(E_BRIDGE_SCRIPT_MISSING, 500, Map.of(), null);
	}

	static CodedException lifecycleBusy(String operation) {
		return coded(E_LIFECYCLE_BUSY, 409, params(
				"operation", operation == null || operation.isBlank() ? "未知操作" : operation
		), null);
	}

	static CodedException serviceActionInvalid(String action) {
		return coded(E_SERVICE_ACTION_INVALID, 400, params(
				"action", action == null || action.isBlank() ? "-" : action
		), null);
	}

	static CodedException processNotRunning() {
		return coded(E_PROCESS_NOT_RUNNING, 409, Map.of(), null);
	}

	static CodedException mcdrOffline() {
		return coded(E_MCDR_OFFLINE, 409, Map.of(), null);
	}

	static CodedException instanceNotRunning(String instance) {
		return coded(E_INSTANCE_NOT_RUNNING, 409, params(
				"instance", instance == null || instance.isBlank() ? "当前实例" : instance
		), null);
	}

	static CodedException mcdrNotRunning(String instance, String operation) {
		return coded(E_MCDR_NOT_RUNNING, 409, params(
				"instance", instance == null || instance.isBlank() ? "当前实例" : instance,
				"operation", operation == null || operation.isBlank() ? "该操作" : operation
		), null);
	}

	static CodedException minecraftMustStop(String operation) {
		return coded(E_MINECRAFT_MUST_STOP, 409, params(
				"operation", operation == null || operation.isBlank() ? "该操作" : operation
		), null);
	}

	static CodedException minecraftNotRunning(String instance, String operation) {
		return coded(E_MINECRAFT_NOT_RUNNING, 409, params(
				"instance", instance == null || instance.isBlank() ? "当前实例" : instance,
				"operation", operation == null || operation.isBlank() ? "该操作" : operation
		), null);
	}

	static CodedException primaryInstanceProtected() {
		return coded(E_PRIMARY_INSTANCE_PROTECTED, 409, Map.of(), null);
	}

	static CodedException instanceDeleted(String instance) {
		return coded(E_INSTANCE_DELETED, 409, params(
				"instance", instance == null || instance.isBlank() ? "未知实例" : instance
		), null);
	}

	static CodedException instanceRunning(String instance) {
		return coded(E_INSTANCE_RUNNING, 409, params(
				"instance", instance == null || instance.isBlank() ? "未知实例" : instance
		), null);
	}

	static CodedException deleteConfirmationRequired() {
		return coded(E_DELETE_CONFIRMATION_REQUIRED, 409, Map.of(), null);
	}

	static CodedException deleteDataConfirmationRequired() {
		return coded(E_DELETE_DATA_CONFIRMATION_REQUIRED, 409, Map.of(), null);
	}

	static CodedException deleteDataUnsafe(String instance) {
		return coded(E_DELETE_DATA_UNSAFE, 409, params(
				"instance", instance == null || instance.isBlank() ? "未知实例" : instance
		), null);
	}

	static CodedException deleteBackupFailed(Throwable cause) {
		return coded(E_DELETE_BACKUP_FAILED, 500, Map.of(), cause);
	}

	static Problem classify(Throwable error) {
		Throwable current = error;
		while (current != null) {
			if (current instanceof CodedException coded) {
				return new Problem(
						coded.code(),
						coded.getMessage(),
						coded.params(),
						coded.status()
				);
			}
			if (current instanceof IoCodedException coded) {
				return new Problem(
						coded.code(),
						coded.getMessage(),
						coded.params(),
						coded.status()
				);
			}
			current = current.getCause();
		}
		String raw = rootMessage(error);
		Problem inferred = inferLegacy(raw);
		if (inferred != null) {
			return inferred;
		}
		return new Problem(
				E_OPERATION_FAILED,
				message(E_OPERATION_FAILED, params("detail", raw)),
				params("detail", raw),
				500
		);
	}

	static String display(Throwable error) {
		return classify(error).display();
	}

	static Map<String, Object> payload(Problem problem, String fallbackError) {
		Problem safe = problem == null
				? problem(E_OPERATION_FAILED, params("detail", "未知错误"))
				: problem;
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("error", fallbackError == null || fallbackError.isBlank()
				? (safe.code().isBlank() ? E_OPERATION_FAILED : safe.code())
				: fallbackError);
		output.put("code", safe.code());
		output.put("message", safe.message());
		if (!safe.params().isEmpty()) {
			output.put("params", safe.params());
		}
		return output;
	}

	private static Problem inferLegacy(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		Matcher matcher = LEGACY_MINECRAFT_PORT.matcher(raw);
		if (!matcher.find()) {
			matcher = LEGACY_CHINESE_MINECRAFT_PORT.matcher(raw);
			if (!matcher.find()) {
				matcher = null;
			}
		}
		if (matcher != null) {
			int port;
			try {
				port = Integer.parseInt(matcher.group(1));
			} catch (NumberFormatException e) {
				port = 0;
			}
			Map<String, String> params = params("port", port > 0 ? Integer.toString(port) : "?");
			return new Problem(
					E_MINECRAFT_PORT_IN_USE,
					message(E_MINECRAFT_PORT_IN_USE, params),
					params,
					409
			);
		}
		matcher = LEGACY_BRIDGE_PORT.matcher(raw);
		if (matcher.find()) {
			Map<String, String> params = params("port", matcher.group(1));
			return new Problem(
					E_BRIDGE_PORT_IN_USE,
					message(E_BRIDGE_PORT_IN_USE, params),
					params,
					409
			);
		}
		matcher = LEGACY_CONFIGURED_PORT.matcher(raw);
		if (matcher.find()) {
			boolean reserved = matcher.group(2).toLowerCase(Locale.ROOT).contains("reserved");
			String code = reserved ? E_NETWORK_PORT_RESERVED : E_NETWORK_PORT_IN_USE;
			Map<String, String> params = params("port", matcher.group(1));
			return new Problem(code, message(code, params), params, 409);
		}
		matcher = LEGACY_LIFECYCLE_BUSY.matcher(raw);
		if (matcher.find()) {
			Map<String, String> params = params(
					"operation", matcher.group(1) == null || matcher.group(1).isBlank()
							? "未知操作"
							: matcher.group(1)
			);
			return new Problem(
					E_LIFECYCLE_BUSY,
					message(E_LIFECYCLE_BUSY, params),
					params,
					409
			);
		}
		String lower = raw.toLowerCase(Locale.ROOT);
		if (lower.contains("the minecraft eula must be accepted")
				|| raw.contains("尚未接受 Minecraft EULA")) {
			Map<String, String> params = Map.of();
			return new Problem(E_EULA_NOT_ACCEPTED, message(E_EULA_NOT_ACCEPTED, params), params, 409);
		}
		if (lower.contains("failed to read minecraft eula state")) {
			Map<String, String> params = Map.of();
			return new Problem(E_EULA_READ_FAILED, message(E_EULA_READ_FAILED, params), params, 500);
		}
		if (lower.contains("no fabric server launcher jar was detected")
				|| lower.contains("缺少 fabric 服务端启动 jar")) {
			Map<String, String> params = Map.of();
			return new Problem(E_SERVER_JAR_MISSING, message(E_SERVER_JAR_MISSING, params), params, 409);
		}
		if (lower.contains("fabric server launcher jar is not configured")
				|| raw.contains("尚未配置 Fabric 服务端启动 JAR")) {
			Map<String, String> params = Map.of();
			return new Problem(
					E_SERVER_JAR_NOT_CONFIGURED,
					message(E_SERVER_JAR_NOT_CONFIGURED, params),
					params,
					409
			);
		}
		if (raw.contains("缺少 PrimeBackup Porting Fabric 模组")) {
			Map<String, String> params = Map.of();
			return new Problem(E_FABRIC_MOD_MISSING, message(E_FABRIC_MOD_MISSING, params), params, 409);
		}
		if (lower.contains("server process is not running")
				|| raw.contains("服务进程当前未运行")) {
			Map<String, String> params = Map.of();
			return new Problem(E_PROCESS_NOT_RUNNING, message(E_PROCESS_NOT_RUNNING, params), params, 409);
		}
		if (lower.contains("invalid service action")) {
			Map<String, String> params = params("action", "?");
			return new Problem(
					E_SERVICE_ACTION_INVALID,
					message(E_SERVICE_ACTION_INVALID, params),
					params,
					400
			);
		}
		if (lower.contains("connection refused")
				|| lower.contains("getsockopt")
				|| lower.contains("econnrefused")) {
			Map<String, String> params = Map.of();
			return new Problem(E_AGENT_OFFLINE, message(E_AGENT_OFFLINE, params), params, 503);
		}
		if (lower.contains("address already in use")
				|| lower.contains("failed to bind to port")
				|| lower.contains("java.net.bindexception")) {
			String port = "?";
			Matcher portMatcher = LEGACY_PORT_SUFFIX.matcher(raw);
			if (portMatcher.find()) {
				port = portMatcher.group(1);
			}
			Map<String, String> params = params("port", port);
			return new Problem(
					E_MINECRAFT_PORT_IN_USE,
					message(E_MINECRAFT_PORT_IN_USE, params),
					params,
					409
			);
		}
		if (lower.contains("another server lifecycle operation is pending")) {
			Map<String, String> params = params("operation", "未知操作");
			return new Problem(
					E_LIFECYCLE_BUSY,
					message(E_LIFECYCLE_BUSY, params),
					params,
					409
			);
		}
		return null;
	}

	private static int statusFor(String code) {
		if (E_INVALID_PORT.equals(code) || E_SERVICE_ACTION_INVALID.equals(code)) {
			return 400;
		}
		if (E_LOCAL_ADMIN_REQUIRED.equals(code)) {
			return 403;
		}
		if (E_INSTANCE_NOT_FOUND.equals(code)) {
			return 404;
		}
		if (E_AGENT_OFFLINE.equals(code)) {
			return 503;
		}
		if (E_EULA_READ_FAILED.equals(code)
				|| E_BRIDGE_SCRIPT_MISSING.equals(code)
				|| E_OPERATION_FAILED.equals(code)) {
			return 500;
		}
		return 409;
	}

	private static String interpolate(String template, Map<String, String> params) {
		String output = template == null ? "" : template;
		if (params != null && !params.isEmpty()) {
			for (Map.Entry<String, String> entry : params.entrySet()) {
				output = output.replace(
						"{" + entry.getKey() + "}",
						entry.getValue() == null ? "" : entry.getValue()
				);
			}
		}
		return output;
	}

	private static Map<String, String> immutableParams(Map<String, String> params) {
		if (params == null || params.isEmpty()) {
			return Map.of();
		}
		LinkedHashMap<String, String> copy = new LinkedHashMap<>();
		for (Map.Entry<String, String> entry : params.entrySet()) {
			if (entry.getKey() != null) {
				copy.put(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
			}
		}
		return Map.copyOf(copy);
	}

	private static String rootMessage(Throwable error) {
		Throwable current = error;
		while (current != null && current.getCause() != null) {
			current = current.getCause();
		}
		if (current == null) {
			return "未知错误";
		}
		return current.getMessage() == null || current.getMessage().isBlank()
				? current.getClass().getSimpleName()
				: current.getMessage();
	}
}

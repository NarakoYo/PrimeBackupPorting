/*
 * PrimeBackup Porting - Coordinates managed and attached lifecycle, heartbeat state, backups, updates, and safe shutdown.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

final class ManagerService implements AutoCloseable {
	private static final long HEARTBEAT_STALE_MILLIS = 45_000L;
	private static final long AUTO_UPDATE_INITIAL_DELAY_SECONDS = 2L;
	private static final long AUTO_UPDATE_INTERVAL_SECONDS = 6L * 60L * 60L;
	private static final long AUTO_UPDATE_EVENT_THROTTLE_MILLIS = 10L * 60L * 1000L;

	private final ManagerConfig config;
	private final RuntimeManager runtime;
	private final ManagerUsers users;
	private final ManagerMessages messages;
	private final LocalizationManager localization;
	private final UpdateChecker updateChecker;
	private final UpdateInstaller updateInstaller;
	private final PythonBridgeClient bridge;
	private final EventHub events;
	private final ProcessSupervisor process;
	private final Deque<ControlJob> controlJobs = new ArrayDeque<>();
	private final RestartScheduler restartScheduler;
	private final ScheduledExecutorService updateScheduler = Executors.newSingleThreadScheduledExecutor(
			runnable -> {
				Thread thread = new Thread(runnable, "primebackup-update-check");
				thread.setDaemon(true);
				return thread;
			}
	);
	private long lastBackgroundUpdateCheckAt;

	private volatile long heartbeatAt;
	private volatile String worldDirectory;
	private volatile boolean autoSaveSuspended;
	private volatile boolean releaseSavePending;
	private volatile String activeJobId;
	private volatile String lastAttachedResult;
	private volatile String lastStartupError;
	private volatile String lastStopCode = "";
	private volatile Map<String, String> lastStopParams = Map.of();
	private volatile long lastStopMessageAt;
	private volatile boolean shuttingDown;
	private volatile String shutdownError;
	private final Object minecraftObservationLock = new Object();
	private long observedProcessStartedAt;
	private boolean observedMinecraftActive;

	ManagerService(ManagerConfig config, EventHub events) throws IOException {
		this(config, events, ManagerRestart::schedule);
	}

	ManagerService(ManagerConfig config, EventHub events, RestartScheduler restartScheduler) throws IOException {
		this.config = config;
		this.events = events;
		this.restartScheduler = restartScheduler;
		this.runtime = new RuntimeManager(config);
		this.users = ManagerUsers.load(
				config.path().resolveSibling("manager-users.json"),
				config
		);
		this.messages = ManagerMessages.load(
				config.path().resolveSibling("manager-messages.json")
		);
		this.localization = new LocalizationManager(config);
		this.updateChecker = new UpdateChecker();
		this.updateInstaller = new UpdateInstaller(config, runtime);
		this.bridge = new PythonBridgeClient(config);
		this.process = new ProcessSupervisor(
				config,
				runtime,
				this::handleProcessEvent,
				this::isMinecraftActive,
				this::isMinecraftStarting,
				this::requestBackgroundUpdateCheck
		);
	}

	void start() {
		updateScheduler.scheduleWithFixedDelay(
				this::runScheduledUpdateCheck,
				AUTO_UPDATE_INITIAL_DELAY_SECONDS,
				AUTO_UPDATE_INTERVAL_SECONDS,
				TimeUnit.SECONDS
		);
		Thread.ofPlatform().name("primebackup-service-startup").daemon(true).start(() -> {
			try {
				lastStartupError = null;
				if (updateInstaller.hasDeferredReplacement()) {
					updateInstaller.finishDeferredReplacement(20);
				}
				updateInstaller.markAppliedIfCurrent();
				startDeferredUpdateRecovery();
				if (config.controlMode() || config.controlChild()) {
					return;
				}
				runtime.prepare();
				publishStartupDiscoveryMessage();
				if (!config.usesManagedRuntime() || config.autoStartServer()) {
					process.start();
				}
			} catch (Exception e) {
				ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
				lastStartupError = problem.display();
				lastStopCode = problem.code();
				lastStopParams = problem.params();
				events.broadcast(
						"{\"type\":\"manager-error\",\"message\":" + Json.write(problem.message())
								+ ",\"code\":" + Json.write(problem.code())
								+ ",\"params\":" + Json.write(problem.params()) + "}"
				);
				List<Map<String, String>> details = new java.util.ArrayList<>();
				addDetail(details, "错误码", problem.code());
				addDetail(details, "错误详情", problem.message());
				addDetail(details, "工作区", "当前实例工作区");
				publishMessage(
						"server",
						"error",
						"隔离管理服务启动失败",
						problem.display(),
						"Manager 在准备运行时或启动服务时失败，管理后台仍可继续访问。请根据下方错误信息检查配置、运行时文件或端口占用。",
						details,
						null
				);
			}
		});
	}

	ManagerConfig config() {
		return config;
	}

	RuntimeManager runtime() {
		return runtime;
	}

	ManagerUsers users() {
		return users;
	}

	ManagerMessages messages() {
		return messages;
	}

	LocalizationManager localization() {
		return localization;
	}

	Map<String, Object> updateStatus() {
		Map<String, Object> output = new LinkedHashMap<>(updateChecker.status());
		Map<String, Object> pending = updateInstaller.pending();
		output.put("pendingUpdate", pending.isEmpty() ? null : pending);
		return output;
	}

	Map<String, Object> checkUpdate() {
		Map<String, Object> result = updateChecker.check();
		Map<String, Object> pending = updateInstaller.pending();
		if (!pending.isEmpty()) {
			result.put("pendingUpdate", pending);
		}
		return result;
	}

	Map<String, Object> downloadUpdate() {
		Map<String, Object> result = updateChecker.status();
		if (!Boolean.TRUE.equals(result.get("checked"))
				|| !Boolean.TRUE.equals(result.get("updateAvailable"))) {
			result = updateChecker.check();
		}
		if (!Boolean.TRUE.equals(result.get("updateAvailable"))) {
			result.put("error", "no_update");
			result.put("message", result.getOrDefault("message", "当前已是最新版本"));
			return result;
		}
		try {
			Map<String, Object> pending = updateInstaller.download(result);
			result.put("pendingUpdate", pending);
			result.put("download", Map.of(
					"success", true,
					"message", "更新包已下载并校验",
					"pendingUpdate", pending
			));
			publishUpdateDownloadedMessage(pending);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			result.put("error", "interrupted");
			result.put("message", "更新包下载被中断");
		} catch (Exception e) {
			result.put("error", "download_failed");
			result.put("message", "下载更新包失败：" + rootMessage(e));
		}
		return result;
	}

	Map<String, Object> applyUpdate() {
		Map<String, Object> pending = updateInstaller.pending();
		if (pending.isEmpty()) {
			return error("no_pending_update", "没有已下载的更新包，请先检查更新");
		}
		if (!config.usesManagedRuntime() && isMinecraftActive()) {
			return error("server_online", "旁挂模式请先手动停止 Minecraft 后再应用更新");
		}
		try {
			if (config.usesManagedRuntime()
					&& (process.state() != ProcessSupervisor.State.STOPPED || isMinecraftActive())) {
				boolean stopped = process.stopAllForUpdate(60);
				if (!stopped || isMinecraftActive()) {
					return error("stop_timeout", "Minecraft 或 MCDR 未能安全停止，更新未应用");
				}
			}
			Map<String, Object> staged = updateInstaller.stage(pending);
			String nextAgentPath = stringValue(staged.get("agentNextPath"));
			if (nextAgentPath.isBlank() || !Files.isRegularFile(Path.of(nextAgentPath))) {
				return error(
						"missing_update_agent",
						"更新已暂存，但缺少待切换的 Manager Agent，请重新下载更新"
				);
			}
			try {
				restartScheduler.schedule(config.path(), Path.of(nextAgentPath));
			} catch (Exception e) {
				return error(
						"restart_failed",
						"更新已暂存，但自动重启管理服务失败，请重新运行 PrimeBackup 启动脚本："
								+ rootMessage(e)
				);
			}
			publishUpdateStagedMessage(staged);
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("accepted", true);
			output.put("staged", true);
			output.put("restarting", true);
			output.put("restartRequired", true);
			output.put("pendingUpdate", staged);
			boolean deferred = Boolean.TRUE.equals(staged.get("deferredModReplacement"));
			output.put("deferredModReplacement", deferred);
			output.put(
					"message",
					deferred
							? "更新包已暂存；旧模组文件仍被占用，管理服务重启时将自动完成替换"
							: "更新已暂存，管理服务正在自动重启并加载新版本"
			);
			return output;
		} catch (IllegalStateException e) {
			return error("lifecycle_busy", rootMessage(e));
		} catch (Exception e) {
			return error("apply_failed", "应用更新失败：" + rootMessage(e));
		}
	}

	private void runScheduledUpdateCheck() {
		requestBackgroundUpdateCheck(true);
	}

	private void startDeferredUpdateRecovery() {
		if (!updateInstaller.hasDeferredReplacement()) {
			return;
		}
		Thread.ofPlatform()
				.name("primebackup-update-recovery")
				.daemon(true)
				.start(() -> {
					for (int attempt = 0; attempt < 60 && !shuttingDown; attempt++) {
						if (!updateInstaller.hasDeferredReplacement()) {
							updateInstaller.markAppliedIfCurrent();
							return;
						}
						try {
							updateInstaller.finishDeferredReplacement(3);
							if (!updateInstaller.hasDeferredReplacement()) {
								updateInstaller.markAppliedIfCurrent();
								return;
							}
							TimeUnit.SECONDS.sleep(4);
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
							return;
						} catch (RuntimeException ignored) {
						}
					}
				});
	}

	void requestBackgroundUpdateCheck() {
		requestBackgroundUpdateCheck(false);
	}

	private void requestBackgroundUpdateCheck(boolean force) {
		if (shuttingDown || !updateInstaller.pending().isEmpty()) {
			return;
		}
		long now = System.currentTimeMillis();
		synchronized (this) {
			if (!shouldRunBackgroundUpdateCheck(now, lastBackgroundUpdateCheckAt, force)) {
				return;
			}
			lastBackgroundUpdateCheckAt = now;
		}
		try {
			Map<String, Object> result = updateChecker.check();
			if (Boolean.TRUE.equals(result.get("updateAvailable"))) {
				events.broadcast("{\"type\":\"update-available\"}");
			}
		} catch (RuntimeException ignored) {
		}
	}

	static boolean shouldRunBackgroundUpdateCheck(long now, long lastCheckAt, boolean force) {
		return force || lastCheckAt == 0L || now - lastCheckAt >= AUTO_UPDATE_EVENT_THROTTLE_MILLIS;
	}

	Map<String, Object> shutdownManager() {
		synchronized (this) {
			if (shuttingDown) {
				Map<String, Object> output = new LinkedHashMap<>();
				output.put("accepted", true);
				output.put("message", "管理服务正在关闭");
				return output;
			}
			if (Boolean.TRUE.equals(process.status().get("lifecyclePending"))) {
				return error("lifecycle_busy", "另一个服务生命周期操作正在执行，请稍后再关闭管理服务");
			}
			shuttingDown = true;
			shutdownError = null;
		}
		Thread.ofPlatform()
				.name("primebackup-manager-shutdown-request")
				.daemon(true)
				.start(() -> {
					try {
						boolean alreadyClean = process.state() == ProcessSupervisor.State.STOPPED
								&& !(process.status().get("orphanProcesses") instanceof Number orphan
								&& orphan.intValue() > 0);
						boolean stopped = alreadyClean || process.stopAllForUpdate(60);
						if (!stopped) {
							failManagerShutdown(
									"Minecraft 或 MCDR 未能完全退出，管理服务保持运行。请查看控制台后重试关闭。"
							);
							return;
						}
					} catch (Exception e) {
						failManagerShutdown("关闭管理服务失败：" + rootMessage(e));
						return;
					}
					markOffline();
					ManagerMain.requestShutdown();
				});
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("accepted", true);
		output.put("message", config.usesManagedRuntime()
				? "正在安全停止 Minecraft 与 MCDR，并关闭管理服务"
				: "正在关闭管理服务");
		return output;
	}

	private void failManagerShutdown(String message) {
		shutdownError = message;
		lastStartupError = message;
		shuttingDown = false;
		publishMessage(
				"system",
				"error",
				"管理服务未能安全关闭",
				message,
				"为避免留下无人管理的 Minecraft 或 MCDR 进程，管理后台已保持运行。请检查进程状态后重试关闭。",
				List.of(Map.of("label", "错误", "value", message)),
				null
		);
	}

	private void publishUpdateDownloadedMessage(Map<String, Object> pending) {
		String version = stringValue(pending.get("version"));
		List<Map<String, String>> details = new java.util.ArrayList<>();
		addDetail(details, "版本", version);
		addDetail(details, "安装包", stringValue(pending.get("jarPath")));
		addDetail(details, "SHA-256", stringValue(pending.get("sha256")));
		addDetail(details, "发布页面", stringValue(pending.get("releaseUrl")));
		publishMessage(
				"system",
				"info",
				"更新包已下载 " + version,
				"新版本安装包已下载并校验，等待手动应用与重启",
				"更新包已保存到当前实例的 updates 目录。请在设置页或顶部更新提示中点击应用更新；Minecraft 与 MCDR 会先安全停止，随后管理服务自动重启并加载新版本。",
				details,
				"update-downloaded:" + version
		);
	}

	private void publishUpdateStagedMessage(Map<String, Object> staged) {
		String version = stringValue(staged.get("version"));
		List<Map<String, String>> details = new java.util.ArrayList<>();
		addDetail(details, "版本", version);
		addDetail(details, "新模组", stringValue(staged.get("modPath")));
		addDetail(details, "待切换 Agent", stringValue(staged.get("agentNextPath")));
		addDetail(details, "旧版本备份", stringValue(staged.get("backupDirectory")));
		publishMessage(
				"system",
				"info",
				"更新已暂存，等待重启 Manager",
				"v" + version + " 已替换到 mods 目录并准备好新的 Manager Agent",
			"Minecraft 与 MCDR 已停止。管理服务正在自动重启并替换 Manager Agent；浏览器恢复连接后会重新加载新版本页面。",
				details,
				"update-staged:" + version
		);
	}

	PythonBridgeClient bridge() {
		return bridge;
	}

	ProcessSupervisor process() {
		return process;
	}

	Map<String, Object> status() {
		MinecraftRuntimeState minecraftState = minecraftRuntimeState();
		boolean minecraftOnline = minecraftState == MinecraftRuntimeState.ONLINE;
		boolean minecraftStarting = minecraftState == MinecraftRuntimeState.STARTING;
		boolean minecraftActive = minecraftOnline
				|| minecraftStarting
				|| (minecraftState == MinecraftRuntimeState.UNKNOWN
				&& process.state() == ProcessSupervisor.State.RUNNING);
		boolean mcdrOnline = process.state() == ProcessSupervisor.State.RUNNING;
		if (minecraftOnline || minecraftStarting) {
			lastStartupError = null;
			lastStopCode = "";
			lastStopParams = Map.of();
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("version", ManagerMain.VERSION);
		output.put("managerInstanceId", ManagerMain.PROCESS_INSTANCE_ID);
		output.put("repositoryUrl", ManagerMain.GITHUB_URL);
		output.put("effectiveMode",
				config.attachedBootstrap()
						? "ATTACHED_BOOTSTRAP"
						: config.mode().name());
		output.put("attachedBootstrap", config.attachedBootstrap());
		output.put("config", config.json());
		output.put("runtime", runtime.status());
		output.put("process", process.status());
		output.put("bridgeOnline", bridge.healthy());
		output.put("mcdrOnline", mcdrOnline);
		output.put("minecraftOnline", minecraftOnline);
		output.put("minecraftStarting", minecraftStarting);
		output.put("minecraftActive", minecraftActive);
		output.put("serverOnline", minecraftOnline || minecraftStarting);
		output.put("heartbeatAgeMs", heartbeatAt == 0L ? null : System.currentTimeMillis() - heartbeatAt);
		output.put("worldDirectory", worldDirectory);
		output.put("attachedJobs", controlJobs.size());
		output.put("autoSaveSuspended", autoSaveSuspended);
		output.put("lastAttachedResult", lastAttachedResult);
		output.put("lastStartupError", lastStartupError);
		output.put("lastStopCode", lastStopCode);
		output.put("lastStopParams", lastStopParams);
		output.put("managerShuttingDown", shuttingDown);
		output.put("shutdownError", shutdownError);
		output.put("unreadMessages", messages.unreadCount());
		observeMinecraftRuntime(mcdrOnline, minecraftActive, minecraftStarting);
		return output;
	}

	Map<String, Object> globalSearch(String query, String scope, int limit) {
		Path serverDirectory = config.serverDirectory().toAbsolutePath().normalize();
		GlobalSearch.InstanceDescriptor descriptor = new GlobalSearch.InstanceDescriptor();
		descriptor.id = config.instanceId().isBlank() ? "server" : config.instanceId();
		descriptor.name = config.instanceName();
		descriptor.role = "survival";
		descriptor.description = "单实例模式 Minecraft 服务器";
		descriptor.primary = true;
		descriptor.serverDirectory = serverDirectory;
		descriptor.workspaceDirectory = config.workspaceDirectory().toAbsolutePath().normalize();
		descriptor.relativeServerDirectory = ".";
		descriptor.managerPort = config.port();
		descriptor.bridgePort = config.bridgePort();
		descriptor.minecraftOnline = isMinecraftOnline();
		descriptor.mcdrOnline = process.state() == ProcessSupervisor.State.RUNNING;
		descriptor.state = descriptor.minecraftOnline
				? "running"
				: isMinecraftStarting() ? "starting" : descriptor.mcdrOnline ? "idle" : "stopped";
		return GlobalSearch.search(serverDirectory, List.of(descriptor), query, scope, limit);
	}

	Map<String, Object> publishMessage(
			String category,
			String severity,
			String title,
			String summary,
			String body,
			List<Map<String, String>> details,
			String dedupeKey
	) {
		try {
			ManagerMessages.AddResult result = messages.add(
					category,
					severity,
					title,
					summary,
					body,
					details,
					dedupeKey
			);
			if (result.created()) {
				events.broadcast("{\"type\":\"message\",\"message\":" + Json.write(result.message()) + "}");
			}
			return result.message();
		} catch (IOException ignored) {
			return Map.of();
		}
	}

	private void publishStartupDiscoveryMessage() {
		Map<String, Object> discovery = runtime.startupDiscovery();
		if (discovery.isEmpty()) {
			return;
		}
		String scriptPath = discovery.get("scriptPath") == null
				? null
				: String.valueOf(discovery.get("scriptPath"));
		boolean used = Boolean.TRUE.equals(discovery.get("used"));
		String reason = stringValue(discovery.get("reason"));
		List<Object> command = listValue(discovery.get("command"));
		List<Object> warnings = listValue(discovery.get("warnings"));
		String title;
		String severity;
		String summary;
		String body;
		if (used) {
			title = "已采用原有启动脚本参数";
			severity = "info";
			summary = "首次初始化已从原脚本提取并应用 Minecraft 启动参数";
			body = "管理器在首次初始化时读取了服务器目录中的原启动脚本，只提取 Java 启动命令并写入 MCDR 的 start_command。原脚本没有被直接执行，后续启动也会沿用该配置。";
		} else if (scriptPath != null) {
			title = "检测到原启动脚本，但未替换启动命令";
			severity = "warning";
			summary = "检测到原启动脚本，当前启动命令保持不变";
			body = "管理器检测到原启动脚本，但为了不改写已有 MCDR 配置，或因为脚本无法可靠解析，当前没有替换启动命令。原有 config.yml 保持不变；你可以查看下方路径、警告和解析结果。";
		} else if (reason.contains("已有 MCDR 配置")) {
			title = "已保留现有 MCDR 启动配置";
			severity = "info";
			summary = "检测到已有 MCDR config.yml，未自动改写启动命令";
			body = "当前实例已经存在 MCDR config.yml。为保护原有配置，管理器没有覆盖 start_command，也没有执行服务器目录中的其他脚本。";
		} else {
			title = "未发现可识别的原启动脚本";
			severity = "info";
			summary = "当前使用管理器生成的默认 Java 启动参数";
			body = "管理器扫描服务器根目录后，没有发现可解析的 .bat、.cmd 或 .sh 启动脚本，因此使用默认 Java 启动参数。你仍然可以手动编辑 MCDR 的 config.yml 中的 start_command。";
		}

		List<Map<String, String>> details = new java.util.ArrayList<>();
		addDetail(details, "原启动脚本", scriptPath == null ? "未检测到" : scriptPath);
		addDetail(details, "来源链", stringValue(discovery.get("source")));
		addDetail(details, "是否采用", used ? "是" : "否");
		addDetail(details, "说明", reason);
		if (!command.isEmpty()) {
			addDetail(details, "启动命令", displayCommand(command));
		}
		addDetail(details, "Java", stringValue(discovery.get("java")));
		addDetail(details, "服务器 JAR", stringValue(discovery.get("jar")));
		Object memory = discovery.get("memory");
		if (memory instanceof Map<?, ?> memoryMap && !memoryMap.isEmpty()) {
			String xms = stringValue(memoryMap.get("xms"));
			String xmx = stringValue(memoryMap.get("xmx"));
			addDetail(details, "内存参数", (xms.isBlank() ? "-" : "-Xms" + xms)
					+ " / " + (xmx.isBlank() ? "-" : "-Xmx" + xmx));
		}
		if (!warnings.isEmpty()) {
			addDetail(details, "解析警告", String.join("；", warnings.stream().map(String::valueOf).toList()));
		}
		addDetail(details, "发现时间", stringValue(discovery.get("discoveredAt")));
		publishMessage(
				"startup",
				severity,
				title,
				summary,
				body,
				details,
				"startup-discovery:" + shortHash(Json.write(discovery))
		);
	}

	private void handleProcessEvent(String event) {
		events.broadcast(event);
		try {
			com.google.gson.JsonObject payload =
					com.google.gson.JsonParser.parseString(event).getAsJsonObject();
			if (!"server-state".equals(stringValue(
					payload.has("type") ? payload.get("type").getAsString() : null
			))) {
				return;
			}
			String state = payload.has("state") ? payload.get("state").getAsString() : "";
			boolean attached = !config.usesManagedRuntime();
			if (state.equals("RUNNING")) {
				lastStartupError = null;
				lastStopCode = "";
				lastStopParams = Map.of();
				publishMessage(
						"server",
						"info",
						attached ? "旁挂 Bridge 已启动" : "MCDR 已启动",
						attached
								? "隔离管理服务已启动旁挂模式 Bridge"
								: "隔离管理服务已启动 MCDR 进程",
						attached
								? "旁挂模式下的 PrimeBackup Bridge 已在独立隔离服务中运行，管理后台会继续监听服务状态。"
								: "MCDR 进程已由隔离管理服务启动。Minecraft 会按 MCDR 配置中的 start_command 启动，管理后台独立于游戏服务端运行。",
						List.of(
								Map.of("label", "运行模式", "value", config.mode().name()),
								Map.of("label", "MCDR 配置", "value", "workspace/mcdr/config.yml")
						),
						null
				);
				return;
			}
			if (!state.equals("STOPPED")) {
				return;
			}
			long startedAt = longValue(process.status().get("startedAt"));
			if (payload.has("error") && !payload.get("error").isJsonNull()) {
				ErrorCatalog.Problem problem = problemFromPayload(payload);
				lastStartupError = problem.display();
				lastStopCode = problem.code();
				lastStopParams = problem.params();
				List<Map<String, String>> details = new java.util.ArrayList<>();
				addDetail(details, "错误码", problem.code());
				addDetail(details, "错误详情", problem.message());
				addDetail(details, "运行模式", config.mode().name());
				publishMessage(
						"server",
						"error",
						"隔离服务启动失败",
						problem.display(),
						"隔离管理服务未能启动 MCDR/桥接服务。管理后台仍在运行，可继续查看日志、修改配置后重试。",
						details,
						null
				);
				return;
			}
			long now = System.currentTimeMillis();
			synchronized (this) {
				if (now - lastStopMessageAt < 2500) {
					return;
				}
				lastStopMessageAt = now;
			}
			Integer exitCode = payload.has("exitCode") && !payload.get("exitCode").isJsonNull()
					? payload.get("exitCode").getAsInt()
					: null;
			boolean expected = payload.has("expected")
					&& !payload.get("expected").isJsonNull()
					&& payload.get("expected").getAsBoolean();
			String stopReason = payload.has("stopReason") && !payload.get("stopReason").isJsonNull()
					? payload.get("stopReason").getAsString()
					: "";
			ServerStopDiagnostics.Diagnosis diagnosis = expected
					? ServerStopDiagnostics.expectedStop(attached, exitCode, stopReason)
					: ServerStopDiagnostics.unexpectedProcessStop(
							attached,
							config.serverDirectory(),
							runtime.minecraftServerPort(),
							process.logs(),
							exitCode,
							startedAt
					);
			if (expected) {
				lastStartupError = null;
				lastStopCode = "";
				lastStopParams = Map.of();
			} else {
				lastStartupError = diagnosis.display();
				lastStopCode = diagnosis.code();
				lastStopParams = diagnosis.params();
			}
			List<Map<String, String>> details = new java.util.ArrayList<>(diagnosis.details());
			addDetail(details, "运行模式", config.mode().name());
			publishMessage(
					"server",
					diagnosis.severity(),
					diagnosis.title(),
					expected ? diagnosis.message() : diagnosis.display(),
					diagnosis.body(),
					details,
					expected ? null : "server-stop:" + startedAt + ":" + diagnosis.code()
			);
		} catch (RuntimeException ignored) {
		}
	}

	private ErrorCatalog.Problem problemFromPayload(com.google.gson.JsonObject payload) {
		String message = String.valueOf(payload.get("error").getAsString());
		String code = payload.has("errorCode") && !payload.get("errorCode").isJsonNull()
				? payload.get("errorCode").getAsString()
				: "";
		if (code.isBlank()) {
			return ErrorCatalog.classify(new IllegalStateException(message));
		}
		java.util.LinkedHashMap<String, String> params = new java.util.LinkedHashMap<>();
		if (payload.has("errorParams")
				&& payload.get("errorParams").isJsonObject()) {
			for (Map.Entry<String, com.google.gson.JsonElement> entry
					: payload.getAsJsonObject("errorParams").entrySet()) {
				if (entry.getValue() != null && entry.getValue().isJsonPrimitive()) {
					params.put(entry.getKey(), entry.getValue().getAsString());
				}
			}
		}
		String localized = message == null || message.isBlank()
				? ErrorCatalog.message(code, params)
				: message;
		return new ErrorCatalog.Problem(code, localized, params, 409);
	}

	private void observeMinecraftRuntime(
			boolean mcdrOnline,
			boolean minecraftActive,
			boolean minecraftStarting
	) {
		long processStartedAt = process.startedAt();
		boolean diagnose = false;
		synchronized (minecraftObservationLock) {
			if (processStartedAt != observedProcessStartedAt) {
				observedProcessStartedAt = processStartedAt;
				observedMinecraftActive = false;
			}
			if (minecraftActive || minecraftStarting) {
				observedMinecraftActive = true;
				return;
			}
			if (!mcdrOnline) {
				observedMinecraftActive = false;
				return;
			}
			if (!observedMinecraftActive) {
				return;
			}
			observedMinecraftActive = false;
			if (process.consumeExpectedMinecraftStop()) {
				return;
			}
			diagnose = true;
		}
		if (!diagnose) {
			return;
		}
		long startedAt = processStartedAt;
		Thread.ofVirtual().name("primebackup-minecraft-stop-diagnosis").start(() -> {
			try {
				Thread.sleep(650L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
			if (process.state() != ProcessSupervisor.State.RUNNING) {
				return;
			}
			ServerStopDiagnostics.Diagnosis diagnosis =
					ServerStopDiagnostics.unexpectedMinecraftStop(
							config.serverDirectory(),
							runtime.minecraftServerPort(),
							process.logs(),
							startedAt
					);
			lastStartupError = diagnosis.display();
			lastStopCode = diagnosis.code();
			lastStopParams = diagnosis.params();
			List<Map<String, String>> details = new java.util.ArrayList<>(diagnosis.details());
			addDetail(details, "运行模式", config.mode().name());
			publishMessage(
					"server",
					diagnosis.severity(),
					diagnosis.title(),
					diagnosis.display(),
					diagnosis.body(),
					details,
					"server-stop:" + startedAt + ":" + diagnosis.code()
			);
		});
	}

	private static void addDetail(List<Map<String, String>> details, String label, String value) {
		if (value == null || value.isBlank()) {
			return;
		}
		details.add(Map.of("label", label, "value", value));
	}

	private static String displayCommand(List<?> command) {
		List<String> parts = new java.util.ArrayList<>();
		for (Object item : command) {
			String part = String.valueOf(item);
			if (part.contains(" ") || part.contains("\t")) {
				parts.add("\"" + part.replace("\"", "\\\"") + "\"");
			} else {
				parts.add(part);
			}
		}
		return String.join(" ", parts);
	}

	private static List<Object> listValue(Object value) {
		if (value instanceof List<?> list) {
			return new java.util.ArrayList<>(list);
		}
		return List.of();
	}

	private static String stringValue(Object value) {
		return value == null ? "" : String.valueOf(value);
	}

	private static String shortHash(String value) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest).substring(0, 16);
		} catch (Exception e) {
			return Integer.toUnsignedString(value.hashCode(), 16);
		}
	}

	synchronized Map<String, Object> heartbeat(Path world) throws IOException {
		heartbeatAt = System.currentTimeMillis();
		if (world != null) {
			worldDirectory = world.toAbsolutePath().normalize().toString();
		}
		return Map.of("accepted", true, "serverOnline", true);
	}

	synchronized void markOffline() {
		heartbeatAt = 0L;
		autoSaveSuspended = false;
		releaseSavePending = false;
		activeJobId = null;
	}

	synchronized Map<String, Object> requestBackup(String reason) throws Exception {
		if (config.usesManagedRuntime()) {
			return bridge.post("/api/v1/backups/create", Map.of("comment", reason)).asMap();
		}
		if (process.state() != ProcessSupervisor.State.RUNNING) {
			return error("bridge_offline", "The attached PrimeBackup bridge is not running");
		}
		if (isMinecraftOnline()) {
			if (!controlJobs.isEmpty() || activeJobId != null) {
				return error("backup_queued", "A backup job is already active");
			}
			ControlJob job = new ControlJob("job-" + UUID.randomUUID(), "backup", reason);
			controlJobs.add(job);
			return Map.of(
					"accepted", true,
					"mode", "quiesced",
					"jobId", job.id(),
					"message", "Waiting for the Fabric server to pause autosave and flush the world"
			);
		}
		return bridge.post("/api/v1/backups/create", Map.of("comment", reason)).asMap();
	}

	synchronized Map<String, Object> nextAttachedJob(Path world) throws IOException {
		heartbeat(world);
		if (activeJobId != null) {
			return Map.of();
		}
		if (releaseSavePending && autoSaveSuspended) {
			return Map.of(
					"id", "release-save-on",
					"action", "save-on",
					"message", "PrimeBackup snapshot finished; automatic saving can resume"
			);
		}
		ControlJob job = controlJobs.pollFirst();
		if (job == null) {
			return Map.of();
		}
		activeJobId = job.id();
		return Map.of(
				"id", job.id(),
				"action", "backup",
				"reason", job.reason(),
				"message", "Pause autosave, run save-all flush, then acknowledge this job"
		);
	}

	synchronized Map<String, Object> startAttachedBackup(String jobId, String reason) throws Exception {
		if (jobId == null || !jobId.equals(activeJobId)) {
			return error("invalid_job", "The control job is no longer active");
		}
		activeJobId = null;
		autoSaveSuspended = true;
		releaseSavePending = false;
		Map<String, Object> response = bridge.post(
				"/api/v1/backups/create",
				Map.of("comment", reason == null || reason.isBlank() ? "Fabric online backup" : reason)
		).asMap();
		if (!Boolean.TRUE.equals(response.get("accepted"))) {
			releaseSavePending = true;
		}
		Thread.ofPlatform().name("primebackup-attached-waiter").daemon(true).start(this::waitForAttachedBackup);
		return response;
	}

	synchronized Map<String, Object> acknowledgeAttached(String jobId) {
		if ("release-save-on".equals(jobId) && releaseSavePending) {
			releaseSavePending = false;
			autoSaveSuspended = false;
			lastAttachedResult = "Automatic saving resumed";
			return Map.of("acknowledged", true);
		}
		return error("invalid_job", "No matching attached control job is pending");
	}

	synchronized Map<String, Object> proxyBackupAction(String path, Map<String, Object> body) throws Exception {
		if (config.usesManagedRuntime()) {
			return bridge.post(path, body).asMap();
		}
		if ("/api/v1/backups/create".equals(path)) {
			return requestBackup(String.valueOf(body.getOrDefault("comment", "PrimeBackup UI")));
		}
		if (!isMinecraftOnline()) {
			return bridge.post(path, body).asMap();
		}
		return error(
				"server_online",
				"Stop the Minecraft server before restoring or deleting backups in attached mode"
		);
	}

	boolean isMinecraftOnline() {
		return minecraftRuntimeState() == MinecraftRuntimeState.ONLINE;
	}

	boolean isMinecraftStarting() {
		return minecraftRuntimeState() == MinecraftRuntimeState.STARTING;
	}

	boolean isMinecraftActive() {
		MinecraftRuntimeState state = minecraftRuntimeState();
		if (state == MinecraftRuntimeState.ONLINE || state == MinecraftRuntimeState.STARTING) {
			return true;
		}
		return state == MinecraftRuntimeState.UNKNOWN
				&& process.state() == ProcessSupervisor.State.RUNNING;
	}

	private MinecraftRuntimeState minecraftRuntimeState() {
		if (config.usesManagedRuntime()) {
			if (process.state() != ProcessSupervisor.State.RUNNING) {
				return MinecraftRuntimeState.STOPPED;
			}
			MinecraftRuntimeState state = bridgeMinecraftState();
			if (state != MinecraftRuntimeState.UNKNOWN) {
				return state;
			}
			if (System.currentTimeMillis() - heartbeatAt < HEARTBEAT_STALE_MILLIS) {
				return MinecraftRuntimeState.ONLINE;
			}
			return MinecraftRuntimeState.UNKNOWN;
		}
		return System.currentTimeMillis() - heartbeatAt < HEARTBEAT_STALE_MILLIS
				? MinecraftRuntimeState.ONLINE
				: MinecraftRuntimeState.STOPPED;
	}

	private MinecraftRuntimeState bridgeMinecraftState() {
		try {
			PythonBridgeClient.Response response = bridge.get("/api/v1/status");
			if (response.status() != 200) {
				return MinecraftRuntimeState.UNKNOWN;
			}
			Map<String, Object> payload = response.asMap();
			boolean online = booleanValue(payload.get("serverOnline"));
			if (!online) {
				return MinecraftRuntimeState.STOPPED;
			}
			boolean startup = payload.containsKey("serverStartup")
					? booleanValue(payload.get("serverStartup"))
					: true;
			return startup ? MinecraftRuntimeState.ONLINE : MinecraftRuntimeState.STARTING;
		} catch (Exception ignored) {
			return MinecraftRuntimeState.UNKNOWN;
		}
	}

	private static boolean booleanValue(Object value) {
		return Boolean.TRUE.equals(value) || "true".equalsIgnoreCase(String.valueOf(value));
	}

	private enum MinecraftRuntimeState {
		STOPPED,
		STARTING,
		ONLINE,
		UNKNOWN
	}

	private void waitForAttachedBackup() {
		try {
			Thread.sleep(1000);
			for (int i = 0; i < 86400; i++) {
				PythonBridgeClient.Response response = bridge.get("/api/v1/status");
				if (response.status() == 200 && response.body().contains("\"operation\": \"idle\"")) {
					synchronized (this) {
						releaseSavePending = true;
						lastAttachedResult = "Attached backup finished";
					}
					return;
				}
				if (response.status() == 200 && response.body().contains("\"operation\":\"idle\"")) {
					synchronized (this) {
						releaseSavePending = true;
						lastAttachedResult = "Attached backup finished";
					}
					return;
				}
				Thread.sleep(1000);
			}
		} catch (Exception e) {
			synchronized (this) {
				releaseSavePending = true;
				lastAttachedResult = "Backup waiter failed: " + rootMessage(e);
			}
		}
	}

	private static Map<String, Object> error(String code, String message) {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("error", code);
		output.put("message", message);
		return output;
	}

	private static String rootMessage(Throwable error) {
		Throwable current = error;
		while (current.getCause() != null) {
			current = current.getCause();
		}
		return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
	}

	private static long longValue(Object value) {
		if (value instanceof Number number) {
			return number.longValue();
		}
		try {
			return Long.parseLong(String.valueOf(value));
		} catch (NumberFormatException ignored) {
			return 0L;
		}
	}

	@Override
	public void close() {
		updateScheduler.shutdownNow();
		process.close();
	}

	@FunctionalInterface
	interface RestartScheduler {
		void schedule(Path configPath, Path nextAgent) throws IOException;
	}
}


/*
 * PrimeBackup Porting - Safely replaces the Manager Agent and restarts the management web service after an update.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

final class ManagerRestart {
	static final String HELPER_FLAG = "restart-helper";
	private static final String SELF_RESTART_FLAG = "self-restart";
	private static final Duration OLD_MANAGER_EXIT_TIMEOUT = Duration.ofSeconds(90);
	private static final Duration AGENT_REPLACE_TIMEOUT = Duration.ofSeconds(30);
	private static final long SHUTDOWN_DELAY_MILLIS = 1_200L;

	private ManagerRestart() {
	}

	static void schedule(Path configPath, Path nextAgent) throws IOException {
		Path normalizedConfig = configPath.toAbsolutePath().normalize();
		Path managerHome = normalizedConfig.getParent();
		if (managerHome == null) {
			throw new IOException("无法确定 Manager 配置目录");
		}
		Path next = nextAgent.toAbsolutePath().normalize();
		if (!Files.isRegularFile(next)) {
			throw new IOException("待切换的 Manager Agent 不存在，请重新下载更新");
		}
		Path target = managerHome.resolve("primebackup-agent.jar");
		Path logs = managerHome.resolve("logs");
		Files.createDirectories(logs);
		Path workingDirectory = Path.of(System.getProperty("user.dir", "."))
				.toAbsolutePath()
				.normalize();
		List<String> command = new ArrayList<>(helperCommand(
				javaExecutable(),
				next,
				target,
				normalizedConfig,
				ProcessHandle.current().pid()
		));
		command.add("--working-dir");
		command.add(workingDirectory.toString());
		ProcessBuilder helper = new ProcessBuilder(command);
		helper.directory(workingDirectory.toFile());
		helper.redirectErrorStream(true);
		helper.redirectOutput(ProcessBuilder.Redirect.appendTo(
				logs.resolve("update-restart.log").toFile()
		));
		helper.start();
		Thread.ofPlatform()
				.name("primebackup-update-shutdown")
				.daemon(true)
				.start(() -> {
					try {
						Thread.sleep(SHUTDOWN_DELAY_MILLIS);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
					ManagerMain.requestShutdown();
				});
	}

	static int runHelper(Map<String, String> options) {
		if ("true".equals(options.get(SELF_RESTART_FLAG))) {
			return runSelfHelper(options);
		}
		try {
			long waitPid = Long.parseLong(requiredOption(options, "wait-pid"));
			Path configPath = Path.of(requiredOption(options, "config")).toAbsolutePath().normalize();
			Path managerHome = configPath.getParent();
			if (managerHome == null) {
				throw new IOException("无法确定 Manager 配置目录");
			}
			Path nextAgent = Path.of(requiredOption(options, "next-agent")).toAbsolutePath().normalize();
			Path targetAgent = Path.of(requiredOption(options, "agent")).toAbsolutePath().normalize();
			Path workingDirectory = resolveWorkingDirectory(options, configPath, managerHome);
			System.out.println("[update-helper] Waiting for Manager PID " + waitPid + " to exit");
			if (!waitForExit(waitPid, OLD_MANAGER_EXIT_TIMEOUT)) {
				throw new IOException("等待旧 Manager 退出超时");
			}
			replaceAgent(nextAgent, targetAgent);
			completeDeferredModUpdate(configPath);
			Process manager = launchManager(
					workingDirectory,
					managerHome.resolve("logs"),
					targetAgent,
					configPath,
					false,
					managerHome.resolve("manager.pid")
			);
			System.out.println("[update-helper] Started updated Manager PID " + manager.pid());
			return 0;
		} catch (Exception e) {
			System.out.println("[update-helper] Restart failed: " + e);
			e.printStackTrace(System.out);
			return 1;
		}
	}

	static Path resolveWorkingDirectory(
			Map<String, String> options,
			Path configPath,
			Path managerHome
	) {
		String configured = options.get("working-dir");
		if (configured != null && !configured.isBlank()) {
			Path candidate = Path.of(configured).toAbsolutePath().normalize();
			if (Files.isDirectory(candidate)) return candidate;
		}
		try {
			ManagerConfig config = ManagerConfig.loadInspection(configPath);
			Path serverDirectory = config.serverDirectory().toAbsolutePath().normalize();
			if (Files.isDirectory(serverDirectory)) return serverDirectory;
		} catch (Exception ignored) {
		}
		return managerHome.toAbsolutePath().normalize();
	}

	private static void completeDeferredModUpdate(Path configPath) {
		try {
			ManagerConfig config = ManagerConfig.loadInspection(configPath);
			UpdateInstaller installer = new UpdateInstaller(config, new RuntimeManager(config));
			if (!installer.hasDeferredReplacement()) {
				return;
			}
			Map<String, Object> result = installer.finishDeferredReplacement(35);
			System.out.println("[update-helper] Deferred mod replacement completed: "
					+ result.getOrDefault("modReplaced", false));
		} catch (Exception e) {
			System.out.println("[update-helper] Deferred mod replacement will retry after startup: " + e);
		}
	}

	static void scheduleSelfRestart(
			Path configPath,
			Path agentJar,
			Path workingDirectory,
			Path logDirectory,
			Path pidFile,
			boolean controlMode
	) throws IOException {
		Path normalizedConfig = configPath.toAbsolutePath().normalize();
		Path normalizedAgent = agentJar.toAbsolutePath().normalize();
		Path normalizedWorkingDirectory = workingDirectory.toAbsolutePath().normalize();
		Path normalizedLogDirectory = logDirectory.toAbsolutePath().normalize();
		if (!Files.isRegularFile(normalizedAgent)) {
			throw new IOException("未找到当前 Manager Agent，无法重启控制中心");
		}
		Files.createDirectories(normalizedLogDirectory);
		List<String> command = new ArrayList<>(helperCommand(
				javaExecutable(),
				normalizedAgent,
				normalizedAgent,
				normalizedConfig,
				ProcessHandle.current().pid()
		));
		command.add("--" + SELF_RESTART_FLAG);
		command.add("--working-dir");
		command.add(normalizedWorkingDirectory.toString());
		command.add("--log-dir");
		command.add(normalizedLogDirectory.toString());
		if (pidFile != null) {
			command.add("--pid-file");
			command.add(pidFile.toAbsolutePath().normalize().toString());
		}
		if (controlMode) {
			command.add("--control");
		}
		ProcessBuilder helper = new ProcessBuilder(command);
		helper.directory(normalizedWorkingDirectory.toFile());
		helper.redirectErrorStream(true);
		helper.redirectOutput(ProcessBuilder.Redirect.appendTo(
				normalizedLogDirectory.resolve("control-restart.log").toFile()
		));
		helper.start();
	}

	private static int runSelfHelper(Map<String, String> options) {
		try {
			long waitPid = Long.parseLong(requiredOption(options, "wait-pid"));
			Path configPath = Path.of(requiredOption(options, "config")).toAbsolutePath().normalize();
			Path agentJar = Path.of(requiredOption(options, "agent")).toAbsolutePath().normalize();
			Path workingDirectory = Path.of(requiredOption(options, "working-dir"))
					.toAbsolutePath()
					.normalize();
			Path logDirectory = Path.of(requiredOption(options, "log-dir"))
					.toAbsolutePath()
					.normalize();
			Path pidFile = options.get("pid-file") == null || options.get("pid-file").isBlank()
					? null
					: Path.of(options.get("pid-file")).toAbsolutePath().normalize();
			boolean controlMode = "true".equals(options.get("control"));
			System.out.println("[self-restart-helper] Waiting for Manager PID " + waitPid + " to exit");
			if (!waitForExit(waitPid, OLD_MANAGER_EXIT_TIMEOUT)) {
				throw new IOException("等待旧控制中心退出超时");
			}
			Process manager = launchManager(
					workingDirectory,
					logDirectory,
					agentJar,
					configPath,
					controlMode,
					pidFile
			);
			System.out.println("[self-restart-helper] Started Manager PID " + manager.pid());
			return 0;
		} catch (Exception e) {
			System.out.println("[self-restart-helper] Restart failed: " + e);
			e.printStackTrace(System.out);
			return 1;
		}
	}

	static List<String> helperCommand(
			Path javaExecutable,
			Path nextAgent,
			Path targetAgent,
			Path configPath,
			long waitPid
	) {
		List<String> command = new ArrayList<>();
		command.add(javaExecutable.toString());
		command.add("-Xms32M");
		command.add("-Xmx96M");
		command.add("-cp");
		command.add(nextAgent.toString());
		command.add(ManagerMain.class.getName());
		command.add("--" + HELPER_FLAG);
		command.add("--config");
		command.add(configPath.toString());
		command.add("--next-agent");
		command.add(nextAgent.toString());
		command.add("--agent");
		command.add(targetAgent.toString());
		command.add("--wait-pid");
		command.add(Long.toString(waitPid));
		return command;
	}

	static List<String> managerCommand(Path javaExecutable, Path targetAgent, Path configPath) {
		return List.of(
				javaExecutable.toString(),
				"-Xms64M",
				"-Xmx384M",
				"-jar",
				targetAgent.toString(),
				"--config",
				configPath.toString()
		);
	}

	static List<String> managerCommand(
			Path javaExecutable,
			Path targetAgent,
			Path configPath,
			boolean controlMode
	) {
		List<String> command = new ArrayList<>(managerCommand(javaExecutable, targetAgent, configPath));
		if (controlMode) {
			command.add("--control");
		}
		return List.copyOf(command);
	}

	static boolean waitForExit(long pid, Duration timeout) throws InterruptedException {
		if (pid <= 0) {
			return true;
		}
		Optional<ProcessHandle> handle = ProcessHandle.of(pid);
		if (handle.isEmpty() || !handle.get().isAlive()) {
			return true;
		}
		long deadline = System.nanoTime() + timeout.toNanos();
		while (System.nanoTime() < deadline) {
			if (!handle.get().isAlive()) {
				return true;
			}
			Thread.sleep(200);
		}
		return !handle.get().isAlive();
	}

	static void replaceAgent(Path nextAgent, Path targetAgent) throws IOException {
		Path temporary = targetAgent.resolveSibling(targetAgent.getFileName() + ".update.tmp");
		Files.createDirectories(targetAgent.getParent());
		Files.copy(nextAgent, temporary, StandardCopyOption.REPLACE_EXISTING);
		IOException lastError = null;
		long deadline = System.nanoTime() + AGENT_REPLACE_TIMEOUT.toNanos();
		while (System.nanoTime() < deadline) {
			try {
				try {
					Files.move(
							temporary,
							targetAgent,
							StandardCopyOption.REPLACE_EXISTING,
							StandardCopyOption.ATOMIC_MOVE
					);
				} catch (AtomicMoveNotSupportedException e) {
					Files.move(temporary, targetAgent, StandardCopyOption.REPLACE_EXISTING);
				}
				try {
					Files.deleteIfExists(nextAgent);
				} catch (IOException ignored) {
					// Windows keeps the helper's classpath JAR open until this process exits.
					// The new Manager removes it after startup.
				}
				return;
			} catch (IOException e) {
				lastError = e;
				try {
					Thread.sleep(200);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new IOException("等待旧 Manager 文件释放时被中断", interrupted);
				}
			}
		}
		Files.deleteIfExists(temporary);
		throw new IOException(
				"无法替换 Manager Agent" + (lastError == null ? "" : "：" + lastError.getMessage()),
				lastError
		);
	}

	private static Process launchManager(Path managerHome, Path targetAgent, Path configPath)
			throws IOException, InterruptedException {
		return launchManager(
				managerHome,
				managerHome.resolve("logs"),
				targetAgent,
				configPath,
				false,
				managerHome.resolve("manager.pid")
		);
	}

	private static Process launchManager(
			Path workingDirectory,
			Path logs,
			Path targetAgent,
			Path configPath,
			boolean controlMode,
			Path pidFile
	) throws IOException, InterruptedException {
		Files.createDirectories(logs);
		ProcessBuilder builder = new ProcessBuilder(
				managerCommand(javaExecutable(), targetAgent, configPath, controlMode)
		);
		builder.directory(workingDirectory.toFile());
		builder.redirectOutput(logs.resolve(controlMode ? "control.out.log" : "manager.out.log").toFile());
		builder.redirectError(logs.resolve(controlMode ? "control.err.log" : "manager.err.log").toFile());
		Process process = builder.start();
		if (pidFile != null) {
			Files.createDirectories(pidFile.getParent());
			Files.writeString(
					pidFile,
					Long.toString(process.pid()) + "\n",
					StandardCharsets.US_ASCII
			);
		}
		if (process.waitFor(1_500, TimeUnit.MILLISECONDS)) {
			throw new IOException(
					"新 Manager 启动后立即退出，退出码 " + process.exitValue()
							+ "，请查看 logs/manager.err.log"
			);
		}
		return process;
	}

	private static Path javaExecutable() {
		Path bin = Path.of(System.getProperty("java.home"), "bin");
		if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
			Path javaw = bin.resolve("javaw.exe");
			if (Files.isRegularFile(javaw)) {
				return javaw;
			}
			return bin.resolve("java.exe");
		}
		return bin.resolve("java");
	}

	private static String requiredOption(Map<String, String> options, String key) throws IOException {
		String value = options.get(key);
		if (value == null || value.isBlank()) {
			throw new IOException("缺少重启参数：" + key);
		}
		return value;
	}
}

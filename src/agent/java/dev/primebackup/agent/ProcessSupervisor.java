/*
 * PrimeBackup Porting - Supervises MCDR and Minecraft processes, console streams, descendant cleanup, and lifecycle timeouts.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class ProcessSupervisor implements AutoCloseable {
	static final String LOG_SOURCE_MCDR = "mcdr";
	static final String LOG_SOURCE_MINECRAFT = "minecraft";
	private static final int MAX_LOGS_PER_SOURCE = 2000;

	enum State {
		STOPPED,
		STARTING,
		RUNNING,
		STOPPING
	}

	private final ManagerConfig config;
	private final RuntimeManager runtime;
	private final Deque<LogEntry> allLogs = new ArrayDeque<>();
	private final Deque<LogEntry> mcdrLogs = new ArrayDeque<>();
	private final Deque<LogEntry> minecraftLogs = new ArrayDeque<>();
	private final Set<ProcessHandle> trackedDescendants = ConcurrentHashMap.newKeySet();
	private final Consumer<String> eventSink;
	private final BooleanSupplier minecraftActiveProbe;
	private final BooleanSupplier minecraftStartingProbe;
	private final Runnable lifecycleRestartListener;
	private final ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor(
			Thread.ofPlatform().name("primebackup-lifecycle").daemon(true).factory()
	);
	private final AtomicBoolean operationPending = new AtomicBoolean();
	private volatile String pendingOperation;
	private volatile Process process;
	private volatile BufferedWriter stdin;
	private volatile State state = State.STOPPED;
	private volatile long startedAt;
	private volatile int lastExitCode = Integer.MIN_VALUE;
	private volatile String lastError;
	private volatile String lastProcessLogSource = LOG_SOURCE_MCDR;
	private final AtomicLong expectedExitUntil = new AtomicLong(0L);
	private final AtomicLong expectedMinecraftStopUntil = new AtomicLong(0L);
	private volatile String expectedExitReason = "";
	private volatile String expectedMinecraftStopReason = "";

	ProcessSupervisor(
			ManagerConfig config,
			RuntimeManager runtime,
			Consumer<String> eventSink,
			BooleanSupplier minecraftActiveProbe,
			BooleanSupplier minecraftStartingProbe,
			Runnable lifecycleRestartListener
	) {
		this.config = config;
		this.runtime = runtime;
		this.eventSink = eventSink;
		this.minecraftActiveProbe = minecraftActiveProbe;
		this.minecraftStartingProbe = minecraftStartingProbe;
		this.lifecycleRestartListener = lifecycleRestartListener;
	}

	State state() {
		updateState();
		return state;
	}

	long startedAt() {
		return startedAt;
	}

	void expectMinecraftStop(String reason, long windowMillis) {
		expectedMinecraftStopReason = reason == null ? "" : reason;
		expectedMinecraftStopUntil.set(
				System.currentTimeMillis() + Math.max(1_000L, windowMillis)
		);
	}

	boolean consumeExpectedMinecraftStop() {
		long until = expectedMinecraftStopUntil.getAndSet(0L);
		expectedMinecraftStopReason = "";
		return until > 0L && System.currentTimeMillis() <= until;
	}

	void expectExit(String reason, long windowMillis) {
		expectedExitReason = reason == null ? "" : reason;
		expectedExitUntil.set(
				System.currentTimeMillis() + Math.max(1_000L, windowMillis)
		);
	}

	private String consumeExpectedExitReason() {
		long until = expectedExitUntil.getAndSet(0L);
		String reason = expectedExitReason;
		expectedExitReason = "";
		if (until <= 0L || System.currentTimeMillis() > until) {
			return "";
		}
		return reason == null || reason.isBlank() ? "requested_stop" : reason;
	}

	private void clearExpectedStops() {
		expectedExitUntil.set(0L);
		expectedMinecraftStopUntil.set(0L);
		expectedExitReason = "";
		expectedMinecraftStopReason = "";
	}

	Map<String, Object> status() {
		State current = state();
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("state", current.name());
		output.put("running", current == State.RUNNING);
		output.put("mode", config.mode().name());
		output.put("startedAt", startedAt);
		output.put("lastExitCode", lastExitCode == Integer.MIN_VALUE ? null : lastExitCode);
		output.put("lastError", lastError);
		output.put("lifecyclePending", operationPending.get());
		output.put("pendingOperation", pendingOperation);
		pruneTrackedDescendants();
		output.put("orphanProcesses", trackedDescendants.size());
		return output;
	}

	List<String> logs() {
		synchronized (allLogs) {
			List<String> result = new ArrayList<>();
			for (LogEntry entry : allLogs) {
				result.add(entry.line);
			}
			return result;
		}
	}

	Map<String, Object> logsPayload(String requestedSource) {
		String source = normalizeLogSource(requestedSource);
		Deque<LogEntry> selected = switch (source) {
			case LOG_SOURCE_MCDR -> mcdrLogs;
			case LOG_SOURCE_MINECRAFT -> minecraftLogs;
			default -> allLogs;
		};
		List<String> lines = new ArrayList<>();
		synchronized (selected) {
			for (LogEntry entry : selected) {
				lines.add(entry.line);
			}
		}
		Map<String, Object> counts = new LinkedHashMap<>();
		synchronized (mcdrLogs) {
			counts.put(LOG_SOURCE_MCDR, mcdrLogs.size());
		}
		synchronized (minecraftLogs) {
			counts.put(LOG_SOURCE_MINECRAFT, minecraftLogs.size());
		}
		synchronized (allLogs) {
			counts.put("all", allLogs.size());
		}
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("source", source);
		output.put("lines", lines);
		output.put("counts", counts);
		return output;
	}

	static String classifyLogLine(String line) {
		if (line == null) {
			return null;
		}
		String value = line.stripLeading();
		if (value.startsWith("[Server]")) {
			return LOG_SOURCE_MINECRAFT;
		}
		if (value.startsWith("[MCDR]") || value.startsWith("[manager]")) {
			return LOG_SOURCE_MCDR;
		}
		return null;
	}

	private static String normalizeLogSource(String source) {
		String value = source == null ? "" : source.trim().toLowerCase(java.util.Locale.ROOT);
		if (value.equals("server") || value.equals(LOG_SOURCE_MINECRAFT)) {
			return LOG_SOURCE_MINECRAFT;
		}
		if (value.equals(LOG_SOURCE_MCDR)) {
			return LOG_SOURCE_MCDR;
		}
		return "all";
	}

	void start() {
		if (!beginOperation("start")) return;
		try {
			config.refreshEulaFromFile();
		} catch (IOException e) {
			finishOperation();
			throw ErrorCatalog.eulaReadFailed(e);
		}
		if (!config.eulaAccepted()) {
			finishOperation();
			throw ErrorCatalog.eulaNotAccepted();
		}
		lifecycleExecutor.submit(() -> {
			try {
				startNow();
				notifyLifecycleRestart();
			} finally {
				finishOperation();
			}
		});
	}

	void stop() {
		if (!beginOperation("stop")) return;
		lifecycleExecutor.submit(() -> {
			try {
				stopNow(60);
			} finally {
				finishOperation();
			}
		});
	}

	void stopAll() {
		if (!beginOperation("stop_all")) return;
		lifecycleExecutor.submit(() -> {
			try {
				stopAllNow(60);
			} finally {
				finishOperation();
			}
		});
	}

	boolean stopAllForUpdate(int timeoutSeconds) {
		synchronized (this) {
			if (operationPending.get()) {
				throw ErrorCatalog.lifecycleBusy(pendingOperation);
			}
			pendingOperation = "apply_update";
			operationPending.set(true);
		}
		try {
			return stopAllNow(timeoutSeconds);
		} finally {
			finishOperation();
		}
	}

	void restart() {
		if (!beginOperation("restart")) return;
		lifecycleExecutor.submit(() -> {
			try {
				if (config.usesManagedRuntime() && process != null && process.isAlive()) {
					stopNow(60);
					if (minecraftActiveProbe != null && minecraftActiveProbe.getAsBoolean()) {
						log("[manager] Minecraft did not stop; restart aborted without forcing a second process");
						return;
					}
					startNow();
					notifyLifecycleRestart();
					log("[manager] restarted Minecraft while MCDR remains online");
				} else {
					stopNow(30);
					startNow();
					notifyLifecycleRestart();
				}
			} catch (Exception e) {
				lastError = ErrorCatalog.display(e);
				log("[manager] restart failed: " + lastError);
			} finally {
				finishOperation();
			}
		});
	}

	void restartAll() {
		if (!beginOperation("restart_all")) return;
		lifecycleExecutor.submit(() -> {
			try {
				stopAllNow(60);
				if (!Thread.currentThread().isInterrupted()) {
					startNow();
					notifyLifecycleRestart();
				}
			} catch (Exception e) {
				lastError = ErrorCatalog.display(e);
				log("[manager] full restart failed: " + lastError);
			} finally {
				finishOperation();
			}
		});
	}

	private synchronized boolean beginOperation(String operation) {
		if (operationPending.get()) {
			if (operation.equals(pendingOperation)) {
				return false;
			}
			throw ErrorCatalog.lifecycleBusy(pendingOperation);
		}
		pendingOperation = operation;
		operationPending.set(true);
		return true;
	}

	private void notifyLifecycleRestart() {
		if (lifecycleRestartListener == null) {
			return;
		}
		try {
			lifecycleRestartListener.run();
		} catch (RuntimeException ignored) {
		}
	}

	private synchronized void finishOperation() {
		pendingOperation = null;
		operationPending.set(false);
	}

	void command(String command) throws IOException {
		if (state() != State.RUNNING) {
			throw ErrorCatalog.processNotRunning();
		}
		markExpectedStopFromCommand(command);
		writeProcessCommand(command);
	}

	private void markExpectedStopFromCommand(String command) {
		if (command == null) {
			return;
		}
		String normalized = command.trim().toLowerCase(java.util.Locale.ROOT);
		if (normalized.equals("stop")
				|| normalized.equals("/stop")
				|| normalized.startsWith("!!mcdr server stop")
				|| normalized.equals("!!mcdr stop")
				|| normalized.startsWith("!!mcdr stop ")) {
			expectMinecraftStop("console_stop", 90_000L);
			expectExit("console_stop", 90_000L);
		}
	}

	private void writeProcessCommand(String command) throws IOException {
		Process current = process;
		BufferedWriter writer = stdin;
		if (current == null || !current.isAlive() || writer == null) {
			throw ErrorCatalog.processNotRunning();
		}
		writer.write(command);
		writer.newLine();
		writer.flush();
		log("[manager] > " + command);
	}

	private void startNow() {
		try {
			clearExpectedStops();
			lastError = null;
			log("[manager] preparing runtime and upstream sources");
			runtime.prepare();
			if (config.usesManagedRuntime() && process != null && process.isAlive()) {
				command("!!MCDR server start");
				state = State.RUNNING;
				log("[manager] requested MCDR-managed server start");
				return;
			}
			runtime.assertBridgePortAvailable();
			if (config.usesManagedRuntime()) {
				runtime.assertMinecraftPortAvailable();
			}
			state = State.STARTING;
			if (config.usesManagedRuntime() && config.serverJar() == null) {
				throw ErrorCatalog.serverJarMissing();
			}
			List<String> command = config.usesManagedRuntime() ? managedCommand() : attachedBridgeCommand();
			ProcessBuilder builder = new ProcessBuilder(command);
			builder.directory(runtime.mcdrDirectory().toFile());
			builder.environment().putAll(runtime.pythonEnvironment());
			builder.redirectErrorStream(true);
			process = builder.start();
			stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
			startedAt = System.currentTimeMillis();
			lastProcessLogSource = LOG_SOURCE_MCDR;
			state = State.RUNNING;
			log("[manager] started " + command.get(0) + " mode=" + config.mode());
			Thread.ofPlatform().name("primebackup-process-output").daemon(true).start(this::readOutput);
			Thread.ofPlatform().name("primebackup-process-monitor").daemon(true).start(this::monitor);
			eventSink.accept("{\"type\":\"server-state\",\"state\":\"RUNNING\"}");
		} catch (Exception e) {
			state = State.STOPPED;
			ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
			lastError = problem.display();
			log("[manager] start failed: " + lastError);
			eventSink.accept(
					"{\"type\":\"server-state\",\"state\":\"STOPPED\""
							+ ",\"error\":" + Json.write(problem.message())
							+ ",\"errorCode\":" + Json.write(problem.code())
							+ ",\"errorParams\":" + Json.write(problem.params())
							+ "}"
			);
		}
	}

	private void stopNow(int timeoutSeconds) {
		Process current = process;
		if (current == null || !current.isAlive()) {
			state = State.STOPPED;
			return;
		}
		if (config.usesManagedRuntime()) {
			boolean wasMinecraftActive = false;
			if (minecraftActiveProbe != null) {
				try {
					wasMinecraftActive = minecraftActiveProbe.getAsBoolean();
				} catch (RuntimeException ignored) {
				}
			}
			if (wasMinecraftActive) {
				expectMinecraftStop("user_stop", 90_000L);
				expectExit("user_stop", 90_000L);
			}
			try {
				writeProcessCommand("!!MCDR server stop");
				log("[manager] requested MCDR-managed server stop; MCDR remains online");
			} catch (IOException e) {
				lastError = rootMessage(e);
				log("[manager] failed to request server stop: " + lastError);
				return;
			}
			if (minecraftActiveProbe != null) {
				long deadlineNanos = System.nanoTime()
						+ java.util.concurrent.TimeUnit.SECONDS.toNanos(timeoutSeconds);
				long nextRetryNanos = System.nanoTime()
						+ java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
				while (current.isAlive() && System.nanoTime() < deadlineNanos) {
					boolean active;
					boolean starting;
					try {
						active = minecraftActiveProbe.getAsBoolean();
						starting = minecraftStartingProbe != null
								&& minecraftStartingProbe.getAsBoolean();
					} catch (RuntimeException e) {
						log("[manager] Minecraft state probe failed: " + rootMessage(e));
						return;
					}
					if (!active) {
						break;
					}
					try {
						Thread.sleep(500);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						return;
					}
					if (!starting && System.nanoTime() >= nextRetryNanos) {
						try {
							writeProcessCommand("!!MCDR server stop");
							log("[manager] re-sent Minecraft stop while the server is active");
						} catch (IOException e) {
							log("[manager] failed to re-send Minecraft stop: " + rootMessage(e));
							return;
						}
						nextRetryNanos = System.nanoTime()
								+ java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
					}
				}
			}
			if (current.isAlive()) {
				expectedExitUntil.set(0L);
				expectedExitReason = "";
			}
			return;
		}
		state = State.STOPPING;
		eventSink.accept("{\"type\":\"server-state\",\"state\":\"STOPPING\"}");
		expectExit("user_stop", 90_000L);
		try {
			log("[manager] stopping standalone bridge process");
			current.destroy();
			if (!current.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
				current.descendants().forEach(ProcessHandle::destroyForcibly);
				current.destroyForcibly();
			}
		} catch (Exception e) {
			lastError = rootMessage(e);
			current.destroyForcibly();
		} finally {
			lastExitCode = current.isAlive() ? Integer.MIN_VALUE : current.exitValue();
			process = null;
			stdin = null;
			state = State.STOPPED;
			eventSink.accept(
					"{\"type\":\"server-state\",\"state\":\"STOPPED\""
							+ ",\"exitCode\":" + lastExitCode
							+ ",\"expected\":true,\"stopReason\":\"user_stop\"}"
			);
		}
	}

	private boolean stopAllNow(int timeoutSeconds) {
		Process current = process;
		if (current == null || !current.isAlive()) {
			process = null;
			stdin = null;
			state = State.STOPPED;
			return terminateTrackedDescendants(5);
		}
		captureDescendants(current);
		if (config.usesManagedRuntime()) {
			expectMinecraftStop("user_stop_all", 90_000L);
			expectExit("user_stop_all", 90_000L);
			try {
				writeProcessCommand("!!MCDR server stop_exit");
				log("[manager] requested Minecraft stop and MCDR exit");
			} catch (IOException e) {
				log("[manager] failed to request MCDR stop_exit: " + rootMessage(e));
				try {
					writeProcessCommand("!!MCDR server exit");
				} catch (IOException ignored) {
				}
			}
		}
		state = State.STOPPING;
		eventSink.accept("{\"type\":\"server-state\",\"state\":\"STOPPING\"}");
		if (!config.usesManagedRuntime()) {
			expectExit("user_stop_all", 90_000L);
		}
		try {
			if (!config.usesManagedRuntime()) {
				log("[manager] stopping standalone bridge process");
				current.destroy();
				if (!current.waitFor(5, TimeUnit.SECONDS)) {
					terminateTrackedDescendants(5);
					current.destroyForcibly();
					current.waitFor(5, TimeUnit.SECONDS);
				}
			} else {
				long deadlineNanos = System.nanoTime()
						+ TimeUnit.SECONDS.toNanos(timeoutSeconds);
				long nextRetryNanos = System.nanoTime()
						+ TimeUnit.SECONDS.toNanos(3);
				while (current.isAlive() && System.nanoTime() < deadlineNanos) {
					try {
						if (current.waitFor(
								500L,
								TimeUnit.MILLISECONDS
						)) {
							break;
						}
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						break;
					}
					captureDescendants(current);
					boolean starting = false;
					if (minecraftStartingProbe != null) {
						try {
							starting = minecraftStartingProbe.getAsBoolean();
						} catch (RuntimeException ignored) {
						}
					}
					if (!starting && System.nanoTime() >= nextRetryNanos) {
						try {
							writeProcessCommand("!!MCDR server stop_exit");
							log("[manager] re-sent stop_exit while MCDR is stopping");
						} catch (IOException e) {
							break;
						}
						nextRetryNanos = System.nanoTime()
								+ TimeUnit.SECONDS.toNanos(3);
					}
				}
				if (current.isAlive()) {
					long remainingNanos = Math.max(0L, deadlineNanos - System.nanoTime());
					current.waitFor(remainingNanos, TimeUnit.NANOSECONDS);
				}
				if (current.isAlive()) {
					log("[manager] full stop timed out; terminating MCDR process tree");
					terminateTrackedDescendants(8);
					current.destroy();
					if (!current.waitFor(10, TimeUnit.SECONDS)) {
						terminateTrackedDescendants(5);
						current.destroyForcibly();
						current.waitFor(5, TimeUnit.SECONDS);
					}
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			current.destroy();
		} catch (Exception e) {
			lastError = rootMessage(e);
			log("[manager] full stop failed: " + lastError);
		} finally {
			pruneTrackedDescendants();
			boolean processAlive = current.isAlive();
			lastExitCode = processAlive ? Integer.MIN_VALUE : current.exitValue();
			if (processAlive) {
				process = current;
				state = State.RUNNING;
			} else {
				process = null;
				stdin = null;
				state = State.STOPPED;
				eventSink.accept(
						"{\"type\":\"server-state\",\"state\":\"STOPPED\""
								+ ",\"exitCode\":" + lastExitCode
								+ ",\"expected\":true,\"stopReason\":\"user_stop_all\"}"
				);
			}
		}
		pruneTrackedDescendants();
		if (current.isAlive() || !trackedDescendants.isEmpty()) {
			lastError = "Minecraft 或 MCDR 未能完全退出";
			log("[manager] full stop incomplete; remaining child processes: "
					+ trackedDescendants.size());
			return false;
		}
		return true;
	}

	private List<String> managedCommand() throws IOException {
		List<String> command = new ArrayList<>(runtime.pythonCommand());
		command.add("-m");
		command.add("mcdreforged");
		command.add("start");
		command.add("--auto-init");
		return command;
	}

	private List<String> attachedBridgeCommand() throws IOException {
		Path bridge = runtime.workspace().resolve("vendor").resolve("bridge").resolve("primebackup_bridge.py");
		if (!Files.isRegularFile(bridge)) {
			throw ErrorCatalog.bridgeScriptMissing();
		}
		List<String> command = new ArrayList<>(runtime.pythonCommand());
		command.add(bridge.toString());
		command.add("--config");
		command.add(runtime.bridgeConfigPath().toString());
		command.add("--source-root");
		command.add(config.serverDirectory().toString());
		command.add("--data-root");
		command.add(config.serverDirectory().resolve("pb_files").toString());
		command.add("--host");
		command.add("127.0.0.1");
		command.add("--port");
		command.add(Integer.toString(config.bridgePort()));
		command.add("--token");
		command.add(config.bridgeToken());
		return command;
	}

	private void readOutput() {
		Process current = process;
		if (current == null) {
			return;
		}
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				logProcessLine(line);
			}
		} catch (IOException e) {
			if (state == State.RUNNING) {
				log("[manager] output reader stopped: " + e.getMessage());
			}
		}
	}

	private void monitor() {
		Process current = process;
		if (current == null) {
			return;
		}
		try {
			while (current.isAlive()) {
				captureDescendants(current);
				if (current.waitFor(1, TimeUnit.SECONDS)) {
					break;
				}
			}
			int code = current.isAlive() ? 1 : current.exitValue();
			terminateTrackedDescendants(15);
			String expectedReason = consumeExpectedExitReason();
			expectedMinecraftStopUntil.set(0L);
			expectedMinecraftStopReason = "";
			boolean expected = !expectedReason.isBlank();
			lastExitCode = code;
			process = null;
			stdin = null;
			state = State.STOPPED;
			log("[manager] process exited with code " + code);
			eventSink.accept(
					"{\"type\":\"server-state\",\"state\":\"STOPPED\""
							+ ",\"exitCode\":" + code
							+ ",\"expected\":" + expected
							+ ",\"stopReason\":" + Json.write(expectedReason)
							+ "}"
			);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private void captureDescendants(Process root) {
		try {
			root.descendants()
					.filter(ProcessHandle::isAlive)
					.forEach(trackedDescendants::add);
		} catch (RuntimeException ignored) {
		}
	}

	private boolean terminateTrackedDescendants(long graceSeconds) {
		pruneTrackedDescendants();
		if (trackedDescendants.isEmpty()) {
			return true;
		}
		long deadline = System.nanoTime()
				+ TimeUnit.SECONDS.toNanos(Math.max(0L, graceSeconds));
		while (System.nanoTime() < deadline
				&& trackedDescendants.stream().anyMatch(ProcessHandle::isAlive)) {
			try {
				Thread.sleep(250);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
			pruneTrackedDescendants();
		}
		if (!trackedDescendants.isEmpty()) {
			trackedDescendants.forEach(ProcessHandle::destroy);
			waitForTrackedDescendants(5);
		}
		if (!trackedDescendants.isEmpty()) {
			trackedDescendants.forEach(ProcessHandle::destroyForcibly);
			waitForTrackedDescendants(5);
		}
		pruneTrackedDescendants();
		return trackedDescendants.isEmpty();
	}

	private void waitForTrackedDescendants(long seconds) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
		while (System.nanoTime() < deadline
				&& trackedDescendants.stream().anyMatch(ProcessHandle::isAlive)) {
			try {
				Thread.sleep(200);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
			pruneTrackedDescendants();
		}
	}

	private void pruneTrackedDescendants() {
		trackedDescendants.removeIf(handle -> !handle.isAlive());
	}

	private void updateState() {
		Process current = process;
		if (state == State.RUNNING && (current == null || !current.isAlive())) {
			state = State.STOPPED;
		}
	}

	private void logProcessLine(String line) {
		String detected = classifyLogLine(line);
		if (detected != null) {
			lastProcessLogSource = detected;
		}
		logWithSource(detected == null ? lastProcessLogSource : detected, line);
	}

	private void log(String line) {
		String source = classifyLogLine(line);
		logWithSource(source == null ? LOG_SOURCE_MCDR : source, line);
	}

	private void logWithSource(String source, String line) {
		String stamped = "[" + Instant.now() + "] " + line;
		LogEntry entry = new LogEntry(
				LOG_SOURCE_MINECRAFT.equals(source) ? LOG_SOURCE_MINECRAFT : LOG_SOURCE_MCDR,
				stamped
		);
		synchronized (allLogs) {
			allLogs.addLast(entry);
			while (allLogs.size() > MAX_LOGS_PER_SOURCE * 2) {
				allLogs.removeFirst();
			}
		}
		Deque<LogEntry> sourceLogs = entry.source.equals(LOG_SOURCE_MINECRAFT)
				? minecraftLogs
				: mcdrLogs;
		synchronized (sourceLogs) {
			sourceLogs.addLast(entry);
			while (sourceLogs.size() > MAX_LOGS_PER_SOURCE) {
				sourceLogs.removeFirst();
			}
		}
		eventSink.accept(
				"{\"type\":\"log\",\"source\":" + Json.write(entry.source)
						+ ",\"line\":" + Json.write(stamped) + "}"
		);
	}

	private static String rootMessage(Throwable error) {
		Throwable current = error;
		while (current.getCause() != null) {
			current = current.getCause();
		}
		return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
	}

	@Override
	public void close() {
		Process current = process;
		if (current != null && current.isAlive()) {
			expectMinecraftStop("manager_shutdown", 30_000L);
			expectExit("manager_shutdown", 30_000L);
			captureDescendants(current);
			if (config.usesManagedRuntime()) {
				try {
					command("!!MCDR server stop");
				} catch (IOException ignored) {
				}
				try {
					Thread.sleep(3000);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			try {
				if (stdin != null) {
					stdin.write("stop");
					stdin.newLine();
					stdin.flush();
				}
				if (!current.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
					current.destroy();
				}
			} catch (Exception ignored) {
				current.destroyForcibly();
			}
		}
		terminateTrackedDescendants(5);
		lifecycleExecutor.shutdownNow();
	}

	private record LogEntry(String source, String line) {
	}
}


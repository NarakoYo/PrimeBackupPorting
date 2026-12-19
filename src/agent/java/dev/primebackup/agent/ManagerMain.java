/*
 * PrimeBackup Porting - Starts the standalone isolated manager, reserves its per-instance lock, and handles orderly shutdown.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

public final class ManagerMain {
	public static final String VERSION = "0.9.3-alpha";
	public static final String GITHUB_REPOSITORY = "NarakoYo/PrimeBackupPorting";
	public static final String GITHUB_URL = "https://github.com/NarakoYo/PrimeBackupPorting";
	static final String PROCESS_INSTANCE_ID = UUID.randomUUID().toString();
	private static final CountDownLatch SHUTDOWN_LATCH = new CountDownLatch(1);

	private ManagerMain() {
	}

	public static void main(String[] args) throws Exception {
		Map<String, String> options = parseArguments(args);
		if ("true".equals(options.get(ManagerRestart.HELPER_FLAG))) {
			int exitCode = ManagerRestart.runHelper(options);
			if (exitCode != 0) {
				System.exit(exitCode);
			}
			return;
		}
		Path configPath = Path.of(options.getOrDefault(
						"config",
						options.getOrDefault("control", "primebackup-manager.properties")
				))
				.toAbsolutePath()
				.normalize();
		if (options.containsKey("control") && Files.isRegularFile(configPath)) {
			Path backup = configPath.resolveSibling(configPath.getFileName() + ".pre-control.bak");
			if (!Files.exists(backup)) {
				Files.copy(configPath, backup, StandardCopyOption.COPY_ATTRIBUTES);
			}
		}
		ManagerConfig config = ManagerConfig.load(configPath);
		if (options.containsKey("control")) {
			config.markControlMode();
		}
		if (options.containsKey("control") || config.controlMode()) {
			runControlCenter(config);
			return;
		}
		PortRegistry ports = new PortRegistry(configPath.getParent().resolve(".primebackup-locks"));
		if (!ports.reserveInstance(configPath)) {
			System.out.println("PrimeBackup manager is already running for " + configPath);
			return;
		}
		if (config.port() == config.bridgePort()) {
			ports.close();
			throw new IllegalStateException(
					"Manager port and MCDR Bridge port are both " + config.port()
							+ ". Edit " + configPath
							+ " and set different values for 'port' and 'bridgePort'. Configured ports were not changed."
			);
		}
		try {
			ports.reserveConfigured(config.port(), config.host());
		} catch (Exception e) {
			ports.close();
			throw new IllegalStateException(
					"Manager port " + config.port() + " is unavailable: " + e.getMessage()
							+ ". Edit " + configPath
							+ " property 'port' or stop the conflicting process, then restart. Configured ports were not changed.",
					e
			);
		}
		EventHub events = new EventHub(config);
		ManagerService service = new ManagerService(config, events);
		ManagerHttpApi api;
		try {
			api = new ManagerHttpApi(service, events, config.host(), config.port());
		} catch (Exception e) {
			ports.close();
			throw new IllegalStateException(
					"Unable to bind Manager port " + config.port()
							+ ". Edit " + configPath
							+ " property 'port' or stop the conflicting process. Configured ports were not changed.",
					e
			);
		}
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			api.close();
			service.close();
			ports.close();
		}, "primebackup-manager-shutdown"));
		api.start();
		service.start();
		System.out.printf("PrimeBackup Porting manager %s listening on %s (%s:%d)%n",
				VERSION, config.publicUrl(), config.host(), api.port());
		System.out.println("Mode: " + config.mode());
		if (config.attachedBootstrap()) {
			System.out.println("Bootstrap protection: first-run attached mode from Fabric");
		}
		System.out.println("Workspace: " + config.workspaceDirectory());
		System.out.println("Server: " + config.serverDirectory());
		SHUTDOWN_LATCH.await();
		System.exit(0);
	}

	public static void requestShutdown() {
		SHUTDOWN_LATCH.countDown();
	}

	private static void runControlCenter(ManagerConfig config) throws Exception {
		Path lockDirectory = config.path().getParent().resolve(".primebackup-locks");
		PortRegistry ports = new PortRegistry(lockDirectory);
		if (!ports.reserveInstance(config.path())) {
			System.out.println("PrimeBackup control center is already running for " + config.path());
			ports.close();
			return;
		}
		try {
			ports.reserveConfigured(config.port(), config.host());
		} catch (Exception e) {
			ports.close();
			throw new IllegalStateException(
					"Control center port " + config.port() + " is unavailable: " + e.getMessage()
							+ ". Edit " + config.path() + " property 'port' or stop the conflicting process.",
					e
			);
		}
		EventHub events = new EventHub(config);
		ManagerService service = new ManagerService(config, events);
		ControlCenter control = new ControlCenter(config, service.messages());
		ManagerHttpApi api = new ManagerHttpApi(service, events, config.host(), config.port(), control);
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			api.close();
			control.close();
			service.close();
			ports.close();
		}, "primebackup-control-shutdown"));
		api.start();
		control.start();
		System.out.printf("PrimeBackup Porting control center %s listening on %s (%s:%d)%n",
				VERSION, config.publicUrl(), config.host(), api.port());
		System.out.println("Mode: CONTROL");
		System.out.println("Control root: " + config.serverDirectory().resolve("PrimeBackupControl"));
		SHUTDOWN_LATCH.await();
		System.exit(0);
	}

	private static Map<String, String> parseArguments(String[] args) {
		Map<String, String> options = new HashMap<>();
		for (int i = 0; i < args.length; i++) {
			if (!args[i].startsWith("--")) {
				continue;
			}
			String key = args[i].substring(2);
			String value = i + 1 < args.length && !args[i + 1].startsWith("--") ? args[++i] : "true";
			options.put(key, value);
		}
		return options;
	}
}


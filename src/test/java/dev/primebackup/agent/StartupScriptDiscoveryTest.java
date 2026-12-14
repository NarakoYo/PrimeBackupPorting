/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartupScriptDiscoveryTest {
	@TempDir
	Path tempDirectory;

	@Test
	void extractsJavaArgumentsFromBatchScriptWithoutExecutingIt() throws Exception {
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server);
		Path jar = server.resolve("fabric-server.jar");
		Files.writeString(jar, "dummy", StandardCharsets.UTF_8);
		Path script = server.resolve("start.bat");
		Files.writeString(script, """
				@echo off
				cd /d "%~dp0"
				set "MEMORY=3G"
				java -Xms1G -Xmx%MEMORY% -Dfml.queryResult=confirm -jar "%~dp0fabric-server.jar" nogui
				pause
				""", StandardCharsets.UTF_8);

		StartupScriptDiscovery.Result result = StartupScriptDiscovery.discover(server);

		assertTrue(result.usable());
		assertEquals(script.toAbsolutePath().normalize(), result.scriptPath());
		assertEquals("bat", result.scriptType());
		assertEquals("3G", result.memory().get("xmx"));
		assertEquals(
				List.of(
						"java",
						"-Xms1G",
						"-Xmx3G",
						"-Dfml.queryResult=confirm",
						"-jar",
						jar.toAbsolutePath().normalize().toString(),
						"nogui"
				),
				result.command()
		);
		assertTrue(result.warnings().isEmpty());
	}

	@Test
	void followsRelativeShellWrapperAndResolvesArgFile() throws Exception {
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server);
		Path jar = server.resolve("server.jar");
		Path args = server.resolve("user_jvm_args.txt");
		Files.writeString(jar, "dummy", StandardCharsets.UTF_8);
		Files.writeString(args, "-Xms1G\n", StandardCharsets.UTF_8);
		Files.writeString(server.resolve("start.sh"), """
				#!/usr/bin/env sh
				exec ./launch.sh "$@"
				""", StandardCharsets.UTF_8);
		Files.writeString(server.resolve("launch.sh"), """
				#!/usr/bin/env sh
				java -Xmx4G @user_jvm_args.txt -jar server.jar nogui
				""", StandardCharsets.UTF_8);

		StartupScriptDiscovery.Result result = StartupScriptDiscovery.discover(server);

		assertTrue(result.usable());
		assertTrue(result.source().contains("start.sh"));
		assertTrue(result.source().contains("launch.sh"));
		assertEquals("launch.sh", result.scriptPath().getFileName().toString());
		assertTrue(result.command().contains("@" + args.toAbsolutePath().normalize()));
		assertEquals("4G", result.memory().get("xmx"));
	}

	@Test
	void rejectsScriptWhoseServerJarDoesNotExist() throws Exception {
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server);
		Files.writeString(server.resolve("run.bat"),
				"java -Xmx2G -jar missing-server.jar nogui\n", StandardCharsets.UTF_8);

		StartupScriptDiscovery.Result result = StartupScriptDiscovery.discover(server);

		assertFalse(result.usable());
		assertNotNull(result.scriptPath());
		assertTrue(result.warnings().stream().anyMatch(item -> item.contains("JAR 不存在")
				|| item.contains("未找到可可靠解析")));
	}

	@Test
	void runtimeManagerUsesDiscoveredCommandOnFirstInitialization() throws Exception {
		Path server = tempDirectory.resolve("server");
		Path workspace = tempDirectory.resolve("workspace");
		Files.createDirectories(server);
		Path jar = server.resolve("fabric-server.jar");
		Files.writeString(jar, "dummy", StandardCharsets.UTF_8);
		Files.writeString(server.resolve("start.bat"), """
				@echo off
				java -Xms2G -Xmx6G -jar "%~dp0fabric-server.jar" nogui
				""", StandardCharsets.UTF_8);
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.update(Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", workspace.toString(),
				"serverJar", jar.toString()
		));
		RuntimeManager runtime = new RuntimeManager(config);
		invokeWriteMcdrConfig(runtime);

		String yaml = Files.readString(workspace.resolve("mcdr").resolve("config.yml"), StandardCharsets.UTF_8);
		assertTrue(yaml.contains("- '-Xms2G'"));
		assertTrue(yaml.contains("- '-Xmx6G'"));
		assertTrue(yaml.contains(jar.toAbsolutePath().normalize().toString()));
		Map<String, Object> discovery = runtime.startupDiscovery();
		assertEquals(Boolean.TRUE, discovery.get("used"));
		assertEquals(scriptPath(server), discovery.get("scriptPath"));
	}

	@Test
	void runtimeManagerNeverOverwritesExistingMcdrConfig() throws Exception {
		Path server = tempDirectory.resolve("server");
		Path workspace = tempDirectory.resolve("workspace");
		Files.createDirectories(server);
		Files.createDirectories(workspace.resolve("mcdr"));
		Files.writeString(server.resolve("start.bat"), "java -Xmx6G -jar server.jar nogui\n");
		Path existing = workspace.resolve("mcdr").resolve("config.yml");
		String original = "start_command:\n  - 'CUSTOM_JAVA'\n";
		Files.writeString(existing, original, StandardCharsets.UTF_8);
		Path jar = server.resolve("server.jar");
		Files.writeString(jar, "dummy", StandardCharsets.UTF_8);
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.update(Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", workspace.toString(),
				"serverJar", jar.toString()
		));
		RuntimeManager runtime = new RuntimeManager(config);
		invokeWriteMcdrConfig(runtime);

		assertEquals(original, Files.readString(existing, StandardCharsets.UTF_8));
		Map<String, Object> discovery = runtime.startupDiscovery();
		assertEquals(Boolean.FALSE, discovery.get("used"));
		assertTrue(String.valueOf(discovery.get("reason")).contains("已有 MCDR 配置"));
	}

	private static String scriptPath(Path server) {
		return server.resolve("start.bat").toAbsolutePath().normalize().toString();
	}

	private static void invokeWriteMcdrConfig(RuntimeManager runtime) throws Exception {
		Method method = RuntimeManager.class.getDeclaredMethod("writeMcdrConfig");
		method.setAccessible(true);
		method.invoke(runtime);
	}
}

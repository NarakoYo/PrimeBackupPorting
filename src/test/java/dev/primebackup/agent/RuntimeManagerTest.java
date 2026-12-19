/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeManagerTest {
	@TempDir
	Path tempDirectory;

	@Test
	void keepsInstanceMcdrInWorkspaceWhileSharingMainRuntime() throws Exception {
		Path server = tempDirectory.resolve("server");
		Path instanceWorkspace = tempDirectory.resolve("instances").resolve("creative").resolve("workspace");
		Path mainRuntime = tempDirectory.resolve("main-workspace");
		Files.createDirectories(server);
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.update(Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", instanceWorkspace.toString()
		));
		config.setSharedRuntimeDirectory(mainRuntime);
		RuntimeManager runtime = new RuntimeManager(config);
		Map<String, Object> status = runtime.status();

		assertTrue(String.valueOf(status.get("mcdrDirectory")).startsWith(instanceWorkspace.toString()));
		assertTrue(String.valueOf(status.get("vendor")).startsWith(mainRuntime.toString()));
		assertTrue(String.valueOf(status.get("pythonLibraries")).startsWith(mainRuntime.toString()));
		assertTrue(String.valueOf(status.get("embeddedVenv")).startsWith(mainRuntime.toString()));
	}

	@Test
	void reportsAndExplicitlyUpdatesMinecraftPortWithBackup() throws Exception {
		Path server = tempDirectory.resolve("server");
		Path workspace = tempDirectory.resolve("workspace");
		Files.createDirectories(server);
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.update(java.util.Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", workspace.toString()
		));
		try (ServerSocket occupied = new ServerSocket(0)) {
			int oldPort = occupied.getLocalPort();
			Path properties = server.resolve("server.properties");
			Files.writeString(properties, "server-port=" + oldPort + "\nwhite-list=false\n");

			RuntimeManager runtime = new RuntimeManager(config);
			Map<String, Object> status = runtime.portStatus(25580, false, false);
			assertEquals(oldPort, status.get("minecraftPort"));
			assertEquals(false, status.get("minecraftPortAvailable"));
			assertTrue(Files.readString(properties).contains("server-port=" + oldPort));

			int newPort;
			try (ServerSocket free = new ServerSocket(0)) {
				newPort = free.getLocalPort();
			}
			assertEquals(newPort, runtime.setMinecraftServerPort(newPort));
			assertTrue(Files.readString(properties).contains("server-port=" + newPort));
			assertTrue(Files.readString(properties).contains("white-list=false"));
			assertThrows(IllegalStateException.class, () -> runtime.setMinecraftServerPort(oldPort));
			assertTrue(Files.readString(properties).contains("server-port=" + newPort));
			try (var stream = Files.walk(workspace.resolve("backups"))) {
				assertTrue(stream.anyMatch(path -> path.getFileName().toString().endsWith("-server.properties")));
			}
		}
	}

	@Test
	void reportsLocalizedCodedMinecraftPortConflictWithoutAbsolutePath() throws Exception {
		Path server = tempDirectory.resolve("server");
		Path workspace = tempDirectory.resolve("workspace");
		Files.createDirectories(server);
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.update(Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", workspace.toString()
		));
		try (ServerSocket occupied = new ServerSocket(0)) {
			Files.writeString(
					server.resolve("server.properties"),
					"server-port=" + occupied.getLocalPort() + "\n",
					java.nio.charset.StandardCharsets.UTF_8
			);
			RuntimeManager runtime = new RuntimeManager(config);
			ErrorCatalog.CodedException error = assertThrows(
					ErrorCatalog.CodedException.class,
					runtime::assertMinecraftPortAvailable
			);
			assertEquals(ErrorCatalog.E_MINECRAFT_PORT_IN_USE, error.code());
			assertTrue(error.getMessage().contains(Integer.toString(occupied.getLocalPort())));
			assertTrue(error.getMessage().contains("已被其他进程占用"));
			assertTrue(!error.getMessage().contains(tempDirectory.toString()));
		}
	}

	@Test
	void launcherOpensConsoleBeforeWaitingForServices() throws Exception {
		Path server = tempDirectory.resolve("server");
		Path workspace = tempDirectory.resolve("workspace");
		Files.createDirectories(server);
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.update(java.util.Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", workspace.toString()
		));
		RuntimeManager runtime = new RuntimeManager(config);
		Method writeScripts = RuntimeManager.class.getDeclaredMethod("writeStartScripts");
		writeScripts.setAccessible(true);
		writeScripts.invoke(runtime);

		String powershell = Files.readString(server.resolve("Start-PrimeBackup.ps1"));
		int powershellOpen = powershell.indexOf("http://127.0.0.1:$port/#console");
		int powershellWait = powershell.indexOf("$servicesReady = $false");
		assertTrue(powershellOpen > 0);
		assertTrue(powershellWait > powershellOpen);
		assertTrue(powershell.indexOf("Start-Process \"http://127.0.0.1:$port/\"") < 0);
		assertTrue(powershell.contains("System.Threading.Mutex"));
		assertTrue(powershell.contains("Local\\PrimeBackupPorting-"));

		String shell = Files.readString(server.resolve("Start-PrimeBackup.sh"));
		int shellOpen = shell.indexOf("http://127.0.0.1:$port/#console");
		int shellWait = shell.indexOf("services_ready=false");
		assertTrue(shellOpen > 0);
		assertTrue(shellWait > shellOpen);
		assertTrue(shell.contains(".primebackup-launch.lock"));
		assertTrue(!shell.contains("seq "));
		assertTrue(shell.contains("wget"));
		assertTrue(Files.readString(server.resolve("START-HERE.txt")).contains("#console"));
		String nestedPs = Files.readString(tempDirectory.resolve("start-primebackup.ps1"));
		String nestedSh = Files.readString(tempDirectory.resolve("start-primebackup.sh"));
		assertTrue(nestedPs.contains("$managerPort"));
		assertTrue(nestedPs.contains("-WorkingDirectory '" + server.toAbsolutePath().normalize() + "'"));
		assertTrue(nestedSh.contains("manager_port"));
		assertTrue(nestedSh.contains("cd '" + server.toAbsolutePath().normalize() + "'"));
		assertPowerShellParses(server.resolve("Start-PrimeBackup.ps1"));
		assertPowerShellParses(tempDirectory.resolve("start-primebackup.ps1"));
	}

	@Test
	void rejectsRuntimePackForAnotherPlatform() throws Exception {
		Path workspace = tempDirectory.resolve("workspace");
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.update(Map.of("workspaceDirectory", workspace.toString()));
		RuntimeManager runtime = new RuntimeManager(config);
		Path archive = tempDirectory.resolve("wrong-platform.zip");
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
			zip.putNextEntry(new ZipEntry("primebackup-runtime.json"));
			zip.write((
					"{\"platform\":\"unsupported-platform\","
							+ "\"entrypoint\":\"python/bin/python3\"}"
			).getBytes(java.nio.charset.StandardCharsets.UTF_8));
			zip.closeEntry();
			zip.putNextEntry(new ZipEntry("python/bin/python3"));
			zip.write(new byte[] { 1 });
			zip.closeEntry();
		}
		assertThrows(java.io.IOException.class,
				() -> runtime.installRuntimePack(archive, RuntimeBackend.BUNDLED_CPYTHON));
	}

	@Test
	void managesMinecraftPropertiesAndCustomStartupArguments() throws Exception {
		Path server = tempDirectory.resolve("server");
		Path workspace = tempDirectory.resolve("workspace");
		Path mcdr = workspace.resolve("mcdr");
		Files.createDirectories(server);
		Files.createDirectories(mcdr);
		Files.writeString(
				server.resolve("server.properties"),
				"# keep this comment\nmotd=Old MOTD\nmax-players=20\nonline-mode=true\ncustom-key=keep-me\n"
		);
		Files.writeString(
				mcdr.resolve("config.yml"),
				"language: zh_cn\n"
						+ "start_command:\n"
						+ "  - 'java'\n"
						+ "  - '-Xms512M'\n"
						+ "  - '-Xmx1024M'\n"
						+ "  - '-jar'\n"
						+ "  - 'server.jar'\n"
						+ "  - 'nogui'\n"
						+ "handler: vanilla_handler\n"
		);
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.update(Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", workspace.toString()
		));
		RuntimeManager runtime = new RuntimeManager(config);

		Map<String, Object> updatedConfig = runtime.updateMinecraftConfig(Map.of(
				"motd", "中文服务器",
				"max-players", "30",
				"online-mode", "false"
		));
		@SuppressWarnings("unchecked")
		Map<String, Object> values = (Map<String, Object>) updatedConfig.get("values");
		assertEquals("中文服务器", values.get("motd"));
		assertEquals(30, values.get("max-players"));
		assertEquals(false, values.get("online-mode"));
		String savedProperties = Files.readString(server.resolve("server.properties"));
		assertTrue(savedProperties.contains("# keep this comment"));
		assertTrue(savedProperties.contains("custom-key=keep-me"));
		assertTrue(savedProperties.contains("motd=\\u4e2d\\u6587\\u670d\\u52a1\\u5668"));
		try (var stream = Files.walk(workspace.resolve("backups"))) {
			assertTrue(stream.anyMatch(path -> path.getFileName().toString().endsWith("-server.properties")));
		}

		runtime.updateMinecraftStartup(Map.of(
				"extraJvmArgs", "-Dfile.encoding=UTF-8 -XX:+UseG1GC",
				"extraServerArgs", "--port 25565"
		));
		Map<String, Object> startup = runtime.minecraftStartupSnapshot();
		@SuppressWarnings("unchecked")
		List<String> command = (List<String>) startup.get("command");
		int jarIndex = command.indexOf("-jar");
		assertTrue(jarIndex > 0);
		assertEquals("-Dfile.encoding=UTF-8", command.get(jarIndex - 2));
		assertEquals("-XX:+UseG1GC", command.get(jarIndex - 1));
		assertEquals("--port", command.get(command.size() - 3));
		assertEquals("25565", command.get(command.size() - 2));
		assertEquals("nogui", command.get(command.size() - 1));

		assertTrue(runtime.updateMinecraftMemoryLimit(3072));
		Map<String, Object> memorySnapshot = runtime.minecraftStartupSnapshot();
		assertEquals(3072, memorySnapshot.get("memoryMb"));
		@SuppressWarnings("unchecked")
		List<String> memoryCommand = (List<String>) memorySnapshot.get("command");
		assertTrue(memoryCommand.contains("-Xms1024M"));
		assertTrue(memoryCommand.contains("-Xmx3072M"));
		assertTrue(memoryCommand.contains("-Dfile.encoding=UTF-8"));
		assertTrue(memoryCommand.contains("-XX:+UseG1GC"));
		assertTrue(memoryCommand.contains("--port"));
		assertEquals("nogui", memoryCommand.get(memoryCommand.size() - 1));

		runtime.updateMinecraftStartup(Map.of(
				"extraJvmArgs", "-Dfile.encoding=UTF-8",
				"extraServerArgs", ""
		));
		@SuppressWarnings("unchecked")
		List<String> commandAfter = (List<String>) runtime.minecraftStartupSnapshot().get("command");
		assertEquals(0, commandAfter.stream().filter("-XX:+UseG1GC"::equals).count());
		assertEquals(1, commandAfter.stream().filter("-Dfile.encoding=UTF-8"::equals).count());
		assertTrue(commandAfter.contains("-Xmx3072M"));
		assertTrue(!commandAfter.contains("--port 25565"));
		assertThrows(IllegalArgumentException.class,
				() -> runtime.updateMinecraftStartup(Map.of("extraJvmArgs", "-Xmx4096M")));
		assertThrows(IllegalArgumentException.class,
				() -> runtime.updateMinecraftStartup(Map.of("extraJvmArgs", "-jar other.jar")));
		assertThrows(java.io.IOException.class,
				() -> RuntimeManager.replaceMemoryArgs(List.of("java", "-jar"), 2048));
		assertThrows(IllegalArgumentException.class,
				() -> runtime.updateMinecraftConfig(Map.of("level-name", "../escape")));
	}

	@Test
	void normalizesUnknownMinecraftPropertiesAndLocksSeedForExistingWorld() throws Exception {
		Path server = tempDirectory.resolve("server");
		Path workspace = tempDirectory.resolve("workspace");
		Files.createDirectories(server.resolve("world"));
		Files.writeString(
				server.resolve("server.properties"),
				"difficulty=unknown\n"
						+ "gamemode=invalid\n"
						+ "max-players=999999\n"
						+ "level-name=world\n"
						+ "level-seed=existing-seed\n"
		);
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.update(Map.of(
				"serverDirectory", server.toString(),
				"workspaceDirectory", workspace.toString()
		));
		RuntimeManager runtime = new RuntimeManager(config);
		Map<String, Object> snapshot = runtime.minecraftConfigSnapshot();
		@SuppressWarnings("unchecked")
		Map<String, Object> values = (Map<String, Object>) snapshot.get("values");
		assertEquals("easy", values.get("difficulty"));
		assertEquals("survival", values.get("gamemode"));
		assertEquals(20, values.get("max-players"));
		@SuppressWarnings("unchecked")
		List<String> locked = (List<String>) snapshot.get("lockedFields");
		assertTrue(locked.contains("level-seed"));
		assertTrue(locked.contains("level-name"));
		assertThrows(IllegalArgumentException.class,
				() -> runtime.updateMinecraftConfig(Map.of("level-seed", "different-seed")));
		assertThrows(IllegalArgumentException.class,
				() -> runtime.updateMinecraftConfig(Map.of("level-name", "another-world")));
	}

	private static void assertPowerShellParses(Path script) throws Exception {
		if (!System.getProperty("os.name").toLowerCase().contains("win")) {
			return;
		}
		String command = "$tokens=$null; $errors=$null; "
				+ "[System.Management.Automation.Language.Parser]::ParseFile("
				+ "$env:PB_SCRIPT,[ref]$tokens,[ref]$errors) | Out-Null; "
				+ "if ($errors.Count -gt 0) { $errors | ForEach-Object { Write-Error $_.Message }; exit 1 }";
		ProcessBuilder builder = new ProcessBuilder(
				"powershell.exe",
				"-NoProfile",
				"-Command",
				command
		);
		builder.environment().put("PB_SCRIPT", script.toAbsolutePath().toString());
		builder.redirectErrorStream(true);
		Process process = builder.start();
		String output = new String(process.getInputStream().readAllBytes());
		assertEquals(0, process.waitFor(), output);
	}
}

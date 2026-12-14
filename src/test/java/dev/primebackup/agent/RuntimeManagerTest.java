package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeManagerTest {
	@TempDir
	Path tempDirectory;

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
		int powershellOpen = powershell.indexOf("Start-Process \"http://127.0.0.1:$port/#console\"");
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
		assertTrue(Files.readString(server.resolve("START-HERE.txt")).contains("#console"));
		assertTrue(Files.readString(tempDirectory.resolve("start-primebackup.ps1"))
				.contains("$managerPort"));
		assertTrue(Files.readString(tempDirectory.resolve("start-primebackup.sh"))
				.contains("manager_port"));
		assertPowerShellParses(server.resolve("Start-PrimeBackup.ps1"));
		assertPowerShellParses(tempDirectory.resolve("start-primebackup.ps1"));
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

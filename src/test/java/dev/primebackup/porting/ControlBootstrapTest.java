/*
 * PrimeBackup Porting - Regression tests for automatic control-agent updates and generated launchers.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.porting;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlBootstrapTest {
	@TempDir
	Path tempDirectory;

	@Test
	void stagesNewestEmbeddedAgentByModVersionAndAppliesIt() throws Exception {
		Path root = tempDirectory.resolve("server");
		Path control = root.resolve("PrimeBackupControl");
		Path mods = root.resolve("mods");
		Files.createDirectories(control);
		Files.createDirectories(mods);

		byte[] olderAgent = bytes(2048, (byte) 0x11);
		byte[] newerAgent = bytes(2048, (byte) 0x22);
		Path oldJar = writeModJar(mods, "primebackup-server-porting-0.8.11-alpha.jar", "0.8.11-alpha", olderAgent);
		Path newJar = writeModJar(mods, "primebackup-server-porting-0.8.12-alpha.jar", "0.8.12-alpha", newerAgent);
		Files.setLastModifiedTime(oldJar, FileTime.from(Instant.now().plusSeconds(120)));
		Files.setLastModifiedTime(newJar, FileTime.from(Instant.now()));
		Files.write(control.resolve("primebackup-agent.jar"), olderAgent);

		assertEquals(ControlBootstrap.EXIT_STAGED, ControlBootstrap.stage(root, control));
		assertTrue(Files.isRegularFile(control.resolve(ControlBootstrap.PENDING_FILE)));
		assertEquals(
				"0.8.12-alpha",
				Files.readString(control.resolve(ControlBootstrap.VERSION_FILE)).trim()
		);

		assertEquals(ControlBootstrap.EXIT_CURRENT, ControlBootstrap.apply(root, control));
		assertFalse(Files.exists(control.resolve(ControlBootstrap.PENDING_FILE)));
		assertTrue(java.util.Arrays.equals(newerAgent, Files.readAllBytes(control.resolve(ControlBootstrap.AGENT_FILE))));
		assertEquals(ControlBootstrap.EXIT_CURRENT, ControlBootstrap.stage(root, control));
		assertFalse(Files.exists(control.resolve(ControlBootstrap.PENDING_FILE)));
	}

	@Test
	void generatedLaunchersRefreshAgentFromModsBeforeStartingControlCenter() throws Exception {
		Path root = tempDirectory.resolve("server");
		Path control = root.resolve("PrimeBackupControl");
		Files.createDirectories(root);
		assertEquals(ControlBootstrap.EXIT_CURRENT, ControlBootstrap.installLaunchers(root, control));

		String ps = Files.readString(control.resolve("Start-PrimeBackup.ps1"));
		assertTrue(ps.contains("dev.primebackup.porting.ControlBootstrap"));
		assertTrue(ps.contains("stage $root $controlHome"));
		assertTrue(ps.contains("primebackup-agent.mod-version.txt"));
		assertTrue(ps.contains("versionUpdate"));
		assertTrue(ps.contains("legacyBootstrapFallback"));
		assertTrue(ps.contains("apply $root $controlHome"));
		assertTrue(ps.contains("$managerPort/#instances"));
		assertTrue(Files.readString(root.resolve("启动PrimeBackup.bat"))
				.contains("PrimeBackupControl\\Start-PrimeBackup.bat"));

		String sh = Files.readString(control.resolve("start-primebackup.sh"));
		assertTrue(sh.contains("ControlBootstrap"));
		assertTrue(sh.contains("version_update"));
		assertTrue(sh.contains("legacy_bootstrap_fallback"));
		assertTrue(sh.contains("primebackup-agent.mod-version.txt"));
		assertTrue(sh.contains("open_control_center"));
		if (System.getProperty("os.name").toLowerCase().contains("win")) {
			assertPowerShellParses(control.resolve("Start-PrimeBackup.ps1"));
		}
	}

	@Test
	void comparesSemanticVersionsWithoutDependingOnFileTimestamp() {
		assertTrue(ControlBootstrap.compareVersions("0.8.12-alpha", "0.8.11-alpha") > 0);
		assertTrue(ControlBootstrap.compareVersions("0.8.12-alpha.2", "0.8.12-alpha.1") > 0);
		assertTrue(ControlBootstrap.compareVersions("0.8.12", "0.8.12-alpha") > 0);
		assertEquals(0, ControlBootstrap.compareVersions("0.8.12-alpha", "0.8.12-alpha"));
	}

	private static Path writeModJar(Path mods, String name, String version, byte[] agent) throws IOException {
		Path jar = mods.resolve(name);
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
			zip.putNextEntry(new ZipEntry("fabric.mod.json"));
			zip.write(("{\"schemaVersion\":1,\"id\":\"primebackup\",\"version\":\""
					+ version + "\"}").getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
			zip.putNextEntry(new ZipEntry(ControlBootstrap.EMBEDDED_AGENT));
			zip.write(agent);
			zip.closeEntry();
		}
		return jar;
	}

	private static byte[] bytes(int size, byte value) {
		byte[] data = new byte[size];
		java.util.Arrays.fill(data, value);
		return data;
	}

	private static void assertPowerShellParses(Path script) throws Exception {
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

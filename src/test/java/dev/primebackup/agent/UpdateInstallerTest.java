/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateInstallerTest {
	@TempDir
	Path tempDirectory;

	@Test
	void downloadsVerifiesAndStagesUpdatePackage() throws Exception {
		Path workspace = tempDirectory.resolve("workspace");
		Path server = tempDirectory.resolve("server");
		Path configDir = tempDirectory.resolve("config");
		Files.createDirectories(server.resolve("mods"));
		Path configFile = configDir.resolve("manager.properties");
		ManagerConfig config = ManagerConfig.load(configFile);
		config.update(Map.of(
				"workspaceDirectory", workspace.toString(),
				"serverDirectory", server.toString()
		));
		RuntimeManager runtime = new RuntimeManager(config);
		Path oldMod = server.resolve("mods").resolve("primebackup-server-porting-0.8.1-alpha.jar");
		Files.writeString(oldMod, "old-mod", StandardCharsets.UTF_8);

		byte[] fakeMod = buildFakeModJar("fake-agent-content");
		String sha = sha256(fakeMod);
		HttpServer serverHttp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		serverHttp.createContext("/mod.jar", exchange -> {
			exchange.sendResponseHeaders(200, fakeMod.length);
			exchange.getResponseBody().write(fakeMod);
			exchange.close();
		});
		serverHttp.createContext("/mod.jar.sha256", exchange -> {
			byte[] body = (sha + "  mod.jar\n").getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		serverHttp.start();
		try {
			String base = "http://127.0.0.1:" + serverHttp.getAddress().getPort();
			Map<String, Object> release = new LinkedHashMap<>();
			release.put("latestVersion", "9.9.0-test");
			release.put("tagName", "v9.9.0-test");
			release.put("releaseName", "9.9.0-test");
			release.put("htmlUrl", "https://example.test/releases/v9.9.0-test");
			release.put("assetName", "primebackup-server-porting-9.9.0-test.jar");
			release.put("assetUrl", base + "/mod.jar");
			release.put("assetSize", fakeMod.length);
			release.put("checksumUrl", base + "/mod.jar.sha256");

			UpdateInstaller installer = new UpdateInstaller(config, runtime);
			Map<String, Object> pending = installer.download(release);
			assertEquals("downloaded", pending.get("status"));
			assertEquals(sha, pending.get("sha256"));
			assertTrue(Files.isRegularFile(Path.of(String.valueOf(pending.get("jarPath")))));
			assertTrue(Files.isRegularFile(Path.of(String.valueOf(pending.get("agentJarPath")))));
			assertTrue(Files.isRegularFile(installer.updatesDirectory().resolve("pending-update.json")));

			Map<String, Object> staged = installer.stage(pending);
			assertEquals("staged", staged.get("status"));
			Path newMod = server.resolve("mods").resolve("primebackup-server-porting-9.9.0-test.jar");
			assertTrue(Files.isRegularFile(newMod));
			assertFalse(Files.exists(oldMod));
			Path nextAgent = configDir.resolve("primebackup-agent.next.jar");
			assertTrue(Files.isRegularFile(nextAgent));
			assertEquals("fake-agent-content", Files.readString(nextAgent, StandardCharsets.UTF_8));
			Path backupDir = Path.of(String.valueOf(staged.get("backupDirectory")));
			assertTrue(Files.isRegularFile(backupDir.resolve(oldMod.getFileName())));
		} finally {
			serverHttp.stop(0);
		}
	}

	@Test
	void clearsPendingUpdateAfterNewVersionStarts() throws Exception {
		Path workspace = tempDirectory.resolve("workspace");
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server);
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.update(Map.of(
				"workspaceDirectory", workspace.toString(),
				"serverDirectory", server.toString()
		));
		UpdateInstaller installer = new UpdateInstaller(config, new RuntimeManager(config));
		Files.createDirectories(installer.updatesDirectory());
		Path pendingFile = installer.updatesDirectory().resolve("pending-update.json");
		Path nextAgent = tempDirectory.resolve("primebackup-agent.next.jar");
		Files.writeString(nextAgent, "next-agent", StandardCharsets.UTF_8);
		Files.writeString(
				pendingFile,
				"{\"version\":\"" + ManagerMain.VERSION + "\",\"status\":\"staged\","
						+ "\"agentNextPath\":\"" + nextAgent.toString().replace("\\", "\\\\")
						+ "\"}\n",
				StandardCharsets.UTF_8
		);
		installer.markAppliedIfCurrent();
		assertFalse(Files.exists(pendingFile));
		assertFalse(Files.exists(nextAgent));
		assertTrue(installer.pending().isEmpty());
	}

	@Test
	void completesDeferredModReplacementAfterFileRelease() throws Exception {
		Path workspace = tempDirectory.resolve("workspace");
		Path server = tempDirectory.resolve("server");
		Path configDir = tempDirectory.resolve("config");
		Path mods = server.resolve("mods");
		Files.createDirectories(mods);
		Files.createDirectories(workspace.resolve("updates"));
		ManagerConfig config = ManagerConfig.load(configDir.resolve("manager.properties"));
		config.update(Map.of(
				"workspaceDirectory", workspace.toString(),
				"serverDirectory", server.toString()
		));
		UpdateInstaller installer = new UpdateInstaller(config, new RuntimeManager(config));
		Path oldMod = mods.resolve("primebackup-server-porting-0.8.1-alpha.jar");
		Path newMod = mods.resolve("primebackup-server-porting-0.9.1-alpha.jar");
		Path releaseJar = tempDirectory.resolve("downloaded-release.jar");
		Path backupDirectory = workspace.resolve("backups").resolve("pre-update-deferred");
		Files.createDirectories(backupDirectory);
		Files.writeString(oldMod, "old-mod", StandardCharsets.UTF_8);
		Files.writeString(releaseJar, "new-mod", StandardCharsets.UTF_8);
		Files.copy(oldMod, backupDirectory.resolve(oldMod.getFileName()));
		Path nextAgent = configDir.resolve("primebackup-agent.next.jar");
		Files.writeString(nextAgent, "next-agent", StandardCharsets.UTF_8);
		Map<String, Object> pending = new LinkedHashMap<>();
		pending.put("version", ManagerMain.VERSION);
		pending.put("status", "awaiting_file_release");
		pending.put("jarPath", releaseJar.toString());
		pending.put("targetModPath", newMod.toString());
		pending.put("backupDirectory", backupDirectory.toString());
		pending.put("agentNextPath", nextAgent.toString());
		pending.put("deferredModReplacement", true);
		pending.put("modReplaced", false);
		Files.writeString(
				workspace.resolve("updates").resolve("pending-update.json"),
				Json.write(pending),
				StandardCharsets.UTF_8
		);

		Map<String, Object> result = installer.finishDeferredReplacement(2);
		assertEquals(true, result.get("modReplaced"));
		assertTrue(Files.isRegularFile(newMod));
		assertFalse(Files.exists(oldMod));
		assertEquals("new-mod", Files.readString(newMod, StandardCharsets.UTF_8));
		installer.markAppliedIfCurrent();
		assertFalse(Files.exists(workspace.resolve("updates").resolve("pending-update.json")));
		assertFalse(Files.exists(nextAgent));
		assertTrue(installer.pending().isEmpty());
	}

	private static byte[] buildFakeModJar(String agentContent) throws Exception {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(output)) {
			zip.putNextEntry(new ZipEntry("fabric.mod.json"));
			zip.write("{\"id\":\"primebackup\"}".getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
			zip.putNextEntry(new ZipEntry("primebackup/primebackup-agent.jar"));
			zip.write(agentContent.getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		return output.toByteArray();
	}

	private static String sha256(byte[] bytes) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
	}
}

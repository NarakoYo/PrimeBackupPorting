/*
 * PrimeBackup Porting - Regression tests for unexpected stop diagnostics and privacy-safe summaries.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerStopDiagnosticsTest {
	@TempDir
	Path tempDirectory;

	@Test
	void identifiesPortBindFailureWhenMcdrExitsWithZero() throws Exception {
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server.resolve("logs"));
		Files.createDirectories(server.resolve("crash-reports"));
		Files.writeString(
				server.resolve("logs").resolve("latest.log"),
				"""
				[21:01:01] [Server thread/INFO]: Starting Minecraft server on *:25565
				[21:01:01] [Server thread/WARN]: **** FAILED TO BIND TO PORT!
				[21:01:01] [Server thread/WARN]: The exception was: java.net.BindException: Address already in use: bind
				[21:01:01] [Server thread/ERROR]: Encountered an unexpected exception
				""",
				StandardCharsets.UTF_8
		);
		Files.writeString(
				server.resolve("crash-reports").resolve("crash-test-server.txt"),
				"---- Minecraft Crash Report ----\nDescription: Failed to initialize server\n",
				StandardCharsets.UTF_8
		);

		ServerStopDiagnostics.Diagnosis diagnosis =
				ServerStopDiagnostics.unexpectedProcessStop(
						false,
						server,
						25565,
						List.of("[MCDR] [21:01:02] 服务端已关闭"),
						0,
						System.currentTimeMillis()
				);

		assertEquals(ErrorCatalog.E_MINECRAFT_BIND_FAILED, diagnosis.code());
		assertEquals("error", diagnosis.severity());
		assertTrue(diagnosis.message().contains("25565"));
		assertTrue(diagnosis.message().contains("端口"));
		assertFalse(diagnosis.message().contains(tempDirectory.toString()));
		assertTrue(diagnosis.details().stream().anyMatch(item ->
				"错误码".equals(item.get("label"))
						&& ErrorCatalog.E_MINECRAFT_BIND_FAILED.equals(item.get("value"))
		));
	}

	@Test
	void identifiesOutOfMemoryBeforeGenericCrash() throws Exception {
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server.resolve("logs"));
		Files.writeString(
				server.resolve("logs").resolve("latest.log"),
				"[main/ERROR]: java.lang.OutOfMemoryError: Java heap space\n",
				StandardCharsets.UTF_8
		);

		ServerStopDiagnostics.Diagnosis diagnosis =
				ServerStopDiagnostics.unexpectedProcessStop(
						false,
						server,
						25565,
						List.of(),
						0,
						System.currentTimeMillis()
				);

		assertEquals(ErrorCatalog.E_MINECRAFT_OUT_OF_MEMORY, diagnosis.code());
		assertEquals("error", diagnosis.severity());
		assertTrue(diagnosis.message().contains("内存不足"));
	}

	@Test
	void readsCrashDescriptionAndRedactsAbsolutePaths() throws Exception {
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server.resolve("logs"));
		Files.createDirectories(server.resolve("crash-reports"));
		String syntheticPath = "Z:" + java.io.File.separator + "Synthetic"
				+ java.io.File.separator + "Private" + java.io.File.separator + "world";
		Files.writeString(
				server.resolve("crash-reports").resolve("crash-private.txt"),
				"""
				---- Minecraft Crash Report ----
				Description: Failed while loading %s
				java.lang.RuntimeException: failed
				""".formatted(syntheticPath),
				StandardCharsets.UTF_8
		);

		ServerStopDiagnostics.Diagnosis diagnosis =
				ServerStopDiagnostics.unexpectedProcessStop(
						false,
						server,
						25565,
						List.of(),
						0,
						0L
				);

		assertEquals(ErrorCatalog.E_MINECRAFT_CRASHED, diagnosis.code());
		assertTrue(diagnosis.message().contains("Failed while loading"));
		assertTrue(diagnosis.message().contains("<路径>"));
		assertFalse(diagnosis.message().contains("Synthetic"));
		assertTrue(diagnosis.params().get("report").endsWith("crash-private.txt"));
	}

	@Test
	void warnsWhenUnexpectedExitHasNoRecognizableCause() throws Exception {
		Path server = tempDirectory.resolve("server");
		Files.createDirectories(server.resolve("logs"));
		Files.writeString(
				server.resolve("logs").resolve("latest.log"),
				"[21:00:00] [Server thread/INFO]: Stoppin\n",
				StandardCharsets.UTF_8
		);

		ServerStopDiagnostics.Diagnosis diagnosis =
				ServerStopDiagnostics.unexpectedProcessStop(
						false,
						server,
						25565,
						List.of(),
						0,
						System.currentTimeMillis()
				);

		assertEquals(ErrorCatalog.E_STOP_REASON_UNKNOWN, diagnosis.code());
		assertEquals("warning", diagnosis.severity());
		assertTrue(diagnosis.message().contains("没有识别到明确原因"));
	}

	@Test
	void expectedStopIsInformationalAndDoesNotExposeAnErrorCode() {
		ServerStopDiagnostics.Diagnosis diagnosis =
				ServerStopDiagnostics.expectedStop(false, 0, "user_stop_all");

		assertEquals("", diagnosis.code());
		assertEquals("info", diagnosis.severity());
		assertEquals("MCDR 已停止", diagnosis.title());
		assertTrue(diagnosis.details().stream().anyMatch(item ->
				"触发来源".equals(item.get("label"))
		));
	}
}

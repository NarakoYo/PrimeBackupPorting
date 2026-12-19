/*
 * PrimeBackup Porting - Regression tests for global read-only search and scoped queries.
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlobalSearchTest {
	@TempDir
	Path tempDirectory;

	@Test
	void searchesPlayersPermissionsConfigWorldsAndScopedQueries() throws Exception {
		Path root = tempDirectory.resolve("server");
		Path workspace = root.resolve("workspace");
		Files.createDirectories(root.resolve("world").resolve("region"));
		Files.createDirectories(root.resolve("mods"));
		Files.createDirectories(workspace.resolve("mcdr").resolve("plugins"));
		Files.writeString(root.resolve("world").resolve("level.dat"), "world", StandardCharsets.UTF_8);
		Files.writeString(root.resolve("server.properties"), """
				server-port=25565
				level-name=world
				level-seed=top-secret-seed
				motd=Friendly Survival
				rcon.password=very-secret-password
				online-mode=true
				""", StandardCharsets.UTF_8);
		Files.writeString(
				root.resolve("whitelist.json"),
				"[{\"uuid\":\"11111111-1111-1111-1111-111111111111\",\"name\":\"Steve\"}]\n",
				StandardCharsets.UTF_8
		);
		Files.writeString(
				root.resolve("ops.json"),
				"[{\"uuid\":\"22222222-2222-2222-2222-222222222222\",\"name\":\"Alex\"}]\n",
				StandardCharsets.UTF_8
		);
		Files.writeString(root.resolve("banned-players.json"), "[]\n", StandardCharsets.UTF_8);
		Files.writeString(
				workspace.resolve("mcdr").resolve("permissions.yml"),
				"default_level: user\nadmin:\n- Steve\n",
				StandardCharsets.UTF_8
		);
		Files.writeString(root.resolve("mods").resolve("fabric-api-0.100.0.jar"), "mod", StandardCharsets.UTF_8);
		Files.writeString(
				workspace.resolve("mcdr").resolve("plugins").resolve("PrimeBackup.pyz"),
				"plugin",
				StandardCharsets.UTF_8
		);
		GlobalSearch.InstanceDescriptor instance = new GlobalSearch.InstanceDescriptor();
		instance.id = "survival";
		instance.name = "生存主服";
		instance.role = "survival";
		instance.primary = true;
		instance.serverDirectory = root;
		instance.workspaceDirectory = workspace;
		instance.gamePort = 25565;
		instance.managerPort = 30000;
		instance.bridgePort = 31000;
		instance.relativeServerDirectory = ".";
		List<GlobalSearch.InstanceDescriptor> instances = List.of(instance);

		Map<String, Object> player = GlobalSearch.search(root, instances, "Steve", "players", 50);
		assertTrue(Json.write(player).contains("Steve"));
		assertTrue(Json.write(player).contains("\"view\":\"players\""));

		Map<String, Object> scoped = GlobalSearch.search(root, instances, ">玩家 Steve", "", 50);
		assertTrue(Json.write(scoped).contains("Steve"));
		assertTrue(Json.write(scoped).contains("\"scope\":\"players\""));

		Map<String, Object> permission = GlobalSearch.search(root, instances, "admin", "permissions", 50);
		assertTrue(Json.write(permission).contains("MCDR 权限等级：admin"));

		Map<String, Object> config = GlobalSearch.search(root, instances, "password", "config", 50);
		String configJson = Json.write(config);
		assertTrue(configJson.contains("已隐藏"));
		assertFalse(configJson.contains("very-secret-password"));
		assertFalse(configJson.contains("top-secret-seed"));

		Map<String, Object> worlds = GlobalSearch.search(root, instances, "world", "worlds", 50);
		assertTrue(Json.write(worlds).contains("\"title\":\"world\""));
		assertFalse(Json.write(worlds).contains(root.toAbsolutePath().toString()));
		assertFalse(Json.write(worlds).contains(root.toAbsolutePath().toString().replace("\\", "\\\\")));

		Map<String, Object> mod = GlobalSearch.search(root, instances, "fabric", "mods", 50);
		assertTrue(Json.write(mod).contains("fabric-api"));

		Map<String, Object> plugin = GlobalSearch.search(root, instances, "prime", "plugins", 50);
		assertTrue(Json.write(plugin).contains("PrimeBackup.pyz"));
	}
}

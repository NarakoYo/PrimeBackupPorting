# PrimeBackup Porting - Unit and integration tests for the MCDR Bridge dispatch and local HTTP service.
# Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
# SPDX-License-Identifier: LGPL-3.0-only

import copy
import importlib.util
import json
import lzma
import os
import pathlib
import tempfile
import time
import unittest
import uuid
from types import SimpleNamespace
from unittest import mock


ROOT = pathlib.Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("primebackup_bridge", ROOT / "bridge" / "primebackup_bridge.py")
BRIDGE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BRIDGE)


class BridgeDispatchTest(unittest.TestCase):
    def test_health_is_public_and_standalone(self):
        status, payload = BRIDGE._dispatch("GET", "/health", {}, {})
        self.assertEqual(200, status)
        self.assertTrue(payload["ok"])
        self.assertEqual("standalone", payload["mode"])

    def test_unknown_route_is_json_404(self):
        status, payload = BRIDGE._dispatch("GET", "/api/v1/missing", {}, {})
        self.assertEqual(404, status)
        self.assertEqual("not_found", payload["error"])

    def test_json_conversion_handles_nested_values(self):
        value = BRIDGE._jsonable({
            "path": pathlib.Path("world"),
            "items": {1, 2},
        })
        self.assertEqual("world", value["path"])
        self.assertEqual([1, 2], sorted(value["items"]))

    def test_pb_command_requires_mcdr_backend(self):
        with self.assertRaises(RuntimeError):
            BRIDGE._pb_command("list")

    def test_player_name_validation(self):
        self.assertTrue(BRIDGE._valid_player_name("Steve_01"))
        self.assertFalse(BRIDGE._valid_player_name("bad name"))
        self.assertFalse(BRIDGE._valid_player_name("../server"))

    def test_command_catalog_exposes_dynamic_roots(self):
        catalog = BRIDGE._command_catalog()
        self.assertIn("builtinMcDrCommands", catalog)
        self.assertIn("serverCommands", catalog)
        self.assertIsInstance(catalog["mcdrRoots"], list)
        self.assertEqual("mcdr", catalog["builtinMcDrCommands"][0]["category"])
        self.assertEqual("minecraft", catalog["serverCommands"][0]["category"])

    def test_command_catalog_groups_live_plugins_and_removes_unloaded_commands(self):
        class FakePlugin:
            def __init__(self, plugin_id, name):
                self.plugin_id = plugin_id
                self.name = name

            def get_id(self):
                return self.plugin_id

            def get_metadata(self):
                return SimpleNamespace(name=self.name)

        class FakeHolder:
            def __init__(self, plugin, node=None):
                self.plugin = plugin
                self.node = node

        class FakeNode:
            def __init__(self, literals=None, aliases=None):
                self._children_literal = literals or {}
                self._children = []
                self._redirect_node = None
                self.literals = aliases

        class FakeCommandManager:
            def __init__(self, roots):
                self.root_nodes = roots

            def suggest_command(self, command, source):
                return []

        mcdr_plugin = FakePlugin("mcdreforged", "MCDReforged")
        backup_plugin = FakePlugin("prime_backup", "Prime Backup")
        switch_plugin = FakePlugin("server_switcher", "Server Switcher")
        ghost_plugin = FakePlugin("ghost_plugin", "Ghost Plugin")
        plugin_child = FakeNode({"list": [FakeNode()]}, aliases={"plg", "plugin"})
        mcdr_node = FakeNode({
            "status": [FakeNode()],
            "plg": [plugin_child],
        })
        command_manager = FakeCommandManager({
            "!!MCDR": [FakeHolder(mcdr_plugin, mcdr_node)],
            "!!pb": [FakeHolder(backup_plugin)],
            "!!ss": [FakeHolder(switch_plugin)],
            "!!ghost": [FakeHolder(ghost_plugin)],
        })

        class FakePluginManager:
            def __init__(self, plugins):
                self.plugins = plugins
                self.registry_storage = SimpleNamespace(help_messages=[
                    SimpleNamespace(
                        plugin=switch_plugin,
                        prefix="!!ss",
                        message="管理多个 Minecraft 服务端",
                    )
                ])

            def get_all_plugins(self):
                return list(self.plugins)

        plugin_manager = FakePluginManager([mcdr_plugin, backup_plugin, switch_plugin])
        mcdr_server = SimpleNamespace(
            command_manager=command_manager,
            plugin_manager=plugin_manager,
        )

        class FakeServer:
            def __init__(self):
                self._mcdr_server = mcdr_server
                self.logger = SimpleNamespace(info=lambda *args, **kwargs: None)

            def get_console_command_source(self):
                return SimpleNamespace(is_console=True)

        old_server = BRIDGE._server
        try:
            BRIDGE._server = FakeServer()
            catalog = BRIDGE._command_catalog()
            commands = {item["command"]: item for item in catalog["dynamicCommands"]}
            self.assertEqual("mcdr", commands["!!MCDR"]["category"])
            self.assertEqual("prime_backup", commands["!!pb"]["category"])
            self.assertEqual("plugin", commands["!!ss"]["category"])
            self.assertEqual("Server Switcher", commands["!!ss"]["owner"])
            self.assertEqual("server_switcher", commands["!!ss"]["pluginId"])
            self.assertEqual("管理多个 Minecraft 服务端", commands["!!ss"]["description"])
            self.assertIn("!!MCDR status", commands)
            self.assertIn("!!MCDR plugin list", commands)
            self.assertEqual(["plg"], commands["!!MCDR plugin"]["aliases"])
            self.assertEqual("列出已加载插件", commands["!!MCDR plugin list"]["description"])
            self.assertNotIn("!!ghost", commands)
            self.assertNotIn("!!ghost", catalog["mcdrRoots"])

            plugin_manager.plugins = [mcdr_plugin, backup_plugin]
            refreshed = BRIDGE._command_catalog()
            self.assertNotIn(
                "!!ss",
                {item["command"] for item in refreshed["dynamicCommands"]},
            )
            self.assertNotIn("!!ss", refreshed["mcdrRoots"])
        finally:
            BRIDGE._server = old_server

    def test_database_validate_returns_trackable_job_status(self):
        class FakeWorker:
            def __init__(self):
                self.submitted = []

            def submit(self, name, function):
                self.submitted.append(name)
                return 42

        old_worker = BRIDGE._worker
        old_jobs = dict(BRIDGE._jobs)
        fake_worker = FakeWorker()
        try:
            BRIDGE._worker = fake_worker
            with mock.patch.object(BRIDGE, "_record_audit"):
                status, accepted = BRIDGE._dispatch("POST", "/api/v1/database/validate", {}, {})
            self.assertEqual(202, status)
            self.assertEqual(42, accepted["jobId"])
            self.assertEqual("queued", accepted["status"])
            self.assertEqual(["validate database"], fake_worker.submitted)

            with BRIDGE._lock:
                BRIDGE._jobs[42] = {
                    "jobId": 42,
                    "name": "validate database",
                    "status": "finished",
                    "submittedAt": 1,
                    "startedAt": 2,
                    "finishedAt": 3,
                    "result": {
                        "total": 1,
                        "validated": 1,
                        "ok": 1,
                        "bad": 0,
                        "badBackups": [],
                    },
                    "error": None,
                }
            status, job = BRIDGE._dispatch(
                "GET",
                "/api/v1/database/validate/status",
                {"id": "42"},
                {},
            )
            self.assertEqual(200, status)
            self.assertEqual("finished", job["status"])
            self.assertEqual(1, job["result"]["ok"])
        finally:
            BRIDGE._worker = old_worker
            with BRIDGE._lock:
                BRIDGE._jobs.clear()
                BRIDGE._jobs.update(old_jobs)

    def test_worker_assigns_incrementing_job_ids_and_keeps_result(self):
        old_state = dict(BRIDGE._state)
        old_jobs = dict(BRIDGE._jobs)
        old_sequence = BRIDGE._job_sequence
        try:
            with BRIDGE._lock:
                BRIDGE._jobs.clear()
                BRIDGE._job_sequence = 0
            worker = BRIDGE._Worker()
            worker.start()
            first_id = worker.submit("validate database", lambda: {"ok": 2})
            second_id = worker.submit("validate database", lambda: {"ok": 3})
            self.assertEqual(1, first_id)
            self.assertEqual(2, second_id)
            deadline = time.time() + 3
            while time.time() < deadline:
                second = BRIDGE._job_snapshot(second_id)
                if second and second["status"] == "finished":
                    break
                time.sleep(0.02)
            first = BRIDGE._job_snapshot(first_id)
            second = BRIDGE._job_snapshot(second_id)
            self.assertEqual("finished", first["status"])
            self.assertEqual({"ok": 2}, first["result"])
            self.assertEqual("finished", second["status"])
            self.assertEqual({"ok": 3}, second["result"])
        finally:
            with BRIDGE._lock:
                BRIDGE._state.clear()
                BRIDGE._state.update(old_state)
                BRIDGE._jobs.clear()
                BRIDGE._jobs.update(old_jobs)
                BRIDGE._job_sequence = old_sequence

    def test_dynamic_command_requires_mcdr(self):
        status, payload = BRIDGE._execute_dynamic_command({
            "kind": "mcdr",
            "command": "!!MCDR status",
        })
        self.assertEqual(409, status)
        self.assertEqual("mcdr_required", payload["error"])

    def test_server_target_rejects_mcdr_command_prefix(self):
        old_server = BRIDGE._server
        try:
            BRIDGE._server = SimpleNamespace()
            status, payload = BRIDGE._execute_dynamic_command({
                "kind": "server",
                "source": "console",
                "command": "!!pb",
            })
            self.assertEqual(400, status)
            self.assertEqual("mcdr_command_wrong_target", payload["error"])
            self.assertIn("MCDR", payload["message"])
        finally:
            BRIDGE._server = old_server

    def test_shutdown_stops_running_server_before_exiting_mcdr(self):
        class FakeServer:
            def __init__(self, running):
                self.running = running
                self.tasks = []
                self.stop_exit_called = False
                self.exit_called = False

            def is_server_running(self):
                return self.running

            def stop_exit(self):
                self.stop_exit_called = True
                self.running = False
                return True

            def exit(self):
                self.exit_called = True
                return True

            def start(self):
                return True

            def stop(self):
                return True

            def restart(self):
                return True

            def kill(self):
                return True

            def schedule_task(self, task):
                self.tasks.append(task)

        old_server = BRIDGE._server
        try:
            server = FakeServer(running=True)
            BRIDGE._server = server
            status, payload = BRIDGE._mcdr_server_action({"action": "shutdown"})
            self.assertEqual(202, status)
            self.assertEqual("shutdown", payload["action"])
            server.tasks[0]()
            self.assertTrue(server.stop_exit_called)
            self.assertFalse(server.exit_called)
        finally:
            BRIDGE._server = old_server

    def test_shutdown_exits_already_stopped_server(self):
        class FakeServer:
            def __init__(self):
                self.tasks = []
                self.exit_called = False

            def is_server_running(self):
                return False

            def stop_exit(self):
                raise AssertionError("stop_exit must not run while the server is stopped")

            def exit(self):
                self.exit_called = True
                return True

            def start(self):
                return True

            def stop(self):
                return True

            def restart(self):
                return True

            def stop_exit(self):
                raise AssertionError("unexpected stop_exit")

            def kill(self):
                return True

            def schedule_task(self, task):
                self.tasks.append(task)

        old_server = BRIDGE._server
        try:
            server = FakeServer()
            BRIDGE._server = server
            status, _ = BRIDGE._mcdr_server_action({"action": "shutdown"})
            self.assertEqual(202, status)
            server.tasks[0]()
            self.assertTrue(server.exit_called)
        finally:
            BRIDGE._server = old_server

    def test_offline_player_snapshot_reads_server_files(self):
        old_source = os.environ.get("PRIMEBACKUP_SOURCE_ROOT")
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "server.properties").write_text(
                "white-list=true\nenforce-whitelist=false\n",
                encoding="utf8",
            )
            (root / "whitelist.json").write_text(
                '[{"name":"Steve","uuid":"00000000-0000-0000-0000-000000000001"}]',
                encoding="utf8",
            )
            (root / "ops.json").write_text("[]", encoding="utf8")
            (root / "banned-players.json").write_text("[]", encoding="utf8")
            os.environ["PRIMEBACKUP_SOURCE_ROOT"] = directory
            BRIDGE._online_players.clear()
            snapshot = BRIDGE._players_snapshot()
            self.assertTrue(snapshot["whitelistEnabled"])
            self.assertEqual("Steve", snapshot["whitelist"][0]["name"])
        if old_source is None:
            os.environ.pop("PRIMEBACKUP_SOURCE_ROOT", None)
        else:
            os.environ["PRIMEBACKUP_SOURCE_ROOT"] = old_source

    def test_offline_whitelist_add_writes_offline_uuid(self):
        old_source = os.environ.get("PRIMEBACKUP_SOURCE_ROOT")
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "server.properties").write_text(
                "online-mode=false\nwhite-list=true\n",
                encoding="utf8",
            )
            (root / "whitelist.json").write_text("[]", encoding="utf8")
            os.environ["PRIMEBACKUP_SOURCE_ROOT"] = directory
            status, payload = BRIDGE._add_whitelist_entry("Steve")
            self.assertEqual(200, status)
            self.assertTrue(payload["accepted"])
            entries = json.loads((root / "whitelist.json").read_text(encoding="utf8"))
            self.assertEqual("Steve", entries[0]["name"])
            self.assertEqual(3, uuid.UUID(entries[0]["uuid"]).version)
        if old_source is None:
            os.environ.pop("PRIMEBACKUP_SOURCE_ROOT", None)
        else:
            os.environ["PRIMEBACKUP_SOURCE_ROOT"] = old_source

    def test_online_mode_toggle_is_written_for_next_server_start(self):
        old_source = os.environ.get("PRIMEBACKUP_SOURCE_ROOT")
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "server.properties").write_text("online-mode=true\n", encoding="utf8")
            os.environ["PRIMEBACKUP_SOURCE_ROOT"] = directory
            result = BRIDGE._set_online_mode(False)
            self.assertTrue(result["restartRequired"])
            self.assertFalse(result["onlineMode"])
            properties = BRIDGE._server_properties()
            self.assertEqual("false", properties["online-mode"])
        if old_source is None:
            os.environ.pop("PRIMEBACKUP_SOURCE_ROOT", None)
        else:
            os.environ["PRIMEBACKUP_SOURCE_ROOT"] = old_source

    def test_offline_uuid_in_online_mode_is_flagged_as_possible_carpet_identity(self):
        player = "bot_tester"
        identity = BRIDGE._identity_for(
            player,
            observed_uuid=BRIDGE._offline_uuid(player),
            online_mode=True,
            fetch=False,
        )
        self.assertEqual("carpet_fake_or_offline", identity["kind"])
        self.assertTrue(identity["possibleCarpet"])
        self.assertFalse(identity["verified"])

    def test_uuid_can_verify_renamed_premium_player(self):
        player_uuid = "00000000-0000-0000-0000-000000000123"
        profile = {
            "uuid": player_uuid,
            "name": "CurrentName",
            "source": "mojang",
            "checkedAt": 0,
        }
        BRIDGE._cache_profile(
            f"uuid:{player_uuid}",
            {"checked": True, "profile": profile},
            600,
        )
        identity = BRIDGE._identity_for(
            "OldName",
            stored_uuid=player_uuid,
            online_mode=True,
            fetch=False,
        )
        self.assertEqual("premium_name_changed", identity["kind"])
        self.assertTrue(identity["uuidMatches"])
        self.assertFalse(identity["nameMatches"])
        self.assertEqual("CurrentName", identity["mojangName"])

    def test_audit_records_actor_command_and_coordinates(self):
        old_source = os.environ.get("PRIMEBACKUP_SOURCE_ROOT")
        old_positions = dict(BRIDGE._player_positions)
        with tempfile.TemporaryDirectory() as directory:
            os.environ["PRIMEBACKUP_SOURCE_ROOT"] = directory
            BRIDGE._update_client_metadata({
                "players": [{
                    "name": "YoeZero",
                    "uuid": "6e4962fd-8cd5-4aa7-b9c6-411279aae750",
                    "dimension": "minecraft:overworld",
                    "x": 12.5,
                    "y": 64,
                    "z": -3,
                }]
            })
            BRIDGE._record_audit(
                "!!pb make before-upgrade",
                actor="YoeZero",
                source="game-chat",
                result="submitted",
            )
            events = BRIDGE._audit_events()["events"]
            self.assertEqual(1, len(events))
            self.assertEqual("YoeZero", events[0]["actor"])
            self.assertEqual("minecraft:overworld", events[0]["dimension"])
            self.assertEqual(12.5, events[0]["x"])
            self.assertEqual("prime_backup", events[0]["category"])
        BRIDGE._player_positions.clear()
        BRIDGE._player_positions.update(old_positions)
        if old_source is None:
            os.environ.pop("PRIMEBACKUP_SOURCE_ROOT", None)
        else:
            os.environ["PRIMEBACKUP_SOURCE_ROOT"] = old_source

    def test_audit_only_marks_important_commands(self):
        self.assertFalse(BRIDGE._audit_is_important("!!pb list"))
        self.assertTrue(BRIDGE._audit_is_important("!!pb make test"))
        self.assertTrue(BRIDGE._audit_is_important("op Steve"))
        self.assertTrue(BRIDGE._audit_is_important("!!MCDR plugin reload PrimeBackup"))

    def test_mcdr_config_update_validates_and_converts_values(self):
        class FakeServer:
            def __init__(self):
                self.changes = []
                self.config = {
                    "debug": {
                        "all": False,
                        "mcdr": False,
                        "process": False,
                    }
                }

            def get_mcdr_config(self):
                return self.config

            def modify_mcdr_config(self, changes):
                self.changes.append(changes)

        old_server = BRIDGE._server
        fake_server = FakeServer()
        try:
            BRIDGE._server = fake_server
            status, payload = BRIDGE._update_mcdr_config({
                "rcon.enable": True,
                "rcon.address": "127.0.0.1",
                "rcon.port": "70000",
                "watchdog_threshold": "10",
            })
            self.assertEqual(400, status)
            self.assertEqual("invalid_mcdr_config", payload["error"])
            self.assertEqual([], fake_server.changes)

            status, payload = BRIDGE._update_mcdr_config({
                "rcon.enable": True,
                "rcon.address": "127.0.0.1",
                "rcon.port": "25575",
                "watchdog_threshold": "10",
            })
            self.assertEqual(200, status)
            self.assertTrue(payload["accepted"])
            self.assertEqual(25575, fake_server.changes[0]["rcon.port"])
            self.assertEqual(10, fake_server.changes[0]["watchdog_threshold"])

            status, payload = BRIDGE._update_mcdr_config({
                "debug.all": True,
                "debug.process": True,
            })
            self.assertEqual(200, status)
            self.assertNotIn("debug.all", fake_server.changes[1])
            self.assertNotIn("debug.process", fake_server.changes[1])
            self.assertEqual(
                {
                    "all": True,
                    "mcdr": False,
                    "process": True,
                },
                fake_server.changes[1]["debug"],
            )

            status, payload = BRIDGE._update_mcdr_config({
                "plugin_directories": ["plugins", "extra_plugins"],
                "catalogue_meta_cache_ttl": "300",
                "catalogue_meta_fetch_timeout": "12.5",
                "catalogue_meta_url": "https://example.test/catalogue.json",
                "plugin_download_url": "",
                "plugin_download_timeout": "20",
                "plugin_pip_install_extra_args": "-i https://example.test/simple",
                "custom_handlers": ["example.handler.CustomHandler"],
                "custom_info_reactors": [],
            })
            self.assertEqual(200, status)
            advanced = fake_server.changes[-1]
            self.assertEqual(["plugins", "extra_plugins"], advanced["plugin_directories"])
            self.assertEqual(300, advanced["catalogue_meta_cache_ttl"])
            self.assertEqual(12.5, advanced["catalogue_meta_fetch_timeout"])
            self.assertIsNone(advanced["plugin_download_url"])
            self.assertEqual(["example.handler.CustomHandler"], advanced["custom_handlers"])
            self.assertIsNone(advanced["custom_info_reactors"])

            status, payload = BRIDGE._update_mcdr_config({
                "plugin_directories": ["../outside"],
            })
            self.assertEqual(400, status)
            self.assertEqual("invalid_mcdr_config", payload["error"])

            status, payload = BRIDGE._update_mcdr_config({
                "catalogue_meta_url": "file:///tmp/catalogue.json",
            })
            self.assertEqual(400, status)
        finally:
            BRIDGE._server = old_server

    @staticmethod
    def catalogue_fixture():
        return {
            "plugins": {
                "demo_plugin": {
                    "meta": {
                        "id": "demo_plugin",
                        "name": "Demo Plugin",
                        "version": "1.1.0",
                        "authors": ["Alice"],
                        "description": {
                            "en_us": "Demo backup helper",
                            "zh_cn": "演示备份助手",
                        },
                    },
                    "plugin": {
                        "repository": "https://github.com/acme/demo",
                        "authors": ["Alice"],
                        "labels": ["backup", "tool"],
                    },
                    "repository": {
                        "full_name": "acme/demo",
                        "description": "Demo repository",
                        "stargazers_count": 42,
                        "archived": False,
                        "license": {
                            "spdx_id": "MIT",
                            "name": "MIT License",
                            "url": "https://opensource.org/licenses/MIT",
                        },
                    },
                    "release": {
                        "latest_version": "1.1.0",
                        "latest_version_index": 0,
                        "releases": [
                            {
                                "url": "https://github.com/acme/demo/releases/tag/v1.1.0",
                                "tag_name": "v1.1.0",
                                "created_at": "2026-01-02T03:04:05Z",
                                "prerelease": False,
                                "asset": {
                                    "id": 101,
                                    "name": "DemoPlugin-1.1.0.mcdr",
                                    "size": 1234,
                                    "browser_download_url": "https://github.com/acme/demo/releases/download/v1.1.0/DemoPlugin-1.1.0.mcdr",
                                    "hash_sha256": "a" * 64,
                                    "download_count": 7,
                                },
                                "meta": {
                                    "id": "demo_plugin",
                                    "name": "Demo Plugin",
                                    "version": "1.1.0",
                                    "authors": ["Alice"],
                                    "description": {"zh_cn": "演示备份助手"},
                                    "dependencies": {"mcdreforged": ">=2.16.0"},
                                    "requirements": ["requests>=2"],
                                },
                            },
                            {
                                "url": "https://github.com/acme/demo/releases/tag/v1.0.0",
                                "tag_name": "v1.0.0",
                                "created_at": "2025-12-01T00:00:00Z",
                                "prerelease": False,
                                "asset": {
                                    "id": 100,
                                    "name": "DemoPlugin-1.0.0.mcdr",
                                    "size": 1000,
                                    "browser_download_url": "https://github.com/acme/demo/releases/download/v1.0.0/DemoPlugin-1.0.0.mcdr",
                                    "hash_sha256": "b" * 64,
                                    "download_count": 3,
                                },
                                "meta": {
                                    "id": "demo_plugin",
                                    "name": "Demo Plugin",
                                    "version": "1.0.0",
                                    "authors": ["Alice"],
                                    "description": {"zh_cn": "旧版演示"},
                                    "dependencies": {},
                                    "requirements": [],
                                },
                            },
                        ],
                    },
                },
                "other_backup": {
                    "meta": {
                        "id": "other_backup",
                        "name": "Other Backup",
                        "version": "2.0.0",
                        "authors": ["Bob"],
                        "description": "Another backup utility",
                    },
                    "plugin": {
                        "repository": "https://github.com/acme/other",
                        "authors": ["Bob"],
                        "labels": ["backup"],
                    },
                    "repository": {
                        "full_name": "acme/other",
                        "description": "Other repository",
                        "stargazers_count": 5,
                        "archived": False,
                    },
                    "release": {
                        "latest_version": "2.0.0",
                        "latest_version_index": 0,
                        "releases": [
                            {
                                "url": "https://github.com/acme/other/releases/tag/v2.0.0",
                                "tag_name": "v2.0.0",
                                "created_at": "2026-02-03T04:05:06Z",
                                "asset": {
                                    "id": 201,
                                    "name": "OtherBackup-2.0.0.mcdr",
                                    "size": 2048,
                                    "browser_download_url": "https://github.com/acme/other/releases/download/v2.0.0/OtherBackup-2.0.0.mcdr",
                                    "hash_sha256": "c" * 64,
                                    "download_count": 11,
                                },
                                "meta": {
                                    "id": "other_backup",
                                    "name": "Other Backup",
                                    "version": "2.0.0",
                                    "authors": ["Bob"],
                                    "description": "Another backup utility",
                                    "dependencies": {},
                                    "requirements": [],
                                },
                            },
                        ],
                    },
                },
                "no_release": {
                    "meta": {
                        "id": "no_release",
                        "name": "No Release",
                        "version": "1.0.0",
                        "authors": ["Carol"],
                        "description": "Catalogue metadata without an asset",
                    },
                    "plugin": {"repository": "https://github.com/acme/no-release"},
                    "repository": {"full_name": "acme/no-release"},
                    "release": {
                        "latest_version": None,
                        "latest_version_index": None,
                        "releases": [],
                    },
                },
                "invalid_entry": {
                    "meta": None,
                    "plugin": {},
                    "release": None,
                },
            }
        }

    def test_catalogue_projection_includes_official_plugin_metadata(self):
        raw = self.catalogue_fixture()
        item = BRIDGE._catalogue_item(
            "demo_plugin",
            raw["plugins"]["demo_plugin"],
            {"demo_plugin": {"version": "1.0.0", "builtin": False}},
        )
        self.assertEqual("Demo Plugin", item["name"])
        self.assertEqual("1.1.0", item["latestVersion"])
        self.assertEqual("演示备份助手", item["description"])
        self.assertEqual("Alice", item["authors"][0]["name"])
        self.assertEqual("MIT", item["license"])
        self.assertEqual("MIT License", item["licenseName"])
        self.assertEqual("acme/demo", item["repository"])
        self.assertEqual("https://github.com/acme/demo", item["repoUrl"])
        self.assertEqual(["backup", "tool"], item["labels"])
        self.assertEqual({"mcdreforged": ">=2.16.0"}, item["dependencies"])
        self.assertEqual(["requests>=2"], item["requirements"])
        self.assertEqual(2, item["releaseCount"])
        self.assertEqual("1.1.0", item["releases"][0]["version"])
        self.assertTrue(item["installed"])
        self.assertEqual("1.0.0", item["installedVersion"])
        self.assertTrue(item["updateAvailable"])

    def test_catalogue_metadata_without_release_remains_browsable(self):
        raw = self.catalogue_fixture()
        item = BRIDGE._catalogue_item("no_release", raw["plugins"]["no_release"], {})
        self.assertIsNotNone(item)
        self.assertIsNone(item["latestVersion"])
        self.assertEqual([], item["releases"])
        self.assertEqual(0, item["releaseCount"])

    def test_catalogue_search_and_pagination_are_stable(self):
        raw_info = {
            "raw": self.catalogue_fixture(),
            "timestamp": 1700000000.0,
            "source": "https://api.mcdreforged.com/catalogue/everything_slim.json.xz",
            "stale": False,
            "warning": None,
        }
        with mock.patch.object(BRIDGE, "_plugin_catalogue_raw", return_value=raw_info), \
                mock.patch.object(BRIDGE, "_plugin_list", return_value=[]):
            first_page = BRIDGE._plugin_catalogue_list({"page": "1", "perPage": "2"}, False)
            second_page = BRIDGE._plugin_catalogue_list({"page": "2", "perPage": "2"}, False)
            filtered = BRIDGE._plugin_catalogue_list({"q": "alice backup", "perPage": "10"}, False)
        self.assertEqual(3, first_page["totalAvailable"])
        self.assertEqual(2, len(first_page["items"]))
        self.assertEqual(1, len(second_page["items"]))
        self.assertEqual(2, first_page["totalPages"])
        self.assertEqual(["demo_plugin"], [item["id"] for item in filtered["items"]])

    def test_official_catalogue_cache_is_read_from_lzma(self):
        fixture = self.catalogue_fixture()
        with tempfile.TemporaryDirectory() as directory:
            cache_path = pathlib.Path(directory) / "catalogue_meta_cache.json.xz"
            with lzma.open(cache_path, "wt", encoding="utf8") as handle:
                json.dump({"timestamp": 1712345678.0, "meta": fixture}, handle)
            old_server = BRIDGE._server
            try:
                BRIDGE._server = SimpleNamespace(get_data_folder=lambda: directory)
                raw, timestamp = BRIDGE._read_official_catalogue_cache()
                self.assertIn("demo_plugin", raw["plugins"])
                self.assertEqual(1712345678.0, timestamp)
            finally:
                BRIDGE._server = old_server

    def test_catalogue_install_schedules_official_pim_with_sha256(self):
        class FakeInstallServer:
            def __init__(self):
                self.tasks = []
                self.commands = []

            def schedule_task(self, task):
                self.tasks.append(task)

            def get_console_command_source(self):
                return "console-source"

            def execute_command(self, command, source):
                self.commands.append((command, source))

        raw_info = {
            "raw": self.catalogue_fixture(),
            "timestamp": 1700000000.0,
            "source": "https://api.mcdreforged.com/catalogue/everything_slim.json.xz",
            "stale": False,
            "warning": None,
        }
        old_server = BRIDGE._server
        fake_server = FakeInstallServer()
        try:
            BRIDGE._server = fake_server
            with mock.patch.object(BRIDGE, "_plugin_catalogue_raw", return_value=raw_info), \
                    mock.patch.object(BRIDGE, "_plugin_list", return_value=[]):
                status, payload = BRIDGE._plugin_catalogue_install({
                    "id": "demo_plugin",
                    "version": "1.1.0",
                })
                self.assertEqual(202, status)
                self.assertTrue(payload["accepted"])
                self.assertEqual(1, len(fake_server.tasks))
                fake_server.tasks[0]()
            self.assertEqual(
                "!!MCDR plugin install demo_plugin==1.1.0@sha256:{} -y".format("a" * 64),
                fake_server.commands[0][0],
            )
            self.assertEqual("console-source", fake_server.commands[0][1])
        finally:
            BRIDGE._server = old_server

    def test_catalogue_install_rejects_injection_unknown_and_missing_hash(self):
        class FakeInstallServer:
            def __init__(self):
                self.tasks = []

            def schedule_task(self, task):
                self.tasks.append(task)

        raw_info = {
            "raw": self.catalogue_fixture(),
            "timestamp": 1700000000.0,
            "source": "https://api.mcdreforged.com/catalogue/everything_slim.json.xz",
            "stale": False,
            "warning": None,
        }
        old_server = BRIDGE._server
        fake_server = FakeInstallServer()
        try:
            BRIDGE._server = fake_server
            with mock.patch.object(BRIDGE, "_plugin_catalogue_raw", return_value=raw_info), \
                    mock.patch.object(BRIDGE, "_plugin_list", return_value=[]):
                status, payload = BRIDGE._plugin_catalogue_install({
                    "id": "demo_plugin; stop",
                    "version": "1.1.0",
                })
                self.assertEqual(400, status)
                self.assertEqual("invalid_plugin_id", payload["error"])
                status, payload = BRIDGE._plugin_catalogue_install({
                    "id": "demo_plugin",
                    "version": "1.1.0 -y; stop",
                })
                self.assertEqual(400, status)
                self.assertEqual("invalid_plugin_version", payload["error"])
                status, payload = BRIDGE._plugin_catalogue_install({
                    "id": "demo_plugin",
                    "version": "9.9.9",
                })
                self.assertEqual(404, status)
                self.assertEqual("plugin_version_not_found", payload["error"])
                broken = copy.deepcopy(self.catalogue_fixture())
                broken["plugins"]["demo_plugin"]["release"]["releases"][0]["asset"]["hash_sha256"] = ""
                raw_info["raw"] = broken
                status, payload = BRIDGE._plugin_catalogue_install({
                    "id": "demo_plugin",
                    "version": "1.1.0",
                })
                self.assertEqual(409, status)
                self.assertEqual("release_hash_unavailable", payload["error"])
            self.assertEqual([], fake_server.tasks)
        finally:
            BRIDGE._server = old_server

    def test_installed_plugin_list_includes_metadata_and_builtin_state(self):
        class FakeMetadata:
            id = "demo_plugin"
            version = "1.2.3"
            name = "Demo Plugin"

            def get_description(self):
                return "Installed demo plugin"

            def to_dict(self):
                return {
                    "id": "demo_plugin",
                    "version": "1.2.3",
                    "name": "Demo Plugin",
                    "description": {"zh_cn": "已安装演示插件", "en_us": "Installed demo plugin"},
                    "authors": [{"name": "Alice"}],
                    "maintainers": [{"name": "Bob"}],
                    "links": {
                        "source": "https://github.com/acme/demo",
                        "documentation": "https://docs.example.com/demo",
                    },
                    "license": "MIT",
                    "dependencies": {"mcdreforged": ">=2.16.0"},
                }

        class FakePluginType:
            name = "PACKED"

        class FakePluginObject:
            def is_builtin(self):
                return False

        class FakePluginManager:
            def get_plugin_from_id(self, plugin_id):
                return FakePluginObject() if plugin_id == "demo_plugin" else None

        class FakeInstalledServer:
            _mcdr_server = SimpleNamespace(plugin_manager=FakePluginManager())

            def get_plugin_list(self):
                return ["demo_plugin"]

            def get_plugin_metadata(self, plugin_id):
                return FakeMetadata() if plugin_id == "demo_plugin" else None

            def get_plugin_type(self, plugin_id):
                return FakePluginType()

            def get_plugin_file_path(self, plugin_id):
                return "/srv/server/plugins/DemoPlugin.mcdr"

        old_server = BRIDGE._server
        try:
            BRIDGE._server = FakeInstalledServer()
            plugins = BRIDGE._plugin_list()
        finally:
            BRIDGE._server = old_server
        self.assertEqual(1, len(plugins))
        plugin = plugins[0]
        self.assertEqual("Demo Plugin", plugin["name"])
        self.assertEqual("已安装演示插件", plugin["description"])
        self.assertEqual("Alice", plugin["authors"][0]["name"])
        self.assertEqual("Bob", plugin["maintainers"][0]["name"])
        self.assertEqual("MIT", plugin["license"])
        self.assertEqual("https://github.com/acme/demo", plugin["repository"])
        self.assertEqual("DemoPlugin.mcdr", plugin["fileName"])
        self.assertFalse(plugin["builtin"])
        self.assertEqual("PACKED", plugin["type"])


if __name__ == "__main__":
    unittest.main()


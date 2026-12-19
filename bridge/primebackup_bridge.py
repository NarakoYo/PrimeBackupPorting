# PrimeBackup Porting - MCDR plugin exposing authenticated structured Prime Backup, server, player, plugin, and update APIs.
# Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
# SPDX-License-Identifier: LGPL-3.0-only

import argparse
import concurrent.futures
import contextlib
import dataclasses
import hashlib
import json
import lzma
import os
import pathlib
import queue
import re
import sqlite3
import sys
import threading
import time
import traceback
import urllib.error
import urllib.request
import urllib.parse
import uuid
import zipfile
from datetime import datetime, timezone
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PLUGIN_METADATA = {
    "id": "primebackup_bridge",
    "version": "0.7.8",
    "name": "PrimeBackup Porting Bridge",
    "description": "Local management bridge for PrimeBackup Porting",
    "author": ["匿名"],
    "license": "LGPL-3.0-only",
    "dependencies": {
        "prime_backup": ">=1.15.0",
        "mcdreforged": ">=2.16.3",
    },
}

VERSION = "0.7.8"
_lock = threading.RLock()
_http = None
_worker = None
_server = None
_bridge_config = None
_online_players = set()
_online_player_uuids = {}
_player_positions = {}
_profile_cache = {}
_audit_lock = threading.RLock()
_audit_max_rows = 5000
_catalogue_lock = threading.RLock()
_catalogue_memory = {
    "key": None,
    "checked_at": 0.0,
    "raw": None,
    "timestamp": 0.0,
    "source": "",
    "stale": False,
    "warning": None,
}
_catalogue_plugin_id_re = re.compile(r"^[a-z][a-z0-9_]{0,63}$")
_catalogue_plugin_version_re = re.compile(
    r"^\d+(?:\.\d+)*(?:[-+][0-9A-Za-z]*(?:\.[0-9A-Za-z]+)*)*$"
)
_sha256_re = re.compile(r"^[0-9a-f]{64}$")
_state = {
    "operation": "idle",
    "job_id": None,
    "last_job_id": None,
    "last_result": None,
    "last_error": None,
    "last_finished_at": None,
}
_jobs = {}
_job_sequence = 0
_job_history_limit = 64


def _server_online():
    return _server is not None and _server.is_server_running()


def _aio_worker():
    global _worker
    with _lock:
        if _worker is not None:
            return
        _worker = _Worker()
        _worker.start()


class _Worker:
    def __init__(self):
        self.jobs = queue.Queue()
        self.thread = threading.Thread(target=self._run, name="PrimeBackupBridgeWorker", daemon=True)

    def start(self):
        self.thread.start()

    def submit(self, name, function):
        global _job_sequence
        with _lock:
            _job_sequence += 1
            job_id = _job_sequence
            _jobs[job_id] = {
                "jobId": job_id,
                "name": name,
                "status": "queued",
                "submittedAt": _now_ms(),
                "startedAt": None,
                "finishedAt": None,
                "result": None,
                "error": None,
            }
            _trim_job_history_locked()
        self.jobs.put((job_id, name, function))
        return job_id

    def _run(self):
        while True:
            job_id, name, function = self.jobs.get()
            _update_job(job_id, status="running", startedAt=_now_ms())
            try:
                _set_state(
                    operation=name,
                    job_id=job_id,
                    last_job_id=job_id,
                    last_error=None,
                )
                result = _jsonable(function())
                finished_at = _now_ms()
                _update_job(
                    job_id,
                    status="finished",
                    result=result,
                    finishedAt=finished_at,
                )
                _set_state(
                    operation="idle",
                    job_id=None,
                    last_job_id=job_id,
                    last_result=result,
                    last_error=None,
                    last_finished_at=finished_at,
                )
            except Exception as error:
                finished_at = _now_ms()
                message = f"{type(error).__name__}: {error}"
                _update_job(
                    job_id,
                    status="failed",
                    error=message,
                    finishedAt=finished_at,
                )
                _set_state(
                    operation="idle",
                    job_id=None,
                    last_job_id=job_id,
                    last_error=message,
                    last_finished_at=finished_at,
                )
                traceback.print_exc()
            finally:
                self.jobs.task_done()


def _update_job(job_id, **changes):
    with _lock:
        record = _jobs.get(job_id)
        if record is not None:
            record.update(changes)


def _trim_job_history_locked():
    while len(_jobs) > _job_history_limit:
        removable = next(
            (
                job_id
                for job_id, record in _jobs.items()
                if record.get("status") in {"finished", "failed"}
            ),
            None,
        )
        if removable is None:
            break
        _jobs.pop(removable, None)


def _job_snapshot(job_id, expected_name=None):
    with _lock:
        if job_id in (None, ""):
            record = None
            for candidate in reversed(list(_jobs.values())):
                if expected_name is None or candidate.get("name") == expected_name:
                    record = candidate
                    break
            if record is None:
                return None
            return dict(record)
        try:
            normalized_id = int(job_id)
        except (TypeError, ValueError):
            return None
        record = _jobs.get(normalized_id)
        if record is None:
            return None
        if expected_name is not None and record.get("name") != expected_name:
            return None
        return dict(record)


def _set_state(**changes):
    with _lock:
        _state.update(changes)


def _snapshot_state():
    with _lock:
        return dict(_state)


def _now_ms():
    import time
    return int(time.time() * 1000)


def _jsonable(value):
    if value is None or isinstance(value, (str, int, float, bool)):
        return value
    if hasattr(value, "serialize"):
        return _jsonable(value.serialize())
    if hasattr(value, "to_dict"):
        return _jsonable(value.to_dict())
    if dataclasses.is_dataclass(value):
        return _jsonable(dataclasses.asdict(value))
    if isinstance(value, dict):
        return {str(key): _jsonable(item) for key, item in value.items()}
    if isinstance(value, (list, tuple, set)):
        return [_jsonable(item) for item in value]
    if isinstance(value, pathlib.Path):
        return str(value)
    return str(value)


def _ensure_pb():
    from prime_backup.config import config as config_module
    from prime_backup.db.access import DbAccess

    config = config_module._config
    if config is None:
        config_file = pathlib.Path(os.environ.get("PRIMEBACKUP_PB_CONFIG", "config/prime_backup/config.json"))
        if config_file.is_file():
            with config_file.open("r", encoding="utf8") as handle:
                config = config_module.Config.deserialize(json.load(handle))
        else:
            config = config_module.Config.get_default()
            config.enabled = True
        if os.environ.get("PRIMEBACKUP_SOURCE_ROOT"):
            config.backup.source_root = os.environ["PRIMEBACKUP_SOURCE_ROOT"]
            config.backup.source_root_use_mcdr_working_directory = False
        if os.environ.get("PRIMEBACKUP_DATA_ROOT"):
            config.storage_root = os.environ["PRIMEBACKUP_DATA_ROOT"]
        config_module.set_config_instance(config)
    if not DbAccess.is_initialized():
        DbAccess.init(create=True, migrate=True)
    return config


def _backup_source():
    config = _ensure_pb()
    source = config.source_path
    if os.environ.get("PRIMEBACKUP_SOURCE_ROOT"):
        source = pathlib.Path(os.environ["PRIMEBACKUP_SOURCE_ROOT"])
    return source


def _backup_list(kind="regular"):
    from prime_backup.action.list_backup_action import ListBackupAction
    from prime_backup.types.backup_filter import BackupFilter
    from prime_backup.utils import backup_utils

    _ensure_pb()
    backup_filter = BackupFilter()
    if kind == "regular":
        backup_filter.requires_non_temporary_backup()
        backup_filter.requires_non_hidden_backup()
    elif kind == "temporary":
        backup_filter.requires_temporary_backup()
    elif kind != "all":
        raise ValueError(kind)

    def display_comment(comment):
        translated = backup_utils.extract_backup_comment_translation_key(comment)
        if translated is not None and translated.key == "pre_restore":
            target = translated.args[0] if translated.args else "?"
            return f"恢复备份 #{target} 前的自动快照"
        return comment

    backups = []
    for backup in ListBackupAction(backup_filter=backup_filter).run():
        backups.append({
            "id": backup.id,
            "date": backup.date_str,
            "timestamp": int(backup.timestamp.unix_ms),
            "creator": str(backup.creator),
            "comment": display_comment(backup.comment),
            "targets": list(backup.targets),
            "tags": backup.tags.to_dict(),
            "fileCount": backup.file_count,
            "rawSize": backup.raw_size,
            "storedSize": backup.stored_size,
        })
    return backups


def _create_standalone(comment):
    from prime_backup.action.create_backup_action import CreateBackupAction
    from prime_backup.types.operator import Operator, PrimeBackupOperatorNames

    _ensure_pb()
    result = CreateBackupAction(
        creator=Operator.pb(PrimeBackupOperatorNames.cli),
        comment=comment or "PrimeBackup Porting",
        source_path=_backup_source(),
    ).run()
    return {"backupId": result.id}


def _restore_standalone(backup_id, fail_soft=False, verify=True):
    from prime_backup.action.create_backup_action import CreateBackupAction
    from prime_backup.action.export_backup_action_directory import ExportBackupToDirectoryAction
    from prime_backup.action.get_backup_action import GetBackupAction
    from prime_backup.types.operator import Operator, PrimeBackupOperatorNames
    from prime_backup.types.backup_tags import BackupTags, BackupTagName

    _ensure_pb()
    target = GetBackupAction(int(backup_id)).run()
    source = _backup_source()
    safety = None
    if source.exists():
        safety = CreateBackupAction(
            creator=Operator.pb(PrimeBackupOperatorNames.pre_restore),
            comment=f"Automatic backup before restoring to #{target.id}",
            tags=BackupTags().set(BackupTagName.temporary, True),
            source_path=source,
        ).run()
    failures = ExportBackupToDirectoryAction(
        target.id,
        source,
        restore_mode=True,
        fail_soft=fail_soft,
        verify_blob=verify,
    ).run()
    return {
        "backupId": target.id,
        "safetyBackupId": safety.id if safety is not None else None,
        "failures": [_jsonable(item) for item in failures.to_lines()],
    }


def _delete_backup(backup_id):
    from prime_backup.action.delete_backup_action import DeleteBackupAction

    _ensure_pb()
    result = DeleteBackupAction(int(backup_id)).run()
    return {"backupId": result.backup.id}


def _database_overview():
    from prime_backup.action.get_db_overview_action import GetDbOverviewAction

    _ensure_pb()
    return _jsonable(GetDbOverviewAction().run())


def _validate_backups():
    from prime_backup.action.validate_backups_action import ValidateBackupsAction

    _ensure_pb()
    result = ValidateBackupsAction().run()
    bad_backups = []
    for item in result.bad_backups[:100]:
        backup = getattr(item, "backup", None)
        bad_backups.append({
            "id": getattr(backup, "id", None),
            "comment": str(getattr(backup, "comment", "") or ""),
            "reason": str(getattr(item, "desc", "") or ""),
        })
    return {
        "total": int(result.total),
        "validated": int(result.validated),
        "ok": int(result.ok),
        "bad": int(result.bad),
        "badBackups": bad_backups,
        "badBackupsTruncated": int(result.bad) > len(bad_backups),
        "completedAt": _now_ms(),
    }


def _server_root():
    if _server is None:
        source = os.environ.get("PRIMEBACKUP_SOURCE_ROOT")
        if source:
            return pathlib.Path(source).resolve()
        raise RuntimeError("MCDReforged is not available")
    working_directory = _server.get_mcdr_config().get("working_directory")
    if not working_directory:
        raise RuntimeError("MCDReforged working_directory is not configured")
    return pathlib.Path(working_directory).resolve()


def _read_json_file(path, fallback):
    try:
        if path.is_file():
            return json.loads(path.read_text(encoding="utf8"))
    except Exception:
        traceback.print_exc()
    return fallback


def _write_json_file(path, data):
    tmp = path.with_suffix(path.suffix + ".primebackup.tmp")
    tmp.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf8")
    os.replace(tmp, path)


def _server_properties():
    path = _server_root() / "server.properties"
    result = {}
    if path.is_file():
        for line in path.read_text(encoding="utf8", errors="replace").splitlines():
            stripped = line.strip()
            if not stripped or stripped.startswith("#") or "=" not in stripped:
                continue
            key, value = stripped.split("=", 1)
            result[key] = value
    return result


def _set_server_property(key, value):
    path = _server_root() / "server.properties"
    lines = path.read_text(encoding="utf8", errors="replace").splitlines() if path.is_file() else []
    updated = False
    result = []
    for line in lines:
        if line.strip().startswith(f"{key}="):
            result.append(f"{key}={value}")
            updated = True
        else:
            result.append(line)
    if not updated:
        result.append(f"{key}={value}")
    tmp = path.with_suffix(path.suffix + ".primebackup.tmp")
    tmp.write_text("\n".join(result) + "\n", encoding="utf8")
    os.replace(tmp, path)


def _valid_player_name(player):
    return isinstance(player, str) and re.fullmatch(r"[A-Za-z0-9_]{1,16}", player) is not None


def _offline_uuid(player):
    digest = hashlib.md5(f"OfflinePlayer:{player}".encode("utf8")).digest()
    return str(uuid.UUID(bytes=digest, version=3))


def _normalize_uuid(value):
    try:
        return str(uuid.UUID(str(value)))
    except (ValueError, TypeError, AttributeError):
        return None


def _cached_profile(key):
    with _lock:
        entry = _profile_cache.get(key)
        if entry is None or entry[0] <= time.time():
            return None
        return entry[1]


def _cache_profile(key, profile, ttl):
    with _lock:
        _profile_cache[key] = (time.time() + ttl, profile)


def _fetch_mojang_profile(cache_key, url):
    cached = _cached_profile(cache_key)
    if cached is not None:
        return cached.get("profile") if cached.get("checked") else None
    profile = None
    request = urllib.request.Request(
        url,
        headers={"User-Agent": f"PrimeBackupPorting/{VERSION}"},
    )
    try:
        with urllib.request.urlopen(request, timeout=5) as response:
            payload = json.loads(response.read().decode("utf8"))
        profile = {
            "uuid": _normalize_uuid(payload.get("id")),
            "name": str(payload.get("name", "")),
            "source": "mojang",
            "checkedAt": int(time.time() * 1000),
        }
        if profile["uuid"] is None or not profile["name"]:
            profile = None
    except urllib.error.HTTPError:
        profile = None
    except Exception:
        profile = None
    _cache_profile(cache_key, {"checked": True, "profile": profile}, 600 if profile else 60)
    return profile


def _profile_by_name(player, fetch=False):
    key = f"name:{player.lower()}"
    if not fetch:
        cached = _cached_profile(key)
        return cached.get("profile") if cached and cached.get("checked") else None
    url = "https://api.mojang.com/users/profiles/minecraft/" + urllib.parse.quote(player)
    return _fetch_mojang_profile(key, url)


def _profile_by_uuid(player_uuid, fetch=False):
    normalized = _normalize_uuid(player_uuid)
    if normalized is None:
        return None
    key = f"uuid:{normalized}"
    if not fetch:
        cached = _cached_profile(key)
        return cached.get("profile") if cached and cached.get("checked") else None
    compact = normalized.replace("-", "")
    url = f"https://sessionserver.mojang.com/session/minecraft/profile/{compact}"
    return _fetch_mojang_profile(key, url)


def _identity_for(player, observed_uuid=None, stored_uuid=None, online_mode=True, fetch=False):
    effective_uuid = _normalize_uuid(observed_uuid) or _normalize_uuid(stored_uuid)
    profile = _profile_by_uuid(effective_uuid, fetch=fetch) if effective_uuid else None
    if profile is None and fetch:
        profile = _profile_by_name(player, fetch=True)
    if profile is not None:
        effective_uuid = effective_uuid or profile["uuid"]

    offline_uuid = _offline_uuid(player)
    name_matches = bool(profile and profile["name"].lower() == player.lower())
    uuid_matches = bool(
        profile
        and effective_uuid
        and _normalize_uuid(profile["uuid"]) == _normalize_uuid(effective_uuid)
    )
    if not online_mode:
        kind = "offline"
    elif effective_uuid and effective_uuid == offline_uuid:
        kind = "carpet_fake_or_offline"
    elif profile is not None and uuid_matches and name_matches:
        kind = "premium"
    elif profile is not None and uuid_matches:
        kind = "premium_name_changed"
    elif profile is not None and effective_uuid is None:
        kind = "premium_profile"
    else:
        kind = "unverified"

    return {
        "name": player,
        "uuid": effective_uuid,
        "offlineUuid": offline_uuid,
        "mojangName": profile["name"] if profile else None,
        "uuidMatches": uuid_matches,
        "nameMatches": name_matches,
        "onlineMode": bool(online_mode),
        "verified": kind in {"offline", "premium", "premium_name_changed", "premium_profile"},
        "possibleCarpet": kind == "carpet_fake_or_offline"
            or re.match(r"(?i)^(bot_|fake_|carpet_)", player) is not None,
        "kind": kind,
    }


def _set_online_mode(enabled):
    server_online = _server_online()
    _set_server_property("online-mode", "true" if enabled else "false")
    return {
        "accepted": True,
        "onlineMode": bool(enabled),
        "restartRequired": True,
        "serverRunning": server_online,
    }


def _server_command(command):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    if not _server.is_server_running():
        return 409, {"error": "server_offline", "message": "The Minecraft server must be running"}
    _server.execute(command)
    return 202, {"accepted": True, "command": command}


def _audit_path():
    return _server_root() / "config" / "primebackup" / "command-audit.sqlite3"


@contextlib.contextmanager
def _audit_db():
    path = _audit_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    with _audit_lock:
        connection = sqlite3.connect(path, timeout=3)
        try:
            connection.execute("PRAGMA journal_mode=WAL")
            connection.execute("""
                CREATE TABLE IF NOT EXISTS command_audit (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    timestamp_utc TEXT NOT NULL,
                    actor TEXT NOT NULL,
                    source TEXT NOT NULL,
                    category TEXT NOT NULL,
                    command TEXT NOT NULL,
                    dimension TEXT,
                    x REAL,
                    y REAL,
                    z REAL,
                    result TEXT NOT NULL,
                    metadata TEXT
                )
            """)
            connection.execute(
                "CREATE INDEX IF NOT EXISTS command_audit_time_idx ON command_audit(id DESC)"
            )
            yield connection
            connection.commit()
        finally:
            connection.close()


def _audit_category(command):
    value = command.strip().lower()
    if value.startswith("!!pb"):
        return "prime_backup"
    if value.startswith("!!mcdr") or value.startswith("!!help"):
        return "mcdr"
    if value.startswith("player:") or value.startswith("whitelist"):
        return "player_control"
    return "server"


def _audit_is_important(command):
    value = re.sub(r"^[/!]+", "", command.strip()).lower()
    if value.startswith("pb "):
        operation = value[3:].split(maxsplit=1)[0] if len(value) > 3 else ""
        return operation in {
            "abort", "back", "confirm", "crontab", "database", "delete",
            "delete_range", "export", "import", "make", "prune", "rename", "tag",
        }
    if value.startswith("mcdr "):
        operation = value[5:].split(maxsplit=1)[0] if len(value) > 5 else ""
        return operation in {
            "debug", "permission", "plugin", "reload", "server",
        }
    first = value.split(maxsplit=1)[0] if value else ""
    return first in {
        "ban", "ban-ip", "clear", "deop", "gamemode", "give", "kill",
        "op", "pardon", "pardon-ip", "save-all", "save-off", "save-on",
        "setblock", "stop", "summon", "teleport", "tp", "whitelist",
    }


def _position_for(actor):
    with _lock:
        return dict(_player_positions.get(str(actor).lower(), {}))


def _record_audit(command, *, actor, source, result="accepted", metadata=None, force=False):
    command = str(command or "").replace("\x00", "").strip()
    if not command or (not force and not _audit_is_important(command)):
        return
    actor = str(actor or "unknown")[:64]
    position = _position_for(actor)
    with _audit_db() as connection:
        connection.execute(
            """
            INSERT INTO command_audit(
                timestamp_utc, actor, source, category, command,
                dimension, x, y, z, result, metadata
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                datetime.now(timezone.utc).isoformat(timespec="milliseconds"),
                actor,
                str(source or "unknown")[:32],
                _audit_category(command),
                command[:1000],
                position.get("dimension"),
                position.get("x"),
                position.get("y"),
                position.get("z"),
                str(result or "unknown")[:64],
                json.dumps(metadata, ensure_ascii=False) if metadata else None,
            ),
        )
        connection.execute(
            """
            DELETE FROM command_audit
            WHERE id NOT IN (
                SELECT id FROM command_audit ORDER BY id DESC LIMIT ?
            )
            """,
            (_audit_max_rows,),
        )


def _audit_events(limit=200):
    safe_limit = max(1, min(int(limit), 1000))
    with _audit_db() as connection:
        total = connection.execute("SELECT COUNT(*) FROM command_audit").fetchone()[0]
        rows = connection.execute(
            """
            SELECT id, timestamp_utc, actor, source, category, command,
                   dimension, x, y, z, result, metadata
            FROM command_audit
            ORDER BY id DESC
            LIMIT ?
            """,
            (safe_limit,),
        ).fetchall()
    columns = [
        "id", "timestampUtc", "actor", "source", "category", "command",
        "dimension", "x", "y", "z", "result", "metadata",
    ]
    events = []
    for row in rows:
        event = dict(zip(columns, row))
        if event["metadata"]:
            with contextlib.suppress(Exception):
                event["metadata"] = json.loads(event["metadata"])
        events.append(event)
    return {"events": events, "total": total, "retention": _audit_max_rows}


def _update_client_metadata(body):
    players = body.get("players")
    if not isinstance(players, list):
        return 400, {"error": "players_list_required"}
    updated = {}
    for item in players[:256]:
        if not isinstance(item, dict):
            continue
        name = str(item.get("name", ""))
        if not _valid_player_name(name):
            continue
        try:
            updated[name.lower()] = {
                "name": name,
                "uuid": _normalize_uuid(item.get("uuid")),
                "dimension": str(item.get("dimension", ""))[:128] or None,
                "x": float(item["x"]),
                "y": float(item["y"]),
                "z": float(item["z"]),
            }
        except (KeyError, TypeError, ValueError, OverflowError):
            continue
    with _lock:
        _player_positions.clear()
        _player_positions.update(updated)
    return 200, {"accepted": True, "players": len(updated)}


def _players_snapshot():
    root = _server_root()
    whitelist = _read_json_file(root / "whitelist.json", [])
    ops = _read_json_file(root / "ops.json", [])
    banned = _read_json_file(root / "banned-players.json", [])
    properties = _server_properties()
    online_mode = properties.get("online-mode", "true").lower() == "true"

    def with_identity(entry):
        player = str(entry.get("name", ""))
        enriched = dict(entry)
        enriched["identity"] = _identity_for(
            player,
            stored_uuid=entry.get("uuid"),
            online_mode=online_mode,
            fetch=False,
        )
        return enriched

    online_names = sorted(_online_players)

    def online_identity(player):
        return _identity_for(
            player,
            observed_uuid=_online_player_uuids.get(player),
            online_mode=online_mode,
            fetch=True,
        )

    if online_names:
        with concurrent.futures.ThreadPoolExecutor(max_workers=min(4, len(online_names))) as executor:
            online_identities = list(executor.map(online_identity, online_names))
    else:
        online_identities = []
    return {
        "serverOnline": _server_online(),
        "mcdrOnline": _server is not None,
        "editable": _server is not None,
        "readOnly": _server is None,
        "online": sorted(_online_players),
        "onlineIdentities": online_identities,
        "onlineMode": online_mode,
        "whitelistEnabled": properties.get("white-list", "false").lower() == "true",
        "enforceWhitelist": properties.get("enforce-whitelist", "false").lower() == "true",
        "whitelist": sorted(
            (with_identity(entry) for entry in whitelist),
            key=lambda item: str(item.get("name", "")).lower(),
        ),
        "operators": sorted(
            (with_identity(entry) for entry in ops),
            key=lambda item: str(item.get("name", "")).lower(),
        ),
        "bannedPlayers": sorted(
            (with_identity(entry) for entry in banned),
            key=lambda item: str(item.get("name", "")).lower(),
        ),
        "onlineModeChangesRequireRestart": True,
        "permissions": _permission_snapshot(),
    }


def _verify_player(body):
    player = str(body.get("player", "")).strip()
    uuid_raw = str(body.get("uuid", "")).strip()
    player_uuid = _normalize_uuid(uuid_raw) if uuid_raw else None
    if uuid_raw and player_uuid is None:
        return 400, {"error": "invalid_uuid"}
    if player and not _valid_player_name(player):
        return 400, {"error": "invalid_player"}
    if not player and not player_uuid:
        return 400, {"error": "player_or_uuid_required"}
    properties = _server_properties()
    online_mode = properties.get("online-mode", "true").lower() == "true"
    profile = _profile_by_uuid(player_uuid, fetch=True) if player_uuid else None
    if profile is None and player:
        profile = _profile_by_name(player, fetch=True)
    identity_name = player or (profile["name"] if profile else player_uuid)
    identity = _identity_for(
        identity_name,
        observed_uuid=player_uuid,
        online_mode=online_mode,
        fetch=True,
    )
    return 200, {
        "accepted": True,
        "profile": profile,
        "identity": identity,
        "pairMatches": bool(player and profile and profile["name"].lower() == player.lower()),
        "uuidMatches": bool(player_uuid and profile and _normalize_uuid(profile["uuid"]) == player_uuid),
    }


def _player_action(body):
    action = str(body.get("action", ""))
    player = str(body.get("player", ""))
    if not _valid_player_name(player):
        return 400, {"error": "invalid_player"}
    expected_uuid_raw = str(body.get("uuid", "")).strip()
    expected_uuid = _normalize_uuid(expected_uuid_raw) if expected_uuid_raw else None
    if expected_uuid_raw and expected_uuid is None:
        return 400, {"error": "invalid_uuid"}
    properties = _server_properties()
    online_mode = properties.get("online-mode", "true").lower() == "true"
    if online_mode and expected_uuid:
        profile = _profile_by_uuid(expected_uuid, fetch=True)
        if profile is None:
            return 404, {"error": "profile_not_found", "uuid": expected_uuid}
        if profile["name"].lower() != player.lower():
            return 409, {
                "error": "profile_name_mismatch",
                "profile": profile,
                "message": "The supplied UUID currently belongs to a different Minecraft name",
            }
    if action == "gamemode":
        value = str(body.get("value", "survival"))
        if value not in {"survival", "creative", "adventure", "spectator"}:
            return 400, {"error": "invalid_gamemode"}
        return _server_command(f"gamemode {value} {player}")
    if action == "teleport":
        target = str(body.get("target", ""))
        if not _valid_player_name(target):
            return 400, {"error": "invalid_target"}
        return _server_command(f"tp {player} {target}")
    if action == "whitelist_add" and not _server_online():
        return _add_whitelist_entry(player, expected_uuid)
    command_map = {
        "kick": f"kick {player}",
        "op": f"op {player}",
        "deop": f"deop {player}",
        "ban": f"ban {player}",
        "pardon": f"pardon {player}",
        "clear": f"clear {player}",
        "kill": f"kill {player}",
        "whitelist_add": f"whitelist add {player}",
        "whitelist_remove": f"whitelist remove {player}",
    }
    command = command_map.get(action)
    if command is None:
        return 400, {"error": "invalid_action"}
    if not _server_online() and action in {"whitelist_remove", "deop", "pardon"}:
        root = _server_root()
        file_name = {
            "whitelist_remove": "whitelist.json",
            "deop": "ops.json",
            "pardon": "banned-players.json",
        }[action]
        path = root / file_name
        entries = _read_json_file(path, [])
        filtered = [entry for entry in entries if str(entry.get("name", "")).lower() != player.lower()]
        if len(filtered) == len(entries):
            return 404, {"error": "player_not_found"}
        _write_json_file(path, filtered)
        return 200, {"accepted": True, "offlineEdit": True, "file": file_name}
    if action == "ban":
        reason = str(body.get("reason", "")).replace("\r", " ").replace("\n", " ").strip()
        if reason:
            command += " " + reason[:200]
    if action == "kick":
        reason = str(body.get("reason", "")).replace("\r", " ").replace("\n", " ").strip()
        if reason:
            command += " " + reason[:200]
    return _server_command(command)


def _add_whitelist_entry(player, expected_uuid=None):
    root = _server_root()
    properties = _server_properties()
    online_mode = properties.get("online-mode", "true").lower() == "true"
    player_uuid = None
    if not online_mode:
        player_uuid = uuid.UUID(_offline_uuid(player))
    else:
        url = "https://api.mojang.com/users/profiles/minecraft/" + urllib.parse.quote(player)
        try:
            request = urllib.request.Request(url, headers={"User-Agent": "PrimeBackupPorting/0.7.8"})
            with urllib.request.urlopen(request, timeout=8) as response:
                payload = json.loads(response.read().decode("utf8"))
            player_uuid = uuid.UUID(str(payload["id"]))
        except Exception as error:
            return 404, {
                "error": "player_profile_not_found",
                "message": f"Could not resolve the online-mode profile for {player}: {error}",
            }
    if expected_uuid and str(player_uuid) != str(_normalize_uuid(expected_uuid)):
        return 409, {
            "error": "uuid_mismatch",
            "expectedUuid": _normalize_uuid(expected_uuid),
            "actualUuid": str(player_uuid),
        }
    path = root / "whitelist.json"
    entries = _read_json_file(path, [])
    if any(
        str(entry.get("name", "")).lower() == player.lower()
        or _normalize_uuid(entry.get("uuid")) == str(player_uuid)
        for entry in entries
    ):
        existing = next(
            (
                entry for entry in entries
                if str(entry.get("name", "")).lower() == player.lower()
                or _normalize_uuid(entry.get("uuid")) == str(player_uuid)
            ),
            None,
        )
        if existing and str(existing.get("name", "")).lower() != player.lower():
            return 409, {
                "error": "uuid_already_whitelisted",
                "existingName": existing.get("name"),
                "uuid": str(player_uuid),
            }
        return 200, {"accepted": True, "alreadyPresent": True, "player": player}
    entries.append({"name": player, "uuid": str(player_uuid)})
    entries.sort(key=lambda entry: str(entry.get("name", "")).lower())
    _write_json_file(path, entries)
    return 200, {
        "accepted": True,
        "offlineEdit": True,
        "player": player,
        "uuid": str(player_uuid),
    }


def _grant_local_admin(body):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    player = str(body.get("player", ""))
    if not _valid_player_name(player):
        return 400, {"error": "invalid_player"}
    _server.set_permission_level(player, "owner")
    if _server_online():
        _server.execute(f"op {player}")
    return 200, {
        "accepted": True,
        "player": player,
        "mcdrPermission": "owner",
        "minecraftOp": _server_online(),
    }


def _toggle_whitelist(enabled):
    if _server_online():
        return _server_command("whitelist on" if enabled else "whitelist off")
    _set_server_property("white-list", "true" if enabled else "false")
    return 200, {"accepted": True, "whitelistEnabled": bool(enabled), "offlineEdit": True}


def _permission_snapshot():
    if _server is None:
        return {
            "defaultLevel": "user",
            "levels": [],
            "editable": False,
            "readOnly": True,
            "mcdrOnline": False,
        }
    manager = _server._mcdr_server.permission_manager
    from mcdreforged.permission.permission_level import PermissionLevel

    levels = []
    for item in PermissionLevel.INSTANCES:
        levels.append({
            "name": item.name,
            "level": item.level,
            "players": sorted(manager.get_permission_group_list(item.name)),
        })
    return {
        "defaultLevel": manager.get_default_permission_level(),
        "levels": levels,
        "editable": True,
        "readOnly": False,
        "mcdrOnline": True,
    }


def _permission_action(body):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    from mcdreforged.permission.permission_level import PermissionLevel

    action = str(body.get("action", ""))
    if action == "reload":
        _server.reload_permission_file()
        return 200, {"accepted": True}
    if action == "setdefault":
        level = PermissionLevel.get_level(str(body.get("level", "")))
        if level is None:
            return 400, {"error": "invalid_permission_level"}
        _server._mcdr_server.permission_manager.set_default_permission_level(level)
        return 200, {"accepted": True, "defaultLevel": level.name}
    player = str(body.get("player", ""))
    if not _valid_player_name(player):
        return 400, {"error": "invalid_player"}
    if action == "remove":
        _server._mcdr_server.permission_manager.remove_player(player)
        return 200, {"accepted": True, "player": player}
    if action == "set":
        level = PermissionLevel.get_level(str(body.get("level", "")))
        if level is None:
            return 400, {"error": "invalid_permission_level"}
        _server.set_permission_level(player, level.name)
        return 200, {"accepted": True, "level": level.name, "player": player}
    return 400, {"error": "invalid_action"}


def _mcdr_config_snapshot():
    if _server is None:
        return {}
    config = dict(_server.get_mcdr_config())
    config.pop("start_command", None)
    config.pop("environment", None)
    rcon = dict(config.get("rcon") or {})
    if rcon.get("password"):
        rcon["password"] = "********"
    config["rcon"] = rcon
    for key in ("http_proxy", "https_proxy"):
        if config.get(key):
            config[key] = "configured"
    return config


def _update_mcdr_config(body):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    changes = {}
    allowed = {
        "language", "handler", "encoding", "decoding", "environment_inherit",
        "check_update", "advanced_console", "telemetry", "disable_console_thread",
        "disable_console_color", "watchdog_threshold", "handler_detection",
        "write_server_output_to_log_file",
        "plugin_directories", "catalogue_meta_cache_ttl",
        "catalogue_meta_fetch_timeout", "catalogue_meta_url",
        "plugin_download_url", "plugin_download_timeout",
        "plugin_pip_install_extra_args", "custom_handlers",
        "custom_info_reactors",
    }
    for key, value in body.items():
        if key in allowed:
            changes[key] = value
    for key in ("enable", "address", "port", "password"):
        if f"rcon.{key}" in body:
            value = body[f"rcon.{key}"]
            if key == "password" and value == "********":
                continue
            changes[f"rcon.{key}"] = value
    debug_names = {
        "all", "mcdr", "process", "handler", "reactor", "plugin",
        "permission", "command", "task_executor", "telemetry",
    }
    debug_updates = {}
    nested_debug = body.get("debug")
    if isinstance(nested_debug, dict):
        for debug_name in debug_names:
            if debug_name in nested_debug:
                debug_updates[debug_name] = bool(nested_debug[debug_name])
    for key, value in body.items():
        if key.startswith("debug."):
            debug_name = key.split(".", 1)[1]
            if debug_name in debug_names:
                debug_updates[debug_name] = bool(value)
    if debug_updates:
        current_debug = dict((_server.get_mcdr_config() or {}).get("debug") or {})
        current_debug.update(debug_updates)
        changes["debug"] = current_debug
    for key in ("language", "handler", "encoding", "decoding"):
        if key in changes and not str(changes[key] or "").strip():
            return 400, {"error": "invalid_mcdr_config", "message": f"{key} 不能为空"}
    for key in ("plugin_directories", "custom_handlers", "custom_info_reactors"):
        if key not in changes:
            continue
        value = changes[key]
        if value is None and key != "plugin_directories":
            continue
        if not isinstance(value, list):
            return 400, {"error": "invalid_mcdr_config", "message": f"{key} 必须是列表"}
        cleaned = []
        for item in value:
            text = str(item or "").strip()
            if not text:
                continue
            if len(text) > 256 or "\r" in text or "\n" in text or "\0" in text:
                return 400, {"error": "invalid_mcdr_config", "message": f"{key} 包含无效条目"}
            if key == "plugin_directories":
                path = pathlib.PurePath(text)
                if path.is_absolute() or ".." in path.parts:
                    return 400, {
                        "error": "invalid_mcdr_config",
                        "message": "plugin_directories 只能填写插件目录下的相对路径，不能包含 ..",
                    }
            cleaned.append(text)
        if key == "plugin_directories" and not cleaned:
            return 400, {"error": "invalid_mcdr_config", "message": "plugin_directories 至少需要一个目录"}
        changes[key] = cleaned or None
    for key, minimum, maximum in (
        ("catalogue_meta_cache_ttl", 0, 604800),
        ("catalogue_meta_fetch_timeout", 0.1, 300),
        ("plugin_download_timeout", 0.1, 300),
    ):
        if key not in changes:
            continue
        try:
            number = float(changes[key])
        except (TypeError, ValueError):
            return 400, {"error": "invalid_mcdr_config", "message": f"{key} 必须为数字"}
        if not minimum <= number <= maximum:
            return 400, {
                "error": "invalid_mcdr_config",
                "message": f"{key} 必须在 {minimum}-{maximum} 之间",
            }
        changes[key] = int(number) if key == "catalogue_meta_cache_ttl" else number
    for key in ("catalogue_meta_url", "plugin_download_url"):
        if key not in changes:
            continue
        value = str(changes[key] or "").strip()
        if not value:
            changes[key] = None
        elif not _safe_http_url(value):
            return 400, {"error": "invalid_mcdr_config", "message": f"{key} 必须是 http 或 https 地址"}
        else:
            changes[key] = value
    if "plugin_pip_install_extra_args" in changes:
        value = str(changes["plugin_pip_install_extra_args"] or "").strip()
        if len(value) > 2048 or "\r" in value or "\n" in value or "\0" in value:
            return 400, {
                "error": "invalid_mcdr_config",
                "message": "plugin_pip_install_extra_args 长度超限或包含换行",
            }
        changes["plugin_pip_install_extra_args"] = value or None
    if "watchdog_threshold" in changes:
        try:
            threshold = float(changes["watchdog_threshold"])
        except (TypeError, ValueError):
            return 400, {"error": "invalid_mcdr_config", "message": "watchdog_threshold 必须为数字"}
        if threshold < 0:
            return 400, {"error": "invalid_mcdr_config", "message": "watchdog_threshold 不能小于 0"}
        changes["watchdog_threshold"] = int(threshold) if threshold.is_integer() else threshold
    if "rcon.port" in changes:
        try:
            rcon_port = int(changes["rcon.port"])
        except (TypeError, ValueError):
            return 400, {"error": "invalid_mcdr_config", "message": "RCON 端口必须为整数"}
        if rcon_port < 1 or rcon_port > 65535:
            return 400, {"error": "invalid_mcdr_config", "message": "RCON 端口必须在 1-65535 之间"}
        changes["rcon.port"] = rcon_port
    if "rcon.enable" in changes and changes["rcon.enable"] and not str(changes.get("rcon.address", "")).strip():
        return 400, {"error": "invalid_mcdr_config", "message": "启用 RCON 时地址不能为空"}
    if not changes:
        return 400, {"error": "no_supported_changes"}
    _server.modify_mcdr_config(changes)
    return 200, {"accepted": True, "changes": changes}


def _plugins_snapshot():
    if _server is None:
        return {"loaded": [], "disabled": [], "unloaded": []}
    loaded = _plugin_list()
    for plugin in loaded:
        plugin["state"] = "loaded"
    disabled = [{
        "file": path,
        "name": pathlib.Path(path).name,
        "state": "disabled",
    } for path in _server.get_disabled_plugin_list()]
    unloaded = [{
        "file": path,
        "name": pathlib.Path(path).name,
        "state": "unloaded",
    } for path in _server.get_unloaded_plugin_list()]
    return {"loaded": loaded, "disabled": disabled, "unloaded": unloaded}


def _plugin_freeze_list():
    if _server is None:
        return 409, {"error": "mcdr_required"}
    from mcdreforged.plugin.type.packed_plugin import PackedPlugin

    manager = _server._mcdr_server.plugin_manager
    items = []
    lines = []
    for plugin in manager.get_regular_plugins():
        try:
            plugin_id = str(plugin.get_id())
            version = str(plugin.get_version())
        except Exception:
            continue
        digest = None
        if isinstance(plugin, PackedPlugin):
            try:
                digest = "sha256:" + str(plugin.get_file_sha256())
            except Exception:
                digest = None
        line = f"{plugin_id}=={version}" + (f"@{digest}" if digest else "")
        lines.append(line)
        items.append({
            "id": plugin_id,
            "version": version,
            "sha256": digest,
            "line": line,
        })
    items.sort(key=lambda item: item["id"].lower())
    return 200, {
        "items": items,
        "count": len(items),
        "text": "\n".join(item["line"] for item in items),
    }


def _plugin_action(body):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    action = str(body.get("action", ""))
    plugin_id = str(body.get("id", ""))
    file_path = str(body.get("file", ""))

    def schedule(function):
        _server.schedule_task(function)

    if action == "reloadall":
        schedule(_server.refresh_all_plugins)
    elif action == "reload":
        schedule(lambda: _server.reload_plugin(plugin_id))
    elif action == "unload":
        schedule(lambda: _server.unload_plugin(plugin_id))
    elif action == "disable":
        schedule(lambda: _server.disable_plugin(plugin_id))
    elif action == "load":
        schedule(lambda: _server.load_plugin(file_path))
    elif action == "enable":
        schedule(lambda: _server.enable_plugin(file_path))
    else:
        return 400, {"error": "invalid_action"}
    return 202, {"accepted": True}


_MCDR_COMMAND_HINTS = {
    "!!MCDR": "MCDR 主控制命令入口",
    "!!help": "查看 MCDR 命令树与帮助",
    "!!MCDR status": "查看 MCDR 与服务端运行状态",
    "!!MCDR confirm": "确认 MCDR 挂起操作",
    "!!MCDR abort": "取消 MCDR 挂起操作",
    "!!MCDR checkupdate": "检查 MCDR 核心更新",
    "!!MCDR cu": "检查 MCDR 核心更新",
    "!!MCDR permission": "管理 MCDR 权限数据库",
    "!!MCDR perm": "管理 MCDR 权限数据库",
    "!!MCDR permission list": "列出玩家权限等级",
    "!!MCDR permission query": "查询玩家或命令源权限等级",
    "!!MCDR permission q": "查询玩家或命令源权限等级",
    "!!MCDR permission set": "设置玩家权限等级",
    "!!MCDR permission remove": "移除玩家权限记录",
    "!!MCDR permission rm": "移除玩家权限记录",
    "!!MCDR permission remove_player": "移除玩家权限记录",
    "!!MCDR permission setdefault": "设置默认权限等级",
    "!!MCDR permission setd": "设置默认权限等级",
    "!!MCDR plugin": "管理 MCDR 插件生命周期",
    "!!MCDR plg": "管理 MCDR 插件生命周期",
    "!!MCDR plugin list": "列出已加载插件",
    "!!MCDR plugin info": "查看插件详细信息",
    "!!MCDR plugin load": "加载未加载的插件",
    "!!MCDR plugin enable": "启用已禁用插件",
    "!!MCDR plugin reload": "重载指定插件",
    "!!MCDR plugin unload": "卸载指定插件",
    "!!MCDR plugin disable": "禁用指定插件",
    "!!MCDR plugin reloadall": "重载全部已加载插件",
    "!!MCDR plugin ra": "重载全部已加载插件",
    "!!MCDR plugin browse": "浏览插件目录",
    "!!MCDR plugin install": "安装插件并解析依赖",
    "!!MCDR plugin checkupdate": "检查已安装插件更新",
    "!!MCDR plugin cu": "检查已安装插件更新",
    "!!MCDR plugin refreshmeta": "刷新插件目录元数据",
    "!!MCDR plugin freeze": "输出插件依赖冻结清单",
    "!!MCDR preference": "查看或修改 MCDR 偏好",
    "!!MCDR pref": "查看或修改 MCDR 偏好",
    "!!MCDR preference list": "列出可用 MCDR 偏好",
    "!!MCDR preference language": "查看或设置 MCDR 语言偏好",
    "!!MCDR reload": "重载 MCDR 配置、权限或插件",
    "!!MCDR r": "重载 MCDR 配置、权限或插件",
    "!!MCDR reload config": "重载 config.yml",
    "!!MCDR reload permission": "重载 permission.yml",
    "!!MCDR reload plugin": "重载发生变化的插件",
    "!!MCDR reload all": "重载配置、权限和变化插件",
    "!!MCDR server": "控制 Minecraft 服务端生命周期",
    "!!MCDR server start": "启动 Minecraft 服务端",
    "!!MCDR server stop": "停止 Minecraft 并保持 MCDR 运行",
    "!!MCDR server stop_exit": "停止 Minecraft 并退出 MCDR",
    "!!MCDR server exit": "退出 MCDR",
    "!!MCDR server restart": "重启 Minecraft 服务端",
    "!!MCDR server kill": "强制结束 Minecraft 进程树",
    "!!MCDR debug": "MCDR 调试与诊断工具",
    "!!MCDR debug thread_dump": "导出线程堆栈",
    "!!MCDR debug command_dump": "导出 MCDR 命令树",
    "!!MCDR debug translation": "查询或导出翻译文本",
}
_PRIMEBACKUP_COMMAND_HINTS = {
    "!!pb": "Prime Backup 备份管理入口",
    "!!pb help": "查看 Prime Backup 命令帮助",
    "!!pb list": "列出所有备份快照",
    "!!pb make": "创建新的备份快照",
    "!!pb show": "查看指定备份的详细信息",
    "!!pb rename": "重命名指定备份",
    "!!pb delete": "删除指定备份快照",
    "!!pb delete_range": "批量删除一段备份 ID",
    "!!pb prune": "按保留策略清理旧备份",
    "!!pb diff": "比较两个备份的文件差异",
    "!!pb crontab": "查看或管理定时备份任务",
    "!!pb database": "数据库统计、清理与验证",
    "!!pb database overview": "查看 Prime Backup 数据库概览",
    "!!pb database inspect": "检查数据库中的对象记录",
    "!!pb database validate": "验证备份与数据库对象完整性",
    "!!pb database vacuum": "整理 SQLite 数据库文件",
    "!!pb database prune": "清理数据库中的孤立对象",
    "!!pb database compact_packs": "合并与压缩存储 pack",
    "!!pb database migrate_compress_method": "迁移备份压缩方式",
    "!!pb database migrate_hash_method": "迁移备份哈希方式",
    "!!pb database reassign_backup_id": "重新分配备份编号",
    "!!pb database delete": "删除数据库中的指定文件记录",
    "!!pb confirm": "确认挂起的敏感备份操作",
    "!!pb abort": "取消等待确认的备份操作",
    "!!pb back": "将世界回滚到指定备份",
    "!!pb export": "导出指定备份",
    "!!pb import": "导入外部备份",
    "!!pb tag": "查看或修改备份标签",
    "!!pb tag protected": "查看或设置备份保护标签",
    "!!pb tag retention": "查看或设置备份保留策略",
    "!!pb tag comment": "查看或设置备份备注标签",
}


_MCDR_CATALOG_OWNER = {
    "category": "mcdr",
    "owner": "MCDR 核心",
    "pluginId": "mcdreforged",
    "pluginName": "MCDReforged",
}
_PRIMEBACKUP_CATALOG_OWNER = {
    "category": "prime_backup",
    "owner": "Prime Backup",
    "pluginId": "prime_backup",
    "pluginName": "Prime Backup",
}
_MINECRAFT_CATALOG_OWNER = {
    "category": "minecraft",
    "owner": "Minecraft 服务端",
    "pluginId": "minecraft",
    "pluginName": "Minecraft Server",
}


def _plugin_id(plugin):
    try:
        return str(plugin.get_id() or "")
    except Exception:
        return ""


def _plugin_display_name(plugin, plugin_id):
    try:
        metadata = plugin.get_metadata()
        name = str(getattr(metadata, "name", "") or "").strip()
        if name:
            return name
    except Exception:
        pass
    try:
        name = str(plugin.get_meta_name() or "").strip()
        if name:
            return name
    except Exception:
        pass
    return plugin_id or "未知插件"


def _plugin_description(plugin):
    try:
        metadata = plugin.get_metadata()
    except Exception:
        return ""
    description = ""
    get_description = getattr(metadata, "get_description", None)
    if callable(get_description):
        for language in ("zh_cn", "en_us", None):
            try:
                description = str(get_description(language) or "").strip()
            except Exception:
                description = ""
            if description:
                break
    if not description:
        description = str(getattr(metadata, "description", "") or "").strip()
    description = re.sub(r"\u00a7[0-9a-fk-or]", "", description, flags=re.IGNORECASE)
    return " ".join(description.split())[:240]


def _active_plugin_ids():
    if _server is None:
        return set()
    plugin_manager = getattr(getattr(_server, "_mcdr_server", None), "plugin_manager", None)
    plugins = None
    getter = getattr(plugin_manager, "get_all_plugins", None)
    if callable(getter):
        try:
            plugins = list(getter())
        except Exception:
            plugins = None
    if plugins is None:
        try:
            return {str(item) for item in _server.get_plugin_list() if item}
        except Exception:
            return set()
    active = set()
    for plugin in plugins:
        state = getattr(plugin, "state", None)
        state_name = str(getattr(state, "name", "") or "")
        if state_name and state_name != "READY":
            continue
        plugin_id = _plugin_id(plugin)
        if plugin_id:
            active.add(plugin_id)
    return active


def _plugin_help_lookup(active_plugin_ids):
    plugin_manager = getattr(getattr(_server, "_mcdr_server", None), "plugin_manager", None)
    registry_storage = getattr(plugin_manager, "registry_storage", None)
    messages = getattr(registry_storage, "help_messages", None) or []
    lookup = {}
    for message in messages:
        plugin_id = _plugin_id(getattr(message, "plugin", None))
        if plugin_id and plugin_id not in active_plugin_ids:
            continue
        prefix = str(getattr(message, "prefix", "") or "").strip()
        if not prefix:
            continue
        try:
            text = str(getattr(message, "message", "") or "").strip()
        except Exception:
            text = ""
        if text:
            text = re.sub(r"\u00a7[0-9a-fk-or]", "", text, flags=re.IGNORECASE).strip()
            lookup[(plugin_id, prefix)] = text
            lookup.setdefault(("", prefix), text)
    return lookup


def _owner_for_plugin(plugin):
    plugin_id = _plugin_id(plugin)
    plugin_name = _plugin_display_name(plugin, plugin_id)
    if plugin_id in {"mcdr", "mcdreforged"}:
        return dict(_MCDR_CATALOG_OWNER)
    if plugin_id == "prime_backup":
        return {
            **_PRIMEBACKUP_CATALOG_OWNER,
            "pluginName": plugin_name,
        }
    return {
        "category": "plugin",
        "owner": plugin_name,
        "pluginId": plugin_id,
        "pluginName": plugin_name,
        "pluginDescription": _plugin_description(plugin),
    }


def _command_owner(holders, root, active_plugin_ids=None):
    owners = []
    seen_plugins = set()
    for holder in holders:
        plugin = getattr(holder, "plugin", None)
        if plugin is None:
            continue
        plugin_id = _plugin_id(plugin)
        if active_plugin_ids is not None and plugin_id not in active_plugin_ids:
            continue
        identity = id(plugin) if plugin_id == "" else plugin_id
        if identity in seen_plugins:
            continue
        seen_plugins.add(identity)
        owners.append(_owner_for_plugin(plugin))
    if not owners:
        return None
    if root == "!!help":
        return dict(_MCDR_CATALOG_OWNER)
    if len(owners) == 1:
        return owners[0]
    if all(owner.get("category") == "mcdr" for owner in owners):
        return dict(_MCDR_CATALOG_OWNER)
    plugin_names = []
    plugin_ids = []
    for owner in owners:
        name = str(owner.get("pluginName") or owner.get("owner") or "未知插件")
        plugin_name_id = str(owner.get("pluginId") or "")
        if name not in plugin_names:
            plugin_names.append(name)
        if plugin_name_id and plugin_name_id not in plugin_ids:
            plugin_ids.append(plugin_name_id)
    display_names = "、".join(plugin_names)
    return {
        "category": "plugin",
        "owner": display_names,
        "pluginId": "multiple:" + ",".join(plugin_ids),
        "pluginName": display_names,
    }


def _command_hint(command, owner, root_help=""):
    normalized = " ".join(str(command or "").split())
    category = owner.get("category")
    if category == "mcdr":
        tokens = normalized.split(" ")
        if len(tokens) >= 2 and tokens[0] == "!!MCDR":
            aliases = {
                "plg": "plugin",
                "perm": "permission",
                "pref": "preference",
                "r": "reload",
                "cu": "checkupdate",
            }
            tokens[1] = aliases.get(tokens[1], tokens[1])
            if len(tokens) >= 3 and tokens[1] == "plugin" and tokens[2] == "cu":
                tokens[2] = "checkupdate"
            if len(tokens) >= 3 and tokens[1] == "reload":
                tokens[2] = {"cfg": "config", "perm": "permission", "plg": "plugin"}.get(
                    tokens[2],
                    tokens[2],
                )
            normalized = " ".join(tokens)
    hints = (
        _PRIMEBACKUP_COMMAND_HINTS
        if category == "prime_backup"
        else _MCDR_COMMAND_HINTS
        if category == "mcdr"
        else {}
    )
    for prefix in sorted(hints.keys(), key=len, reverse=True):
        if normalized == prefix or normalized.startswith(prefix + " "):
            return hints[prefix]
    if category == "mcdr":
        return "MCDR 核心管理命令"
    if category == "prime_backup":
        return "Prime Backup 备份管理命令"
    if root_help:
        return root_help
    plugin_description = str(owner.get("pluginDescription") or "").strip()
    if plugin_description:
        return plugin_description
    return f"{owner.get('owner', '插件')} 插件注册的命令"


def _dynamic_command_catalog(
    root_entries,
    help_lookup=None,
    *,
    max_depth=4,
    max_items=600,
):
    help_lookup = help_lookup or {}
    queue = [
        (root, getattr(holder, "node", None), 0, owner, root, [])
        for root, holder, owner in sorted(
            root_entries,
            key=lambda entry: (entry[0].lower(), entry[2].get("owner", "").lower()),
        )
    ]
    seen = set()
    commands = []
    while queue and len(commands) < max_items:
        root, node, depth, owner, current, aliases = queue.pop(0)
        current = " ".join(str(current or "").split())
        if not current or current in seen:
            continue
        seen.add(current)
        root_help = help_lookup.get((owner.get("pluginId"), root)) or help_lookup.get(("", root), "")
        command_item = {
            "command": current,
            "description": _command_hint(current, owner, root_help if current == root else ""),
            "category": owner.get("category", "plugin"),
            "owner": owner.get("owner", "未知插件"),
            "pluginId": owner.get("pluginId", ""),
            "pluginName": owner.get("pluginName", ""),
        }
        if aliases:
            command_item["aliases"] = aliases
        commands.append(command_item)
        if depth >= max_depth or node is None:
            continue
        is_argument_node = callable(getattr(node, "get_name", None))
        target = node if is_argument_node else (getattr(node, "_redirect_node", None) or node)
        literal_children = getattr(target, "_children_literal", None) or {}
        seen_child_nodes = set()
        for literal, child_nodes in literal_children.items():
            segment = str(literal or "").strip()
            if not segment or segment.startswith("-") or any(character.isspace() for character in segment):
                continue
            for child_node in child_nodes or []:
                identity = id(child_node)
                if identity in seen_child_nodes:
                    continue
                seen_child_nodes.add(identity)
                literals = getattr(child_node, "literals", None)
                valid_literals = [
                    str(value).strip()
                    for value in (literals or [segment])
                    if str(value).strip()
                    and not str(value).strip().startswith("-")
                    and not any(character.isspace() for character in str(value).strip())
                ]
                if not valid_literals:
                    continue
                canonical = max(valid_literals, key=lambda value: (len(value), value))
                child_aliases = sorted(set(valid_literals) - {canonical})
                queue.append((
                    root,
                    child_node,
                    depth + 1,
                    owner,
                    f"{current} {canonical}",
                    child_aliases,
                ))
        argument_children = getattr(target, "_children", None) or []
        for child_node in argument_children:
            get_usage = getattr(child_node, "_get_usage", None)
            if not callable(get_usage):
                continue
            try:
                usage = str(get_usage() or "").strip()
            except Exception:
                usage = ""
            if not usage or usage.startswith("-"):
                continue
            queue.append((root, child_node, depth + 1, owner, f"{current} {usage}", []))
    return commands


def _command_catalog():
    roots = set()
    root_entries = []
    dynamic_commands = []
    if _server is not None:
        manager = _server._mcdr_server.command_manager
        active_plugin_ids = _active_plugin_ids()
        seen_root_nodes = set()
        for root, holders in manager.root_nodes.items():
            for holder in holders:
                owner = _command_owner([holder], root, active_plugin_ids)
                if owner is None:
                    continue
                roots.add(root)
                node = getattr(holder, "node", None)
                identity = (id(node) if node is not None else root, owner.get("pluginId", ""))
                if identity in seen_root_nodes:
                    continue
                seen_root_nodes.add(identity)
                literals = getattr(node, "literals", None)
                root_candidates = [
                    str(value).strip()
                    for value in (literals or [root])
                    if str(value).strip()
                ]
                canonical_root = max(root_candidates, key=lambda value: (len(value), value))
                root_entries.append((canonical_root, holder, owner))
        help_lookup = _plugin_help_lookup(active_plugin_ids)
        dynamic_commands = _dynamic_command_catalog(
            root_entries,
            help_lookup,
        )
    return {
        "mcdrRoots": sorted(roots),
        "dynamicCommands": dynamic_commands,
        "builtinMcDrCommands": [{
            **item,
            **_MCDR_CATALOG_OWNER,
        } for item in [
            {"command": "!!MCDR status", "description": "MCDR 运行状态"},
            {"command": "!!MCDR checkupdate", "description": "检查 MCDR 更新"},
            {"command": "!!MCDR permission list", "description": "权限列表"},
            {"command": "!!MCDR permission query <player>", "description": "查询玩家权限"},
            {"command": "!!MCDR permission set <player> <level>", "description": "设置玩家权限"},
            {"command": "!!MCDR permission remove <player>", "description": "移除玩家权限记录"},
            {"command": "!!MCDR permission setdefault <level>", "description": "设置默认权限等级"},
            {"command": "!!MCDR plugin list", "description": "插件列表"},
            {"command": "!!MCDR plugin info <id>", "description": "插件详细信息"},
            {"command": "!!MCDR plugin load <file>", "description": "加载未加载插件"},
            {"command": "!!MCDR plugin enable <file>", "description": "启用已禁用插件"},
            {"command": "!!MCDR plugin reload <id>", "description": "重载指定插件"},
            {"command": "!!MCDR plugin unload <id>", "description": "卸载指定插件"},
            {"command": "!!MCDR plugin disable <id>", "description": "禁用指定插件"},
            {"command": "!!MCDR plugin reloadall", "description": "重载全部已加载插件"},
            {"command": "!!MCDR plugin checkupdate", "description": "检查插件更新"},
            {"command": "!!MCDR plugin refreshmeta", "description": "刷新插件元数据"},
            {"command": "!!MCDR plugin freeze -a", "description": "生成全部插件冻结清单"},
            {"command": "!!MCDR reload config", "description": "重载 MCDR 配置"},
            {"command": "!!MCDR reload permission", "description": "重载权限文件"},
            {"command": "!!MCDR reload plugin", "description": "重载发生变化的插件"},
            {"command": "!!MCDR reload all", "description": "重载配置、权限和插件"},
            {"command": "!!MCDR debug thread_dump --name-only", "description": "线程摘要"},
            {"command": "!!MCDR debug command_dump all", "description": "MCDR 命令树"},
            {"command": "!!MCDR preference list", "description": "偏好设置"},
            {"command": "!!MCDR server start", "description": "启动 Minecraft 服务器"},
            {"command": "!!MCDR server stop", "description": "停止 Minecraft 但保持 MCDR 运行"},
            {"command": "!!MCDR server stop_exit", "description": "停止 Minecraft 并退出 MCDR"},
            {"command": "!!MCDR server restart", "description": "重启 Minecraft 服务器"},
            {"command": "!!MCDR server kill", "description": "强制结束 Minecraft 进程树"},
        ]],
        "serverCommands": [{
            **item,
            **_MINECRAFT_CATALOG_OWNER,
        } for item in [
            {"command": "list", "description": "在线玩家"},
            {"command": "help", "description": "Minecraft 原版命令帮助"},
            {"command": "whitelist list", "description": "白名单列表"},
            {"command": "whitelist add <player>", "description": "添加白名单"},
            {"command": "whitelist remove <player>", "description": "移除白名单"},
            {"command": "whitelist on", "description": "启用白名单"},
            {"command": "whitelist off", "description": "关闭白名单"},
            {"command": "op <player>", "description": "授予 OP"},
            {"command": "deop <player>", "description": "撤销 OP"},
            {"command": "kick <player> [reason]", "description": "踢出玩家"},
            {"command": "ban <player> [reason]", "description": "封禁玩家"},
            {"command": "ban-ip <address> [reason]", "description": "封禁 IP"},
            {"command": "pardon <player>", "description": "解除封禁"},
            {"command": "pardon-ip <address>", "description": "解除 IP 封禁"},
            {"command": "gamemode <mode> <player>", "description": "设置游戏模式"},
            {"command": "tp <player> <target>", "description": "传送玩家"},
            {"command": "time set day", "description": "设置游戏时间"},
            {"command": "weather clear", "description": "设置天气"},
            {"command": "gamerule keepInventory true", "description": "修改游戏规则"},
            {"command": "save-all flush", "description": "立即保存世界"},
            {"command": "save-off", "description": "暂停自动保存"},
            {"command": "save-on", "description": "恢复自动保存"},
            {"command": "stop", "description": "停止服务器"},
        ]],
        "onlinePlayers": sorted(_online_players),
    }


def _mcdr_status_snapshot():
    if _server is None:
        return {}
    from mcdreforged.constants import core_constant

    info = _server.get_server_information()
    return {
        "version": core_constant.VERSION,
        "mcdrState": str(_server._mcdr_server.mcdr_state.value),
        "serverState": str(_server._mcdr_server.server_state.value),
        "serverStartup": _server.is_server_startup(),
        "exitAfterStop": _server._mcdr_server.should_exit_after_stop(),
        "rconOnline": _server.is_rcon_running(),
        "serverPid": _server.get_server_pid(),
        "serverPids": _server.get_server_pid_all(),
        "pluginCount": len(_server.get_plugin_list()),
        "onlinePlayers": sorted(_online_players),
        "serverInformation": {
            "version": info.version,
            "ip": info.ip,
            "port": info.port,
        },
    }


def _mcdr_server_action(body):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    action = str(body.get("action", ""))
    def shutdown():
        if _server.is_server_running() and _server.stop_exit():
            return True
        return _server.exit()

    functions = {
        "start": _server.start,
        "stop": _server.stop,
        "restart": _server.restart,
        "stop_exit": _server.stop_exit,
        "shutdown": shutdown,
        "exit": _server.exit,
        "kill": _server.kill,
    }
    function = functions.get(action)
    if function is None:
        return 400, {"error": "invalid_action"}
    _server.schedule_task(function)
    return 202, {"accepted": True, "action": action}


def _mcdr_reload_action(body):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    action = str(body.get("action", ""))
    functions = {
        "checkupdate": lambda: _server.execute_command("!!MCDR checkupdate", _server.get_console_command_source()),
        "reloadconfig": lambda: _server.reload_config_file(log=True),
        "reloadpermission": _server.reload_permission_file,
        "reloadplugins": _server.refresh_changed_plugins,
        "reloadall": lambda: (
            _server.reload_config_file(log=True),
            _server.reload_permission_file(),
            _server.refresh_changed_plugins(),
        ),
    }
    function = functions.get(action)
    if function is None:
        return 400, {"error": "invalid_action"}
    _server.schedule_task(function)
    return 202, {"accepted": True, "action": action}


def _rcon_query(body):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    command = str(body.get("command", "")).strip().replace("\r", "").replace("\n", "")
    if not command:
        return 400, {"error": "command_required"}
    if not _server.is_rcon_running():
        return 409, {"error": "rcon_offline"}
    return 200, {
        "accepted": True,
        "command": command,
        "response": _server.rcon_query(command),
    }


def _preferences_snapshot():
    if _server is None:
        return {}
    manager = _server._mcdr_server.preference_manager
    return {
        "default": _jsonable(manager.get_default_preference()),
        "entries": {
            name: _jsonable(pref)
            for name, pref in manager.preferences.items()
        },
    }


def _preference_action(body):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    from mcdreforged.preference.preference_manager import PreferenceItem

    source = str(body.get("source", "console"))
    if source == "console":
        command_source = _server.get_console_command_source()
    elif source == "player":
        player = str(body.get("player", ""))
        if not _valid_player_name(player):
            return 400, {"error": "invalid_player"}
        command_source = _server.get_player_command_source(player)
    else:
        return 400, {"error": "invalid_source"}
    action = str(body.get("action", "set"))
    if action == "reset":
        default = _server._mcdr_server.preference_manager.get_default_preference()
        _server.set_preference(command_source, default)
        return 200, {"accepted": True, "reset": True, "source": source, "language": default.language}
    if action != "set":
        return 400, {"error": "invalid_action"}
    language = str(body.get("language", "")).strip()
    if not language:
        return 400, {"error": "language_required"}
    if language not in _server._mcdr_server.translation_manager.available_languages:
        return 400, {"error": "invalid_language"}
    _server.set_preference(command_source, PreferenceItem(language=language))
    return 200, {"accepted": True, "language": language, "source": source}


def _mcdr_diagnostics():
    if _server is None:
        return 409, {"error": "mcdr_required"}
    import threading
    import time
    from mcdreforged.plugin.builtin.mcdr.commands.debug_command import thread_dump

    mcdr = _server._mcdr_server
    roots = {}
    for literal, holders in mcdr.command_manager.root_nodes.items():
        roots[literal] = sorted({
            holder.plugin.get_id() if hasattr(holder.plugin, "get_id") else str(holder.plugin)
            for holder in holders
        })
    event_listeners = {}
    event_storage = getattr(
        mcdr.plugin_manager.registry_storage,
        "_event_listeners",
        {},
    )
    for event_id, listeners in event_storage.items():
        if len(listeners) > 0:
            event_listeners[event_id] = len(listeners)
    return 200, {
        "generatedAt": int(time.time() * 1000),
        "status": _mcdr_status_snapshot(),
        "threads": [
            {
                "name": thread.name,
                "daemon": thread.daemon,
                "alive": thread.is_alive(),
            }
            for thread in sorted(threading.enumerate(), key=lambda item: item.name)
        ],
        "threadDump": thread_dump(),
        "commandRoots": roots,
        "eventListeners": event_listeners,
    }


def _execute_dynamic_command(body):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    kind = str(body.get("kind", "server"))
    command = str(body.get("command", "")).strip().replace("\r", "").replace("\n", "")
    source = str(body.get("source", "console"))
    player = str(body.get("player", ""))
    if not command:
        return 400, {"error": "command_required"}
    actor = player if source == "player" and player else "console"
    audit_source = f"{kind}:{source}"
    if kind == "server":
        if command.startswith("!!"):
            return 400, {
                "error": "mcdr_command_wrong_target",
                "message": "以 !! 开头的命令应由 MCDR 执行，不能发送到 Minecraft 服务端",
            }
        result = _server_command(command)
        _record_audit(command, actor=actor, source=audit_source, result=str(result[0]))
        return result
    if kind == "mcdr":
        if not command.startswith("!!"):
            return 400, {"error": "mcdr_command_must_start_with_bang"}
        if source == "player":
            if not _valid_player_name(player):
                return 400, {"error": "invalid_player"}
            command_source = _server.get_player_command_source(player)
        else:
            command_source = _server.get_console_command_source()
        _server.schedule_task(lambda: _server.execute_command(command, command_source))
        _record_audit(command, actor=actor, source=audit_source, result="accepted")
        return 202, {"accepted": True, "kind": kind, "source": source, "player": player or None}
    return 400, {"error": "invalid_kind"}


def _mods_snapshot():
    root = _server_root() if _server is not None else pathlib.Path(os.environ["PRIMEBACKUP_SOURCE_ROOT"])
    mods_dir = root / "mods"
    mods = []
    if mods_dir.is_dir():
        for entry in sorted(mods_dir.iterdir(), key=lambda path: path.name.lower()):
            if not entry.is_file():
                continue
            enabled = entry.name.endswith(".jar")
            if not enabled and not entry.name.endswith(".jar.disabled"):
                continue
            metadata = {}
            try:
                with zipfile.ZipFile(entry) as jar:
                    if "fabric.mod.json" in jar.namelist():
                        metadata = json.loads(jar.read("fabric.mod.json").decode("utf8"))
            except Exception:
                metadata = {}
            mod_id = str(metadata.get("id", entry.name))
            protected = mod_id in {"fabric-api", "primebackup"} or entry.name.startswith("fabric-api")
            mods.append({
                "file": entry.name,
                "name": str(metadata.get("name", entry.stem)),
                "id": mod_id,
                "version": str(metadata.get("version", "")),
                "description": str(metadata.get("description", "")),
                "enabled": enabled,
                "protected": protected,
                "restartRequired": True,
            })
    return {"serverOnline": _server_online(), "mods": mods}


def _toggle_mod(file_name, enabled):
    if _server_online():
        return 409, {"error": "server_online", "message": "Stop Minecraft and MCDR's server process before changing mods"}
    root = _server_root() if _server is not None else pathlib.Path(os.environ["PRIMEBACKUP_SOURCE_ROOT"])
    mods_dir = (root / "mods").resolve()
    candidate = (mods_dir / file_name).resolve()
    if candidate.parent != mods_dir:
        return 400, {"error": "invalid_file"}
    if enabled:
        if not candidate.name.endswith(".jar.disabled"):
            return 400, {"error": "not_disabled"}
        target = candidate.with_name(candidate.name[:-9])
    else:
        if not candidate.name.endswith(".jar"):
            return 400, {"error": "not_enabled"}
        target = candidate.with_name(candidate.name + ".disabled")
    if candidate.name.startswith("fabric-api") or candidate.name.startswith("primebackup"):
        return 409, {"error": "protected_mod"}
    os.replace(candidate, target)
    return 200, {
        "accepted": True,
        "file": target.name,
        "enabled": bool(enabled),
        "restartRequired": True,
    }


def _safe_http_url(value):
    text = str(value or "").strip()
    if not text:
        return ""
    try:
        parsed = urllib.parse.urlsplit(text)
    except ValueError:
        return ""
    if parsed.scheme.lower() not in {"http", "https"} or not parsed.netloc:
        return ""
    return text


def _normalise_person_list(value):
    if value is None:
        return []
    items = value if isinstance(value, list) else [value]
    result = []
    seen = set()
    for item in items:
        if isinstance(item, str):
            name = item.strip()
            entry = {"name": name} if name else None
        elif isinstance(item, dict):
            name = str(item.get("name") or "").strip()
            entry = {"name": name} if name else None
            if entry is not None:
                email = str(item.get("email") or "").strip()
                homepage = _safe_http_url(item.get("homepage"))
                if email:
                    entry["email"] = email
                if homepage:
                    entry["homepage"] = homepage
        else:
            entry = None
        if entry is not None and entry["name"].casefold() not in seen:
            seen.add(entry["name"].casefold())
            result.append(entry)
    return result


def _person_names(value):
    return [item["name"] for item in _normalise_person_list(value)]


def _normalise_description(value):
    if isinstance(value, str):
        text = value.strip()
        return text, {}
    if isinstance(value, dict):
        by_language = {}
        for language, text in value.items():
            language_text = str(language or "").strip()
            description_text = str(text or "").strip()
            if language_text and description_text:
                by_language[language_text] = description_text
        for language in ("zh_cn", "zh_tw", "en_us"):
            if by_language.get(language):
                return by_language[language], by_language
        if by_language:
            return next(iter(by_language.values())), by_language
        return "", {}
    return "", {}


def _normalise_links(value, repository_url=""):
    links = {}
    if isinstance(value, dict):
        for key in ("homepage", "source", "documentation", "issues"):
            url = _safe_http_url(value.get(key))
            if url:
                links[key] = url
    repository_url = _safe_http_url(repository_url)
    if repository_url and "source" not in links:
        links["source"] = repository_url
    return links


def _iso_datetime(value):
    if value is None or value == "":
        return ""
    if isinstance(value, (int, float)):
        try:
            return datetime.fromtimestamp(float(value), timezone.utc).isoformat().replace("+00:00", "Z")
        except (OverflowError, OSError, ValueError):
            return ""
    text = str(value).strip()
    if not text:
        return ""
    normalised = text[:-1] + "+00:00" if text.endswith("Z") else text
    try:
        parsed = datetime.fromisoformat(normalised)
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        return parsed.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")
    except ValueError:
        return text


def _int_value(value, default=0):
    try:
        return int(value)
    except (TypeError, ValueError):
        return default


def _normalise_requirements(value):
    if value is None:
        return []
    items = value if isinstance(value, list) else [value]
    result = []
    seen = set()
    for item in items:
        text = str(item or "").strip()
        if text and text not in seen:
            seen.add(text)
            result.append(text)
    return result


def _normalise_dependencies(value):
    if not isinstance(value, dict):
        return {}
    return {
        str(key): str(requirement)
        for key, requirement in value.items()
        if str(key or "").strip()
    }


def _normalise_catalogue_release(raw_release):
    if not isinstance(raw_release, dict):
        return None
    metadata = raw_release.get("meta") if isinstance(raw_release.get("meta"), dict) else {}
    version = str(metadata.get("version") or raw_release.get("version") or "").strip()
    if not version or not _catalogue_plugin_version_re.fullmatch(version):
        return None
    asset = raw_release.get("asset") if isinstance(raw_release.get("asset"), dict) else {}
    description, description_by_language = _normalise_description(metadata.get("description"))
    file_name = str(asset.get("name") or "").replace("\\", "/").rsplit("/", 1)[-1]
    sha256 = str(asset.get("hash_sha256") or "").strip().lower()
    return {
        "version": version,
        "name": str(metadata.get("name") or "").strip(),
        "description": description,
        "descriptionByLanguage": description_by_language,
        "tagName": str(raw_release.get("tag_name") or "").strip(),
        "url": _safe_http_url(raw_release.get("url")),
        "createdAt": _iso_datetime(raw_release.get("created_at")),
        "prerelease": bool(raw_release.get("prerelease", False)),
        "dependencies": _normalise_dependencies(metadata.get("dependencies")),
        "requirements": _normalise_requirements(metadata.get("requirements")),
        "fileName": file_name,
        "fileSize": _int_value(asset.get("size")),
        "sha256": sha256,
        "downloadUrl": _safe_http_url(asset.get("browser_download_url")),
        "downloadCount": _int_value(asset.get("download_count")),
    }


def _version_sort_key(version):
    main = re.split(r"[-+]", str(version or ""), maxsplit=1)[0]
    parts = []
    for part in main.split("."):
        match = re.match(r"\d+", part)
        parts.append(int(match.group(0)) if match else 0)
    return tuple(parts)


def _version_is_newer(candidate, current):
    if not candidate or not current or candidate == current:
        return False
    try:
        return _version_sort_key(candidate) > _version_sort_key(current)
    except Exception:
        return False


def _catalogue_item(plugin_id, raw_entry, installed_by_id=None):
    if not _catalogue_plugin_id_re.fullmatch(str(plugin_id or "")):
        return None
    if not isinstance(raw_entry, dict):
        return None
    plugin_info = raw_entry.get("plugin") if isinstance(raw_entry.get("plugin"), dict) else {}
    repository_info = raw_entry.get("repository") if isinstance(raw_entry.get("repository"), dict) else {}
    top_meta = raw_entry.get("meta") if isinstance(raw_entry.get("meta"), dict) else {}
    release_summary = raw_entry.get("release")
    if not isinstance(release_summary, dict):
        release_summary = {}

    raw_releases = release_summary.get("releases")
    if not isinstance(raw_releases, list):
        raw_releases = []
    releases = []
    releases_by_version = {}
    raw_meta_by_version = {}
    latest_from_index = None
    latest_index = release_summary.get("latest_version_index")
    if not isinstance(latest_index, int) or latest_index < 0 or latest_index >= len(raw_releases):
        latest_index = None
    for index, raw_release in enumerate(raw_releases):
        if isinstance(raw_release, dict) and isinstance(raw_release.get("meta"), dict):
            raw_meta = raw_release["meta"]
            raw_version = str(raw_meta.get("version") or "").strip()
            if raw_version:
                raw_meta_by_version[raw_version] = raw_meta
        release = _normalise_catalogue_release(raw_release)
        if release is None or release["version"] in releases_by_version:
            continue
        releases.append(release)
        releases_by_version[release["version"]] = release
        if index == latest_index:
            latest_from_index = release
    if not releases and not top_meta:
        return None

    summary_latest = str(release_summary.get("latest_version") or "").strip()
    latest_release = None
    latest_version = None
    ordered_releases = []
    if releases:
        latest_release = (
            latest_from_index
            or releases_by_version.get(summary_latest)
            or releases[0]
        )
        latest_version = latest_release["version"]
        ordered_releases = [latest_release] + [
            release for release in releases if release["version"] != latest_version
        ]
    latest_meta = raw_meta_by_version.get(latest_version) or top_meta
    latest_dependencies = (
        latest_release["dependencies"]
        if latest_release is not None
        else _normalise_dependencies(latest_meta.get("dependencies"))
    )
    latest_requirements = (
        latest_release["requirements"]
        if latest_release is not None
        else _normalise_requirements(latest_meta.get("requirements"))
    )

    description, description_by_language = _normalise_description(latest_meta.get("description"))
    if not description:
        description, description_by_language = _normalise_description(top_meta.get("description"))

    repository_url = _safe_http_url(
        plugin_info.get("repository")
        or repository_info.get("html_url")
        or latest_meta.get("link")
    )
    raw_links = latest_meta.get("links") if isinstance(latest_meta.get("links"), dict) else {}
    legacy_link = _safe_http_url(latest_meta.get("link"))
    if legacy_link and not raw_links.get("homepage"):
        raw_links = dict(raw_links)
        raw_links["homepage"] = legacy_link
    links = _normalise_links(raw_links, repository_url)
    repository = str(
        repository_info.get("full_name")
        or plugin_info.get("repository_full_name")
        or ""
    ).strip()
    if not repository and repository_url:
        path_parts = [
            part for part in urllib.parse.urlsplit(repository_url).path.split("/") if part
        ]
        if len(path_parts) >= 2:
            repository = "/".join(path_parts[:2])

    repository_license = repository_info.get("license")
    if isinstance(repository_license, dict):
        license_id = str(
            repository_license.get("spdx_id")
            or repository_license.get("key")
            or ""
        ).strip()
        license_name = str(repository_license.get("name") or license_id).strip()
        license_url = _safe_http_url(repository_license.get("url"))
    else:
        license_id = ""
        license_name = ""
        license_url = ""
    declared_license = str(latest_meta.get("license") or top_meta.get("license") or "").strip()
    license_value = declared_license or license_id
    if not license_name:
        license_name = license_value

    authors = _normalise_person_list(
        latest_meta.get("authors")
        or latest_meta.get("author")
        or top_meta.get("authors")
        or top_meta.get("author")
        or plugin_info.get("authors")
        or plugin_info.get("author")
    )
    maintainers = _normalise_person_list(
        latest_meta.get("maintainers") or top_meta.get("maintainers")
    )
    labels = []
    for label in plugin_info.get("labels") or []:
        label_text = str(label or "").strip()
        if label_text and label_text not in labels:
            labels.append(label_text)

    installed_plugin = (installed_by_id or {}).get(plugin_id)
    installed_version = (
        str(installed_plugin.get("version") or "").strip()
        if isinstance(installed_plugin, dict)
        else ""
    )
    is_installed = installed_plugin is not None
    update_available = bool(
        installed_version
        and latest_version
        and _version_is_newer(latest_version, installed_version)
    )

    return {
        "id": plugin_id,
        "name": str(latest_meta.get("name") or plugin_info.get("name") or plugin_id).strip(),
        "latestVersion": latest_version,
        "description": description,
        "descriptionByLanguage": description_by_language,
        "authors": authors,
        "maintainers": maintainers,
        "license": license_value,
        "licenseName": license_name,
        "licenseUrl": license_url,
        "repoUrl": repository_url,
        "repository": repository,
        "repoDescription": str(repository_info.get("description") or "").strip(),
        "repositoryStars": _int_value(repository_info.get("stargazers_count")),
        "repositoryArchived": bool(repository_info.get("archived", False)),
        "links": links,
        "labels": labels,
        "dependencies": latest_dependencies,
        "requirements": latest_requirements,
        "latestRelease": latest_release,
        "releases": ordered_releases,
        "releaseCount": len(ordered_releases),
        "installed": is_installed,
        "installedVersion": installed_version or None,
        "updateAvailable": update_available,
        "builtin": bool(
            isinstance(installed_plugin, dict) and installed_plugin.get("builtin")
        ),
    }


def _catalogue_search(items, query):
    tokens = [
        token.casefold()
        for token in re.split(r"\s+", str(query or "").strip())
        if token
    ]
    if not tokens:
        return list(items)

    def is_subsequence(needle, haystack):
        position = 0
        for character in haystack:
            if position < len(needle) and character == needle[position]:
                position += 1
        return position == len(needle)

    matches = []
    for index, item in enumerate(items):
        plugin_id = str(item.get("id") or "").casefold()
        name = str(item.get("name") or "").casefold()
        description = " ".join(
            [str(item.get("description") or "")]
            + list((item.get("descriptionByLanguage") or {}).values())
        ).casefold()
        authors = " ".join(_person_names(item.get("authors"))).casefold()
        repository = str(item.get("repository") or "").casefold()
        labels = " ".join(item.get("labels") or []).casefold()
        score = 0
        matched = True
        for token in tokens:
            token_score = 0
            if token == plugin_id:
                token_score += 10
            elif token in plugin_id or is_subsequence(token, plugin_id):
                token_score += 6
            if token in name or is_subsequence(token, name):
                token_score += 4
            if token in description:
                token_score += 3
            if token in authors:
                token_score += 3
            if token in repository:
                token_score += 2
            if token in labels:
                token_score += 1
            if token_score == 0:
                matched = False
                break
            score += token_score
        if matched:
            matches.append((score, index, item))
    matches.sort(key=lambda entry: (-entry[0], entry[1]))
    return [entry[2] for entry in matches]


def _catalogue_page_value(value, default, *, minimum, maximum):
    number = _int_value(value, default)
    return max(minimum, min(maximum, number))


def _find_official_pim_extension():
    if _server is None:
        return None
    mcdr = getattr(_server, "_mcdr_server", None)
    plugin_manager = getattr(mcdr, "plugin_manager", None)
    if plugin_manager is None:
        return None
    plugin = plugin_manager.get_plugin_from_id("mcdreforged")
    for sub_command in getattr(plugin, "main_sub_commands", []) or []:
        extension = getattr(sub_command, "pim_ext", None)
        if extension is not None:
            return extension
    return None


def _find_official_pim_meta_holder():
    extension = _find_official_pim_extension()
    if extension is None:
        return None
    holder = getattr(extension, "_PluginCommandPimExtension__meta_holder", None)
    if holder is not None and hasattr(holder, "get_registry_blocked"):
        return holder
    for value in vars(extension).values():
        if hasattr(value, "get_registry_blocked"):
            return value
    return None


def _extract_catalogue_payload(container):
    if not isinstance(container, dict):
        return None, 0.0
    raw = container
    timestamp = container.get("timestamp")
    if "plugins" not in raw and isinstance(container.get("meta"), dict):
        raw = container["meta"]
        if timestamp is None:
            timestamp = raw.get("timestamp")
    if not isinstance(raw, dict) or not isinstance(raw.get("plugins"), dict):
        return None, 0.0
    try:
        timestamp_value = float(timestamp or raw.get("timestamp") or 0.0)
    except (TypeError, ValueError):
        timestamp_value = 0.0
    return raw, timestamp_value


def _read_official_catalogue_cache():
    if _server is None:
        return None, 0.0
    try:
        cache_path = pathlib.Path(_server.get_data_folder()) / "catalogue_meta_cache.json.xz"
    except Exception:
        return None, 0.0
    if not cache_path.is_file():
        return None, 0.0
    for attempt in range(2):
        try:
            with lzma.open(cache_path, "rt", encoding="utf8") as handle:
                data = json.load(handle)
            raw, timestamp = _extract_catalogue_payload(data)
            if raw is not None:
                return raw, timestamp
        except (OSError, lzma.LZMAError, ValueError):
            if attempt == 0:
                time.sleep(0.05)
    return None, 0.0


def _catalogue_source_and_config():
    from mcdreforged.constants import core_constant

    mcdr = getattr(_server, "_mcdr_server", None)
    config = getattr(mcdr, "config", None)
    configured_url = getattr(config, "catalogue_meta_url", None) if config is not None else None
    source_url = str(configured_url or core_constant.PLUGIN_CATALOGUE_META_URL)
    timeout = getattr(config, "catalogue_meta_fetch_timeout", 15) if config is not None else 15
    ttl = getattr(config, "catalogue_meta_cache_ttl", 1200) if config is not None else 1200
    return source_url, float(timeout or 15), int(ttl or 0), config


def _fetch_raw_catalogue_direct(source_url, timeout):
    from mcdreforged.plugin.installer.meta_holder import CatalogueMetaRegistryHolder

    holder = CatalogueMetaRegistryHolder(
        meta_json_url=source_url,
        meta_fetch_timeout=timeout,
    )
    raw = holder._fetch_meta_json()
    if not isinstance(raw, dict) or not isinstance(raw.get("plugins"), dict):
        raise ValueError("官方插件目录响应格式无效")
    holder._load_meta_json(raw)
    return raw


def _cache_catalogue_result(key, raw, timestamp, source_url, *, stale=False, warning=None):
    result = {
        "raw": raw,
        "timestamp": float(timestamp or 0.0),
        "source": source_url,
        "stale": bool(stale),
        "warning": warning,
    }
    with _catalogue_lock:
        _catalogue_memory.update({
            "key": key,
            "checked_at": time.time(),
            "raw": raw,
            "timestamp": result["timestamp"],
            "source": source_url,
            "stale": result["stale"],
            "warning": result["warning"],
        })
    return dict(result)


def _plugin_catalogue_raw(force=False):
    if _server is None:
        raise RuntimeError("mcdr_required")
    source_url, timeout, ttl, _ = _catalogue_source_and_config()
    cache_key = (source_url, timeout)
    now = time.time()
    with _catalogue_lock:
        if (
            not force
            and _catalogue_memory.get("key") == cache_key
            and _catalogue_memory.get("raw") is not None
            and now - float(_catalogue_memory.get("checked_at") or 0.0) < 10.0
        ):
            return {
                "raw": _catalogue_memory["raw"],
                "timestamp": _catalogue_memory["timestamp"],
                "source": _catalogue_memory["source"],
                "stale": _catalogue_memory["stale"],
                "warning": _catalogue_memory["warning"],
            }

    official_raw = None
    official_timestamp = 0.0
    official_error = None
    holder = _find_official_pim_meta_holder()
    if holder is not None:
        fetch_errors = []

        def done_callback(error):
            if error is not None:
                fetch_errors.append(error)

        try:
            holder.get_registry_blocked(
                ignore_ttl=bool(force),
                done_callback=done_callback,
            )
        except Exception as error:
            fetch_errors.append(error)
        official_raw, official_timestamp = _read_official_catalogue_cache()
        official_error = fetch_errors[-1] if fetch_errors else None
        if official_raw is not None and official_error is None:
            stale = bool(ttl > 0 and official_timestamp and now - official_timestamp > ttl)
            return _cache_catalogue_result(
                cache_key,
                official_raw,
                official_timestamp,
                source_url,
                stale=stale,
            )
        if official_raw is not None and not force:
            stale = bool(ttl > 0 and official_timestamp and now - official_timestamp > ttl)
            return _cache_catalogue_result(
                cache_key,
                official_raw,
                official_timestamp,
                source_url,
                stale=stale,
                warning="官方目录暂时无法刷新，正在使用本地缓存",
            )

    direct_errors = []
    try:
        raw = _fetch_raw_catalogue_direct(source_url, timeout)
        timestamp = now
        raw_timestamp = raw.get("timestamp")
        if isinstance(raw_timestamp, (int, float)):
            timestamp = float(raw_timestamp)
        return _cache_catalogue_result(
            cache_key,
            raw,
            timestamp,
            source_url,
            stale=False,
        )
    except Exception as error:
        direct_errors.append(error)

    if official_raw is not None:
        stale = bool(ttl > 0 and official_timestamp and now - official_timestamp > ttl)
        return _cache_catalogue_result(
            cache_key,
            official_raw,
            official_timestamp,
            source_url,
            stale=stale,
            warning="官方目录暂时无法刷新，正在使用本地缓存",
        )

    details = direct_errors[-1:] or ([official_error] if official_error is not None else [])
    message = "无法读取 MCDR 官方插件目录"
    if details:
        message += "：" + str(details[-1])
    raise RuntimeError(message)


def _catalogue_response_context(raw_info):
    timestamp = float(raw_info.get("timestamp") or 0.0)
    return {
        "source": raw_info.get("source") or "",
        "fetchedAt": _iso_datetime(timestamp) if timestamp else "",
        "stale": bool(raw_info.get("stale")),
        "warning": raw_info.get("warning"),
    }


def _catalogue_installed_map():
    return {plugin["id"]: plugin for plugin in _plugin_list()}


def _plugin_catalogue_list(query, force=False):
    raw_info = _plugin_catalogue_raw(force=force)
    installed_by_id = _catalogue_installed_map()
    items = []
    for plugin_id, raw_entry in raw_info["raw"].get("plugins", {}).items():
        item = _catalogue_item(plugin_id, raw_entry, installed_by_id)
        if item is not None:
            items.append(item)
    matched = _catalogue_search(items, query.get("q", ""))
    page = _catalogue_page_value(query.get("page", 1), 1, minimum=1, maximum=1_000_000)
    per_page = _catalogue_page_value(
        query.get("perPage") or query.get("per_page") or 24,
        24,
        minimum=1,
        maximum=48,
    )
    total = len(matched)
    total_pages = max(1, (total + per_page - 1) // per_page)
    page = min(page, total_pages)
    start = (page - 1) * per_page
    payload = _catalogue_response_context(raw_info)
    payload.update({
        "total": total,
        "totalAvailable": len(items),
        "page": page,
        "perPage": per_page,
        "totalPages": total_pages,
        "items": matched[start:start + per_page],
    })
    return payload


def _plugin_catalogue_detail(plugin_id, force=False):
    plugin_id = str(plugin_id or "").strip()
    if not _catalogue_plugin_id_re.fullmatch(plugin_id):
        return 400, {"error": "invalid_plugin_id"}
    raw_info = _plugin_catalogue_raw(force=force)
    raw_entry = raw_info["raw"].get("plugins", {}).get(plugin_id)
    item = _catalogue_item(plugin_id, raw_entry, _catalogue_installed_map()) if raw_entry else None
    if item is None:
        return 404, {"error": "plugin_not_found"}
    payload = _catalogue_response_context(raw_info)
    payload["plugin"] = item
    return 200, payload


def _query_flag(value):
    return str(value or "").strip().lower() in {"1", "true", "yes", "on"}


def _plugin_catalogue_install(body):
    if _server is None:
        return 409, {"error": "mcdr_required"}
    plugin_id = str(body.get("id") or "").strip()
    version = str(body.get("version") or "").strip()
    if not _catalogue_plugin_id_re.fullmatch(plugin_id):
        return 400, {"error": "invalid_plugin_id"}
    if version and (
        len(version) > 128 or not _catalogue_plugin_version_re.fullmatch(version)
    ):
        return 400, {"error": "invalid_plugin_version"}

    raw_info = _plugin_catalogue_raw(force=False)
    raw_entry = raw_info["raw"].get("plugins", {}).get(plugin_id)
    item = _catalogue_item(plugin_id, raw_entry, _catalogue_installed_map()) if raw_entry else None
    if item is None:
        return 404, {"error": "plugin_not_found"}
    if not item.get("latestVersion") and not version:
        return 404, {
            "error": "plugin_no_release",
            "message": "该插件在官方目录中暂无可用发布文件",
        }
    if not version:
        version = item["latestVersion"]
    release = next(
        (entry for entry in item["releases"] if entry["version"] == version),
        None,
    )
    if release is None:
        return 404, {"error": "plugin_version_not_found"}
    if item.get("builtin"):
        return 409, {"error": "builtin_plugin"}
    if item.get("installedVersion") == version:
        return 200, {
            "accepted": False,
            "alreadyInstalled": True,
            "id": plugin_id,
            "version": version,
        }
    sha256 = str(release.get("sha256") or "").lower()
    if not _sha256_re.fullmatch(sha256):
        return 409, {
            "error": "release_hash_unavailable",
            "message": "官方目录未提供有效的 SHA-256，已拒绝安装",
        }

    if item.get("installed"):
        try:
            from mcdreforged.plugin.type.packed_plugin import PackedPlugin

            plugin_object = _server._mcdr_server.plugin_manager.get_plugin_from_id(plugin_id)
            if plugin_object is not None and not isinstance(plugin_object, PackedPlugin):
                return 409, {
                    "error": "plugin_not_packed",
                    "message": "该插件是单文件或目录插件，MCDR 无法在运行中直接替换版本",
                }
        except Exception:
            pass

    specifier = "{}=={}@sha256:{}".format(plugin_id, version, sha256)
    command = "!!MCDR plugin install {} -y".format(specifier)

    def schedule_install():
        source = _server.get_console_command_source()
        _server.execute_command(command, source)

    _server.schedule_task(schedule_install)
    return 202, {
        "accepted": True,
        "id": plugin_id,
        "version": version,
        "specifier": specifier,
        "sha256": sha256,
    }


def _plugin_list():
    if _server is None:
        return []
    result = []
    mcdr = getattr(_server, "_mcdr_server", None)
    plugin_manager = getattr(mcdr, "plugin_manager", None)
    for plugin_id in _server.get_plugin_list():
        metadata = _server.get_plugin_metadata(plugin_id)
        if metadata is None:
            continue
        try:
            base = _jsonable(metadata.to_dict())
        except Exception:
            base = {}
        description_value = base.get("description")
        description, description_by_language = _normalise_description(description_value)
        if not description:
            try:
                description = metadata.get_description() or ""
            except Exception:
                description = ""
        authors = _normalise_person_list(base.get("authors") or base.get("author"))
        maintainers = _normalise_person_list(base.get("maintainers"))
        raw_links = base.get("links") if isinstance(base.get("links"), dict) else {}
        legacy_link = _safe_http_url(base.get("link"))
        if legacy_link and not raw_links.get("homepage"):
            raw_links = dict(raw_links)
            raw_links["homepage"] = legacy_link
        links = _normalise_links(raw_links)
        repository = links.get("source") or links.get("homepage") or ""
        plugin_type = _server.get_plugin_type(plugin_id)
        type_name = getattr(plugin_type, "name", None) or str(plugin_type or "")
        plugin_object = (
            plugin_manager.get_plugin_from_id(plugin_id)
            if plugin_manager is not None
            else None
        )
        builtin = False
        if plugin_object is not None and hasattr(plugin_object, "is_builtin"):
            try:
                builtin = bool(plugin_object.is_builtin())
            except Exception:
                builtin = False
        file_path = _server.get_plugin_file_path(plugin_id)
        file_name = pathlib.Path(file_path).name if file_path else ""
        result.append({
            **base,
            "id": plugin_id,
            "version": str(metadata.version),
            "name": metadata.name,
            "description": description,
            "descriptionByLanguage": description_by_language,
            "authors": authors,
            "maintainers": maintainers,
            "links": links,
            "license": base.get("license"),
            "dependencies": _normalise_dependencies(base.get("dependencies")),
            "repository": repository,
            "type": type_name,
            "builtin": builtin,
            "file": file_path,
            "fileName": file_name,
            "state": "loaded",
        })
    return result


def _pb_command(command):
    if _server is None:
        raise RuntimeError("MCDReforged is not available")
    if not _server.is_server_running():
        return {"accepted": False, "message": "The Minecraft server is not running"}
    full_command = "!!pb " + command.strip()
    _server.schedule_task(lambda: _server.execute_command(full_command))
    return {"accepted": True, "command": full_command}


def _dispatch(method, path, query, body):
    if path == "/health":
        return 200, {"ok": True, "version": VERSION, "mode": "mcdr" if _server is not None else "standalone"}
    if path == "/api/v1/status":
        return 200, {
            "ready": True,
            "serverOnline": _server_online(),
            "serverStartup": bool(_server.is_server_startup()) if _server is not None else False,
            "state": _snapshot_state(),
            "mode": "mcdr" if _server is not None else "standalone",
        }
    if path == "/api/v1/backups" and method == "GET":
        return 200, {
            "backups": _backup_list("regular"),
            "temporaryBackups": _backup_list("temporary"),
        }
    if path == "/api/v1/backups/create" and method == "POST":
        comment = str(body.get("comment") or query.get("comment", ""))
        _record_audit(
            f"backup create {comment}".strip(),
            actor="web-ui",
            source="web",
            result="accepted",
            force=True,
        )
        if _server is not None:
            return 202, _pb_command(f"make {comment}".strip())
        _aio_worker()
        _worker.submit("create backup", lambda: _create_standalone(comment))
        return 202, {"accepted": True}
    if path == "/api/v1/backups/restore" and method == "POST":
        backup_id = int(body.get("id") or query.get("id"))
        _record_audit(
            f"backup restore {backup_id}",
            actor="web-ui",
            source="web",
            result="accepted",
            force=True,
        )
        if _server is not None:
            return 202, _pb_command(f"back {backup_id} --confirm")
        _aio_worker()
        _worker.submit("restore backup", lambda: _restore_standalone(
            backup_id,
            bool(body.get("failSoft", False)),
            not bool(body.get("noVerify", False)),
        ))
        return 202, {"accepted": True}
    if path == "/api/v1/backups/delete" and method == "POST":
        backup_id = int(body.get("id") or query.get("id"))
        _record_audit(
            f"backup delete {backup_id}",
            actor="web-ui",
            source="web",
            result="accepted",
            force=True,
        )
        if _server is not None:
            return 202, _pb_command(f"delete {backup_id} --confirm")
        _aio_worker()
        _worker.submit("delete backup", lambda: _delete_backup(backup_id))
        return 202, {"accepted": True}
    if path == "/api/v1/pb/command" and method == "POST":
        command = str(body.get("command") or query.get("command", ""))
        if not command:
            return 400, {"error": "command_required"}
        _record_audit(f"!!pb {command}", actor="web-ui", source="web")
        return 202, _pb_command(command)
    if path == "/api/v1/database/overview" and method == "GET":
        return 200, _database_overview()
    if path == "/api/v1/database/validate/status" and method == "GET":
        job_id = query.get("id", "")
        job = _job_snapshot(job_id, expected_name="validate database")
        if job is None:
            if str(job_id).strip():
                return 404, {"error": "job_not_found"}
            return 200, {
                "jobId": None,
                "name": "validate database",
                "status": "idle",
                "result": None,
                "error": None,
            }
        return 200, job
    if path == "/api/v1/database/validate" and method == "POST":
        _record_audit(
            "database validate",
            actor="web-ui",
            source="web",
            result="accepted",
            force=True,
        )
        _aio_worker()
        job_id = _worker.submit("validate database", _validate_backups)
        return 202, {
            "accepted": True,
            "jobId": job_id,
            "status": "queued",
        }
    if path == "/api/v1/plugins" and method == "GET":
        return 200, {"plugins": _plugin_list()}
    if path == "/api/v1/plugins/reload" and method == "POST":
        if _server is None:
            return 409, {"error": "mcdr_required"}
        plugin_id = str(body.get("id") or query.get("id", ""))
        _server.schedule_task(lambda: _server.reload_plugin(plugin_id))
        _record_audit(f"plugin reload {plugin_id}".strip(), actor="web-ui", source="web", force=True)
        return 202, {"accepted": True}
    if path == "/api/v1/players" and method == "GET":
        return 200, _players_snapshot()
    if path == "/api/v1/players/client-metadata" and method == "POST":
        return _update_client_metadata(body)
    if path == "/api/v1/players/verify" and method == "POST":
        return _verify_player(body)
    if path == "/api/v1/players/online-mode" and method == "POST":
        enabled = body.get("enabled")
        if not isinstance(enabled, bool):
            return 400, {"error": "enabled_boolean_required"}
        result = _set_online_mode(enabled)
        _record_audit(
            f"server-property online-mode {'true' if enabled else 'false'}",
            actor="web-ui",
            source="web",
            result="restart_required" if result["serverRunning"] else "applied",
            force=True,
        )
        return 200, result
    if path == "/api/v1/players/action" and method == "POST":
        result_status, result_body = _player_action(body)
        _record_audit(
            f"player: {body.get('action', '')} {body.get('player', '')}".strip(),
            actor="web-ui",
            source="web",
            result=str(result_status),
            metadata={"body": body},
            force=True,
        )
        return result_status, result_body
    if path == "/api/v1/players/local-admin" and method == "POST":
        result = _grant_local_admin(body)
        _record_audit(
            f"players local-admin {body.get('player', '')}".strip(),
            actor="web-ui",
            source="web",
            result=str(result[0]),
            force=True,
        )
        return result
    if path == "/api/v1/whitelist/toggle" and method == "POST":
        result = _toggle_whitelist(bool(body.get("enabled", False)))
        _record_audit(
            f"whitelist {'on' if body.get('enabled') else 'off'}",
            actor="web-ui",
            source="web",
            result=str(result[0]),
            force=True,
        )
        return result
    if path == "/api/v1/mcdr/permissions" and method == "GET":
        return 200, _permission_snapshot()
    if path == "/api/v1/mcdr/permissions/action" and method == "POST":
        result = _permission_action(body)
        _record_audit(
            f"mcdr permission {body.get('action', '')} {body.get('player') or body.get('level') or ''}".strip(),
            actor="web-ui",
            source="web",
            result=str(result[0]),
            force=True,
        )
        return result
    if path == "/api/v1/mcdr/config" and method == "GET":
        return 200, _mcdr_config_snapshot()
    if path == "/api/v1/mcdr/config" and method == "POST":
        result = _update_mcdr_config(body)
        _record_audit(
            "mcdr config update",
            actor="web-ui",
            source="web",
            result=str(result[0]),
            metadata={"keys": sorted(body.keys())},
            force=True,
        )
        return result
    if path == "/api/v1/mcdr/plugins" and method == "GET":
        return 200, _plugins_snapshot()
    if path == "/api/v1/mcdr/plugins/freeze" and method == "GET":
        return _plugin_freeze_list()
    if path == "/api/v1/mcdr/plugins/action" and method == "POST":
        result_status, result_body = _plugin_action(body)
        _record_audit(
            f"mcdr plugin {body.get('action', '')} {body.get('id') or body.get('file') or ''}".strip(),
            actor="web-ui",
            source="web",
            result=str(result_status),
            force=True,
        )
        return result_status, result_body
    if path == "/api/v1/mcdr/plugins/catalogue" and method == "GET":
        if _server is None:
            return 409, {"error": "mcdr_required"}
        try:
            return 200, _plugin_catalogue_list(
                query,
                force=_query_flag(query.get("refresh")),
            )
        except Exception as error:
            return 502, {
                "error": "catalogue_unavailable",
                "message": str(error),
            }
    if path == "/api/v1/mcdr/plugins/catalogue/detail" and method == "GET":
        if _server is None:
            return 409, {"error": "mcdr_required"}
        try:
            return _plugin_catalogue_detail(
                query.get("id", ""),
                force=_query_flag(query.get("refresh")),
            )
        except Exception as error:
            return 502, {
                "error": "catalogue_unavailable",
                "message": str(error),
            }
    if path == "/api/v1/mcdr/plugins/catalogue/install" and method == "POST":
        try:
            result_status, result_body = _plugin_catalogue_install(body)
        except Exception as error:
            result_status, result_body = 502, {
                "error": "catalogue_unavailable",
                "message": str(error),
            }
        _record_audit(
            "mcdr plugin install {} {}".format(
                body.get("id", ""),
                body.get("version", ""),
            ).strip(),
            actor="web-ui",
            source="web",
            result=str(result_status),
            metadata={"pluginId": body.get("id"), "version": body.get("version")},
            force=True,
        )
        return result_status, result_body
    if path == "/api/v1/mods" and method == "GET":
        return 200, _mods_snapshot()
    if path == "/api/v1/mods/toggle" and method == "POST":
        result_status, result_body = _toggle_mod(str(body.get("file", "")), bool(body.get("enabled", False)))
        _record_audit(
            f"mod {'enable' if body.get('enabled') else 'disable'} {body.get('file', '')}",
            actor="web-ui",
            source="web",
            result=str(result_status),
            force=True,
        )
        return result_status, result_body
    if path == "/api/v1/commands/catalog" and method == "GET":
        return 200, _command_catalog()
    if path == "/api/v1/commands/execute" and method == "POST":
        return _execute_dynamic_command(body)
    if path == "/api/v1/mcdr/status" and method == "GET":
        return 200, _mcdr_status_snapshot()
    if path == "/api/v1/mcdr/diagnostics" and method == "GET":
        return _mcdr_diagnostics()
    if path == "/api/v1/mcdr/server/action" and method == "POST":
        result_status, result_body = _mcdr_server_action(body)
        _record_audit(
            f"mcdr server {body.get('action', '')}".strip(),
            actor="web-ui",
            source="web",
            result=str(result_status),
            force=True,
        )
        return result_status, result_body
    if path == "/api/v1/mcdr/action" and method == "POST":
        result_status, result_body = _mcdr_reload_action(body)
        _record_audit(
            f"mcdr {body.get('action', '')}".strip(),
            actor="web-ui",
            source="web",
            result=str(result_status),
            force=True,
        )
        return result_status, result_body
    if path == "/api/v1/mcdr/rcon" and method == "POST":
        return _rcon_query(body)
    if path == "/api/v1/mcdr/preferences" and method == "GET":
        return 200, _preferences_snapshot()
    if path == "/api/v1/mcdr/preferences/action" and method == "POST":
        return _preference_action(body)
    if path == "/api/v1/audit/events" and method == "GET":
        return 200, _audit_events(int(query.get("limit", 200)))
    if path == "/api/v1/server/start" and method == "POST":
        if _server is None:
            return 409, {"error": "mcdr_required"}
        _server.schedule_task(_server.start)
        return 202, {"accepted": True}
    if path == "/api/v1/server/stop" and method == "POST":
        if _server is None:
            return 409, {"error": "mcdr_required"}
        _server.schedule_task(_server.stop)
        return 202, {"accepted": True}
    return 404, {"error": "not_found", "path": path}


class _Handler(BaseHTTPRequestHandler):
    server_version = "PrimeBackupBridge/" + VERSION

    def log_message(self, fmt, *args):
        return

    def _authorized(self):
        token = self.headers.get("X-PrimeBackup-Token")
        expected = _bridge_config["token"]
        return token is not None and __import__("hmac").compare_digest(token, expected)

    def _read_body(self):
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0:
            return {}
        raw = self.rfile.read(length)
        try:
            data = json.loads(raw.decode("utf8"))
            return data if isinstance(data, dict) else {}
        except Exception:
            return {}

    def _handle(self, method):
        parsed = urllib.parse.urlsplit(self.path)
        query = dict(urllib.parse.parse_qsl(parsed.query))
        if parsed.path != "/health" and not self._authorized():
            self._json(401, {"error": "unauthorized"})
            return
        try:
            status, payload = _dispatch(method, parsed.path, query, self._read_body())
        except Exception as error:
            traceback.print_exc()
            status, payload = 500, {"error": type(error).__name__, "message": str(error)}
        self._json(status, payload)

    def _json(self, status, payload):
        data = json.dumps(payload, ensure_ascii=False, default=_jsonable).encode("utf8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self._handle("GET")

    def do_POST(self):
        self._handle("POST")


def _start_http():
    global _http, _bridge_config
    if _http is not None:
        return
    host = os.environ.get("PRIMEBACKUP_BRIDGE_HOST", "127.0.0.1")
    port = int(os.environ.get("PRIMEBACKUP_BRIDGE_PORT", "25581"))
    token = os.environ.get("PRIMEBACKUP_BRIDGE_TOKEN", "")
    if not token:
        raise RuntimeError("PRIMEBACKUP_BRIDGE_TOKEN is required")
    _bridge_config = {"host": host, "port": port, "token": token}
    _http = ThreadingHTTPServer((host, port), _Handler)
    _http.daemon_threads = True
    threading.Thread(target=_http.serve_forever, name="PrimeBackupBridgeHttp", daemon=True).start()


def _stop_http():
    global _http
    if _http is not None:
        _http.shutdown()
        _http.server_close()
        _http = None


def on_load(server, old_module):
    global _server
    _server = server
    if old_module is not None and hasattr(old_module, "_http"):
        _server.logger.info("PrimeBackup bridge reloaded")
    _start_http()
    server.register_help_message("!!pb", "Prime Backup commands")
    server.logger.info("PrimeBackup Porting bridge listening on %s:%s", _bridge_config["host"], _bridge_config["port"])


def on_server_start(server):
    _online_players.clear()
    _online_player_uuids.clear()


def on_server_stop(server, return_code):
    _online_players.clear()


def on_info(server, info):
    if not info.is_from_server:
        return
    uuid_match = re.search(
        r"UUID of player ([A-Za-z0-9_]{1,16}) is ([0-9a-fA-F-]{36})",
        info.raw_content or "",
    )
    if uuid_match is not None:
        player = uuid_match.group(1)
        player_uuid = _normalize_uuid(uuid_match.group(2))
        if player_uuid is not None:
            _online_player_uuids[player] = player_uuid
    command_match = re.search(
        r"(?:\[[^\]]+\]\s*)?<([A-Za-z0-9_]{1,16})>\s+((?:!!|/).+)$",
        info.raw_content or "",
    )
    if command_match is not None:
        _record_audit(
            command_match.group(2),
            actor=command_match.group(1),
            source="game-chat",
            result="submitted",
        )


def on_player_joined(server, player, info):
    _online_players.add(player)


def on_player_left(server, player):
    _online_players.discard(player)
    with _lock:
        _player_positions.pop(player.lower(), None)


def on_unload(server):
    global _server
    _stop_http()
    _online_players.clear()
    _online_player_uuids.clear()
    _player_positions.clear()
    _server = None


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", required=True)
    parser.add_argument("--source-root", required=True)
    parser.add_argument("--data-root", required=True)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=25581)
    parser.add_argument("--token", required=True)
    args = parser.parse_args()

    os.environ["PRIMEBACKUP_PB_CONFIG"] = str(pathlib.Path(args.config).resolve())
    os.environ["PRIMEBACKUP_SOURCE_ROOT"] = str(pathlib.Path(args.source_root).resolve())
    os.environ["PRIMEBACKUP_DATA_ROOT"] = str(pathlib.Path(args.data_root).resolve())
    os.environ["PRIMEBACKUP_BRIDGE_HOST"] = args.host
    os.environ["PRIMEBACKUP_BRIDGE_PORT"] = str(args.port)
    os.environ["PRIMEBACKUP_BRIDGE_TOKEN"] = args.token
    pb_source = os.environ.get("PRIMEBACKUP_PB_SOURCE")
    if pb_source and pb_source not in sys.path:
        sys.path.insert(0, pb_source)
    _ensure_pb()
    _start_http()
    print(f"PrimeBackup bridge {VERSION} listening on http://{args.host}:{args.port}", flush=True)
    threading.Event().wait()


if __name__ == "__main__":
    main()


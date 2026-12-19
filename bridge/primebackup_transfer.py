#!/usr/bin/env python3
# PrimeBackup Porting - Offline Prime Backup snapshot export/import helper for multi-instance sync.
# Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
# SPDX-License-Identifier: LGPL-3.0-only

import argparse
import json
import os
import pathlib
import sys
import traceback


def _ensure_pb():
    pb_source = os.environ.get("PRIMEBACKUP_PB_SOURCE")
    if pb_source and pb_source not in sys.path:
        sys.path.insert(0, pb_source)

    from prime_backup.config import config as config_module
    from prime_backup.db.access import DbAccess

    config = config_module._config
    if config is None:
        config_file = pathlib.Path(
            os.environ.get("PRIMEBACKUP_PB_CONFIG", "config/prime_backup/config.json")
        )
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


def _export_backup(backup_id, output):
    _ensure_pb()
    from prime_backup.action.export_backup_action_zip import ExportBackupToZipAction

    output_path = pathlib.Path(output).resolve()
    output_path.parent.mkdir(parents=True, exist_ok=True)
    failures = ExportBackupToZipAction(
        int(backup_id),
        output_path,
        fail_soft=False,
        verify_blob=True,
        create_meta=True,
    ).run()
    if len(failures) > 0:
        details = "; ".join(str(line) for line in failures.to_lines())
        raise RuntimeError("backup export completed with failures: " + details)
    return {
        "backupId": int(backup_id),
        "output": output_path.name,
        "size": output_path.stat().st_size,
    }


def _import_backup(input_file):
    _ensure_pb()
    from prime_backup.action.import_backup_action import ImportBackupAction

    input_path = pathlib.Path(input_file).resolve()
    if not input_path.is_file():
        raise FileNotFoundError("backup archive not found")
    info = ImportBackupAction(input_path).run()
    return {
        "backupId": int(info.id),
        "comment": str(info.comment or ""),
        "fileCount": int(info.file_count or 0),
        "rawSize": int(info.raw_size or 0),
        "storedSize": int(info.stored_size or 0),
    }


def _list_backups(limit):
    _ensure_pb()
    from prime_backup.action.list_backup_action import ListBackupAction
    from prime_backup.types.backup_filter import BackupFilter

    backups = []
    for backup in ListBackupAction(backup_filter=BackupFilter()).run()[: int(limit)]:
        backups.append({
            "id": int(backup.id),
            "date": str(backup.date_str),
            "comment": str(backup.comment or ""),
            "fileCount": int(backup.file_count or 0),
            "rawSize": int(backup.raw_size or 0),
            "storedSize": int(backup.stored_size or 0),
        })
    return {"backups": backups}


def main():
    parser = argparse.ArgumentParser()
    subparsers = parser.add_subparsers(dest="command", required=True)

    export_parser = subparsers.add_parser("export")
    export_parser.add_argument("--backup-id", type=int, required=True)
    export_parser.add_argument("--output", required=True)

    import_parser = subparsers.add_parser("import")
    import_parser.add_argument("--input", required=True)

    list_parser = subparsers.add_parser("list")
    list_parser.add_argument("--limit", type=int, default=200)

    args = parser.parse_args()
    try:
        if args.command == "export":
            result = _export_backup(args.backup_id, args.output)
        elif args.command == "import":
            result = _import_backup(args.input)
        else:
            result = _list_backups(args.limit)
        print(json.dumps(result, ensure_ascii=False), flush=True)
        return 0
    except Exception as error:
        traceback.print_exc(file=sys.stderr)
        print(json.dumps({"error": str(error)}, ensure_ascii=False), flush=True)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())

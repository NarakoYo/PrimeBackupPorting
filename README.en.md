# PrimeBackup Porting

<p align="center">
  <a href="README.md">简体中文</a> | <a href="README.en.md"><strong>English</strong></a>
</p>

<p align="center">
  <a href="https://github.com/NarakoYo/PrimeBackupPorting/releases"><img alt="GitHub Release" src="https://img.shields.io/github/v/release/NarakoYo/PrimeBackupPorting?include_prereleases&label=release"></a>
  <a href="LICENSE"><img alt="License" src="https://img.shields.io/badge/license-LGPL--3.0--only-blue.svg"></a>
  <img alt="Minecraft" src="https://img.shields.io/badge/Minecraft-26.2%20--%2026.x-4caf50.svg">
  <img alt="Fabric" src="https://img.shields.io/badge/Fabric-26.2%2B-d8c98f.svg">
  <a href="https://github.com/NarakoYo/PrimeBackupPorting/commits/main"><img alt="Last commit" src="https://img.shields.io/github/last-commit/NarakoYo/PrimeBackupPorting"></a>
  <a href="https://github.com/NarakoYo/PrimeBackupPorting/issues"><img alt="Issues" src="https://img.shields.io/github/issues/NarakoYo/PrimeBackupPorting"></a>
  <a href="https://github.com/NarakoYo/PrimeBackupPorting/stargazers"><img alt="GitHub stars" src="https://img.shields.io/github/stars/NarakoYo/PrimeBackupPorting?style=social"></a>
  <a href="https://github.com/NarakoYo/PrimeBackupPorting/network/members"><img alt="GitHub forks" src="https://img.shields.io/github/forks/NarakoYo/PrimeBackupPorting?style=social"></a>
</p>

> **Current version: `0.9.4-alpha` (Early Access)**
>
> This is an early test release. Interfaces, pages, and data organization may still change. Back up your worlds and configuration before upgrading or testing.

## Upstream Sources and Notice

The core functionality of this project comes from the following open-source upstream repositories:

- [PrimeBackup](https://github.com/TISUnion/PrimeBackup)
- [MCDReforged](https://github.com/MCDReforged/MCDReforged)

We sincerely thank the authors and contributors of PrimeBackup and MCDReforged for open-sourcing their work, which makes this port possible. PrimeBackup Porting is a community port and management shell, not an official release from the upstream authors. If an upstream author or rights holder has any concern about this project, please contact us through this repository's Issues, and we will remove the relevant code, build artifacts, or release content immediately.

This project and its combined distributions use `LGPL-3.0-only`, matching upstream. The root `LICENSE` is identical to the MCDReforged and Prime Backup licenses. Pinned upstream snapshots, commit information, and licenses are stored under `vendor/`:

- `vendor/MCDReforged`: MCDReforged 2.16.3, commit `8522e1f8897602eddd9e782506b46ba350eaee81`
- `vendor/PrimeBackup`: Prime Backup 1.15.0, commit `77d32a17143268a44e0b348c74241f084bb61513`
- `vendor/MCDReforged/LICENSE` and `vendor/PrimeBackup/LICENSE`

## Features

- Fabric mod + isolated Java Manager + real MCDR 2.16.3 + Prime Backup 1.15.0.
- In managed mode, the Manager runs independently and MCDR starts Minecraft, so stopping Minecraft or MCDR does not stop the management UI.
- First-run startup-script discovery safely extracts Java launch arguments without executing the script and never overwrites an existing MCDR configuration.
- Embedded CPython 3.13.11 virtual environment with no system Python dependency; system Python and experimental GraalPy backends are also available.
- Separate MCDR and Minecraft consoles, start/stop/restart controls, important-command auditing, whitelist/OP/ban management, online-mode verification, and permissions.
- Official MCDR plugin catalogue browsing, version selection, SHA-256 verified installation, and local MCDR plugin management.
- Advanced MCDR configuration covers all built-in handlers, plugin directories, catalogue/download sources, cache and timeout settings, pip arguments, and custom handlers/info reactors; the plugin page can copy a dependency freeze list.
- The console terminal scrolls internally, follows new output without snapping back when reading or selecting text, and supports copy/select-all/paste context actions plus middle-click copy/paste. The command catalogue and RCON move into a Command Help modal next to the command input, with descriptions, source filtering, and instant search; commands disappear after a plugin is unloaded or disabled.
- Prime Backup snapshot creation, restore, deletion, diff, tags, database maintenance, trackable integrity validation, and a visual scheduled-backup editor: interval or calendar crontab, jitter, online-player and Carpet fake-player regex exclusions, pre-backup notices, and scheduled-backup retention cleanup; saving keeps a config backup and reloads the PrimeBackup plugin when MCDR is online.
- Plugin-aware navigation: instance MCDR plugin directories are inspected so Backup, Database, scheduled-backup, and snapshot-sync entries and interfaces disappear automatically when the PrimeBackup plugin is missing, disabled, or deleted; related APIs reject calls as well.
- Multi-user remote management, external-login master switch, PBKDF2 passwords, session revocation, and OpenSSH public-key management; user and public-key management is limited to the server host or a verified SSH tunnel and is unavailable to remote accounts.
- Login page offers password login and SSH private-key tunnel guidance; private keys stay on the client and are verified by OpenSSH, never uploaded to the web UI.
- System settings handle control-center-wide options, while per-instance Minecraft, MCDR, port, and runtime settings live in Instance Management.
- Experimental multi-server control center: the controller starts independently, fixes the initial server as the primary core and shared Python/vendor runtime host, and gives each child instance isolated MCDR/PB data, worlds, ports, whitelist, and permissions. A compact sidebar server card switches and controls the active instance without forcing a page jump; new instances can copy missing runtime components and dependency mods from the primary server, import stopped parallel servers, and use group controls or Fabric `/servers` and `/server <instance-id>` switching. A player running `/server` can only transfer themselves; the target checks bans and whitelist and returns clear in-game feedback. Each instance can configure its own external transfer address under Instance Management → Network & Ports, falling back to the control center public host and that instance port.
- Optional Velocity proxy mode: the controller can download and SHA-256 verify the official Velocity build from PaperMC, manage its process independently, generate Modern Forwarding secrets, install version-matched FabricProxy-Lite from Modrinth, and back up before writing backend forwarding settings or `server-ip=127.0.0.1` hardening. Native Transfer remains the fallback when Velocity is disabled.
- Self-updating launchers: before startup, the script reads the embedded agent from the newest PrimeBackup Porting JAR in `mods/`, compares its version with the running control center `/health`, safely stops services and waits for the old process to exit when an update is detected, then swaps the agent and starts the new version on Windows, Linux, and macOS.
- Instance Management redesign: a unified Fleet Overview list selects the active instance and shows status, while lifecycle actions are centralized in the Current Instance workbench (open console, start/stop, restart), removing duplicate primary/child cards and reducing misclicks; Minecraft, MCDR, port, and runtime settings remain in per-instance detail tabs.
- Standalone control-center restart: under Settings → Control Center Service, Restart Control Center reloads the management backend and configuration and refreshes the page without stopping running Minecraft, MCDR, or instance control agents; Shutdown Control Center only stops the instances registered and managed by the current Control Center plus its own Velocity process. It never scans or kills processes by name, so instances managed by other Control Centers are not affected.
- Instance deletion and missing-instance protection: the primary instance is protected from deletion; deleting an instance backs up critical configuration files first, optionally removes all instance data, and requires name entry, a confirmation checkbox, and multiple confirmations; manually deleting an instance directory, configuration, or workspace keeps its registration visible as Deleted, blocks start and other operations, and allows only stopping residual services or cleaning up the registration.
- Lifecycle notifications and page experience: MCDR and Minecraft start/stop, restart success/failure, and batch failures appear as dismissible floating notifications; page switches reset list scroll positions while the console keeps its own log position; ID-based bilingual localization covers the new deletion, missing-instance, and lifecycle UI.
- Cross-instance data sync: a dedicated page selects source and targets and provides four tabs for players and permissions, mods and plugins, world maps, and selected PrimeBackup snapshots. Whitelist, MCDR permissions, and MCDR plugins hot-reload online through `whitelist reload`, `!!MCDR reload permission`, and `!!MCDR reload plugin`; OP lists, bans, `server.properties` switches, Fabric mods, worlds, and backup snapshots stop services only when required. Every write requires preview and creates a pre-write backup, while scheduled sync stops only the instances involved in tasks that need a shutdown.
- Offline data and multi-server command audit: while an instance is stopped, players, whitelist, OP, bans, and MCDR permissions remain visible as read-only snapshots using the official `permissions.yml` format, with edit controls disabled. Local and multi-server command audit history stays available, and the audit page aggregates each instance SQLite audit log with instance, category, and keyword filters.
- Minecraft Server settings show the current MCDR launch command, allow custom JVM/server arguments, and edit common `server.properties` values such as MOTD, difficulty, game mode, player limit, view distance, whitelist, and online mode with automatic backups.
- Overview shows instance state, uptime, current identity, host environment, recent messages, paths, and quick actions.
- Accounts and Keys provides per-user notes, public-key file recognition, OpenSSH fingerprint preview, duplicate/owner detection, and merged `authorized_keys` guidance.
- Persistent mail-style message center for startup discovery, service lifecycle, configuration, security, and backup events.
- The Manager checks GitHub Releases after every Manager startup/restart and every Minecraft/MCDR startup or restart, with a 6-hour fallback interval and a 10-minute throttle for event-driven checks. When a newer version exists, a `NEW` badge appears on the version label and clicking it opens update settings. Checking for updates never downloads automatically; download and verification are explicit, and applying the update stops services, restarts the management web service, and loads the new version.

## Project Layout

```text
src/main                    Fabric mod adapter
src/agent                   Isolated Java Manager, HTTP API, Web UI
bridge                      MCDR Bridge plugin using structured PB APIs
vendor/MCDReforged          Pinned MCDReforged source snapshot
vendor/PrimeBackup          Pinned Prime Backup source snapshot
runtime                     Embedded CPython runtime build scripts and lock file
scripts                     Universal JAR and compatibility build scripts
tests                       Python Bridge tests
```

Localization pack schema, fallback rules, and external pack upgrades are documented in [docs/LOCALIZATION.md](docs/LOCALIZATION.md).

## Build

Requirements: Java 25+, Gradle Wrapper, and network access on the first build to download Minecraft/Fabric dependencies.

```powershell
.\gradlew.bat build
```

Outputs:

```text
build/libs/primebackup-server-porting-0.9.4-alpha.jar
build/agent/primebackup-agent.jar
```

Build the single universal release JAR (Minecraft 26.3 by default, declared compatible with `>=26.2 <27`):

```powershell
.\scripts\build-all.ps1
```

Also compile-check compatibility against 26.2, 26.3, and 26.4:

```powershell
.\scripts\build-all.ps1 -VerifyMatrix
```

The release JAR is written to `dist/primebackup-server-porting.jar`. Full runtime verification is currently performed on Minecraft 26.3 only.

Audit publishable repository content before release to confirm that it contains no test server, runtime instance, personal absolute path, private email address, or credential:

```powershell
.\scripts\audit-git-content.ps1
```

Rebuild only the embedded CPython venv runtime:

```powershell
.\runtime\build-embedded-venv.ps1
```

On Linux/macOS, Gradle automatically uses `runtime/build-embedded-venv.sh` to build a target-platform isolated Python runtime:

```bash
bash runtime/build-embedded-venv.sh
```

Build an importable runtime pack for another instance on the same platform:

```bash
bash runtime/build-cpython-runtime.sh
```

The ZIP is written to `dist/runtime/primebackup-runtime-cpython-3.13.11-<linux|macos>-<x64|arm64>.zip`. Runtime manifests declare their platform, and the Manager rejects mismatched operating systems or architectures.

## Run and First-Time Setup

1. Place the built Fabric mod JAR in the server `mods/` directory.
2. Start the server or run the generated quick-start script.
3. Open `http://127.0.0.1:25580/`; the console page shows MCDR and Minecraft startup progress.
4. Accept the Minecraft EULA and keep Managed mode as the default.
5. After setup, create remote management accounts in Settings if needed; external login is disabled by default.

On Windows, use `启动PrimeBackup.bat` or `Start-PrimeBackup.bat` in the server root. On Linux/macOS, use `Start-PrimeBackup.sh`. These files are generated dynamically by the Manager and contain no hard-coded absolute paths from the source repository.

Linux/macOS notes:

- The Manager, MCDR, Prime Backup, and Fabric mod use cross-platform Java/Python process APIs and support Linux and macOS server hosts on x64 and arm64.
- A JAR built on the target OS embeds that platform's isolated Python runtime. A Windows-built JAR contains the Windows runtime only; on Linux/macOS the Manager shows a visible system-Python fallback status and uses `python3`, or you can import a matching runtime ZIP from Settings.
- The generated shell launchers avoid GNU-only `seq`, support `curl` with a `wget` fallback, and open the browser with `xdg-open` or `open` when available.
- Shutdown tracks the MCDR descendant process tree with Java `ProcessHandle`. The Manager keeps running and reports an error unless both Minecraft and MCDR have actually exited.

## First-Run Protection and Single Instance

- If Minecraft is started through its original launch method first, the Fabric mod loads before the Manager exists. The mod writes a one-shot `bootstrapMode=ATTACHED_FROM_FABRIC` marker and then starts the Manager.
- For that first Manager session, only the attached Bridge and web console run. MCDR and a second Minecraft instance are not started, and the web UI shows the first-run protection banner with duplicate-start controls disabled. The Manager consumes and removes the marker on load, so the persistent mode setting remains unchanged.
- To switch to MCDR-managed mode, stop the original Minecraft server, click "Shutdown Manager Service" in the web UI, then run `启动PrimeBackup.bat` or `Start-PrimeBackup.ps1`. The launcher starts the Manager first; the Manager starts MCDR, and MCDR starts the single Minecraft server.
- Repeated quick-launch invocations are serialized with an OS-level lock (a named Mutex on Windows, a lock directory and PID check on Linux/macOS) plus health checks. If the Manager is already running or starting, the launcher only opens the web console and never creates duplicate Manager or Java processes.
- Both the top-bar service menu and Settings provide "Shutdown Control Center", which safely stops Minecraft and MCDR before exiting the independent Manager. In control-center mode, Settings → Control Center Service also provides "Restart Control Center" to reload the management backend without stopping running Minecraft and MCDR.

## Public Repository and Updates

This repository is public open source. The Settings page provides project repository and GitHub update controls using the public GitHub Releases API, so regular users do not need a token. The Manager checks for updates after every Manager startup/restart and every Minecraft/MCDR startup or restart, with a 6-hour fallback interval and a 10-minute throttle for event-driven checks. A newer version is marked with a `NEW` badge next to the version label; clicking the badge opens update settings. Checking for updates only queries release information and does not download automatically. After an explicit download and verification, applying the update stops Minecraft/MCDR, replaces the mod and Manager Agent, and automatically restarts the management web service into the new version.

- Public repositories can be checked without a GitHub token.
- Only if the repository or a fork is later made private would a read-only token need to be supplied by the runtime environment. Never write or commit a real token to repository files. The program reads it only from environment variables and never writes it to project files, API responses, or the message center.
- The repository can be overridden with `PRIMEBACKUP_GITHUB_REPOSITORY`; the default is `NarakoYo/PrimeBackupPorting`.

## Security and Privacy

- The management service listens on `127.0.0.1:25580` by default. APIs accept the random per-install token only in the `X-PrimeBackup-Token` header, not in URLs. WebSocket connections require a single-use 30-second ticket obtained from an authenticated POST.
- Loopback login bypass requires a direct loopback peer, a loopback `Host` header, and no proxy forwarding headers, preventing DNS-rebinding and reverse-proxy mistakes. Non-loopback clients must use an enabled account and password.
- User, external-login, and SSH public-key APIs enforce a local-owner boundary: signed-in remote accounts do not see the Users & Public Keys entry, and direct requests return `403 E_LOCAL_ADMIN_REQUIRED`.
- Private keys are never read or uploaded; only validated OpenSSH public keys are stored. SSH private-key login is verified locally by OpenSSH, then tunneled into the loopback management page.
- The merged public-key file is written to `config/primebackup/auth/authorized_keys` with owner-only permissions and refuses to overwrite symbolic links.
- Web assets run under a same-origin CSP with inline scripts and objects blocked, framing denied, `nosniff`, `no-referrer`, COOP/CORP, and a minimal permissions policy. The API client is a separate ES module and loads no external CDN assets.
- Passwords use salted PBKDF2-HMAC-SHA256, failed logins are rate-limited by source address, and disabling a user, resetting a password, or deleting an account revokes existing sessions.
- Update checks send no world data, account information, paths, or tokens to any non-GitHub destination.
- Build artifacts and repository source contain no personal absolute paths, private email addresses, test-instance tokens, or server saves.

## Multiple Instances on One Host

One host can run multiple Minecraft servers, MCDR instances, and management panels:

1. Give each server its own directory and `config/primebackup/` workspace.
2. Set a unique `port` (management UI), `bridgePort`, and `instanceName` in each `manager.properties`.
3. Set a unique `server-port` in each Minecraft `server.properties`.
4. The quick-launch single-instance lock is scoped to the server root, so different directories run independently while duplicate launches of the same instance only open the existing UI.

## Tests

```powershell
.\gradlew.bat test
python -m unittest discover -s tests -p "test_*.py"
node --check src/agent/resources/ui/app.js
```

## License

PrimeBackupPorting uses `LGPL-3.0-only`, matching upstream. MCDReforged and Prime Backup are also released under LGPL-3.0-only. The root `LICENSE` is identical to the upstream license files, and complete licenses and source snapshots are kept under `vendor/`. When redistributing this project or a combined distribution, retain the upstream copyright notices, licenses, and source acquisition information.

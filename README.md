# PrimeBackup Porting

**简体中文（默认）** | [English](#english)

<a id="zh-cn"></a>

> **当前版本：`0.8.3-alpha`（ALPHA 测试版）**
>
> 这是早期测试版本，接口、页面和数据组织仍可能调整。升级或测试前请先备份世界和配置。

## 项目源头与声明

本项目的核心功能来自以下开源上游仓库：

- [PrimeBackup](https://github.com/TISUnion/PrimeBackup)
- [MCDReforged](https://github.com/MCDReforged/MCDReforged)

衷心感谢 PrimeBackup、MCDReforged 的作者及贡献者将这些优秀项目开源，让本移植能够基于上游成果继续开发。PrimeBackup Porting 是社区移植与管理壳，并非上游作者的官方发行版。如上游作者或权利方对相关内容有任何顾虑，请通过本仓库 Issues 告知，我们会立即删除相关代码、构建产物或发布内容。

项目及组合发行版与上游协议一致，使用 `LGPL-3.0-only`。根目录 `LICENSE` 与 MCDReforged、Prime Backup 上游许可证保持一致。上游源码快照、提交固定信息和许可证保存在 `vendor/`：

- `vendor/MCDReforged`：MCDReforged 2.16.3，提交 `8522e1f8897602eddd9e782506b46ba350eaee81`
- `vendor/PrimeBackup`：Prime Backup 1.15.0，提交 `77d32a17143268a44e0b348c74241f084bb61513`
- `vendor/MCDReforged/LICENSE` 与 `vendor/PrimeBackup/LICENSE`

## 主要功能

- Fabric 模组 + 隔离 Java Manager + 真实 MCDR 2.16.3 + Prime Backup 1.15.0。
- 托管模式下 Manager 独立运行，再由 MCDR 启动 Minecraft；关闭 Minecraft 或 MCDR 不会关闭管理后台。
- 首次初始化扫描服务器根目录原启动脚本，安全提取 Java 启动参数并优先使用；不执行原脚本，不覆盖已有 MCDR 配置。
- 内置 CPython 3.13.11 虚拟环境，不依赖系统 Python；也支持系统 Python 和实验性 GraalPy 后端。
- MCDR 与 Minecraft 独立控制台、启停与重启控制、重要命令审计、白名单/OP/封禁/正版验证与权限管理。
- MCDR 官方插件目录浏览、版本选择、SHA-256 校验安装，以及本地上传的 MCDR 插件管理。
- PB 快照创建、恢复、删除、差异、标签、数据库维护和定时任务接口。
- 多用户远程管理、外部登录总开关、PBKDF2 密码、会话撤销与 OpenSSH 公钥管理。
- 持久邮件式消息中心，记录启动发现、服务生命周期、配置、安全与备份事件。
- Web 页面可通过 GitHub Release 检查更新、自动下载并校验更新包，并常驻提醒停止服务、应用更新和重启切换版本。

## 目录结构

```text
src/main                    Fabric 模组适配层
src/agent                   隔离 Java Manager、HTTP API、Web UI
bridge                      MCDR Bridge 插件（结构化调用 PB API）
vendor/MCDReforged          固定版本的 MCDR 源码快照
vendor/PrimeBackup          固定版本的 Prime Backup 源码快照
runtime                     内置 CPython 虚拟环境构建脚本与依赖锁文件
scripts                     通用 JAR 与多版本构建脚本
tests                       Python Bridge 测试
```

## 构建方法

要求：Java 25+、Gradle Wrapper，以及首次构建时访问网络下载 Minecraft/Fabric 依赖。

```powershell
.\gradlew.bat build
```

产物：

```text
build/libs/primebackup-server-porting-0.8.3-alpha.jar
build/agent/primebackup-agent.jar
```

构建单个通用发行包（默认 Minecraft 26.3，声明兼容 `>=26.2 <27`）：

```powershell
.\scripts\build-all.ps1
```

同时做 26.2、26.3、26.4 编译兼容检查：

```powershell
.\scripts\build-all.ps1 -VerifyMatrix
```

发行包输出到 `dist/primebackup-server-porting.jar`。当前只对 Minecraft 26.3 做完整运行验收。

单独重建内置 CPython venv 运行时：

```powershell
.\runtime\build-embedded-venv.ps1
```

## 运行与首次初始化

1. 将构建出的 Fabric 模组 JAR 放入服务端 `mods/`。
2. 启动服务器或运行生成的快速启动脚本。
3. 打开 `http://127.0.0.1:25580/`，控制台页面会显示 MCDR 与 Minecraft 的启动进度。
4. 接受 Minecraft EULA；托管模式保持默认即可。
5. 初始化完成后按需在设置页创建远程管理账号，外部登录默认关闭。

Windows 快速启动文件位于服务器根目录的 `启动PrimeBackup.bat` 或 `Start-PrimeBackup.bat`；Linux/macOS 使用 `Start-PrimeBackup.sh`。这些文件由管理器在运行期动态生成，不包含源码仓库中的固定绝对路径。

## 首次接入与单实例流程

- 如果先按原方式启动 Minecraft，服务器会先加载 Fabric 模组。模组发现 Manager 未运行后，会写入一次性的首次接入保护标记 `bootstrapMode=ATTACHED_FROM_FABRIC` 再启动 Manager。
- 本次 Manager 只运行旁挂 Bridge 并管理后台，不会启动 MCDR 或第二个 Minecraft；页面会显示“首次接入保护模式”并禁用重复启动按钮。Manager 读取该标记后会自动从配置文件清除，不会永久改变用户设置。
- 要切换到 MCDR 托管：先停止原 Minecraft，在网页点击“关闭管理服务”，然后运行 `启动PrimeBackup.bat` 或 `Start-PrimeBackup.ps1`。启动脚本会启动 Manager，Manager 再启动 MCDR，由 MCDR 启动唯一一个 Minecraft。
- 多次快速运行启动脚本时，Windows 使用命名 Mutex、Linux/macOS 使用锁目录和 PID 检测；如果 Manager 已启动或正在启动，只会打开管理页面，不会创建多个 Manager 或 Java 服务进程。
- 网页顶栏服务菜单和设置页都提供“关闭管理服务”，会先安全停止 Minecraft 与 MCDR，再退出独立管理服务并提示网页可关闭。

## 公开开源仓库与更新检查

本仓库已公开开源。Web 设置页提供“项目仓库与 GitHub 更新”，直接通过 GitHub 公开 Releases 接口检查新版本，普通用户无需配置令牌。发现新版本后会自动下载并校验安装包，下载完成后在页面顶部持续显示重启与替换提示；应用更新时会安全停止服务、替换模组并准备新的 Manager Agent，再运行一次启动脚本即可切换到最新版本。

- 公开仓库可直接检查，无需配置 GitHub Token。
- 只有后续将仓库或 fork 设为私有，才需要在运行环境中自行提供只读令牌；切勿将真实令牌写入或提交到仓库文件。程序只从环境变量读取，不写入项目、配置页面响应或消息中心。
- 仓库地址可用 `PRIMEBACKUP_GITHUB_REPOSITORY` 覆盖，默认 `NarakoYo/PrimeBackupPorting`。

## 安全与隐私

- 管理服务默认只监听 `127.0.0.1:25580`，所有 API 和 WebSocket 强制使用首次初始化随机生成的令牌。
- 本机回环访问免登录；非本机连接必须启用外部登录并验证账号密码。
- 不读取或上传私钥，只保存经过校验的 OpenSSH 公钥内容。
- 更新检查不发送世界数据、账号信息、路径或令牌内容到非 GitHub 目标。
- 构建产物和仓库源码不包含个人绝对路径、私人邮箱、测试实例令牌或服务器存档。

## 测试

```powershell
.\gradlew.bat test
python -m unittest discover -s tests -p "test_*.py"
node --check src/agent/resources/ui/app.js
```

## 许可证

PrimeBackupPorting 采用与上游一致的 `LGPL-3.0-only`。上游 MCDReforged 与 Prime Backup 同样以 LGPL-3.0-only 发布，根目录 `LICENSE` 与上游许可证文件一致，完整许可证与源码快照保存在 `vendor/`。继续分发本项目或其组合发行版时，请保留上游版权、许可证和对应源码获取说明。

---

<a id="english"></a>

# English

[简体中文](#zh-cn)

> **Current version: `0.8.3-alpha` (ALPHA)**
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
- Prime Backup snapshot creation, restore, deletion, diff, tags, database maintenance, and scheduled task APIs.
- Multi-user remote management, external-login master switch, PBKDF2 passwords, session revocation, and OpenSSH public-key management.
- Persistent mail-style message center for startup discovery, service lifecycle, configuration, security, and backup events.
- Web update checks through GitHub Releases, automatic package download and verification, and a persistent reminder to stop services, apply the update, and restart into the new version.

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

## Build

Requirements: Java 25+, Gradle Wrapper, and network access on the first build to download Minecraft/Fabric dependencies.

```powershell
.\gradlew.bat build
```

Outputs:

```text
build/libs/primebackup-server-porting-0.8.3-alpha.jar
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

Rebuild only the embedded CPython venv runtime:

```powershell
.\runtime\build-embedded-venv.ps1
```

## Run and First-Time Setup

1. Place the built Fabric mod JAR in the server `mods/` directory.
2. Start the server or run the generated quick-start script.
3. Open `http://127.0.0.1:25580/`; the console page shows MCDR and Minecraft startup progress.
4. Accept the Minecraft EULA and keep Managed mode as the default.
5. After setup, create remote management accounts in Settings if needed; external login is disabled by default.

On Windows, use `启动PrimeBackup.bat` or `Start-PrimeBackup.bat` in the server root. On Linux/macOS, use `Start-PrimeBackup.sh`. These files are generated dynamically by the Manager and contain no hard-coded absolute paths from the source repository.

## First-Run Protection and Single Instance

- If Minecraft is started through its original launch method first, the Fabric mod loads before the Manager exists. The mod writes a one-shot `bootstrapMode=ATTACHED_FROM_FABRIC` marker and then starts the Manager.
- For that first Manager session, only the attached Bridge and web console run. MCDR and a second Minecraft instance are not started, and the web UI shows the first-run protection banner with duplicate-start controls disabled. The Manager consumes and removes the marker on load, so the persistent mode setting remains unchanged.
- To switch to MCDR-managed mode, stop the original Minecraft server, click "Shutdown Manager Service" in the web UI, then run `启动PrimeBackup.bat` or `Start-PrimeBackup.ps1`. The launcher starts the Manager first; the Manager starts MCDR, and MCDR starts the single Minecraft server.
- Repeated quick-launch invocations are serialized with an OS-level lock (a named Mutex on Windows, a lock directory and PID check on Linux/macOS) plus health checks. If the Manager is already running or starting, the launcher only opens the web console and never creates duplicate Manager or Java processes.
- Both the top-bar service menu and Settings provide "Shutdown Manager Service", which safely stops Minecraft and MCDR before exiting the independent Manager and telling the browser it can be closed.

## Public Repository and Updates

This repository is public open source. The Settings page provides project repository and GitHub update controls using the public GitHub Releases API, so regular users do not need a token. When a new release is found, the update package is downloaded and verified automatically. A persistent banner then reminds you to stop services, apply the update, and restart with the latest version.

- Public repositories can be checked without a GitHub token.
- Only if the repository or a fork is later made private would a read-only token need to be supplied by the runtime environment. Never write or commit a real token to repository files. The program reads it only from environment variables and never writes it to project files, API responses, or the message center.
- The repository can be overridden with `PRIMEBACKUP_GITHUB_REPOSITORY`; the default is `NarakoYo/PrimeBackupPorting`.

## Security and Privacy

- The management service listens on `127.0.0.1:25580` by default, and every API and WebSocket request requires the random per-install token.
- Loopback access does not require login; non-loopback clients must use an enabled account and password.
- Private keys are never read or uploaded; only validated OpenSSH public keys are stored.
- Update checks send no world data, account information, paths, or tokens to any non-GitHub destination.
- Build artifacts and repository source contain no personal absolute paths, private email addresses, test-instance tokens, or server saves.

## Tests

```powershell
.\gradlew.bat test
python -m unittest discover -s tests -p "test_*.py"
node --check src/agent/resources/ui/app.js
```

## License

PrimeBackupPorting uses `LGPL-3.0-only`, matching upstream. MCDReforged and Prime Backup are also released under LGPL-3.0-only. The root `LICENSE` is identical to the upstream license files, and complete licenses and source snapshots are kept under `vendor/`. When redistributing this project or a combined distribution, retain the upstream copyright notices, licenses, and source acquisition information.

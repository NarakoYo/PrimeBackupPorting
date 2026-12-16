# PrimeBackup Porting

**简体中文（默认）** | [English](#english)

<a id="zh-cn"></a>

> **当前版本：`0.9.0-alpha`（早期测试版）**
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
- MCDR 高级配置覆盖完整内置 Handler 列表、插件目录、官方/自定义插件目录源、下载与缓存超时、pip 额外参数、自定义 Handler/Info Reactor；插件页可复制依赖冻结清单。
- 控制台命令目录按 MCDR 核心、Prime Backup、Minecraft 服务端和第三方插件分组，提供功能备注、来源筛选与即时搜索；插件卸载或禁用后旧命令自动消失。
- PB 快照创建、恢复、删除、差异、标签、数据库维护、可追踪结果的完整性验证和定时任务接口。
- 多用户远程管理、外部登录总开关、PBKDF2 密码、会话撤销与 OpenSSH 公钥管理。
- 登录页支持账号密码登录与 SSH 私钥隧道说明；私钥始终留在客户端，由 OpenSSH 本地验证，网页不上传私钥。
- 系统设置统一管理控制中心全局与浏览器偏好，实例的 Minecraft、MCDR、端口和运行参数集中在“实例管理”；主题默认跟随系统，支持明暗双主题、恢复跟随系统和动画偏好。
- 多服控制中心实验版：控制中心独立启动，初始服务端固定为主服核心并提供共享 Python/vendor 运行环境；各子实例保持独立 MCDR/PB 数据、世界和端口。左侧“当前服务器”卡片集中处理实例切换与启停，切换时保留当前页面；支持新建实例、缺失运行组件与依赖模组从主服补齐、平行服务器迁移、分组启停及 Fabric `/servers`、`/server <实例ID>` 切服。
- 可选 Velocity 代理模式：控制中心可从 PaperMC 官方下载并校验 SHA-256，独立安装、启停 Velocity；自动生成 Modern Forwarding 配置和随机转发密钥，按 Minecraft 版本从 Modrinth 下载校验 FabricProxy-Lite，并可备份后写入后端转发配置与 `server-ip=127.0.0.1` 安全加固。关闭代理时继续使用原版 Transfer。
- 启动脚本自动升级：启动前从 `mods/` 中最新的本模组 JAR 读取内嵌 Agent，比较版本文件与运行中控制中心 `/health`；发现新版本会先安全停服、等待旧控制中心退出，再替换 Agent 并启动新版本，支持 Windows、Linux 和 macOS。
- 实例管理页面重构：顶部“实例总览”以统一列表展示全部实例状态并负责选择当前实例，生命周期操作集中到“当前实例”操作台，提供打开控制台、启动/停止和重启，移除底部重复的主服与子实例卡片，降低误触；Minecraft、MCDR、端口和运行参数仍在选中实例的详情分类中维护。
- 控制中心独立重启：在“系统设置 → 控制中心服务”可单独重启控制中心，重载管理后台与配置并自动刷新页面，不停止运行中的 Minecraft、MCDR 和各实例控制代理；关闭控制中心仍会先安全停止全部实例与 Velocity。
- 跨实例玩家与权限同步：支持从来源实例勾选指定玩家或按 MCDR 权限等级批量筛选，再选择白名单、OP、封禁、MCDR 权限、服务器访问开关、Fabric Mod 和 MCDR 插件；默认不选任何项目，先预览后确认，写前备份，并按 UUID/昵称保持未选玩家不变。
- 离线数据与多服命令审计：实例关闭后，玩家、白名单、OP、封禁、权限与本地命令审计仍可从实例文件读取；审计页聚合各实例 SQLite 审计库，可按实例、类别和关键词筛选。
- 卡片外观独立设置：液态玻璃、柔光玻璃与经典面板作为独立卡片风格设置，不影响浅色/深色/节日主题；支持背景图上传（浏览器内压缩）、背景模糊/压暗、玻璃模糊和动画强度。
- Minecraft 服务器设置优先读取现有 `server.properties`，缺失或无法识别的值回退默认；可编辑附加 JVM/服务端参数并管理 MOTD、难度、游戏模式、人数、视距、白名单与正版验证等常用项；已有世界的目录名与世界种子为只读，修改前自动备份。
- 概览页显示实例状态、运行时长、当前身份、本机环境、最近消息、路径与快捷操作。
- 用户与公钥页支持指定用户、备注、公钥文件识别、OpenSSH 指纹预览、重复/归属检测和合并 `authorized_keys` 使用说明。
- 持久邮件式消息中心，记录启动发现、服务生命周期、配置、安全与备份事件。
- Manager 启动/重启、Minecraft 或 MCDR 启动/重启后都会后台检查一次 GitHub Release，并每 6 小时兜底检查；事件触发的检查有 10 分钟节流。发现新版本会显示 `NEW` 角标，点击版本号进入更新设置。检查更新不会自动下载，需手动下载并校验，确认后自动停止服务、重启管理服务并加载新版本。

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

语言包格式、回退规则和外置包升级方式见 [docs/LOCALIZATION.md](docs/LOCALIZATION.md)。

## 构建方法

要求：Java 25+、Gradle Wrapper，以及首次构建时访问网络下载 Minecraft/Fabric 依赖。

```powershell
.\gradlew.bat build
```

产物：

```text
build/libs/primebackup-server-porting-0.9.0-alpha.jar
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

发布前检查仓库内容，确保不包含测试服、运行期实例、个人绝对路径、私密邮箱或凭据：

```powershell
.\scripts\audit-git-content.ps1
```

单独重建内置 CPython venv 运行时：

```powershell
.\runtime\build-embedded-venv.ps1
```

Linux/macOS 构建会自动调用 `runtime/build-embedded-venv.sh`，为当前主机架构准备隔离 Python 运行时：

```bash
bash runtime/build-embedded-venv.sh
```

如需生成供其他同平台实例导入的独立运行时 ZIP 包：

```bash
bash runtime/build-cpython-runtime.sh
```

输出位于 `dist/runtime/primebackup-runtime-cpython-3.13.11-<linux|macos>-<x64|arm64>.zip`。运行时包写入 `primebackup-runtime.json` 平台标识，Manager 导入时会校验平台、入口路径和可执行权限，不匹配的包会被拒绝。

## 运行与首次初始化

1. 将构建出的 Fabric 模组 JAR 放入服务端 `mods/`。
2. 启动服务器或运行生成的快速启动脚本。
3. 打开 `http://127.0.0.1:25580/`，控制台页面会显示 MCDR 与 Minecraft 的启动进度。
4. 接受 Minecraft EULA；托管模式保持默认即可。
5. 初始化完成后按需在设置页创建远程管理账号，外部登录默认关闭。

Windows 快速启动文件位于服务器根目录的 `启动PrimeBackup.bat` 或 `Start-PrimeBackup.bat`；Linux/macOS 使用 `Start-PrimeBackup.sh`。这些文件由管理器在运行期动态生成，不包含源码仓库中的固定绝对路径。

多服实验模式会把 `PrimeBackupControl/`、实例配置、运行时、日志、端口锁和新实例目录全部限制在初始 Minecraft 服务端根目录内部；控制中心通过 `PrimeBackupControl/Start-PrimeBackup.bat` 或 `.sh` 启动，不再由第一个服务端模组拉起，也不会在实例根目录之外创建运行文件。

Linux/macOS 说明：

- Manager、MCDR、Prime Backup 和 Fabric 模组均使用跨平台 Java/Python 进程接口，支持 Linux x64/arm64 与 macOS x64/arm64 主机上的服务器部署。
- 在目标系统上构建的 JAR 会捆绑该平台的隔离 Python 运行时；在 Windows 上构建的 JAR 只包含 Windows 运行时。把它复制到 Linux/macOS 时，Manager 会显示“系统 Python 回退”提示并使用 `python3`，或可从设置页导入对应平台的运行时 ZIP。
- 快速启动脚本不依赖 GNU `seq`，兼容 macOS 的 BSD 工具与 Linux；健康检查优先使用 `curl`，缺失时回退 `wget`，浏览器打开命令兼容 `xdg-open` 与 `open`。
- Linux/macOS 下停止服务使用 Java `ProcessHandle` 跟踪 MCDR 子进程树；只有确认 Minecraft 与 MCDR 均已退出，管理后台才会退出。

## 首次接入与单实例流程

- 如果先按原方式启动 Minecraft，服务器会先加载 Fabric 模组。模组发现 Manager 未运行后，会写入一次性的首次接入保护标记 `bootstrapMode=ATTACHED_FROM_FABRIC` 再启动 Manager。
- 本次 Manager 只运行旁挂 Bridge 并管理后台，不会启动 MCDR 或第二个 Minecraft；页面会显示“首次接入保护模式”并禁用重复启动按钮。Manager 读取该标记后会自动从配置文件清除，不会永久改变用户设置。
- 要切换到 MCDR 托管：先停止原 Minecraft，在网页点击“关闭管理服务”，然后运行 `启动PrimeBackup.bat` 或 `Start-PrimeBackup.ps1`。启动脚本会启动 Manager，Manager 再启动 MCDR，由 MCDR 启动唯一一个 Minecraft。
- 多次快速运行启动脚本时，Windows 使用命名 Mutex、Linux/macOS 使用锁目录和 PID 检测；如果 Manager 已启动或正在启动，只会打开管理页面，不会创建多个 Manager 或 Java 服务进程。
- 网页顶栏服务菜单和设置页都提供“关闭控制中心”，会先安全停止 Minecraft 与 MCDR，再退出独立管理服务；控制中心模式下“系统设置 → 控制中心服务”还提供“重启控制中心”，只重载管理后台而不停止运行中的 Minecraft 与 MCDR。

## 公开开源仓库与更新检查

本仓库已公开开源。Web 设置页提供“项目仓库与 GitHub 更新”，直接通过 GitHub 公开 Releases 接口检查新版本，普通用户无需配置令牌。Manager 每次启动或重启、Minecraft/MCDR 每次启动或重启后都会后台检查一次，并每 6 小时兜底检查；事件触发的检查最多每 10 分钟执行一次，避免频繁访问 GitHub。发现新版本后，版本号旁会显示 `NEW` 角标，点击可跳转到更新设置。点击“检查更新”只查询版本，不会自动下载安装包；需要点击“下载更新”并校验后，再由用户确认停止服务、替换模组、重启管理后台与 Web 服务并加载新版本。

- 公开仓库可直接检查，无需配置 GitHub Token。
- 只有后续将仓库或 fork 设为私有，才需要在运行环境中自行提供只读令牌；切勿将真实令牌写入或提交到仓库文件。程序只从环境变量读取，不写入项目、配置页面响应或消息中心。
- 仓库地址可用 `PRIMEBACKUP_GITHUB_REPOSITORY` 覆盖，默认 `NarakoYo/PrimeBackupPorting`。

## 安全与隐私

- 管理服务默认只监听 `127.0.0.1:25580`。所有 API 只接受 `X-PrimeBackup-Token` 请求头中的随机令牌，不再接受 URL 查询参数令牌；WebSocket 需要先通过已认证 POST 获取 30 秒有效、仅可使用一次的连接票据。
- 本机免登录同时校验 TCP 回环来源、回环 `Host` 头与不存在代理转发头，防止 DNS 重绑定和反向代理误判；非本机连接必须启用外部登录并验证账号密码。
- 不读取或上传私钥，只保存经过校验的 OpenSSH 公钥内容；登录页的 SSH 私钥方式由本机 OpenSSH 客户端验证私钥，再通过端口转发进入回环管理页。
- 合并的公钥文件写入当前实例 `config/primebackup/auth/authorized_keys` 并限制为仅所有者可读写，拒绝覆盖符号链接。
- 网页资源使用同源 CSP、禁止内嵌脚本与对象、拒绝被 iframe 嵌入，并设置 `nosniff`、`no-referrer`、COOP/CORP 与最小化浏览器权限策略。前端 API 通信拆分为独立 ES 模块，不加载外部 CDN。
- 密码使用 PBKDF2-HMAC-SHA256 加盐哈希，登录失败按来源地址限流，禁用账号、重置密码和删除账号会撤销已有会话。
- 更新检查不发送世界数据、账号信息、路径或令牌内容到非 GitHub 目标。
- 网页、API 与 WebSocket 事件只返回实例相对路径或逻辑名称；主机绝对目录会在统一出口脱敏，日志、消息和更新结果同样不会显示本机路径。
- 构建产物和仓库源码不包含个人绝对路径、私人邮箱、测试实例令牌或服务器存档。

## 同机多实例

同一台电脑可以同时运行多个 Minecraft 服务器、多个 MCDR 和多个管理后台：

1. 每个服务器使用独立目录和独立 `config/primebackup/` 工作区，避免世界、插件和数据库混用。
2. 为每个实例的 `manager.properties` 设置不同的 `port`（管理后台）、`bridgePort`（Bridge）和 `instanceName`。
3. 为每个 Minecraft 实例的 `server.properties` 设置不同的 `server-port`。
4. 启动脚本的单实例锁基于服务器根目录隔离，不同目录的实例互不影响；同一实例重复运行只会打开已有的管理页面。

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

> **Current version: `0.9.0-alpha` (Early Access)**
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
- Console command catalogue groups MCDR core, Prime Backup, Minecraft server, and third-party plugin commands with descriptions, source filtering, and instant search; commands disappear automatically after a plugin is unloaded or disabled.
- Prime Backup snapshot creation, restore, deletion, diff, tags, database maintenance, trackable integrity validation, and scheduled task APIs.
- Multi-user remote management, external-login master switch, PBKDF2 passwords, session revocation, and OpenSSH public-key management.
- Login page offers password login and SSH private-key tunnel guidance; private keys stay on the client and are verified by OpenSSH, never uploaded to the web UI.
- System settings handle control-center-wide options and browser preferences, while per-instance Minecraft, MCDR, port, and runtime settings live in Instance Management; the theme follows the system by default and can be restored to system mode alongside light/dark and motion preferences.
- Experimental multi-server control center: the controller starts independently, fixes the initial server as the primary core and shared Python/vendor runtime host, and gives each child instance isolated MCDR/PB data, worlds, and ports. A compact sidebar server card switches and controls the active instance without forcing a page jump; new instances can copy missing runtime components and dependency mods from the primary server, import stopped parallel servers, and use group controls or Fabric `/servers` and `/server <instance-id>` switching.
- Optional Velocity proxy mode: the controller can download and SHA-256 verify the official Velocity build from PaperMC, manage its process independently, generate Modern Forwarding secrets, install version-matched FabricProxy-Lite from Modrinth, and back up before writing backend forwarding settings or `server-ip=127.0.0.1` hardening. Native Transfer remains the fallback when Velocity is disabled.
- Self-updating launchers: before startup, the script reads the embedded agent from the newest PrimeBackup Porting JAR in `mods/`, compares its version with the running control center `/health`, safely stops services and waits for the old process to exit when an update is detected, then swaps the agent and starts the new version on Windows, Linux, and macOS.
- Instance Management redesign: a unified Fleet Overview list selects the active instance and shows status, while lifecycle actions are centralized in the Current Instance workbench (open console, start/stop, restart), removing duplicate primary/child cards and reducing misclicks; Minecraft, MCDR, port, and runtime settings remain in per-instance detail tabs.
- Standalone control-center restart: under Settings → Control Center Service, Restart Control Center reloads the management backend and configuration and refreshes the page without stopping running Minecraft, MCDR, or instance control agents; Shutdown Control Center still stops all instances and Velocity safely first.
- Selective cross-instance access sync: choose specific players or filter by MCDR permission level, then select whitelist, OP, ban, MCDR permission, server-switch, Fabric mod, or MCDR plugin sections. Nothing is selected by default; preview, explicit confirmation, and backups are required, and unselected players remain untouched.
- Offline data and multi-server command audit: players, whitelist, OP, bans, permissions, and local command audit history remain readable while an instance is stopped; the audit page aggregates each instance's SQLite audit log with instance, category, and keyword filters.
- Independent card appearance: liquid glass, soft glass, and classic panel styles are independent from the light/dark theme; background image upload (compressed in-browser), background blur/dim, glass blur, and animation-level settings are supported.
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
build/libs/primebackup-server-porting-0.9.0-alpha.jar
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

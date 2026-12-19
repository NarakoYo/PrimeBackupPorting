# PrimeBackup Porting

<p align="center">
  <a href="README.md"><strong>简体中文</strong></a> | <a href="README.en.md">English</a>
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

> **当前版本：`0.9.4-alpha`（早期测试版）**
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
- 控制台终端独立滚动、自动跟随最新输出但保留向上翻阅与文本选区，支持复制/全选/粘贴右键菜单和鼠标中键复制粘贴；命令目录与 RCON 收进输入框旁的“命令帮助”弹窗，支持功能备注、来源筛选与即时搜索，插件卸载或禁用后旧命令自动消失。
- PB 快照创建、恢复、删除、差异、标签、数据库维护、可追踪结果的完整性验证和可视化定时备份配置：支持固定间隔、日历 Crontab、随机延迟、在线玩家与 Carpet 假人排除规则、备份前提示和计划备份保留清理；保存时保留配置备份并在 MCDR 在线时自动重载 PrimeBackup 插件。
- 插件入口动态显示：读取实例 MCDR 插件目录，PrimeBackup 等插件未安装、禁用或删除后自动隐藏对应备份、数据库、定时备份和快照同步入口与界面，相关 API 同步拒绝操作。
- 多用户远程管理、外部登录总开关、PBKDF2 密码、会话撤销与 OpenSSH 公钥管理；用户与公钥管理仅限服务器本机或已验证的 SSH 隧道，远程账号不可查看或调用。
- 登录页支持账号密码登录与 SSH 私钥隧道说明；私钥始终留在客户端，由 OpenSSH 本地验证，网页不上传私钥。
- 系统设置统一管理控制中心全局配置，实例的 Minecraft、MCDR、端口和运行参数集中在“实例管理”。
- 多服控制中心实验版：控制中心独立启动，初始服务端固定为主服核心并提供共享 Python/vendor 运行环境；各子实例保持独立 MCDR/PB 数据、世界、端口和玩家白名单/权限。左侧“当前服务器”卡片集中处理实例切换与启停，切换时保留当前页面；支持新建实例、缺失运行组件与依赖模组从主服补齐、平行服务器迁移、分组启停及 Fabric `/servers`、`/server <实例ID>` 切服。玩家执行切服只会转移自己，目标实例会校验封禁与白名单并给出游戏内提示；每个实例可在“实例管理 → 网络与端口”单独配置对外切服地址，留空时使用控制中心公共主机名和该实例端口。
- 可选 Velocity 代理模式：控制中心可从 PaperMC 官方下载并校验 SHA-256，独立安装、启停 Velocity；自动生成 Modern Forwarding 配置和随机转发密钥，按 Minecraft 版本从 Modrinth 下载校验 FabricProxy-Lite，并可备份后写入后端转发配置与 `server-ip=127.0.0.1` 安全加固。关闭代理时继续使用原版 Transfer。
- 启动脚本自动升级：启动前从 `mods/` 中最新的本模组 JAR 读取内嵌 Agent，比较版本文件与运行中控制中心 `/health`；发现新版本会先安全停服、等待旧控制中心退出，再替换 Agent 并启动新版本，支持 Windows、Linux 和 macOS。
- 实例管理页面重构：顶部“实例总览”以统一列表展示全部实例状态并负责选择当前实例，生命周期操作集中到“当前实例”操作台，提供打开控制台、启动/停止和重启，移除底部重复的主服与子实例卡片，降低误触；Minecraft、MCDR、端口和运行参数仍在选中实例的详情分类中维护。
- 控制中心独立重启：在“系统设置 → 控制中心服务”可单独重启控制中心，重载管理后台与配置并自动刷新页面，不停止运行中的 Minecraft、MCDR 和各实例控制代理；关闭控制中心只会安全停止当前控制中心注册并托管的实例与自管 Velocity，不会按进程名全局清理，也不会误杀其他控制中心管理的实例。
- 实例删除与失效保护：主实例受保护不可删除；删除前自动备份关键配置文件，可选是否永久删除全部实例数据，并要求名称确认、勾选确认与多次二次确认；手动删除实例目录、配置或工作区后，列表保留登记并标记“已删除”，屏蔽启动等操作，仅允许停止残留服务或清理登记。
- 生命周期飘窗与页面体验：MCDR、Minecraft 的启动成功/关闭、重启成功/失败及批量失败会显示可关闭的飘窗提醒；切换页面时列表滚动位置自动复位，控制台保留自身日志滚动位置；中英文本地化采用 ID 索引并覆盖新增删除、失效和生命周期界面。
- 跨实例数据同步：独立“跨实例同步”页面统一选择来源与目标，提供玩家与权限、Mod 与插件、地图同步和指定 PrimeBackup 快照四类页签；白名单、MCDR 权限与 MCDR 插件在实例运行时通过 `whitelist reload`、`!!MCDR reload permission`、`!!MCDR reload plugin` 在线热重载，OP、封禁、`server.properties` 开关、Fabric Mod、地图与备份快照仍按需停服；所有写入先预览并在修改前自动备份，定时同步只停止确实需要停服的任务相关实例。
- 离线数据与多服命令审计：实例关闭后，玩家、白名单、OP、封禁与 MCDR 权限仍按官方 `permissions.yml` 格式读取并只读展示，编辑入口保持禁用；本地与多服命令审计历史仍可查看，审计页聚合各实例 SQLite 审计库并支持实例、类别和关键词筛选。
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
build/libs/primebackup-server-porting-0.9.4-alpha.jar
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
- 用户、外部登录总开关与 SSH 公钥接口采用本机管理员边界：远程已登录账号不会显示“用户与公钥”入口，直接请求相关接口也会返回 `403 E_LOCAL_ADMIN_REQUIRED`。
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

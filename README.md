# PrimeBackup Porting

> **当前版本：`0.8.1-alpha`（ALPHA 测试版）**
>
> 这是早期测试版本，接口、页面和数据组织仍可能调整。升级或测试前请先备份世界和配置。

## 项目源头与声明

本项目的核心功能来自以下开源上游仓库，优先阅读和遵循上游文档与许可证：

- **Prime Backup 备份插件（源头仓库）**：<https://github.com/TISUnion/PrimeBackup>
- **MCDReforged（MCDR，前置运行框架）**：<https://github.com/MCDReforged/MCDReforged>
- **本移植项目仓库（公开开源）**：<https://github.com/NarakoYo/PrimeBackupPorting>

PrimeBackup Porting 是面向 Fabric 26.2 至 26.x 的社区移植与管理壳，不是上游作者的官方发行版，与上游作者不存在隶属、授权代理或商业担保关系。若上游作者或任何权利方认为本项目内容侵犯其权利，请通过本仓库 Issues 联系维护者，确认后会立即删除相关代码、构建产物或发布内容。

项目及组合发行版与上游协议一致，使用 `LGPL-3.0-only`。根目录 `LICENSE` 与 MCDReforged、Prime Backup 上游许可证保持一致。上游源码快照、提交固定信息和许可证保存在 `vendor/`：

- `vendor/MCDReforged`：MCDReforged 2.16.3，提交 `8522e1f8897602eddd9e782506b46ba350eaee81`
- `vendor/PrimeBackup`：Prime Backup 1.15.0，提交 `77d32a17143268a44e0b348c74241f084bb61513`
- `vendor/MCDReforged/LICENSE` 与 `vendor/PrimeBackup/LICENSE`

## 版本规范

- 当前首个公开发布版本为 `0.8.0-alpha`，页面和模组元数据中会醒目标注 ALPHA 测试版。
- Beta 测试版使用 `-beta` 后缀，同样需要醒目标注；稳定版不带预发布后缀。
- 后续如无明确的大版本或功能版本要求，只递增版本号最后一位（小版本/补丁位），例如 `0.8.0` 之后的常规修复使用 `0.8.1`、`0.8.2`。
- 预发布阶段的小修复可递增预发布序号，例如 `0.8.0-alpha.1`、`0.8.0-alpha.2`。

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
- Web 页面显示当前版本、上游与项目仓库链接，并可通过 GitHub Release 检查更新；更新后页面会自动重新加载避免缓存旧界面。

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

以下内容不会提交到 Git，也不会进入 GitHub 仓库：

- `TestServer/` 测试服务端、世界、日志、配置、测试 JAR 和本地数据
- `runtime/cache/`、`runtime/stage/` 及虚拟环境展开目录
- `build/`、`dist/`、`.gradle/`、`__pycache__/`、本地数据库和日志
- `manager.properties`、`manager-messages.json`、`manager-users.json` 等运行期实例信息

## 构建方法

要求：Java 25+、Gradle Wrapper，以及首次构建时访问网络下载 Minecraft/Fabric 依赖。

```powershell
.\gradlew.bat build
```

产物：

```text
build/libs/primebackup-server-porting-0.8.1-alpha.jar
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

## 公开开源仓库与更新检查

本仓库已公开开源。Web 设置页提供“项目仓库与 GitHub 更新”，直接通过 GitHub 公开 Releases 接口检查新版本，普通用户无需配置令牌。

- 公开仓库可直接检查。
- 如果后续将仓库或 fork 设为私有，才需要在运行 Manager 的环境中设置只读 GitHub Token：

```powershell
$env:GITHUB_TOKEN = "你的只读令牌"
```

也支持 `PRIMEBACKUP_GITHUB_TOKEN`。令牌只从环境变量读取，不写入项目、配置页面响应或消息中心。仓库地址可用 `PRIMEBACKUP_GITHUB_REPOSITORY` 覆盖，默认 `NarakoYo/PrimeBackupPorting`。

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

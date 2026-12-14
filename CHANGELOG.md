# Changelog

## 0.8.6-alpha

- 修复快速启动脚本等待内部启动器时被长期阻塞的问题，重复运行后启动器进程会正常退出，不再遗留隐藏 PowerShell 进程。

## 0.8.5-alpha

- 修复快速启动脚本打开浏览器时可能阻塞 PowerShell 进程的问题，重复执行时启动器会及时退出。

## 0.8.4-alpha

- 修复 Web 关闭管理服务后 HTTP 调度线程仍保持 JVM 存活的问题，现在安全停服后会真正退出 Manager 进程。

## 0.8.3-alpha

- 新增 Web 端“关闭管理服务”，安全停止 Minecraft/MCDR 后退出独立 Manager，并保留网页关闭提示。
- 快速启动脚本增加操作系统级单实例锁和健康检查，避免重复运行产生多个 Manager/Java 进程。
- 首次从 Fabric 模组启动时自动进入一次性旁挂保护模式，避免在已有 Minecraft 运行的情况下再次启动服务端；下次通过启动脚本即可切换为 MCDR 托管。

## 0.8.2-alpha

- Fabric 26.2+ 模组与隔离 Java Manager，托管真实 MCDReforged 和 Prime Backup。
- 内置 CPython 虚拟环境，支持 PB 备份、恢复、差异、标签、定时任务和数据库维护。
- 支持 MCDR 权限、插件目录、白名单、OP、封禁、正版身份验证和命令审计。
- 支持原启动脚本识别、双控制台、持久消息中心、多用户登录与 SSH 公钥。
- 支持 GitHub Release 更新检查、自动下载与校验、更新暂存和重启切换提醒。

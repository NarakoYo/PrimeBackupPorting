# Changelog

## 0.8.1-alpha

- 版本号更新到 `0.8.1-alpha`，用于验证从 `0.8.0-alpha` 到新版本的 GitHub Release 更新检测链路。
- 保持 ALPHA 预发布标识，沿用 `0.8.0-alpha` 的全部功能与修复。

## 0.8.0-alpha

首个 Alpha 测试版本。

### 新增

- 首次初始化扫描原服务器启动脚本并安全提取 Java 启动参数，已有 MCDR 配置不覆盖。
- Web 消息中心：未读徽标、筛选、详情弹窗、全部已读和删除，持久化保存最近 500 条消息。
- Web 页面与模组元数据展示当前版本、上游来源和项目 GitHub 仓库地址。
- GitHub Release 更新检查；公开仓库直接检查，私有 fork 支持通过 `GITHUB_TOKEN` 或 `PRIMEBACKUP_GITHUB_TOKEN` 认证检查。
- 管理器重启或版本变化后，Web 页面自动刷新以避免加载旧缓存。
- API、JS、CSS 使用版本查询参数与 `no-store` 缓存策略。

### 修复

- 修复 MCDR 设置保存时出现 `Unknown config key: 'all' at index 1` 的问题；调试选项现在作为完整 `debug` 字典合并写入。
- 清理内置 CPython 虚拟环境中的构建机绝对路径、字节码缓存、激活脚本和不需要的控制台入口。

### 项目规范

- 增加仓库忽略规则、版权与删除声明、构建说明和版本化规范。
- 常规维护默认只递增版本号最后一位，Alpha/Beta 预发布版本在模组与 Web 界面醒目标注。

# 本地化语言包 / Localization Packs

PrimeBackup Porting 使用独立于代码的版本化 JSON 语言包，内置 `zh_cn` 与英文预览包，并支持在实例目录放置或通过设置页导入外置语言包。

正式方案采用语义消息 ID（与 i18next 的键路径、FormatJS/Intl 的消息 ID、Mozilla Fluent 的消息 ID 同类的做法），例如 `instance.overview.title`、`sync.schedule.enabled`。代码通过 `t(id, variables)` 或 `data-i18n` 绑定 ID，不再要求新功能把中文原文当作索引。旧语言包里的 `text` 中文源文本映射仅作为兼容层保留，后续新功能不再扩展该字段。

## 目录与优先级

- 内置语言包：`src/agent/resources/i18n/zh_cn.json`、`en_us.json`
- 外置语言包：`config/primebackup/locales/<locale>.json`
- 当前语言：`manager.properties` 的 `uiLocale`，默认 `zh_cn`
- 合并顺序：基础中文 -> `fallback` 链 -> 当前语言包
- 外置语言包会覆盖同名的内置语言包；缺失的键继续回退，不会导致页面空白
- 可通过 Web“设置 -> 语言与本地化”选择界面语言、导入 JSON 或重新加载语言包

## 语言包格式

```json
{
  "schemaVersion": 1,
  "locale": "xx_test",
  "name": "Test Language",
  "htmlLang": "xx",
  "packVersion": "4",
  "fallback": "zh_cn",
  "text": {
    "旧版兼容文本": "Legacy compatibility text"
  },
  "messages": {
    "nav.overview": "Overview",
    "instance.overview.title": "Instances",
    "update.stateStaged": "Update staged at {path}; restart the Manager to load the new version."
  },
  "patterns": [
    {
      "pattern": "^发现新版本 (.+)$",
      "flags": "i",
      "replacement": "New version available: $1"
    }
  ]
}
```

### 字段说明

- `schemaVersion`：当前固定为 `1`。管理服务只加载明确支持的 schema，未来升级时可增加兼容转换后再提升版本号。
- `locale`：小写字母、数字、下划线或连字符组成的语言代码，必须与文件名一致，例如 `en_us.json`。
- `name`：设置页显示名称。
- `htmlLang`：写入页面 `<html lang>` 的标准语言标签。
- `packVersion`：语言包自身的内容版本，可在不修改主程序的情况下升级文案；内置语言包当前为 `4`。
- `fallback`：缺失文本时使用的回退语言，默认回退到 `zh_cn`。
- `messages`：**正式消息 ID 目录**。按命名空间组织语义 ID，例如 `nav.*`、`instance.*`、`sync.schedule.*`、`globalSearch.*`、`settings.*`、`update.*`、`theme.*`；占位符格式为 `{name}`。
- `text`：**旧版兼容字段**。按界面源文本精确替换，供已迁移前的旧页面使用；新功能不应再新增 `text` 条目。
- `patterns`：按顺序执行的正则替换，适合处理带动态变量的旧文本。`flags` 仅支持 `i`、`m`、`s`。

## ID 绑定方式

静态页面使用属性绑定，避免在代码中写死显示文本：

```html
<h2 data-i18n="instance.overview.title">实例总览</h2>
<input data-i18n-placeholder="globalSearch.placeholder" placeholder="搜索...">
<span data-i18n="instance.manage.autoStart">启动策略说明</span>
```

动态内容使用 `t`：

```js
const title = t("instance.overview.title", null, "实例总览");
const message = t("update.stateStaged", { path: displayPath(path) });
```

运行时只对新增/变化的 DOM 增量应用 ID 与兼容翻译；当界面语言为源语言 `zh_cn` 且内置包没有旧版 `text` 映射时，会跳过整页旧文本扫描。这样既保留旧语言包兼容，也避免每次 DOM 更新都全量遍历页面文本。

## 限制与升级建议

- 单个语言包最大 512 KiB；`text` 与 `messages` 合计不超过 6000 条；`patterns` 不超过 256 条。
- 键长度不超过 256 字符，文本值不超过 8192 字符，正则长度不超过 256 字符。
- 导入时只写入实例的 `config/primebackup/locales/<locale>.json`，不接受路径分隔符或 `..`。
- 仅升级文案时保持 `schemaVersion: 1`，递增 `packVersion` 即可；新条目不存在的旧语言包会自动回退到 `fallback` 与 `zh_cn`。
- 新增界面文案优先增加语义 `messages` ID，并在中文基线中提供默认值；不要依赖中文原文匹配来开发新功能。
- 需要改变字段结构（例如引入嵌套目录、复数规则或新的模板语法）时再提升 `schemaVersion`，由管理服务做兼容转换。
- 语言包不包含脚本、HTML 或可执行模板，只允许纯文本和受限制的正则替换。

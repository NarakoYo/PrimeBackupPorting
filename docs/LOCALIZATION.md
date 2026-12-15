# 本地化语言包 / Localization Packs

PrimeBackup Porting 使用独立于代码的版本化 JSON 语言包，内置 `zh_cn` 与英文预览包，并支持在实例目录放置或通过设置页导入外置语言包。

## 目录与优先级

- 内置语言包：`src/agent/resources/i18n/zh_cn.json`、`en_us.json`
- 外置语言包：`config/primebackup/locales/<locale>.json`
- 当前语言：`manager.properties` 的 `uiLocale`，默认 `zh_cn`
- 合并顺序：基础中文 -> `fallback` 链 -> 当前语言包
- 外置语言包会覆盖同名的内置语言包；缺失的键继续回退，不会导致页面空白
- 可通过 Web“设置 -> 外观与动画 -> 语言与本地化”选择语言、导入 JSON 或重新加载语言包

## 语言包格式

```json
{
  "schemaVersion": 1,
  "locale": "xx_test",
  "name": "Test Language",
  "htmlLang": "xx",
  "packVersion": "1",
  "fallback": "zh_cn",
  "text": {
    "概览": "Overview"
  },
  "messages": {
    "channel.alpha": "Early Access"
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
- `packVersion`：语言包自身的内容版本，可在不修改主程序的情况下升级文案。
- `fallback`：缺失文本时使用的回退语言，默认回退到 `zh_cn`。
- `text`：按界面源文本精确替换，覆盖静态页面、按钮、标签、提示框和动态 DOM 文本。
- `messages`：稳定消息键到文本的映射，供前端 `t(key, variables)` 与后续功能使用；占位符格式为 `{name}`。
- `patterns`：按顺序执行的正则替换，适合处理带动态变量的旧文本。`flags` 仅支持 `i`、`m`、`s`。

## 限制与升级建议

- 单个语言包最大 512 KiB；`text` 与 `messages` 合计不超过 6000 条；`patterns` 不超过 256 条。
- 键长度不超过 256 字符，文本值不超过 8192 字符，正则长度不超过 256 字符。
- 导入时只写入实例的 `config/primebackup/locales/<locale>.json`，不接受路径分隔符或 `..`。
- 仅升级文案时保持 `schemaVersion: 1`，递增 `packVersion` 即可。
- 需要增加新的消息键时，先发布新程序并保持旧语言包可回退；需要改变字段结构时再提升 `schemaVersion`。
- 语言包不包含脚本、HTML 或可执行模板，只允许纯文本和受限制的正则替换。

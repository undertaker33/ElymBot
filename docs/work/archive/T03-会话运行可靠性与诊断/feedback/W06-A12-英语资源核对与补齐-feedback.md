# W06 · A12 英语资源核对与补齐 Feedback

## 2026-12-09 · 基线 `cbc41f5`（A12 英语 UI 资源补齐切片）

### 授权范围与实施边界

- 仅执行 A12 英语 UI 字符串资源补齐，不改动默认语言资源（`app/src/main/res/values/`）、Kotlin 源码、设置路由、`AndroidManifest.xml`、按应用语言切换机制、已完整覆盖的常见问题文案、诊断报告/提示词、QQ 协议文本或用户/模型内容。
- 保留全部既有 `values-en/` 译文与术语约定（`Configuration`、`Platforms`、`Plugins`、`Settings`、`Text chat`、`Add model service`、`Checkpoints` 等），未执行 Gradle 构建、ADB 设备操作或 Git 写入。
- 涉及文件全部位于 `app/src/main/res/values-en/` 许可范围内；`elymbot_background_strings.xml`（5/5）与 `elymbot_message_notification_strings.xml`（4/4）在基线 `cbc41f5` 已 100% 覆盖，本次未触碰。

### 全模块统计（`:app`，基线 `cbc41f5`）

| 指标 | 补齐前 | 补齐后 | 说明 |
| --- | ---: | ---: | --- |
| 默认资源总键数（`values/`，7 份字符串 XML） | 636（628 `<string>`，8 `<plurals>`） | 636（628 `<string>`，8 `<plurals>`） | 未改动默认资源 |
| 英语资源总键数（`values-en/`） | 430（427 `<string>`，3 `<plurals>`，4 份 XML） | 622（614 `<string>`，8 `<plurals>`，7 份 XML） | 新增 192 键（187 `<string>`，5 `<plurals>`） |
| 需翻译键覆盖（含中文或全角标点） | 412 / 604（68.2%） | **604 / 604（100.0%）** | 缺失需翻译键降至 **0** |
| 全键覆盖（含刻意回退的非语言项） | 430 / 636（67.6%） | **622 / 636（97.8%）** | 剩余 14 键均为刻意沿用默认值的非语言项 |
| 重复键 / 孤立英文键 / 英文文件含中文或全角标点 | 0 / 0 / 0 | **0 / 0 / 0** | 全部英文 XML 无 BOM UTF-8 且格式合法 |

#### 按默认资源文件分布（补齐后合并键集核对）

| 默认资源文件（`app/src/main/res/values/`） | 默认键数 | `values-en/` 覆盖 | 剩余未覆写 | 剩余说明 |
| --- | ---: | ---: | ---: | --- |
| `elymbot_background_strings.xml` | 5 | 5 | 0 | 基线已完整 |
| `elymbot_chat_composer_strings.xml` | 2 | 2 | 0 | 本次新建对应英文文件（+2） |
| `elymbot_message_notification_strings.xml` | 4 | 4 | 0 | 基线已完整 |
| `elymbot_persona_form_strings.xml` | 3 | 3 | 0 | 本次新建对应英文文件（+3） |
| `elymbot_persona_tag_strings.xml` | 13 | 12 | 1 | `elym_tag_with_prefix`（`#%1$s`） |
| `elymbot_ui_strings.xml` | 335 | 325 | 10 | 10 项非语言回退键；本次补齐 162 键（含全角括号 `elym_http_issue`） |
| `strings.xml` | 274 | 271 | 3 | 3 项非语言回退键；本次补齐 13 键 |

> 注：既有 `values-en/strings.xml` 中存放了 153 个默认定义位于 `values/elymbot_ui_strings.xml` 的历史英文键；本次保持原有键位不搬迁，仅在各自对应文件中增量补齐缺失键。补齐后各英文文件实际键数：`elymbot_background_strings.xml` 5、`elymbot_chat_composer_strings.xml` 2、`elymbot_message_notification_strings.xml` 4、`elymbot_persona_form_strings.xml` 3、`elymbot_persona_tag_strings.xml` 12（11s+1p）、`elymbot_ui_strings.xml` 172（168s+4p）、`strings.xml` 424（422s+2p），合计 622 键。

### 剩余 14 项未覆写键（刻意非语言回退）

| 默认文件 | 资源键 | 默认值 | 保留原因 |
| --- | --- | --- | --- |
| `elymbot_persona_tag_strings.xml` | `string:elym_tag_with_prefix` | `#%1$s` | 纯符号格式模板 |
| `elymbot_ui_strings.xml` | `string:elym_base_url` | `Base URL` | 通用英文技术标签 |
| `elymbot_ui_strings.xml` | `string:elym_command_persona_entry` | `%1$d · %2$s%3$s` | 纯占位符格式模板 |
| `elymbot_ui_strings.xml` | `string:elym_command_checkpoint_entry` | `%1$d%2$s` | 纯占位符格式模板 |
| `elymbot_ui_strings.xml` | `string:elym_key` | `API Key` | 通用英文技术标签 |
| `elymbot_ui_strings.xml` | `string:elym_provider_deepseek` | `DeepSeek` | 品牌专名 |
| `elymbot_ui_strings.xml` | `string:elym_provider_groq` | `Groq` | 品牌专名 |
| `elymbot_ui_strings.xml` | `string:elym_provider_openai` | `OpenAI` | 品牌专名 |
| `elymbot_ui_strings.xml` | `string:elym_provider_openrouter` | `OpenRouter` | 品牌专名 |
| `elymbot_ui_strings.xml` | `string:elym_role_summary` | `%1$s · %2$s` | 纯占位符格式模板 |
| `elymbot_ui_strings.xml` | `string:elym_url_hint` | `https://api.example.com/v1` | 示例 URL |
| `strings.xml` | `string:app_name` | `ElymBot` | 应用品牌名 |
| `strings.xml` | `string:elym_about_version` | `v%1$s` | 版本号前缀模板 |
| `strings.xml` | `string:elym_about_mit` | `MIT` | 已标记 `translatable="false"` |

### 核心页面核对结果（全部 29 份引用资源的源码文件均达到 `miss_trans = 0`）

- **设置与关于（`ElymBotSettings.kt` 19/19、`ElymBotAbout.kt` 17/20 + 3 非语言项）**：`Settings`、`Appearance`、`Follow system` / `Light` / `Dark`、`Command names`、`List commands`、`Create checkpoint`、`Return to current checkpoint`、`Switch persona`、`About`、`Project links`、`Source code`、`Releases`、`Open-source license`、`No app available to open this link`。
- **人格库、表单、标签与会话（`PersonaGallery.kt` 18/19 + 1、`PersonaForm.kt` 19/19、`PersonaTagField.kt` 8/8、`PersonaSessions.kt` 23/23）**：`Personas`、`All`、`Favorites`、`Active`、`New`、`Create persona`、`Edit persona`、`Delete persona`、`Basic info`、`Images`、`Usage`、`Set as global persona`、`Add tag` / `Choose tags` / `Selected only`、`Selected tags: %1$d`、`Sessions`、`New session`、`Rename session`、`%1$d session(s) selected`、`This will delete %1$d selected session(s)...`。
- **聊天、输入栏、检查点与指令（`ElymBotChat.kt` 29/29、`ChatMessages.kt` 24/24、`ChatComposer.kt` 6/6、`ChatCheckpoints.kt` 10/10、`CommandTextProvider.kt` 11/13 + 2）**：`Chat`、`Type a message`、`Add`、`Commands`、`Add image`、`Send`、`Stop`、`Waiting for reply`、`Stopped`、`Interrupted`、`Checkpoints`、`Checkpoint %1$d`、`Restore checkpoint %1$d?`、`Keeps %1$d context message(s)`、`" (current)"`（保留前导空格适配 `%1$d · %2$s%3$s` 与 `%1$d%2$s`）、`Invalid command arguments. Use /%1$s for help.`。
- **配置与模型（`ElymBotConfiguration.kt` 7/7、`ElymBotModels.kt` 47/55 + 8）**：`Configuration`、`Models`、`Context`、`Tools`、`Model services`、`Model roles`、`Text chat` / `Text chat model`、`Vision` / `Vision model`、`Probe capabilities`、`Probing`、`Kimi (Moonshot)`、`Alibaba Cloud Model Studio (Beijing)`、`%1$s (HTTP %2$d)`、`%1$d model(s) found`。
- **平台/QQ、定时任务、插件与首次引导（`ElymBotPlatforms.kt` 77/77、`QqPolicyEditor.kt` 67/67、`QqDirectoryPicker.kt` 15/15、`ElymBotScheduledTasks.kt` 57/57、`ScheduledTaskEditor.kt` 22/22、`ElymBotPlugins.kt` 102/102、`ElymBotHelp.kt` 41/42 + 1、`AppUpdatePrompt.kt` 22/24 + 2）**：原有缺口均为共享控件键（`Back`、`Cancel`、`Close`、`Done`、`Save`、`Retry`、`Platforms`、`Plugins`、`No platforms`、`No plugins`、`No matching results`、`Check your input`、`Prompt`、`Add model service`、`Create persona` 等），已全部补齐。

### 改动文件

- `app/src/main/res/values-en/strings.xml`（追加 13 项缺失 `<string>`）
- `app/src/main/res/values-en/elymbot_ui_strings.xml`（追加 158 项 `<string>` 与 4 项 `<plurals>`）
- `app/src/main/res/values-en/elymbot_chat_composer_strings.xml`（新建，2 项 `<string>`）
- `app/src/main/res/values-en/elymbot_persona_form_strings.xml`（新建，3 项 `<string>`）
- `app/src/main/res/values-en/elymbot_persona_tag_strings.xml`（新建，11 项 `<string>` 与 1 项 `<plurals>`）
- `docs/work/T03-会话运行可靠性与诊断/feedback/W06-A12-英语资源核对与补齐-feedback.md`（新建本反馈）

### 静态核对与可复现验证

| 检查项 | 命令 / 方法（只读静态核对） | 结果 |
| --- | --- | --- |
| XML 解析与无 BOM UTF-8 | PowerShell 5.1 严格 UTF-8 解码 + `[xml]` 解析 `app/src/main/res/values/*.xml` 与 `values-en/*.xml` | 全部 14 份字符串 XML 合法通过，无 BOM |
| 键覆盖与泄漏核对 | 合并键集比对 `values/` 与 `values-en/` | `def=636`，`en=622`，`miss_cjk/fw=0`，`neutral=14`，`def_dups=0`，`en_dups=0`，`extra_in_en=0`，`en_cjk=0`，`en_fullwidth=0` |
| 占位符、复数与转义核对 | 正则提取 `%...` 占位符比对、检查全部 `<plurals>` 含 `one` + `other`、检查未转义 `'`/`"` | `plural_errors=0`（8/8 完整），`escaping_errors=0`；本次新增 192 键占位符误差 `0`；全量仅 2 项为基线既有日期补零格式差异（`elym_chat_time_month_day` 与 `elym_chat_time_year_month_day` 中默认 `%1$d`/`%2$d` 对应英文 `%1$02d`/`%2$02d`） |
| 源码引用逐文件覆盖 | 扫描 `app/src/main/kotlin` 与 `AndroidManifest.xml` 中全部 `R.string.*`/`R.plurals.*`/`@string/*` | 全部 29 份引用文件 `miss_trans=0` |
| 空白与格式检查 | `git diff --check` | 退出码 `0`，无行尾空白或冲突标记 |

可复现核心比对命令（PowerShell 5.1，于仓库根目录执行）：

```powershell
$def = [ordered]@{}; $en = [ordered]@{}
foreach ($p in @(@("app/src/main/res/values", $def), @("app/src/main/res/values-en", $en))) {
  Get-ChildItem $p[0] -Filter "*.xml" | Sort-Object Name | ForEach-Object {
    [xml]$x = Get-Content $_.FullName -Encoding UTF8 -Raw
    if (-not $x.resources) { return }
    foreach ($n in $x.resources.ChildNodes) {
      if ($n.NodeType -ne [System.Xml.XmlNodeType]::Element -or $n.LocalName -notin @("string","plurals")) { continue }
      $items = if ($n.LocalName -eq "string") { @($n.InnerText) } else { @($n.SelectNodes("item") | ForEach-Object { $_.InnerText }) }
      $p[1]["$($n.LocalName):$($n.GetAttribute('name'))"] = [pscustomobject]@{
        File=$_.Name; Tag=$n.LocalName; Items=$items; Joined=($items -join " | ")
        Plurals=if ($n.LocalName -eq "plurals") { @($n.SelectNodes("item") | ForEach-Object { $_.GetAttribute("quantity") }) } else { @() }
      }
    }
  }
}
$miss = @($def.Keys | Where-Object { -not $en.Contains($_) })
$missTrans = @($miss | Where-Object { $def[$_].Joined -match "[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]" })
$plErr = @($en.Keys | Where-Object { $en[$_].Tag -eq "plurals" -and (-not ($en[$_].Plurals -contains "one") -or -not ($en[$_].Plurals -contains "other")) })
"def=$($def.Count) en=$($en.Count) miss=$($miss.Count) miss_trans=$($missTrans.Count) plural_errors=$($plErr.Count)"
```

### 已知限制与后续衔接

- 本切片仅覆盖基线 `cbc41f5` 已入库默认资源的英文补齐，未运行离线构建或真机验证；后续总控合入时由 Gradle 资源编译验证 AAPT2 转义与打包。
- W06 尚未合入的 T03.14/T03.15 新界面叠加词条（诊断、通知/后台设置、聊天新控件、工具权限列表等）由对应页面改动在集成阶段自带双语资源。
- 应用内按语言切换入口（设置页「语言」与「外观」「动画效果」同组）与 locale 持久化机制在路由合入后单独实施。

## 2026-12-09 · 基线 `3956e39`（复审修正与离线资源编译复验）

### 复审发现与修正

- **Terra 源码复审**：核查英语资源时仅发现单数表达问题——`elym_tags_selected` 的 `one` 分支原译文为 `'1 tags selected'` 语义形式。
- **GPT 修正**：将 `app/src/main/res/values-en/elymbot_persona_tag_strings.xml` 中 `plurals:elym_tags_selected` 修正为 `Selected tags: %1$d`，保留 `one` 与 `other` 两个复数分支及 `%1$d` 占位符。

### 复验结果（静态核对与离线 AAPT 资源编译）

| 检查项 | 类别 | 命令 / 方法 | 实际结果 |
| --- | --- | --- | --- |
| 严格 UTF-8 / XML / 占位符核对 | 静态核对 | Worker 严格 UTF-8 解码、XML 解析与占位符/复数分支核对 | **通过** |
| 离线资源编译（首次） | 构建验证 | `:app:processDebugResources --offline --no-daemon --console=plain` | **配置阶段中止**：因未设置 Android SDK 路径（SDK path not set）停止配置 |
| 离线资源编译（即时复跑） | 构建验证 | 命令级设置 `ANDROID_HOME` 后立即执行 `:app:processDebugResources --offline --no-daemon --console=plain` | **通过**（`BUILD SUCCESSFUL`，15 tasks；真实 AAPT 已离线编译本地化资源） |

### 对前序限制的按日期覆盖说明与剩余未验项

- **覆盖前序限制（保留历史记录不改写）**：前文 `2026-12-09`（基线 `cbc41f5`）所记“未运行离线构建……后续总控合入时由 Gradle 资源编译验证 AAPT2 转义与打包”中的离线构建限制，现由本次 `2026-12-09`（基线 `3956e39`）证据替代；真实 AAPT 离线编译本地化资源已验证通过。
- **仍未验证项**：
  - 尚未进行 Android 真机或模拟器运行验证。
  - 尚未验证或接入应用内语言选择器（language picker）与按应用语言切换。
  - W06 尚未合入的 T03.14/T03.15 新界面词条仍由对应页面改动在集成阶段自带双语资源。

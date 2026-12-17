# W07 Alpha.3 候选验收 Feedback

## 候选身份

- 旧候选源码 `980c5ed` 的 APK SHA-256 为 `969F540CF5BAC05E727EA93B47B9D8F902F0A0873517C0B22E21EBD163A04B42`。因 realme 启动崩溃已撤作候选，不可发布。下方旧候选验证保留为历史证据，不迁移为修订版验收结果。
- 当前修订提交 `4773a3f`。Alpha Release 包名 `com.elymbot.android.alpha`，版本 `0.3.0-alpha.3`，`versionCode=8`。APK `ElymBot-v0.3.0-alpha.3.apk` 为 14,580,637 字节，SHA-256 `95100DB02A22DB7DA95818D57FD326527B2AC14FFB3E9719E4C9CF644582622F`。
- 使用 Gradle Wrapper 离线构建，参数为 `:app:assembleRelease -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.3.0 -PelymbotAlphaSequence=3 -PelymbotAlphaVersionCode=8`。正式签名与原候选一致，Alpha 身份、包内公开目录根和插件隔离核对通过。APK 支持 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`。
- 修订版复用下列 QQ 和定时任务签名包。插件源码自 `980c5ed` 无变更，包摘要与原候选记录一致。
- QQ 插件 `qq-0.2.0-alpha.2.elymbot-plugin` 为 65,834,858 字节，SHA-256 `4282b7c840bba4bb6e2dee4970cb9057a6ff3d792b870cdca1da1dc46fc5944a`。发布者签名、manifest、payload、当前 DEX、rootfs 与 `root_launcher.sh` 核验通过。
- 定时任务插件沿用 `scheduled-tasks-0.2.0-alpha.1.elymbot-plugin`，179,331 字节，SHA-256 `fbb33db470d23ac49b9d94101757ab12b93b61f746f8d0a901d4f92e0a6e89ba`，签名与当前 DEX 一致。两者均为 Host API v1、`arm64-v8a`，定时任务门槛为 6。
- QQ 目录计划 `minHostVersionCode=8`。本地模拟验证宿主版本 7 拒绝、8 和 9 可用，错误 ABI/API 被拒绝；双源同名、大小与摘要一致，损坏源被拒绝。新索引尚未签发或发布，线上目录未验证。

## 修订版验证

- [启动回收修复](W03-A3-产物回退-feedback.md)的 JVM 定向测试 19/19 通过，Debug 和 AndroidTest 构建成功。第二轮调试包因 `INSTALL_CANCEL` 跳过设备运行。
- 2026-12-16 经用户授权，在 realme API 37 主用户全新安装修订正式版。设备版本和 APK SHA-256 与候选一致。00:08:58.260 至 00:09:43 进程连续存活约 45 秒，`MainActivity` 处于 top 并获焦点，时段内无 `FATAL`、`INTEGRITY_FAILURE` 或进程退出记录。期间未强停或中断操作，正式版保留。日志未确定具体符号链接节点。

## 旧候选历史验收记录

## 验收范围与状态

- 原始 Checklist 当前为 30/36，已勾选第 32、35 项，剩余第 21–24、34、36 项。真实 QQ 登录、在线收发和息屏自然唤醒尚未通过验收。亮屏自然唤醒的既有证据不覆盖息屏条件。
- 第 32 项 Stable 版本显示的现有证据限于源码及自动化。关于与更新共用 `ElymBotAbout.kt`，`PlatformUiLogicTest` 12/12 覆盖 `isDebug=false` 和更新候选，`DiagnosticPipelineTest` 36/36 覆盖 Stable 诊断主版本。旧 Stable `0.2.0` 的实测只覆盖其关于和更新入口显示 `v0.2.0`、`0.2.0 (2)` 的旧行为，T03 Stable 尚无对应实测。
- 升级范围见[本版更新说明](../../../../../updates/alpha/v0.3.0-alpha.3/CHANGELOG.md)。跨越旧 Room 历史迁移边界会清除旧聊天、摘要、检查点及历史附件引用；同代 `0.3.0-alpha.1`、`0.3.0-alpha.2` 覆盖升级应保留聊天与配置。

## 正式候选覆盖与页面核对

- Google APIs Android 15 / API 35 临时用户中，从正式 Alpha.2 覆盖至候选 Alpha.3 成功。设备 APK SHA-256 与候选一致，应用首次安装时间不变，`versionCode` 从 7 升至 8。
- 「关于」显示 `v0.3.0` 与 `0.3.0-alpha.3 (8)`，「检查更新」显示 `Current version`，诊断包内置预览的 `diagnostics.md` 显示 `0.3.0-alpha.3 (8)`。未保存或外发诊断包。
- 合成人格、无模型聊天与失败状态、减少动效偏好、定时任务插件 `0.2.0-alpha.1` 启用状态均保留。未登录外部模型服务。
- 减少动效时首次点击诊断导出仅观察到抽屉关闭，重新进入并上滑后可读到相关内容。该现象尚未单独定位，首次导出操作是否完整响应仍有待核实。
- 第 32 项复用既有界面与合成证据及上述版本核对。第 35 项离线候选身份、签名、兼容门槛和更新说明核对已满足。正式 Stable 0.3.0 尚未发布，真实 Stable 版本显示待对应制品验证。
- 本轮临时用户、模拟器及临时文件已清理。核对原有用户与分身保留，原有数据未改动。

## 用户最短验收清单

1. 升级前另行保存旧版重要聊天。安装后从「关于」核对 `0.3.0-alpha.3 (8)`。从同代版本覆盖时，核对原聊天、人格、模型配置、插件和任务仍在。
2. 在主会话发送消息，检查工具步骤、暂停和继续；输入 `/status` 切换卡片与文字，向上翻看历史。需要时检查等待回答后重开会话的恢复。
3. 在设置中查看工具权限、缓存和问题诊断，按需导出报告。检查通知正文及系统锁屏预览设置。
4. 如需验收自然唤醒，创建未来的单次任务并等待到期，核对主会话回复及任务状态；息屏场景仍须单独确认。QQ 登录与实际消息收发须使用经授权的账号另行验证。

以上为候选验收步骤，用户验收尚未完成。

## Stable 收尾待办 · FAQ

- [x] 为 Stable 版 FAQ 增加「聊天输入框右侧的按钮分别有什么用？」按最终实现列出空闲、生成、暂停、等待回答、分段投递和压缩时的按钮。说明输入框为空时如何暂停和继续，以及 ↑ 何时表示发送、同轮转向、恢复并转向或回答。区分停止生成和停止投递。当前暂停执行不影响已入队的消息，停止投递会取消待发消息，已送达的消息不会撤回，也没有一键发完的操作。

## 2026-12-16 · Stable FAQ 输入框说明

- 已在常见问题中添加中英文静态问答，按实际输入框状态说明添加图片与指令、发送、暂停、继续、转向、回答、停止生成、停止投递和取消压缩。说明已送达消息不可撤回，当前没有一键发完入口。
- 离线 `:app:assembleDebugAndroidTest` 构建成功。新增 `FaqSettingsTest#chatComposerHelpCanBeFoundAndExpanded` 覆盖正式设置入口搜索与展开收起，仪器测试已编译，尚未在设备执行。正式候选交付后由用户从 FAQ 页面验收。
- 最终修正中英文按钮名称与显示条件，问答放入入门分类。离线 Debug App 与 AndroidTest 构建通过。魅族 Android 16 / API 36 独立临时用户中，最终包的 `FaqSettingsTest#chatComposerHelpCanBeFoundAndExpanded` 1/1 通过，使用「停止投递」资源文本搜索并检查展开内容。
- 首轮包的 `ChatPlainTextUiTest` 3/3 通过，覆盖原文显示、助手原文复制及用户选词复制，并核对剪贴板内容。最终仅调整 FAQ 和其测试，复用该结果。厂商浮动菜单布局仍待用户观察。临时用户与调试包已清理。

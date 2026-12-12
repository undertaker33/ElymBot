# W07 · 集成与验收 Feedback

## 2026-12-05 版本决定

- 用户确认 T03 后续版本基线为 `0.3.0`。
- 若整包实现完成后用户选择发布 Alpha，版本名采用 `0.3.0-alpha.N`；Alpha 是可选阶段。
- 本决定不修改构建版本或 `versionCode`。候选构建时按[发布与签名规则](../../../rules/发布与签名规则.md#版本编号与构建命令)核定并保持对应。

## 2026-12-10 分批验收与首个 Alpha 条件

- 用户确认：整包实现与内部验证完成后，再按批次进行用户验收；首批验收范围为 QQ 无关功能。
- 用户验收首批通过后，发布 `0.3.0-alpha.1`。发布说明需标明仍携带、但尚待用户验收的 QQ 项目范围；之后继续剩余批次，全部内容完成用户验收后才可发布 Stable。
- 该决定仅记录后续验收与发布条件；此处不表示首批已经通过验收，也不表示 Alpha 或 Stable 已发布。本轮未改动版本名或 `versionCode`。

## 2026-12-12 · 内部集成候选证据与待验边界

- **W05 A09 媒体缓存**：独立媒体候选所含改动与集成到 `3f8c1f5` 的媒体缓存改动一致；该候选在 Android 16 API 36 隔离用户通过 `JsonlAttachmentCleanupTest#malformedHistoryPreventsCleanupAndValidReferencesProtectSharedAssets`，`OK (1 test)`。APK 指纹与完整结果见 [W05 A09 媒体缓存 Feedback](W05-A09-媒体缓存统计-feedback.md#android-16-api-36-复验结果)。
- **W02 JSONL 时间身份**：Android 16 API 36 组合候选的 `RoomJsonlPositionLedgerTest#projectionUsesTheExactPlatformOrScheduledMessageIdentityForTimestamps` 通过。App APK `19,864,951` 字节，SHA-256 `6DEC433D03B0B1EDC1BAE0078BB0E72C7420B9FEC30F928B981BFB1158AB6A3E`；AndroidTest APK `3,125,042` 字节，SHA-256 `5311547E99CA2D899131CF3ED5D2EC7F36B4DBC9D5075647E2E4E4B4A2173DC9`。
- 同一候选运行的 `com.elymbot.android.ReplyHostIntegrationTest#mainActivityRetryReusesTheUserMessageAndCompletesThroughReply` 失败于 `NoSuchElementException`，inline `.single` 映射至源文件第 960 行。静态核对指向 `ReplyFixtureRule.messages()` 直接读取 Room `messageDao().forTurn`；旧 Room 夹具可能未包含预期记录，需修正夹具后在设备复验，当前不归因生产实现。总控确认测试后已恢复原用户并移除 QA 临时用户。
- **Checklist 边界**：`T03.04 A01/A11` 维持未勾选。上述时间身份用例不覆盖分页跨界顺序、稳定 ID/页内去重、会话预览、未读状态及实际发送时间的完整组合。`T03.15 A12/A13` 也维持未勾选：英文资源审计与语言选择/持久化、标准/减少动效导航已有 W06 证据（见 [英语资源核对](W06-A12-英语资源核对与补齐-feedback.md)、[语言接缝复验](W06-A12-平台语言接缝-feedback.md)、[界面与交互复验](W06-Android界面与交互-feedback.md)），但尚无深浅主题、字号适配及相应界面规则的完整复核证据，复合项未闭合。

## 2026-12-12 · A12/A13 字号与主题复核追加

- **Android 16 API 36 实机操作**：总控在独立 QA 用户将 per-user `system font_scale` 设为 `1.30`，并确认实际启动 App 的 `mCurrentConfig` 为 `1.30`。在正式设置页运行 `SettingsLanguageUiTest#languageEntrySharesFirstSettingsGroupIsSearchableAndPreservesSettingsAcrossRecreate` 与 `#selectedEnglishLanguagePersistsAcrossActivityRelaunch`，`OK (2 tests)`，18.471 秒；覆盖增大字号下语言分组、Activity 重建与英文选择持久化。
- 在真实「设置 → 外观」中依次选择 Dark、Light，确认两种模式的选中状态在 `1.30` 字号下均可见，且设置操作仍可继续。合并 W06 已有的英文资源覆盖审计（604/604 个需翻译键）、语言切换真机证据，以及标准/减少动效和系统关闭动画下的任务详情导航证据（见上列 W06 Feedback），A12/A13 冻结行的检查条件均已覆盖。
- 本次使用上方 W02 时间身份测试所列同一 App 与 AndroidTest APK。总控核对原用户字体设置保持原值、恢复原用户并移除 QA 临时用户。此证据核验真实设置页在增大字号及两种主题选择下的操作与可读性，不声称对每个页面完成像素级截图比较；冻结 Checklist 和界面规则未要求逐页像素基准，因此现勾选 `T03.15 A12/A13`。`T03.04 A01/A11` 仍未勾选。

## 2026-12-12 · 后续内部集成候选证据

- **A06**：集成基线 `b1e12a5` 的 `ScheduledTasksHandleTest` 为 `12/12`；Android 16 API 36 fixture-free selector `ScheduledTaskHostIntegrationTest#canonicalAppMainStampFlowsThroughCoreAndPersonalRouteCannotSpoofIt` 返回 `OK (1 test)`。signed-plugin 全链路因启动器拒绝本地测试 fixture 生成而未运行。只有显式新建的 canonical App MAIN turn 获得授权；retry 缺少已证明来源时仍保守拒绝。[W03 A06 定时任务免确认 Feedback](W03-A06-定时任务免确认-feedback.md)
- **A07**：候选 App SHA-256 `4173DE79C4325FC5B2669DEA268F52E7E53F80812AF468FFC9FC1096EA0EB5F5` 配合早先 AndroidTest `506E54825D151C6016E5EA395A7D4EA078532F6B76CF1AF0E8C3441982533311` 运行 `5/6`，7.633 秒；同一 App 的修正 AndroidTest `CDC61F41E4D1F6788D4D86AD719C4935DB66B7146598A8B5036ABC4F9C62EDCC` 中 `AppCompactCommandIntegrationTest#appCompactCommitsStrictReductionAndHistoryReadRetainsOriginalTurns` 返回 `OK (1 test)`，2.037 秒，累计覆盖六个 host selectors。Hydrogen 复核仍待配额；这是候选证据，不含 Compose 或 QQ 验收。
- **A01**：修正 Room fixture 后，上文同名 `ReplyHostIntegrationTest#mainActivityRetryReusesTheUserMessageAndCompletesThroughReply` selector 返回 `OK (1 test)`，10.599 秒；AndroidTest SHA-256 `4DAE552AEE60A025CACB1201CD57C8B98B7509067B5801B0E8D3AEBA1679DA07`，App SHA-256 `14E14C55E5A3EA500786091937609960AA41B40FB1B95FDE164554F5E6F84481`。多输入缺少模型场景仍在修正中。
- **A09 目录索引**：隔离候选 selector `OfficialPluginDistributionRepositoryTest#legacyDirectoryCacheIsCleanedOnlyWhenMatchingVerifiedIndexCanReplaceIt` 在 Android 16 API 36 返回 `OK (1 test)`，1.637 秒；App SHA-256 `95BCA13E409F4B256F62356668DC498BB7A008AC8472F3BDD0AAEA3506F2083F`，AndroidTest SHA-256 `2026C03CF6783F3A18BBBBE53516AB9F11A1F6529C3DCC8F5EB831AAC41A43CE`。复验后已恢复原 Android 用户并删除 QA 用户；该候选的 Hydrogen 代码审查仍待完成，未在此处声称已集成。
- 本追加仅汇总内部候选证据，不修改 Checklist，也不表示整包、Compose 或 QQ 验收完成。

## 2026-12-12 · W02 Android 16 API 36 候选实测与 T03.01–03 行级复核

以下两组 W02 结果来自隔离候选，均待 Gemini 4 Hydrogen High 独立复核。此前 A07 compact 复核调用因 `RESOURCE_EXHAUSTED`（429）未完成，A04/A05 复核排队等待同一额度。设备操作结束后均恢复原 Android 用户并删除 QA 临时用户。候选结果仅支持列明的测试，不据此勾选未闭合的复合验收项。

- **A04/A05 同轮控制与 Answer 恢复**：Android 16 API 36 执行 `AppTurnControlIntegrationTest#appPauseResumeAndSteerStayOnOneTurnAndProjectSteerOnce` 与 `RoomJsonlPositionLedgerTest#appAnswerIsDurableBeforeCoreAndAcceptedProjectionRecoversExactlyOnce`，AndroidJUnitRunner 返回 `OK (2 tests)`，5.707 秒。App APK SHA-256：`ADA645779344219A9A829C10FF6215249682696CC2AB74E867D4EC7B4C2E312D`；AndroidTest APK SHA-256：`90BE920747A078BEBFFC17C4E2C779C75DE5F82726922FC3EF4A73DF5A7B0BD9`。前一测试覆盖同一 App turn 的暂停、恢复、转向投影；后一测试覆盖持久 Answer 接受后的 JSONL 投影和恢复幂等。未覆盖 Compose 操作、跨进程恢复或 QQ 控制接管。
- **A01 普通重试与多输入重试**：Android 16 API 36 上，`ReplyHostIntegrationTest#mainActivityRetryReusesTheUserMessageAndCompletesThroughReply` 通过；App APK SHA-256 为 `F84AB61E35694C8F4C1839815A206D6141B8599E34A28DF0C71FD6F31DCD2FDF`，该次 AndroidTest APK SHA-256 为 `074E2DCB96009F6C2C166625D1F52A1567D2203A61784AB4B8E66BBC00CA89C7`。同一 App APK 下，`ReplyHostIntegrationTest#missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce` 后续通过，`OK (1 test)`，12.025 秒；修正夹具后的 AndroidTest APK SHA-256 为 `6003A39166B01139344C62FE15E748AA855DC10719C78BA07CA224F21C3C5BF2`。该项覆盖缺文本模型时三条输入落入权威历史、单一错误块、会话隔离及恢复模型后每条输入只聚合一次。

  最新同 App 候选又通过 `ReplyHostIntegrationTest#missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply`，`OK (1 test)`，13.119 秒；AndroidTest APK SHA-256 为 `B5635F7D66D87C37801A5658FFD64EDEE2B976F74A3FA7B632DAD6226C3DB093`，App APK 仍为 `F84AB61E35694C8F4C1839815A206D6141B8599E34A28DF0C71FD6F31DCD2FDF`。覆盖会话重开后 3 条缺模型积压输入及新输入在首个 mock HTTP 请求中按序且各一次出现、早先消息 ID 稳定，并最终完成一条回复。三个 AndroidTest APK 指纹对应不同修正阶段；设备操作后已恢复原用户并删除 QA 用户。

### Checklist 行级复核

- **T03.01 A03/A04/A05** 保持未勾选：W01 有 Core JVM 来源/执行契约与控制测试，W02 A03 有合成 Room scope resolver 仪器测试，W02 A05 有 App Answer 会话范围与停止投影实测；这些仍未闭合两来源身份/批次和普通群不可接管的整条正式路径，也未证明 W02/W04 对同一平台契约的实际复用。新增 A04/A05 候选未覆盖这些条件，且待独立复核。
- **T03.01 A07/A08/A10** 保持未勾选：现有反馈没有基础 App 与两种插件组合的构建/链接证据，也未完整验证可选能力缺失时的降级及命令、平台状态投影不泄漏凭据。
- **T03.02 A04/A05** 保持未勾选：W01 已有 Core JVM 控制与精确 AskUser 投递测试，W02 A05 已实测 App Answer 会话范围/停止投影；新增设备候选覆盖 App 暂停/恢复/转向和已接受 Answer 恢复。失败或未知 Answer、工具执行中暂停、并发翻转/取消及无过期副作用的组合仍缺完整证据。
- **T03.02 A07** 已勾选：W01 既有 Core JVM 回归覆盖普通/重复失败、短周期无进展、3 次纠偏/5 次熔断、有效进展与 Steering 重置及唯一 Reply 收尾；本次新增虚拟时间回归补足累计长延迟仍持续推进的组合。
- **T03.03 A01/A03** 保持未勾选：W01 的上下文投影和配对测试，加上隔离 A01 重试候选，尚未覆盖取消与离线输入的完整聚合路径、授权历史/实时语境下的图片与原图引用投影组合。
- **T03.03 A07** 已勾选：W01 已验证大/小窗口、默认预算、ContextLimit 恢复、计数不可用、严格下降、无降幅及取消；本次新增 Core JVM 回归明确验证未知模型窗口回退到 256k/208k/96k。前述 W07 A07 Android 16 API 36 候选验证严格下降后提交、HistoryRead 回读原文及重复无降幅时保留既有边界；该设备候选仍待 Hydrogen 复核和集成。

本次仅勾选 T03.02 A07 与 T03.03 A07；其他 T03.01–03 项状态不变。W07 Android 候选尚待独立审核与后续集成复核。

## 2026-12-12 · A07 Core JVM 定向证据与 Checklist 勾选

- **本次 Core JVM selector**：`ReActAgentRuntimeTest.longAggregateModelDelayWithProgressDoesNotTimeoutTheTurn` 与 `ContextCompilerTest.defaultModelBudgetUsesFallbackWhenWindowIsUnknown`。命令：`gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest.longAggregateModelDelayWithProgressDoesNotTimeoutTheTurn --tests com.elymbot.core.context.ContextCompilerTest.defaultModelBudgetUsesFallbackWhenWindowIsUnknown --offline --no-daemon --console=plain`；Gradle Wrapper 9.9.1 返回 `BUILD SUCCESSFUL`，2 tests、0 skipped、0 failures、0 errors。
- **T03.02 A07 增补范围**：使用虚拟时间，每次模型请求延迟 40 ms、每步限时 50 ms；四次模型请求累计 160 ms，期间两步执行返回新状态的成功工具结果，随后接受一次 Reply 并完成。该 JVM 用例证明总历时超过单步限时仍可继续推进，不是 Android 设备时钟实测。
- **T03.03 A07 增补范围**：未知窗口模型的默认预算断言为 256,000 窗口、208,000 输入上限、96,000 压缩目标；不改变生产逻辑。
- **测试源码基线与集成状态**：结果来自隔离 Core JVM 工作树基线 `597697899aec2a9c947e73084b493b188cb5d306` 上未提交的 W01 测试增补。对应 `ReActAgentRuntime.kt`、`ContextCompiler.kt`、`ContextBudget.kt` 及 `core/build.gradle.kts` 与主工作树 `030dcd185f28eca442d6ee661783cd50a7668dbe` 内容一致；隔离工作树另有其他 Worker 的命令解析/契约改动，未纳入本次 W07 证据范围。两个 selector 与 W01 Feedback 尚待集成，故没有链接到隔离文件。
- **Android 设备证据**：上文 A07 候选在 Android 16 API 36 运行 `AppCompactCommandIntegrationTest#appCompactCommitsStrictReductionAndHistoryReadRetainsOriginalTurns` 返回 `OK (1 test)`，并记录了重复无降幅保留既有边界。它是单独的 Android 候选结果，不是上述虚拟时间 JVM 用例；Hydrogen 复核尚待配额，候选尚未集成，也不代表 Compose 或 QQ 验收。

## 2026-12-12 · A01/A11 JSONL 尾部分页实测与 T03.04 闭合

- Android 16 / API 36 运行精确选择器 `com.elymbot.android.session.RoomJsonlPositionLedgerTest#jsonlHistoryPagesAndAppTranscriptPreserveIdentityOrderTimePreviewAndUnread`，`OK (1 test)`，3.633 秒。App APK SHA-256：`ADA645779344219A9A829C10FF6215249682696CC2AB74E867D4EC7B4C2E312D`；AndroidTest APK SHA-256：`698E48780A62CB96F5471BC89C79EBBDEB013C5C33577B5DC2194FF7602A828F`。
- 测试通过实际 App Service、Room 数据库/Repository 与 `JsonlSessionHistoryStore` 验证两轮消息；Agent Runtime 使用确定性合成夹具，不使用 `RoomHistoryStore`。每页 2 条的旧到新分页覆盖 4 条消息并保持稳定 ID、位置顺序；新到旧分页反转页序后与之相同；所有页的 ID 无重复；JSONL 重复追加返回 `false` 且 ID 序列不变；App transcript 的 ID、文本、时间戳与权威 JSONL 记录一致；摘要预览更新到最新回复；未查看的新消息置未读，进入会话后清除未读。
- 验收在独立 Android 临时用户内完成，结束后恢复原用户并移除 QA 临时用户。
- 该证据闭合冻结项 `T03.04 A01/A11`，现已勾选。聊天展示仍由 `ElymBotSessionService.conversation()` 收集完整 `observeMessages()` transcript，尚未接入尾部分页；本项证明存储页与当前完整 App 投影的一致性，不验证 Compose 时间分组标签、滚动行为或大量消息渲染性能。未修改生产实现。

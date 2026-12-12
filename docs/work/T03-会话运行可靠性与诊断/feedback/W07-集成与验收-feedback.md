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

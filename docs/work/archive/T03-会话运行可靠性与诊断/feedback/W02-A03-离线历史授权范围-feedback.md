# W02-A03 · QQ 离线历史授权范围 Feedback

## 实际结果

- 新增 App 侧 `QqHistoryScopeResolver`。它只读取当前 QQ 安装实例、已连接账号下的主会话本人绑定和已有专属会话绑定；私聊须为规范 `private:<peer>` 路由，群聊须为规范 `group:<id>`、现有 `GROUP_PUBLIC` 绑定且群 ID 在公共历史名单内。`GROUP_MEMBER`、无效 actor、其他账号或安装实例和未授权路由均不进入候选。Owner MAIN 先于相同 endpoint 的专属会话候选，重复 endpoint 只保留一个。
- 路由设置授权通过 W02 传入现有 SessionService `inboundPolicyAllows` 判定；本 resolver 的默认判定为拒绝。对仍带自动授权标记的 Owner 私聊，Owner 已解绑或其安装、账号、频道、会话不再吻合时，同一 peer 的专属私聊绑定也会被拒绝。
- `PlatformRouteDao` 增加按插件、安装实例、频道和账号筛选的 DEDICATED 绑定只读查询。`ReplyDeliveryDao` 只读相同 endpoint 上 `DELIVERED` 且带非空 remote message ID 的平台回执，并以 endpoint 级 `updatedAtEpochMillis` 确认时刻选最新。私聊精确匹配 peer actor；已授权公共群按 canonical group endpoint 汇总各 sender actor。最大确认时刻出现互相冲突的 remote ID 时不猜边界。平台侧 sequence 始终留空。
- 现有 retired receipt 只保存退休时刻，不保留原始送达时刻，不能与 live delivery 或其他会话的 turn sequence 排序。只在 endpoint 没有 live ID 且现存 retired receipts 仅有一个 distinct ID 时使用它；live 与 retired 只有 ID 相同时才可确定边界，其他情况不猜测。
- 每次解析在单个 Room transaction 内读取候选路由和送达边界，并在事务前后检查当前安装仍 active、运行态仍为 `CONNECTED`、账号有效且 settings StateFlow 快照相同。policy revision 为 SHA-256 不透明值，绑定当前实例、账号、settings revision、Owner/专属绑定事实、授权 scope 和送达边界。
- `AppPlatformRuntimeHost` 将可选的 `PlatformHistoryScopeProvider` 委托给 resolver；未提供 resolver 的调用方返回空账号、空 revision、空 scopes。`verifyBackfillScope` 用新鲜快照再次核对 revision、准确 endpoint 与可见性；群消息要求规范 sender actor，且始终拒绝 `GROUP_MEMBER`。W02 需将同一 resolver 同时接到 Host 和 `HostPlatformInboundSink` 的 backfill 验权入口。
- 无 Room schema 或 Core 契约变更。新增一个 Android Room 仪器用例覆盖 route filter、owner 优先与去重、私聊/公共群授权、stale auto-grant、实时设置/连接变化、private exact actor、多个 group sender actor、不同会话倒序 turnSequence 下的送达时刻选择、无关群/安装隔离、唯一退休 ID 及 route/revision 二次核验。尚未修改 T03 Checklist。

## 验证

| Checklist 项 | 方法或命令 | 环境 | 实际结果 | 证据 |
| --- | --- | --- | --- | --- |
| 本批源码与 Room SQL 编译 | `$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | Windows PowerShell；Gradle Wrapper 9.9.1；App debug 与 AndroidTest APK | `BUILD SUCCESSFUL`；`:app:kspDebugKotlin` 验证 App Room 查询，`:app:compileDebugAndroidTestKotlin` 编译新增仪器测试，两个 assemble 任务完成。App debug APK：19,797,056 bytes，SHA-256 `9BB6D2F6FFC4979D815A8C3C6D0026F4724464F625BCA901BF0652B1C1ADF62B`；AndroidTest APK：2,790,990 bytes，SHA-256 `446A58B11A9BE073C2016416214BE76710E0509D78ACE0BD04AEC1721669B9EF`。没有本批代码编译或 Room SQL 错误；日志含仓库其他文件的编译警告。 | `app/src/main/kotlin/com/elymbot/android/data/PlatformStorage.kt`、`app/src/main/kotlin/com/elymbot/android/data/ReplyDeliveryStorage.kt`、`app/src/main/kotlin/com/elymbot/android/session/QqHistoryScopeResolver.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/QqHistoryScopeResolverTest.kt` |
| 本批 whitespace 检查 | `git diff --check`（tracked files）；`git diff --no-index --check -- /dev/null <new-file>`（新增源码、测试与本 Feedback） | Windows PowerShell；静态源码 | 通过；无 whitespace error。Git 对新文件报告 LF 将来转为 CRLF 的提示，无空白错误。 | 本批全部源码、测试与 Feedback |
| W02-A03 Room resolver 用例 | 仪器筛选器：`com.elymbot.android.session.QqHistoryScopeResolverTest#snapshotUsesOnlyLiveAuthorizedRoutesAndConfirmedReplyBoundaries` | Android 16；Room 仪器测试；与上列 SHA-256 对应的 App 和 AndroidTest APK | `OK (1 test)`，1.846s。Root 验证测试后已切回原用户并删除临时测试用户。使用合成 Room 路由与回执；未登录 NapCat 或执行实际历史补拉。 | `app/src/androidTest/kotlin/com/elymbot/android/session/QqHistoryScopeResolverTest.kt` |

## 限制与待验

- DAO 仅接受 `installationInstanceId` 与当前活跃安装完全一致的既有路由和回执。如果插件升级或重装改变 instance ID，而保留的绑定/回执仍指向旧 ID，查询将安全地返回空 scope；当前工作未验证升级过程中 instance ID 是否稳定，也未新增旧 ID 迁移。
- 已退休回执没有原始送达时间、消息序号或消息索引，`retiredAtEpochMillis` 是回滚时间而非送达时间。多个 retired ID 或 live/retired ID 不同均不提供最后回复边界，避免用退休时刻、各自 session 的 turn sequence 或 UUID 猜测。
- 真实 NapCat 历史回包、50 条边界、跨端本人、重连重复、实时重叠、图片后续回读和补拉不触发回复/命令/通知/控制尚未验证。W02 SessionService resolver 装配及 SOURCE=BACKFILL 调用点复验待集成；Checklist 的 A03 仍待 W02/W04 集成和总控受控真机验收。

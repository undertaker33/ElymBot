# W03 A3 工具产物保护与回退

- 工具产物记录原始轮次。旧元数据可继续读取，缺少轮次的产物不参与回退删除。
- 回退依据保留历史中的引用，仅标记边界之后且无保留引用的产物。活动会话、挂起会话和正在读取的产物延后删除，标记随元数据保留，重启后可继续清理。
- 缓存清理与配额回收保护活动及挂起会话。缓存删除在读引用锁内复查，防止与排队读取交错。
- 回退、配额和缓存清理同时核对协调器租约。删除先原子移出活动目录，再以不跟随软链接的方式递归清理。配额优先回收已标记项。残缺条目仍拒绝读取，其他结果的写入和回退可继续。
- App、默认会话服务与仓库共用工具产物存储。启动时通过 Room 挂起摘要保护会话，校正挂起状态后重试待回收标记。恢复时先截断 JSONL，从剩余消息文本提取引用，在 Room 事务外完成回收或写入待回收标记，再清除恢复意图。

## 原清单第 18 项验证

- 内容、引用与逻辑路径。魅族 API 36 隔离用户运行 `FileToolSessionServiceIntegrationTest` 3/3，通过正式会话入口按引用回读大结果。逻辑路径复用[文件工具验收](W03-A2-文件工具验收-feedback.md)中 `AppReadOnlyTextFileRootResolverTest` 3/3 的证据。该测试用实际存储返回的引用构造 `tool-results/<ref>.txt`，通过 ReadFile 核对路径和正文。本次保留该路径映射和正文布局。
- 配额、闲置回收与并发保护。JVM `ToolResultFileStoreTest` 15/15、`DiagnosticPipelineTest` 36/36、`ToolResultMaterializerTest` 7/7。应用接线后前两类复跑 51/51。存储测试覆盖配额淘汰、闲置清理、活动读取、外部租约、挂起保护、保留引用、缺失轮次和回退后新写入。
- 回退。重新构建 Debug 与 AndroidTest 后，同一隔离环境运行 `ToolResultRestoreIntegrationTest` 1/1，验证启动补偿截断历史、保留仍有引用的产物、删除无引用产物、重试旧标记并清除恢复意图。临时用户已清理。
- `AppTurnControlIntegrationTest` 首轮出现 `Database is closed`，复跑 8/8，仅作补充回归记录。Hydrogen 独立审查通过回收实现和应用接线。
- 已知限制。产物原子移出后，若递归删除临时目录发生 I/O 错误，临时文件可能残留，该次释放字节数按零计，统计可能与实际释放量有偏差。

## 验证构建 SHA-256

- Debug `6D53D926109396B31ED417C2944F3C1968BC328E8A1BC524B31F91230C887783`
- AndroidTest `A540A5AB5E0B5F4D81CE3171FF9C6824B29D8E3B75341C23255753152AD6E23B`

## 最新复验

- 魅族 API 36 隔离用户中，`ToolResultRestoreIntegrationTest` 再次通过 1/1。测试临时用户已清理。

## 2026-12-15 启动回收故障与定向验证

- 原始设备证据为 realme API 37 Alpha.3（8）启动约 270 ms 后崩溃。堆栈为 `ToolResultStoreException(INTEGRITY_FAILURE)`，依次经过 `assertSafeRootPath:751`、`findCacheCleanupCandidates:848`、`reclaimPendingRollbacks:296` 和 `ElymBotDataRepository.initialize:153`。原始证据未显示具体哪一级路径为符号链接。
- 静态定位发现旧检查从文件系统根逐级拒绝链接，且启动回收异常会中断初始化。首次设备回归 3/4 通过，非标准根用例暴露全祖先检查问题。最终修复以 Android 提供的数据目录为可信锚，对其下包括重映射子目录在内的每一级使用 `NOFOLLOW_LINKS` 检查。回收发生存储异常时记录诊断并继续初始化，磁盘待回收标记留待后续重试，取消仍传播。
- JVM 定向用例 `ToolResultFileStoreTest.trustedDataDirectoryAncestorAliasAllowsPendingRollbackReclamation` 和 `trustedDataDirectoryDoesNotPermitLinkedFilesRootOrDescendants` 使用隔离临时目录，分别覆盖祖先别名回收和链接拒绝及外部哨兵保护。主机不支持创建符号链接时用例跳过。
- Android 合成用例 `ToolResultRestoreIntegrationTest.startupReclaimsPendingResultsWithAliasedDataDirectory` 和 `startupContinuesWhenToolResultFilesRootIsLinked` 通过 `ContextWrapper` 提供隔离目录，走实际仓库 `initialize()` 路径，覆盖别名回收和非关键清理失败后的启动。合成路径只验证故障机制，设备上的具体链接节点仍待确认。
- 最终冻结源码的 JVM `ToolResultFileStoreTest` 19/19 通过，Debug 和 AndroidTest 构建成功。Hydrogen 独立静态审查通过。第二轮调试包因 `INSTALL_CANCEL` 跳过设备运行，新增 Android 路径用例未完成设备回归。Android 选择器为 `com.elymbot.android.data.ToolResultRestoreIntegrationTest`。
- 2026-12-16 经用户授权，realme API 37 主用户全新安装 `4773a3f` 修订正式版，设备版本与 APK SHA-256 一致。00:08:58.260 至 00:09:43 进程连续存活约 45 秒，`MainActivity` 处于 top 并获焦点，时段内无 `FATAL`、`INTEGRITY_FAILURE` 或进程退出记录。期间未强停或中断操作，正式版保留。日志未确定具体符号链接节点。

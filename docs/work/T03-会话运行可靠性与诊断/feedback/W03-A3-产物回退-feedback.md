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

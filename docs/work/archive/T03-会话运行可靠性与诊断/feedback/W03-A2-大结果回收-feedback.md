# W03 A2-15/22 · 大结果回收 Feedback

## 任务书依据

- Spec 允许按配额、TTL 或 LRU 清理闲置的大结果，并要求挂起引用、活动读取受保护。
- T03.08 将 `ToolResultFileStore` 和缓存清理入口列为 W03 范围。App 已有诊断缓存设置的显式清理入口。
- 原清理判定把“会话仍存在”当作永久保护条件，因此现存会话里的已发布结果无法回收；本次改为按活动轮次和活动读取保护。

## 改动

- `ToolResultFileStore` 提供会话保护租约并按活动租约计数。执行中的结果引用与挂起轮次都保守保护整个会话；没有活动轮次时，现存会话的大结果可由现有缓存清理入口回收。
- `ElymBotSessionService.launchExecution` 在注册活动轮次前获取租约；终结执行并移除活动轮次后释放。初始化异常也释放租约。
- 单个正在读取的结果继续使用 `CacheCleanupCoordinator` 引用租约。清理统计与清理操作共用候选扫描、会话保护和读租约判定。
- 单会话配额写入不足时记录待回收需求。当前轮仍受会话租约保护；最后一把租约释放后，按结果目录最近访问时间从旧到新回收，直到目标结果大小可供下轮使用。配额回收只选当前轮开始前的闲置结果，当前轮新产物与本轮已读取的结果因最近访问时间保持保护；并发读通过 store 本地读租约跳过。
- 单个结果大于会话配额时不做无效回收，仍返回 `SESSION_QUOTA_EXCEEDED`；单结果硬上限仍先返回原有 `RESULT_TOO_LARGE`。
- 回收后按现有读取路径返回明确的 `NOT_FOUND`。

## 回归覆盖

`ToolResultFileStoreTest` 扩展清理统计与回收用例：验证活动会话和活动读取被保护，孤儿与临时项可清理；释放活动读取后只回收该读取项；释放会话租约后现存会话结果可回收且回读得到 `NOT_FOUND`。配额回归验证额度不足时延迟到 Turn 完成后清理、按 LRU 选择最旧闲置结果、保留本轮产物、正在读取的结果和单结果超限拒绝。原有读期间租约并发用例继续覆盖显式清理等待读完成。

## 定向验证

| 对象 | 命令 | 环境 | 结果 |
| --- | --- | --- | --- |
| 工具结果文件存储、配额 LRU 与清理保护 | `gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.data.ToolResultFileStoreTest` | Gradle Wrapper 9.9.1；App JVM；临时磁盘目录 | 总控确认最后一项配额断言加入后 `BUILD SUCCESSFUL`，9/9 通过，0 failures、0 errors。 |
| `deletePersona` 与首次发送锁序回归 | 真机操作 `lockorder1` | 真机；专属会话结果回归 | 总控记录 1/1 通过。 |

## 删除与活动会话锁序

- `deletePersona` 改为先取得主会话锁，再进入 `ToolResultFileStore.withDeletedSessions`。数据库事务仍在 store 删除保护范围内，draft 会话列表、提交内容和结果目录清理边界未变。
- `deleteSessions` 原本已先取得目标会话锁再进入 `withDeletedSessions`。`launchExecution` 及执行收尾按会话锁后 store lease 的顺序运行；本次消除了 `deletePersona` 中反向的 store 锁后取会话锁路径。静态检查覆盖所有两个 `withDeletedSessions` 调用点及完成/启动路径。
- 真机 `lockorder1` 是专属会话结果回归；主会话反向锁序由当前调用顺序静态核对，未将真机结果表述为主会话并发验证。

## 证据边界

- 该 JVM 回归验证 store 清理和租约边界；尚未验证完整 App 会话入口中的大结果生成、恢复后挂起状态或真实设备行为。
- 会话租约是进程内状态，只覆盖当前 `ActiveExecution` 生命周期。进程重启后的持久挂起引用恢复保护没有由本次改动证明。
- A2-22 还要求同时覆盖活动日志/容器、诊断导出和用户附件；本次只验证工具结果缓存及其读引用，不据此关闭 A2-22。
- 配额不足会在活动 Turn 结束后触发 LRU 回收；本次未增加独立后台 TTL 扫描。显式清理入口仍可回收其余闲置结果。

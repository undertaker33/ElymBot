# W01 · 契约与运行核心 Feedback

## 实际结果

- T04.01 扩展路由、引用、资源作用域和结构化消息段。发送能力检查区分场景、子回复、真实提及和其他不支持的段。
- T04.02 声明平台场景能力、账号类型、入站人工与回传来源、监控检查、插件工具与配置、任务状态、目标、授权和动作回执。工具查询回执绑定来源路由和消息 ID。回复继续使用现有宿主按执行身份固定的目标快照。
- T04.03 公开轮由宿主提供当前授权和安全输入。历史、摘要、补充上下文按作用域过滤，公开图片须通过专用授权读取。工具输入使用安全文本投影，发现和执行同时检查允许列表，公开轮不开放旧工具产物回读。模型请求、工具执行与恢复复核权限，授权变化时停止旧轮。
- 公开摘要携带作用域。宿主可实现 `ScopedHistorySummaryStore` 隔离读写、替换和重叠检查。未实现时自动压缩仅保留在本轮内存，显式压缩拒绝写入。

## 验证

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.01 | `:core:test` | 2026-12-17，T04 工作区 | JVM 合成测试通过，覆盖段顺序、身份、资源范围、根评与父评及能力拒绝 | [CoreContractsTest](../../../../core/src/test/kotlin/com/elymbot/core/contract/CoreContractsTest.kt) |
| T04.02 | `:core:test` | 同上 | JVM 插件契约和工具注册回归通过，覆盖安装身份、授权及拒绝 | [PluginContractsTest](../../../../core/src/test/kotlin/com/elymbot/core/contract/PluginContractsTest.kt) · [ToolRegistryTest](../../../../core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt) |
| T04.03 | `:core:test` | 同上 | JVM 合成测试通过，覆盖公开与私有材料隔离、历史补读、工具拒绝和授权收紧 | [ContextCompilerTest](../../../../core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt) · [ReActAgentRuntimeTest](../../../../core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt) |

在已安装 Android SDK 的 Windows 开发环境执行 `.\gradlew.bat :core:test --offline --console=plain`，14 个测试类共 255 项通过，失败、错误、跳过均为 0。结果对应当前未提交工作区。

复验覆盖同消息号跨账号与安装身份、不同场景能力、旧安装查询回执和公开工具输入。首轮新增来源绑定后，原测试正例缺少来源参数，补齐后完整回归通过。

2026-12-17 审核修复后，`.\gradlew.bat :core:test :app:testDebugUnitTest --tests '*AgentMessageJsonTest' --offline --console=plain` 通过。Core 14 类 257 项，App `AgentMessageJsonTest` 2 项，XML 均为零失败、零错误、零跳过。App 覆盖结构化消息与路由往返及旧续接格式读取，见 [AgentMessageJsonTest](../../../../app/src/test/kotlin/com/elymbot/android/data/AgentMessageJsonTest.kt)。Core 新增公开摘要的隔离存储和内存压缩测试。

上述命令后补充两处保护，显式公开压缩在缺少隔离存储时提前拒绝，提交结果的作用域不符时报告拒绝。独立复审确认摘要作用域修正。再次执行 `:core:test --offline`，14 类 257 项通过，无失败、错误或跳过。此处只计 Core 合成证据，宿主完整模型请求取证归 T04.15。

## 限制与待验

W05 本轮复用已有 `ToolAccessContext.turnInitiator` 只读身份。补充 Core 测试验证宿主标记随安装投影保留，普通复制清空标记。未新增公开身份写入接口。2026-12-17 再次执行 `:core:test --offline`，14 类 258 项通过，零失败、零错误、零跳过。

- 本次仅为纯 JVM 与合成宿主验证。公开范围标签、实时权限、实际平台能力及投递回执须由对应宿主与插件完成接线并联验。未进行设备、真实服务或用户验收。

## 主动动作目标契约（2026-12-17）

- 工具注册表解析调用中的结构化目标与正文，以注册安装身份绑定，宿主批准后向插件提供本次动作。确认等待与工具执行超时分别处理，取消继续传播。
- 新增 `PlatformActionAuthorizationTest` 覆盖额外目标字段、缺失账号、无效场景、批准动作传递和参数篡改拒绝。`.\gradlew.bat :core:test --offline --console=plain` 通过，22 秒。平台实际发送仍需对应插件遵守授权上下文并完成联验。

## T04.45 受限网页会话与工具结果图片

- [网页会话契约](../../../../core/src/main/kotlin/com/elymbot/core/contract/PlatformWebContracts.kt)通过可选宿主接口提供同源导航、固定脚本调用、前台登录、关闭和显式清除。保留已有平台和工具接口签名，Core 不引用 Android 类型或具体站点。
- 只读插件工具成功执行后，注册表核对工具查询授权、安装、来源、会话和当次调用。回读图片前后复查权限，图片只在当轮模型请求中投影，沿用图片预算和备用视觉描述。工具结果文本与检查点不保存图片。插件须限制暂存数量和有效期，结束时清除。
- 首审发现读取后续图片期间可能撤权，复审进一步覆盖最后一个来源授权挂起时前一来源失效。主模型和备用视觉调用均在挂起检查后复核会话，再同步核对图片和描述的来源绑定。媒体类型和大小越界、普通授权异常只影响相关附件。取消继续传播。
- 首轮 `:core:test` 290 项中 3 项失败。两项插件测试误拒绝宿主回复，一项资料图测试重复返回同一回复。修正夹具并补充挂起授权、换号及异常覆盖后，复测 292 项全部通过。证据来自合成工具与模型网关，正式插件和真实模型另验。
- 复审补充同一安装切回原账号和同账号重新登录的场景。图片绑定同时比较当前账号与宿主权限修订号，旧调用的图片失效，新调用仍可读图。W01 和 App 授权接线独审通过，`.\gradlew.bat --offline --no-daemon :core:test` 最终复跑 292 项全部通过，无跳过。
- 正式插件接线后，图片工具可在成功时声明本次未生成附件。无图调用只保留文字结果，不占据图片配额。合成用例在一次请求中保留六个工具结果的正文和一张有效图片，只对坏图提示不可用。另提供可选的 `CommunitySettingsPresenter` 标识，供 App 识别使用官网前台登录的社区账号页面。两项增量独审通过，`:core:test` 293 项全部通过。

## 2027-01-01 T04.45 评论上下文与阅读契约

- [消息契约](../../../../core/src/main/kotlin/com/elymbot/core/contract/MessageContracts.kt) 承载原帖作者、获准读取的正文和楼层标识。楼层公开历史和主人本轮补充材料分别交给上下文编译器，后者不写回楼层。
- 通过[工具契约](../../../../core/src/main/kotlin/com/elymbot/core/contract/ToolContracts.kt)传递本次目标的提交授权和平台回执。主动评论必须经宿主复核，按平台确认的身份、账号、帖子和评论归档。提交结果不确定时禁止盲目重发。
- [计划阅读](../../../../core/src/main/kotlin/com/elymbot/core/contract/ScheduledTaskReadingContracts.kt)作为定时任务和平台的可选能力，分别传递来源、账号、每轮数量、读取结果及提醒领用状态。未提供该能力的既有任务插件仍可处理原有定时任务。
- 本轮 `:core:test` 全量 296 项通过，无跳过。其中 `CommunityDeliveryTest` 两项均通过。

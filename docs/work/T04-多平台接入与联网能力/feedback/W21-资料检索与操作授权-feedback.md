# W21 · 资料检索与操作授权

## 实际结果

### T04.65 跨会话检索与资料可见范围

- `HistoryRead` 增加可见会话分页、指定会话读取、带扫描范围和继续游标的查询，以及按原消息与附件 ID 定位的附件分页。文本附件按字符分片，图片在投影到模型前重新授权。附件元数据、文本和图片各有上限。
- App 从内部有效历史读取。主会话及明确绑定的本人平台来源可跨会话，专属来源限本会话。其他来源沿用原有范围，定时任务只保留原会话受限历史读取，不获得跨会话或新附件能力。读取前后核对来源、当前权限、公开范围、历史上界及修订。待恢复检查点的会话暂不可读取。外部 JSONL 副本不参与读取。
- 普通文件工具只解析当前授权目录的相对路径，过滤所有受管类别及其他会话归属。旧私有 workspace 和本地文本工具的 App 接线、目录声明与专用测试已清理。`ToolResultRead` 继续按原会话引用读取。

### T04.66 Agent 文件操作与逐项授权

- `MaterialList`、`MaterialSearch`、`MaterialRead`、`MaterialCreate`、`MaterialModify`、`MaterialMove`、`MaterialDelete` 接入现有权限中心。浏览、搜索、读取和新建默认允许，修改、移动或重命名、删除各自默认每次询问。
- 一次性确认绑定当前会话、操作、源、目标及不可变内容。确认后和写入前重新核对来源、权限、目录和原件。拒绝、取消、超时或失效不执行写入。操作结果按原调用顺序回填。文件与外发权限独立。
- 列表与搜索限制输出和遍历预算并提供继续位置。正文搜索跳过不可读或变化的单个文件并报告不完整，命中时提供行号与片段。普通文本读取按 UTF-8 字节分片。PDF、DOCX 复用现有本地文档提取，图片与 PDF 页在模型投影前按原目录身份和指纹重核。音视频目录读取返回元数据与不可读取状态，不发起转写请求。
- 历史附件复用本地文档提取。文档流仅暂存于私有缓存，完成、取消或失权后清除。分享和外发继续沿用原目标与资源授权。
- 原消息定位接入现有聊天窗口，精确校验会话和消息。首次读取锚点附近的有界窗口，支持前后翻页和返回最新。界面由 W22 交付。

## 验证

| Checklist 项 | 方法 | 证据与限制 |
| --- | --- | --- |
| `T04.65` | Core 历史读取、附件和图片投影定向 JVM 测试 | 2026-12-26 最终批次 7/7 通过，覆盖跨会话请求、查询游标、元数据限额、图片失效 |
| `T04.66` | App 合成 ModelGateway、真实工具注册和权限策略、内存资料夹具与确认队列 | 2026-12-26 最终批次 26/26 通过，覆盖逐项批准、拒绝、取消、超时、提交前撤权与对象变化、搜索跳过和图像令牌 |
| `T04.65`、`T04.67` | Room 和 JSONL 原消息窗口仪器用例 | 合成数据设备联验通过 |

## 限制与待验

- 实际 SAF 变更和系统选择器交互由 W20、W22、W10 的对应验收覆盖。未访问真实账号或执行外发。
- `ConversationAnchorNavigationTest`、`MaterialDocumentProjectionTest` 和 `FileToolSessionServiceIntegrationTest` 已通过定向设备联验，文件工具首轮修正及复验见 [W10](W10-集成与交付-feedback.md#mumu-设备联验)。文档投影受 32 MiB、40,000 字符及 PDF 页范围限制。搜索正文限普通 UTF-8 文件，文档按需读取。
- Gemini Helium 独立复核已通过文档流、权限重核和原会话定位接线。Agent 与隔离文档提供器的设备组合验收见 [W10](W10-集成与交付-feedback.md#mumu-设备联验)。

## W10 联验

- 从正式 App 主会话和明确绑定的本人平台私聊调用 `HistoryRead`，先列会话，再指定会话查询，最后用原消息和附件 ID 读取。验证专属会话、群和定时任务不获得跨会话权限。
- 选择独立测试目录，在同一轮依序调用 `MaterialModify`、`MaterialMove`、`MaterialDelete`。分别批准、拒绝和在询问期间撤权，核对路径、内容、回填顺序及文件实际状态。外发按原目标和资源另行授权。
- 从 `ElymBotApplication` 的 `materialFileRegistrations`、`AppToolAccessPolicy` 和 `AppHistoryMaterialReader` 可核对正式装配。`MaterialAgentAuthorizationTest` 使用实际运行时、策略与确认队列，资料提供者为内存夹具。设备已核对主会话跨查、附件错配拒绝、文件操作逐次确认及撤权期间不写入。平台宿主使用合成来源核对绑定本人、其他私聊和公开来源，定时来源已有权限矩阵与实时绑定复核，另以已授权的合成定时 AgentRequest 经 ReAct、权限存储、来源策略与 HistoryRead 调用 AppHistoryMaterialReader。MuMu 上 MaterialHistoryAccessIntegrationTest 3/3。定时来源不能列出其他会话，只读当前会话正文，跨会话与两边附件访问均被拒绝；同一数据的主会话跨查及附件读取通过。普通文件工具以权限矩阵验证。未经过签名插件领取、宿主定时调度及真实外发。实际系统目录和文件交互见 [W22](W22-资料空间界面-feedback.md#设备与用户验收)。

## 复现

使用已安装的 Android SDK，执行以下离线单 worker 命令。最终批次构建成功，App 主代码、单测与 AndroidTest Kotlin 编译通过。`git diff --check` 通过，本轮 Gradle 和 Java 进程已退出。

```powershell
./gradlew.bat :core:test --tests 'com.elymbot.core.tool.HistoryMaterialToolTest' --tests 'com.elymbot.core.tool.ToolRegistryTest.historyRead*' --tests 'com.elymbot.core.agent.ReActAgentRuntimeTest.historyImage*' :app:testDebugUnitTest --tests 'com.elymbot.android.session.MaterialAgentAuthorizationTest' --tests 'com.elymbot.android.data.AppToolPermissionStoreTest' --tests 'com.elymbot.android.session.ToolPermissionSourceTest' --tests 'com.elymbot.android.session.ChatHistoryProjectionTest' :app:compileDebugAndroidTestKotlin --offline --no-daemon --max-workers=1 '-Pkotlin.compiler.execution.strategy=in-process' '-PelymbotReleaseChannel=alpha' '-PelymbotAlphaBaseVersionName=0.4.0' '-PelymbotAlphaSequence=3' '-PelymbotAlphaVersionCode=11' '-PelymbotAlphaVersionName=0.4.0-alpha.3'
```

默认页随后收至普通文件 2,048 字节、历史文本附件 1,024 字符。显式请求上限不变，继续位置按实际返回内容计算。以下复验 3/3 通过，覆盖默认续查与显式上限。

```powershell
./gradlew.bat :core:test --tests 'com.elymbot.core.tool.HistoryMaterialToolTest' --offline --no-daemon --max-workers=1 '-Pkotlin.compiler.execution.strategy=in-process'
```

# W20 资料目录与会话归档

## T04.63 统一资料目录与文件操作

- 在 App 数据层接入真实 SAF DocumentsProvider。按需枚举当前根，保留 provider 文档身份与父链，显式检查文件内容指纹和大小预算。目录选择、持久授权及撤权沿用 MediaSpaceStore。
- 普通文件与工作区可通过 MaterialFiles 操作。受管分类通过已登记的目录和文件身份识别，拒绝路径逃逸、身份替换、受管别名与不明确归属。授权回调在写锁外执行，执行前重新核验对象、分类、来源及当前目录授权。
- SAF 没有原子覆盖接口。修改先写同目录新件并验证，再备份原件、提交新件。每次重命名记录身份，失败时仅恢复可核实的原件。不能确认结果时返回 Uncertain，保留原件和恢复记录。恢复不凭同名认领。
- AndroidTest 使用独立临时目录及实际 DocumentsProvider 实现，覆盖选根、后放入文件、撤权、同名替换、别名、授权期间变化、写失败、响应丢失、取消和大文件。

## T04.64 会话资料归档与引用一致性

- 内部 JSONL 和 Room 继续保存事实。聊天、摘要、检查点、工具结果分别投影到所选根的会话目录，附件单独归类。无目录和撤权时继续使用内部会话。外部副本永不回灌。
- 归档由宿主生命周期启动，初始化及待恢复处理完成后对账。增量合并后完整验证旧副本，外部改写时保留旧件并发布新的已验证副本。回退和删除按受影响分类重建或移除已验证的副本。恢复授权后只对账当前根，旧根不被遍历。
- 附件按会话、原消息及附件 ID 定位。App 内移动先验证原件，成功后更新所有共享引用的身份。外部移动、删除或替换使原引用失效，消息保留。删除会话只清关联，外部原件保留。私有附件移动时先验证外部新件并持久化关联，再释放私有原件。
- AndroidTest 覆盖撤权期间新增、恢复授权、回退、外部等长同时间修改、历史锁释放、工具结果预算及多消息附件关联。设备执行由总控安排。

## W21 与 W22 交接

- 正式宿主通过 ElymBotUiService.materialFiles 和 materialArchive 提供服务。测试替身可以返回空，生产服务已接线。未选目录时文件服务返回 NoDirectory，会话资料仍可查询、预览和导出。
- MaterialFiles.root、list、resolve 返回 MaterialEntry。列表不读取文件正文。inspect 在预算内取得指纹，已带指纹的旧引用发生变化时返回 Conflict。逻辑路径仅供显式解析，后续操作使用 MaterialRef 的根和 ID 链。
- read、createFile、createDirectory、modify、move、rename、delete 和 share 接收授权回调。回调后服务复查当前根、对象及分类。W21 按真实来源和当前策略决定授权，受管类别及 sessionId 未知的受管对象一律拒绝通用文件访问。Uncertain 需要先核查，不能盲目重试。
- MaterialArchive.sessions、items、inspect、read、readSession 使用内部有效事实。附件键同时包含 sessionId、messageId 和 recordId。W22 可用该键精确定位原消息，并检查历史窗口的 anchorFound。moveAttachment 接收目标引用与授权回调，失效项仍保留原消息关联。
- share、shareSession 生成只读临时 content URI，由页面通过系统分享选择器授权给用户选定目标。保存使用系统创建文档入口，并将 read 或 readSession 的流写入用户选定的 URI。普通文件使用 MaterialFiles.share 或 read。recent 与 markRecent 提供最近打开记录。

## 验证

- 2026-12-26 在已安装 Android SDK 的 Windows 环境，以 Gradle Wrapper 离线、单 worker、无常驻 daemon 和 Kotlin 进程内编译完成同批 Debug 宿主及 AndroidTest。构建成功，宿主版本为 `0.4.0-alpha.3-debug`，版本号 11。
- 复现命令为 `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --max-workers=1 "-Pkotlin.compiler.execution.strategy=in-process" "-PelymbotReleaseChannel=alpha" "-PelymbotAlphaBaseVersionName=0.4.0" "-PelymbotAlphaSequence=3" "-PelymbotAlphaVersionCode=11" "-PelymbotAlphaVersionName=0.4.0-alpha.3"`。
- 通过 aapt 核对宿主包名 `com.elymbot.android.alpha.debug`，测试包名 `com.elymbot.android.alpha.debug.test`。宿主 SHA256 为 `FEF6CCC1DE536B506B62FC260B93EECD733218F59D916CC89E0E7A48B42DFB76`，测试 SHA256 为 `940074912336D79B2C70E0AA5929F04892AF194A6FBC39DEBC744956CBEFABB4`。构建结束后确认本轮 Gradle 与 Java 进程退出。
- 定向源码差异通过 `git diff --check`，新增源码、测试与反馈通过严格 UTF-8 解码。
- 定向仪器测试入口为 `com.elymbot.android.data.MaterialDocumentStoreTest`，原媒体回归入口为 `com.elymbot.android.data.MediaSpaceStoreTest`。Runner 为 `com.elymbot.android.alpha.debug.test/androidx.test.runner.AndroidJUnitRunner`。
- 首轮构建后交专职设备代理执行 AndroidTest。测试使用独立夹具，禁止访问真实账号及外部资料。系统目录选择器与正式页面的用户行为验收由 W22 汇合后完成。

## 2026-12-26 首轮设备复查与返工

- MuMu 首轮定向仪器测试 11/15 通过。MaterialDocumentStoreTest 为 6/7，MediaSpaceStoreTest 为 5/8。设备使用隔离开发包、合成 DocumentsProvider 和授权夹具，未操作真实账号或正式 DocumentsUI。
- 已选目录撤权时的导入曾误走私有存储分支。现仅在从未选定目录时走私有分支，失权由归档入口拒绝，复制回调不执行。URI 导入复用同一入口。
- 更新媒体身份测试的父链与名称夹具，按根、附件、会话两级目录核对失败清理及重选复用。测试夹具清理新增目录和名称偏好。
- 工具结果测试使用与生产相同的可信应用数据目录边界。另修复分享保留原始检查错误，并在生成分享临时文件前拒绝受管对象和目录。新增分享与父链保护用例。
- 返工后的同批构建与设备复验结果另行登记。设备结果不替代正式系统目录选择器和页面验收。
- 返工后使用上节同一 Gradle 命令完成宿主及 AndroidTest，同批构建成功。宿主 SHA256 为 `6CFAF431F36DF7F945A64997140AB59DD35570EF3C5AFC4FEAFFBE12A30700F0`，测试 SHA256 为 `72870D4E26417F6FD20078AF0FD39B94F1958F085BE79A107764835A371BFC2D`。已核对包名、版本、差异格式和本轮进程退出。
- Gemini Helium 独立审核及差异复核通过。核对分享错误语义、撤权后导入拒绝、受管目录断言和测试夹具边界。此结论为源码审核，设备结果单独记录。
- 专职设备代理在 MuMu Android 15 使用返工后同批 APK 复验。两包验签并以独立 Debug 包在当前用户升级，MaterialDocumentStoreTest 8/8、MediaSpaceStoreTest 8/8，合计 16/16。首轮四项失败全部通过，新增分享限制测试通过。四项测试缓存检查均为零。
- 本轮为 Android 仪器合成 provider 与授权夹具验证。正式 DocumentsUI、分享页面交互及用户验收仍待后续页面与总包联验。

## 2026-12-26 有界资料窗口与执行前复核

- MaterialArchive.page 支持按会话和类别查询，默认返回末页，BEFORE/AFTER 游标排除游标行。CHAT 可按消息 ID 精确居中，缺失时返回空页及 anchorFound=false。失效游标返回 Conflict，单行超限返回 TooLarge。页字节预算只保留完整行，前后游标继续指向未读取范围。counts 返回当前分类数量。
- 聊天行提供正文、附件标识和有序显示片段，不包含附件二进制及工具结果正文。完整导出仍走带明确预算的 readSession。分页使用现有消息位置树、ID 索引及按需维护的分类元数据索引，锁外序列化。
- 聊天宿主可使用 transcriptAround、transcriptPageAfter 和 observeMaterialRevision 读取当前可见消息窗口。失效锚点不会回落到末页。
- MaterialExecutionGuard 由调用方以协程上下文提供非交互策略复核。原授权回调在锁外最多执行一次，实际写入前在锁内重新检查。操作已开始后失权时沿用备份与恢复语义。未设置 guard 的用户页面调用保持原接口。
- 新增仪器用例覆盖超过 4 MiB 的会话分段、精确锚点、隐藏与回退失效、单行预算、分类数量，以及创建、修改、重命名、移动、删除和读取的撤权复核。源码已交集成批次编译，当前未单独运行 Gradle、ADB 或设备验证。

## 2026-12-26 增量审核返工

- 创建临时件或备份原件后失权时，只有确认原件和临时件恢复到原状态才返回 Denied。清理、回滚或身份无法确认时保留 Uncertain，禁止盲目重试。
- 读取两次执行复核均传递最近一次核验的资料条目。
- 分页大小下界仅使用实际输出的正文与附件标识。未输出的标准化消息元数据长度不再导致合法页误报 TooLarge。
- 新增合成夹具用例覆盖创建后失权、备份后失权回滚、清理失败保持不确定、读取最新元数据及精简 JSONL 的字节预算。集成批次已在 MuMu 通过创建后取消清理、创建或备份后失权回滚及守卫复核用例。长聊天归档、精确锚点和分页预算通过同一资料仓储定向设备测例。

## 2026-12-26 副本清理恢复返工

- 旧 JSONL 从现行索引移出时，将原树、父链、文档 ID、名称和摘要持久记录为待清理项。新副本发布与旧件登记使用同一次偏好提交。删除失败、授权中断、目录查询不完整或身份无法核实时保留记录。
- 当前根恢复访问后，只核对待清理的已知文档。完整身份与内容摘要仍匹配时才删除。确认文档消失或外部改写后结束该项清理，外部文件保持原状。附件原件不进入 JSONL 删除队列。
- 回退和删除的清理失败返回待重试结果，宿主继续按有界次数重试。重启或重新授权时继续处理持久记录。待清理件不会成为现行副本，也不会参与历史读取。
- MaterialDocumentStoreTest 新增 retiredCopiesSurviveDeleteFailuresAndReauthorization、cleanupPreservesExternallyChangedReplacedAndAttachmentDocuments、archiveRetriesFailedCleanupAfterRollbackAndSessionDeletion。覆盖 provider 删除返回失败或抛异常、重建实例和同根重授权、外部等长改写、同名替换及附件保留。
- Gemini Helium 增量复审通过。Alpha.3 Debug（版本码 11）在 MuMu Android 15 上三个新增归档清理仪器用例全部通过，另复验 archiveRecoversAfterRevocationRollbackAndExternalSameSizeEdit 通过。覆盖副本删除失败后的重新授权、回滚与会话删除后的清理重试，以及同名替换、外部等长改写与附件原件保留。使用合成 DocumentsProvider 和授权夹具。正式系统目录、切换与撤权见 [W22](W22-资料空间界面-feedback.md#设备与用户验收)。

## 2026-12-26 视频只读打开与列表优化

普通视频通过现有文件提供器签发单文件短期只读令牌，系统仅获得该 URI 的读取权限。重开时复核当前根授权、文档身份和分类。令牌在切换目录时失效，受管附件仍通过原归档授权与大小限制访问。实际文件描述符核对设备、inode、大小和时间版本，并保留首尾采样及已有完整指纹的验证。时间精度取决于系统和文件系统，采样无法证明全部内容未变，已交付的文件描述符无法由应用追撤。

目录列表在子项查询后共享本次受管元数据快照，逐项保留别名和授权检查。GPT-6.1 Terra High 针对性复审通过，差异格式自查通过。设备复验结果见 [W22](W22-资料空间界面-feedback.md)。

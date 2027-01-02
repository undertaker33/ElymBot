# W19 消息协议与媒体 Feedback

## T04.57 模型与资源能力核实

2026-12-20 完成源码静态核对及公开官方资料核对。以下说明当前实现边界和后续实施路径。尚未执行构建、自动化、设备或真实平台验证。

### 当前入口与限制

| 范围 | 源码证据与结论 |
| --- | --- |
| 模型 | [ModelContracts](../../../../core/src/main/kotlin/com/elymbot/core/contract/ModelContracts.kt) 的模型内容只有 Text、Image，探测覆盖可用性、视觉和工具调用。[请求编码器](../../../../core/src/main/kotlin/com/elymbot/core/model/OpenAiCompatibleRequestEncoder.kt) 使用 Chat Completions，用户图片编码为 base64 data URL 的 image_url，其他角色不接受图片。语音、视频、文件没有原生编码或能力报告。 |
| 消息与历史 | [消息契约](../../../../core/src/main/kotlin/com/elymbot/core/contract/MessageContracts.kt) 已有有序段、Audio、Video、File、MessageReference 与带 scope 的媒体引用。[AgentMessageJson](../../../../app/src/main/kotlin/com/elymbot/android/data/AgentMessageJson.kt) 按数组保存段，未知类型降为 Unknown；媒体说明主要是占位。[历史投影](../../../../app/src/main/kotlin/com/elymbot/android/session/AuthorizedHistoryImages.kt) 支持受权图片定位及描述，当前未提取音视频或文件内容。 |
| App | [聊天入口](../../../../app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt) 使用单张 ImageOnly 选择；[会话服务](../../../../app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt) 的 send 接受单个 image Uri。平台入站逐段处理，图片可复制到私有存储，音视频及文件仅保留元数据。入站上限 32 段、文本 40,000 字符、单图 12 MiB、图片合计 24 MiB、历史单图 10 MiB；未投影媒体元数据判断阈值 16 MiB。当前这些数值不能视作音视频转换已受限。 |
| 微信 | [消息解析](../../../../plugins/wechat/src/main/kotlin/com/elymbot/android/plugins/wechat/WechatMessages.kt) 只解析文字和图片，其余为 Unknown，引用通过同账号原会话 ID 或可用内联内容处理。图片引用缓存上限 512，重启或淘汰后不保证可重新取原件。[媒体读取](../../../../plugins/wechat/src/main/kotlin/com/elymbot/android/plugins/wechat/WechatMedia.kt) 解密并识别 JPEG、PNG、GIF、WebP，受调用方上限及 20 MiB 插件上限约束。[发送实现](../../../../plugins/wechat/src/main/kotlin/com/elymbot/android/plugins/wechat/WechatPluginEntrypoint.kt) 虽声明 TEXT、IMAGE，当前 sendLocked 仅接受 Text，拒绝原生引用；必须经 sendWithContext 携带原消息上下文。需补齐图片出站及与实际能力一致的声明。历史任务记录中的图片引用证据不能证明当前入口支持图片发送。 |
| QQ | [OneBot 解析](../../../../plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/OneBotMessageParser.kt) 可识别 image、record/audio/voice、video、file 并建立资源引用；[插件入口](../../../../plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPluginEntrypoint.kt) 的 copyMedia 使用资源注册表与有界读取，发送声明及实现只接受文本和群提及，支持同路由回复。App 当前只导入图片。解析媒体名称不证明 NapCat 实际可下载或可发送。 |
| 出站 | [平台契约](../../../../core/src/main/kotlin/com/elymbot/core/contract/PlatformPluginContracts.kt) 按场景核对发送能力、引用路由和段类型，结果区分 Delivered、Failed、Unknown。需同时核实资源所有权、原目标、当前授权及适配器真实能力。部分发送后失败或回执不明不得自动重发或记录全量送达。 |

### 官方资料与实施建议

- [OpenAI 文件输入](https://developers.openai.com/api/docs/guides/file-inputs) 说明 Chat Completions 的 file 内容仅支持 PDF，Responses 对其他文件另有处理。[视觉指南](https://developers.openai.com/api/docs/guides/images-vision) 支持图像输入。兼容端点的具体支持仍取决于服务与模型，应保留 UNKNOWN 并按实际请求处理失败。
- [OpenAI 文件转写](https://developers.openai.com/api/docs/guides/speech-to-text) 使用独立的 /v1/audio/transcriptions，单次文件最多 25 MB，支持 flac、mp3、mp4、mpeg、mpga、m4a、ogg、wav、webm。[音频理解](https://developers.openai.com/api/docs/guides/audio-understanding) 提供 Responses 的音频输入，模型和端点各有限制。现有聊天配置不能据此推定可用转写服务。此处仅为接口背景，本轮不接入独立转写端点。
- [OpenAI 视频处理示例](https://developers.openai.com/cookbook/examples/gpt_with_vision_for_video_understanding) 展示抽帧供视觉模型处理，该示例已归档。优先复用 Android [MediaExtractor](https://developer.android.com/reference/android/media/MediaExtractor) 分离音轨与 [MediaMetadataRetriever](https://developer.android.com/reference/android/media/MediaMetadataRetriever) 读取时长和画面，按指定时间段限制帧数、分辨率和音频长度。实际编解码取决于设备，需测试失败路径。保留时间戳与原始片段偏移，字幕存在时读取可用字幕，缺失时结合转写与抽帧。
- [Android 文档访问](https://developer.android.com/training/data-storage/shared/documents-files) 支持用户选择文档 URI。建议按序导入用户指定的资料空间，未选择目录时沿用原有私有存储，限制实际字节、解压后大小、提取字符及页数；纯文本按编码读取，结构化文档按明确格式提取，扫描件和未知格式报告限制。[PdfRenderer](https://developer.android.com/reference/android/graphics/pdf/PdfRenderer) 可渲染页面，不能据此假定有通用文本提取能力。
- [OneBot 11 标准](https://github.com/botuniverse/onebot-11)及 [NapCatQQ 官方仓库](https://github.com/NapNeko/NapCatQQ)可用于核对协议。插件应按目标能力逐段发送，保留顺序和未知结果；微信只在本人原会话及有效上下文内自动发送获准的已有媒体，不恢复人工代回复和手动选图。

### 待验证与边界

后续用合成消息覆盖多图混排、引用失效、未知段、媒体超限、取消和资源清理；验证同会话授权及撤权、目标变化、未知回执。实际模型端点、设备编解码和平台上传能力仍需对应授权下验证。真实 ClawBot 联验须待全部开发和离线集成结束，并另获真实外发授权。微信无法覆盖的路径留待适用平台。

用户已决定仅使用平台已有转写和当前主模型的原生能力，本轮不新增语音转写服务。后续接入 STT 时更新微信 ClawBot（`wechat`）和 napcatqq（`qq`）的音频与视频适配，并复核届时已接入的 Telegram、QQ 官方机器人、小黑盒和 B 站的可用音轨与转写路径。助手可发送本轮、引用和同来源会话中可读历史的已有媒体，执行时仍须复核授权、来源及目标。若能力不足，呈现缺失和可用材料。

### 合成媒体基准

在主机使用 Windows System.Speech 合成三句英语，使用 FFmpeg 生成 6 秒、160×120、10 fps 的纯色画面及带时间轴的字幕。样本仅用于离线验证。FFprobe 实测主样本约 33 KB，含 H.264 视频、AAC 音频、mov_text 字幕三轨。音频为合成语音，已验证三段均有非零音频信号，未进行语音识别准确率测试。

| 时间范围 | 预期画面 | 合成语句与字幕时间 |
| --- | --- | --- |
| 0–2 秒 | 红色 | Red square.，0.2–1.8 秒 |
| 2–4 秒 | 绿色 | Green square.，2.2–3.8 秒 |
| 4–6 秒 | 蓝色 | Blue square.，4.2–5.8 秒 |

主机 FFmpeg 在 1、3、5 秒抽取的 RGB 分别为 (254,0,0)、(1,128,1)、(0,0,255)。提取音轨得到约 6.04 秒单声道 PCM，三个时间窗的峰值分别为 -11.7、-15.8、-16.5 dB。字幕往返提取保持表中三个时间段。截取 2–4 秒得到 2 秒视频及音轨，画面预期绿色，字幕对应第二句。该截取样本未封装字幕，字幕验证使用主样本。

后续 Android 仪器测试可将主样本作为测试输入，分别检查三轨识别、三个时间点画面、2–4 秒范围及第二条字幕。音轨可通过解码后信号和时长核对。样本文件可在测试准备时按上述参数重建并作为测试资源提供，避免依赖忽略目录的跨机器路径。Android 设备解码、平台转写与模型识别均待实测，主机结果不能证明 Android 支持。

### Android 实施研究

现有最低 API 为 26。App 以资料空间归档原件为准，仅未选择目录或处理旧数据时保留原私有存储路径。临时转换文件用完即清理。处理时复用资源租约，先核实路由和权限，再按实际字节导入；处理过程中复核授权，取消或失败释放临时资源。用 [MediaExtractor](https://developer.android.com/reference/android/media/MediaExtractor) 枚举轨道并按时间读取样本。定位可能落在邻近同步点，需过滤范围外样本。按实际编码选择解码或封装，不能把压缩样本直接当 PCM。字幕依实际轨道格式解析，缺失时保留明确状态。

[MediaMetadataRetriever](https://developer.android.com/reference/android/media/MediaMetadataRetriever) 的近邻画面读取不保证精确时间。API 27 起可用 getScaledFrameAtTime，API 26 需对全尺寸解码的内存风险设限。限制采样数量、尺寸及时间范围，释放解码器、文件和位图。需要精确帧时间时应以解码输出时间戳核对。Android 编解码能力须在对应设备验证。

用户已确认图片单张 12 MiB、合计 24 MiB，音视频单件 100 MiB，所有附件每轮合计 150 MiB，单次分析最多 10 分钟和 20 帧，文件 32 MiB、提取最多 40,000 字符。保留现有入站 32 段限制。按实际读取字节执行上限，视频只处理所选范围，避免整件读入内存。解压等内部处理的防膨胀预算仍需在实现中设置并记录。

转换边界建议接收已授权且仍有效的原件、媒体类型、可选起止时间与预算，返回带来源和时间信息的文本、画面及可用音轨，或明确的超限、格式不支持、资源不可用、转换失败结果。调用方持有资源租约并传播取消。平台已提供的转写优先保留，当前主模型能原生接收时按能力使用；缺失时报告可用材料，不新增转写服务。

格式建议优先支持 UTF-8 与带 BOM 文本、Markdown、CSV、JSON、SRT/VTT，再处理 DOCX 和具备可用提取能力的 PDF。音频优先 WAV、MP3、M4A、OGG，视频优先 MP4 的 H.264/AAC 组合。其余格式按实际解码结果反馈。扫描 PDF 需要另行具备识别能力，不能从页面渲染能力推定文本可提取。

### 入口与验证边界

[Chat Completions 音频输入](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create)支持在用户消息中用 input_audio 提交 WAV 或 MP3。仅对所选主模型尝试该能力。平台已有转写优先，无音频能力时保留可用画面、字幕和正文。独立转写不在本轮接入。资料空间经系统目录授权，归档后只以原件为准。首版全部附件每轮合计不超过 150 MiB。

## T04.58 消息段与引用历史

Core 加入按段序号附加的内联引用、语音和时长信息，以及按单次授权读取已有媒体的可选平台接口。既有平台消息构造、复制及发送入口保持原签名。主机执行 `./gradlew :core:test --offline`，263 项通过，含索引与时长校验、防御性复制和原构造签名检查。App 历史、资料空间和界面验收另记。

### 历史与资料空间阶段验证

Android 15 模拟器的 Room 21 → 22 与 22 → 23 升级路径通过。以真实会话服务接收入站片段后重建宿主，验证了顺序与引用身份不重新绑定。设置页的 9 项仪器测试覆盖系统目录请求、授权标记、取消、改选、解除、不可用状态、异常和中英文无障碍。目录操作和断言使用测试文档提供器，不读取用户文件。首次聊天展示测试发现，引用中的文件标签与同行文字有内边距差，按两者顶部坐标完全相等判断顺序会误判。下文记录修正后的结果。

### T04.59、61 共享 Core 交付

2026-12-20 执行 `./gradlew :core:test --offline`，279 项通过，未跳过。多图视觉回退逐张复核访问权，保持文字和图片顺序。主模型的音频输入使用现有模型连接，除固定转写指令及音频块外，不传历史、工具和容器中的附加信息。通过本地模拟端点检查了 WAV、MP3、无效输入、拒绝、失败响应和取消。未连接真实模型，识别质量不由这组测试判定。

`reply` 支持宿主当轮提供的已有媒体标识，继续兼容普通文字。模型不能提供路径和收件人。测试覆盖混合段顺序、伪造和撤销的标识、重复提交、结果未知、提交前取消及可修正的无效请求。此次 Core 交付提供共享接口，App 持久化、平台投递和真实微信结果另记。

### T04.58、60、61 聊天界面、资料空间及队列回归

Android 15 模拟器使用当前用户，调试宿主与测试 APK 来自同一构建。运行下列 41 项仪器测试，41 项通过，未跳过。设备连接中断时尚未启动的测试在原模拟器恢复后补跑，已通过的分组未重复计算。

| 验证入口 | 结果与边界 |
| --- | --- |
| `ChatMediaDisplayUiTest` | 3 项。主会话和只读平台会话分别呈现正文与引用，混排顺序、缩略图、不可用和未知类型回退、旧图片不重复。引用标签同行按纵向重叠和左右顺序判断，换行按上下位置判断。 |
| `ChatTurnControlUiTest`、`ChatPlainTextUiTest` | 2 项定向加 1 项。等待回答与暂停草稿按原文精确匹配，历史滚动后的反向断言同步验证，纯文本展示不丢星号。 |
| `ChatMediaInputUiTest` | 5 项。附件与文字顺序、移除、超限、草稿隔离、只读微信会话没有人工回复入口。结合 `ChatMediaInputTest` 核对单图在文字之前、斜杠开头、混排换行和多类大小边界。 |
| `MediaSpaceStoreTest`、`InvalidContextMediaCleanupTest` | 7 项加 1 项。合成文档提供器覆盖按会话归档、同名与移动、切目录、授权变化、取消和回滚。旧私有路径保持可用，清理时保留仍被引用的附件。 |
| `RoomReplySubmitterTest` | 22 项。真实 Room 入队和历史投影覆盖纯媒体、图文顺序、原件删除后重放、重复标识、错误目标、跨安装实例、部分撤权和多目标拒绝。媒体投递按资源身份解析，平台附加的提及段不改变历史附件下标。 |

该阶段通过 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`，App JVM 326 项通过。文件读取与目录权限测试使用合成数据。以上队列结果不代表外部平台已经收到消息。

### T04.59、61 处理与投递实测

补充静音、失败分块、时间范围和文档字符边界后，执行 `:core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`，Core 280 项、App 327 项通过，两个 APK 构建成功。以下为 Android 15 模拟器的离线验证。

- `SharedMediaProcessorTest` 7 项通过。以 `t04MediaFixture=true` 启用合成样本，截取 2–4 秒，解出约两秒非静音的 16 kHz WAV，在 3 秒解码的 JPEG 中核实绿色，并取得同一段字幕。另验 8 kHz 重采样、授权变化、静音与失败停块、文本和 DOCX 限额、无效来源及取消。转写回调为模拟实现。
- `T04PlatformHostTest` 的 `requestedMediaIsQueuedAndDeliveredToOriginalPlatformOnly`、`appMediaReplyReturnsOnlyToItsLocalTranscript`、`mediaRevocationAndUnknownReceiptsNeverSendOrRetry` 均通过。经真实宿主、模拟模型和合成平台句柄确认了原目标与原件字节一致，App 本地文件回复不投向平台，发送中更换账号不会外发，结果未知没有重复发送。
- 平台已有转写优先。缺少时间戳的整段转写不能代表用户指定的片段。指定范围时只处理范围内的音轨；原生输入不可用时停止后续分块，保留可用的字幕、画面或正文。未启用独立转写服务。

### 资料空间正式入口与异常

在 Android 15 模拟器的空白 App 中，从「设置 → 资料空间」调起系统目录选择器，选择新建的空测试目录并授权。设置显示该目录可用，冷启动后仍可用。解除授权后回到「未选择」，已移除本轮空测试目录。无需配置模型。

补验 `MediaSpaceStoreTest` 8 项和 `ChatMediaInputUiTest.actualLimitFailureKeepsTheDraft` 通过。包含改选目录失败时保留原设置、记录未释放授权以便清理、丢弃尚未提交的归档时不令其可复用、已归档原件复用时仍执行实际大小限制，以及宿主报告超限后保留草稿。目录选择使用真实系统组件，读写和异常覆盖使用测试提供器。

### 微信离线协议及签名装配

微信端 `:plugins:wechat:testDebugUnitTest` 15 项通过。覆盖图文和语音元数据、有序引用、加密上传及临时文件清理、空或损坏密文、超限、取消、传输回调失败、原目标与上传后撤权、部分投递和未知回执。普通音频作为音频文件发送；微信原生语音仅作为输入，不合成语音。

通过 JDK 17 和各模块的 `package-plugin.ps1 -Offline` 构建微信、联网搜索和定时任务三个独立签名包，使用与调试应用一致的版本 `0.4.0-alpha.2-debug` 和一次性测试密钥。Android 15 模拟器以 `signedPluginFixtures=true` 执行 `SignedPluginIntegrationTest`，各自单装及三件同装共 4 项通过。核对动态装载、微信媒体接口和能力声明、停用、恢复及卸载。临时签名私钥和设备上的四件测试输入已清理。本次未发布，旧版宿主不能直接装载依赖新增接口的插件，后续发行应按新宿主代码设置目录最低版本。

### T04.58–61 资料空间、模型与宿主复验

- `MediaSpaceStoreTest` 8 项通过。手动放在当前会话目录的文件只有经用户选择且目录和文档身份相符时才原位登记，不生成第二份，导入回滚不会删除用户原件。选择根目录或其他位置的文件时仍创建可见会话归档，原处文件保留。用户移动、删除或替换归档后，消息和引用保留，原件不可用。未进行目录内容索引。
- `SharedMediaProcessorTest` 9 项通过。在原 7 项上增加了 DOCX 段落和字符边界，以及 Android 15 的 PDF 文本预算用尽后不再渲染下一空白页。App JVM 327 项通过，涵盖复合时间、日期与错误区间、各类附件上限和混合总量。混合用例以音视频 100 MiB、文档 32 MiB、图片 12 MiB 和 6 MiB 正好用满 150 MiB，继续保留 1 字节会被拒绝。
- `T04PlatformHostTest` 的显式引用路径首次投递未通过。平台已经有精确目标快照且出站引用为空时，投递错误地回退到入站引用，缺少完整场景的路由被拒绝。修改为仅在没有快照时使用旧路由。复验显式引用、同来源历史、缺失引用不串用、微信内联引用、跨无关文档取图、社区引用及公开与私有会话隔离，6 项通过。媒体回传只用当前请求允许的原件，无法确认身份或目标时拒绝。
- 资料空间原位登记合入后，另以同构建的宿主及测试包完成资料空间 8 项、原件回传与重启恢复等 4 项、实际超限后草稿保留 1 项，共 13 项通过。阶段复跑数量不累计到 Checklist。平台句柄为隔离测试实现，未连接真实账号。

### 正式入口复验与清理

应用单元测试 327 项、Core 280 项通过。Android 15 模拟器确认从当前会话目录手动选入的原件不重复归档，归档目录以外的源文件保持原样。应用内验证与平台验证只在明确授权的原目标发送。媒体请求遇到第三方收件人、缺少明确引用、原件已失效或身份不符时，不得借用不相关历史附件。

定向验证后已移除模拟器临时调试及仪器测试包、测试数据、签名输入和合成媒体缓存，核对原有应用安装状态未变。模拟器已恢复测试前的关闭状态。未使用真实 QQ 或微信账号。

### T04.60、61 napcatqq 离线适配

本轮只处理媒体。按项目锁定摘要核对 NapCat v4.18.42 的媒体发送实现，未启动 QQ，未重复调查跨端自身消息。支持私聊和群聊的有序图文、音频、视频及文件，使用 `send_private_msg` 或 `send_group_msg` 的对应消息段。插件逐件写入运行时专用暂存目录，动作参数仅含隔离环境中的随机文件路径。大文件未放入 WebSocket 消息正文，保留 1 MiB 帧上限。发送前复核目标、授权和大小，出站动作超时后不自动重发。临时文件在调用结束后清理。

使用 `:plugins:qq:testDebugUnitTest` 定向覆盖 OneBot 解析、入站媒体、下载、出站协议、能力与反向 WebSocket，26 项通过。修正了旧能力断言、锁定期间的跨句柄读取和超限异常分类，覆盖原件字节、暂存路径、作用域拒绝、权限变化、部分投递、取消和未知结果。以 JDK 17 和仓库锁定的 rootfs 输入构建与调试应用同版本的独立临时签名包，验签通过，测试私钥已清理。没有执行真实登录、扫码或消息收发。设备端转码、上传和实际收件效果保留至用户恢复真实联验。

### 包级审查后的复验

微信插件在混合回复每段发出前重新核对宿主授权。协议测试用「先文字后图片」确认首段前撤权无外发，用「先图片后文字」确认图片回执时撤权会停止后续文字并将整体置为结果未知。微信插件 JVM 15 项通过。重新构建同版本微信测试签名包，测试私钥已清理。

QQ 插件 26 项定向媒体和传输回归全部通过。全量 JVM 197 项首轮 196 项通过，`QqPlatformRuntimeMonitorTest.connectedMonitorUsesHeartbeatDisconnectAndGuestExitEventsInsteadOfLoginPolling` 在恢复心跳时对请求计数的严格递增断言失败。模拟状态请求已计数但还没结束时，恢复心跳可能由同一次请求处理。未修改监控逻辑或放宽断言，在相同版本单独复跑该项通过。此处均为模拟测试，未连接真实 QQ。

### T04.59–61 末轮修正和结论

修正平台超限状态传递、微信原件无法读取时保留可用平台转写、第三方收件人误判，以及混合回复的文字段撤权复查。原件失效后仍有转写时，整段请求可以使用有界转写。没有对应时间轴的全文不会冒充指定片段。对明确的第三方转发请求不提供发回原件的授权。对要求发回自己刚收到的图片，判断发送动作后的收件人，避免把「收到」当成指定其他目标。

- 最终运行 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`，App 329 项通过，含接收人正反例、超限持久化、正文和引用展示。Core 280 项和微信插件 15 项通过。
- Android 15 模拟器补验 7 个不同用例均取得通过结果。宿主 2 项验证了缺失语音原件时保留平台转写、截段不误用全文、超限状态和显式引用与同源历史。聊天展示 4 项含超限正文和引用，其中一项首次启动时未取得 Compose 层级，同包单独复跑通过。微信修正后重新打包，`SignedPluginIntegrationTest.wechatAlone` 通过。再次清除测试输入、双包和数据，关闭模拟器。
- 独立审核指出的问题已按实际入口修正并复验。T04.58–61 对应离线验收通过。真实平台验证与最终用户验收见 [W10](W10-集成与交付-feedback.md#t0462-消息与媒体分项集成)。

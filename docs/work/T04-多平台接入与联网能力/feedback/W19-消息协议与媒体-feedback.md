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

# W06 · 联网插件 Feedback

## 实际结果

- 新增 `plugins/web` 独立 Android 插件、入口、构建和 `package-plugin.ps1`。按 W02 的公共打包函数签名，仅在 `settings.gradle.kts` 登记模块。
- `web_fetch` 使用 OkHttp 在设备直接读取，Jsoup 提取正文，返回来源、状态与文本行定位。逐跳校验公开目标，固定实际 DNS 地址，禁用代理、Cookie 和自动重定向，限制跳数、时间与体积。区分登录、访问限制、动态空壳、正文不足、无正文和类型不支持。
- `web_search` 与 `web_extract` 分别声明授权，共用 `tavily_key`。搜索返回摘要，提取返回正文及部分失败信息。云提取先校验 URL、公开 DNS 和匿名读取结果，拒绝含查询、凭据特征、私有路径或登录页面的地址。
- 配置通过 `PluginConfigurationHandle` 暴露单个 write-only 字段，使用 Android Keystore 加密保存，空串清除。准备阶段不写入文件或密钥。宿主按声明的 `configurationKeys` 刷新可用性与逐项授权。服务只通过 Bearer 请求头接收 Key，响应复制白名单字段并清除 Key。
- 大文本返回交宿主现有工具结果存储与 `ToolResultRead`；单次正文限制 100000 字符。搜索和提取分别使用 Tavily 官方 [Search](https://docs.tavily.com/documentation/api-reference/endpoint/search) 与 [Extract](https://docs.tavily.com/documentation/api-reference/endpoint/extract) 接口。

## 验证

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.16 | `./gradlew.bat :plugins:web:testDebugUnitTest --offline --console=plain`，设置 `ELYMBOT_WEB_LIVE_TEST=1` | JDK 17、Gradle 9.9.1、Android SDK 37、OkHttp 5.5.1、Jsoup 1.18.1 | JVM 自动化通过。安全策略 3 项，读取 5 项，含公开 example.com 无 Key 实际 HTTPS 读取，零跳过。受控响应覆盖正文、登录、限制、空壳、无正文、类型、重定向和云端预检。 | [测试](../../../../plugins/web-search/src/test/kotlin/com/elymbot/android/plugins/web/WebPluginTest.kt) |
| T04.16 | `./gradlew.bat :plugins:web:packagePluginDex --offline`；`plugins/web/package-plugin.ps1` 一次性 RSA 签名 | JDK 17、Build Tools 37.0.0 | 构建与独立脚本通过。核对插件 ID、入口、RSA 签名、载荷 SHA-256、长度和 classes.dex。临时密钥与签名测试包已清除。 | [脚本](../../../../plugins/web-search/package-plugin.ps1) · [构建](../../../../plugins/web-search/build.gradle.kts) |
| T04.17 | 同一 JVM 测试命令，受控服务响应 | JUnit 4、Kotlin/JVM | 3 项通过，覆盖摘要与全文、部分成功、空结果、无效 Key、配额、限频、错误响应及凭据回显清除。安全策略覆盖含凭据、私网和签名链接。 | [测试](../../../../plugins/web-search/src/test/kotlin/com/elymbot/android/plugins/web/WebPluginTest.kt) |
| T04.17 | 声明与配置接线检查 | 静态检查 | 三个独立工具，搜索与提取各依赖同一配置键，读取无 Key。配置更新和读取不回传密钥。 | [入口](../../../../plugins/web-search/src/main/kotlin/com/elymbot/android/plugins/web/WebPluginEntrypoint.kt) · [配置](../../../../plugins/web-search/src/main/kotlin/com/elymbot/android/plugins/web/WebConfiguration.kt) |

## 限制与待验

- 真实 Tavily 搜索与提取各一次成功，结果见下方记录。无效 Key、配额、限频与部分成功使用受控响应验证，未对真实服务触发这些错误。
- 本轮没有 Android 设备测试。Keystore 写入与解密、插件宿主装卸验签、逐项撤权和长结果回读需要基座集成验证。Android 主应用现有网络安全配置限制明文 HTTP，设备上的公开读取优先使用 HTTPS。
- 云端预检拒绝已识别的私有地址与登录页。公开可匿名读取的短链接无法仅凭 URL 证明其共享意图，服务端后续解析行为也由服务商控制。对敏感内容应使用设备读取。

## 审核返工与联验

- 搜索适配在发出请求前拒绝当前 Key、常见凭据赋值、Bearer、常见令牌前缀、JWT、私钥标记和链接。正常公开关键词和站点限定仍可搜索。规则针对明显凭据特征，无法识别任意未标记秘密。
- T04.17 新增受控传输测试，逐个输入凭据样例并断言零请求，正常搜索断言一次请求。最终 JVM 测试共 11 项通过，零跳过，包含公开 HTTPS 无 Key 读取。
- 最终版本重新执行独立签名实包，身份、RSA 签名、载荷 SHA-256、长度和 DEX 均通过，临时签名材料与包已清除。
- 宿主加载与配置由 W10 在专用临时验收工作区使用正式入口联验。使用一次性签名实包核对宿主验签、DEX 加载、三个工具注册、配置状态与凭据隐藏、停用和启用后的句柄失效。设备测试遵守临时用户隔离和数据清理规则。该联验尚未执行。真实 Tavily 调用见下方记录。宿主逐项授权与长结果回读继续由 W10 联验。

## 独立复审（2026-12-17）

更正前次复审：遗漏了 TavilyService.search 中的 SearchInputPolicy。该入口在 transport 前拒绝常见凭据、令牌与链接；新增受控测试断言样例零请求，正常查询发送一次。静态复审未发现此前所述阻断，可按现有构建与验包证据独立提交；设备及真实服务联验仍待完成。本次未运行测试。

## 真实服务验证（2026-12-17）

| Checklist 项 | 方法 | 实际结果 |
| --- | --- | --- |
| T04.17 | [TavilyLiveTest](../../../../plugins/web-search/src/test/kotlin/com/elymbot/android/plugins/web/TavilyLiveTest.kt)，正式 TavilyService，测试专用官方 HTTPS 单次请求传输 | 搜索成功，5 条，来源域 www.iana.org、www.scribd.com |
| T04.17 | 同一测试，独立提取一次 | 提取成功，1 条，来源域 www.iana.org |

测试仅在显式启用时从测试进程环境指定的本地文件读取凭据。传输限定官方 HTTPS 主机和接口，禁用代理与重定向，使用固定长度请求避免重放。测试输出仅含类别、数量与来源域。JVM 测试 1 项通过，零跳过。此次结果证明服务返回成功及结果条数，未保留正文供复核。宿主逐项授权和设备加载仍待联验，Checklist 保持未勾选。

## 独立复审补充（2026-12-17）

静态复审 opt-in 实测：测试只读取指定文件中的凭据，传输固定官方 HTTPS 接口且不输出响应或异常原文；反馈限定为结果条数与来源域。未发现本次改动的泄露或提交阻断。该测试使用专用传输，不能替代设备宿主与正式网络栈联验。本次未使用凭据、网络或运行测试。

## 受控超时与私链复验（2026-12-17）

- [WebToolFailureTest](../../../../plugins/web-search/src/test/kotlin/com/elymbot/android/plugins/web/WebToolFailureTest.kt) 通过正式工具入口覆盖 web_fetch 的协程期限、web_search 和 web_extract 的传输超时分类。断言失败状态与 timeout，提取在公开预检后模拟服务超时。
- 受控重定向分别指向私网字面地址和解析为回环地址的域名。读取和云提取均拒绝，云服务零请求。搜索和提取的服务重定向返回失败，未继续访问私网。
- 定向执行 `./gradlew.bat :plugins:web:testDebugUnitTest --tests '*WebToolFailureTest' --tests '*WebReaderTest' --tests '*NetworkSecurityPolicyTest' --tests '*TavilyServiceTest' --offline --console=plain`。14 项通过，1 项公开网络测试按默认条件跳过。未使用真实网络或 Key。
- 为受控测试给内部构造函数提供默认读 Key 和期限参数。正式入口仍使用配置读取、30 秒期限及原有 HTTP 传输。

- 当前源码再次通过独立脚本的一次性 RSA 签名实包验证。核对 Host API v2、发布者与入口、签名、载荷 SHA-256、DEX 魔数和入口类。临时密钥和签名包已清理。正式入口使用默认配置读取、30 秒期限与 PublicHttpTransport。综合结论见下节。

## T04.16、T04.17 综合验收（2026-12-17）

### T04.16

- P01：当前源码独立脚本用一次性 RSA 密钥签名，Host API v2、发布者、入口、载荷摘要和 DEX 入口检查通过。临时密钥和包已清理。
- A01：W10 [第七轮设备记录](W10-集成与交付-feedback.md)的签名包经宿主加载，T04WebHostIntegrationTest 1/1。无配置时 web_fetch 可用，搜索和提取缺少前置条件。设备探针使用签名实包与合成模型。
- A11：JVM 无 Key 直接读取公开 HTTPS 页面，正文和来源通过。工具输出包含来源与文本行定位。受控测试覆盖登录、访问限制、动态空壳、无正文、正文不足、类型不支持、超时及私网重定向，读取请求不携带平台凭据。真实公开网页读取由 JVM 验证，设备探针未访问公开网页。
- 综合以上构建、JVM 与设备证据，本项通过。

### T04.17

- 缺 Key、配置与清除后状态、逐项撤销搜索和提取授权、旧安装句柄失效，见 W10 第七轮宿主 1/1。W10 插件升级设备记录中，0.3.0-t04.2 未配置时 web_fetch 可用，web_search 与 web_extract 明示前置条件未满足。
- 真实 Tavily 搜索与提取各一次成功，来源与数量见上方真实服务记录。测试使用正式 TavilyService 和禁代理、禁重定向的官方 HTTPS 单次请求传输。
- 受控响应覆盖无效 Key、配额、限频、空结果和部分成功；工具级测试覆盖搜索与提取超时、私网重定向和服务重定向拒绝。搜索凭据特征测试断言请求为零。
- 宿主合成模型请求逐步断言配置 Key 未进入消息，通知内容不含 Key。插件配置只回传是否配置，服务适配仅在认证头使用 Key，响应字段清除 Key；源码无凭据日志输出。综合上述证据，本项通过。

## `web-search` 改名后的离线构建与签包（2026-12-19）

- 核对改名后的独立模块 `plugins/web-search`、Gradle 构建配置和 `package-plugin.ps1`。离线定向执行：

  ```powershell
  .\gradlew.bat :plugins:web-search:testDebugUnitTest --tests '*WebPluginTest' --tests '*WebToolFailureTest' :app:testDebugUnitTest --tests '*PlatformUiLogicTest' :app:compileDebugAndroidTestKotlin --offline --console=plain
  ```

  构建成功。结果 XML 显示 `WebToolFailureTest` 4 项通过、`PlatformUiLogicTest` 14 项通过，Android 测试 Kotlin 编译成功；源码中没有与 `*WebPluginTest` 匹配的测试类。
- 随后按实际测试类名补跑：

  ```powershell
  .\gradlew.bat :plugins:web-search:testDebugUnitTest --tests '*NetworkSecurityPolicyTest' --tests '*WebReaderTest' --tests '*TavilyServiceTest' --offline --console=plain
  ```

  11 项中 10 项通过、1 项跳过、无失败。跳过项为 `WebReaderTest.publicWebsiteWhenExplicitlyEnabled`，JUnit 假设条件为 false；未发起网络请求。`TavilyLiveTest` 未纳入筛选。两轮合计插件测试 15 项，14 项通过、1 项跳过；App 定向测试 14 项通过。环境为 JDK 17、Gradle 9.9.1、Android Build Tools 37.0.0。Gradle 输出非阻断的 Gradle 10 弃用提示。
- 使用 PowerShell 7、离线调用独立打包脚本，为 `web-search@0.1.0-alpha.1` 生成本地签名包：

  ```powershell
  ./plugins/web-search/package-plugin.ps1 -Version 0.1.0-alpha.1 -SigningPrivateKeyPath <本机授权的发布者私钥路径> -Offline
  ```

  私钥仅由签名脚本读取，未人工打开或输出。脚本完成 Gradle `:plugins:web-search:packagePluginDex`，并对生成签名执行 RSA PKCS#1 v1.5 / SHA-256 自验。生成物大小 1,864,078 bytes，SHA-256 `c11e6d9113fc603dc3e3b2528748f4232b49c637f510f4bb259b75bebe5ed99b`。独立检查确认 manifest 的 Plugin ID 为 `web-search`、发布者 `elymbot`、Host API `elymbot-plugin-api-v2`、ABI `arm64-v8a`、入口 `com.elymbot.android.plugins.web.WebPluginEntrypoint`；归档含 `manifest.json`、`signature.bin` 和 `payload/plugin.jar`。签名长度 384 bytes。载荷为 1,863,114 bytes，SHA-256 `621df561846a57b40e26754c37c53ef234cf75e8ba5cac212a445aaaddab193d`；载荷 JAR 含 `classes.dex`，DEX magic 校验通过。

## 2026-12-20 T04.55 · V2 用量配置

- 新增可选 PluginUsageProvider 与 WebPluginHandle 实现。仅 GET /usage，解析白名单额度，套餐与 Key 分列，按量独立；缺关键字段或有限额度缺用量返回无效响应。无 Key 网页读取保持独立。
- 总控运行 :plugins:web-search:testDebugUnitTest，XML 共 19 项，17 通过、0 失败、2 项显式联网测试未启用。TavilyUsageTest 3/3 通过，覆盖请求方法与地址、额度计算、缺字段、错误及取消。未调用真实 Tavily，未使用真实 Key。

### 2026-12-20 审核修复

套餐剩余额度未知时不再用 Key 额度推算基础搜索次数。套餐已知且 Key 明确无独立上限时仅用套餐；按量账单单列。TavilyUsageTest 新增未知套餐、无 Key 上限和按量隔离合成用例，待总控复跑。

### 2026-12-20 用量复验

总控对照 [Tavily 用量接口](https://docs.tavily.com/documentation/api-reference/endpoint/usage)和[积分计费](https://docs.tavily.com/documentation/api-credits)核对探测与次数显示。探测只请求用量。每次基础搜索按 1 积分估算，套餐和 Key 同时有限额时取较小的剩余值，按量付费额度单列。

GPT-6.1 Terra High 复查未知套餐处理后，执行 `./gradlew :plugins:web-search:testDebugUnitTest --offline`。20 项中 18 项通过，2 项真实联网用例未启用，`TavilyUsageTest` 4 项全部通过。未读取真实 Key，未实调用量接口。独立脚本以临时签名生成 `web-search@0.1.0-dev.t04.3`，入口、制品与设备验证集中记在 [W10](W10-集成与交付-feedback.md)。页面和定时任务合并验收前不勾选 T04.55。

### 2026-12-20 探测和额度同时报网络失败

Alpha.2 在 realme Android 17 上两项操作均报网络连接失败。它们均调用 Tavily 的 `GET /usage`。获授权后，设备系统工具无凭据请求一次，连接落到非公网 IPv4 并收到 401。无法据此断定应用使用相同网络路径或判断凭据有效性。

原传输会在解析到非公网地址时直接拒绝。现在仅对固定的 HTTPS 服务主机、默认端口及三种 API 路径和方法使用系统 DNS 与默认 TLS 校验，禁止自动重定向及 Cookie。任意网页及云端提取目标仍按原策略检查公网地址。独立静态审核通过。`:plugins:web-search:testDebugUnitTest --offline` 22 项通过，2 项真实服务测试未启用。未使用真实 Key，未在受影响设备验证修复后的插件。

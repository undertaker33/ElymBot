# W03 Alpha.3 文件授权

## 改动

- 每次解析工作区时核对主会话唯一身份、运行中的 Turn 和宿主记录的原始发起者。App 本地输入和绑定本人 QQ 私聊可访问现有私有工作区。QQ 还核对 Turn 路由、运行中的入站记录、当前绑定及活跃安装账号。
- 其他来源和定时任务只取得当前会话已有的工具结果根。当前 App 只有图片附件入口，文本附件根保持为空。解析器不创建目录。
- Core 提供原始发起者与给定路由、消息 ID 的匹配结果，保留既有构造与复制语义，不额外公开发起者身份。
- 增补根授权失效、符号链接、结构化诊断和有界正则搜索测试。正式 SessionService 仪器用例使用真实主会话授权解析器。

## 验证

- 运行 `gradlew.bat :core:test --tests com.elymbot.core.tool.ReadOnlyTextFileToolsTest :app:testDebugUnitTest --tests com.elymbot.android.data.AppReadOnlyTextFileRootResolverTest :app:compileDebugAndroidTestKotlin`。设置本机 Android SDK 环境变量后构建成功，Core 19/19、App JVM 5/5，均无跳过。符号链接用例在本机实际创建链接并通过，Linux 设备环境尚未验证。
- 补充 Room 仪器用例，覆盖原始 App 输入、定时来源伪装、本人 QQ、换号、撤销绑定、安装替换、非主会话和结束的 Turn。用测试专用反射调用 Core 的宿主标记入口，活跃 QQ 账号端口由测试提供。
- 总控运行 `gradlew.bat --offline :app:testDebugUnitTest --tests '*AppReadOnlyTextFileRootResolverTest' :app:assembleDebug :app:assembleDebugAndroidTest` 成功。
- AOSP API 35 隔离用户运行 `FileToolSessionServiceIntegrationTest`，AndroidJUnitRunner 返回 `OK (3 tests)`。包含正式 App 主会话、正式 retry 后工作区读取与结果回读，以及 Room 绑定和撤权校验。QQ 使用合成的入站记录与授权端口，没有经过真实 QQ 插件。

## 重试修正

- 正式 App 主会话重试重建普通发起者标记，保留工作区读取。依据唯一主会话、原始 HISTORY 用户消息及对应 Room 记录核对本地输入，并排除定时任务和平台 Turn 路由。消息投影完成后 Room 记录可能为位置锚点，按原历史消息保留的作者和定时任务标识核对。重试不授予定时任务管理权限。
- 新增 `appMainRetryRetainsWorkspaceAccess`，通过首次模型网络失败和正式重试验证工作区读取与结果回读。上述 API 35 仪器测试已通过。

## Checklist 第 17 项证据边界

- App 主会话通过实际 SessionService、ReAct、Registry 和根解析器读取合成工作区文件。绑定本人 QQ 的准入、换号、撤权和安装替换通过真实 Room 数据与合成授权端口验证。真实 QQ 插件入站、实时句柄及白名单变更后的完整读取链路尚未设备验证。
- 普通会话的根隔离、跨会话拒绝和工具结果读取已有 JVM 与合成目录证据。当前没有文本附件入口，`sessionTextRoot` 保持为空，尚无真实文本附件的导入与读取证据。
- Core JVM 覆盖绝对路径、上级路径、凭据与诊断目录、符号链接、分页、大小限制和取消。嵌套正则使用有界搜索测试验证返回；尚未单独验证搜索达到时间预算时的截断分支。符号链接用例在本机通过，Linux 环境尚未验证。
- 缓存配额、挂起和回退引用保护属于第 18 项，见对应缓存反馈；本轮文件授权测试不覆盖这些条件。

# W03 · 身份与托管规则 Feedback

## 实际结果

- T04.07：在宿主定义账号类型、人格选择、类型切换预览和实时身份核验。主人绑定必须匹配当前安装和登录账号，管理员独立判定。QQ 设置投影同时核对插件与渠道。
- T04.08：实现通用准入判定及 QQ 设置转换。按用户、私聊、群、群成员、社区名单授权，真实提及与文本分开处理。社区续问要求宿主确认的父回复、接收者、内容和讨论串匹配。补拉仅作获准背景。
- T04.09：实现可注入时钟的四种托管策略。按安装、账号和会话保存首条时间与暂停截止，人工接管返回取消意图，恢复后不补答。共享与 Bot 账号的人工消息分别处理。
- 交接接口位于 [PlatformAdmissionPolicy](../../../../app/src/main/kotlin/com/elymbot/android/session/PlatformAdmissionPolicy.kt) 和 [PlatformHostingPolicy](../../../../app/src/main/kotlin/com/elymbot/android/session/PlatformHostingPolicy.kt)。W04 持久化状态、接入实际入口及发送前复查，W05 使用实时身份和来源限制权限。

## 验证

| Checklist 项 | 方法 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.07 | 定向 JVM | Android Debug，离线 Wrapper | 设置投影 3 项、定时路由 3 项通过。准入覆盖身份换号与重装、主人和管理员隔离 | [准入测试](../../../../app/src/test/kotlin/com/elymbot/android/session/PlatformAdmissionPolicyTest.kt) · [设置投影测试](../../../../app/src/test/kotlin/com/elymbot/android/session/QqPlatformSettingsProjectionTest.kt) |
| T04.08 | 定向 JVM | 同上 | 真实提及、群名单、补拉和社区父回复反例通过；历史恢复 2 项通过 | [准入测试](../../../../app/src/test/kotlin/com/elymbot/android/session/PlatformAdmissionPolicyTest.kt) · [历史恢复测试](../../../../app/src/test/kotlin/com/elymbot/android/session/QqHistoryRecoveryPolicyTest.kt) |
| T04.09 | 定向 JVM | 同上 | 4 项通过，覆盖首条计时、并行会话、重启、接管、跨午夜与类型预览 | [托管测试](../../../../app/src/test/kotlin/com/elymbot/android/session/PlatformHostingPolicyTest.kt) |

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests '*PlatformAdmissionPolicyTest' --tests '*PlatformHostingPolicyTest' --tests '*QqPlatformSettingsProjectionTest' --tests '*QqHistoryRecoveryPolicyTest' --tests '*ScheduledTaskRoutePolicyTest' --offline --console=plain
```

## 限制与待验

- 上述为 JVM 合成输入验证，共 16 项，无失败或跳过。平台事件身份、已确认父回复证据、状态持久化和人工取消须由宿主接线复验。
- 实际平台能否识别原客户端人工发言依其能力声明。未识别的自身回传不触发 Agent，保留 App 手动接管。
- 真实账号、平台投递、设备和用户验收尚未执行。公开回复仍须通过独立上下文与工具授权核验。

## 集成复验

- 补充独立 @ 与第三人隔离、人工接管和独立任务授权、公开上下文确认与身份收紧测试。公开模式默认受限，按当前安装、账号和主人复查，切换账号类型的预览收紧公开模式。
- 执行 `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleDebugAndroidTest --offline --continue --console=plain`。App 编译因 `ToolPermissionsPage.kt` 仍引用旧权限来源枚举失败，后续测试和制品未完成。修复页面后需重跑上述任务。

## 宿主合成验收补充

- 按 W10 第三至七轮记录，补充 [T04PlatformHostTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/T04PlatformHostTest.kt) 的同账号双讨论串同号、回执晚到与重复、私聊等待期间第三人及公开消息隔离、群补拉不参与私人问答、两个显式目标失败后重试原目标。现有用例已覆盖的人工接管、公开模式收紧及未知投递继续复用。
- `:app:compileDebugAndroidTestKotlin --offline --console=plain` 通过。新增用例已编译，设备运行待专职验收。合成平台与模型不提供真实服务证据。

## 私聊与群聊限频

- 在 [准入规则](../../../../app/src/main/kotlin/com/elymbot/android/session/PlatformAdmissionPolicy.kt) 增加独立私聊、群聊限频设置及 QQ 映射，保留命令别名和管理员限制字段。
- [限频状态机](../../../../app/src/main/kotlin/com/elymbot/android/session/PlatformRateLimitPolicy.kt) 实现滑动窗口、丢弃、有限 FIFO 暂存、过期清理和下次唤醒时间。宿主按安装、账号、场景、会话和成员持久化状态，回放前复查授权。
- [定向单测](../../../../app/src/test/kotlin/com/elymbot/android/session/PlatformRateLimitPolicyTest.kt) 覆盖独立来源、窗口释放、队列上限、过期、规则移除及 QQ 配置映射。本轮由宿主统一编译和运行。
- 2026-12-17 页面适配后重跑同组命令，App 主编译与 Debug APK 构建成功。核对 JVM 报告，准入 4、托管 6、QQ 设置 3、历史恢复 2、定时路由 3，共 18 项通过。全套 App 测试仍有一项权限存储断言失败，仪器包编译待修复。独立审查确认 T04.07 的身份与切换判定，08 的事件去重和 09 的持久恢复、待发取消留宿主联验。

### T04.37 Telegram 准入

- 增加私聊范围、独立群成员和话题白名单、分群触发规则及只读频道。回复触发核对同账号、同会话及话题的已确认投递回执。规则持久化并覆盖独立策略测试。

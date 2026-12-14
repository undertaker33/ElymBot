# W05 A3 · 诊断正式入口组合验收补齐

## 改动

- 新增 `FormalDiagnosticRouteIntegrationTest`，从真实 `MainActivity` 的「设置 → 常见问题 → 问题诊断」入口进入，使用 `ElymBotApplication` 已装配的生产 `AndroidDiagnosticService`、导出服务和 OpenAI-compatible Gateway。
- 无模型阶段核对本地预检保持模型按钮禁用、MockWebServer 请求数为零，并通过生产导出服务显式执行复制 Markdown、预填 Issue、分享 ZIP 和保存 ZIP 四项操作。
- 分享与 Issue Intent 由 `Instrumentation.ActivityMonitor` 截获，阻止打开外部 App。模型设置使用仅限本机 MockWebServer 的无效合成凭据标记；最终 POST 断言只含生产诊断 system prompt 与本次快照加显式现象、无 tools，标记只在 Bearer 认证头且不进入请求 body。
- 每个导出 ZIP 均逐项比较实际条目名、解压大小、页面清单行大小和页面归档总大小；对 ZIP、Issue、剪贴板报告与模型请求检查合成标记未泄漏。模型调用前后比较 `session-history` 文件名及 SHA-256，要求无会话历史写入。
- 新增 AndroidTest-only `libs.okhttp.mockwebserver3` 依赖。测试结束恢复原文本模型选择、删除临时模型配置、FileProvider 目标文件、本轮诊断 ZIP 与分享标记，并恢复测试前剪贴板内容。

## 验证与产物

- 总控运行 `:app:assembleDebugAndroidTest --offline --no-daemon --console=plain` 成功。Stable Debug App 身份：`0.2.0-debug`，`versionCode=2`。
- Android 16 / API 36 全新临时用户中运行 `com.elymbot.android.diagnostics.FormalDiagnosticRouteIntegrationTest` 类，两轮均 `OK (1 test)`，raw `STATUS_CODE 0`。第二轮包含加强后的 model messages 快照、合成凭据标记和导出 ZIP 脱敏断言。
- 最新被测产物：
  - `app-debug.apk`：22,343,011 B，SHA-256 `B2C6BCA483F6909E6F708D63E53968FCCC1339FE2390394E90ED390EE19CEB82`
  - `app-debug-androidTest.apk`：4,428,231 B，SHA-256 `B3EC6203BB63B7C24841011E912537A9CA2D510E961F40EBB61823A51F9F46F5`
- 两轮仪器测试后已恢复原用户、卸载测试包并删除 QA 临时用户。独立复审通过。

总控复验命令：

```powershell
.\gradlew.bat :app:assembleDebugAndroidTest --offline --no-daemon --console=plain
adb shell am instrument --user <QA_USER_ID> -w -r -e class com.elymbot.android.diagnostics.FormalDiagnosticRouteIntegrationTest com.elymbot.android.debug.test/androidx.test.runner.AndroidJUnitRunner
```

## 验收边界

- 模型 HTTP 请求由同设备本机 MockWebServer 接收，不调用外部模型服务；未使用真实凭据。Issue 与分享 Intent 在启动外部 Activity 前被测试监视器截获，不会发布或传输内容。
- 保存操作经过真实 `CreateDocument` launcher 回调及生产 `saveZipTo` 实现。为避免全新用户缺少外部存储卷挂载路径，ActivityMonitor 返回 diagnostics FileProvider 授权目录中的唯一临时 URI；本轮验证了生产 ZIP 写入、复读、清理及 UI 清单与归档字节一致，**未单独覆盖 DocumentsUI 实际选址或其他 SAF DocumentsProvider 的用户授权流程**。
- 原始 A2-21 设备记录中的实际 SAF 选择与保存证据见 [W07 集成与验收 Feedback](W07-集成与验收-feedback.md)：Android 16 / API 36 实际保存 ZIP 为 799 B，含 `diagnostics.md` 882 B 与 `runtime.log` 0 B，CRC 正常，保存文件核对后已删除。该证据独立于本轮 FileProvider 目标测试；记录复用不等同本轮再次操作 DocumentsUI。
- 经独立复审通过并获总控授权，仅勾选原始第 27 项 T03.13 的 A09 第一行；第二行保持未勾选。`Context-Index.md` 总范围更新为 10/36。其他 Checklist 条目未改。

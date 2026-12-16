# W07 · Stable 智能诊断与工具权限

## 2026-12-16 · 用户确认增补与验证

- 智能诊断按本次脱敏快照和用户主动提供的现象给出有证据的具体操作，证据不足时说明边界。模型仅由用户点击触发，未调用或调用失败不得显示模型诊断成功。
- 工具权限采用独立单层页面按来源设置，明确本会话工具结果、主会话工作区及各来源授权上限，保留已有配置。

### 验证结果

- JVM：`DiagnosticPipelineTest` 最终复验 38/38 通过。权限存储 4/4、来源 2/2 通过，复用首轮结果。
- 首轮构建：Debug App APK 与 AndroidTest APK 均构建成功。该轮 App APK SHA-256 为 `F6BC8B18E553E537B247D88EA88FC0BAA4FACA12EE658993A36EC50C87181A41`，AndroidTest APK SHA-256 为 `E91EC31E2172444F05AC85EBA3906E142F7108A275D784B84448A1C0596DF55D`。
- 设备：魅族 Android 16 / API 36，独立临时用户中安装的制品哈希与上述一致。`ToolPermissionsPageTest` 3/3 通过，覆盖 300dp、1.6 字体缩放下的点选与失败重试。
- `FormalDiagnosticRouteIntegrationTest` 1/1 通过，覆盖正式入口和本地模拟网关。两次显式点击产生两次请求，验证正常回复及用户原句触发本地结论的路径。
- 最终配色将返回箭头和未选单选圆环设为强调色。离线构建成功，最新版 App APK SHA-256 为 `4DBA3ACB6C81943E59AC489879A9CAB669CAD3A02461330781EF444DC6814C80`，AndroidTest APK SHA-256 为 `E91EC31E2172444F05AC85EBA3906E142F7108A275D784B84448A1C0596DF55D`。魅族真机仅在 App 深色模式查看 ReadFile，返回箭头和圆环清晰。此次未重跑仪器测试，临时用户及调试包已清理，未操作 realme。
- Hydrogen 最终独立审核通过。未测试真实外部模型，未读取用户现场。

# W04 · Stable 登录恢复

## 修复

- 对应 T03.10、A10 和原始 Checklist 第 21 项。已登录设备停止平台后重新启动进入扫码等待。固定 NapCat 4.18.42 的启动逻辑需要明确的自动登录账号，现有启动流程只启动 guest，未保存经核验的账号选择。
- QQ 插件在登录状态与当前 OneBot 账号核验通过后，将账号选择保存在插件私有目录。正常停止保留，显式退出清除；新账号仅在核验通过后替换。旧版没有已确认选择时保留扫码入口。
- 启动后使用现有本地 WebUI 认证调用 `GetQuickLoginList` 和 `SetQuickLogin`。仅尝试已保存且仍在可快登名单中的账号，每次启动最多尝试一次。失败、无资格或响应异常时继续现有扫码流程。手动启动可复用保存的登录态，主动刷新二维码优先。稳定连接期间不增加登录轮询。
- 未修改启动脚本、运行资产、宿主接口或发布配置。插件不把账号选择写入模型、事件或日志，快登请求通过本机认证接口传递。Guest 标准输出由宿主丢弃。

## 固定版本依据

- 核对 `NapCat.Shell-v4.18.42.zip` SHA-256 为 `02e5ff0f79916c1e04c81c1b4590056406fb4293f1f1300c955e71fd08b2829d`。包内快速登录列表来自 `LocalLoginInfoList` 中 `isQuickLogin` 的账号字符串，`SetQuickLogin` 接受 `uin`，结果仍需登录状态与 OneBot 身份核验。
- `root_launcher.sh` 每次重建受控 WebUI 配置。修复使用插件私有选择，不保留外部 WebUI 网络配置，也不把账号加入进程参数。

## 验证

- Windows JVM 合成测试通过 23/23。命令为 `./gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqNapCatLoginApiTest' --tests '*QqAutoLoginSettingsTest' --tests '*QqPlatformRuntimeMonitorTest' --tests '*QqPlatformPluginHandleRetryTest'`。
- 使用固定版同形 HTTP 响应和本地 OneBot 测试连接验证账号核验、私有保存、停止与重启、自动关闭后的手动复用、自动开启后的恢复、退出清理及显式刷新优先。真实 QQ 登录、失效登录态和设备恢复仍待授权实测。

## 登录列表就绪竞态复验

- 固定包先请求二维码，再异步取得可快登列表。列表为空或暂不可用时，沿现有登录等待轮询最多检查三次。确认目标在列表后才提交；提交结果丢失也不再次提交。显式刷新、停止和退出会抑制尚未发出的请求。
- 补充合成覆盖空列表后出现目标、列表持续为空、提交响应丢失，以及查询期间主动停止。均不增加已连接状态的登录轮询。
- 定向复验 `./gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqNapCatLoginApiTest' --tests '*QqPlatformRuntimeMonitorTest'`，8/8 通过。

## 账号变化补充验证

- 增加同一插件先认证 A、再切换 B 的合成用例。WebUI 与 OneBot 身份不一致时保留原选择，双核验通过后替换为 B；重启时即使 A 在快登列表前，也只提交 B。退出清除选择复用已有用例。
- `./gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqPlatformRuntimeMonitorTest.verifiedAccountChangeReplacesSavedSelectionAndRestartUsesOnlyTheNewAccount'` 通过，1/1。

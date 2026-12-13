# W07 A2-23 · Alpha.1 → Alpha.2 正式覆盖升级 Feedback

日期：2026-12-13

## 候选基线与制品身份

- 构建起始基线为 `b0e92d9` 加已审核的后台修复；生产差异指纹核对与提交 `8f6a6d6` 一致。
- 构建命令：`.\gradlew.bat :app:assembleRelease -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.3.0 -PelymbotAlphaSequence=2 -PelymbotAlphaVersionCode=7 --offline`。
- `aapt`、构建配置 `BuildConfig`、`apksigner` 和 `create-app-release-sidecar.ps1 -ValidateOnly` 身份核验均通过。候选 APK 为 `ElymBot-v0.3.0-alpha.2.apk`，包名 `com.elymbot.android.alpha`，版本 `0.3.0-alpha.2`，`versionCode=7`；大小 14,272,849 字节，SHA-256 `E56F1F379DD9FE366CB63DBF406B958EB067BB9ABF1F8883B0D5061FB1AB96AC`。
- APK 使用与 Alpha.1 一致的正式签名，证书 SHA-256 `FD4EF592C4DDB82BB26411F977180F689313E8138F1795BA18064B301CF1928F`。APK 内目录根 DER SHA-256 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2` 与仓库信任根一致。
- 使用 PowerShell 7.6.9 执行 `pwsh -NoLogo -NoProfile -File scripts/create-app-release-sidecar.ps1 -AppApkPath app/build/outputs/apk/release/app-release.apk -ApkAssetName ElymBot-v0.3.0-alpha.2.apk -Variant release -ExpectedChannel alpha` 生成 sidecar；其 SHA-256 为 `CFFC71AE5EB5E5950487DC5439D662A3E653C192CF47CD0EEF294D7895C2D1D3`。APK 已复制到版本目录 `release-assets/`，根目录 `elymbot-release.json` 与 `SHA256SUMS.txt` 均完成核对；目标文件创建前已确认不存在，归档未覆盖文件。双源当前仍为 Alpha.1（versionCode 6），QQ 与定时任务插件仍为 `0.2.0-alpha.1`；本次只归档 App APK。

## A2-23 · 首轮隔离设备覆盖升级观察

- 环境：Flyme，Android 16 / API 36，T03 隔离用户。首轮升级前在该用户安装 Alpha.1 正式版并启用 `qq-0.2.0-alpha.1` 与 `scheduled-tasks-0.2.0-alpha.1` 插件；未登录 QQ、未扫码。
- 覆盖前准备合成人格、未配置模型时留下的失败聊天消息及重试状态、一条未来的单次任务，并关闭后台唤醒锁。随后使用 `adb install -r` 安装 Alpha.2 正式签名候选。
- 「关于」页显示 `0.3.0-alpha.2` / `versionCode=7`，与构建配置和 APK 身份一致。
- 首轮覆盖后观察到聊天内容和重试状态、设置、两个插件的安装启用状态均保留；未来任务的名称、提示、日期、时区和启用状态均保留。安装使用同包名、同正式证书的 `versionCode=6 → 7` 候选，未观察到旧 v10 清理历史行为。

## A2-17 · 后台停止与恢复观察

- 同一 Android 16 / API 36 隔离用户中，从正式平台入口分两轮启动到等待扫码状态，再一键停止。两轮停止后前台服务和平台容器均退出，App 宿主保留。
- 第一轮切至 Home 并锁屏约 10 秒后返回，观察到宿主恢复。第二轮停止后等待超过 60 秒，前台服务和容器没有自行重启。
- 未登录 QQ、未扫码或验证真实消息收发；结果覆盖等待登录时的平台停止、后台锁屏后返回和停止后的不自启边界。

## 设备清理与结论

- 测试结束切回原用户；仅在 T03 隔离用户卸载临时测试 APK、Debug APK 和 Alpha APK。核对原用户与隔离用户均不含这三个 App 包，保留 T03 隔离用户。
- 本轮保留为 A2-23 首次覆盖安装证据，记录字段在该轮可见且保留；当前不据此关闭 A2-23。
- 后续审阅发现较早失败轮可能卡住压缩，相关验证与修复已安排。修复后的候选需要再次核对覆盖升级和数据保留；此前首轮设备结果继续保留作对照。A2-17 后台停止修复的设备观察通过。
- 这是总控执行的内部候选复验，不表示 Alpha.2 已发布或用户验收完成。实际 QQ 登录与消息流程仍未覆盖。

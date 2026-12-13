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

## A2-23 · 最终修复候选覆盖升级复验

### 候选归档身份

- 候选源码基线：`1c03818`。正式签名参数与首轮候选相同，证书 DER 渠道核验通过。
- 归档 APK：`updates/alpha/v0.3.0-alpha.2/release-assets/ElymBot-v0.3.0-alpha.2.apk`；14,277,101 字节，SHA-256 `90339B1DC72D300F53601FC7BC8DC6C9E94579E80FD95FCCA063C5B307CF1647`。
- APK 实算 SHA、`SHA256SUMS.txt` 与 `elymbot-release.json` 的 APK SHA 一致；sidecar 版本身份为 `com.elymbot.android.alpha`、`0.3.0-alpha.2`、`versionCode=7`。归档 `CHANGELOG.md` 标题和版本与 sidecar 一致，更新说明也记录助手先行说明与待回答问题分开、AskUser 问题和选项同消息呈现及失败轮重试压缩行为。

### Android 15 / API 35 MuMu 隔离用户复验

- 升级前安装 Alpha.1 正式版 `versionCode=6`，APK SHA-256 `8ECC1376DEAFFDB7F82381193B552F747DA725CC2E8F2B8E9F733C309D242C94`。通过正式入口建立并激活合成人格，在未配置模型时连续发送三条输入，形成三条原文及末尾单个失败块和重试入口；安装并启用市场定时任务插件 `0.2.0-alpha.1`，建立未来单次任务，并关闭后台唤醒锁。
- 停止 App 后，以 `adb install -r --user <isolated-user>` 将同签名 Alpha.2 候选覆盖安装到同一隔离用户。包信息核对显示 `versionCode=7`；「关于」页显示 `v0.3.0` 与 `0.3.0-alpha.2 (7)`。
- 覆盖后合成人格仍激活，三条原文顺序、单个尾部失败块和重试入口保留；后台唤醒锁仍关闭；定时任务插件版本与启用状态保留。任务名称、提示、启用状态、`2028-12-15 10:47 Asia/Shanghai` 的单次计划和下次运行时间均保留，复验期间未触发。
- 结束后切回原用户并删除临时用户；核对仅原用户保留，设备上无 Alpha 包。该轮未登录 QQ。

### 结论与范围

- 归档身份、更新说明和正式安装包已对应最终签名候选；Android 15 / API 35 隔离用户覆盖升级与要求的数据保留项通过。首轮 Flyme Android 16 结果仍保留在上方，作为独立历史记录。
- A2-23 正式覆盖升级通过，可在 Checklist 勾选。该结果为总控执行的内部候选验证，不代表 Alpha.2 已发布或用户验收完成；真实 QQ 登录和消息收发不在本轮范围。

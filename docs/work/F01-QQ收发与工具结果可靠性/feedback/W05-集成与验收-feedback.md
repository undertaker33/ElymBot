# W05 集成与验收 Feedback

## 2026-12-04 · F01 集成验证

F01 基于 T02 的 `a3fe45d` 实施。验证构建输入为 F01 `d9c7eb9`。测试运行在 Windows Gradle Wrapper 和魅族 20 Pro、Android 16、ARM64 真机上，临时 APK 使用独立 Android 用户。

- Core `:core:test` 109/109，QQ `:plugins:qq:testDebugUnitTest` 97/97，App `:app:testDebugUnitTest` 48/48，均使用 `--offline --console=plain`。App Alpha Debug `0.2.0-alpha.3-f01-validation-debug (4)` 和 AndroidTest APK 构建通过。
- 真机定向仪器测试 8/8，覆盖完整长回复落盘、检查点回退回执与去重、帮助文本状态、正式 AgentRequest 装配、删会话与删除空人格草稿后的工具缓存清理，以及媒体体积与授权变化时的清理。方法见 [W04 Feedback](W04-App存储与宿主接入-feedback.md)。
- `:app:dependencies --configuration debugRuntimeClasspath` 只包含 `:core` 工程依赖。Core 无 Android 或可选插件实现导入，App 无 QQ 实现引用。基础 APK 无 QQ/定时任务 DEX 定义、Ubuntu rootfs、LinuxQQ、NapCat 或插件 JAR。用 `dexdump -f` 检查了 14 个 DEX。拒绝提示和 QQ 指令帮助在默认与英文资源中对应键均各出现一次。
- 独立回环测试构建 `0.2.0-alpha.3-f01-loopback-debug (4)` 使用单独的测试签名根和本机目录。通过实际插件市场安装签名的 `qq@0.1.0-f01-probe`，冷启动前显示「已启用」。从主会话调用 `/help`，未安装和停用时均只出现 5 条基础命令，启用后可见 `/op`、`/deop`、`/wl`、`/dwl`。重新启用后，QQ 配置页显示「仅管理员可用插件命令」已打开。
- 测试目录索引和 QQ 安装包 manifest 使用各自的测试公钥验签成功，包体 65,775,826 字节，SHA-256 为 `948ebfb88ef1d46e51f3326738a936a4358ad5a840e7ebdbe525fa55cef3e784`。测试用户无既有 QQ 运行数据，设备未配置系统 HTTP 代理。由 QQ 配置页点「启动 QQ」，先后看到约 61%、79%，运行标记到 `start-napcat`，约 4 分半进入「等待扫码登录」。制品以本地签名索引安装，QQ 运行附件仍使用插件内固定源。
- 本轮停在扫码页，未进行账号登录、发 QQ 消息或真实模型请求。已退出并确认临时 Android 用户清除，移除测试回环映射。原用户正式 Alpha.2 与原应用数据保留。

## 真实账号与模型验收步骤

1. 在隔离用户启动测试 QQ 并扫码，用测试模型连接配置原复现使用的视觉模型。凭据仅通过手机上的配置入口录入。
2. 绑定关联账号的私聊到 App 主会话，用关联账号发普通文本，核对 QQ 回复和 App 主会话同步。允许一个测试群，发无 @ 普通文本和仅 @ 机器人的消息，核对默认触发。将验收发送者加入管理员后，从 QQ 调用 `/help`，核对四条指令。
3. 从 QQ 发纯图和图文各一条，用原先报错的多字图分别复现，核对附件同步、看图回复和模型是否仍报格式异常。要求模型输出一条超 4,000 字的答复，核对 App 完整保留、QQ 按顺序收到多段。
4. QQ 回复送达后，在主会话执行 `/reset` 和一次指向较早检查点的 `/checkpoint <编号>`，核对回退后无已送达残留。

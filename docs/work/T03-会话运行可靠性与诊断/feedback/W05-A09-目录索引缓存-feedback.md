# W05 A09 · 目录索引缓存 Feedback

## 改动

- `OfficialPluginDistributionRepository` 注册 `plugin-directory-index` owner，只管理旧版 `filesDir/plugin-distribution/verified-directory.bin`。现代共享 `verified-release-index-v1.bin` 不在 owner 的清理范围内。
- 旧目录副本只有在 provider 确认无索引刷新、现代缓存文件为普通非符号链接文件、签名由同一信任根验证，且当前发行渠道和仓库配置能解析出非空插件目录时才计为可回收。
- 旧缓存是唯一可验证回退、现代缓存缺失或无所选渠道目录、信任根不一致、或刷新进行中时，旧文件计为受保护。旧缓存路径无法安全核验时 inspect 返回失败/未知，不报告零值。
- inspect 不创建缓存目录；现代索引只以 no-follow 方式打开并校验签名，旧文件只读取 no-follow 属性，拒绝符号链接。目录文件与 provider 使用既有进程内互斥锁串行化；清理后将仓库内存快照更新为现代签名目录。清理不触碰现代共享索引、下载、交接包或已安装插件文件。
- Application 通过既有 `registerAdditionalCacheOwners` 注册该 owner，继续复用同一缓存 coordinator 和诊断服务注册锁。

## 定向验证

- 新增 AndroidTest selector：`com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionRepositoryTest#legacyDirectoryCacheIsCleanedOnlyWhenMatchingVerifiedIndexCanReplaceIt`。
- 用例覆盖无目录时 inspect 不建目录、旧缓存作为唯一回退时受保护、现代索引刷新中受保护、信任根或发行渠道不匹配时受保护、匹配的持久化签名目录可替代后回收旧副本，以及清理后离线仓库仍可从现代缓存解析插件。
- 首次 `:app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` 在 App Kotlin 编译时报 `existingDirectoryCacheFile()` 缺少显式返回；补齐返回语句后按原任务重跑。
- 最终命令：`.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`，本地 Android SDK 环境；`BUILD SUCCESSFUL`，77 actionable tasks（19 executed，58 up-to-date）。
- App APK `app-debug.apk`：19,453,453 bytes，SHA-256 `95BCA13E409F4B256F62356668DC498BB7A008AC8472F3BDD0AAEA3506F2083F`。
- AndroidTest APK `app-debug-androidTest.apk`：2,483,755 bytes，SHA-256 `2026C03CF6783F3A18BBBBE53516AB9F11A1F6529C3DCC8F5EB831AAC41A43CE`。
- 两个 APK 的首次证据仅为 App/AndroidTest 编译和打包成功；真机复验结果见下节。

## Android 16 API 36 复验

- 使用上述 App APK（19,453,453 bytes，SHA-256 `95BCA13E409F4B256F62356668DC498BB7A008AC8472F3BDD0AAEA3506F2083F`）与 AndroidTest APK（2,483,755 bytes，SHA-256 `2026C03CF6783F3A18BBBBE53516AB9F11A1F6529C3DCC8F5EB831AAC41A43CE`）运行唯一 selector `com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionRepositoryTest#legacyDirectoryCacheIsCleanedOnlyWhenMatchingVerifiedIndexCanReplaceIt`，返回 `OK (1 test)`，耗时 1.637 秒。
- 复验后恢复原 Android 用户并确认 QA 临时用户已删除。
- 独立代码审查仍待完成：Hydrogen 在另一批次遇到个人额度 429，当前配额门槛尚未释放；本结果不代表代码审查通过。未勾选复合 Checklist 行。

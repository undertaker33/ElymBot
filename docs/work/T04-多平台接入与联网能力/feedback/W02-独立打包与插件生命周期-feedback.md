# W02 · 独立打包与插件生命周期 Feedback

## 实际结果

- T04.04 将 DEX 构建移至各插件的 `packagePluginDex`，通过 `gradle/plugin-dex.gradle.kts` 复用无插件分支的构建逻辑。移除根任务、全局选择参数和统一打包脚本。签名与归档由 `scripts/plugin-package-common.ps1` 处理。
- T04.05 定时任务和 QQ 分别使用模块内 `package-plugin.ps1`，固定入口、发布者、ABI 和构建任务。QQ 单独要求 rootfs 并核对固定摘要。
- T04.06 安装事实使用独立持久化 ID，停启和更新轮换运行身份。兼容更新前以当前发布者公钥及 Host API 重新核验旧包，核验通过后沿用安装 ID 和数据。重装及旧协议使用新安装 ID。活动身份可查询安装事实与工具声明，旧身份失效。宿主 API 升至 v2，旧协议在安装、恢复和加载入口拒绝。
- 调用方式见[发布与签名规则](../../../rules/发布与签名规则.md)。未修改发行索引或信任根。

## 验证

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.04 | 两模块独立脚本离线构建并检查任务输出 | Gradle 9.9.1、JDK 17、Build Tools 37.0.0 | 自动化构建通过。任务仅构建目标模块和 Core，宿主依赖从 DEX 排除 | `gradle/plugin-dex.gradle.kts`、两模块 `build.gradle.kts` |
| T04.05 | 分别执行模块脚本，独立 RSA 验签及解包核对 | PowerShell 7、一次性 RSA 2048 测试密钥 | 合成签名包通过。入口、v2、arm64-v8a、载荷长度与摘要匹配。定时包无 rootfs，QQ rootfs 摘要和启动脚本匹配。错误 rootfs 被拒绝且未生成新包。测试密钥及包已清理 | `plugins/scheduled-tasks/package-plugin.ps1`、`plugins/qq/package-plugin.ps1` |
| T04.06 | `PluginPackageStagerTest` 定向覆盖旧 API 拒绝、停启身份和重装数据隔离 | Android 仪器测试源码及签名 DEX 夹具 | 已更新测试与夹具。设备执行待总控安排 | `app/src/androidTest/kotlin/com/elymbot/android/runtime/pluginpackage/PluginPackageStagerTest.kt` |
| T04.04～06 | `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :plugins:qq:testDebugUnitTest :plugins:scheduled-tasks:testDebugUnitTest --offline --console=plain --continue` | Gradle 9.9.1、JDK 17 | App 242 项、定时插件 21 项通过，仪器测试编译通过。QQ 全量测试未完成，断言期望未连接可重试而实现返回不可重试，随后测试进程停在原生初始化测试，已终止本轮专属进程 | 测试结果 XML、`QqPlatformOutboundMediaTest`、`QqPlatformRuntimeMonitorTest` |

## 限制与待验

- 尚未进行设备安装、进程重启及真实平台登录验证。旧协议目录仍可解析，兼容性检查阻止安装和启用。未修改线上目录。
- QQ 与定时业务功能由后续工作包接管。当前签名为一次性测试签名，未执行发布。

## T04.06 复验

- 增补兼容更新失败回退、成功更新、冷恢复、卸载清理及旧 v1 签名包恢复和安装拒绝测试。损坏签名同时覆盖打包安装入口与原有暂存验签测试。
- `:app:compileDebugAndroidTestKotlin --offline --console=plain` 通过。仪器测试尚未在设备执行。
- Terra 复核后补充兼容更新保留安装 ID、失败回退和旧协议拒绝测试。组合构建中 Core 测试通过，App 编译因 W04 在途的 `ScopedHistorySummaryStore` 引用未完成而失败，本轮 APK 尚未生成。
- QQ 候选准备原先写入修订计数，现将写入移至显式激活。新增候选无写入与旧修订冲突测试，`:plugins:qq:testDebugUnitTest --tests '*QqAccountSettingsStoreTest' --offline --console=plain` 通过。公共架构文档已记录准备阶段约束。

### 2026-12-17 隔离设备复验

- 基于 `98ca236` 加本轮宿主和权限改动，执行 `./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleDebugAndroidTest --offline --continue --console=plain`，App JVM 254 项通过，两个 Debug 包生成成功。
- 魅族 20 Pro，Flyme，Android 16，独立临时用户。安装应用及仪器包后执行 `adb shell am instrument --user <临时用户> -w -e class com.elymbot.android.runtime.pluginpackage.PluginPackageStagerTest <测试包>/androidx.test.runner.AndroidJUnitRunner`。[签名插件测试](../../../../app/src/androidTest/kotlin/com/elymbot/android/runtime/pluginpackage/PluginPackageStagerTest.kt) 11/11 通过，含旧协议拒绝、升级与恢复、停用和卸载重装。测试后已切回原用户并删除临时用户，核对两个 Debug 包均无残留，原有版本记录不变。
- 测试使用签名 DEX 夹具。当前插件按准备阶段只读的约定实现。宿主加载时仍提供可写数据目录，不能撤销任意违规插件在准备阶段自行产生的写入。真实 QQ 新版重装和在线收发另在首平台验收。

### T04.37 Telegram 构建登记

- 登记 `:plugins:telegram`，插件独立维护出包入口，App 无插件实现依赖。
- DEX 任务优先使用 JDK 17 Gradle 进程，否则核对 `JAVA_HOME` 的 JDK 17 并仅用其运行 D8。Wrapper 的 `-Dorg.gradle.java.home` 无法覆盖已配置的 daemon JVM 版本，保留原配置。签名、资源及宿主协议检查保持原流程。

### T04.37 普通候选与隔离核验

- 按 Alpha 频道构建 `0.4.0-alpha.2.local.4-debug`，版本代码 10。基础 APK 构建成功，签名校验通过，目录根与仓库资源一致。`debugRuntimeClasspath` 未发现 Telegram 依赖，APK 的 DEX 未发现插件实现包，资源中未发现 Telegram 插件专用界面资源。
- Telegram 独立脚本生成同版本签名包。核对发布者签名、清单、Host API v2、ABI、入口及 DEX 摘要。未更新发布索引，未发布制品。普通发现页仅支持已验签目录中的发布项，当前未覆盖线上发现与下载。
- 隔离 QA 仪器通过真实插件管理器验签安装预置包并刷新正式插件页。QA 专属模型与入站过滤仅用于该隔离候选，未进入普通 APK。设备真实服务验证由本轮联验记录单独记录。

- .5 复验使用 Alpha Debug 版本 `0.4.0-alpha.2.local.5-debug`，代码 10。普通 APK 构建与签名校验通过，DEX 和资源中均未发现 Telegram 插件实现与专用界面资源。独立签名包清单、发布者验签与载荷核对通过。未更新发布索引。

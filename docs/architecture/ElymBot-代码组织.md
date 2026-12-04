# ElymBot 代码组织

Core 与各插件保持物理隔离；临时探针和设备日志不纳入仓库文档。当前 Gradle 骨架包含 `:app`、`:core`、`:plugins:qq` 和 `:plugins:scheduled-tasks`。其余目录随实际功能建立。

## 先按职责定位，再看职责内部的分层

```text
app/                       Android 启动、导航、基础界面和依赖装配
core/                      Agent 执行、上下文装配、文本和视觉模型
plugins/
  qq/                      QQ 安装登录、OneBot、收发和设置
  scheduled-tasks/         任务配置、调度和运行记录
docs/                      产品决定、设计与工程说明
```

人格、聊天、基础设置和插件管理入口按需在 `app/` 内部分包。Core 内部按 `agent/`、`context/`、`model/` 等职责组织。每个插件拥有自己的源码、资源和测试目录，例如 `plugins/qq/src/main/kotlin/` 和 `plugins/qq/src/test/kotlin/`。较复杂的插件可在内部按实际职责划分，例如 QQ 的 `login/`、`onebot/`、`runtime/` 和 `ui/`。目录与 Kotlin 包结构保持对应。 [Android 应用架构](https://developer.android.com/topic/architecture) · [Kotlin 源码组织](https://kotlinlang.org/docs/coding-conventions.html#source-code-organization)

例如修改 QQ 登录时，从 `plugins/qq/` 就能找到登录实现、设置和对应测试。Spring MVC 的 Controller、Service、Repository 分工适合帮助理解请求入口、业务处理和数据访问。ElymBot 的输入来自界面、消息通道和定时任务，代码导航以功能归属为主，内部再根据职责选择所需的层次。 [Android 模块化模式](https://developer.android.com/topic/modularization/patterns)

## 把插件边界落实到构建

- **源码边界。** 每个插件使用自己的 `plugins/<插件标识>/`。Core 不引用具体插件，插件之间不直接依赖彼此的实现。插件与宿主之间只通过实际接入需要的契约交互。
- **编译边界。** 建议每个插件拥有独立的 Gradle 构建边界和独立制品。应用装配 Core 和插件加载入口，基础 App 制品不打包可选插件实现。模块内部优先收窄可见性，只有真实跨模块使用的类型才成为契约。
- **拆分粒度。** `agent/`、`context/`、`model/` 可先作为 Core 内部的 Kotlin 包。需要强制依赖方向、独立构建或隔离平台依赖时，再升级成 Gradle 子模块。小功能也可先放在所属功能的包里。
- **交付边界。** 用户先安装基础 APK，再按需下载、安装和删除单个插件。基础 APK 不包含插件实现和专用资源，但可包含 App 侧必需的最小启动能力，例如 proot 启动组件；QQ 插件实现、Ubuntu rootfs、Linux QQ、NapCat 和可下载运行资产按需获取。现有模块生成的 AAR 用于编译验证，正式插件以独立签名 `.elymbot-plugin` 包经共享签名索引 `release-index.json` 分发，由宿主按安装身份以 `DexClassLoader` 动态加载。

## 参考项目

- **Now in Android** 展示如何用 App 模块装配功能，并将页面状态及实现放在所属功能模块。ElymBot 可借鉴功能归属和依赖方向。 [官方示例](https://github.com/android/nowinandroid/blob/main/docs/ModularizationLearningJourney.md)
- **Thunderbird for Android** 展示了较大 Kotlin Android 项目如何用独立模块和明确的接口边界控制依赖。ElymBot 可借鉴它的可见性约束，等实际出现跨模块接口再考虑独立 API 模块。 [项目模块文档](https://thunderbird.github.io/thunderbird-android/docs/latest/architecture/module-structure.html)

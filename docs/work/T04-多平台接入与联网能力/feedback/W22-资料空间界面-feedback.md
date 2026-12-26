# W22 · 资料空间界面 Feedback

## 实际结果

- 按[确认原型](../ElymBot-T04-资料空间.html)和[界面约束](../../../rules/界面约束.md)实现原生 Compose 资料空间，从设置页进入。复用现有主题、页面组件和动效，中英文文案使用模块字符串资源。
- [页面](../../../../app/src/main/kotlin/com/elymbot/android/ui/MaterialSpacePage.kt)接入系统目录选择器，支持选根、切换、取消、失败反馈和确认后解除授权。未选目录或目录失效时，内部会话资料仍可查看和导出。
- [资料状态](../../../../app/src/main/kotlin/com/elymbot/android/ui/MaterialSpaceState.kt)对接资料文件与归档服务，提供目录、会话、类型、最近打开、搜索及默认、名称、修改时间排序。目录按需分批枚举，搜索和文件类型视图首批最多扫描 12 个目录，可继续加载。切根、撤权和刷新使过期扫描及预览缓存失效。
- [预览](../../../../app/src/main/kotlin/com/elymbot/android/ui/MaterialSpacePreview.kt)支持有界文本、图片缩略图、PDF 分页、音频播放与视频首帧和时长，其他格式显示信息。最近普通文本片段最多 1 KiB，预览片段和图片按可见范围加载。会话支持对话与 JSONL 切换，摘要、检查点和工具结果可查看结构及原始 JSON。
- 原会话入口在对话和 JSONL 的固定区域。通过 `sessionId`、`messageId`、`recordId` 定位并高亮原消息及附件，锚点不存在时显示未找到。聊天页按需加载有界窗口，支持继续翻页、重试和回到最新。
- 普通文件与目录可新建、编辑文本、重命名、移动或删除。附件移动核验原件并更新关联，记录和可编辑内容可另存至工作区。编辑及导出固定操作前指纹，变化时报告冲突并保留编辑草稿。重名、非法名称、撤权、取消及结果不确定均有对应反馈。
- 分享通过系统选择器授权临时只读内容，导出使用系统创建文档入口。权限中心展示七项资料工具和每次询问档位，聊天页接入文件操作确认，展示操作及目标。

## 验证与修正

- 基线 `61b1c23` 的初轮静态检查通过，包括 11 个新增或改动文件的 UTF-8、中英文资源键与占位符及复数对齐、资源引用存在性、生产 UI 中文硬编码检查和 `git diff --check`。
- 审查修正包括操作指纹、草稿保留、移动来源和目标、目录选择请求的独立标识与恢复、过期结果丢弃、根目录变更后的扫描与缩略图失效，以及有界历史窗口与固定原会话入口。测试覆盖目录选择的取消、失败、重复请求与撤权，权限中心的来源变化和每次询问，及 JSONL、导出取消、外部修改冲突。
- 首轮离线单 worker、无常驻 daemon、Kotlin 进程内编译执行 `:app:testDebugUnitTest --tests '*MaterialSpaceLogicTest' :app:compileDebugAndroidTestKotlin`，资料逻辑 6/6 通过，AndroidTest Kotlin 编译通过。同配置执行 `:app:testDebugUnitTest --tests '*NavigationTransitionTest'`，导航转换 5/5 通过。构建结束后检查进程退出。
- 集成批次同步缩略图、子目录查询、原消息入口和授权测试后，以 Alpha.3、版本码 11 离线单 worker、无常驻 daemon、Kotlin 进程内编译执行 `:app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest`，JVM 过滤 `*MaterialSpaceLogicTest` 与 `*NavigationTransitionTest`。整批构建成功，资料逻辑 6/6、导航转换 5/5 通过，无失败、错误或跳过。
- App 与 AndroidTest 编译、打包及签名验证通过。App 为 `0.4.0-alpha.3-debug`、版本码 11，测试包目标为 `com.elymbot.android.alpha.debug`，两包使用同一调试证书。`MaterialSpacePreview.kt` 有冗余非空判断警告，未阻断构建。

## T04.67 资料空间页面与原消息定位

### 设备与用户验收

- [资料空间界面测试](../../../../app/src/androidTest/kotlin/com/elymbot/android/MaterialSpaceUiTest.kt)、[目录设置测试](../../../../app/src/androidTest/kotlin/com/elymbot/android/MediaSpaceSettingsTest.kt)和[权限中心测试](../../../../app/src/androidTest/kotlin/com/elymbot/android/ToolPermissionsPageTest.kt)覆盖合成页面与授权回调。批次结果见 [W10 的 T04.68](W10-集成与交付-feedback.md#t0468-统一资料空间集成验收与交付)。
- 最短验收路径从「设置 → 资料空间」选择独立目录，切换目录、取消选择并确认撤权。查看目录、会话、类型及最近资料，搜索子目录，打开两条不同消息的附件并定位原消息。检查失效提示、编辑冲突保留、分享和导出取消。再从权限中心及聊天入口检查修改、移动、删除的确认和拒绝。结束时解除目录授权，保留原有文件。

- MuMu Android 15 从正式设置入口和系统 DocumentsUI 验证取消、授权、重开仍可访问、切换后只显示新根、解除后无可用根。更换目录快速双击仅出现一个系统选择器实例。原文件在解除授权后仍存在。
- 首次搜索找到授权后放入未打开子目录的文件，外部删除后重搜为零。最近项显示真实图像和文本片段，两种排序得到预期相反顺序。实测浅色主页面、深色未选目录与软键盘显示时的搜索。窄屏和大字号的权限页由合成页面测例覆盖。PDF 合成单页实际渲染。静音 WAV 点击后进入播放状态，未评价听感或验证播放终点。
- 在合成资料根创建普通文本，验证同名冲突、工作区另存的字节一致性、改名、移动、删除取消与确认。系统创建文档完成一次导出并核对字节，另一次取消。分享只进入系统选择器，Intent 带只读授权，没有选择接收方。
- 会话仪器使用真实会话服务和资料页面，在合成记录中验证两条不同原消息的附件定位及高亮，并切换对话与 JSONL。旧成功提示与错误同时显示的问题在末批已修正，目录设置测试补齐等待重组后读取启动记录。Gemini Helium 增量复审通过，受影响四项在末批全部通过。用户验收待确认。

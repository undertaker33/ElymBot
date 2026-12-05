# W03-工具准入与定时任务 Worker Prompt

## 职责

本 Prompt 适用于 T03-会话运行可靠性与诊断。唯一写入负责人为工具和定时任务负责人。执行模型按当前 [子代理协作规则](../../../rules/子代理协作规则.md)，此 Prompt 对应 GPT-6 Luna Max。

- 写入范围为 Core ToolContracts.kt、ScheduledTaskContracts.kt、core/tool 与其测试；App 的 AppToolAccessPolicy.kt、ToolResultFileStore.kt、ScheduledTaskHost.kt、OfficialPluginCatalogToolSource 所在文件和获准的只读文件根适配实现；plugins/scheduled-tasks 与对应测试。
- 依赖与交接条件为 依赖 W01 的事件/执行和 W02 交付的可信会话、当前产物/引用端口，与 W05 交接缓存贡献者接口。
- 本次交付为 查后调用、结构化拒绝、只读文件与有界结果、定时任务免确认和状态。交接 W01 的工具执行与进度调用点，W06 的权限状态和生成命令说明。
- 你与其他负责人共享任务基线。保留已有改动；其他范围或共享文件的调整需求交回总控，并提供证据和所需接口。

## 必读

[任务书](../T03-会话运行可靠性与诊断.md) · [Spec](../T03-会话运行可靠性与诊断-spec.md) · [Tasks](../T03-会话运行可靠性与诊断-tasks.md) · [Checklist](../T03-会话运行可靠性与诊断-checklist.md) · [仓库约束](../../../../AGENTS.md) · [工作包规则](../../../rules/WorkPackageRules.md)

## 实施与验收

- **T03.07 统一工具权限与查询门禁**。ToolContracts、ToolRegistry、AppToolAccessPolicy、插件能力投影。信任宿主已判定的来源，缺声明时默认拒绝，用户仅可收紧。完成 ToolQuery、结构化拒绝、每轮成功查询门禁、Schema/注册收口、只读标记和进度桥接。 对应 A06、A07。
- **T03.08 只读文件和结果缓存**。Core 只读检索工具、App 路径解析和 ToolResultFileStore。当前会话域和主会话 workspace 域，正则/分页/大小/取消边界。工具结果有界产物及逻辑路径，按活跃引用和回退管理，向 W05 提供缓存清理入口。 对应 A02、A06、A07、A09。
- **T03.09 本人 QQ 定时任务管理**。ScheduledTaskContracts、ScheduledTaskHost、定时插件及定向测试。移除等待人工确认路径，保留幂等/修订/来源复核和旧数据，交接 App 状态卡的结果；与 W02 核对调度入口和回执。 对应 A06、A08。

- ToolQuery 读取实时安装和授权、停用与前置条件；稳定地区分未知/卸载、停用、来源拒绝和需查询。只允许缩小工具声明的上限，修订或插件更换后重新判定。W01 负责作用域和控制状态，W02 注入可信路由。直接调用豁免覆盖 reply、ToolQuery、HistoryRead、ToolResultRead、ReadFile、Glob、Grep、CurrentTime、AskUserQuestion 和 official_plugin_catalog；各工具依声明继续校验实际授权。
- 只读范围按明确逻辑根映射。使用行号分页与读取摘要，Glob/Grep 采用有界搜索、分页、正则超时和协程取消。工具结果存储收口至可回收域，W05 通过贡献者接口统计清理，活跃和挂起引用、正在回读的内容始终保护。
- 定时插件动作保留 requestId、expectedRevision 和当前数据，清理确认等待及对应旧回调。归属主会话，已绑定本人只有通过真实路由得到权限。App 状态卡与 QQ 正常 reply 共享操作结果。

## 反馈与交接

执行后将变更和可复验结果追加到包内 `feedback/W03-工具准入与定时任务-feedback.md`。记录任务编号、改动文件、行为变更、实际命令/操作、验证环境、结果和限制，区分合成与真实链路。引用证据满足对应 [Checklist](../T03-会话运行可靠性与诊断-checklist.md)，问题只做影响范围内的复验。Git、设备操作和对外发布由总控处理。

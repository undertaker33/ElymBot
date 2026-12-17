# W03-工具准入与定时任务 Worker Prompt

## 职责

本 Prompt 适用于 T03-会话运行可靠性与诊断。唯一写入负责人为工具和定时任务负责人。执行模型按当前 [子代理协作规则](../../../../rules/子代理协作规则.md)，此 Prompt 对应 GPT-6 Luna Max。

- 写入范围为 Core ToolContracts.kt、ScheduledTaskContracts.kt、core/tool 与其测试；App 的 AppToolAccessPolicy.kt、ToolResultFileStore.kt、ScheduledTaskHost.kt、OfficialPluginCatalogToolSource 所在文件和获准的只读文件根适配实现；plugins/scheduled-tasks 与对应测试。
- 依赖与交接条件为 依赖 W01 的事件/执行和 W02 交付的可信会话、当前产物/引用端口，与 W05 交接缓存贡献者接口。
- 本次交付为 查后调用、结构化拒绝、只读文件与有界结果、定时任务免确认和状态。交接 W01 的工具执行与进度调用点，W06 的权限状态和生成命令说明。
- 你与其他负责人共享任务基线。保留已有改动；其他范围或共享文件的调整需求交回总控，并提供证据和所需接口。

## 必读

[任务书](../T03-会话运行可靠性与诊断.md) · [Spec](../T03-会话运行可靠性与诊断-spec.md) · [Tasks](../T03-会话运行可靠性与诊断-tasks.md) · [Checklist](../T03-会话运行可靠性与诊断-checklist.md) · [仓库约束](../../../../../AGENTS.md) · [工作包规则](../../../../rules/WorkPackageRules.md)

## 实施与验收

- **T03.07 统一工具权限与查询门禁**。ToolContracts、ToolRegistry、AppToolAccessPolicy、插件能力投影。信任宿主已判定的来源，缺声明时默认拒绝，用户仅可收紧。完成 ToolQuery、结构化拒绝、每轮成功查询门禁、Schema/注册收口、只读标记和进度桥接。 对应 A06、A07。
- **T03.08 只读文件和结果缓存**。Core 只读检索工具、App 路径解析和 ToolResultFileStore。当前会话域和主会话 workspace 域，正则/分页/大小/取消边界。工具结果有界产物及逻辑路径，按活跃引用和回退管理，向 W05 提供缓存清理入口。 对应 A02、A06、A07、A09。
- **T03.09 本人 QQ 定时任务管理**。ScheduledTaskContracts、ScheduledTaskHost、定时插件及定向测试。移除等待人工确认路径，保留幂等/修订/来源复核和旧数据，交接 App 状态卡的结果；与 W02 核对调度入口和回执。 对应 A06、A08。

- ToolQuery 读取实时安装和授权、停用与前置条件；稳定地区分未知/卸载、停用、来源拒绝和需查询。只允许缩小工具声明的上限，修订或插件更换后重新判定。W01 负责作用域和控制状态，W02 注入可信路由。直接调用豁免覆盖 reply、ToolQuery、HistoryRead、ToolResultRead、ReadFile、Glob、Grep、CurrentTime、AskUserQuestion 和 official_plugin_catalog；各工具依声明继续校验实际授权。
- 只读范围按明确逻辑根映射。使用行号分页与读取摘要，Glob/Grep 采用有界搜索、分页、正则超时和协程取消。工具结果存储收口至可回收域，W05 通过贡献者接口统计清理，活跃和挂起引用、正在回读的内容始终保护。
- 定时插件动作保留 requestId、expectedRevision 和当前数据，清理确认等待及对应旧回调。归属主会话，已绑定本人只有通过真实路由得到权限。App 状态卡与 QQ 正常 reply 共享操作结果。

## 反馈与交接

执行后将变更和可复验结果追加到包内 `feedback/W03-工具准入与定时任务-feedback.md`。记录任务编号、改动文件、行为变更、实际命令/操作、验证环境、结果和限制，区分合成与真实链路。引用证据满足对应 [Checklist](../T03-会话运行可靠性与诊断-checklist.md)，问题只做影响范围内的复验。Git、设备操作和对外发布由总控处理。

## Alpha.2 增量任务补充（2026-12-12）

- **A2-04 App 主会话定时任务操作**：沿用现有 ScheduledTaskHost 和插件操作，支持创建、修改、暂停、恢复、删除、立即执行；由正式 App 主会话直接操作，不添加第二次确认。保持 requestId 幂等、revision 检查和可信来源授权。和 W06 对齐 UI 动作及状态反馈。
- **A2-05 自然语言定时任务**：从 App 主会话现有自然语言入口复现并修复任务创建/修改。记录复现输入与实际识别的任务字段；结果必须符合输入，缺少必要信息时通过既有 AskUser 路径追问，不误创建或误改。不得扩展来源权限。
- **A2-06 工具发现与契约**：至少对齐 Re-UthCode 的工具契约、发现和调用行为，参考代码位置 `src/uthcode/core/tool.py`、`src/uthcode/application/tools.py`（Re-UthCode 仓库）；不得在文档或代码中写本地绝对路径。向 W01 提供准确名称、用途、前提、Schema、发现状态和结构化拒绝原因。仅可插拔工具需每轮先成功 ToolQuery 再调用，无参插件工具仍先枚举；基础内建工具沿用自身授权；不猜名。分别表达停用、未安装、前提缺失、来源拒绝。新 Turn 读取插件装卸/启停后的实时状态，禁用操作立即撤权，包括尚未结束的执行；发现和拒绝结果不进入聊天历史。

以上工作仍受既有 ToolAccessPolicy 上限约束。若 Re-UthCode 与当前 Core/App/插件公开边界冲突，保留 ElymBot 边界并报告具体差异，由总控处理，不复制其内部实现。

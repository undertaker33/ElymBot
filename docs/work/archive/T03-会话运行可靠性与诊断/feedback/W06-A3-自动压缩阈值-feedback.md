# W06 A07 配置页自动压缩阈值

配置页「上下文」从 ModelConfiguration.contextBudget 读取有效输入窗口、总窗口、工作预留、触发线和回落目标。未配置文本模型时隐藏数值。支持搜索与滚动，未加入原型示例切换。

静态检查通过。ContextBudgetSectionTest 覆盖默认预算、小窗口自定义触发比例、清空模型后的状态切换。本次未执行构建、仪器测试或设备验收，待总控集成验证。

## 集成复验

独立 Hydrogen 预算审查通过。App JVM `ContextBudgetProjectionTest` 4/4 通过，魅族 API 36 隔离用户中 `ContextBudgetSectionTest` 1/1 通过。设备批次共 10/10，临时用户与数据已清理。Debug SHA-256 为 `E2BA941914617B0133FD8A19B19BB36237066E168233B44895CB12ACEF1F01BA`，AndroidTest SHA-256 为 `964498B20C5BD3A11F70534821B944CC72408C622C024E087A9FF363A697F37F`。

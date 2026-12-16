# W03 Alpha.3 本人 QQ 定时管理

## 宿主接线

- 正常启动与续接恢复仅从原始运行中 QQ 入站和 Turn 路由核对唯一主会话、本人绑定、活跃安装、账号、私聊白名单和策略修订，随后签发 `BOUND_OWNER_QQ_PRIVATE`。恢复先核对持久化的原始发起者。App 原始输入保留 `APP_MAIN`，定时任务没有管理签发来源。
- 工具执行前再次读取运行中的入站与当前绑定，核对原始发起者的路由和消息 ID。接管消息不会替换原始发起者或授予定时管理权限。撤销绑定、账号或安装变更、策略修订变化时拒绝执行。
- 创建成功后沿用现有聊天任务卡写入与查看入口，QQ 普通回复仍沿原平台路由提交。任务插件继续使用现有请求指纹回执和预期修订检查。

## 验证与范围

- `ScheduledTaskRoutePolicyTest` 覆盖主会话路由、签发来源、原始发起者匹配、群聊及缺失身份拒绝。
- `ScheduledTaskOwnerAuthorizationTest` 使用真实 Room、宿主授权解析和合成 QQ 句柄，覆盖本人私聊、撤权、账号变更、安装替换及策略修订变化。该测试不经过签名任务插件，也不验证在线 QQ 投递。
- 插件现有 `ScheduledTasksHandleTest` 覆盖动作幂等、同请求不同动作冲突及过期修订。宿主新增测试的编译与运行结果待总控记录。

## 签名探针复验

- `ScheduledTaskHostIntegrationTest#appMainNaturalLanguageTaskDiscoveryCreateUpdateAndMissingTimePrerequisite` 已有签名插件、生产策略和 ReAct 脚本，覆盖查询、创建、编辑、停启、删除。`#runNowPersistsOnceAndWaitsForTheBusyMainSession` 覆盖立即执行、运行回执与状态卡。两者使用 `t02ScheduleProbe=true` 和 `t02-scheduled-probe` 测试夹具。
- 本人 QQ 集成可复用上述签名任务插件，注入合成 QQ 运行端口、平台回复快照和真实 `AppToolAccessPolicy`，通过 `HostPlatformInboundSink` 提交私聊。需核对平台回复投递记录、App 历史与会话投影中的卡片，以及撤权后任务快照和调度记录未变化。
- 模型不同调用位置会生成不同的请求 ID。签名插件合约层可通过活跃 `ScheduledTasksPluginHandle` 用固定请求 ID 重放、替换动作体并提交旧修订，核对原结果、冲突和无额外变更。真实 QQ 在线投递仍需独立验收。
- 新增 `ScheduledTaskHostIntegrationTest#ownerQqNaturalLanguageTaskManagement`，复用 App 签名探针脚本及生产策略，接入合成 QQ 入站，覆盖查询、创建、编辑、停启、立即执行与删除。断言 App 卡片投影、QQ 平台回复记录、任务运行回执，以及群聊和发现后撤权的无副作用。运行 `gradlew.bat :app:compileDebugAndroidTestKotlin --offline --console=plain` 成功，设备运行待验。
- 首次运行 `ScheduledTaskOwnerAuthorizationTest` 时，人工插入的运行中入站被服务启动恢复流程改写。已将该解析器测试的后台 scope 预先取消，保留运行中 Room 夹具供直接核验，待复验。

## 签名探针入站修正

- 签名任务插件与合成 QQ 端口并存时，队列原先直接查询插件管理器，导致合成 QQ 安装被判为失效。入站和出站现在沿用已有平台访问端口优先语义，未注入时仍按真实管理器区分恢复中、不可用和已失效。出站继续核对账号、路由和当前授权后投递。
- 测试在每次模拟入站后立即核对持久化状态和目标 Turn，超时输出阶段、目标及最新序号与状态。待总控设备复验。

## 魅族 API 36 签名探针复验

- 总控报告隔离临时用户中，`ScheduledTaskHostIntegrationTest#appMainNaturalLanguageTaskDiscoveryCreateUpdateAndMissingTimePrerequisite` 和 `#ownerQqNaturalLanguageTaskManagement` 各 1/1 通过。首次群聊拒绝断言按实际 `session_denied` 修正后复验通过。使用签名任务插件、宿主策略、可控模型及合成 QQ 入站和回复目标。
- Debug APK SHA-256 为 `982A5D8710A22E5006A98C0192041AECE834CBD1C1157593C7BEC21E40C2B5E9`，AndroidTest SHA-256 为 `0BB114A93C1F62FBF96E89CFBD9BF97B8E1B8238B725DC7B8ABF56E4086D3494`。签名探针 payload 与当前离线 `packagePluginDex` 的 SHA-256 一致，均为 `a3ca4ad4d4cfe76f9c882b3ec6103b30e0e2c5bb04deed3916d93ebfe003cc27`。
- `ScheduledTasksHandleTest` JVM 12/12、`ScheduledTaskRoutePolicyTest` 3/3 通过。插件测试覆盖同请求重放、不同动作的幂等冲突与过期修订；宿主测试覆盖本人私聊及 App 创建、查询、编辑、停启、删除和立即执行，核对状态卡、回复目标与拒绝后无管理副作用。
- 设备已切回原用户，临时用户和测试数据已清理。第 19 项的宿主与插件行为已有对应证据，真实 QQ 在线投递仍待独立验收。Checklist 待总控核对决定。

## 平台端口复核

- 定时任务回复目标按当前绑定的安装身份和宿主平台访问端口核验。注入端口不可用时拒绝回退到其他管理器，保持账号、路由及策略复核。本人授权测试覆盖这一边界。
- 签名 QQ 管理测试记录平台句柄实际发送内容并等待持久化 `DELIVERED`，核对本人目标及 App 历史卡片。该断言的构建与设备结果由总控记录。

## 合成 QQ 发送复验

- 上轮签名插件管理、群聊拒绝和发现后撤权场景已由总控报告通过。该轮证据检查了平台投递目标，尚未断言合成句柄实际收到发送调用。
- 本轮测试包装合成 QQ 句柄，等待创建回复对应的投递记录达到 `DELIVERED`，核对句柄收到发往本人私聊的普通回复，并检查所有发送文本均未包含 App 内部任务卡标题。App 卡片仍从会话投影核对。
- 新增断言待编译与设备复验。真实 QQ 在线投递仍需独立验收。

## 签名管理与发送确认复验

- 总控报告本轮 `ScheduledTaskHostIntegrationTest#ownerQqNaturalLanguageTaskManagement` 和 App 主会话签名自然语言管理通过。测试记录合成 QQ 句柄的实际 `send`，等待投递记录为 `DELIVERED`，核对本人私聊普通回复、App 历史卡片及群聊与撤权拒绝后的无副作用。
- 前批 23/24 与后批 33/34 的失败均属于其他用例。失败记录保留在对应反馈中。真实 QQ 在线投递仍需独立验收。

## 宿主权限注入与撤权复验

- `ScheduledTaskHostIntegrationTest#ownerQqNaturalLanguageTaskManagement` 的宿主夹具注入同一权限存储与来源授权复核。查询后收紧本人 QQ 定时工具权限，核对执行拒绝及后续工具广告移除；恢复许可后重新查询，再验证解除本人绑定后的创建被拒绝且无副作用。
- 总控报告对应设备批次 10/10 通过，Hydrogen 独立复审通过。使用合成 QQ 输入与句柄，真实在线 QQ 投递仍需独立验收。

# W02 A3 本人接管

- 主会话 App 主动暂停后，绑定本人 QQ 私聊纯文本「继续」使用真实私聊来源提交 Resume。以宿主生成的入站 UUID 关联控制记录，保留原轮发起者、执行、尝试、检查点与工具批次。正常等待回答不触发首次接管。
- 控制前复核活跃安装、已连接账号、本人绑定、目标路由、策略版本与私聊权限。后续答问和转向核对已接管来源。接管后优先按该轮和尝试定位私聊目标，提交与发送分别复核，沿用投递确认后的主会话历史投影。接管提交期间新回复在事务外最多等待五秒。
- 新增 AppTurnControlIntegrationTest.ownerPrivateContinueResumesTheSameAppAttemptAndSurvivesAnotherPause，使用模拟 QQ 句柄覆盖正式宿主入站、重复消息、授权变化、尝试隔离、历史及再次暂停。测试清理在关闭数据库前等待作用域结束。
- 已静态核对调用路径和差异。构建、仪器执行、跨进程及真实 OneBot 投递尚待总控验证。
- 返修补充了已接受本人接管的投影恢复校验，核对入站身份、原轮及尝试。显式 App 续跑结束旧接管的投递授权，旧私聊投递仍须通过实时授权检查。
- 宿主集成测试注入生产回复目标提供器和模拟平台句柄，覆盖私聊目标、撤权拒绝、App 续跑入史，以及缺失 JSONL 投影时的恢复。此次仅完成静态检查，构建和仪器复验由总控执行。

## 魅族 API 36 隔离用户复验

- Debug APK SHA-256 为 `7C517173A43F744BC43563D85CB03F099DF90F262E1CDD96939AE74FD5371F8B`，AndroidTest APK SHA-256 为 `1A2E06714CD0D9FA5B5A75E7AE1B4FC141524DE1206F58DB4C8C413D64AC8414`。
- 总控运行 AppTurnControl 9/9、QqGroupQueue 4/4、FileToolSessionService 3/3，共 16/16 通过。已切回原用户并清理临时用户及测试数据。Hydrogen 返修复审因额度中断，尚未获得结论。
- 本人接管用例使用模拟 QQ 句柄和宿主入站，验证同一执行与尝试、重复入站、私聊目标与发送前授权、撤权拒绝、App 显式续跑后的 App 回复入史。另以重建的历史目录模拟已接受投影未写入的边界，验证补投影一次。该用例未在接管后启动新宿主恢复挂起轮，也未执行真实 QQ 发送确认。

## 原始第 13 项剩余验收边界

- 原条目为 T03.06 A04/A05，包含不同发起者入队、本人转向、普通 QQ 等待、同会话正确输入、跨进程暂停与问答恢复、本人私聊接管后回执改路，以及无权和取消后无恢复。
- QQ 群宿主四项覆盖模拟成员隔离、不同成员排队、本人控制、策略撤销、非文本控制拒绝及失败后队列释放。该组使用受控运行时，尚需核对普通 QQ 发起的 AskUser 在宿主重建后保持原发起者，并仅由正确来源回答的组合证据。
- App 暂停恢复及待投递 AskUser 恢复已有独立宿主重建用例。本人接管用例仅在同一宿主内续跑和再次暂停，投影恢复使用重建历史目录。仍需核对 App 暂停后重建宿主再由本人接管，以及 Pause→Steer 跨进程闭环的组合证据。
- App 迟到回答停止后不恢复已有独立用例。本人 QQ 「继续」在原轮停止后的迟到入站、撤权后的待发送私聊不投递及目标投递确认后主会话入史，仍需核对完整宿主路径的证据。真实 OneBot 在线控制和送达留 Stable 验收。
- 第 13 项保持未勾选，等待剩余组合证据与独立复审。

## 后续宿主重建复验

- 总控报告魅族 Android 16 / API 36 隔离临时用户复验。Debug SHA-256 为 `982A5D8710A22E5006A98C0192041AECE834CBD1C1157593C7BEC21E40C2B5E9`，AndroidTest SHA-256 为 `0BB114A93C1F62FBF96E89CFBD9BF97B8E1B8238B725DC7B8ABF56E4086D3494`。新增 `AppTurnControlIntegrationTest#restartProjectsControlsForTheOwnerAtTheirRecordedPosition` 1/1 通过，覆盖重建宿主后按控制记录位置核对两次本人接管、App 续跑和旧来源控制，投影各一次，旧控制保持未知。
- 前轮 `AppTurnControlIntegrationTest` 10/10、`QqGroupQueueHostIntegrationTest` 4/4 及独立本人授权测试 1/1 通过。群队列覆盖其他成员排队、同成员控制、撤权及结束提交失败后的队列释放。设备已切回原用户并清理临时用户及数据。
- 对照原始第 13 项，App 暂停、问答恢复和本人控制投影已有宿主重建证据。普通 QQ 发起的 AskUser 在宿主重建后保持原发起者、仅允许正确来源回答的组合仍缺直接复验。测试使用模拟平台句柄与可控运行时，真实 OneBot 在线控制与送达仍需 Stable 验收。第 13 项暂不勾选。

## 群问答重启与本地重试测试修订

- 总控报告魅族 API 36 真机隔离用户复验 `QqGroupAskUserRestartIntegrationTest#restoredGroupQuestionAcceptsOnlyItsInitiatorAndStopRejectsLateAnswer` 1/1 通过。真实宿主通过模拟平台发送并确认问题后重建，验证等待期间其他成员排队、原发起者回答原轮、停止后的迟到输入不恢复旧轮。真实 OneBot 在线送达仍属 Stable 验收。
- 最后一项失败来自本地重试测试仍期待空发起者和无 AskUser 查询能力。现按主会话本地原输入的实际恢复规则，改为核对 App 路由、原消息 ID 与查询能力。无发起者及计划任务无该能力的独立断言保留。主会话管理授权按现有宿主规则处理，本测试不改变其范围。
- 修订选择器为 `RoomJsonlPositionLedgerTest#retryServiceRestoresOriginalAppInitiatorAndAskUserDeliveryCapability`，待总控构建与设备复验。

## 平台投递锁顺序返修

- 投递在平台操作锁内复核授权、事务领取并发送，释放该锁后才获取会话锁投影已确认的历史。取消时仍记录未知结果，未知投递不自动重发。新回复提交在读取平台目标快照前拒绝过期尝试，事务内继续复核。
- 新增 `PlatformDeliveryLockOrderTest#platformLockIsReleasedBeforeDeliveredHistoryWaitsForSessionLock`，持有会话锁并等待模拟平台操作锁释放，随后验证投递确认。另以 `PlatformDeliveryLockOrderTest#staleAttemptIsRejectedBeforeReadingPlatformSnapshot` 验证过期尝试不读取平台快照。
- 本次完成静态核对，构建和仪器复验待总控执行。

- 补充会话缺失的预检分类，返回 `SESSION_NOT_AVAILABLE`，并新增 `PlatformDeliveryLockOrderTest#missingSessionIsRejectedBeforeReadingPlatformSnapshot` 验证缺失会话不读取平台快照。仅静态核对。
- 第 13 项暂待回复事务与平台锁顺序修复后的集成复验。平台快照在 Room 事务外获取，事务内复核持久路由；本轮完整问答重启结果保留，Checklist 等待锁修后的证据确认。

## 锁序修复与离线构建

- 平台发送完成后释放平台操作锁，再投影会话状态；回复目标快照在 Room 事务外获取，事务内复核执行轮与持久路由。新增 `PlatformDeliveryLockOrderTest#platformLockIsReleasedBeforeDeliveredHistoryWaitsForSessionLock` 检查锁序。
- 双 APK 离线构建通过。Debug SHA-256 为 `ABD3B1B8EA1EB3225F42C8FDDE31583C128F46117708A2B02F64F4A3417EFFE4`，AndroidTest SHA-256 为 `5D5F5301FF767B46DDD434457322C5ABB4970665F314535CD4049664FAAF6EBC`。锁序、群问答重启及本地重试修订用例的设备复验由总控执行。

## 设备复验结果

- 总控报告魅族 API 36 隔离用户中锁序、过期轮、群问答重启和本地重试四项通过，共 4/4。群问答使用合成 QQ 平台和真实宿主，验证原发起者恢复、其他成员排队以及停止后的迟到输入；锁序用例验证释放平台操作锁后投影历史。
- 设备临时用户与测试数据已清理。真实 QQ 在线控制及送达未在本批验证，保留 Stable 验收。原始第 13 项结合挂起恢复和群队列证据完成宿主范围核对。

## 会话缺失分类复验

- 总控报告魅族 API 36 隔离用户中 `PlatformDeliveryLockOrderTest#missingSessionIsRejectedBeforeReadingPlatformSnapshot` 1/1 通过。缺失会话返回 `SESSION_NOT_AVAILABLE`，且不读取平台目标快照。临时用户及测试数据已清理。
- Debug SHA-256 为 `CD1A2106E2E8070244FA847C56948ABBAAB6C221F1654CC148862D680020C4A2`，AndroidTest SHA-256 为 `E6062176CE13CD1BA7173FA5B1DF564D34E4B8FDC8C018BEAEFD24734252776B`。先前锁序、过期轮、群问答重启与本地重试 4/4 的结果保留在对应记录中。

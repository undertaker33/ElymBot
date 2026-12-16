# W06 · Alpha.3 聊天组合 Feedback

## 交付

新增 `app/src/androidTest/kotlin/com/elymbot/android/ChatCombinationHostUiTest.kt`，使用生产 `ChatPage`、`ElymBotViewModel` 和 `ElymBotSessionService`。测试数据使用内存 Room 和独立缓存目录。

- `controlsFollowRealHostAndStopReturnsToIdle` 使用真实 ReAct 和可取消的脚本模型，从输入发送进入运行，依次暂停、继续、再次暂停、同轮转向和停止。断言顶栏及按钮随宿主状态变化，停止后回到空闲，转向仅投影一次且未新建轮次。
- `queuedMemberAndOfflineImageAppearAsOrdinaryMessages` 使用 QQ 入站宿主、脚本图片转述和可控运行器。验证离线图片对应的原图可读取，后续请求包含转述和定位符；正式聊天页显示原图及正文，隐藏转述和定位符。另验证群成员输入先排队，处理后只显示一条普通消息，无队列计数。
- 复用既有 `ChatTurnControlUiTest` 的五态界面、`AskUserChatUiTest` 的问答显示、`QqGroupQueueHostIntegrationTest` 的队列隔离和 `QqOfflineImageIntegrationTest` 的图片授权与回读断言。组合测试补充宿主与正式界面的联动。

## 验证边界

已静态核对测试入口、宿主契约、现有夹具及资源名。按本次分工未执行 Gradle、设备或真实模型与 QQ 测试。新增测试的编译和运行结果待总控定向验证，既有测试证据仍按各自记录的范围使用。

## 离线图片夹具修正

总控两次运行均发现首次回填被拒绝。原夹具使用非数字账号，无法通过 QQ 历史范围的规范账号校验。现参照已通过的 `QqOfflineImageIntegrationTest` 使用数字账号、明确的私聊与群授权，并在实时种子消息建立绑定后获取策略快照。保留宿主与界面断言。修正后运行结果待总控复验。

## 总控定向复验

| 测试 | 设备与结果 |
| --- | --- |
| `queuedMemberAndOfflineImageAppearAsOrdinaryMessages` | 魅族 API 36 独立临时用户，单独运行 1/1 通过。等待实际会话投影并滚动至正文和原图，核对普通消息显示及内部转述、定位符与队列计数未显示。 |
| `controlsFollowRealHostAndStopReturnsToIdle` | 前批设备运行 1/1 通过，覆盖真实宿主的暂停、继续、同轮转向及停止后空闲。 |

本批 Debug APK SHA-256 为 `275F0D59C5BC18B7F62840A407A3CEF3790C4781577F5DFB9D10D20C7A5D00D4`，AndroidTest APK SHA-256 为 `23308C3737D1881661F42C956C7778C565774FAACCAF5D5E57EEC7288656C0D5`。前批制品哈希前缀分别为 `FD2D01` 和 `469585`。总控已清理临时用户和 APK。

Hydrogen 复审通过。结合既有五态合成界面、问答及宿主队列和离线图片证据，第 29 项具备勾选依据。

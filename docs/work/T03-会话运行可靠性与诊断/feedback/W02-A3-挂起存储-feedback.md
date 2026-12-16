# W02 Alpha.3 挂起存储

## 实现

- Room 数据库升级到版本 13，新增按会话唯一的 continuation 槽和按序分片。提交在同一事务中替换槽与分片，单片最大 64 KiB。删除会话时级联清理。
- `RoomSessionContinuationStore` 按执行键读取，按执行键及 checkpoint ID 原子消费或丢弃。启动枚举槽摘要时无需读取正文。
- 提交前由宿主注册原请求的非凭据输入。冻结人格、模型选择与能力、历史上界、工具范围、输入消息、补充上下文和时区。输入图像保存宿主资源 ID，恢复时从已有私有资源读取。闭合批保留模型消息、工具调用、推理内容及图像数据。
- 原发起者保存公开路由和消息 ID。隐藏授权、工具注册、回调和模型凭据由宿主在恢复时重新核验和装配。Core 在恢复前核对请求指纹。
- 平台入站 ID 随槽摘要保存，供宿主恢复原入站关系。工具结果按会话获取已有保护租约，启动时可从摘要取得会话 ID。

## 验证

- 新增 `SessionContinuationStorageTest`，覆盖存储实例重建、分片、精确读取、替换、并发单次 claim 和级联清理。
- 新增 `Room12To13MigrationTest`，以版本 12 数据库升级验证会话和控制记录保留、空槽读写、精确删除及会话删除级联。存储测试另验证 claim 删除分片。
- 总控统一离线构建 Debug 与 AndroidTest APK 成功。魅族 Android 16 / API 36 上 `SessionContinuationStorageTest` 2/2、`Room12To13MigrationTest` 1/1 通过，临时测试用户已清理。
- Debug APK SHA-256 为 `242ED9FAD68C6DD6385BFA05D713D844E0A1D3E9D3F48C3FCF9F2EE5BA9AE72B`，AndroidTest APK SHA-256 为 `A9C8B969E5C5C96B43DDC22B174CDFCDA5FBF74C5F57C364C36FDBC59787B87A`。
- Hydrogen 独立审查通过，已修正测试外键准备。恢复时需重新注册请求并由宿主复核身份，相关运行接入另阶段验证。
- 真实进程重启、请求重建、权限复核、投递与控制竞态需由宿主接入后验证。

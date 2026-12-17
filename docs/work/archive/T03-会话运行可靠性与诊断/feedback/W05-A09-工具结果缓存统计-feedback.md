# W05 A09 · 工具结果缓存统计 Feedback

## 改动

- `ToolResultFileCacheCleanupOwner.inspect()` 委托给现有 `ToolResultFileStore`。统计和清理由同一个 `operationMutex` 串行化，并复用同一候选扫描与发布结果保护判定。
- 每个符合 owner 规则的结果目录计为一个 item；字节数通过 `BasicFileAttributes.size()` 累计候选树中的普通文件，不读取内容。遍历不跟随符号链接，不创建临时文件或链接，也不访问扫描根目录之外的路径。
- `.tmp-<ref>` 候选按现有 cleaner 规则列为可回收。已发布结果仅在 session 不存在且没有对应 coordinator lease 时列为可回收。现存 session 的全部已发布结果继续保护，因为 store 没有持久引用、暂停态或回退引用证明，无法安全细分；统计没有将这部分报成可回收。
- I/O/路径检查异常继续向 coordinator 传播，由其返回 `usage = null, failed = true`；owner 未吞掉取消。扫描后候选已消失时跳过该项，与 cleaner 的行为一致。
- 现有 Application 构造将同一个 `ToolResultFileStore` 注入诊断导出服务，服务注册 owner 时调用 `registerCacheOwner()`。本次未改 AppGraph、Settings 或其他 owner。

## 回归覆盖

`ToolResultFileStoreTest.inspectionAndCleanupAgreeOnActiveAndExtantToolResultCandidates` 使用现存 session、已删除 session 的普通/租约保护结果及临时目录，验证 inspect 与 clean 在相同活动 lease 下分类和计数、字节数一致；inspect 前后对比树路径、类型、长度、修改时间和文件内容，确认没有更改磁盘。释放 lease 后再次清理，验证对应孤儿结果可回收而现存 session 结果仍受保护。

## 定向验证

使用 Gradle Wrapper 9.9.1 与本地 Android SDK 执行：

```powershell
$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
.\gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain `
  --tests com.elymbot.android.data.ToolResultFileStoreTest
```

`ToolResultFileStoreTest` 通过 **7/7**，0 failures、0 errors、0 skipped；App 与单测 Kotlin 编译通过，`BUILD SUCCESSFUL`。首次编译发现 `ToolResultFileStore.kt` 缺少 `CacheOwnerUsage` import，补上后用同一 selector 复跑通过。未运行 Android instrumentation 或 ADB。

## 限制

- item 表示候选结果目录；字节表示其中普通文件的 stat 长度，不等同于实际可释放磁盘块。真实清理是否成功仍由 cleaner 的实际删除结果报告。
- session 存在性是当前唯一可用的引用保护事实。结果是否被历史、暂停轮次或恢复状态引用没有逐引用判定接口，故所有现存 session 的已发布结果整体保护；本次不推断其子集可回收。

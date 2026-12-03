# ElymBot v0.2.0-alpha.3

## 安装新版

使用 `0.2.0-alpha.2` 的用户，请从 GitHub Release 手动下载 `ElymBot-v0.2.0-alpha.3.apk` 并覆盖安装。新版签名目录会按插件首次随发的 App 版本判断兼容性。使用早期 Alpha.1 的用户请按新 App 安装。

## 本版更新

- 「关于」和「插件」支持跟随 Gitee 备源的索引重定向。GitHub Raw 无法直连时，App 可从 Gitee 获取并验证签名索引。
- 插件市场按插件展示，详情页可以切换版本并查看兼容状态、所需 App 版本及当前可用的操作。
- QQ 首次启动延长 NapCat 附件的下载时间，传输失败时自动重试。LinuxQQ 改为腾讯官方 ARM64 正式包，支持带校验的断点续传。安装依赖时可切换 Ubuntu 国内镜像，并恢复中断的 dpkg 配置。

## 验证范围

魅族 20 Pro 在无代理直连环境下通过 Gitee 检查更新与刷新插件目录。QQ 签名测试插件完成首次启动并显示登录二维码。扫码后的登录、重连和消息收发继续验证。

## 发布文件

- `ElymBot-v0.2.0-alpha.3.apk`
- `qq-0.1.0-alpha.3.elymbot-plugin`

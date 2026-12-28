# Lazy DSH Ctrler

在 Lazy DSH 的对话顶栏点电脑图标，打开独立的 **DSH Link**。手机和电脑确认后，可以从 Android 操作自己选中的一个 Windows 窗口。

这是源码体验版。仓库包含 Android 主应用、连接组件、Windows 配对程序、练习板和测试。安装包只在本地构建，不提供二进制下载。

| 组件 | 版本 | 职责 |
| --- | --- | --- |
| [DSH Link 体验版](app/) | `0.3.11-link3` | 聊天、管理 API Key、显示顶栏入口 |
| [Android 连接组件](connect-broker/) | `0.2.6` | 扫码、核对代码、显示窗口、处理手动输入和逐步确认 |
| [Windows 端](connect-windows/) | `0.2.5` | 选择网络、窗口、会话时长和本次允许的操作 |

## 从手机连到电脑

1. 按[构建说明](docs/RELEASE.md)生成并安装同一签名的两个 APK。打开 **DSH Link 体验版**。连接组件没有单独的桌面入口。
2. 在主应用的设置中添加并成功保存 **DeepSeek 官方 API Key**，返回对话页，点标题右侧的电脑图标。移除该 Key 会隐藏图标。只登录账号、添加第三方模型或图片密钥不会显示它。没有 Key 也能用 **＋ → 连接电脑** 或 **设置 → 连接电脑** 进行手动操作。
3. 在电脑上打开 `DSH.Link.exe`，选择 **局域网**，确认电脑与手机在同一可信网络。首次建议先打开 `LinkSample.exe`，选 **手动操作 · 单个窗口** 并选中练习板。默认的 **仅连接状态** 不传画面，USB 模式也仅支持查看连接状态。
4. 开始配对，手机选 **局域网** 并扫描电脑显示的二维码。核对两端代码、窗口和权限，在手机和电脑分别确认。二维码有效 5 分钟，扫码后有 3 分钟确认。连接时长可选 15、30 或 60 分钟，默认 30 分钟。
5. 让所选窗口留在前台。在手机画面上直接点按，或用 **虚拟鼠标** 滑动定位后点 **左键**。先点目标输入框，再用 **键盘直输** 输入文字。任一端都能断开，手机离开连接页后要重新配对。

## 哪些信息会离开手机

- **打开入口**只启动配套组件的原生页面。主应用和连接组件使用独立的 Android 包和 UID，双方检查签名。启动时不传地址、密钥、会话授权或聊天内容。保存 Key 不会自动连电脑。
- **手动操作**不调用模型。Windows 端只共享本次选择的窗口。切走该窗口会暂停共享。请勿分享包含敏感信息的窗口。
- **手动 + DeepSeek** 需要电脑端先选该模式。用户在手机上预览并同意后，主应用才会把这一帧和任务发往 DeepSeek 官方 API，可能产生费用。API Key 留在主应用，模型建议仍要逐步确认。聊天引擎没有因此取得自动操作权限。

## 常见问题

| 现象 | 怎么处理 |
| --- | --- |
| 没看到电脑图标 | 确认打开的是体验版，官方 Key 已保存且能读取。也可用原有的「＋」入口。 |
| 点图标提示安装 | 检查两个 APK 是否都安装在同一 Android 用户下，且使用同一套签名。 |
| 已连接但没有画面 | 检查是否选择了局域网手动模式，窗口是否在前台。受保护内容、部分硬件加速窗口可能无法显示。 |
| 输入或退格不符合预期 | 退格只处理近期手动输入，并检查焦点。先等待电脑显示已输入的字。网页内切换输入框、部分输入法的跨区替换及滚动兼容性仍需实测。 |

## 开发与复核

- [构建、测试与本次核验范围](docs/RELEASE.md) · [TailRemote 输入移植对照](docs/INPUT-PORT.md)
- [顶栏与启动逻辑](app/src/main/java/io/github/lazy/dsh/feature/connect/ComputerLink.kt) · [状态变化](app/src/main/java/io/github/lazy/dsh/core/data/SecretStore.kt) · [入口回归测试](app/src/test/java/io/github/lazy/dsh/feature/connect/ComputerLinkTest.kt)
- [单帧建议接口](app/src/main/java/io/github/lazy/dsh/feature/connect/AssistProvider.kt) · [配对与会话界面](connect-broker/src/main/java/io/github/lazy/connect/ConnectActivity.java) · [Windows 协议测试](connect-checks/)
- [JavaScript 引擎](js/) · [原生运行时](native/) · [窗口练习板](connect-sample/) · [网页练习板](connect-web-sample/)

## 来源和许可

主应用基于 [Lazy DSH](https://github.com/lazy-fur2025/lazy-dsh/tree/8d600a1f2596a315a280a7d9b20cabc716508859) 的连接体验版，沿用 [DSH-Android](https://github.com/jackwener/DSH-Android) 的部分代码与文档。保留原项目的 [Apache-2.0 许可](LICENSE)。

输入适配参考 [LewisOrton/tailremote](https://github.com/LewisOrton/tailremote/tree/f35f2523b973c085f096e1505306072e11428e99)。对应文件、改动和 [AGPL-3.0 许可](upstream/tailremote/LICENSE) 见[移植记录](docs/INPUT-PORT.md)和 [upstream](upstream/)。其他组件见 [THIRD_PARTY.txt](THIRD_PARTY.txt)。[内置技能清单](docs/BUNDLED-SKILLS.md)标出了八项尚未注明许可的上游素材，公开分发安装包前仍需处理。

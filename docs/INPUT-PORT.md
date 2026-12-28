# TailRemote 输入移植记录 · Android 0.2.6 / Windows 0.2.5

原始输入模块来自 [LewisOrton/tailremote f35f2523](https://github.com/LewisOrton/tailremote/tree/f35f2523b973c085f096e1505306072e11428e99)。2026-12-28 为 DSH Link 做了以下适配。[upstream/tailremote](../upstream/tailremote/) 保留对照文件及 AGPL-3.0 许可。原始 JavaScript 仅在离线对照测试里执行。运行时由 Android Java 和 Windows C# 执行适配后的逻辑。

| 上游 | DSH Link 适配 | 限制 |
|---|---|---|
| web/input-touch.js 6–13、171–195 | VirtualPointer.java 移植速度平滑及增益曲线，ControlPanel.java 换算屏幕密度和画面尺度 | 指针在手机内移动，左键才投递 |
| web/input-soft-keyboard.js 35–175 | DirectInput.java、TypingBurst.java 使用零宽占位、候选隔离、选词提交、退格事件和失焦取消 | Android 输入连接取代 DOM 事件。保留画面验证，每段最多 100 个 UTF-16 码元 |
| web/input-sender.js 329、571 及 windows/host/rtc/Input.cpp 294–321 | Protocol.java、ManualInput.java、Desk.cs 分离文字和手动退格，验证完整 Unicode 码点 | 继续使用原有配对、会话和帧校验。没有移入系统级输入、剪贴板、文件或 SAS |
| Windows 端 Backspace 与文字分开处理 | SharedWindow.cs 只向焦点控件发送普通字符。标准编辑框使用退格字符，浏览器子控件使用固定的退格按下与释放 | 不开放任意键码。受管窗口只检查到窗口和控件层，未做 DOM 身份证明 |

## 后续 DeepSeek 适配边界

手动动作和模型建议共用会话及当前画面的最后一次校验。模型继续使用 Suggestion 的严格解析和单步确认。手动输入的代理对、键盘缓存、组合中间态、退格和触控轨迹不会进入建议接口。若用户之后授权向模型发送新截图，画面上已经显示的字可能包含在截图中。未来若增加模型编辑动作，仍需单独设计范围与用户确认。

## 本机构建和测试

准备[构建说明](RELEASE.md)中的环境。WebView2 仅用于网页练习页，需要运行时及 Microsoft.Web.WebView2 1.0.3537.50 NuGet 包。以下命令在源码根目录执行。只有需要在本机打开练习窗口并操作时，才执行 UiChecks。

```powershell
.\gradlew.bat :connect-broker:assembleDebug :connect-broker:testDebugUnitTest -Pdsh.fetchShizuku=false
dotnet publish .\connect-windows\DSH.Link.csproj -c Release -r win-x64 --self-contained false -o .\dist\Windows -p:DebugType=None
dotnet build .\connect-checks\ConnectChecks.csproj -c Release
.\connect-checks\bin\Release\net10.0-windows\ConnectChecks.exe
dotnet build .\connect-web-sample\LinkWebSample.csproj -c Release
dotnet build .\connect-ui-checks\UiChecks.csproj -c Release
.\connect-ui-checks\bin\Release\net10.0-windows\UiChecks.exe web-edit
.\connect-ui-checks\bin\Release\net10.0-windows\UiChecks.exe
.\connect-ui-checks\bin\Release\net10.0-windows\UiChecks.exe web
node .\upstream\compare.mjs
```

自动测试只操作自己新开的练习窗口。如果窗口没有自动置前，点标题栏即可。测试内请勿另行滚动、点击或打字。网页计数依次为按钮点击、滚轮事件和 UTF-16 长度。数字变化会更新窗口标题。

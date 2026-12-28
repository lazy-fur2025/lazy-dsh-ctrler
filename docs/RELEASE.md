# 体验版构建与验证

本仓库只发布源码、必要资源、构建脚本和说明。使用本地构建目录保存安装包、日志和桌面程序。不要提交密钥、签名文件、配对二维码或设备截图。

## Android

主程序面向 Android 10 及以上的 arm64-v8a 设备。准备 JDK 21（项目的 Kotlin 工具链）、Android SDK 37.2、Build Tools 36.0.0 和平台工具。设置 `ANDROID_HOME` 或在本机的 `local.properties` 中指定 SDK。以下命令从仓库根目录运行。

### 只编译连接组件

连接组件使用 Maven Central 提供的 ZXing Core 3.5.3，无需准备聊天引擎或配置 API Key。

```powershell
.\gradlew.bat :connect-broker:assembleDebug :connect-broker:testDebugUnitTest "-Pdsh.fetchShizuku=false"
```

### 生成一对 Android 安装包

主应用需要单独准备引擎和原生库。推荐用 Linux 或 WSL 的 Bash，准备 Node.js 24、npm、Python 3、GNU coreutils、patch、tar 和可访问上游公开发行页的 GitHub CLI。首次构建需要联网下载依赖。

```bash
export WORK="$PWD/toolchains"
bash native/prebuilt.sh key
bash native/prebuilt.sh fetch
bash js/build-engine.sh
test -s toolchains/out/engine/engine.zip
test -s toolchains/out/jniLibs/arm64-v8a/libnode.so
test -s toolchains/out/jniLibs/arm64-v8a/libdshengine.so
test -s toolchains/out/jniLibs/arm64-v8a/librg.so
./gradlew :app:assembleDebug :connect-broker:assembleDebug -Pdsh.fetchShizuku=false
```

原生依赖按源码内容生成版本标签，默认从 `jackwener/DSH-Android` 下载并校验。若该标签没有匹配的预构建包，先参考 [native](../native/README.md) 和 [js](../js/README.md) 准备完整的本地运行时，再执行 Gradle。无需向上游发布文件。已有准备好的目录可用 `-Pdsh.nativeOut=<jniLibs目录>` 与 `-Pdsh.engineOut=<engine目录>` 指定。仅有 Gradle 编译成功不足以说明 APK 内包含运行时。参数 `-Pdsh.fetchShizuku=false` 跳过内嵌 Shizuku 安装包，连接功能无需 Shizuku。

| APK | 应用 ID |
| --- | --- |
| `app/build/outputs/apk/debug/app-debug.apk` | `io.github.lazy.dsh.connectpreview` |
| `connect-broker/build/outputs/apk/debug/connect-broker-debug.apk` | `io.github.lazy.connect` |

请使用同一用户、同一构建环境的调试签名生成两款应用。自行构建的签名可能与先前安装的版本不同。更新前用 SDK 的 `apksigner verify --print-certs` 核对旧包与新包。保留原版 Lazy DSH，体验版使用单独包名。不要为了换签直接卸载有数据的应用。

## Windows

需要 Windows x64、.NET 10 SDK 或可面向 .NET 10 的更新 SDK，以及 .NET 10 桌面运行时。Windows 配对端通过 NuGet 引用 QRCoder 1.7.0。主程序与练习板的输出目录必须分别保留各自的依赖文件。

```powershell
dotnet publish .\connect-windows\DSH.Link.csproj -c Release -r win-x64 --self-contained false -o .\dist\Windows -p:DebugType=None
dotnet publish .\connect-sample\LinkSample.csproj -c Release -r win-x64 --self-contained false -o .\dist\Practice -p:DebugType=None
```

运行 `dist\Windows\DSH.Link.exe` 和 `dist\Practice\LinkSample.exe`。局域网扫码不依赖 ADB。USB 状态模式需要 Android 平台工具，可通过 `ANDROID_HOME` 或电脑端的文件选择器指定。

## 可重复的离线场景测试

依赖已就绪后，以下测试使用本机环境和测试数据，无需个人 API Key、真机或真实窗口共享。

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "io.github.lazy.dsh.feature.connect.*" --tests "io.github.lazy.dsh.nav.BackHandlerAllowlistTest" "-Pdsh.fetchShizuku=false"
.\gradlew.bat :connect-broker:testDebugUnitTest "-Pdsh.fetchShizuku=false"
dotnet build .\connect-checks\ConnectChecks.csproj -c Release
.\connect-checks\bin\Release\net10.0-windows\ConnectChecks.exe
node .\upstream\compare.mjs
```

| 本次核验 | 结果 | 覆盖范围 |
| --- | --- | --- |
| 主应用 | 7 项通过 | 顶栏根据配置状态出现、点击和隐藏，密钥缺失或不可读，空白请求，同签名放行、异签名和缺少组件拦截，返回处理检查 |
| Android 连接组件 | 24 项通过 | 配对、权限、手动输入、组合文字、指针和退格 |
| Windows 协议 | 29 项通过 | 双端确认与拒绝、断开、过期、扫码、窗口焦点、建议和文本规则 |
| 上游输入对照 | 4 项通过 | 指针、组合输入与 emoji、删除、失焦取消 |

本次本机构建使用 JDK 22 的临时工具链配置、已准备的原生库和引擎、缓存的依赖。验证了两个 APK 的签名一致，与上一版体验包相比未新增权限。主应用 APK 含引擎压缩包和 arm64 运行库。未从全新环境重新下载全部依赖。

**实机待验**　界面自动化使用模拟配置状态和系统包信息。本次未在手机上重新输入真实 Key、扫码或执行云端建议。复核时先观察添加与清除官方 Key 后图标的变化，再用练习板核对双端确认、断开、键盘和焦点切换。此前整组网页练习测试有过滚动计数异常，本次未重测。网页测试步骤及输入限制见[输入移植记录](INPUT-PORT.md)。

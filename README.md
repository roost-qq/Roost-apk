# Roost Android

[**下载 Android 安装包（v0.1.0-alpha.2）**](https://github.com/roost-qq/Roost-apk/releases/download/v0.1.0-alpha.2/roost-android-0.1.0-alpha.2-universal.apk) · [版本说明](https://github.com/roost-qq/Roost-apk/releases/tag/v0.1.0-alpha.2) · [安装与使用指南](docs/安装与手机验收.md) · [校验值](https://github.com/roost-qq/Roost-apk/releases/download/v0.1.0-alpha.2/SHA256SUMS.txt)

Android 10 及以上的 QQ 官方机器人客户端。当前内测版本为 `0.1.0-alpha.2`，包名为 `io.github.roostqq.mobile`。手机直接连接 QQ 官方网关，也直接调用你选择的模型。电脑关机后可以继续工作，手机仍须保持联网。

**从 alpha.1 升级时请直接覆盖安装，保留本机数据。** 本次修复部分系统冷启动时在向导出现前闪退的问题。MainActivity 会先安装内容视图，再通过已初始化的 DecorView 设置状态栏和导航栏。应用 ID、签名证书、权限和存储格式保持不变。

首次使用请下载 `roost-android-0.1.0-alpha.2-universal.apk`，在手机上打开。建议先选「固定回复」，确认私聊、群 @ 和锁屏收发后，再接入可能收费的模型。机器人凭据只在手机上填写。

## 首版范围

- 三步配置向导支持已有机器人的 AppID 与 AppSecret，以及 QQ 授权二维码和在本机打开授权页。官方授权页有可能创建新机器人，已有账号建议手动填写。
- 只订阅官方机器人私聊及群 @ 的文字回复。支持固定文案、DeepSeek 官方 API 和自定义 HTTPS Chat Completions。模型列表按需读取，可手填 ID，测试模型会用少量额度。
- 工作台显示连接状态、今日数量、最近会话，设置里有连接诊断、后台运行指引和本机数据管理。群成员的模型上下文各自隔离。
- 前台服务从用户点击启动开始运行，显示通知，可从通知或工作台停止。连接断开时会退避重试并尝试恢复有效会话。Android 可能因深度休眠、内存或厂商限制中断后台服务。强制停止或重启手机后须手动重新启动。
- 首版面向一个机器人。当前没有桌面端插件宿主、扩展市场、桌面工作区、自动更新、开机自启、多媒体理解或个人 QQ 消息抓取。与 Windows 客户端的配置和数据互相独立。

## 开发与构建

工程为 Kotlin 和 Android 原生 View。构建使用 Gradle Wrapper 9.6.0、Android Gradle Plugin 9.4.0 的内置 Kotlin、Java 17 字节码。请安装兼容的 JDK、Android SDK Platform 37 与 Build Tools 36.0.0，设置 `JAVA_HOME` 和 `ANDROID_HOME`，或在 Android Studio 中打开本目录。首次构建需访问 Gradle 分发站、Google Maven 和 Maven Central。依赖已有缓存时可加 `--offline`。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintRelease :app:assembleRelease :app:assembleDebug
```

- 生产变体产物为 `app/build/outputs/apk/release/app-release-unsigned.apk`。需用 Android APK 签名工具签署后安装。交付目录内的通用 APK 已签名。
- 演练变体为 `app/build/outputs/apk/debug/app-debug.apk`，包名带 `.lab`，无 INTERNET 权限，网关、扫码、模型和发信均由内存模拟。只填虚构内容，勿拿它做真实验收。与正式包可并行安装。
- 在演练变体中，可输入测试 AppID `112233445`，AppSecret 和 API Key 可使用任意简单的虚构值。`wrong` 用于模拟授权失败。扫码方式会在本机生成测试任务并模拟确认，无须真的扫码或跳转。
- 使用 JDK 上的测试任务覆盖公共业务代码。HTTP 和 WebSocket 集成用例只访问本机回环服务器。Android 系统密钥、通知和界面还需用设备验证。见 [验证记录](docs/验证记录.md)。

## 签名与升级

在 Android Studio 选择 Generate Signed App Bundle or APK 并使用自己的签名，或用 Build Tools 的 `apksigner sign` 交互输入凭据。要覆盖同一安装，需沿用同一应用 ID 与原签名密钥，并在发布下个版本时增加 versionCode。请离线单独保管原密钥和恢复所需资料。源码不含密钥。

在 Windows 上使用 PowerShell 7，运行以下脚本可检查本次签名包的包名、版本、权限清单、调试标记、DEX、对齐和证书。请把参数中的 APK 路径换为实际位置。下方指纹为这次内测的公开签名证书摘要，使用其他签名时按需替换。文件校验值见交付目录内的 SHA256SUMS.txt。

```powershell
.\scripts\Verify-Apk.ps1 -Apk .\roost-android-0.1.0-alpha.2-universal.apk -ExpectedCertificate 5fecdd27a774b66037cbbf76d48e770119492163af225625a6c4ee09d9cb9ce4
```

可运行 `./scripts/New-SourceArchive.ps1 -Destination ./Roost-Android-source.zip` 将工程输入文件按清单打包，并逐项校验 ZIP 内的 SHA-256。输出文件名需要尚未被占用。归档不包含本机密钥、测试截图、构建输出和开发缓存。

## 冷启动回归

用 Windows PowerShell 7 和独立的 Android SDK 测试模拟器。AVD 名称应为 Roost 加 API 级别，例如 `Roost35`。在该模拟器安装待测的签名 APK 后执行以下命令，并按实际设备修改序列号、ADB 服务端口和本地文件路径。测试会反复停止并重启该应用，请只在没有真实凭据的专用模拟器上运行。

```powershell
.\scripts\Test-ColdLaunch.ps1 -Serial emulator-5578 -AdbPort 5068 -Apk .\roost-android-0.1.0-alpha.2-universal.apk -Runs 3 -Page Wizard
```

未配置时使用 `-Page Wizard`，已保存合成配置时使用 `-Page Home`。脚本比对设备内与本地的 APK 摘要，每轮检查新进程、前台 Activity、目标页面的可见控件和独立崩溃缓冲区。旧版本即使已经崩溃，启动命令也可能返回成功。脚本不会清数据、填写凭据或打印完整窗口内容。

## 代码索引

生产代码位于 `app/src/main/kotlin/io/github/roostqq/mobile`。

| 文件 | 职责 |
| --- | --- |
| MainActivity、Wizard、Pages、Ui、GroveView | 首次接入、工作台、设置、会话与明暗主题 |
| Config、Binding、Http | 本机参数校验，QQ 授权任务，HTTPS 请求与超时 |
| BotService、Gateway、Protocol | 前台通知，网络变更，网关心跳、恢复与事件过滤 |
| QqApi、ModelApi、ReplyPump | 凭据缓存、模型与固定文案、限流和按会话排序 |
| RoostApp、Ledger、Vault | 任务生命周期、去重、统计、加密存储与清理 |
| app/src/debug | 仅用于隔离演练的 LabApp 和权限清单 |
| app/src/test | 断言协议、接口、存储、并发与重连行为的本机测试 |

## 数据边界

- AppSecret 仅发往 QQ 官方换取短期凭据。模型 API Key 只发往所选模型接口。正式包不允许明文 HTTP，不跟随服务端重定向，不把远端返回的原始错误正文显示为提示。
- 默认会在私有目录保存最近 120 次收发。启用关联上下文时仅取同一会话最近 30 分钟内最多 5 轮成功对话。关闭会话保存会清空已有文字并停用上下文，统计、消息摘要及限流所需时间仍会保留。去重保留最多 1024 条摘要，新消息到达时过滤超过 24 小时的记录。
- 使用 Android Keystore 的 AES-256-GCM 和原子文件，排除系统备份。密钥和会话页限制截图，系统键盘、剪贴板和已登录的第三方应用仍需用户自行信任。不会索取通讯录、相册、无障碍、短信、通知读取或个人 QQ 密码。
- 超过时限或频率上限的消息会跳过。发送后失去回执时不自动重发，以减少重复回复和重复费用。平台审核不能视为送达。手机与网络都无法保证永久在线。

[第三方声明](THIRD_PARTY_NOTICES.md) 记载桌面来源、Android 依赖及相应许可文本。

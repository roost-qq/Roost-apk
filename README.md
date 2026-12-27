# Roost Android

## 0.1.0-alpha.9 · 界面更新、设备接管与加密备份

- 工作台将账户、在线状态和主要操作放在一起。配置向导可以点已完成的步骤返回，插件搜索支持一键清空，设置分组展示。针对小屏、大字体和软键盘调整了布局。

- 配对桌面版 0.4.0-beta.7 后，先同步再由目标设备接管回复。换网后可更新原电脑地址，保留配对和待提交记忆。工作台显示哪台设备在回复。
- 设置 → 后台运行 → 开机恢复在线默认关闭。只恢复上次在线的机器人，手动停止、换号或被接管后保持离线。厂商后台限制仍可能阻止恢复。运行通知会显示断线原因和重连倒计时。
- 人设切换不中断正在生成的回复。修复重新读取插件和联动数据导致消息状态错误的问题。会话局部刷新，插件可按分类和关键词查找。
- 设置 → 版本与备份可检查 GitHub 完整 APK，或关闭自动检查。新版沿用原签名，版本代码为 9。打开 APK 后在 Android 系统安装器里选择「更新」，可保留本机数据。
- 导出与恢复前请停止手机机器人，等同步完成。使用至少 10 个字符的独立口令，保存到系统文件选择器指定的位置。导出的文件不含 QQ 密钥、模型 API Key 或配对令牌。聊天、提示词和知识库中的手写内容会原样加密保存。
- 恢复前在手机配置相同的 AppID、模型供应商和接口地址。含联动事实时先配对并对齐人格。确认后替换回复规则、人设和插件设置，合并最近 120 条本机会话。恢复的额外事实仅留在本机。口令丢失无法找回。

## 0.1.0-alpha.7 · 首条消息与在线恢复

- 覆盖升级时，已在线的机器人会尝试恢复连接。系统限制后台启动时，打开应用后再恢复。手动停止、被电脑接管或切换账号后不会自动抢回。旧版没有在线记录，首次升级请先手动启动一次。
- QQ 握手期间暂存先到的私聊和群 @，确认身份后去重处理。在手机离线时未送达的消息不能保证补收。
- 每次启动后，每个会话的首条有效私聊或群 @ 如果只收到模型静默标记，会确认「在，消息收到了。」。明确要求安静、指令和后续静默不触发补发。不会因此再次请求模型。
- 在工作台查看有变更或验证失败的设置，点对应项目直接修改。启动检查在本机完成，不消耗模型额度。旧配置没有测试记录时，设置中会显示「待测试」。
- 在「设置 → 查看新版与安装包」访问手机端发布页，下载新版 APK 覆盖安装。

- **设置 → 电脑联动** 可选同步默认人格。配套桌面版 `0.4.0-beta.7`，先在电脑上允许，再在手机上选择「使用电脑人格」或「使用手机人格」。默认关闭。详见[联动指南](docs/电脑联动.md)。
- 工作台和连接诊断提供快捷重连。普通断网会自动重试，显示「其他设备已接管」时，先停止另一端的自动回复，再点「重新连接」。

## 下载与安装

[**下载 Android 安装包**](https://github.com/roost-qq/Roost-apk/releases/download/v0.1.0-alpha.9/roost-android-0.1.0-alpha.9-universal.apk) · [发布页](https://github.com/roost-qq/Roost-apk/releases/tag/v0.1.0-alpha.9) · [安装与手机验收](docs/安装与手机验收.md) · [插件兼容性](docs/插件兼容性.md) · [验证记录](docs/验证记录.md) · [SHA-256 校验值](https://github.com/roost-qq/Roost-apk/releases/download/v0.1.0-alpha.9/SHA256SUMS.txt)

适用于 Android 10 及以上，包名为 `io.github.roostqq.mobile`。手机直接连接 QQ 官方网关，也直接调用你选择的模型。[下载本版源码包](https://github.com/roost-qq/Roost-apk/releases/download/v0.1.0-alpha.9/Roost-Android-0.1.0-alpha.9-source.zip)。

**已有用户直接打开新版 APK，选择「更新」，保留原应用和数据。** 首次使用建议先用固定回复确认私聊和群 @ 能够收发，再配置模型。机器人凭据在两端各自填写。

## 电脑联动

[电脑联动](docs/电脑联动.md)配套 [Roost Desktop 0.4.0-beta.7](https://github.com/roost-qq/Roost-Desktop/releases/tag/v0.4.0-beta.7)。只想同步记忆时，手机向导可选「先保存，稍后启动」。

1. 在同一可信局域网内，两端配置同一机器人。电脑进入 **设置 → 设置概览 → 手机联动**，点 **配对手机**。
2. 手机进入 **设置 → 电脑联动**，扫码或手动输入，在手机核对地址后点 **配对并同步**。
3. 配对后，手机打开 Roost 或运行机器人服务时，会双向同步长期事实和近 30 分钟内已送达的文字问答。可点 **立即同步**，也可暂停或解除配对。电脑关机不影响手机独立收发。

**同一机器人只在一端开启自动回复。** 每个群成员的问答单独匹配。通用事实对所有会话可用，请把个人资料放在对应私聊中。联动默认关闭。只有在扫码时才需要相机权限，Android 17 还可能请求访问本地网络。

## 手机插件

底栏「插件」统一管理 Roost 插件和扩展。打开条目可查看用法，启停立即保存，无需重连 QQ。随签名 APK 更新，支持 arm64-v8a、armeabi-v7a、x86_64、x86。详见[官方 31 个目录的兼容性核对表](docs/插件兼容性.md)。

- 「掷骰子」「常用工具」「本地知识库」「回声」可直接在本机试用。启用后在私聊或群 @ 发送 `/help`，例如 `/roll 6`、`/时间`、`/查 营业时间`、`/echo 测试`。命中后直接回复，跳过模型和固定文案。会话详情标明处理插件。
- 「专属人设」合并插件与扩展的按人选卡能力。开启会话保存后，可从近期私聊或群成员中选一位绑定人设，只改变该会话的模型回复。
- 知识库可被所有能和机器人交谈的人查询，请只填公开资料。清空会话也会清除战绩和专属人设绑定。更换 AppID 或重置应用会清空插件数据。

## Roost 人设库

打开「设置 → 人设库」，输入名称、标签或 ID，点开预览后选用。首次配置也能在「选择回复方式」里挑选人设，完成向导后生效。切回原文时，在人设库顶部选择「切回自定义设定」或「切回默认设定」。手动切换人设或通过电脑联动收到新人格时，正在生成的回复沿用原设定，下一条模型回复使用新设定，无需重连 QQ。

- 手机沿用 [Roost 主仓库的人设来源](https://github.com/roost-qq/dsh-roost/blob/facf25c6666f2d84011eea7c912dc24e7f01dcca/ts-src/persona-repo.ts)，从 [官方分发仓库](https://github.com/roost-qq/dsh-roost-personas) 读取 `main/index.json`。GitHub 失败时尝试 Gitee。打开页面时先显示本机目录，缓存满 5 分钟再尝试同步，也可点右上角刷新。
- 随包目录收录 349 份人设，其中 9 份带有完整正文。其余点开时按需下载，统一换行后核对字符数及 SHA-256。已选版本加密保存，刷新目录不会自动替换。点「离线可用」查看可直接打开的人设。离线浏览不需要 QQ 账号，自动回复需要联网。
- DeepSeek 官方和兼容接口的私聊、群 @ 回复会使用角色正文、说话示例及本条消息命中的世界书条目。开场白只供预览。人设越长，模型用量通常越高。固定回复及模型连接测试不带人设。
- 公开目录和下载的正文保存在应用缓存，正文缓存上限 8 MiB。可从「设置 → 数据与隐私 → 清除人设缓存」单独清理。人设仓库请求不带 QQ 凭据、模型密钥或会话，搜索在本机完成。

## 功能范围

- 三步配置向导支持已有机器人的 AppID 与 AppSecret，以及 QQ 授权二维码和在本机打开授权页。官方授权页有可能创建新机器人，已有账号建议手动填写。
- 只订阅官方机器人私聊及群 @ 的文字回复。支持固定文案、DeepSeek 官方 API 和自定义 HTTPS Chat Completions。模型列表按需读取，可手填 ID，测试模型会用少量额度。
- 工作台显示连接状态、今日数量、最近会话，设置里有连接诊断、后台运行指引和本机数据管理。群成员的模型上下文各自隔离。
- 前台服务从用户点击启动开始运行，显示通知，可从通知或工作台停止。连接断开时会退避重试并尝试恢复有效会话。Android 可能因深度休眠、内存或厂商限制中断后台服务。重启手机或强制停止应用后，需重新打开应用。
- 支持一个机器人。当前没有任意第三方脚本安装、桌面工作区、自动安装更新、多媒体理解或个人 QQ 消息抓取。密钥保留在各自设备。按需同步仅传输已选的回复开关、共同私聊专属人设或掷骰子和回声的插件开关。

## 开发与构建

工程为 Kotlin 和 Android 原生 View。构建使用 Gradle Wrapper 9.6.0、Android Gradle Plugin 9.4.0、Kotlin 2.4.21、Java 17 字节码。请安装兼容的 JDK、Android SDK Platform 37 与 Build Tools 36.0.0，设置 `JAVA_HOME` 和 `ANDROID_HOME`，或在 Android Studio 中打开本目录。首次构建需访问 Gradle 分发站、Google Maven 和 Maven Central。依赖已有缓存时可加 `--offline`。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintRelease :app:assembleRelease :app:assembleDebug
```

- 生产变体产物为 `app/build/outputs/apk/release/app-release-unsigned.apk`。需用 Android APK 签名工具签署后安装。交付目录内的通用 APK 已签名。
- 演练变体为 `app/build/outputs/apk/debug/app-debug.apk`，包名带 `.lab`，无 INTERNET 权限，网关、扫码、模型和发信均由内存模拟。只填虚构内容，勿拿它做真实验收。与正式包可并行安装。
- 在演练变体中，可输入测试 AppID `112233445`，AppSecret 和 API Key 可使用任意简单的虚构值。`wrong` 用于模拟授权失败。模型密钥填 `silent` 时，模拟正常连接测试和静默回复，第一条私聊在网关就绪前到达。扫码方式会在本机生成测试任务并模拟确认，无须真的扫码或跳转。
- 使用 JDK 上的测试任务覆盖公共业务代码。HTTP 和 WebSocket 集成用例只访问本机回环服务器。Android 系统密钥、通知和界面还需用设备验证。见 [验证记录](docs/验证记录.md)。
- 双端协议测试需设置 `ROOST_LINK_TEST_NODE` 为 Node.js 24 可执行文件的完整路径，`ROOST_LINK_TEST_PEER` 为配套桌面源码中 `upstream/dsh-roost/test/fixtures/memory-link-peer.mjs` 的完整路径，再执行 `.\gradlew.bat :app:testDebugUnitTest --rerun-tasks`。此项使用回环接口、临时证书和虚构会话。未提供这两个变量时会跳过该项。
- 默认测试会校验内置目录和 9 份原文。需复核本次随包目录的全部 349 份原文时，把环境变量 `ROOST_PERSONA_CHECKOUT` 指向[对应版本](https://github.com/roost-qq/dsh-roost-personas/tree/4cc4b538528c5e5ff765b2c63c85c88c7ffcb6d9)的本地仓库根目录，执行 `.\gradlew.bat :app:testDebugUnitTest --rerun-tasks`。测试本身不会下载仓库。

- 插件测试直接运行 APK 内采用的 JavaScript 文件。可选设置 `ROOST_PLUGIN_CHECKOUT` 为[插件仓库固定版本](https://github.com/roost-qq/qq-bot-roost-plugins/tree/4aad6d5348d596c27cf2dadc102641c8e5313a07)的本地根目录，附加核对 11 份原版源码。演练包在重连后按启动时已开启的插件追加模拟指令，每条重复投递一次来检查去重。知识库演练请填入含 `roost` 的示例资料。

## 签名与升级

在 Android Studio 选择 Generate Signed App Bundle or APK 并使用自己的签名，或用 Build Tools 的 `apksigner sign` 交互输入凭据。要覆盖同一安装，需沿用同一应用 ID 与原签名密钥，并在发布下个版本时增加 versionCode。请离线单独保管原密钥和恢复所需资料。源码不含密钥。

在 Windows 上使用 PowerShell 7，运行以下脚本可检查本次签名包的包名、版本、权限清单、调试标记、DEX、对齐和证书。请把参数中的 APK 路径换为实际位置。下方指纹为这次内测的公开签名证书摘要，使用其他签名时按需替换。文件校验值见交付目录内的 SHA256SUMS.txt。

```powershell
.\scripts\Verify-Apk.ps1 -Apk .\roost-android-0.1.0-alpha.9-universal.apk -ExpectedCertificate 5fecdd27a774b66037cbbf76d48e770119492163af225625a6c4ee09d9cb9ce4
```

可运行 `./scripts/New-SourceArchive.ps1 -Destination ./Roost-Android-source.zip` 将工程输入文件按清单打包，并逐项校验 ZIP 内的 SHA-256。输出文件名需要尚未被占用。归档不包含本机密钥、测试截图、构建输出和开发缓存。

## 冷启动回归

用 Windows PowerShell 7 和独立的 Android SDK 测试模拟器。AVD 名称应为 Roost 加 API 级别，例如 `Roost35`。在该模拟器安装待测的签名 APK 后执行以下命令，并按实际设备修改序列号、ADB 服务端口和本地文件路径。测试会反复停止并重启该应用，请只在没有真实凭据的专用模拟器上运行。

```powershell
.\scripts\Test-ColdLaunch.ps1 -Serial emulator-5578 -AdbPort 5068 -Apk .\roost-android-0.1.0-alpha.9-universal.apk -Runs 3 -Page Wizard
```

未配置时使用 `-Page Wizard`，已保存合成配置时使用 `-Page Home`。脚本比对设备内与本地的 APK 摘要，每轮检查新进程、前台 Activity、目标页面的可见控件和独立崩溃缓冲区。旧版本即使已经崩溃，启动命令也可能返回成功。脚本不会清数据、填写凭据或打印完整窗口内容。

## 代码索引

生产代码位于 `app/src/main/kotlin/io/github/roostqq/mobile`。

| 文件 | 职责 |
| --- | --- |
| MainActivity、Wizard、Pages、Ui、GroveView | 首次接入、工作台、设置、会话与明暗主题 |
| Personas、PersonaLibrary、PersonaScreen、PersonaPreview | 官方目录与正文校验、缓存、搜索、预览和切换人设 |
| Config、Binding、Http | 本机参数校验，QQ 授权任务，HTTPS 请求与超时 |
| BotService、Gateway、Protocol | 前台通知，网络变更，网关心跳、恢复与事件过滤 |
| QqApi、ModelApi、ReplyPump | 凭据缓存、模型与固定文案、限流和按会话排序 |
| RoostApp、Ledger、Vault | 任务生命周期、去重、统计、加密存储与清理 |
| ComputerScreen、LinkScannerActivity、LinkCoordinator、LinkTransport、MemoryLink、LinkedPersona | 配对、扫码、手动和自动同步、局域网 TLS 传输、记忆范围、默认人格与离线更改 |
| PluginScreen、PluginHost、PluginCommands、PluginEngine | 统一插件列表、按会话管理、命令分派和本地 JavaScript 运行环境 |
| app/src/debug | 仅用于隔离演练的 LabApp 和权限清单 |
| app/src/test | 断言协议、接口、存储、并发与重连行为的本机测试 |

## 数据边界

- 电脑联动仅连接用户配对的局域网地址，使用 TLS 1.3 和设备证书绑定。联动副本独立加密保存。选择在线模型且开启关联上下文时，相关记忆会随请求发给模型服务商。配对、清理及设备切换请见[电脑联动](docs/电脑联动.md)。
- AppSecret 仅发往 QQ 官方换取短期凭据。模型 API Key 只发往所选模型接口。正式包不允许明文 HTTP，不跟随服务端重定向，不把远端返回的原始错误正文显示为提示。
- 默认会在私有目录保存最近 120 次收发。启用关联上下文时仅取同一会话、同一人设版本最近 30 分钟内最多 5 轮成功对话。切换人设会保留旧会话及防重复记录。关闭会话保存会清空已有文字并停用上下文，统计、消息摘要及限流所需时间仍会保留。去重保留最多 1024 条摘要，新消息到达时过滤超过 24 小时的记录。
- 使用 Android Keystore 的 AES-256-GCM 和原子文件，排除系统备份。密钥和会话页限制截图，系统键盘、剪贴板和已登录的第三方应用仍需用户自行信任。不会索取通讯录、相册、无障碍、短信、通知读取或个人 QQ 密码。
- 超过时限或频率上限的消息会跳过。发送后失去回执时不自动重发，以减少重复回复和重复费用。平台审核不能视为送达。手机与网络都无法保证永久在线。

[第三方声明](THIRD_PARTY_NOTICES.md) 记载桌面来源、Android 依赖及相应许可文本。

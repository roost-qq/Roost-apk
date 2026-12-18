# Roost Android 第三方声明

本次移植以 [Roost Desktop](https://github.com/roost-qq/Roost-Desktop) 提交 `76b0effde3e70eb4f15c4f3c1f5be3099eb9b1f4` 的本地快照为参考。Android 实现使用原生 Kotlin，未将 Node、Electron 或桌面插件宿主打入 APK。本说明不另行决定整个项目的许可证，相关组件和改编部分的许可义务继续适用。

## 桌面来源

| 组件 | 使用范围 | 许可 |
| --- | --- | --- |
| [qq-bot-roost](https://github.com/roost-qq/qq-bot-roost) 1.2.7 | 参考 ts-src 下的 token、gateway、api、message 和 qq/qrlogin，将接入、扫码解密、消息路由和被动回复协议移植到 Kotlin | [AGPL-3.0-only](LICENSES/AGPL-3.0.txt) |
| [dsh-roost](https://github.com/roost-qq/dsh-roost) 1.4.13 | 接入及会话处理行为参考。Android 版自行实现本机存储、按成员隔离及后台运行 | [AGPL-3.0-only](LICENSES/AGPL-3.0.txt) |
| [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 0.2.3-alpha.3 及本地桌面集成 | 本地快照中 apps/desktop/scripts/prepare-roost-brand.mjs 与 apps/desktop/src/roost-artwork.ts 的 Roost 鸟与枝头场景，在 Android 以矢量资源和原生画布重绘 | [MIT](LICENSES/DeepSeek-MIT.txt)，Copyright (c) 2026 DeepSeek。Roost 品牌标识另受相应权利人约束 |

## Roost 人设库

Android 版采用 [dsh-roost 的人设源配置](https://github.com/roost-qq/dsh-roost/blob/facf25c6666f2d84011eea7c912dc24e7f01dcca/ts-src/persona-repo.ts)。目录及 9 份内置 Markdown 来自 [roost-qq/dsh-roost-personas](https://github.com/roost-qq/dsh-roost-personas/tree/4cc4b538528c5e5ff765b2c63c85c88c7ffcb6d9)，Copyright (c) 2026 tdcq9594，按 [MIT 许可](LICENSES/Roost-Personas-MIT.txt)分发。应用的 `persona_seed.json` 包含原文、来源版本和许可全文。

人设库会按需访问该项目的 GitHub 或 Gitee 分发源，供用户选择其他公开人设。各作者及相关权利人保留相应权利。

## Roost 手机插件

本版随包附带 [qq-bot-roost-plugins 4aad6d5](https://github.com/roost-qq/qq-bot-roost-plugins/tree/4aad6d5348d596c27cf2dadc102641c8e5313a07) 中的回声、掷骰子、演示扩展入口，以及本地知识库、rp 人设、专属人设的部分模块，按上游 [AGPL-3.0-only](LICENSES/AGPL-3.0.txt) 许可分发。原始文件存放在 `app/src/main/assets/plugins/official`，对应源码包包含这些文件和适配程序。手机端适配工作于 2026 年 12 月 19 日完成，使用独立的命令分发、内存接口和原生 UI。上游文件与适配范围见[兼容性记录](docs/插件兼容性.md)。

[QuickJS](https://github.com/bellard/quickjs) 和 [c-vector](https://github.com/eteran/c-vector) 的版权及 [MIT 许可全文](LICENSES/QuickJS-MIT.txt) 随源码和 APK 分发。

## Android 运行依赖

下列组件按本次 releaseRuntimeClasspath 解析，适用 [Apache License 2.0](LICENSES/Apache-2.0.txt)。各项目的著作权归原作者所有。

- [Kotlin Stdlib](https://github.com/JetBrains/kotlin) 2.4.21 和 [JetBrains Annotations](https://github.com/JetBrains/java-annotations) 23.0.0
- [QuickJS-KT](https://github.com/dokar3/quickjs-kt) 1.1.4 和 [Kotlin Coroutines Core](https://github.com/Kotlin/kotlinx.coroutines) 1.11.0，用于运行随包插件
- [OkHttp Android](https://github.com/square/okhttp) 5.5.1 和 [Okio JVM](https://github.com/square/okio) 3.18.1，用于网络与数据流
- [AndroidX](https://developer.android.com/jetpack/androidx) Annotation 1.10.0、Startup Runtime 1.2.0、Tracing 1.0.0
- [ZXing Core](https://github.com/zxing/zxing) 3.5.4，用于生成授权二维码

本工程使用 [Gradle Wrapper](https://github.com/gradle/gradle) 9.6.0 和 Android Gradle Plugin 9.4.0 构建。JUnit 4.13.2、JSON-java 20250517 和 MockWebServer 5.5.1 仅用于 JVM 测试。源码不包含 Gradle 下载缓存或 Android 系统镜像。

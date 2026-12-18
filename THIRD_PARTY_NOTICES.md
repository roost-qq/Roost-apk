# Roost Android 第三方声明

本次移植以 [Roost Desktop](https://github.com/roost-qq/Roost-Desktop) 提交 `76b0effde3e70eb4f15c4f3c1f5be3099eb9b1f4` 的本地快照为参考。Android 实现使用原生 Kotlin，未将 Node、Electron 或桌面插件宿主打入 APK。本说明不另行决定整个项目的许可证，相关组件和改编部分的许可义务继续适用。

## 桌面来源

| 组件 | 使用范围 | 许可 |
| --- | --- | --- |
| [qq-bot-roost](https://github.com/roost-qq/qq-bot-roost) 1.2.7 | 参考 ts-src 下的 token、gateway、api、message 和 qq/qrlogin，将接入、扫码解密、消息路由和被动回复协议移植到 Kotlin | [AGPL-3.0-only](LICENSES/AGPL-3.0.txt) |
| [dsh-roost](https://github.com/roost-qq/dsh-roost) 1.4.13 | 接入及会话处理行为参考。Android 版自行实现本机存储、按成员隔离及后台运行 | [AGPL-3.0-only](LICENSES/AGPL-3.0.txt) |
| [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 0.2.3-alpha.3 及本地桌面集成 | 本地快照中 apps/desktop/scripts/prepare-roost-brand.mjs 与 apps/desktop/src/roost-artwork.ts 的 Roost 鸟与枝头场景，在 Android 以矢量资源和原生画布重绘 | [MIT](LICENSES/DeepSeek-MIT.txt)，Copyright (c) 2026 DeepSeek。Roost 品牌标识另受相应权利人约束 |

## Android 运行依赖

下列组件按本次 releaseRuntimeClasspath 解析，适用 [Apache License 2.0](LICENSES/Apache-2.0.txt)。各项目的著作权归原作者所有。

- [Kotlin Stdlib](https://github.com/JetBrains/kotlin) 2.2.21 和 [JetBrains Annotations](https://github.com/JetBrains/java-annotations) 13.0
- [OkHttp Android](https://github.com/square/okhttp) 5.5.1 和 [Okio JVM](https://github.com/square/okio) 3.18.1，用于网络与数据流
- [AndroidX](https://developer.android.com/jetpack/androidx) Annotation 1.10.0、Startup Runtime 1.2.0、Tracing 1.0.0
- [ZXing Core](https://github.com/zxing/zxing) 3.5.4，用于生成授权二维码

本工程使用 [Gradle Wrapper](https://github.com/gradle/gradle) 9.6.0 和 Android Gradle Plugin 9.4.0 构建。JUnit 4.13.2、JSON-java 20250517 和 MockWebServer 5.5.1 仅用于 JVM 测试。源码不包含 Gradle 下载缓存或 Android 系统镜像。

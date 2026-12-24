# 第三方组件与许可声明

发票盒子（以下简称“本项目”）的客户端代码以 MIT License 开源（见 [LICENSE](LICENSE)）。本项目在构建与运行过程中使用了以下第三方组件，其版权与许可归各自作者所有。

本文件仅用于汇总说明，不替代各组件随包附带的完整许可证文本；如本文件与上游许可证存在差异，以上游许可证原文为准。

## 直接依赖（运行时随 APK 分发）

| 组件 | 版本（锁定） | 许可证 / 条款 | 用途 |
| --- | --- | --- | --- |
| Kotlin / kotlinx 标准库 | 2.4.0 | Apache-2.0 | 语言运行时 |
| Jetpack Compose（BOM 2024.12.01：ui / foundation / material3 / material-icons-core） | 随 BOM | Apache-2.0 | 声明式 UI |
| AndroidX Activity Compose / Core KTX / Lifecycle | 1.9.3 / 1.15.0 / 2.8.7 | Apache-2.0 | Android 基础与生命周期 |
| AndroidX WorkManager（work-runtime） | 2.10.0 | Apache-2.0 | 邮箱后台周期同步 |
| Google ML Kit 中文文字识别（text-recognition-chinese） | 16.0.1 | Google APIs Terms of Service / ML Kit Terms（AAR 自带部分 Android 开源组件为 Apache-2.0） | 中文 OCR 发票识别 |
| PDFBox-Android（com.tom-roush:pdfbox-android） | 2.0.27.0 | Apache-2.0 | PDF 文本提取、渲染、合并与盖印 |
| JavaMail for Android（com.sun.mail:android-mail） | 1.6.7 | EDL 1.0 / EPL-2.0 OR GPL-2.0 WITH Classpath-exception-2.0（以 POM 与源文件为准） | 邮件 MIME 解析 |
| JavaMail Activation（com.sun.mail:android-activation） | 1.6.7 | EDL 1.0 / EPL-2.0 OR GPL-2.0 WITH Classpath-exception-2.0 | 邮件 MIME 处理（JavaMail 依赖） |

## 传递依赖说明

- PDFBox-Android 会带入 Bouncy Castle 等传递依赖，以及 `org.bouncycastle` 相关类；其许可证（Bouncy Castle License，MIT 风格）随 AAR/POM 提供。
- JavaMail/Activation 带入 `mailcap` 资源与相关声明，打包时已按需保留。
- AndroidX 组件会带入 `androidx.collection`、`androidx.annotation`、`androidx.lifecycle` 等传递模块，均为 Apache-2.0。
- 完整依赖版本与传递关系以 Gradle 依赖树（`./gradlew :app:dependencies --configuration arm64ReleaseRuntimeClasspath`）为准。

## 开发与构建期依赖（不随 APK 分发）

- JUnit 4.13.2（EPL-1.0）
- org.json 20240303（Public Domain / JSON License）
- Android Gradle Plugin 9.1.0、Kotlin Gradle Plugin 2.4.0、Gradle Wrapper（Apache-2.0 / 各自许可证）

## 兼容性说明

应用的本地安全存储兼容旧版 Flutter `flutter_secure_storage` 10.3.1（BSD-3-Clause）写入的会话格式；相关算法标记与格式约定参考其实现。旧版 Flutter、Dart、pdfrx/pdfium、Syncfusion 及 Flutter 插件已随原生迁移移除，不再随 APK 分发。

## 第三方服务说明

- **Google ML Kit**：中文文字识别由 Google ML Kit SDK 提供。使用该 SDK 需遵守 Google APIs Terms of Service 与 ML Kit Terms of Service；SDK 可能在设备上使用 Google Play 服务组件。
- **GitHub Releases / GitHub API**：应用内“检查更新”会访问 GitHub API 与 GitHub Releases 获取版本信息与 APK。
- **第三方 GitHub 加速线路**：应用在下载更新前会探测并跳转至第三方加速服务（如 `ghfast.top`、`gh-proxy.org` 相关线路）或 GitHub 直连；这些服务与项目作者无关，其可用性与隐私政策由各自运营方负责。
- **收票邮箱与发票下载链接**：收票邮件经 Cloudflare Email Routing 进入作者运营的服务端并临时暂存（默认 7 天，到期自动清理），App 通过 HTTPS 拉取；正文中的发票下载链接仅在由你主动点击时访问。
- **账号与订阅服务**：客户端内登录、注册、激活码/订阅展示与邮箱设置等页面属于开源客户端代码；对应的认证、订阅权益判定与邮件收信服务由项目作者独立运营，服务端与 Worker 代码不包含在本仓库中，其使用受服务端实际规则约束。

## 免责声明

本项目按“现状”提供，不附带任何明示或默示担保。第三方组件及其许可证由各自权利人维护；如权利人认为本声明有遗漏或不当之处，可通过仓库 Issue 联系更正。

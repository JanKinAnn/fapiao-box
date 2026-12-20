# 第三方组件与许可声明

发票盒子（以下简称“本项目”）的客户端代码以 MIT License 开源（见 [LICENSE](LICENSE)）。本项目在构建与运行过程中使用了以下第三方组件，其版权与许可归各自作者所有。

本文件仅用于汇总说明，不替代各组件随包附带的完整许可证文本；如本文件与上游许可证存在差异，以上游许可证原文为准。

## 直接依赖（运行时随 APK 分发）

| 组件 | 版本（锁定） | 许可证 / 条款 | 用途 |
| --- | --- | --- | --- |
| Flutter SDK / Dart SDK | Flutter 3.47.0 / Dart 3.13.0 | BSD-3-Clause | 跨平台 UI 与运行时 |
| cupertino_icons | 1.0.9 | MIT | iOS 风格图标字体 |
| google_mlkit_text_recognition | 0.16.0 | MIT（插件代码）；底层 Google ML Kit SDK 适用 Google APIs Terms of Service 与 ML Kit Terms | 中文 OCR 发票识别 |
| pdfrx | 2.4.7 | MIT（pdfrx、pdfrx_engine、pdfium_dart、pdfium_flutter） | PDF 预览与文本提取 |
| pdfium | 随 pdfrx 构建产物下载 | BSD-3-Clause | PDF 渲染引擎 |
| syncfusion_flutter_pdf | 33.2.13 | Syncfusion® License（Essential Studio；符合条件的个人/小企业可使用 Community License，商业使用需遵循 Syncfusion 条款） | PDF 合并、盖印与保存 |
| syncfusion_flutter_core | 33.2.15 | Syncfusion® License | Syncfusion 基础库 |
| file_picker | 10.3.10 | MIT | 文件选择 |
| image_picker | 1.2.3 | BSD-3-Clause | 拍照 / 相册选图 |
| sqflite | 2.4.3 | BSD-2-Clause | 本地 SQLite 数据库 |
| url_launcher | 6.3.2 | BSD-3-Clause | 调用外部浏览器打开链接 |
| path | 1.9.1 | BSD-3-Clause | 路径处理 |
| path_provider | 2.1.6 | BSD-3-Clause | 应用私有目录 |
| share_plus | 12.0.2 | BSD-3-Clause | 系统分享 |
| google_fonts | 8.2.1 | Apache-2.0 | 字体加载支持（应用内置 NotoSansSC 字体；该包在调用未打包字体时可能访问 Google Fonts 网络服务） |
| flutter_animate | 4.5.2 | BSD-3-Clause | 动效 |
| intl | 0.20.3 | BSD-3-Clause | 国际化与日期格式 |
| uuid | 4.6.0 | MIT | UUID 生成 |
| enough_mail | 2.1.7 | MPL-2.0 | IMAP 收件 |
| enough_convert | 1.6.0 | MPL-2.0 | 字符集转换（enough_mail 依赖） |
| dbus | 0.7.14 | MPL-2.0 | 桌面平台依赖链（enough_mail 相关） |
| archive | 4.0.9 | MIT | ZIP 解压（12306 发票压缩包） |
| flutter_secure_storage | 10.3.1 | BSD-3-Clause | 系统安全存储（令牌与邮箱授权码） |
| workmanager | 0.10.7 | MIT | 后台任务（邮箱同步） |
| dio | 5.11.0 | MIT | HTTP 客户端 |
| package_info_plus | 8.3.1 | BSD-3-Clause | 读取应用版本号 / 构建号 |
| crypto | 3.0.7 | BSD-3-Clause | SHA-256（注册人机验证 PoW） |

## 开发与构建期依赖（不随 APK 分发）

- `flutter_test`、`integration_test`、`flutter_lints`（BSD-3-Clause）
- `sqflite_common_ffi`（BSD-2-Clause 及其传递依赖，如 `sqlite3`）
- `path_provider_platform_interface`（BSD-3-Clause）

完整依赖版本与传递关系以 `pubspec.lock` 为准；各 Dart/Flutter 包在 pub.dev 与本地 pub cache 中均附带原始 LICENSE 文件。

## 字体

`assets/fonts/NotoSansSC-Subset.ttf` 为 Noto Sans CJK 字体的子集文件。该字体文件内部标识为 `NotoSansCJKjp-Regular`，版权归 Adobe（2014–2021）所有，以 **SIL Open Font License 1.1** 发布。SIL OFL 1.1 允许免费使用、研究、修改与再分发，修改后的字体需遵循 OFL 对保留字体名称等要求。

## 第三方服务说明

- **Google ML Kit**：中文文字识别由 Google ML Kit SDK 提供。使用该 SDK 需遵守 Google APIs Terms of Service 与 ML Kit Terms of Service；SDK 可能在设备上使用 Google Play 服务组件。
- **GitHub Releases / GitHub API**：应用内“检查更新”会访问 GitHub API 与 GitHub Releases 获取版本信息与 APK。
- **第三方 GitHub 加速线路**：应用在下载更新前会探测并跳转至第三方加速服务（如 `ghfast.top`、`gh-proxy.org` 相关线路）或 GitHub 直连；这些服务与项目作者无关，其可用性与隐私政策由各自运营方负责。
- **IMAP 邮箱与发票下载链接**：仅在你配置或登录后访问你指定的邮件服务与发票下载地址。
- **账号与订阅服务**：客户端内登录、注册、激活码/订阅展示与邮箱设置等页面属于开源客户端代码；对应的认证、订阅权益判定与邮局服务由项目作者独立运营，服务端与邮局端代码不包含在本仓库中，其使用受服务端实际规则约束。

## 免责声明

本项目按“现状”提供，不附带任何明示或默示担保。第三方组件及其许可证由各自权利人维护；如权利人认为本声明有遗漏或不当之处，可通过仓库 Issue 联系更正。
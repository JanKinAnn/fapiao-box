# 发票盒子 Flutter → Kotlin 原生迁移计划（待审阅）

| 项 | 内容 |
|---|---|
| 仓库 | `/home/tyco/fapiao/fapiao-box`（origin：`git@github.com:JanKinAnn/fapiao-box.git`） |
| 代码基线 | `main` @ `aeac2e6`（tag `v1.1.1`，`pubspec.yaml` 版本 `1.1.1+12`） |
| 当前状态 | 仅新增本计划文件；**未创建分支、未改任何项目代码、未提交** |
| 拟定分支 | `feat/kotlin-native`（从 `aeac2e6` 拉出；全部改造只在此分支，验收通过后再合并 `main`） |
| 目标版本 | 暂定 `v1.2.0`（`1.2.0+13` → arm64 `versionCode=2013`、x86_64 `versionCode=4013`），发布前以版本评审结果为准 |
| 技术路线 | Kotlin + Jetpack Compose（Material 3）+ Navigation Compose，单 Activity；沿用 `android/` 作为 Gradle 工程根 |
| 体积验收 | 签名后的 arm64-v8a release APK **≤ 24,000,000 字节**，x86_64 ≤ 26,000,000 字节。18–22 MB 只是预算区间，现有 1.0.8 的 50.28 MB / 52.49 MB 记录需在 M0 复核 |

> 本计划依据 v1.1.1 真实源码逐文件核对编写。文中“规范来源 `lib/xxx.dart`”表示迁移时以该 Dart 文件为行为基准。

### 审阅结论与必须修订项

本仓库当前仍是 Flutter 工程。`android/app/build.gradle.kts` 仍应用 Flutter Gradle 插件，`MainActivity.kt` 仍继承 `FlutterActivity` 并通过 `MethodChannel` 实现分享，发布工作流仍读取 `pubspec.yaml`，根工程还把 Gradle 输出重定向到仓库根目录的 `build/`。因此原计划的技术方向可行，但不能直接按“沿用现有 Android 工程”的表述实施。

本次修订将以下内容列为前置门禁。M0 必须先移除 Flutter Gradle 集成和根工程输出重定向，M1 必须用真实 v1.1.1 安装数据验证数据库和安全存储兼容，M3 必须用真实票据验证 PDF 文本顺序和缺字渲染，M7 必须同步改造 `android-release.yml`、`scripts/check-public-repo.sh` 和 `scripts/sync-release-metadata.sh`。体积预测只作为预算，最终以签名 release APK 的字节数为准。

---

## 1. 目标与验收口径

### 1.1 体积目标
- arm64-v8a release APK 从 M0 重打包基线降到 **≤ 24,000,000 字节**，18–22 MB 仅用于排期和依赖取舍。
- x86_64 从 M0 重打包基线降到 ≤ 26,000,000 字节。
- 体积构成基线（1.0.8 arm64 实测，1.1.1 量级一致，M0 会重新打包 1.1.1 记录正式基线）：

> 上表中的分项数字来自旧版构建记录，当前 checkout 没有可复核的 1.1.1 release APK。它们不能直接作为 1.1.1 基线或迁移后预算。M0 要在同一构建机、同一签名策略下重打包并保存 `apkanalyzer` 结果。

| 组成 | 大小 | 迁移后 |
|---|---:|---|
| `libflutter.so` | 11.20 MB | 0 |
| `libapp.so`（Flutter 框架 + Dart 包 + 业务代码） | 9.19 MB | 0（变成 Kotlin dex 中的业务代码） |
| `libdartjni.so` | 0.13 MB | 0 |
| `libmlkit_google_ocr_pipeline.so` | 10.55 MB | 10.55 MB（保留） |
| ML Kit OCR 模型资源 | 1.84 MB | 1.84 MB（保留） |
| `libpdfium.so` | 6.09 MB | 0（换 PDFBox-Android 纯 Java 实现，+约 1–3 MB dex） |
| `classes*.dex` | 5.25 MB | 约 2.5–4 MB（刷新 R8 开启；Compose 已含在内） |
| `NotoSansSC-Subset.ttf` | 4.94 MB | 0（若 PDFBox 渲染需字体回退，再缩到只覆盖 12306 实际用字的子集，目标 < 0.5 MB） |
| 其他资源/清单/图标 | 约 1.0 MB | 约 0.5–0.8 MB |

### 1.2 功能等价范围（必须逐项通过）
1. 项目管理：商务/日常两个 Tab、新建、编辑前确认信息、删除、报销打勾、搜索、年度/项目合计金额（`money` 口径见 `db_service.dart#yearTotal`、`listProjects`）。
2. 费用管理：6 类费用（transport/taxi/courier/hotel/food/other）、3 种来源（pdfInvoice/paperInvoice/manual）、多文件附件（发票、明细、额外附件）、支付凭证多单号/多金额、起止日期/车站/备注、合并附件与源文件恢复。
3. 发票识别：PDF 文本提取解析 + 中文 OCR + 扫描件 OCR 兜底 + 交叉验证冲突弹窗；图片/PDF 导入、拍照；明细附件（滴滴/货拉拉/顺丰等）与发票自动配对；支付凭证拍照识别（含版面坐标找单号）与手输；差额处理（补拍/加备注）。
4. PDF 导出：将项目全部费用按费用分组渲染排版到 A4（横竖自适应、4 边距、盖印支付单号/金额/备注），三种盖印模式（invoiceBottom / detailOnly / invoiceCorner），导出缓存、进度、合并预览、系统分享。
5. 邮箱收件：服务端下发 IMAP 凭据（不再支持自定义 IMAP）、同步历史邮件（每批最多 50 封）、附件保存（含 zip 一层嵌套解压、魔数识别）、正文发票链接提取、非发票 PDF 丢弃、邮件列表/导入/删除、30 分钟周期后台同步。
6. 账号与权益：注册（SHA-256 PoW 人机验证）、登录、退出、强制改密、会话自动刷新（single-flight）与失效清理、激活码、套餐/权益展示、自定义邮箱前缀（4 位）/恢复、邮箱前缀配额、注销账号、邮箱设置页、账号与权益页。
7. 更新：检查更新（GitHub API → 官网 latest.json → Releases 跳转兜底）、24h 自动检查节流、新版本提示、下载线路探测（ghfast.top/gh-proxy 镜像 + GitHub 直连，Range 探测校验 `PK` 头）、拉起系统浏览器下载/复制链接、`update_state.json` 持久化。
8. 系统集成：接收其他 App 分享的 PDF/图片（SINGLE/MULTIPLE，上限 50 个、单文件 64 MB，按 MIME/文件名猜扩展名），分享导出 PDF（FileProvider + 系统分享面板，固定 `application/pdf`），文件选择/拍照。
9. 本地数据：SQLite v11 全部表与读写语义、发票/导出/邮箱附件文件、导出缓存、旧会话与凭据安全存储。

### 1.3 升级兼容（覆盖安装 Flutter v1.1.1 → 原生 v1.2.0 不丢数据）
- 同 `applicationId = com.tyco.fapiao_box`、同 release 签名；`versionCode` 继续 `2000 + buildNumber`（arm64）/ `4000 + buildNumber`（x86_64），`v1.2.0+13` → `2013` / `4013`（旧版为 `2012` / `4012`）。
- 覆盖安装后必须保留：SQLite 全部数据；`app_flutter/` 下所有发票/导出/邮件附件；`files/export_cache/`；`files/update_state.json`；登录会话（优先解密旧 flutter_secure_storage；解密失败才退回登录页）；旧 WorkManager 周期任务被接管且不崩溃。

### 1.4 发布链兼容
- GitHub Actions 继续保持现有 APK、`SHA256SUMS.txt`、`release-probe.png` 资产命名和 `vX.Y.Z` tag 规则。`metadata.json` 当前仅由 CI 生成并随 workflow artifact 上传，GitHub Release 不包含该文件。`scripts/sync-release-metadata.sh` 必须修改版本读取方式，见第 7.3 节。
- `scripts/check-public-repo.sh` 继续通过（仅按第 7.4 节调整“必须文件”列表）。

### 1.5 非目标
- 不做 iOS/桌面；不改后端 API、协议与错误码；不新增云 OCR；不改数据库 schema（保持 v11）；不引入 Hilt/Koin/Retrofit/Room/kotlinx.serialization/OkHttp 等可省略的库；不重做视觉设计（Material 3 默认组件观感差异可接受）。

---

## 2. 分支与仓库策略

### 2.1 审阅前
- 只在仓库根目录新增本文件（未跟踪）；不改任何代码、不 `git add`、不建分支、不提交。

### 2.2 审阅通过后
1. `git switch -c feat/kotlin-native`（基于 `aeac2e6`）。
2. 全部改造提交在该分支；**不直接改 `main`**。`main` 与 tag `v1.1.1` 保留完整 Flutter 源码作为行为对照与回滚点。
3. 每个里程碑单独提交（可编译 + 对应测试通过 + 可装）。里程碑提交信息建议：`m0: native gradle skeleton`, `m1: data layer + legacy compat`, … `m7: cutover to native + ci`。
4. 切换采用一次性分支合并：全部验收通过后 `git switch main && git merge --no-ff feat/kotlin-native`，打 tag `v1.2.0` 触发 Release workflow。合并前任何失败都不影响 `main`。
5. 风险隔离：不并行维护两套生产代码；Flutter 代码只在分支 M0–M6 期间作为“参考源码”留在分支工作区，M7 一次性删除。

### 2.3 目录布局决定
- **保留 `android/` 作为 Gradle 工程根**（`android/settings.gradle.kts`、`android/app/build.gradle.kts`、`android/app/src/main/kotlin/com/tyco/fapiao_box/...` 原路径不变），Gradle 9.3.1 / AGP 9.1.0 / Kotlin 2.4.0 / JVM 17 沿用现有版本。
- 原因：`android/key.properties`、`android/local.properties`、CI 写 key.properties 的路径、`check-public-repo.sh` 的必含文件路径、`.gitignore` 规则全部无需改路径；`android/` 只是不再是 Flutter 的宿主目录。
- 本地构建命令改为 `cd android && ./gradlew assembleArm64Release`（README 同步更新）。

### 2.4 分支最终文件变更总览（M7 完成时）

| 操作 | 路径 |
|---|---|
| 删除 | `lib/`、`pubspec.yaml`、`pubspec.lock`、`.metadata`、`analysis_options.yaml`、`.flutter-plugins-dependencies`、`assets/fonts/NotoSansSC-Subset.ttf` |
| 保留/修改 | `android/`（改为纯 Android 工程）、`assets/release-probe.png`、`scripts/`、`.github/workflows/`、`README.md`、`LICENSE`、`THIRD_PARTY_NOTICES.md`、`.gitignore`、`icon.png` |
| 新增 | `android/version.properties`、`android/app/src/main/kotlin/com/tyco/fapiao_box/**`、`android/app/src/test/**`、`android/app/src/androidTest/**` |
| 不入库 | 本计划文件（除非另行确认）；`test/`、`docs/`、`发票样例/` 等仍按 `.gitignore` |

---

## 3. 代码现状基线（v1.1.1 @ aeac2e6）

### 3.1 源码规模：34 个 Dart 文件，12,672 行（另有 1 个 5.9 MB 字体资源）

| 目录 | 文件数 | 行数 | 文件（行数） |
|---|---:|---:|---|
| `lib/pages` | 12 | 6,301 | add_expense 1676、home 1123、mail_settings 852、project_detail 785、account_benefits 511、mail_inbox 484、login 291、change_password 153、new_project 128、attachment_preview 128、activate 127、purchase_prompt 43 |
| `lib/services` | 15 | 5,043 | invoice_parser 954、pdf_service 771、update_service 744、db_service 479、api_client 392、mail_service 383、token_store 268、import_flow 267、auth_service 236、ocr_service 121、export_cache_service 101、file_service 92、captcha_service 90、pdf_font_fix 84、share_intent_service 61 |
| `lib/models` | 2 | 580 | user_state 325、models 255 |
| `lib/widgets` | 1 | 427 | widgets 427 |
| `lib/` 根 + `config/` | 4 | 321 | main 201、theme 90、app_localization 18、api_config 12 |
| 合计 | **34** | **12,672** | |

- 旧测试不在公开仓库：本机 `/home/tyco/fapiao/old/发票盒子/test/` 有 34 个 Dart 测试文件，`/home/tyco/fapiao/old/发票盒子/发票样例/` 当前有 27 个文件，其中包含 14 个票据 PDF 和 4 个支付凭证图片，其余为 Windows 标记文件。它们只能作为本地回归基准，不入库。M2/M3 的样例数量以实际清理后的文件清单为准，不再写死为 19 份。
- 未使用的 pubspec 依赖：`google_fonts`、`cupertino_icons`（全库 0 引用），直接删除。

### 3.2 现有依赖与实际引用（`pubspec.yaml` → `lib/` 实际 import）

| Dart 依赖 | 引用的 dart 文件数 | 说明 |
|---|---:|---|
| `flutter` / `flutter_localizations` | 34 / 1 | 全部 UI 与中文本地化 |
| `path_provider` | 6 | 私有目录 |
| `pdfrx` | 4 | PDF 渲染/文本提取/字体回退 |
| `path` | 4 | 路径拼接 |
| `flutter_animate` | 4 | 页面入场动画 |
| `url_launcher` | 2 | 打开外链/下载链接 |
| `flutter_secure_storage` | 2 | 会话 + 旧 IMAP 配置清理 |
| `enough_mail` | 2 | IMAP 收信/MIME 解析 |
| `crypto` | 2 | 注册 PoW SHA-256 |
| `workmanager` | 1（main.dart） | 30 分钟周期同步 |
| `google_mlkit_text_recognition` | 1 | 中文 OCR（`TextRecognitionScript.chinese`） |
| `syncfusion_flutter_pdf` | 1（pdf_service） | 仅用于新建 A4 PDF 并 `drawImage` 贴图/盖印（注释明确不用其模板/写字能力） |
| `sqflite` / `dio` / `archive` / `package_info_plus` / `share_plus` / `file_picker` / `image_picker` / `uuid` / `intl` | 各 1 | 见第 4.2 节替代 |
| `cupertino_icons`、`google_fonts` | 0 | 未使用 |

### 3.3 启动与运行时结构（`lib/main.dart`）
1. `DbService.instance.db` 打开 SQLite（v11）；`pdfrxFlutterInitialize()`；`MailService.clearLegacyConfig()` 删除旧 `mail_config` / `mail_last_uid`。
2. `Workmanager().initialize(mailSyncDispatcher)`；`registerPeriodicTask('mail_sync', 'mail_sync', frequency: 30min, ExistingPeriodicWorkPolicy.keep)`。
3. `AuthService.restoreLocal()`（只读本地安全存储，不联网）→ `runApp(TripExpenseApp)` → 异步 `AuthService.refreshUser()`。
4. 后台 isolate `mailSyncDispatcher`：不在则 `restoreLocal()` → `MailService.sync()`；`!retryable` 的场景返回成功避免系统退避。
5. `MAIL_DIAG` 编译开关的诊断日志（写 `app_flutter/diag_mail.txt`）为调试特性，原生版可不实现（或仅 debug 构建保留）。

---

## 4. 目标技术选型与模块映射

### 4.1 选型决定
- **Kotlin 2.4.0 + Jetpack Compose Material 3 + Navigation Compose**，单 Activity（`MainActivity`），`minSdk 24`、`compileSdk 36`、`targetSdk 36`（与 Flutter 3.47 当前实际值一致）。
- UI 暂选 Compose Material 3，原因是页面大量使用弹窗、底部弹层和状态驱动交互。Compose 的体积和版本兼容性必须在 M0 空壳中实测，不能把“+2～3 MB”视为已验证结论。若 arm64 release 超过 24 MB，先按依赖和 R8 规则逐项拆分体积，再决定是否局部改为 Views。
- 依赖策略：除“不可替代”的 SDK（ML Kit OCR、PDFBox-Android、JavaMail-Android、WorkManager、Compose/AndroidX）外，**只用 Android 平台自带能力**（`HttpURLConnection`、`org.json`、`SQLiteOpenHelper`、`MessageDigest`、`java.util.zip`、`PdfRenderer`/`android.graphics.pdf.PdfDocument`、`AndroidKeyStore`、`ActivityResult`、系统 Intent）。

### 4.2 依赖替换对照与体积影响

| Dart 侧 | 原生侧 | 预计 APK 影响 | 备注 |
|---|---|---|---|
| `google_mlkit_text_recognition ^0.16.0` | `com.google.mlkit:text-recognition-chinese:16.0.1`（与现 `android/app/build.gradle.kts` 已有依赖完全一致） | 不变：.so 10.55 + models 1.84 MB | API 一一对应：`TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())`、`InputImage.fromFilePath`、`Text.Line.boundingBox` |
| `pdfrx`（`libpdfium.so` 6.09 MB）+ `pdf_font_fix`（5.9 MB 字体） | 文本/渲染：**PDFBox-Android `com.tom-roush:pdfbox-android:2.0.27.0`（Apache-2.0）**；A4 合成：`android.graphics.pdf.PdfDocument` + `Canvas` | -6.09 MB .so；+约 1–3 MB dex；字体 0～0.5 MB | **最大风险点**，见 4.4.3 与 9 节决策门；M3 先做 spike |
| `syncfusion_flutter_pdf ^33.2.4` | `android.graphics.pdf.PdfDocument`（API 19+，系统自带） | 0（从 libapp 快照消失） | 现用法仅为 `PdfDocument + PdfBitmap.drawImage`，完全可替代，且去掉 Syncfusion 许可条目 |
| `enough_mail ^2.1.7` | 初始候选：`com.sun.mail:android-mail:1.6.7` + 同版本 `android-activation`；不是已经验证的替换 | 约 +1–1.5 MB dex，仅作预算 | Maven Central 有 1.6.7，包名仍以 `javax.mail` 为主。M5 先验证 IMAP UID/FETCH/BODY.PEEK、MIME 与 R8。实际许可按锁定产物 POM 和 LICENSE 审查，不套用旧 `javax.mail` 的 CDDL 结论，不假设用户已接受 |
| `archive ^4.0.7` | `java.util.zip.ZipInputStream` / `ZipFile` | 0 | zip 一层嵌套解压 |
| `sqflite` | `SQLiteOpenHelper`（android.database.sqlite） | 0 | 完全复用旧 DB 文件与 schema v11 |
| `dio ^5.9.0` | `HttpURLConnection` + `org.json` | 0 | 9 个端点，connect 10s / read 15s，手动 single-flight refresh |
| `flutter_secure_storage ^10.3.1` | 自写 `LegacySecureStore`（AndroidKeyStore + SharedPreferences 兼容旧格式，见 5.3） | 约 0（几十 KB） | 必须兼容解密旧数据 |
| `workmanager ^0.10.7` | `androidx.work:work-runtime-ktx`（CoroutineWorker） | 约 +0.5–1 MB dex | 同名周期任务接管 |
| `package_info_plus` | `BuildConfig.VERSION_NAME` + `versionCode` 反推 buildNumber | 0 | 见 7.2 |
| `share_plus` / `url_launcher` | 系统 `Intent.ACTION_SEND` chooser / `ACTION_VIEW` + `ClipboardManager` | 0 | 复用现有 `MainActivity` 分享逻辑（已是 Kotlin） |
| `file_picker` / `image_picker` | `ActivityResultContracts.OpenDocument`（PDF）、`PickVisualMedia`/`GetContent`（图片）、`ACTION_IMAGE_CAPTURE` + FileProvider 临时相机文件 | 0 | 不申请存储权限 |
| `uuid` | `java.util.UUID.randomUUID().toString()` | 0 | 文件命名规则不变 |
| `flutter_animate` / `intl` / `theme` / 本地化 | Compose 动画/`java.time`/自建 MaterialTheme；中文字符串直接写 Kotlin（同现状） | 0 | 系统 locale 若为中文，日期选择器自动中文 |

### 4.3 Kotlin 工程结构与文件职责（`android/app/src/main/kotlin/com/tyco/fapiao_box/`）

```
FapiaoApp.kt            Application：DB 初始化、会话恢复入口、WorkManager 调度/旧任务接管、通知渠道
MainActivity.kt         单 Activity：Compose NavHost、ACTION_SEND/SEND_MULTIPLE 接收、分享 chooser（移植现有代码）
share/ShareBus.kt       进程内待处理文件队列 + StateFlow 事件（替代 MethodChannel app/share_intent）

data/
  Models.kt             Project / Expense / enums（name 值与 DB 完全一致）+ JVM 纯函数
  UserState.kt          UserState / MailAccount / MailboxConfig / Entitlements / PrefixChangeQuota / Purchase（org.json 手工解析）
  DbHelper.kt           SQLiteOpenHelper v11：onCreate 同 SQL、onConfigure 开外键、onUpgrade 完整移植 v2→v11 与 migrateV9
  DbService.kt          与 Dart 同名方法（insertProject/listProjects/yearTotal/insertMail/existingMailUids/…）
  FileStore.kt          目录/命名规则（见 5.1），uuid、merged_ 前缀、isImagePath
  ExportCache.kt        files/export_cache/project_<id>.json 读写
  UpdateStateStore.kt   files/update_state.json 读写（lastCheckAt/lastPromptedVersion）
  LegacySecureStore.kt  flutter_secure_storage 10.3.1 兼容读写（见 5.3）
  TokenStore.kt         auth_session_v2 会话快照（accessToken/refreshToken/user），进程内 Mutex

auth/
  ApiClient.kt          HttpURLConnection、错误模型 AuthException(code,message,status)、RefreshOutcome
  AuthService.kt        StateFlow<UserState?>，restoreLocal/refreshUser/login/register/logout/updateUser/handleAuthError
  CaptchaService.kt     SHA-256 PoW（Dispatchers.Default，60s 超时）

invoice/
  InvoiceParser.kt      ParsedInvoice / PaymentVoucherInfo / 全部解析函数
  OcrService.kt         ML Kit 封装、凭证版面定位、PDF 扫描件识别

pdf/
  PdfService.kt         文本提取、渲染、灰度、A4 合成、盖印、角标排版、分组、后台合并
  PdfGeometry.kt        cornerStampRows / cornerImageScale / fitScale 纯函数（可单测）
  StampRenderer.kt      Canvas 渲染盖印文字 PNG（白底 3x）

mail/
  MailService.kt        IMAP 同步全流程（凭据解析、重试、UID 选择、附件/zip/链接、DB 写入）
  MailSyncWorker.kt     CoroutineWorker：restoreLocal → sync → Result.success/retry
  MimeUtils.kt          解包工具（可在单测用 .eml 样本覆盖）

update/
  UpdateService.kt      版本比较、三路元数据抓取、线路探测、下载链接路由、状态节流
  AppVersion.kt         BuildConfig → AppVersionInfo（name/buildNumber/display）

ui/
  theme/Theme.kt, Color.kt, Type.kt    对照 lib/theme.dart
  AppNav.kt             sealed 路由 + NavHost
  home/HomeScreen.kt + HomeViewModel.kt
  project/ProjectDetailScreen.kt, NewProjectScreen.kt, AttachmentPreviewScreen.kt
  expense/AddExpenseScreen.kt, VoucherSheets.kt, CompareSheet.kt, DatePickers.kt（最大页面）
  mail/MailInboxScreen.kt, MailSettingsScreen.kt, PrefixDialog.kt
  account/LoginScreen.kt, ActivateScreen.kt, ChangePasswordScreen.kt, AccountBenefitsScreen.kt, PurchasePromptDialog.kt
  widgets/Widgets.kt    MoneyText/CategoryAvatar/EmptyState/DateTile/PillTag/SummaryHeaderCard/Skeleton*/ReimbursedButton
  common/ImportFlow.kt  文件导入 + 选项目 + 发票/明细配对的 Compose 版协调器
```

### 4.4 行为规格要点（迁移时的“必须一致”清单）

#### 4.4.1 InvoiceParser（`lib/services/invoice_parser.dart`，954 行）
- 纯 Kotlin 实现，无 Android 依赖，JVM 单测全覆盖。
- `ParsedInvoice(title, vendor, amount, date, invoiceNo, category, dateFrom, dateTo, fromStation, toStation, trainNo, isDidi, isDetail, rideCount, notes)` 与 `PaymentVoucherInfo(no, noLabel, amount, date)` 字段保持一致。
- `parseEInvoice(fullText)`：按正则/行序适配增值税电子普票、铁路电子客票（出发站-车次-到达站/乘车日期/票价/退票费）、数电票、滴滴/顺丰/货拉拉明细/行程单；金额优先“大写金额后紧跟 ¥”，否则取全部 ¥ 最大值；开票日期两种格式；发票号码 8–20 位；销售方关键词及跳过行；`*服务类目*品名` 项目名；住宿入住/离店、晚数三种写法；v1.1.1 新规则：退款凭证取“净额”和“支付日期”（以 v1.1.1 源码为准，测试用例覆盖）。
- `isNonInvoiceDocument`（酒店结账单等）、`looksLikeDetailSheet`（明细附件判定）、`parsePaperReceipt`（纸质发票 OCR 文本）、`parsePaymentVoucher`（交易单号/转账单号/商户单号/流水号/订单号/单号 + 金额/日期）、`isConsistent(a,b)`、`merge(a,b)`、`_categoryHint` 全部逐函数移植；常量正则与中文全角/半角空白处理保持一致。
- 回归基准：旧测试 `samples_check_test.dart`、`didi_real_test.dart`、`didi_split_title_test.dart`、退款相关测试等，加上清理后的本地票据样例逐个比对 `ParsedInvoice` 全字段。

#### 4.4.2 OcrService（`lib/services/ocr_service.dart`，121 行）
- 每次识别新建/关闭 `TextRecognizer`（chinese）。`recognizeInvoice(path)` → `parsePaperReceipt(text)`。
- `recognizePaymentVoucher(path)`：先 `parsePaymentVoucher` 全文；再用版面规则 `_paymentNumberFromLayout` 覆盖单号/标签：
  - 标签正则：`^交易\s*单号$`、`^转账\s*单号$`、`^商[户戶]\s*单号$`、`^流水\s*号$`、`^订单\s*号$`、`^单号$`（先去空白）。
  - 候选编号 `[A-Za-z0-9\-]{8,64}`；行框中心垂直距离容忍 `1.5 × max(height)`；候选 `box.left >= labelBox.right - 12`；评分 `verticalDistance * 4 + horizontalDistance` 取最小。
- `recognizePdfInvoice(pdfPath)`：`renderPagePng(scale: 3.0, grayscale: true)` → 临时 PNG（cacheDir）→ OCR → `parseEInvoice`；异常时清理临时文件。

#### 4.4.3 PDF 服务（`lib/services/pdf_service.dart` 771 行 + `pdf_font_fix.dart` 84 行）——**最高风险里程碑**
- 常量：A4 `595 × 842 pt`，页边距 `24 pt`；A4 排版渲染倍率 `2.5`（≈180 dpi）；OCR 渲染倍率 `3.0` 且转灰度（BGRA 加权 `0.299R+0.587G+0.114B`）；页宽>页高判横向（交换 A4 宽高）。
- `StampMode`：`invoiceBottom`（单笔，发票页底部居中）、`detailOnly`（多笔且类别 taxi/courier，发票页不盖、明细页底部堆叠；组内无明细页自动降级 invoiceCorner）、`invoiceCorner`（多笔无明细，发票铺满内容区宽度、底部横带放支付记录自动换行）。`stampModeForExpense(category, nos)`、`paymentNosForExpense(expense)` 逻辑照搬。
- 盖印内容：`支付单号：{no}` + 可选 ` 支付金额：¥{金额两位小数}`；备注单行 `备注：{notes}`；字体 11 px、字重 500、颜色 `#303030`、白底（避免 Syncfusion 透明 PNG 变黑底）、`pixelRatio=3.0`、文本偏移 (3,2)、画布 `+6×+4`。按 3x 像素换算回 PDF 点：宽/高 = 像素 / 3。
- 底部堆叠：从内容底 4pt 起自下而上，行距 3pt；备注先画（在最下），随后支付单号依次向上。盖印区高度 = Σ(h+4)+2。
- 非角标排版：内容区 `cw = pageW-48`、`ch = pageH-48-stampZone`；`fitScale = min(cw/w, ch/h)`，`scale>1` 时不放大（保持原尺寸居中）。
- 角标排版（`_addCornerLayoutPage`）：按 `contentW` 折行，行内间距 8pt，单条超宽缩到内容宽；`rowH = maxHeight+4`，`bandH = rows*rowH+4`；图片按 `cornerImageScale` 缩放只扣除底部横带；几何纯函数 `cornerStampRows` / `cornerImageScale` / `fitScale` 逐行移植并写 JUnit（旧测试 `corner_layout_test.dart` 规则）。
- 页面分类：`_isInvoicePage(text)`：去空格/不换行空格后，先排 `looksLikeDetailSheet`，再匹配 `发票号码|价税合计|开票日期|电子客票|电子发票|发票`；图片一律视为发票页。
- `mergeToPdf(items, outPath)`：渲染每页成位图（2.5x）→ 写入新 `PdfDocument` 页面（`Canvas.drawBitmap` 按目标 Rect 缩放）→ 保存。**不再依赖 Syncfusion**。
- `mergeInvoiceAndDetailInBackground(...)`：合并前后两次校验费用与文件列表/类别/单号/金额/备注一致，成功替换 `filePaths = [mergedPath, 其余路径]` 且 `sourceFilePaths = [invoicePath, detailPath]`；失败删 `mergedPath` 返回 false。数据库更新、临时文件替换和页面所有权必须组成明确的失败清理流程，任何异常都不能删除仍被旧记录引用的原附件。
- `groupInvoiceFiles(paths)`：图片各成一组；PDF 提取失败按非明细处理；明细归入前面最近“只有发票无明细”的组，前置明细与后面第一组发票合并，保持最终组内顺序和文件所有权清理规则。
- 渲染与预览：PDFBox 调用前初始化 `PDFBoxResourceLoader`，所有 document/page/bitmap 按页关闭/回收，不能累积 50+ 页位图。系统 `PdfRenderer` 的打开、渲染、关闭要串行化，防止多线程关闭冲突；图片预览保留最大解码宽度 1600 与 0.5–6 倍缩放，并验证 JPEG EXIF 方向。拍照/凭证/差额图片沿用最大宽 2200、JPEG quality 85 的输入约束。
- 文本提取 `extractText`：PDFBox `PDDocument.load` + `PDFTextStripper`，按页追加并保留旧版页间换行约定。**注意** PDFBox 输出顺序可能与 pdfium 不同。M3 先用清理后的本地样例做 golden 对比，并把 PDFBox 版本、字体和 `sortByPosition` 选项固定在 spike 记录中。解析器不能依赖单一换行顺序，必要的兼容修复要写成单测。
- 渲染与缺字回退：优先 `android.graphics.pdf.PdfRenderer`（系统自带，0 MB；文字提取用 PDFBox）。M3 spike 必须验证 `发票样例` 中 12306 缺嵌入中文字体的票据：若 `PdfRenderer` 渲染缺字，则改用 PDFBox `PDFRenderer` + 自定义 `FontMapper` 映射到一个精简 TTF（重新子集化，目标 < 0.5 MB，并保留 Noto/OFL 声明）；若仍不达标，才启用备选：引入轻量 PDFium JNI（会增加约 6 MB，需重新评审体积目标）。
- 与 Flutter 差异说明：Flutter 版通过 `TextPainter` 生成盖印 PNG；原生用 `Paint` + `Typeface.create("sans-serif-medium", ...)`，逻辑字号 11、3x Canvas 缩放，不再额外乘设备 density。±1–2 px 只能作为截图比对的候选容差，不能自动放过文字缺失、换行/页序错误或位置偏移；盖印文本必须逐字一致。PDF 文件 SHA-256 不要求相同，比较语义、页序、方向、渲染图和盖印区域。

#### 4.4.4 MailService + WorkManager（`lib/services/mail_service.dart` 383 行、`main.dart` 20–41/159–180）
- 凭据：`user.mailAccount.mailbox`（`status/isReady/address/username/password/imapHost/imapPort(默认993)/imapSsl`）；`_resolveEndpoint` 每次先 `AuthService.refreshUser()`（拿最新凭据，管理员改前缀/改密/到期回收），网络失败用缓存 user；未开通返回非重试错误（pending=“邮箱正在开通中，请稍后重试”、error=“邮箱服务开通失败，请联系管理员”、否则“邮箱服务尚未开通”）；未登录返回 `retryable=false`。
- 连接：`connect` + `login` 最多 3 次，退避 `600ms × (attempt+1)`；`selectInbox`；`UID SEARCH ALL`。排除 `existingMailUids()`（**`mails` 与 `mail_scanned` 的 UNION**）及 `deletedMailUids()`（`mail_deleted`），排序后取最高的 50 个 UID，按升序逐封处理；新邮件先被选中，但不是倒序处理。不能把 JavaMail 的 message sequence number 当 UID，也不能按第一封/最后一封假设 UID 连续。
- 拉取 `(UID ENVELOPE BODY.PEEK[])`；JavaMail 实现需显式设置 peek 并校验 UID，避免读取正文时置已读。先用本地 .eml 和测试邮箱验证 `IMAPFolder/UIDFolder`、ENVELOPE、CONTENT 与中文 MIME，不能只凭 API 名字判断等价。空邮件→`markMailScanned(uid)`。
- 单封导入：主题/发件人（`personalName <email>`）/收件日期（缺失用 now）/正文链接；遍历所有非 text/multipart part，`decodeContentBinary + decodeFileName`，字节非空才处理；最多 50 个附件（解压后计数）；文件名优先扩展名，其次魔数（PDF `%PDF`、ZIP `PK`、JPEG/PNG/WEBP/BMP）；zip 最多一层嵌套（内部非 zip 文件解出，再内层 zip 不再展开）；保存到 `mailbox/{uuid}{ext}`。
- 附件分类：非 `.pdf` → kind=`unknown`；PDF → `extractText` 后 `isNonInvoiceDocument` 则删除丢弃；`looksLikeDetailSheet` → `detail`，否则 `invoice`；提取失败保留为 `unknown`。
- 链接提取 `extractInvoiceLinks`：正文所有 text part 拼接；仅当主题 + 正文前 500 字符匹配 `发票|电子客票|购票|行程|invoice|fapiao|dzfp`（忽略大小写）才收集；URL 正则 `https?://[^\s"<>'（）】]+`，去尾部 `.,;（）】`；丢弃图片后缀与 `cloudses.com`/`aliyuncs.com`；去重，最多 3 条。
- 落库：`attachments` 与 `links` 都为空 → 返回 false（`markMailScanned`）；`insertMail` 唯一约束冲突（并发同步）→ 删除本次文件返回 false；附件插入失败 → 删除 mail 及文件并抛出（保留重试）；`markMailScanned` 时机与 Dart 一致。
- 结果：`MailSyncResult(newMails, error, retryable)`；有导入且部分失败 → 成功计数；0 导入且有失败 → error；非重试场景 Worker 返回 success（避免退避耗电）。
- WorkManager：`PeriodicWorkRequestBuilder<MailSyncWorker>(30, TimeUnit.MINUTES)`，唯一名 `mail_sync`。旧插件的 WorkSpec 记录的 worker class 是 Flutter 插件类，新 APK 删除该类后可能出现 `ClassNotFoundException`。因此 `Application.onCreate` 只做一次幂等接管，先 `cancelUniqueWork("mail_sync")`，再用 `ExistingPeriodicWorkPolicy.KEEP` 入队原生 worker，并记录接管结果。不能只依赖 `UPDATE`，也不能把 WorkManager 的异步 enqueue 当作已经完成。后台链路先恢复本地会话；进入 `sync()` 后仍按 `_resolveEndpoint` 尝试 `/me` 刷新凭据，网络失败回退缓存 user，但必须有超时且不阻塞前台启动。
- 旧配置清理：确认本次迁移不再读取自定义 IMAP 配置后，再删除安全存储 key `mail_config`、`mail_last_uid`。删除操作必须在会话迁移成功或确认无旧会话时执行，避免安全存储兼容失败时同时丢失诊断信息。

#### 4.4.5 账号 / API / 会话（`api_client.dart` 392、`auth_service.dart` 236、`token_store.dart` 268、`captcha_service.dart` 90）
- 端点（JSON，`Content-Type: application/json`；baseUrl 来自编译期 `API_BASE_URL`，为空时抛 `ApiNotConfigured`，本地功能不受影响）：
  - `POST /auth/captcha` → `{challenge, difficulty(默认5), expiresIn(默认300)}`
  - `POST /auth/register` → `{accessToken, refreshToken, user}`
  - `POST /auth/login` → 同上
  - `POST /auth/logout`（幂等 204，body `refreshToken`）
  - `POST /auth/refresh`（body `refreshToken` → 新 token 对）
  - `GET /me` → user；`POST /me/password`（body oldPassword/新密码/refreshToken，强制改密时 oldPassword 可省）；`POST /me/activate`（code → user + activation `{duration, expiresAt}`）；`POST /me/mail-prefix`、`DELETE /me/mail-prefix`（返回 user）；`DELETE /me`（软删，204）。
- 错误模型：后端 `{error:{code,message}}`；`FORBIDDEN_MUST_CHANGE_PASSWORD` 触发强制改密页；`REFRESH_INVALID/UNAUTHORIZED/TOKEN_INVALID` 会话失效清本地；无响应=网络异常保留会话。401 且非 `/auth/*` → single-flight refresh 后重放一次；`RefreshOutcome = success / invalid / transient`（仅服务端明确 401 `REFRESH_INVALID` 才清会话；5xx/429/超时/解析错=transient）。超时 connect 10s / receive 15s。
- `AuthService`：单例；`restoreLocal` 读取 `auth_session_v2`（JSON `{accessToken, refreshToken, user}`，兼容旧 key `auth_access_token/auth_refresh_token/auth_user_json` 并迁移后删除）；有缓存 user 立刻登录态，只有 refresh token 时后台用 refresh 重建 user；`refreshUser` 静默刷新，网络错误保留缓存；`login/register` 保存会话；`logout` 调 API 幂等并清本地；`logoutLocalOnly`；`updateUser`；`handleAuthError` 统一分流强制改密/会话失效。
- `TokenStore`：单飞锁 + `runExclusive`（原跨 isolate 文件锁 `files/auth_session.lock` 在原生单进程内用 `Mutex` 即可，旧 lock 文件忽略/可删）。
- PoW：`SHA-256(challenge + nonce十进制字符串)` 十六进制前导 `'0'` 个数 ≥ difficulty；nonce 从 0 递增；60 秒超时返回 null；后台线程执行。旧测试 `captcha_pow_test.dart` 向量必须通过。

#### 4.4.6 UpdateService（`lib/services/update_service.dart` 744 行）
- 常量与 URL 全部照搬源码：`websiteLatestJsonUrl`、GitHub `releases/latest` API、`releases/latest` 302 探测、下载前缀、`assetArm64='fapiao-box-arm64-v8a.apk'`、`assetX64='fapiao-box-x86_64.apk'`、镜像线路顺序（`ghfast.top` → `gh-proxy` 各线路 → GitHub 直连，仅允许出现在源码白名单中的 host）。
- 流程：`checkForUpdate()`：按 ABI 选 asset → GitHub API（超时 `_apiSourceTimeout`）→ 失败/无资产时官网 `latest.json`（解析 `assets[assetName]` 的 `version_code/sha256/url/size`，url 必须以 `_assetDownloadPrefix` 开头）→ 再 302 探测；比较 `versionCode/version` 决定 `HAS_UPDATE/LATEST`；`assetAvailable=false` 给专用提示。
- `resolveDownloadRoute(info)`：按 `mirrors` 顺序 + 直连逐个 `_probeApk`：`Range: bytes=0-1023`、跟随最多 5 次重定向、3s 超时、必须 200/206、MIME 不能是 html/json、`contentLength != 0`、前两字节 `PK`；全部失败返回 null（UI 走 fallback 弹窗：官网/GitHub Releases 手动下载）。
- 自动检查节流：`files/update_state.json`：`{"lastCheckAt":"UTC ISO","lastPromptedVersion":"x.y.z"}`；24h 内不重复自动检查；提示过的版本不重复弹。
- 当前版本：`BuildConfig.VERSION_NAME`；buildNumber = `versionCode - 2000`（arm64）或 `- 4000`（x86_64）；`normalizeVersion` 规则照搬。
- 下载由系统浏览器打开（`Intent.ACTION_VIEW`，`Intent.createChooser`? 按原 `launchUrl` 行为：`ACTION_VIEW + CATEGORY_BROWSABLE`，失败弹复制链接弹窗，`ClipboardManager`）。

#### 4.4.7 文件/分享/导入/缓存
- `FileStore`（`file_service.dart`）：目录与命名见 5.1；`isImagePath` = `.jpg/.jpeg/.png/.webp/.bmp`（小写比较）；`merged_` 前缀判定；UUID v4。SAF/相机/分享得到的 `content://` 先流式复制到私有文件，再通过文件路径进入现有业务层；不要假设可取得真实文件路径，也不要为迁移新增存储权限。
- 分享接收（现有 `MainActivity.kt` 已实现，去掉 FlutterEngine/MethodChannel 后保留协议）：
  - `onCreate/onNewIntent` 处理 `ACTION_SEND`/`ACTION_SEND_MULTIPLE`，最多 50 个 URI，逐个复制到 `cacheDir/share_<millis>_<uuid>.<ext>`，单文件 > 64 MB 放弃并删除；扩展名先看 `contentResolver.getType`，再看 `OpenableColumns.DISPLAY_NAME` 后缀（pdf/png/jpg/webp/bmp），未知跳过。
  - 复制成功路径进入进程内队列 `pendingFiles`（替代 channel `getPendingFiles`）；`HomeScreen` 在前台/恢复时消费并走 ImportFlow；`onNewIntent` 时发 `sharedFilesArrived` 事件（SharedFlow）。必须有去重、一次性消费和冷启动/热启动测试；处理期间退出不得把同一批文件反复导入。
  - `shareFileWithChooser(path,text)`：复制到 `cacheDir/outbound_shares/<name>`，`FileProvider.getUriForFile(ctx, "$packageName.fileprovider", file)`，`ACTION_SEND` + `type="application/pdf"`（沿用原实现固定 MIME）+ `EXTRA_STREAM` + `EXTRA_TEXT` + `ClipData` + `FLAG_GRANT_READ_URI_PERMISSION`，`Intent.createChooser(..., "分享发票汇总")`，**不用 startActivityForResult**（原注释：避免微信任务栈异常）。
  - Manifest 保留 `FileProvider`（`${applicationId}.fileprovider`、`@xml/file_paths`：`files-path path="." name="app_documents"` + `cache-path path="outbound_shares/"`），`MainActivity` 的 SEND/SEND_MULTIPLE intent-filter（`application/pdf`、`image/*`），`singleTop`、`taskAffinity=""`、`clearTaskOnLaunch="true"`、`configChanges`、`adjustResize`、`allowBackup=false`、仅 `INTERNET` 权限。现有 FileProvider 并未把 `app_flutter/` 暴露出去，分享仍必须经过 `outbound_shares` 副本。
- `ImportFlow`（`import_flow.dart` 267 行）：文件复制入私有 `invoices/` → 底部弹层“新建项目 / 添加到已有项目”（取消则清理已复制文件）→ 新建走 `NewProjectPage` 并入库，已有先选类型再选项目 → 过滤非发票 PDF（`isNonInvoiceDocument`；全被过滤则删项目并提示“附件中没有可导入的发票”）→ 发票/明细自动配对 → 逐组打开 `AddExpenseScreen`（完成回调累计成功/跳过）→ 中途取消清理未使用导入文件。特别要区分“用户未保存导致 cleanup”和“已成功入库后删除附件”，不得误删已保存记录引用的文件。
- `ExportCache`（`export_cache_service.dart` 101 行）：JSON 键 `signature,path,fileName,totalAttachments,totalAmount`；`files/export_cache/project_<id>.json`；读取时校验 `signature` 非空、`path` 非空且文件存在；原生写入改为临时文件 + 原子替换；`clear` 删除。旧 JSON 必须能解析，字段缺失/损坏按未命中处理。
- **原生首次导出不复用 Flutter 旧签名命中的产物**：`_exportSignatureVersion = 1` 是旧生成器版本，签名包含项目标题/事由/起止日期及费用关键字段、路径与 `\u0001`/`\u0002` 分隔、SHA-256，但更换 PDF 引擎后即使输入相同，输出也可能不同。原生生成器使用新的 `signature` 字符串命名空间/版本（例如 `native-v1:<sha256>`，保持旧 JSON schema 不变），首次运行时旧签名自然未命中；不允许只比较旧 `v1` 哈希就打开旧 PDF。新签名除旧业务字段和顺序外，还要包含参与文件的稳定标识及内容摘要、是否跳过已合并发票盖印、生成器版本，避免同路径内容替换后误复用。旧导出文件仍可预览/分享，使缓存元数据失效不等于删除用户导出的 PDF。
- 导出顺序、文件名和成功语义按 `project_detail_page.dart`：费用列表按数据库查询顺序，仅 `filePaths` 非空的费用参与导出，总额是这些参与费用之和；文件名 `{清理后标题}_发票汇总_yyyyMMdd.pdf`，冲突依次追加 `_2` 等。**目标不变量是只有合并成功才写缓存并打开预览，失败时删除临时产物且不打开预览**；旧代码在合并前设置 `outPath`，与注释存在潜在异常路径差异，原生应通过临时文件 + 原子 rename 明确修复并列为有意差异。导出中按钮禁用，显示“正在合并生成…”；缓存命中与重新生成都必须进入同一预览状态。

### 4.5 页面映射（12 个页面 + 弹层/组件）

| Dart 页面 | 行数 | Compose 目标 | 关键行为/弹层 |
|---|---:|---|---|
| `home_page.dart` | 1123 | `HomeScreen` | 双 Tab（商务/日常）+ 吸顶 TabBar；项目卡片（合计/张数/日期区间/报销按钮）；FAB 新建；顶栏邮箱入口 + 账号菜单（登录/注册、账号与权益、检查更新、关于）；项目搜索 `SearchDelegate`；生命周期回前台 `refreshUser`；接收分享文件 `ImportFlow`；更新提示/线路/失败/手动链接 4 类对话框；关于（版本、官网/GitHub 链接、隐私说明） |
| `project_detail_page.dart` | 785 | `ProjectDetailScreen` | 汇总头 + 分类汇总 + 费用卡片列表；加费用/编辑/删除/查看文件/预览；导出 PDF（后台 isolate 任务跟踪、进度、导出缓存命中直接打开、合并预览、分享）；报销状态切换 |
| `add_expense_page.dart` | 1676 | `AddExpenseScreen` + `VoucherSheets` + `CompareSheet` | 导入 PDF/拍照；OCR+文本交叉验证冲突弹窗 `_resolveConflict`；`_applyParsed` 填充；**单文件 PDF 明细附件**（当前 `file_picker` 仅允许 `pdf`，不是多选/图片/压缩包）；额外附件；支付凭证（拍照/相册/手输对话框）；凭证差额弹层（`_VoucherDiffSheet`：补拍差额照片/追加备注/忽略等）；`_appendNote`；删除主/明细/额外附件；日期/住店选日；保存 `ExpenseSaveOutcome` 回调。保存前先锁防重复点击；差额处理取消时不入库 |
| `mail_inbox_page.dart` | 484 | `MailInboxScreen` | 邮件列表（标题/发件人/时间/附件数/已导入标记）；同步按钮（进度、错误提示）；链接列表弹层+浏览器打开；导入某封邮件（复用 ImportFlow/完成回调）；删除邮件（记 `mail_deleted`）；跳设置 |
| `mail_settings_page.dart` | 852 | `MailSettingsScreen` | 未登录卡片；收件地址卡片（复制、前缀弹窗 `_PrefixDialog` 4 位校验/配额、恢复原地址、重置邮箱配额耗尽弹窗 `_showQuotaExhausted`）；套餐卡片（激活/续费入口）；刷新状态 |
| `account_benefits_page.dart` | 511 | `AccountBenefitsScreen` | 账号卡片（邮箱/套餐徽章/到期）；权益列表（自定义前缀、自定义邮箱配置、邮箱设置、修改密码、激活码）；退出登录；注销账号（二次确认）；复制地址 |
| `login_page.dart` | 291 | `LoginScreen` | 登录/注册切换；邮箱密码表单；注册时先取 captcha 并后台解题（状态显示）；注册携带 challenge+nonce；错误码处理（强制改密等） |
| `activate_page.dart` | 127 | `ActivateScreen` | 激活码输入 → `/me/activate` → 更新 user → 显示时长/到期 |
| `change_password_page.dart` | 153 | `ChangePasswordScreen` | 强制/普通改密；校验；成功后更新会话（可能带新 refreshToken） |
| `new_project_page.dart` | 128 | `NewProjectScreen`（全屏对话框） | 类型（商务/日常）、标题、事由、起止日期选择、保存入库 |
| `attachment_preview_page.dart` | 128 | `AttachmentPreviewScreen` | 图片预览限宽解码 1600、`InteractiveViewer` 缩放 0.5–6；PDF 分页位图预览（字体回退策略与 M3 共用，不再假设矢量/文本选择）；仅在 `shareText != null` 时显示分享条；分享中防重复点击 |
| `purchase_prompt.dart` | 43 | `PurchasePromptDialog` | 未付费功能提示弹窗 |
| `widgets/widgets.dart` | 427 | `ui/widgets/Widgets.kt` | ReimbursedButton、MoneyText、CategoryAvatar、EmptyState、DateTile、PillTag、SummaryHeaderCard、SkeletonBox/List |
| `theme.dart` | 90 | `ui/theme/` | 亮/暗色 ColorScheme、圆角、渐变（逐值对照） |
| `app_localization.dart` | 18 | — | 仅简体中文；`Locale('zh','CN')`；Material 日期选择器随系统中文（原生用 Material3 DatePicker） |

---

## 5. 数据与升级兼容（硬约束）

### 5.1 旧数据位置与原生读写方式

| 数据 | 旧位置/格式（实测自插件源码） | 原生读写 |
|---|---|---|
| SQLite | `/data/user/0/com.tyco.fapiao_box/databases/trip_expense.db`，schema v11（`sqflite` 默认库名 `trip_expense.db`） | `SQLiteOpenHelper` 打开同名同路径，`version=11`，同 SQL、同迁移；`onConfigure` 执行 `PRAGMA foreign_keys = ON` |
| 发票/导出/邮箱附件 | `/data/user/0/com.tyco.fapiao_box/app_flutter/{invoices,exports,mailbox}`（`getApplicationDocumentsDirectory()` = `context.getDir("flutter", MODE_PRIVATE)`） | 直接用 `context.getDir("flutter", MODE_PRIVATE)`，不迁移不拷贝 |
| 导出缓存 | `/data/user/0/com.tyco.fapiao_box/files/export_cache/project_<id>.json`（`getApplicationSupportDirectory()` = `context.filesDir`） | 直接读写 `filesDir` |
| 更新状态 | `/data/user/0/com.tyco.fapiao_box/files/update_state.json` | 直接读写，字段不变 |
| 会话/凭据 | SharedPreferences `FlutterSecureStorage`（key 前缀 `VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIHNlY3VyZSBzdG9yYWdlCg_`）：`auth_session_v2`（JSON `{accessToken,refreshToken,user}`）；旧 key `auth_access_token`、`auth_refresh_token`、`auth_user_json`、`mail_config`、`mail_last_uid` | `LegacySecureStore` 兼容解密（5.3）；确认不再使用且会话恢复无异常后，才清理 `mail_config`/`mail_last_uid`，清理失败不影响启动 |
| 旧锁文件 | `files/auth_session.lock` | 忽略（原生单进程用 `Mutex`）；可保留不删 |
| 临时/分享缓存 | `cacheDir`、`cacheDir/outbound_shares/` | 同名同路径复用 |

### 5.2 SQLite schema v11（必须逐字一致）
- 表：`projects(id,title,purpose,start_date,end_date,type DEFAULT 'business',reimbursed DEFAULT 0,created_at)`；`expenses(id,project_id→projects ON DELETE CASCADE,category,title,amount,date,vendor,type,file_paths,payment_no,payment_nos,payment_amounts,source_file_paths,date_from,date_to,from_station,to_station,notes)`；`mails(id,uid UNIQUE,subject,sender,received_at,imported,links)`；`mail_attachments(id,mail_id→mails ON DELETE CASCADE,path,kind DEFAULT 'unknown')`；`mail_deleted(uid PK)`；`mail_scanned(uid PK)`。
- 列表字段以 `\n` 拼接（`file_paths`、`source_file_paths`、`payment_nos`、`payment_amounts`，空值写空字符串）；`payment_no` 保留为首笔兼容字段。`payment_amounts` 允许空项，读取时空/非法项为 null，不可过滤后错位；`payment_nos` 为空时回退 `payment_no`。日期 `yyyy-MM-dd`；`category`/`type` 存 Dart enum `.name` 小写字符串，未知值分别回退 `other`/`manual`/`business`。
- SQL 查询语义必须一并移植：`listProjects` 为 `LEFT JOIN + GROUP BY + start_date DESC,id DESC`，合计/张数包含已报销项目；`listExpenses` 为 `date ASC,id ASC`；`yearTotal` 按项目 `start_date` 年份且排除已报销项目，不按费用日期。不要用 UI 重新汇总替代这些 SQL 口径。
- `onUpgrade` 必须完整移植 v1→v11 所有分支（含 v8→v9 的 `trips→projects`、`trip_id→project_id`、`kind 'itinerary'→'detail'`、`reimbursed` 列，v10 `source_file_paths`，v11 `payment_amounts`）；即使全新安装直接建 v11，也要保留迁移代码以兼容旧库。外键、UNIQUE(uid)、mail_scanned/mail_deleted 的去重语义和邮件级联删除必须验证。
- 兼容测试：当前仓库不含数据库 fixture。先从隔离测试设备上的 Flutter v1.1.1 安装实例导出 v11 数据库，并按历史 schema/git 历史构造 v1/v2/v7/v8/v9/v10 覆盖各升级分支，脱敏后只在本地测试目录使用。跑 `DbService` 全方法回归（项目/费用 CRUD、`listProjects` 合计与计数、`yearTotal`、邮件方法集合），并验证 API 24 与真实设备的 SQLite 升级行为。不得将真实用户数据库或邮件附件提交到公开仓库。

### 5.3 旧 `flutter_secure_storage` 兼容方案（`LegacySecureStore`）
依据 `flutter_secure_storage-10.3.1` 源码（`FlutterSecureStorage.java`、`FlutterSecureStorageConfig.java`、`ciphers/`）：
- 默认配置（App 用 `FlutterSecureStorage()` 无参）：数据 prefs 名 `FlutterSecureStorage`，逻辑 key 的实际 SharedPreferences key 是 `VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIHNlY3VyZSBzdG9yYWdlCg` + `_` + 逻辑 key。value 是 Base64 编码的 `iv + ciphertext`，GCM ciphertext 末尾包含 authentication tag。
- 算法标记是同一数据 prefs 中的 `FlutterSecureSAlgorithmKey` 和 `FlutterSecureSAlgorithmStorage`。10.3.1 的默认组合是 `RSA_ECB_OAEPwithSHA_256andMGF1Padding` + `AES_GCM_NoPadding`，GCM IV 为 12 字节、tag 为 128 bit。没有标记时，插件按历史默认 `RSA_ECB_PKCS1Padding` + `AES_CBC_PKCS7Padding` 读取，CBC IV 为 16 字节。读取和写回必须复用插件源码的算法选择和迁移顺序。
- 包装密钥存于 prefs `FlutterSecureKeyStorage` 的 key `AESVGhpcyBpcyB0aGUga2V5IGZvciBhIHNlY3VyZSBzdG9yYWdlIEFFUyBLZXkK`。当前 OAEP 密钥别名是 `com.tyco.fapiao_box.FlutterSecureStoragePluginKeyOAEP`，历史 PKCS1 别名是 `com.tyco.fapiao_box.FlutterSecureStoragePluginKey`。两者都在 AndroidKeyStore 中，不能假设只有一个 alias。OAEP 参数按插件源码使用 SHA-256 + MGF1/SHA-1，不可误改为 MGF1/SHA-256；包裹/解包 provider 和 Base64 flags 也以插件源码为准。
- 实现前先把 `flutter_secure_storage-10.3.1/android/src/main/java` 中的 cipher 和 config 源码固定为迁移 fixture，优先复用其最小兼容实现，避免凭记忆重写格式。若直接复制插件实现，要同时保留其版权与许可证声明，不能在“删除 Flutter 插件”时漏掉。`LegacySecureStore.read(key)`、`write(key, value)`、`delete(key)` 需要覆盖有标记和无标记两条路径，写回继续采用旧版能读取的逻辑 key/加密格式，避免原生升级后旧版完全无法恢复会话。
- 兜底：解密失败不得崩溃，也不得在没有用户确认的情况下删除所有安全存储。先记录不含令牌/密文的错误码并保留原始 prefs，恢复为未登录状态。只有用户完成重新登录后，才写入会话；不得因失败循环覆盖/重建 Keystore 密钥。

### 5.4 WorkManager 接管
- 旧版 `workmanager` 0.10.7 使用唯一名 `mail_sync`，`workmanager_android` 0.10.6 的 WorkSpec worker class 是 `dev.fluttercommunity.workmanager.BackgroundWorker`。原生版必须显式取消旧的唯一任务，再以原生 `MailSyncWorker` 用 `ExistingPeriodicWorkPolicy.KEEP` 重新入队。不能只依赖 `UPDATE`，不能只修改 Dart taskName，更不能手工编辑 WorkManager 内部数据库。
- 接管顺序必须是：异步 `cancelUniqueWork("mail_sync")` → 等待取消操作完成 → 再用 `ExistingPeriodicWorkPolicy.KEEP` 入队原生 worker → 等待入队结果并查询最终 WorkInfo。只有新任务确认存在后才记录接管成功；任一步失败都保留下次启动重试机会。不能阻塞 `Application.onCreate` 主线程，也不能把 API 调用返回当作已经完成。周期为 30 分钟，系统可能延迟/合并调度，不能把“30 分钟精确执行”作为验收条件。

### 5.5 签名与版本号
- `applicationId`、`namespace` 不变；签名仍读 `android/key.properties`（CI 由 `ANDROID_KEYSTORE_*` secrets 写入），未配置时回退 debug 签名（沿用现逻辑）。
- `android/version.properties`：M0 可写入开发候选 `VERSION_NAME=1.2.0`、`BUILD_NUMBER=13`，用于保证覆盖演练的 versionCode 递增；这不代表批准发布。若采用该候选值，Gradle 计算 arm64 `versionCode=2013`、x64 `versionCode=4013`。M7 发布前再做版本评审，最终值与 tag 保持一致。

### 5.6 升级演练（M1 完成即做一次，M7 再全量做一次）
1. 用临时 keystore 同时签名 Flutter v1.1.1 APK 与原生 debug/release APK（模拟生产密钥）。
2. 旧版安装 → 建项目/录入多类费用/导入样例发票并导出/触发合并附件/登录并同步邮箱（可用测试库）/确认 `update_state.json` 存在。
3. `adb install -r` 原生版 → 校验：项目与费用完整、PDF/图片能预览与再次导出、分享可用、邮箱列表与附件仍在、登录态保持（解密失败时允许重新登录，但不得丢本地业务数据）、WorkManager 中旧任务被替换、冷启动不崩溃；`adb logcat` 无 `ClassNotFoundException`/Keystore 异常。
4. `adb shell dumpsys package com.tyco.fapiao_box` 确认 versionName/Code 正确。

---

## 6. 分阶段实施计划（里程碑）

> 估算是 1 名熟悉 Android 的开发者含自测的正常路径工作日；M3 为最大不确定项。候选依赖替换、真实数据缺陷修复和发布等待不在该估算内，M3 spike 完成后必须重新评估总排期，不能把 13.5–20 天当作固定承诺。

| 里程碑 | 内容 | 主要产出 | 退出条件 | 估算 |
|---|---|---|---|---:|
| **M0 工程骨架 + 体积基准** | 建分支；在改动前从 `aeac2e6` 重打包 Flutter v1.1.1 基线并保存 `apkanalyzer` 拆分；移除 `settings.gradle.kts` 的 Flutter loader/includeBuild；将 `app/build.gradle.kts` 和根 `android/build.gradle.kts` 改为纯 Android 工程；删除 GeneratedPluginRegistrant、Flutter manifest 元数据和 `MainActivity` 的 Flutter 引用；**删除根工程把输出重定向到 `../../build` 的配置，恢复默认 `android/app/build/` 输出**；加入 `version.properties`、`BuildConfig.API_BASE_URL`、两 ABI flavor、R8 配置和 Compose；保留图标与 `file_paths.xml` | 可安装的空壳原生 APK、测试任务、基线/空壳体积报告、实际依赖树与许可清单 | `./gradlew :app:assembleArm64Release` 成功；`aapt`/`apksigner` 通过；报告同时记录 APK 字节数、`apkanalyzer` 组件大小和输出目录；无 Flutter embedding/插件进入 APK；候选 PDF/邮件依赖可下载且许可可审查 | 0.5–1 天 |
| **M1 数据层与兼容** | `Models.kt`、`UserState.kt`、`DbHelper.kt`（v11 schema+迁移）、`DbService.kt`、`FileStore.kt`、`ExportCache.kt`、`UpdateStateStore.kt`、`LegacySecureStore.kt`、`TokenStore.kt`；补齐 SQL 合计/排序、旧安全存储 OAEP/GCM 与 PKCS1/CBC fixture、导出缓存新命名空间 | 数据层代码 + JVM 单测 + androidTest（旧库文件升级/读写） | 旧 v11 DB 样本所有查询一致；旧会话能解密；旧文件路径可读；旧签名缓存不会被误认作原生输出；升级演练步骤 1–4 的数据部分通过 | 1–1.5 天 |
| **M2 领域纯逻辑** | `InvoiceParser.kt` 全量移植、`CaptchaService` PoW、几何纯函数（`cornerStampRows/cornerImageScale/fitScale/_isInvoicePage/stampModeForExpense`）、模型解析（UserState JSON、ExportCache JSON、AppVersion 比较） | 纯 Kotlin 模块 + JUnit（参数/边界/中文全半角/退款净额等） | 旧测试逻辑用例全部移植通过；对清理后的本地样例逐字段与 Flutter v1.1.1 输出一致，并保存差异表 | 1.5–2 天 |
| **M3 PDF/OCR 管线（风险门）** | **Spike**：先验证锁定版本的 PDFBox-Android 在 AGP/Kotlin 工具链上的构建、文本提取和渲染。用清理后的本地样例与 12306 票据验证缺字体回退，再确定字体策略。实现 `PdfService`：extractText、render（供 OCR/预览/导出）、灰度、A4 `PdfDocument` 合成（正常/角标）、`StampRenderer`、`groupInvoiceFiles`、`mergeInvoiceAndDetailInBackground`；`OcrService`（ML Kit + 版面凭证 + PDF 渲染 OCR） | PDF/OCR 代码 + 单测（几何）+ 仪器测试（合并输出页数/尺寸/像素/盖印区域非白）+ 样例对比报告 + 逐页差异图 | 所有样例：解析结果与旧 golden 一致或每个差异有审阅记录和修正回归；渲染肉眼无缺字，合并 PDF 页序/页数/方向/盖印内容/位置通过；合并 50+ 页内存峰值正常；release+R8 真机通过；Spike 决策记录 | 2–3 天 |
| **M4 网络 / 账号 / 更新 / 分享** | `ApiClient`、`AuthService`、`CaptchaService` 接入；`UpdateService` + `AppVersion`；`ShareBus` + `MainActivity` 重写（纯 Android）；FileProvider；`ImportFlow` 协调器依赖与页面 | 网络/更新/分享模块 + Mock 本地 HTTP 单测（captcha、401 单飞刷新、错误码、更新解析/探测、状态节流） | 端点/头/超时/重放/错误码逐项与 Dart 对齐；更新三路兜底与镜像白名单测试通过；冷/热启动分享接收只消费一次、发送（模拟器 adb am start）验证 | 1.5–2 天 |
| **M5 邮箱链路** | `MailService`（JavaMail IMAP 连接重试/SELECT/UID SEARCH/FETCH BODY.PEEK/ENVELOPE/附件解码/zip/mime/links/DB）、`MailSyncWorker`、`FapiaoApp` 周期调度与旧任务接管、旧 key 清理 | 邮箱模块 + 单测（selectUidsToImport/extractInvoiceLinks/expandAttachment 魔数与嵌套/分类规则，用 .eml 样本）+ 真机/测试邮箱联调 | 真实测试邮箱同步结果与 Flutter 版一致（邮件数、附件、kind、链接）；UID 与 sequence number 不混淆、不置已读；旧任务按顺序取消并异步入队原生任务，logcat 无旧 class 崩溃 | 1.5–2 天 |
| **M6 UI 全部页面** | Theme/Widgets → Login/Activate/ChangePassword → Home/NewProject → ProjectDetail/AttachmentPreview → AddExpense（含所有弹层/差额/手输凭证/日期）→ MailInbox/MailSettings/AccountBenefits/PurchasePrompt；导航与返回键、生命周期、分享事件接入、更新对话框 | Compose 全部页面 + 页面级 instrumented 冒烟 + 手工回归清单执行 | 对照第 1.2 节 9 大功能逐项手工通过；无崩溃/无 ANR；截图与 Flutter 版对照评审（允许 Material3 默认样式差异） | 4–6 天 |
| **M7 收尾 / CI / 发布** | 删除 Flutter 文件与字体；更新 README、THIRD_PARTY_NOTICES、`check-public-repo.sh`；改 `android-release.yml`；同步改造 `scripts/sync-release-metadata.sh`，让它从 tag 的 `android/version.properties` 读取版本并保留 `latest.json` 字段校验与旧 tag 回滚路径；保持 `metadata.json` 为 CI artifact，不新增为 GitHub Release 资产；全量回归、升级演练、体积复测，最后再合并 `main` 和打 tag | 生产 workflow 成功跑通；GitHub Release 资产；体积、升级、元数据 dry-run 和回滚演练报告 | arm64 APK ≤ 24,000,000 字节，x86_64 ≤ 26,000,000 字节；tag 构建、Release 资产、SHA256SUMS、CI `metadata.json` 和官网 `latest.json` 彼此一致；线上旧用户可升级；未获发布确认前不推 tag/Release/官网 | 1.5–2.5 天 |
| **合计** | | | | **13.5–20 天** |

---

## 7. 构建 / CI / 发布改造

### 7.1 `android/app/build.gradle.kts` 目标配置要点
- plugins：`com.android.application`（9.1.0）、`org.jetbrains.kotlin.android`（2.4.0）、`org.jetbrains.kotlin.plugin.compose`（2.4.0）；移除 `dev.flutter.flutter-gradle-plugin`。
- android 块：namespace/applicationId `com.tyco.fapiao_box`；compileSdk 36；minSdk 24；targetSdk 36；`buildFeatures { compose = true; buildConfig = true }`；`compileOptions`/`kotlin jvmTarget` 17。
- 两 ABI 用 productFlavor（维度 `abi`）：`arm64` 设置 `versionCode = 2000 + buildNumber` 和 `ndk { abiFilters += "arm64-v8a" }`，`x64` 设置 `versionCode = 4000 + buildNumber` 和 `ndk { abiFilters += "x86_64" }`。先用 Gradle 生成的实际 variant 输出名，再在 CI 中显式复制为 `fapiao-box-arm64-v8a.apk` 和 `fapiao-box-x86_64.apk`，不要依赖未验证的输出文件名。
- 读取 `android/version.properties` 得 `versionName`/`buildNumber`。
- 读取 `android/key.properties` → signingConfig release（缺省回退 debug，沿用现注释与逻辑）。
- `API_BASE_URL`：`-PAPI_BASE_URL=...` 或环境变量 → `buildConfigField("String","API_BASE_URL","\"...\"")`。
- release：`isMinifyEnabled = true`、`isShrinkResources = true`；`proguard-rules.pro` 为 ML Kit（AAR 自带 consumer rules，必要时追加 `-keep` 解决当前 Flutter 版遇到的 NPE 类）、PDFBox-Android（反射/资源，加 `-dontwarn`/`-keep`）、JavaMail/Activation（`mailcap`）、WorkManager、org.json 的 keep 规则；**必须真机跑 release 包验证 OCR/PDF/IMAP**（不能只测 debug）。
- packaging：不压缩 `.so`（默认），`jniLibs` 仅保留 flavor 的 ABI；移除无用 `flutter` 相关 meta-data 与 `queries`（如 Compose 不需要 PROCESS_TEXT 可删）。
- 测试依赖仅 test/androidTest（不进 release APK）：JUnit4、coroutines-test、androidx.test.ext:junit、espresso、Robolectric（可选，仅本地 JVM 测 Android 类）。

### 7.2 版本规则
- `android/version.properties`（新增，入库）：
  ```
  VERSION_NAME=1.2.0
  BUILD_NUMBER=13
  ```
- CI 校验规则与现在完全一致：`VERSION_NAME` 必须 `X.Y.Z`，`BUILD_NUMBER` 整数无前导零；tag 必须等于 `v${VERSION_NAME}`；`ARM64_VERSION_CODE=2000+N`、`X64_VERSION_CODE=4000+N` 写入 `GITHUB_ENV` 并校验 APK `aapt dump badging`。
- 以后每次发布只改这两个值（替换原 `pubspec.yaml` 的 `version:`）。

### 7.3 `.github/workflows/android-release.yml` 变更
- 保留：Java 17、`check-public-repo.sh`、secrets 校验、keystore 解码写 `android/key.properties`、Gradle JVM 内存 sed、apksigner/aapt 校验、`dist/` 重命名与 `SHA256SUMS.txt`/`metadata.json` 生成、`assets/release-probe.png` 复制、上传、Release job、`sync-release-metadata.sh`。
- 删除：`Set up Flutter`、`flutter pub get`、`flutter analyze`、`flutter build apk`。
- `scripts/sync-release-metadata.sh` 当前仍从 tag 读取 `pubspec.yaml` 并校验 `version:`。删除 `pubspec.yaml` 后该脚本会直接失败，所以必须把原生 tag 的读取源改成 `android/version.properties`，并补充对 `VERSION_NAME`、`BUILD_NUMBER`、两个 ABI versionCode 和资产 SHA-256 的一致性校验。
- **保留旧 tag 回滚路径**：目标 tag 有 `android/version.properties` 时只按新格式读取；目标 tag 没有该文件但有 `pubspec.yaml` 时，才走明确标记的 legacy 读取/校验路径。否则恢复 `v1.1.1` 官网元数据时会因找不到新文件而失败。这个回退仅服务历史 Release，不允许新原生版本无 version.properties 偷偷使用 pubspec。
- 官网 `latest.json` 的 `schema=1`、版本/tag、双 ABI 资产、sha256/size/url/mirrors 白名单、防降级、服务器原子替换、公网 Content-Type 与内容校验全部保留。`ALLOW_NON_LATEST` 只能在人工回滚时显式使用，日常发布不得绕过。
- 发布前演练使用本地 `release.json`/版本文件/`SHA256SUMS.txt` fixture 和 mock API 覆盖新 tag 与 `v1.1.1` 回滚，不上传真实 Release、不改线上官网；真实发布必须经过用户确认。`DRY_RUN` 只能证明生成与校验，不证明服务器原子替换成功，后者只能在正式发布窗口验证并保留 `.bak` 回滚证据。
- 调整：
  - 版本校验步骤改为读取 `android/version.properties`（逻辑同 7.2）。
  - 构建步骤：
    ```
    bash scripts/check-public-repo.sh
    cd android && ./gradlew :app:testArm64DebugUnitTest :app:assembleArm64Release :app:assembleX64Release
    ```
    （`API_BASE_URL="$API_BASE_URL"` 作为 `-PAPI_BASE_URL` 或环境变量传入；使用现有 Gradle wrapper，不再安装 Flutter；若启用 CI 缓存需显式配置，不能假定 wrapper 自带依赖缓存）。
- APK 路径必须从 `find android/app/build/outputs/apk -type f -name '*.apk'` 或 Gradle `Provider` 结果取得。M0 删除当前根 `android/build.gradle.kts` 把输出重定向到仓库根 `build/` 的配置，CI 统一使用 `android/app/build/outputs/apk/`。脚本要断言恰好找到 arm64 和 x86_64 两个 release APK，再复制为 `dist/fapiao-box-arm64-v8a.apk` 和 `dist/fapiao-box-x86_64.apk`。
- 当前工作流只把 APK、`SHA256SUMS.txt` 和 `release-probe.png` 上传到 GitHub Release，`dist/metadata.json` 只随 CI artifact 提供。本计划保留这一约定，不把 `metadata.json` 加入公开 Release 资产。
- `flutter --version`、Flutter 依赖安装和 Dart 分析移除。只有在确认没有其他工具读取时，M7 才删除 `analysis_options.yaml`。

### 7.4 `scripts/check-public-repo.sh` 变更
- 必含文件列表：`README.md LICENSE THIRD_PARTY_NOTICES.md .gitignore android/app/build.gradle.kts android/version.properties android/gradlew`，移除 `pubspec.yaml`、`pubspec.lock`。
- 现脚本的仓库路径检查、敏感地址检查和禁止目录检查继续保留，但应为新的 `android/app/src/main`、`android/app/src/test`、`android/app/src/androidTest` 路径补充审阅规则。
- 脚本应在 CI checkout 目录和 `/home/tyco/fapiao/fapiao-box` 本地目录都能运行。任何只适用于本机绝对路径的条件不能成为 CI 必经条件。

### 7.5 文档与许可
- `README.md`：功能、构建（`cd android && ./gradlew :app:assembleArm64Release`）、发布流程、仓库结构、隐私说明更新，删除 Flutter 相关说明。
- `THIRD_PARTY_NOTICES.md`：迁移完成后移除 Flutter/Dart、pdfrx、pdfium、Syncfusion 及不再使用的插件，新增实际锁定版本的 ML Kit、PDFBox-Android、邮件库、AndroidX、WorkManager、Compose 和 Kotlin。若复制 `flutter_secure_storage` 的兼容实现，仍须保留其许可证。还要列出 PDFBox 的 Bouncy Castle 等传递依赖、邮件库的 Activation 及其资源声明，不能只登记直接依赖。
- PDFBox-Android `2.0.27.0` 已确认是 Maven Central 可获取的 Apache-2.0 候选，但不代表已验证 AGP/R8/票据兼容性。锁定前保存 AAR/POM/依赖树/SHA-256，并检查传递依赖漏洞；需要 JPX 支持时不得默认引入其可选 JP2 依赖，先确认真实票据是否需要。
- `android-mail` 候选使用 JavaMail 风格的 `javax.mail.*` 包，不因名称是 Jakarta Mail 就照搬 `jakarta.mail.*` 示例。1.6.7 的 Maven 元数据列出 EDL 1.0、EPL-2.0 OR GPL-2.0 WITH Classpath-exception-2.0 等许可线索；实施前以实际 POM、源文件和 LICENSE 为准审查并记录选择，不把 CDDL/GPLv2+CE 或“用户已批准”写成既成事实。
- 本计划文件不随仓库发布（保持未跟踪；如需入库请确认）。

---

## 8. 测试与验收计划

### 8.1 自动化测试
- **JVM 单测（`app/src/test`）**：
  - `InvoiceParser`：电子发票/铁路/住宿/滴滴/顺丰/货拉拉/纸质票/支付凭证/退款净额、明细判定、非发票文档、merge/isConsistent、类别推断；移植旧测试数据（`didi_real_test`、`samples_check_test`、`detail_sheet_test`、`courier_category_test`、`taxi_category_test`、`didi_stamp_repro_test` 的期望值）。
  - PDF 几何：`cornerStampRows/cornerImageScale/fitScale/isInvoicePage/stampModeForExpense/paymentNosForExpense/groupInvoiceFiles` 规则（对应旧 `corner_layout_test`、`stamp_policy_test`）。
  - 模型/服务纯函数：UserState JSON（旧 `user_state_test`）、ExportCache（旧 `export_cache_test`）、captcha PoW（旧 `captcha_pow_test` 向量）、`selectUidsToImport`、`extractInvoiceLinks`、`expandAttachment`（旧 `mail_attachment_test` 思路，用 .eml/fixture 字节）。
  - UpdateService：本地 `HttpServer`/Mock 响应测三路解析、镜像白名单、PK 探测失败回退、24h 节流与 `lastPromptedVersion`。
  - Api/Auth：本地 Mock 服务器测 register/login/refresh 单飞/401 重放/各错误码/超时/无网络保留会话。
- **Instrumented / androidTest**：
  - DB：旧 v11 数据库 fixture 直接打开并验证全部 DAO；v1→v11 升级路径（构造旧 v8/v9 库）无异常且数据正确。
  - `LegacySecureStore`：在模拟器先装 Flutter v1.1.1 写入会话再覆盖安装原生 debug 验证解密（或用 Robolectric 模拟 Keystore 不可行，则以真机脚本为准）。
  - PDF/OCR：合并输出页数、页面尺寸（595×842 或 842×595）、关键像素区域非白、盖印位置；`OcrService` 对 `发票样例` 中图片/PDF 的识别结果对比。
  - UI 冒烟：登录→建项目→加费用（导入 PDF/手工）→导出→分享；邮箱页进入/退出；更新弹窗；分享接收 Intent。
- **CI 门禁**：`scripts/check-public-repo.sh`、`./gradlew test`、`lint`（可选）、`assembleArm64Release`、`assembleX64Release`、`aapt`/`apksigner` 版本校验。

### 8.2 手工验收（真机，按第 1.2 节 9 项逐条打勾）
- 特别覆盖：12306 缺字体 PDF 预览/导出、iOS 风格多笔支付单号（住宿续住）、滴滴/货拉拉/顺丰明细配对与明细盖印、支付凭证截图识别、强制改密、邮箱前缀修改配额、更新线路探测失败提示、系统浏览器下载、分享到微信再点击应用图标不残留微信任务栈（原 MainActivity 注释所述问题回归）、深色模式、返回键。

### 8.3 体积与升级验收
- 记录两个 APK 的字节数、SHA-256、ABI、`aapt dump badging` 版本号和 `apkanalyzer` 体积拆分。体积按签名后的最终文件计算，MB 统一使用十进制 1,000,000 字节。按 5.6 执行升级演练并留存 logcat、WorkManager 接管和数据校验记录。arm64 超过 24,000,000 字节时停止发布，重新评估依赖、R8、字体和 PDF 渲染方案。

---

## 9. 风险与对策

| 风险 | 影响 | 对策 / 决策门 |
|---|---|---|
| PDFBox 文本提取顺序与 pdfium 不同，`parseEInvoice` 解析失败/字段偏差 | 核心功能回归 | M3 第一步 spike：用清理后的本地样例逐字段对比；解析器双格式单测；必要时小改正则并记录差异 |
| `PdfRenderer` 对未嵌入中文字体（12306）渲染缺字 | 预览/导出发白页 | M3 spike 对比两种路径：A) `PdfRenderer` 实测；B) PDFBox `PDFRenderer` + 自定义 `FontMapper` + 精简 TTF（<0.5 MB）；C) 最后才考虑轻量 PDFium JNI（+6 MB，需重新评审是否接受 ~24–28 MB） |
| PDFBox-Android dex 体积、方法与 AGP 9/R8 兼容 | 体积/构建失败 | 估算 +1–3 MB；若超预算，评估仅渲染用系统 `PdfRenderer`、文本用轻量 `PdfBox` 裁剪或替代纯 Kotlin PDF 解析（风险高，仅备选） |
| PDFBox-Android 版本或仓库坐标不可用 | M3 无法开始或构建不可复现 | M0/M3 先锁定可下载的 Maven 坐标、校验许可证和 R8 规则，再写入 Gradle version catalog 或依赖常量。不能把未验证的 `2.0.27.0` 当作已确认版本 |
| 开启 R8 重现 ML Kit NPE（现 Flutter 工程注释已记录） | release 包 OCR 崩溃 | M0 起就用 release 包真机测 OCR；保留/补充 keep 规则；若无法解决且体积超限，才把 minify 关闭并按 24 MB 目标重估 |
| 旧 `flutter_secure_storage` 数据解密失败（算法标记缺失、OAEP alias、密钥丢失或厂商 Keystore 差异） | 升级后需重新登录、会话无法恢复 | 以 10.3.1 插件源码为 fixture，覆盖 OAEP/GCM 和历史 PKCS1/CBC，失败时保留原始 prefs 并进入未登录态。重新登录成功后才写 native 会话。升级演练必须在至少一台真实设备完成 |
| 旧 WorkManager 任务 Worker 类不存在导致崩溃/反复重试 | 升级后后台任务异常 | 启动时取消旧的 `mail_sync` 唯一任务，再等待原生任务用 `KEEP` 入队。用升级前后 WorkManager 状态和 logcat 验证旧 class 不再执行 |
| JavaMail for Android 兼容性/IMAP 服务器差异（中文编码、BODY.PEEK、UID SEARCH、附件文件名） | 邮件同步失败 | M5 先用真实测试邮箱联调；封装连接/异常为 `MailSyncResult`；保留重试上限、50 封批量与 PEEK 语义；对 .eml 样本做单测 |
| 系统交互回归（快门/相册、SAF 文件选择、分享接收/发送、外部浏览器） | 端上体验 | M4/M6 用模拟器 `adb am start` 与真机逐项测；不申请多余权限；保留 `clearTaskOnLaunch`、`singleTop`、FileProvider 配置 |
| 升级签名不一致导致无法覆盖安装 | 无法升级 | CI 继续用同一组 `ANDROID_KEYSTORE_*` secrets；本地/演练用同一临时 keystore 验证；发布前核对证书指纹与 v1.1.1 相同 |
| UI 重写遗漏细节（弹层、状态、错误提示、空态、骨架屏、动画） | 验收不通过 | M6 按 4.5 表逐页对照 Dart 源码与旧 APK 实机并排验证；手工清单双人复核（或录屏对照） |
| 体积未达 24 MB | 目标落空 | M0/M3/M7 三次体积测量门；先删未用 Compose 组件/资源、收缩字重与图标、R8 满配；仍超标则把部分页改 Views 或重新评估 PDF 字体策略 |
| 发布脚本仍依赖已删除的 `pubspec.yaml` | tag 构建或官网元数据同步失败 | M7 把版本来源、校验、Release 资产和官网 `latest.json` 一起切换到 `android/version.properties`，并在 CI 用干净 checkout 做一次 dry-run |
| 根 Gradle 工程继续重定向输出目录 | CI 找不到 APK 或误取旧构建产物 | M0 明确删除重定向或把所有 workflow 路径统一到实际目录，构建前执行 clean 并断言只找到两个目标 APK |

---

## 10. 迁移后体积估算（arm64-v8a release）

| 项 | 估算 |
|---|---:|
| ML Kit OCR `.so` + 模型 | 12.39 MB |
| Kotlin/Compose 应用 dex + AndroidX + WorkManager + JavaMail + PDFBox dex（R8 后压缩态） | 约 3–5 MB |
| 资源/清单/图标/`release-probe.png` | 约 0.5–0.8 MB |
| 字体回退（若需要精简子集） | 0–0.5 MB |
| 其他 | 约 0.3 MB |
| **合计** | **约 16–21 MB（预期 ~18–20 MB，-52%～-68%）** |

（若 R8 被迫关闭，预计 +1.5–2.5 MB；若引入 PDFium 备选，再 +6 MB。两种情况按第 9 节决策门处理。）

---

## 11. 待审阅确认项

以下项目需要在相应决策点确认，它们不是已完成的实现结果。分支名与 UI 路线在 M0 前确认；PDF/邮件库在依赖锁定前审查；目标版本在 M7 发布前确认，开发期候选值不等于发布授权。
1. **分支名** `feat/kotlin-native` 与“验收后 `--no-ff` 合并 main、打 `v1.2.0`”是否确认。
2. **UI 方案**：默认 Jetpack Compose（Material 3，预期 arm64 18–21 MB）；如更看重极限体积可改 XML Views（再省约 2–3 MB，但迁移代码量更大）。
3. **PDF 与邮件方案**：默认验证 PDFBox-Android（Apache-2.0）+ 系统 `PdfDocument`；是否接受其 dex/字体体积。邮件库候选版本、Android 适配和实际许可证组合须经 M5 前置审查；若不能接受，再评估 Angus Mail/Jakarta 等替代方案及额外适配成本。
4. **目标版本**：`v1.2.0+13`（versionCode 2013 / 4013）是否确认；发布前保留 `v1.1.1` tag 和原 Flutter Release 作为源码/安装包回滚依据，但不能直接对用户做低 versionCode 覆盖安装。
5. **计划文件本身**：保持未跟踪（不入库）；若希望随分支提交到 git 请明确告知（需同步调整 `check-public-repo.sh` 与发布说明）。
6. **本轮范围确认**：本次继续审查只更新计划，不代表已批准 M0 开始，也未创建分支、提交或修改任何业务代码。

---

## 12. 执行门禁、证据与回滚补充

### 12.1 开始编码前的冻结项

1. 用户明确审阅通过本计划后，才基于 `aeac2e6` 创建 `feat/kotlin-native`。如果只是确认技术路线但未确认发布版本，可先实施 M0–M6，版本写入和 tag 推送到发布评审再决定。
2. 建立本地审阅基线：记录 `git rev-parse HEAD`、`git status --short`、Flutter/Gradle/JDK 版本、设备 ABI/API 和签名证书指纹。基线构建放在独立 worktree/构建目录，避免污染迁移分支的体积报告。
3. 先重打包 v1.1.1 双 ABI 基线，再动 Gradle。保存 APK 字节数、SHA-256、`aapt dump badging`、`apkanalyzer` 的 dex/native/resources/assets 分项；不能拿 1.0.8 的 50.28 MB 直接宣称 1.1.1 的收益。
4. 在 M0 保存 Compose + ML Kit + 候选 PDF/邮件依赖的实际 `dependencies` 树和许可清单，记录哪些进入 release、哪些仅 test。删除根 Gradle 输出重定向，CI 统一收集 `android/app/build/outputs/apk/`，clean 后断言只找到两个目标 APK。若 PDFBox/邮件候选无法下载、许可不能接受或 release+R8 不能运行，停在风险门重新选型，不带着已知风险继续重写 UI。
5. 原生空壳里检查 `AndroidManifest.xml`、APK 内容和依赖树，确保 Flutter embedding、GeneratedPluginRegistrant、Flutter 资源没有混入。

### 12.2 本地 golden 与测试数据管理

- Flutter 行为 golden 从 `aeac2e6` 生成，而不是迁移过程中不断变化的 Dart 文件。旧测试目录 `/home/tyco/fapiao/old/发票盒子/test/` 的 34 个文件逐个分类为“移植 JUnit / 改为 androidTest / UI 手工替代 / 不适用（说明原因）”，避免只挑容易通过的测试。
- 本地样例目录 `/home/tyco/fapiao/old/发票盒子/发票样例/` 当前有 27 个文件，实际有效票据以清理后的 manifest 为准。每个样例记录匿名 ID、文件 SHA-256、类型、解析期望和已知异常，不把金额、单号、发件人等真实内容提交公开仓库。
- 金额 golden 必须包含普通价税合计、支付凭证退款净额（原始金额减退款、负数钳为 0）、支付时间优先于退款时间、多笔金额空项、同额不同日期、差额 < 0.01 与 ≥ 0.01；显示与比较要区分，不能通过格式化后的两位小数掩盖内部比较错误。
- 数据库 fixture 覆盖 v11 直接打开，以及能触发各历史分支的 v1/v2/v7/v8/v9/v10 样本。样本来自旧版本/git 历史或按历史 schema 构造并注明来源。至少在 API 24 模拟器与一台真实 arm64 设备测试，特别验证旧 Android SQLite 对 `ALTER TABLE ... RENAME COLUMN` 的支持；若旧迁移写法在 API 24 不支持，必须采用可兼容的等价迁移，而不是提高 minSdk 或跳过旧用户。
- 安全存储 golden 必须由真实 Flutter v1.1.1 在设备上写入；可用相同临时签名的 debuggable 演练包和 `run-as` 获取隔离测试数据，不能依赖 `adb backup`（应用 `allowBackup=false`），也不能把 Keystore 测试替换为只验证 Base64 的 JVM 假测试。测试覆盖 OAEP/GCM、有/无算法标记的历史 PKCS1/CBC、密钥丢失/损坏失败路径。
- 邮件测试只用专用测试账号和本地 .eml；覆盖 UID 不连续、已删除/已扫描跳过、50 封批次、中文 MIME、BODY.PEEK 不置已读、附件魔数、zip 一层嵌套、空附件、重复 UID 和断网重试。不得把真实邮箱凭据、token 或邮件内容写进日志。

### 12.3 高风险行为的通过标准

| 模块 | 必须保留/验证的行为 | 不通过的判定 |
|---|---|---|
| 数据库与金额 | v11 原路径打开、全部历史迁移、外键/UNIQUE、项目合计/年度合计/排序、多单号与空金额对齐 | 需要清库/改包名，或只验证新装不验证旧库 |
| 安全存储 | 旧 OAEP/GCM 与历史 CBC 路径解密、失败保留原数据、重新登录后写回且旧格式仍可读 | 全局清空安全存储、因失败重建 key、日志泄露 token |
| PDF/OCR | 样例逐字段 golden、无缺中文字、页序/方向/盖印规则、扫描件 OCR、release+R8 真机、50+ 页资源释放 | 只证明“能生成 PDF”，忽略文本顺序、页数、缺字或 OCR 崩溃 |
| 导出缓存 | 新生成器命名空间隔离旧 v1，签名覆盖所有输出输入；命中/失效/文件丢失/失败清理/重名均通过 | 误把 Flutter 缓存当原生结果；失败后写缓存/预览残文件 |
| 文件与分享 | content URI 流式复制、64 MiB 与 50 个限制、冷/热启动恰好消费一次、取消导入清理、FileProvider 仅暴露 outbound 副本、微信任务栈回归 | 依赖真实路径/存储权限，重复导入或误删已保存附件 |
| 邮箱与后台 | 服务端凭据、UID 而非 sequence number、PEEK、50 封、分类/链接/去重、失败重试语义；旧 WorkManager 取消完成后再入队 | 邮件被置已读/重复入库，主线程等待，旧 BackgroundWorker 仍被调度 |
| 账号与更新 | 本地会话优先、single-flight refresh、强制改密/注销/配额、三路更新、镜像白名单、PK 探测和 24h 状态 | 网络失败误清会话，线路探测绕过 host/状态/内容校验 |
| UI | 12 页及弹层逐项回归、返回键/深色/旋转或重建、保存中防重复、进度/空态/错误提示 | 只完成主页面或用 Material3 差异掩盖功能遗漏 |

### 12.4 发布顺序与回滚边界

1. M0–M6 只在迁移分支提交；不推 release tag、不更新官网。M7 在干净 checkout 执行公开仓库检查、单测/androidTest、双 ABI release、lint、签名/版本/体积检查和升级演练。
2. 用本地 mock/fixture 测试 `sync-release-metadata.sh` 的新版本读取、双 ABI `versionCode`、资产 SHA-256、`latest.json` 校验和 `v1.1.1` legacy 回滚。保持 `metadata.json` 为 CI artifact，GitHub Release 仍只有既有资产约定。
3. 用户确认候选版本和发布内容后，才合并 `main`、推 tag、创建 Release 和同步官网。官网更新失败时由脚本原子回滚上次 JSON，不把部分成功报告为发布完成。
4. **撤回官网更新不等于手机降级**。原生版已安装后，低 versionCode 的 Flutter APK 不能直接覆盖；卸载再装会丢失私有数据（且 `allowBackup=false`）。生产故障优先暂停分发/恢复官网旧元数据，再用更高 buildNumber 的 hotfix 修复；如确需回到 Flutter 功能，只能从保留的 v1.1.1 源码制作经评审的高版本应急包，并完成同样的数据兼容测试。
5. 迁移不提升数据库 v11、不移动/重命名旧附件、不批量删除旧导出；原生安全存储写回保持旧逻辑 key 和可兼容加密格式。这样即使制作应急 Flutter 包，也不会因路径/schema/存储格式变化扩大故障。
6. 最终发布报告必须包含：基线与原生体积对比、依赖和许可证、测试结果与未解决差异、升级前后数据校验、WorkManager 最终状态、签名/版本、Release/官网 dry-run 结果。任何硬门槛失败均停止发布，不用估算值替代实测。

> 计划审查完成的标准是：技术选择、门禁、验收证据和回滚边界明确；不是业务代码已迁移。用户批准前继续保持当前仓库代码与分支不变。


# 发票盒子

面向 Android 的本地优先报销与发票管理工具，基于 Kotlin + Jetpack Compose 原生开发。项目用于管理出差与日常报销、识别发票、关联支付凭证与明细附件，并合并导出可打印的 A4 PDF。

- 官网：<https://fpbox.email>
- 开源仓库：<https://github.com/JanKinAnn/fapiao-box>
- 下载最新版：<https://github.com/JanKinAnn/fapiao-box/releases/latest>
- 许可证：[MIT](LICENSE)

> 客户端代码（含本地功能、登录/注册/订阅/权益页面）完整开源；认证、订阅权益校验、激活码与邮件收信服务（Cloudflare Email Routing + 服务端暂存）由作者独立运营，其服务端与 Worker 代码不包含在本仓库中。付费权限完全由服务端控制。客户端未登录时仍可离线使用本地记账、发票识别与 PDF 导出功能。

## 主要功能

- **项目与费用管理**：支持「出差」与「日常」两类报销项目、年度未报销总额统计、已报销标记。
- **发票识别**：PDF 文本解析与中文 OCR 交叉识别，冲突时人工确认；适配电子普票、铁路电子客票、住宿票、滴滴发票与行程单、顺丰电子发票与运单明细、货拉拉发票与行程报销单等常见票据。
- **费用分类**：交通、打车、快递物流、住宿、餐饮、其他，按票据内容自动归类。
- **支付凭证关联**：拍照或相册 OCR 识别交易单号/转账单号，支持多笔支付单号；凭证合计与发票金额不一致时提示差额。
- **明细附件**：滴滴行程单、顺丰运单明细、货拉拉行程报销单作为明细附件与发票配对，按单笔/多笔规则盖印支付单号。
- **可编辑合并附件**：合并后的 PDF 保留源发票与明细路径，修改费用、支付单号或票据后可重新生成。
- **票据接收**：通过 Android 分享接收 PDF/图片；登录后可通过专属收票邮箱收件，邮件经云端接收与暂存后由 App 通过 HTTPS 拉取（支持 zip 解压与正文发票下载链接）。
- **账号与订阅**：注册/登录、邮箱收件地址、自定义前缀、激活码兑换、权益展示、修改密码与注销账号。登录与订阅页面源码公开，权益由服务端校验。
- **合并导出**：发票、明细与照片统一排版为 A4 PDF（横/竖自动适配），支持系统分享面板发送与打印。
- **应用内检查更新**：优先通过 GitHub Releases API 检查新版本，失败时回退到官网静态元数据 JSON 与 Releases 跳转；探测可用下载线路后调用系统浏览器下载 APK。

## 隐私说明

- **业务数据保存在本机**：项目、费用、发票附件、已拉取的邮件附件与导出文件保存在应用私有目录与本地 SQLite 中，不会上传到作者服务器。
- **账号数据**：登录后，与账号/订阅相关的信息（邮箱地址、套餐权益、激活码状态、登录会话）会在你配置的认证服务上处理。令牌保存在 Android Keystore 加密的本地安全存储中（兼容旧版 Flutter 会话格式），不写入 SQLite。
- **邮箱收件**：收票邮件由 Cloudflare Email Routing 接收并转交作者运营的服务端，邮件原文在服务端暂存供 App 通过 HTTPS 拉取（不自动过期，由管理员手动清理）；App 不直连 IMAP，也不保存邮箱密码。
- **更新检查**：应用启动后最多每 24 小时请求一次版本信息（依次尝试 GitHub Releases API、官网 `https://fpbox.email/releases/latest.json`、GitHub Releases 302 跳转）；手动检查不受频率限制。下载前会探测计划使用的 GitHub 加速线路（`ghfast.top`、`gh-proxy.org` 相关域名），探测请求仅包含 HEAD / Range 请求以确认可用性，最终 APK 通过系统浏览器打开下载链接。网络请求会暴露你的 IP 地址与基础客户端信息给对应服务方。
- **无广告、无统计 SDK、无埋点上传**。

## 本地开发

环境要求：JDK 17、Android SDK（compileSdk / targetSdk 36、build-tools 36.0.0）、Android NDK（随 AGP 自动配置）。不再需要 Flutter SDK。

```bash
cd android
./gradlew :app:assembleArm64Debug
```

### 注入 API 地址

源码不包含任何生产服务器地址，账号/订阅相关网络请求通过编译期变量 `API_BASE_URL` 注入（优先级：`-PapiBaseUrl` → `android/local.properties` 的 `api.base.url` → 环境变量 `API_BASE_URL`）：

```bash
cd android
./gradlew :app:assembleArm64Release -PapiBaseUrl=https://your-api-host.example/api/v1
```

未注入时，本地记账、OCR、PDF 等功能可正常使用；调用登录/注册等云端接口会提示未配置服务端地址。

### 构建 Android release APK

```bash
cd android
./gradlew :app:testArm64DebugUnitTest :app:assembleArm64Release :app:assembleX64Release \
  -PapiBaseUrl=https://your-api-host.example/api/v1
```

产物位于 `android/app/build/outputs/apk/`：

- `arm64/release/app-arm64-release.apk`（ARM64，常见手机，versionCode = 2000 + 构建号）
- `x64/release/app-x64-release.apk`（x86_64，模拟器 / 部分平板，versionCode = 4000 + 构建号）

版本号统一维护在 `android/version.properties`（`VERSION_NAME`、`BUILD_NUMBER`）。

### Release 签名

仓库不包含任何签名证书或密码。`android/app/build.gradle.kts` 会读取本地或 CI 临时生成的 `android/key.properties`（已被 `.gitignore` 忽略）：

```properties
storeFile=/absolute/path/to/your-release.jks
storePassword=your-store-password
keyAlias=your-key-alias
keyPassword=your-key-password
```

未提供 `key.properties` 时，release 构建会回退到 debug 签名并打印警告，仅用于本地验证，不应用于正式发布。

## 应用内检查更新

- 版本来源：GitHub Releases 最新正式版本（`JanKinAnn/fapiao-box`）。
- 资产固定命名：`fapiao-box-arm64-v8a.apk`、`fapiao-box-x86_64.apk`。
- 应用根据当前设备 ABI 选择资产，按以下顺序探测下载线路，成功探测后通过外部浏览器打开下载：
  1. `https://ghfast.top/`（默认）
  2. `https://v6.gh-proxy.org/`
  3. `https://hk.gh-proxy.org/`
  4. `https://cdn.gh-proxy.org/`
  5. `https://edgeone.gh-proxy.org/`
  6. GitHub 直连
- 自动检查每个版本最多提示一次、每 24 小时最多检查一次；也可在首页菜单“检查更新”手动触发。
- 应用只负责检查与跳转浏览器下载，不申请存储权限，也不在应用内静默安装；升级时请按系统提示安装，并注意备份本地数据（应用不开启 Android 自动备份）。

## GitHub Actions 自动发布

工作流：`.github/workflows/android-release.yml`

- 触发：推送到 `main`、推送 `v*` 标签、手动 `workflow_dispatch`。
- 构建矩阵：仅构建 `android-arm64` 与 `android-x64` 两个 ABI 的完整 release APK。
- 标签发布：标签必须为 `v<versionName>`（例如 `android/version.properties` 中 `VERSION_NAME=1.1.0` 对应标签 `v1.1.0`），否则构建失败。
- 发布资产名：
  - `fapiao-box-arm64-v8a.apk`
  - `fapiao-box-x86_64.apk`
  - `SHA256SUMS.txt`
- 仓库 Secrets（仅 GitHub Actions 使用，不写入代码）：
  - `API_BASE_URL`：编译期注入的服务端 API 地址
  - `ANDROID_KEYSTORE_BASE64`：release keystore 的 Base64 编码
  - `ANDROID_KEYSTORE_PASSWORD`
  - `ANDROID_KEY_ALIAS`
  - `ANDROID_KEY_PASSWORD`
- 正式 Release 建议在仓库设置中为 `production` Environment 配置人工审批与分支保护；发布 job 使用 `contents: write` 权限创建 GitHub Release。
- 构建完成后 CI 会运行 `scripts/check-public-repo.sh`，阻止私有目录、密钥文件及敏感字符串进入公开仓库。

### 本地发布前检查

```bash
git add -A
bash scripts/check-public-repo.sh
```

## 项目结构

```text
android/app/src/main/java/com/tyco/fapiao_box/    Kotlin 原生客户端源码（model/data/service/ui）
android/app/src/test/                             JVM 单元测试
android/version.properties                        版本号（发布时仅修改此文件）
scripts/                                          公开仓库防泄露检查与发布元数据同步脚本
.github/workflows/                                GitHub Actions 构建与发布流程
```

## 贡献与安全

- 欢迎提交 Issue / Pull Request。请勿在 Issue、日志或提交中附带真实发票、邮箱授权码、激活码、服务器地址、签名文件或个人信息。
- 安全或隐私问题请通过仓库 Issue 私下说明概况，不要公开敏感细节。
- 自动构建工作流与检查脚本由仓库所有者维护（见 `.github/CODEOWNERS`）。

## 许可证与第三方声明

- 本项目客户端代码采用 [MIT License](LICENSE)。
- 第三方组件（AndroidX/Compose、ML Kit、PDFBox-Android、JavaMail for Android 等）条款见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
- Syncfusion Flutter PDF 按其许可证提供；如将本项目用于商业用途，请自行确认 Syncfusion 与 Google ML Kit 的适用条款。
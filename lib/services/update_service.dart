import 'dart:async';
import 'dart:convert';
import 'dart:ffi' show Abi;
import 'dart:io';

import 'package:package_info_plus/package_info_plus.dart';
import 'package:path_provider/path_provider.dart';

/// 当前安装包版本信息。
class AppVersionInfo {
  const AppVersionInfo({required this.version, required this.buildNumber});

  final String version;
  final String buildNumber;

  String get display =>
      buildNumber.isEmpty ? 'v$version' : 'v$version ($buildNumber)';
}

/// GitHub 最新 Release 信息。
class UpdateInfo {
  const UpdateInfo({
    required this.version,
    required this.tagName,
    required this.assetName,
    required this.releaseUrl,
    required this.releaseNotes,
    this.assetAvailable = true,
  });

  /// 去掉前缀 v 与 +build 的版本号，例如 1.0.9。
  final String version;
  final String tagName;

  /// 当前设备 ABI 对应的固定资产名。
  final String assetName;
  final String releaseUrl;
  final String releaseNotes;
  final bool assetAvailable;
}

/// 检查更新结果。
class UpdateCheckResult {
  const UpdateCheckResult._({
    required this.current,
    this.info,
    this.errorMessage,
  });

  final AppVersionInfo current;

  /// 仅在发现新版本时非空。
  final UpdateInfo? info;

  /// 仅在检查失败时非空。
  final String? errorMessage;

  bool get hasUpdate => info != null;
  bool get isUpToDate => info == null && errorMessage == null;
  bool get hasError => errorMessage != null;

  factory UpdateCheckResult.available({
    required AppVersionInfo current,
    required UpdateInfo info,
  }) => UpdateCheckResult._(current: current, info: info);

  factory UpdateCheckResult.upToDate({required AppVersionInfo current}) =>
      UpdateCheckResult._(current: current);

  factory UpdateCheckResult.failure({
    required AppVersionInfo current,
    required String message,
  }) => UpdateCheckResult._(current: current, errorMessage: message);
}

/// 已探测可用的下载线路。
class DownloadRoute {
  const DownloadRoute({
    required this.uri,
    required this.label,
    required this.isDirect,
  });

  final Uri uri;
  final String label;
  final bool isDirect;
}

class _Route {
  const _Route(this.label, this.prefix);
  final String label;

  /// 为空表示 GitHub 直连。
  final String prefix;
}

class _UpdateCheckException implements Exception {
  const _UpdateCheckException(this.message);
  final String message;
}

class _UpdateState {
  _UpdateState({this.lastCheckAt, this.lastPromptedVersion});

  DateTime? lastCheckAt;
  String? lastPromptedVersion;
}

/// 基于 GitHub Releases 的检查更新服务。
///
/// - 不依赖任何私有后端接口；
/// - API 不可用时尝试从 GitHub Releases 的 302 跳转解析最新 tag；
/// - 下载前依次探测加速线路，只有返回 APK 文件头（PK）的线路才会被使用；
/// - 所有网络异常都转为失败结果或 null，不向调用方抛出未捕获异常。
class UpdateService {
  UpdateService._();

  static final UpdateService instance = UpdateService._();

  static const String repoOwner = 'JanKinAnn';
  static const String repoName = 'fapiao-box';
  static const String repoUrl = 'https://github.com/$repoOwner/$repoName';
  static const String websiteUrl = 'https://fpbox.email';
  static const String apiLatestUrl =
      'https://api.github.com/repos/$repoOwner/$repoName/releases/latest';
  static const String releasesLatestUrl =
      'https://github.com/$repoOwner/$repoName/releases/latest';
  static const String releaseDownloadBase =
      'https://github.com/$repoOwner/$repoName/releases/latest/download/';

  static const String assetArm64 = 'fapiao-box-arm64-v8a.apk';
  static const String assetX64 = 'fapiao-box-x86_64.apk';

  /// 默认优先 ghfast.top，其次 gh-proxy 各线路，最后 GitHub 直连。
  static const List<_Route> _routes = [
    _Route('ghfast.top', 'https://ghfast.top/'),
    _Route('v6.gh-proxy.org', 'https://v6.gh-proxy.org/'),
    _Route('hk.gh-proxy.org', 'https://hk.gh-proxy.org/'),
    _Route('cdn.gh-proxy.org', 'https://cdn.gh-proxy.org/'),
    _Route('edgeone.gh-proxy.org', 'https://edgeone.gh-proxy.org/'),
    _Route('GitHub 直连', ''),
  ];

  static const Duration _autoCheckInterval = Duration(hours: 24);
  static const Duration _probeTimeout = Duration(seconds: 3);
  static const Duration _requestTimeout = Duration(seconds: 8);

  AppVersionInfo? _cachedVersion;
  Future<_UpdateState>? _stateFuture;

  /// 读取当前应用版本（PackageInfo 失败时退化为 0.0.0，不阻塞界面）。
  Future<AppVersionInfo> getCurrentVersion() async {
    final cached = _cachedVersion;
    if (cached != null) return cached;
    try {
      final info = await PackageInfo.fromPlatform();
      final version = info.version.trim().isEmpty
          ? '0.0.0'
          : info.version.trim();
      _cachedVersion = AppVersionInfo(
        version: normalizeVersion(version),
        buildNumber: info.buildNumber.trim(),
      );
    } catch (_) {
      _cachedVersion = const AppVersionInfo(version: '0.0.0', buildNumber: '');
    }
    return _cachedVersion!;
  }

  /// 24 小时内最多自动检查一次。
  Future<bool> shouldAutoCheck() async {
    final state = await _getState();
    final last = state.lastCheckAt;
    if (last == null) return true;
    final now = DateTime.now().toUtc();
    if (now.isAfter(last) && now.difference(last) < _autoCheckInterval) {
      return false;
    }
    return true;
  }

  /// 记录一次检查尝试（自动/手动都调用），用于节流。
  Future<void> recordCheckAttempt() async {
    final state = await _getState();
    state.lastCheckAt = DateTime.now().toUtc();
    await _saveState(state);
  }

  /// 同一版本只在自动检查时提示一次。
  Future<bool> shouldAutoPrompt(String version) async {
    final state = await _getState();
    return state.lastPromptedVersion != normalizeVersion(version);
  }

  Future<void> markPrompted(String version) async {
    final state = await _getState();
    state.lastPromptedVersion = normalizeVersion(version);
    await _saveState(state);
  }

  /// 检查 GitHub 最新正式版本。
  Future<UpdateCheckResult> checkForUpdate() async {
    final current = await getCurrentVersion();
    final abi = Abi.current();
    final assetName = _assetNameForAbi(abi);
    if (assetName == null) {
      return UpdateCheckResult.failure(
        current: current,
        message: '当前设备架构（$abi）不在支持范围内，仅提供 arm64-v8a 与 x86_64 安装包。',
      );
    }

    UpdateInfo? info;
    try {
      info = await _fetchFromApi(current, assetName);
    } on _UpdateCheckException catch (e) {
      return UpdateCheckResult.failure(current: current, message: e.message);
    } catch (_) {
      info = null;
    }

    if (info == null) {
      try {
        info = await _fetchFromRedirect(current, assetName);
      } catch (_) {
        info = null;
      }
    }

    if (info == null) {
      return UpdateCheckResult.failure(
        current: current,
        message: '无法获取最新版本信息，请检查网络连接或稍后重试。',
      );
    }

    if (compareVersions(info.version, current.version) <= 0) {
      return UpdateCheckResult.upToDate(current: current);
    }
    if (!info.assetAvailable) {
      return UpdateCheckResult.failure(
        current: current,
        message: '最新版本 v${info.version} 暂未提供适用于当前设备的安装包（$assetName）。',
      );
    }
    return UpdateCheckResult.available(current: current, info: info);
  }

  /// 依次探测线路，返回第一个真正可下载 APK 的线路；全部失败返回 null。
  Future<DownloadRoute?> resolveDownloadRoute(UpdateInfo info) async {
    final version = await getCurrentVersion();
    final rawUrl = '$releaseDownloadBase${info.assetName}';
    for (final route in _routes) {
      final url = route.prefix.isEmpty ? rawUrl : '${route.prefix}$rawUrl';
      if (await _probeApk(url, version)) {
        return DownloadRoute(
          uri: Uri.parse(url),
          label: route.label,
          isDirect: route.prefix.isEmpty,
        );
      }
    }
    return null;
  }

  /// 比较版本号：忽略前缀 v、预发布后缀与 +build，只按数字段比较。
  static int compareVersions(String a, String b) {
    final pa = _parseVersion(a);
    final pb = _parseVersion(b);
    final len = pa.length > pb.length ? pa.length : pb.length;
    for (var i = 0; i < len; i++) {
      final va = i < pa.length ? pa[i] : 0;
      final vb = i < pb.length ? pb[i] : 0;
      if (va != vb) return va.compareTo(vb);
    }
    return 0;
  }

  /// 规范化为 1.2.3 形式（去掉 v 前缀、+build 与 -prerelease）。
  static String normalizeVersion(String raw) {
    var v = raw.trim();
    if (v.startsWith('v') || v.startsWith('V')) {
      v = v.substring(1).trim();
    }
    v = v.split('+').first;
    v = v.split('-').first;
    return v.isEmpty ? '0.0.0' : v;
  }

  static List<int> _parseVersion(String raw) {
    final normalized = normalizeVersion(raw);
    final parts = <int>[];
    for (final seg in normalized.split('.')) {
      final m = RegExp(r'^\d+').firstMatch(seg.trim());
      parts.add(m == null ? 0 : (int.tryParse(m.group(0)!) ?? 0));
    }
    return parts;
  }

  static String? _assetNameForAbi(Abi abi) {
    final name = abi.toString();
    if (abi == Abi.androidArm64 || name == 'android_arm64') return assetArm64;
    if (abi == Abi.androidX64 || name == 'android_x64') return assetX64;
    return null;
  }

  static String assetLabel(String assetName) {
    if (assetName == assetArm64) return 'ARM64 (arm64-v8a)';
    if (assetName == assetX64) return 'x86_64';
    return assetName;
  }

  HttpClient _newClient(AppVersionInfo version) {
    return HttpClient()
      ..connectionTimeout = _requestTimeout
      ..userAgent = 'fapiao-box/${version.version} (Android)';
  }

  Future<UpdateInfo?> _fetchFromApi(
    AppVersionInfo current,
    String assetName,
  ) async {
    final client = _newClient(current);
    try {
      final request = await client
          .getUrl(Uri.parse(apiLatestUrl))
          .timeout(_requestTimeout);
      request.headers.set(
        HttpHeaders.acceptHeader,
        'application/vnd.github+json',
      );
      request.followRedirects = true;
      final response = await request.close().timeout(_requestTimeout);
      final body = await utf8.decodeStream(response).timeout(_requestTimeout);
      if (response.statusCode != HttpStatus.ok) return null;

      final decoded = jsonDecode(body);
      if (decoded is! Map<String, dynamic>) return null;
      final tag = (decoded['tag_name'] as String?)?.trim() ?? '';
      if (tag.isEmpty) return null;

      var assetAvailable = false;
      final assets = decoded['assets'];
      if (assets is List) {
        for (final item in assets) {
          if (item is Map && item['name'] == assetName) {
            assetAvailable = true;
            break;
          }
        }
      }
      final version = normalizeVersion(tag);
      final htmlUrl = (decoded['html_url'] as String?)?.trim() ?? '';
      return UpdateInfo(
        version: version,
        tagName: tag,
        assetName: assetName,
        releaseUrl: htmlUrl.isNotEmpty
            ? htmlUrl
            : '$repoUrl/releases/tag/${Uri.encodeComponent(tag)}',
        releaseNotes: (decoded['body'] as String? ?? '').trim(),
        assetAvailable: assetAvailable,
      );
    } finally {
      client.close(force: true);
    }
  }

  Future<UpdateInfo?> _fetchFromRedirect(
    AppVersionInfo current,
    String assetName,
  ) async {
    final client = _newClient(current);
    try {
      final request = await client
          .getUrl(Uri.parse(releasesLatestUrl))
          .timeout(_requestTimeout);
      request.followRedirects = false;
      request.headers.set(HttpHeaders.acceptHeader, 'text/html');
      final response = await request.close().timeout(_requestTimeout);
      final location = response.headers.value(HttpHeaders.locationHeader) ?? '';
      if (response.statusCode < 300 || response.statusCode >= 400) return null;
      final match = RegExp(r'/releases/tag/([^/?#]+)').firstMatch(location);
      if (match == null) return null;
      final tag = Uri.decodeComponent(match.group(1)!);
      if (tag.isEmpty || tag == 'latest') return null;
      final version = normalizeVersion(tag);
      if (version == '0.0.0') return null;
      return UpdateInfo(
        version: version,
        tagName: tag,
        assetName: assetName,
        releaseUrl: '$repoUrl/releases/tag/${Uri.encodeComponent(tag)}',
        releaseNotes: '',
      );
    } finally {
      client.close(force: true);
    }
  }

  Future<bool> _probeApk(String url, AppVersionInfo version) async {
    final client = _newClient(version);
    try {
      final request = await client
          .getUrl(Uri.parse(url))
          .timeout(_probeTimeout);
      request.headers.set(HttpHeaders.rangeHeader, 'bytes=0-1023');
      request.followRedirects = true;
      request.maxRedirects = 5;
      final response = await request.close().timeout(_probeTimeout);
      if (response.statusCode != HttpStatus.ok &&
          response.statusCode != HttpStatus.partialContent) {
        return false;
      }
      final mime = response.headers.contentType?.mimeType.toLowerCase() ?? '';
      if (mime.contains('text/html') || mime.contains('application/json')) {
        return false;
      }
      if (response.contentLength == 0) return false;

      final head = <int>[];
      await for (final chunk in response.timeout(_probeTimeout)) {
        if (chunk.isNotEmpty) {
          head.addAll(chunk.take(2 - head.length));
        }
        if (head.length >= 2) break;
      }
      // APK 是 ZIP 容器，文件头必须是 PK (0x50 0x4B)，可识别 HTML 错误页/空响应。
      return head.length >= 2 && head[0] == 0x50 && head[1] == 0x4B;
    } catch (_) {
      return false;
    } finally {
      client.close(force: true);
    }
  }

  Future<_UpdateState> _getState() {
    return _stateFuture ??= _loadState();
  }

  Future<File> _stateFile() async {
    final dir = await getApplicationSupportDirectory();
    return File('${dir.path}${Platform.pathSeparator}update_state.json');
  }

  Future<_UpdateState> _loadState() async {
    try {
      final file = await _stateFile();
      if (!await file.exists()) return _UpdateState();
      final decoded = jsonDecode(await file.readAsString());
      if (decoded is! Map) return _UpdateState();
      final lastRaw = decoded['lastCheckAt'];
      final prompted = decoded['lastPromptedVersion'];
      return _UpdateState(
        lastCheckAt: lastRaw is String
            ? DateTime.tryParse(lastRaw)?.toUtc()
            : null,
        lastPromptedVersion: prompted is String ? prompted : null,
      );
    } catch (_) {
      return _UpdateState();
    }
  }

  Future<void> _saveState(_UpdateState state) async {
    try {
      final file = await _stateFile();
      await file.parent.create(recursive: true);
      final tmp = File('${file.path}.tmp');
      await tmp.writeAsString(
        jsonEncode({
          'lastCheckAt': state.lastCheckAt?.toUtc().toIso8601String(),
          'lastPromptedVersion': state.lastPromptedVersion,
        }),
        flush: true,
      );
      await tmp.rename(file.path);
    } catch (_) {
      // 状态文件写入失败不应影响更新检查或主流程。
    }
  }
}

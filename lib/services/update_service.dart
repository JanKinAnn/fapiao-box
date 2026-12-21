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

/// 最新 Release 信息。
class UpdateInfo {
  const UpdateInfo({
    required this.version,
    required this.tagName,
    required this.assetName,
    required this.releaseUrl,
    required this.releaseNotes,
    this.assetAvailable = true,
    this.versionCode,
    this.assetDownloadUrl,
    this.sha256,
    this.mirrors = const [],
  });

  /// 去掉前缀 v 与 +build 的版本号，例如 1.0.9。
  final String version;
  final String tagName;

  /// 当前设备 ABI 对应的固定资产名。
  final String assetName;
  final String releaseUrl;
  final String releaseNotes;
  final bool assetAvailable;

  /// 最新版本对应当前设备 ABI 的 versionCode（例如 arm64 为 2010）。
  final String? versionCode;

  /// 固定指向该 tag 的 APK 下载地址（优先来自 GitHub API 或官网 JSON）。
  final String? assetDownloadUrl;

  /// 官网 JSON 中提供的安装包 SHA-256（GitHub API/302 来源时可能为空）。
  final String? sha256;

  /// 官网 JSON 中声明的加速线路前缀，已按域名白名单校验。
  final List<String> mirrors;

  String get display => versionCode == null || versionCode!.isEmpty
      ? 'v$version'
      : 'v$version ($versionCode)';

  UpdateInfo copyWith({
    String? versionCode,
    String? assetDownloadUrl,
    String? sha256,
    List<String>? mirrors,
  }) {
    return UpdateInfo(
      version: version,
      tagName: tagName,
      assetName: assetName,
      releaseUrl: releaseUrl,
      releaseNotes: releaseNotes,
      assetAvailable: assetAvailable,
      versionCode: versionCode ?? this.versionCode,
      assetDownloadUrl: assetDownloadUrl ?? this.assetDownloadUrl,
      sha256: sha256 ?? this.sha256,
      mirrors: mirrors ?? this.mirrors,
    );
  }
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

class _UpdateState {
  _UpdateState({this.lastCheckAt, this.lastPromptedVersion});

  DateTime? lastCheckAt;
  String? lastPromptedVersion;
}

/// 检查更新与下载线路探测服务。
///
/// 检查顺序：GitHub Release API → 官网静态元数据 JSON → Releases 302 跳转；
/// 下载前依次探测加速线路，只有返回 APK 文件头（PK）的线路才会被使用；
/// 所有网络异常都转为失败结果或 null，不向调用方抛出未捕获异常。
class UpdateService {
  UpdateService._();

  static final UpdateService instance = UpdateService._();

  static const String repoOwner = 'JanKinAnn';
  static const String repoName = 'fapiao-box';
  static const String repoUrl = 'https://github.com/$repoOwner/$repoName';
  static const String websiteUrl = 'https://fpbox.email';
  static const String websiteLatestJsonUrl = '$websiteUrl/releases/latest.json';
  static const String apiLatestUrl =
      'https://api.github.com/repos/$repoOwner/$repoName/releases/latest';
  static const String releasesLatestUrl =
      'https://github.com/$repoOwner/$repoName/releases/latest';
  static const String releaseDownloadBase =
      'https://github.com/$repoOwner/$repoName/releases/latest/download/';
  static const String _assetDownloadPrefix =
      'https://github.com/$repoOwner/$repoName/releases/download/';
  static const String _releaseUrlPrefix =
      'https://github.com/$repoOwner/$repoName/releases/tag/';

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
  static const Duration _apiSourceTimeout = Duration(seconds: 6);
  static const Duration _apiReleaseTimeout = Duration(seconds: 4);
  static const Duration _apiBuildTimeout = Duration(seconds: 2);
  static const Duration _websiteTimeout = Duration(seconds: 4);
  static const Duration _redirectTimeout = Duration(seconds: 3);
  static const Duration _probeTimeout = Duration(seconds: 3);
  static const Duration _defaultConnectTimeout = Duration(seconds: 4);
  static const int _maxJsonBodyLength = 256 * 1024;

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

  /// 检查最新正式版本。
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
      info = await _fetchFromApi(current, assetName).timeout(_apiSourceTimeout);
    } catch (_) {
      info = null;
    }

    // GitHub API 主路径可用但构建号读取失败时，用官网 JSON 补全 versionCode。
    if (info != null && info.versionCode == null) {
      final fallback = await _tryFetchWebsiteJson(current, assetName);
      if (fallback != null && fallback.version == info.version) {
        info = info.copyWith(
          versionCode: fallback.versionCode,
          assetDownloadUrl: fallback.assetDownloadUrl,
          sha256: fallback.sha256,
          mirrors: fallback.mirrors,
        );
      }
    }

    info ??= await _tryFetchWebsiteJson(current, assetName);

    if (info == null) {
      try {
        info = await _fetchFromRedirect(
          current,
          assetName,
        ).timeout(_redirectTimeout);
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
    final rawUrl =
        info.assetDownloadUrl ?? '$releaseDownloadBase${info.assetName}';
    final routes = <_Route>[];
    final seenPrefixes = <String>{};

    for (final rawPrefix in info.mirrors) {
      final prefix = _normalizeMirrorPrefix(rawPrefix);
      if (prefix == null || !seenPrefixes.add(prefix)) continue;
      final host = Uri.tryParse(prefix)?.host ?? prefix;
      routes.add(_Route(host, prefix));
    }
    for (final route in _routes) {
      if (route.prefix.isEmpty) continue;
      if (seenPrefixes.add(route.prefix)) routes.add(route);
    }
    routes.add(const _Route('GitHub 直连', ''));

    for (final route in routes) {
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

  static String? _normalizeMirrorPrefix(String raw) {
    final uri = Uri.tryParse(raw.trim());
    if (uri == null || uri.scheme != 'https' || !uri.hasAuthority) return null;
    final host = uri.host.toLowerCase();
    final allowedHost = host == 'ghfast.top' || host.endsWith('.gh-proxy.org');
    if (!allowedHost || uri.hasQuery || uri.hasFragment) return null;
    var text = uri.toString();
    if (!text.endsWith('/')) text = '$text/';
    return text;
  }

  static List<String> _parseMirrors(Object? raw) {
    final result = <String>[];
    if (raw is! List) return result;
    for (final item in raw) {
      if (item is! String) continue;
      final normalized = _normalizeMirrorPrefix(item);
      if (normalized != null && !result.contains(normalized)) {
        result.add(normalized);
        if (result.length >= 10) break;
      }
    }
    return result;
  }

  HttpClient _newClient(AppVersionInfo version, {Duration? connectionTimeout}) {
    return HttpClient()
      ..connectionTimeout = connectionTimeout ?? _defaultConnectTimeout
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
          .timeout(_apiReleaseTimeout);
      request.headers.set(
        HttpHeaders.acceptHeader,
        'application/vnd.github+json',
      );
      request.followRedirects = true;
      final response = await request.close().timeout(_apiReleaseTimeout);
      final body = await utf8
          .decodeStream(response)
          .timeout(_apiReleaseTimeout);
      if (response.statusCode != HttpStatus.ok) return null;

      final decoded = jsonDecode(body);
      if (decoded is! Map<String, dynamic>) return null;
      final tag = (decoded['tag_name'] as String?)?.trim() ?? '';
      if (tag.isEmpty) return null;

      var assetAvailable = false;
      String? assetDownloadUrl;
      final assets = decoded['assets'];
      if (assets is List) {
        for (final item in assets) {
          if (item is! Map) continue;
          if (item['name'] == assetName) {
            assetAvailable = true;
            final rawUrl =
                (item['browser_download_url'] as String?)?.trim() ?? '';
            if (rawUrl.startsWith(_assetDownloadPrefix)) {
              assetDownloadUrl = rawUrl;
            }
            break;
          }
        }
      }
      final version = normalizeVersion(tag);
      final htmlUrl = (decoded['html_url'] as String?)?.trim() ?? '';
      final buildNumber = await _fetchBuildNumber(client, tag);
      return UpdateInfo(
        version: version,
        tagName: tag,
        assetName: assetName,
        releaseUrl: htmlUrl.isNotEmpty
            ? htmlUrl
            : '$repoUrl/releases/tag/${Uri.encodeComponent(tag)}',
        releaseNotes: (decoded['body'] as String? ?? '').trim(),
        assetAvailable: assetAvailable,
        versionCode: _resolveVersionCode(assetName, buildNumber),
        assetDownloadUrl: assetDownloadUrl,
      );
    } finally {
      client.close(force: true);
    }
  }

  /// 从 Release 标签对应的 pubspec.yaml 读取 +build 号。
  Future<int?> _fetchBuildNumber(HttpClient client, String tag) async {
    try {
      final uri = Uri.https(
        'api.github.com',
        '/repos/$repoOwner/$repoName/contents/pubspec.yaml',
        {'ref': tag},
      );
      final request = await client.getUrl(uri).timeout(_apiBuildTimeout);
      request.headers.set(
        HttpHeaders.acceptHeader,
        'application/vnd.github.raw+json',
      );
      request.followRedirects = true;
      final response = await request.close().timeout(_apiBuildTimeout);
      final body = await utf8.decodeStream(response).timeout(_apiBuildTimeout);
      if (response.statusCode != HttpStatus.ok) return null;
      final match = RegExp(
        r'^version:\s*[^\s#]*?\+(\d+)',
        multiLine: true,
      ).firstMatch(body);
      return match == null ? null : int.tryParse(match.group(1)!);
    } catch (_) {
      return null;
    }
  }

  Future<UpdateInfo?> _tryFetchWebsiteJson(
    AppVersionInfo current,
    String assetName,
  ) async {
    try {
      return await _fetchFromWebsiteJson(
        current,
        assetName,
      ).timeout(_websiteTimeout);
    } catch (_) {
      return null;
    }
  }

  /// 读取官网静态元数据 JSON；结构非法返回 null 以继续降级。
  Future<UpdateInfo?> _fetchFromWebsiteJson(
    AppVersionInfo current,
    String assetName,
  ) async {
    final client = _newClient(current);
    try {
      final request = await client
          .getUrl(Uri.parse(websiteLatestJsonUrl))
          .timeout(_websiteTimeout);
      request.headers.set(HttpHeaders.acceptHeader, 'application/json');
      request.headers.set(HttpHeaders.cacheControlHeader, 'no-cache');
      request.followRedirects = true;
      final response = await request.close().timeout(_websiteTimeout);
      final body = await utf8.decodeStream(response).timeout(_websiteTimeout);
      if (response.statusCode != HttpStatus.ok) return null;
      if (body.length > _maxJsonBodyLength) return null;

      final decoded = jsonDecode(body);
      if (decoded is! Map<String, dynamic>) return null;
      final schema = decoded['schema'];
      if (schema != null && schema is! int) return null;

      var rawTag = (decoded['tag'] as String?)?.trim() ?? '';
      var rawVersion = (decoded['version'] as String?)?.trim() ?? '';
      if (rawTag.isEmpty && rawVersion.isNotEmpty) {
        rawTag = 'v${normalizeVersion(rawVersion)}';
      }
      if (rawVersion.isEmpty && rawTag.isNotEmpty) {
        rawVersion = rawTag;
      }
      final version = normalizeVersion(rawVersion);
      if (rawTag.isEmpty || version == '0.0.0') return null;
      final tag = rawTag.startsWith('v') || rawTag.startsWith('V')
          ? rawTag
          : 'v$rawTag';

      final htmlUrl = (decoded['release_url'] as String?)?.trim() ?? '';
      final releaseUrl = htmlUrl.startsWith(_releaseUrlPrefix)
          ? htmlUrl
          : '$_releaseUrlPrefix${Uri.encodeComponent(tag)}';
      final notes = (decoded['notes'] as String? ?? '').trim();
      final assets = decoded['assets'];
      if (assets is! Map) return null;

      final assetRaw = assets[assetName];
      if (assetRaw is! Map) {
        return UpdateInfo(
          version: version,
          tagName: tag,
          assetName: assetName,
          releaseUrl: releaseUrl,
          releaseNotes: notes,
          assetAvailable: false,
        );
      }

      final rawCode = assetRaw['version_code'];
      String? versionCode;
      if (rawCode is int) {
        versionCode = rawCode.toString();
      } else if (rawCode is num &&
          rawCode.isFinite &&
          rawCode == rawCode.truncateToDouble()) {
        versionCode = rawCode.toInt().toString();
      }
      final parsedCode = versionCode == null ? null : int.tryParse(versionCode);
      final sha256 =
          (assetRaw['sha256'] as String?)?.trim().toLowerCase() ?? '';
      final rawUrl = (assetRaw['url'] as String?)?.trim() ?? '';
      if (parsedCode == null || parsedCode <= 0) return null;
      if (!RegExp(r'^[0-9a-f]{64}$').hasMatch(sha256)) return null;
      if (!rawUrl.startsWith(_assetDownloadPrefix)) return null;

      return UpdateInfo(
        version: version,
        tagName: tag,
        assetName: assetName,
        releaseUrl: releaseUrl,
        releaseNotes: notes,
        assetAvailable: true,
        versionCode: versionCode,
        assetDownloadUrl: rawUrl,
        sha256: sha256,
        mirrors: _parseMirrors(decoded['mirrors']),
      );
    } catch (_) {
      return null;
    } finally {
      client.close(force: true);
    }
  }

  /// Flutter split-per-abi 会按 ABI 在 build 号前加偏移（arm64: 2000，x86_64: 4000）。
  static String? _resolveVersionCode(String assetName, int? buildNumber) {
    if (buildNumber == null) return null;
    final int offset;
    if (assetName == assetArm64) {
      offset = 2000;
    } else if (assetName == assetX64) {
      offset = 4000;
    } else {
      return null;
    }
    return '${offset + buildNumber}';
  }

  Future<UpdateInfo?> _fetchFromRedirect(
    AppVersionInfo current,
    String assetName,
  ) async {
    final client = _newClient(current);
    try {
      final request = await client
          .getUrl(Uri.parse(releasesLatestUrl))
          .timeout(_redirectTimeout);
      request.followRedirects = false;
      request.headers.set(HttpHeaders.acceptHeader, 'text/html');
      final response = await request.close().timeout(_redirectTimeout);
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
    final client = _newClient(version, connectionTimeout: _probeTimeout);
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

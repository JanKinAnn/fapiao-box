import 'package:dio/dio.dart';
import 'package:flutter/foundation.dart';

import '../config/api_config.dart';
import '../models/user_state.dart';
import 'token_store.dart';

/// 认证相关异常：code 对应后端 error.code（如 FORBIDDEN_MUST_CHANGE_PASSWORD）
class AuthException implements Exception {
  AuthException(this.code, this.message, {this.statusCode});

  final String code;
  final String message;
  final int? statusCode;

  bool get needsPasswordChange => code == 'FORBIDDEN_MUST_CHANGE_PASSWORD';

  bool get sessionExpired =>
      code == 'REFRESH_INVALID' ||
      code == 'UNAUTHORIZED' ||
      code == 'TOKEN_INVALID';

  @override
  String toString() => 'AuthException($code): $message';
}

/// 网络不可用等异常（保持本地会话，不强踢）
class NetworkUnavailableException implements Exception {
  const NetworkUnavailableException();
}

/// 未注入 API 地址时抛出（例如从源码直接运行但未传 --dart-define）。
class ApiNotConfiguredException implements Exception {
  const ApiNotConfiguredException();

  @override
  String toString() =>
      'API_BASE_URL 未配置：请使用 --dart-define=API_BASE_URL=... 构建后再使用账号与云端功能。';
}

/// 刷新 access token 的结果：
/// - success：已拿到可用 access token（本请求刷新或检测到其他任务已刷新）
/// - invalid：服务端明确返回 401 REFRESH_INVALID，才允许清本地会话
/// - transient：网络/超时/5xx/429/解析异常等临时失败，必须保留本地会话
enum RefreshOutcome { success, invalid, transient }

/// 激活码激活结果：更新后的用户状态 + 本次激活的有效期信息
class ActivationResult {
  const ActivationResult({required this.user, this.duration, this.expiresAt});

  final UserState user;

  /// month / year / forever
  final String? duration;

  /// 到期时间 ISO8601；永久为 null
  final String? expiresAt;
}

/// 后端统一错误响应解析
String? _errorCode(Object? data) {
  if (data is Map && data['error'] is Map) {
    return (data['error'] as Map)['code'] as String?;
  }
  return null;
}

AuthException _parseError(DioException e) {
  final data = e.response?.data;
  if (data is Map && data['error'] is Map) {
    final err = data['error'] as Map;
    return AuthException(
      err['code'] as String? ?? 'UNKNOWN',
      err['message'] as String? ?? '请求失败',
      statusCode: e.response?.statusCode,
    );
  }
  if (e.response?.statusCode == 401) {
    return AuthException('UNAUTHORIZED', '登录状态已失效', statusCode: 401);
  }
  return AuthException('NETWORK_ERROR', '网络异常，请稍后重试');
}

/// 9 个用户端点的封装：
/// - 自动附带 Bearer access token；
/// - 401 自动 single-flight refresh 后重放一次；
/// - refresh 失败抛 AuthException（sessionExpired），由 AuthService 清会话；
/// - 业务错误统一抛 AuthException（含后端 error.code）。
class ApiClient {
  ApiClient._() {
    _dio = Dio(
      BaseOptions(
        baseUrl: ApiConfig.baseUrl,
        connectTimeout: const Duration(seconds: 10),
        receiveTimeout: const Duration(seconds: 15),
        headers: {'Content-Type': 'application/json'},
      ),
    );
  }

  static final ApiClient instance = ApiClient._();

  late Dio _dio;
  Future<RefreshOutcome>? _refreshing;

  /// 刷新成功后回调最新用户，供 AuthService 同步内存状态
  void Function(UserState user)? onUserRefreshed;

  /// 测试用：替换底层 Dio（注入假适配器，避免 widget 测试访问真实网络）
  @visibleForTesting
  void debugSetDio(Dio dio) {
    _dio = dio;
  }

  // ---------- 底层请求 ----------

  bool _isNetworkDioError(DioException e) => e.response == null;

  void _ensureConfigured() {
    if (!ApiConfig.isConfigured) {
      throw const ApiNotConfiguredException();
    }
  }

  Future<T> _request<T>(
    String path, {
    String method = 'GET',
    Object? body,
    bool auth = true,
    T Function(dynamic data)? parse,
  }) async {
    _ensureConfigured();
    Future<Response<dynamic>> send(String? token) async {
      final options = Options(method: method);
      if (auth && token != null) {
        options.headers = {'Authorization': 'Bearer $token'};
      }
      return _dio.request<dynamic>(path, data: body, options: options);
    }

    String? usedToken;
    try {
      final token = auth ? await TokenStore.instance.accessToken : null;
      usedToken = token;
      final res = await send(token);
      if (res.statusCode == 204) {
        return (parse == null ? null : parse(null)) as T;
      }
      return parse == null ? res.data as T : parse(res.data);
    } on DioException catch (e) {
      if (_isNetworkDioError(e)) {
        throw const NetworkUnavailableException();
      }
      if (e.response?.statusCode == 401 && auth && !path.startsWith('/auth/')) {
        final outcome = await _refreshSingleFlight(usedToken);
        if (outcome == RefreshOutcome.invalid) {
          throw AuthException('REFRESH_INVALID', '登录状态已失效，请重新登录');
        }
        if (outcome == RefreshOutcome.transient) {
          throw const NetworkUnavailableException();
        }
        try {
          final token = await TokenStore.instance.accessToken;
          final retry = await send(token);
          if (retry.statusCode == 204) {
            return (parse == null ? null : parse(null)) as T;
          }
          return parse == null ? retry.data as T : parse(retry.data);
        } on DioException catch (e2) {
          if (_isNetworkDioError(e2)) {
            throw const NetworkUnavailableException();
          }
          throw _parseError(e2);
        }
      }
      throw _parseError(e);
    }
  }

  Future<RefreshOutcome> _refreshSingleFlight(String? tokenUsed) {
    final existing = _refreshing;
    if (existing != null) return existing;
    late final Future<RefreshOutcome> tracked;
    tracked = _doRefresh(tokenUsed).whenComplete(() {
      if (identical(_refreshing, tracked)) _refreshing = null;
    });
    _refreshing = tracked;
    return tracked;
  }

  Future<RefreshOutcome> _doRefresh(String? tokenUsed) async {
    if (!ApiConfig.isConfigured) return RefreshOutcome.transient;
    try {
      return await TokenStore.instance.runExclusive(() async {
        final session = await TokenStore.instance.readSession();
        final refreshToken = session?.refreshToken;
        if (refreshToken == null || refreshToken.isEmpty) {
          return RefreshOutcome.invalid;
        }
        // 其他请求/isolate 已刷新出新的 access token：直接复用，避免重复刷新
        if (tokenUsed != null &&
            session!.hasAccessToken &&
            session.accessToken != tokenUsed) {
          return RefreshOutcome.success;
        }

        final Response<dynamic> res;
        try {
          res = await _dio.post<dynamic>(
            '/auth/refresh',
            data: {'refreshToken': refreshToken},
          );
        } on DioException catch (e) {
          // 只有服务端明确返回 401 REFRESH_INVALID 才算会话失效；
          // 其余（断网/超时/5xx/429 等）一律按临时失败处理，绝不清会话。
          if (e.response?.statusCode == 401 &&
              _errorCode(e.response?.data) == 'REFRESH_INVALID') {
            return RefreshOutcome.invalid;
          }
          return RefreshOutcome.transient;
        } catch (_) {
          return RefreshOutcome.transient;
        }

        try {
          final data = res.data;
          if (data is! Map) return RefreshOutcome.transient;
          final map = Map<String, dynamic>.from(data);
          final newAccess = map['accessToken'];
          final newRefresh = map['refreshToken'];
          final userRaw = map['user'];
          if (newAccess is! String ||
              newAccess.isEmpty ||
              newRefresh is! String ||
              newRefresh.isEmpty ||
              userRaw is! Map) {
            return RefreshOutcome.transient;
          }
          final user = UserState.fromJson(Map<String, dynamic>.from(userRaw));
          await TokenStore.instance.saveSession(
            accessToken: newAccess,
            refreshToken: newRefresh,
            user: user,
          );
          onUserRefreshed?.call(user);
          return RefreshOutcome.success;
        } catch (_) {
          return RefreshOutcome.transient;
        }
      });
    } catch (_) {
      // 安全存储/文件锁异常等：保留会话，按临时失败处理
      return RefreshOutcome.transient;
    }
  }

  // ---------- 端点封装（9 个）----------

  /// POST /auth/captcha → {challenge, difficulty, expiresIn}
  Future<Map<String, dynamic>> fetchCaptcha() => _request<Map<String, dynamic>>(
    '/auth/captcha',
    auth: false,
    parse: (d) => Map<String, dynamic>.from(d as Map),
  );

  /// POST /auth/register → {accessToken, refreshToken, user}
  Future<(String, String, UserState)> register({
    required String email,
    required String password,
    String? nickname,
    required String challenge,
    required String nonce,
  }) async {
    final data = await _request<Map<String, dynamic>>(
      '/auth/register',
      method: 'POST',
      auth: false,
      body: {
        'email': email,
        'password': password,
        if (nickname != null && nickname.isNotEmpty) 'nickname': nickname,
        'captcha': {'challenge': challenge, 'nonce': nonce},
      },
      parse: (d) => Map<String, dynamic>.from(d as Map),
    );
    return (
      data['accessToken'] as String,
      data['refreshToken'] as String,
      UserState.fromJson(data['user'] as Map<String, dynamic>),
    );
  }

  /// POST /auth/login → {accessToken, refreshToken, user}
  Future<(String, String, UserState)> login({
    required String email,
    required String password,
  }) async {
    final data = await _request<Map<String, dynamic>>(
      '/auth/login',
      method: 'POST',
      auth: false,
      body: {'email': email, 'password': password},
      parse: (d) => Map<String, dynamic>.from(d as Map),
    );
    return (
      data['accessToken'] as String,
      data['refreshToken'] as String,
      UserState.fromJson(data['user'] as Map<String, dynamic>),
    );
  }

  /// POST /auth/logout（幂等 204）
  Future<void> logout() async {
    try {
      final refresh = await TokenStore.instance.refreshToken;
      await _request<dynamic>(
        '/auth/logout',
        method: 'POST',
        auth: false,
        body: {'refreshToken': refresh},
      );
    } on AuthException {
      // 幂等：失败也继续清本地
    }
  }

  /// GET /me → user
  Future<UserState> me() => _request<UserState>(
    '/me',
    parse: (d) => UserState.fromJson(d as Map<String, dynamic>),
  );

  /// POST /me/password（强制改密时 oldPassword 可省略）
  Future<UserState> changePassword({
    String? oldPassword,
    required String newPassword,
  }) async {
    final refresh = await TokenStore.instance.refreshToken;
    final data = await _request<Map<String, dynamic>>(
      '/me/password',
      method: 'POST',
      body: {
        'oldPassword': ?oldPassword,
        'newPassword': newPassword,
        'refreshToken': ?refresh,
      },
      parse: (d) => Map<String, dynamic>.from(d as Map),
    );
    return UserState.fromJson(data['user'] as Map<String, dynamic>);
  }

  /// POST /me/activate → {user, activation:{duration, expiresAt}}（plan=paid）
  Future<ActivationResult> activate(String code) async {
    final data = await _request<Map<String, dynamic>>(
      '/me/activate',
      method: 'POST',
      body: {'code': code.toUpperCase()},
      parse: (d) => Map<String, dynamic>.from(d as Map),
    );
    final activation = data['activation'];
    return ActivationResult(
      user: UserState.fromJson(data['user'] as Map<String, dynamic>),
      duration: activation is Map ? activation['duration'] as String? : null,
      expiresAt: activation is Map ? activation['expiresAt'] as String? : null,
    );
  }

  /// POST /me/mail-prefix → {user}（付费用户设置 4 位自定义邮箱前缀）
  Future<UserState> setCustomMailPrefix(String prefix) async {
    final data = await _request<Map<String, dynamic>>(
      '/me/mail-prefix',
      method: 'POST',
      body: {'prefix': prefix},
      parse: (d) => Map<String, dynamic>.from(d as Map),
    );
    return UserState.fromJson(data['user'] as Map<String, dynamic>);
  }

  /// DELETE /me/mail-prefix → {user}（付费用户切回原地址，计入每月修改次数）
  Future<UserState> resetCustomMailPrefix() async {
    final data = await _request<Map<String, dynamic>>(
      '/me/mail-prefix',
      method: 'DELETE',
      parse: (d) => Map<String, dynamic>.from(d as Map),
    );
    return UserState.fromJson(data['user'] as Map<String, dynamic>);
  }

  /// DELETE /me（注销账号，软删；幂等 204）
  Future<void> deleteAccount() =>
      _request<dynamic>('/me', method: 'DELETE', parse: (d) => null);
}

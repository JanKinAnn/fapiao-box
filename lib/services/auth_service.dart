import 'dart:async';

import 'package:flutter/material.dart';

import '../models/user_state.dart';
import '../pages/change_password_page.dart';
import '../pages/login_page.dart';
import 'api_client.dart';
import 'token_store.dart';

/// 会话状态（ChangeNotifier）与登录门禁：
/// - restore()：runApp 前从 secure storage 恢复缓存会话；网络不可用不清会话；
/// - ensureLoggedIn(context)：门禁检查，未登录弹提示 → 去登录 → 登录成功自动继续；
/// - handleAuthError(context, e)：统一处理强制改密（403 FORBIDDEN_MUST_CHANGE_PASSWORD）与
///   会话失效（refresh 失败 → 清会话回未登录态）。
class AuthService extends ChangeNotifier {
  AuthService._() {
    ApiClient.instance.onUserRefreshed = _onSessionRefreshed;
  }

  static final AuthService instance = AuthService._();

  UserState? _user;
  bool _restored = false;

  void _onSessionRefreshed(UserState user) {
    if (_user == null) return;
    _user = user;
    notifyListeners();
  }

  UserState? get user => _user;

  bool get restored => _restored;

  bool get isAuthenticated => _user != null;

  bool get isPaid => _user?.isPaid == true;

  /// 测试用：跳过登录门禁（widget 测试无法走真实登录流程）
  @visibleForTesting
  bool bypassGate = false;

  /// 测试用：直接设置缓存用户（不经过 secure storage/网络）
  @visibleForTesting
  void debugSetUser(UserState? user) {
    _user = user;
    notifyListeners();
  }

  /// 本地恢复会话（不访问网络）：有缓存用户立即视为已登录；
  /// 若本地只有 refresh token 而缺少用户缓存，后台尝试用 refresh 重建用户。
  Future<void> restoreLocal() async {
    StoredSession? session;
    try {
      session = await TokenStore.instance.readSession();
    } catch (_) {
      session = null;
    }
    if (session != null) {
      final cached = session.user;
      if (cached != null) {
        _user = cached;
      } else if (session.hasRefreshToken) {
        unawaited(_rebuildUserFromSession());
      }
    }
    _restored = true;
    notifyListeners();
  }

  /// 兼容旧调用：先本地恢复，再静默刷新一次；网络/临时失败保留缓存会话。
  Future<void> restore() async {
    await restoreLocal();
    if (_user != null) {
      await refreshUser();
    }
  }

  Future<void> _rebuildUserFromSession() async {
    try {
      final fresh = await ApiClient.instance.me();
      final stored = await TokenStore.instance.readSession();
      // 等待期间用户已主动退出登录/会话已清空，不再复活
      if (stored == null || !stored.hasRefreshToken) return;
      _user = fresh;
      await TokenStore.instance.updateUser(fresh);
      notifyListeners();
    } on NetworkUnavailableException {
      // 临时网络失败：保留本地 refresh token，下次再试
    } on AuthException catch (e) {
      if (e.sessionExpired) await _clearLocal();
    } catch (_) {
      // 其他异常不主动清会话
    }
  }

  Future<void> _saveSession(
    String access,
    String refresh,
    UserState user,
  ) async {
    await TokenStore.instance.saveSession(
      accessToken: access,
      refreshToken: refresh,
      user: user,
    );
    _user = user;
    notifyListeners();
  }

  Future<void> _clearLocal() async {
    try {
      await TokenStore.instance.clear();
    } catch (_) {}
    _user = null;
    notifyListeners();
  }

  Future<void> login(String email, String password) async {
    final (access, refresh, user) = await ApiClient.instance.login(
      email: email,
      password: password,
    );
    await _saveSession(access, refresh, user);
  }

  Future<void> register({
    required String email,
    required String password,
    String? nickname,
    required String challenge,
    required String nonce,
  }) async {
    final (access, refresh, user) = await ApiClient.instance.register(
      email: email,
      password: password,
      nickname: nickname,
      challenge: challenge,
      nonce: nonce,
    );
    await _saveSession(access, refresh, user);
  }

  /// 退出登录：调 /auth/logout → 清本地会话
  Future<void> logout() async {
    await ApiClient.instance.logout();
    await _clearLocal();
  }

  /// 本地直接清理（网络不可用等场景，仅清本地）
  Future<void> logoutLocalOnly() async {
    await _clearLocal();
  }

  /// 更新缓存的用户状态（激活码激活/改密/修改邮箱前缀成功后）
  Future<void> updateUser(UserState user) async {
    _user = user;
    await TokenStore.instance.updateUser(user);
    notifyListeners();
  }

  /// 主动向服务端拉取最新用户状态（邮箱开通状态/收件地址/套餐有效期等）。
  /// 未登录或网络异常返回 null（保留缓存）；会话失效时清本地会话。
  Future<UserState?> refreshUser() async {
    if (_user == null) return null;
    try {
      final fresh = await ApiClient.instance.me();
      // 等待期间用户已退出登录：不要把旧会话写回存储
      if (_user == null) return null;
      await updateUser(fresh);
      return fresh;
    } on NetworkUnavailableException {
      // 网络不可用/超时/刷新临时失败：保留缓存会话
      return null;
    } on AuthException catch (e) {
      // 仅服务端明确判定会话失效（如 401 REFRESH_INVALID）才清本地
      if (e.sessionExpired) await _clearLocal();
      return null;
    } catch (_) {
      // 其他异常（解析等）不清会话
      return null;
    }
  }

  // ---------- 门禁 ----------

  /// 邮箱功能登录门禁：已登录返回 true；未登录弹提示，去登录成功后返回是否继续。
  /// 返回 false 表示用户放弃（调用方不继续打开邮箱页面）。
  /// 未登录时直接跳转登录/注册页（不做弹窗询问）；
  /// 登录成功返回 true，调用方继续进入目标页面；用户关闭登录页则停留在原页面。
  Future<bool> ensureLoggedIn(BuildContext context) async {
    if (bypassGate || isAuthenticated) return true;
    if (!context.mounted) return false;
    await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        fullscreenDialog: true,
        builder: (_) => const LoginPage(),
      ),
    );
    return isAuthenticated;
  }

  /// 统一处理认证异常：强制改密 → 跳改密页；会话失效 → 清会话；其余交给调用方提示。
  /// 返回 true 表示已内部处理（调用方不应再弹自己的错误提示）。
  Future<bool> handleAuthError(BuildContext context, Object error) async {
    if (error is AuthException) {
      if (error.needsPasswordChange) {
        await _forceChangePassword(context);
        return true;
      }
      if (error.sessionExpired) {
        await _clearLocal();
        if (context.mounted) {
          ScaffoldMessenger.of(context)
              .showSnackBar(const SnackBar(content: Text('登录状态已失效，请重新登录')));
        }
        return true;
      }
    }
    return false;
  }

  /// 强制改密：打开改密页，改密成功前不可继续（后端 403 硬阻断兜底）
  Future<void> _forceChangePassword(BuildContext context) async {
    if (!context.mounted) return;
    ScaffoldMessenger.of(context)
        .showSnackBar(const SnackBar(content: Text('管理员已重置密码，请先修改密码')));
    await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        fullscreenDialog: true,
        builder: (_) => const ChangePasswordPage(forced: true),
      ),
    );
  }
}

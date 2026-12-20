import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:path_provider/path_provider.dart';

import '../models/user_state.dart';

/// 本地会话快照（access token / refresh token / 缓存用户）。
class StoredSession {
  const StoredSession({this.accessToken, this.refreshToken, this.user});

  final String? accessToken;
  final String? refreshToken;
  final UserState? user;

  bool get hasAccessToken => (accessToken ?? '').isNotEmpty;

  bool get hasRefreshToken => (refreshToken ?? '').isNotEmpty;

  bool get hasUser => user != null;
}

/// 令牌与缓存的用户状态读写（flutter_secure_storage）。
/// v2：整个会话一次性写入单个 key（auth_session_v2），避免多 key 分步写入出现半截状态；
/// 同时兼容读取 v1 的三个旧 key 并自动迁移。网络不可用时不清理会话。
class TokenStore {
  TokenStore._();

  static final TokenStore instance = TokenStore._();

  static const _storage = FlutterSecureStorage();

  static const _kSession = 'auth_session_v2';
  static const _kAccess = 'auth_access_token';
  static const _kRefresh = 'auth_refresh_token';
  static const _kUser = 'auth_user_json';

  // 单 isolate 内的串行互斥（跨 isolate 再用文件锁兜底）
  static bool _locked = false;
  static final List<Completer<void>> _waiters = [];
  static const Object _zoneLockKey = Object();
  static String? _lockPath;
  static bool _lockPathResolved = false;

  static Future<String?> _resolveLockPath() async {
    if (_lockPathResolved) return _lockPath;
    _lockPathResolved = true;
    // flutter test 中平台插件/真实文件 IO 不可依赖，仅保留进程内队列。
    if (Platform.environment['FLUTTER_TEST'] == 'true') {
      _lockPath = null;
      return _lockPath;
    }
    try {
      final dir = await getApplicationSupportDirectory();
      await dir.create(recursive: true);
      _lockPath = '${dir.path}${Platform.pathSeparator}auth_session.lock';
    } catch (_) {
      // 测试环境/插件不可用时降级为进程内队列
      _lockPath = null;
    }
    return _lockPath;
  }

  /// 在会话锁内执行 [action]：同一 isolate 串行排队，并尽量用应用私有锁文件跨 isolate 互斥；
  /// 支持同 Zone 内重入（例如刷新流程持有锁时再调用 saveSession）。
  Future<T> runExclusive<T>(Future<T> Function() action) async {
    if (Zone.current[_zoneLockKey] == true) return action();
    if (_locked) {
      final waiter = Completer<void>();
      _waiters.add(waiter);
      await waiter.future;
    } else {
      _locked = true;
    }
    RandomAccessFile? raf;
    try {
      final path = await _resolveLockPath();
      if (path != null) {
        try {
          final file = File(path);
          await file.parent.create(recursive: true);
          raf = await file.open(mode: FileMode.append);
          await raf.lock(FileLock.exclusive);
        } catch (_) {
          try {
            await raf?.close();
          } catch (_) {}
          raf = null;
        }
      }
      return await runZoned(action, zoneValues: {_zoneLockKey: true});
    } finally {
      if (raf != null) {
        try {
          await raf.unlock();
        } catch (_) {}
        try {
          await raf.close();
        } catch (_) {}
      }
      if (_waiters.isNotEmpty) {
        _waiters.removeAt(0).complete();
      } else {
        _locked = false;
      }
    }
  }

  static String _encodeSession(StoredSession session) => jsonEncode({
    'accessToken': session.accessToken,
    'refreshToken': session.refreshToken,
    'user': session.user?.toJson(),
  });

  static StoredSession? _decodeSession(String raw) {
    try {
      final decoded = jsonDecode(raw);
      if (decoded is! Map) return null;
      final map = Map<String, dynamic>.from(decoded);
      final access = map['accessToken'];
      final refresh = map['refreshToken'];
      final userRaw = map['user'];
      UserState? user;
      if (userRaw is Map) {
        try {
          user = UserState.fromJson(Map<String, dynamic>.from(userRaw));
        } catch (_) {
          user = null;
        }
      }
      final session = StoredSession(
        accessToken: access is String && access.isNotEmpty ? access : null,
        refreshToken: refresh is String && refresh.isNotEmpty ? refresh : null,
        user: user,
      );
      if (!session.hasAccessToken &&
          !session.hasRefreshToken &&
          !session.hasUser) {
        return null;
      }
      return session;
    } catch (_) {
      return null;
    }
  }

  Future<StoredSession?> _readLegacyAndMigrate() async {
    String? access;
    String? refresh;
    String? rawUser;
    try {
      access = await _storage.read(key: _kAccess);
      refresh = await _storage.read(key: _kRefresh);
      rawUser = await _storage.read(key: _kUser);
    } catch (_) {
      return null;
    }
    UserState? user;
    if (rawUser != null && rawUser.isNotEmpty) {
      try {
        final decoded = jsonDecode(rawUser);
        if (decoded is Map) {
          user = UserState.fromJson(Map<String, dynamic>.from(decoded));
        }
      } catch (_) {
        user = null;
      }
    }
    final session = StoredSession(
      accessToken: (access ?? '').isNotEmpty ? access : null,
      refreshToken: (refresh ?? '').isNotEmpty ? refresh : null,
      user: user,
    );
    if (!session.hasAccessToken &&
        !session.hasRefreshToken &&
        !session.hasUser) {
      return null;
    }
    // 迁移为 v2 单 key 并清理旧 key（失败不阻塞读取）
    try {
      await _storage.write(key: _kSession, value: _encodeSession(session));
      await _deleteLegacyKeys();
    } catch (_) {}
    return session;
  }

  Future<void> _deleteLegacyKeys() async {
    for (final key in const [_kAccess, _kRefresh, _kUser]) {
      try {
        await _storage.delete(key: key);
      } catch (_) {}
    }
  }

  /// 读取完整本地会话；优先 v2，缺失时回退旧版三 key 并自动迁移。
  Future<StoredSession?> readSession() async {
    try {
      final raw = await _storage.read(key: _kSession);
      if (raw != null && raw.isNotEmpty) {
        final session = _decodeSession(raw);
        if (session != null) return session;
      }
      return await _readLegacyAndMigrate();
    } catch (_) {
      return null;
    }
  }

  Future<void> saveSession({
    required String accessToken,
    required String refreshToken,
    required UserState user,
  }) {
    return runExclusive(() async {
      await _storage.write(
        key: _kSession,
        value: _encodeSession(
          StoredSession(
            accessToken: accessToken,
            refreshToken: refreshToken,
            user: user,
          ),
        ),
      );
      await _deleteLegacyKeys();
    });
  }

  Future<String?> get accessToken async => (await readSession())?.accessToken;

  Future<String?> get refreshToken async => (await readSession())?.refreshToken;

  /// 缓存的用户状态；缺失或解析失败返回 null（不抛错）
  Future<UserState?> readUser() async => (await readSession())?.user;

  /// 仅更新 user 字段，保留当前最新 token，避免覆盖并发刷新结果。
  Future<void> updateUser(UserState user) {
    return runExclusive(() async {
      final current = await readSession();
      final next = StoredSession(
        accessToken: current?.accessToken,
        refreshToken: current?.refreshToken,
        user: user,
      );
      await _storage.write(key: _kSession, value: _encodeSession(next));
      await _deleteLegacyKeys();
    });
  }

  /// 清除全部本地会话（退出登录/注销/服务端明确判定会话失效时调用）
  Future<void> clear() {
    return runExclusive(() async {
      await _storage.delete(key: _kSession);
      await _deleteLegacyKeys();
    });
  }

  @visibleForTesting
  static void debugResetLockState() {
    _locked = false;
    _waiters.clear();
    _lockPath = null;
    _lockPathResolved = false;
  }
}

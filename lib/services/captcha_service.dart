import 'dart:convert';
import 'dart:isolate';

import 'package:crypto/crypto.dart';

import 'api_client.dart';

/// 注册人机验证（自研 SHA-256 PoW，协议参考 Cap 思路）：
/// 1. 注册页加载 → GET /auth/captcha 获取 challenge + difficulty；
/// 2. 后台 Isolate 穷举 nonce（SHA-256(challenge + nonce) 十六进制前导零达标），不阻塞 UI；
/// 3. 提交注册时携带 challenge + nonce。
class CaptchaService {
  CaptchaService._();

  static final CaptchaService instance = CaptchaService._();

  /// 请求新挑战；失败返回 null
  Future<CaptchaChallenge?> fetchChallenge() async {
    try {
      final data = await ApiClient.instance.fetchCaptcha();
      return CaptchaChallenge(
        challenge: data['challenge'] as String,
        difficulty: data['difficulty'] as int? ?? 5,
        expiresIn: data['expiresIn'] as int? ?? 300,
      );
    } on AuthException {
      return null;
    } on NetworkUnavailableException {
      return null;
    }
  }

  /// Isolate 后台线程解题；取消/失败返回 null
  Future<String?> solve(String challenge, int difficulty) async {
    try {
      return await Isolate.run(() => _solveSync(challenge, difficulty));
    } catch (_) {
      return null;
    }
  }
}

class CaptchaChallenge {
  const CaptchaChallenge({
    required this.challenge,
    required this.difficulty,
    required this.expiresIn,
  });

  final String challenge;
  final int difficulty;
  final int expiresIn;
}

// ---------- Isolate 内纯函数 ----------

int _leadingZeroHex(String hex) {
  var n = 0;
  while (n < hex.length && hex.codeUnitAt(n) == 0x30) {
    n += 1;
  }
  return n;
}

String _sha256Hex(String input) {
  final digest = sha256.convert(utf8.encode(input));
  return digest.toString();
}

/// 测试用：与后端相同的 SHA-256 十六进制输出
String sha256HexForTest(String input) => _sha256Hex(input);

/// 穷举 nonce：SHA-256(challenge + nonce) 前导零 ≥ difficulty。
/// 与后端约定：直接拼接 challenge + nonce（无分隔符），nonce 为十进制字符串。
String? _solveSync(String challenge, int difficulty) {
  // 超时保护：difficulty 过高时避免无限计算
  final deadline = DateTime.now().add(const Duration(seconds: 60));
  var nonce = 0;
  while (DateTime.now().isBefore(deadline)) {
    final candidate = nonce.toString();
    if (_leadingZeroHex(_sha256Hex(challenge + candidate)) >= difficulty) {
      return candidate;
    }
    nonce += 1;
  }
  return null;
}

/// 测试辅助：同步解题（difficulty 小时可用）
String? solveForTest(String challenge, int difficulty) => _solveSync(challenge, difficulty);

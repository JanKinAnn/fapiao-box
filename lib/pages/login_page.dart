import 'package:flutter/material.dart';

import '../services/api_client.dart';
import '../services/auth_service.dart';
import '../services/captcha_service.dart';
import 'change_password_page.dart';

/// 登录 / 注册页（fullscreenDialog；登录后返回上一页继续原操作）
class LoginPage extends StatefulWidget {
  const LoginPage({super.key, this.initialTab = LoginTab.login});

  /// 初始 Tab：登录 or 注册（主页三点菜单可分别直达）
  final LoginTab initialTab;

  @override
  State<LoginPage> createState() => _LoginPageState();
}

enum LoginTab { login, register }

class _LoginPageState extends State<LoginPage> {
  final _emailCtrl = TextEditingController();
  final _passwordCtrl = TextEditingController();
  final _nicknameCtrl = TextEditingController();
  late bool _tabLogin;
  bool _busy = false;
  bool _obscure = true;

  // 注册人机验证状态
  String? _challenge;
  String? _nonce;
  bool _solving = false;
  bool _captchaFailed = false;

  @override
  void initState() {
    super.initState();
    _tabLogin = widget.initialTab == LoginTab.login;
    _prepareCaptcha();
  }

  @override
  void dispose() {
    _emailCtrl.dispose();
    _passwordCtrl.dispose();
    _nicknameCtrl.dispose();
    super.dispose();
  }

  /// 获取 challenge 并在后台 Isolate 解题（失败自动重试一次）
  Future<void> _prepareCaptcha() async {
    setState(() {
      _solving = true;
      _captchaFailed = false;
      _nonce = null;
    });
    for (var attempt = 0; attempt < 2; attempt += 1) {
      final challenge = await CaptchaService.instance.fetchChallenge();
      if (challenge == null) {
        if (mounted) setState(() => _captchaFailed = true);
        continue;
      }
      final nonce = await CaptchaService.instance.solve(
        challenge.challenge, challenge.difficulty);
      if (nonce != null && mounted) {
        setState(() {
          _challenge = challenge.challenge;
          _nonce = nonce;
        });
        break;
      }
      if (mounted) setState(() => _captchaFailed = true);
    }
    if (mounted) setState(() => _solving = false);
  }

  /// 不依赖正则的简单邮箱校验（避免歧义，后端仍会严格校验）
  String? _validateEmail(String value) {
    final v = value.trim();
    if (v.isEmpty) return '请输入邮箱';
    final at = v.indexOf('@');
    if (at <= 0 || at != v.lastIndexOf('@')) return '邮箱格式不正确';
    if (v.contains(' ')) return '邮箱格式不正确';
    final domain = v.substring(at + 1);
    if (!domain.contains('.') ||
        domain.startsWith('.') ||
        domain.endsWith('.')) {
      return '邮箱格式不正确';
    }
    return null;
  }

  Future<void> _submit() async {
    if (_busy) return;
    final email = _emailCtrl.text.trim();
    final password = _passwordCtrl.text;
    if (_validateEmail(email) != null || password.isEmpty) {
      _toast('请填写正确的邮箱和密码');
      return;
    }
    if (password.length < 8) {
      _toast('密码至少需要 8 位');
      return;
    }
    setState(() => _busy = true);
    try {
      if (_tabLogin) {
        await AuthService.instance.login(email, password);
      } else {
        if (_nonce == null || _challenge == null) {
          _toast('人机验证未完成，请稍候');
          await _prepareCaptcha();
          return;
        }
        await AuthService.instance.register(
          email: email,
          password: password,
          nickname: _nicknameCtrl.text.trim(),
          challenge: _challenge!,
          nonce: _nonce!,
        );
      }
      if (!mounted) return;
      final user = AuthService.instance.user;
      if (user != null && user.mustChangePassword) {
        // 管理员已重置密码：登录后强制进改密页
        await Navigator.of(context).push<bool>(
          MaterialPageRoute(
            fullscreenDialog: true,
            builder: (_) => const ChangePasswordPage(forced: true),
          ),
        );
        if (mounted) Navigator.of(context).pop(true);
        return;
      }
      Navigator.of(context).pop(true);
    } on AuthException catch (e) {
      _toast(e.message);
    } on NetworkUnavailableException {
      _toast('网络不可用，请检查网络后重试');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _toast(String msg) {
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(msg)));
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(title: const Text('登录')),
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.fromLTRB(20, 8, 20, 24),
          children: [
            SegmentedButton<bool>(
              segments: const [
                ButtonSegment(value: true, label: Text('登录')),
                ButtonSegment(value: false, label: Text('注册')),
              ],
              selected: {_tabLogin},
              onSelectionChanged: (s) {
                setState(() => _tabLogin = s.first);
                if (!_tabLogin && _nonce == null && !_solving) _prepareCaptcha();
              },
            ),
            const SizedBox(height: 20),
            if (!_tabLogin)
              Padding(
                padding: const EdgeInsets.only(bottom: 14),
                child: Text(
                  '注册后服务器会分配一个接收发票邮件的地址',
                  style: Theme.of(context).textTheme.bodySmall
                      ?.copyWith(color: scheme.onSurfaceVariant),
                ),
              ),
            TextField(
              controller: _emailCtrl,
              keyboardType: TextInputType.emailAddress,
              autocorrect: false,
              decoration: const InputDecoration(
                labelText: '邮箱',
                prefixIcon: Icon(Icons.mail_outline),
              ),
            ),
            const SizedBox(height: 14),
            TextField(
              controller: _passwordCtrl,
              obscureText: _obscure,
              decoration: InputDecoration(
                labelText: '密码',
                helperText: '至少 8 位',
                prefixIcon: const Icon(Icons.lock_outline),
                suffixIcon: IconButton(
                  icon: Icon(_obscure ? Icons.visibility_off : Icons.visibility),
                  onPressed: () => setState(() => _obscure = !_obscure),
                ),
              ),
            ),
            if (!_tabLogin) ...[
              const SizedBox(height: 14),
              TextField(
                controller: _nicknameCtrl,
                decoration: const InputDecoration(
                  labelText: '昵称（可选）',
                  prefixIcon: Icon(Icons.person_outline),
                ),
              ),
              const SizedBox(height: 14),
              _buildCaptchaStatus(),
            ],
            const SizedBox(height: 22),
            FilledButton(
              onPressed: _busy || (_solving && !_tabLogin) ? null : _submit,
              style: FilledButton.styleFrom(
                padding: const EdgeInsets.symmetric(vertical: 14),
              ),
              child: _busy
                  ? const SizedBox(
                      width: 20,
                      height: 20,
                      child: CircularProgressIndicator(strokeWidth: 2),
                    )
                  : Text(_tabLogin ? '登录' : '注册并登录'),
            ),
            if (!_tabLogin) ...[
              const SizedBox(height: 10),
              Text(
                '注册即代表同意：业务数据（项目/费用/发票附件）仅存本机，'
                '服务器只保存账号状态与权益。',
                style: Theme.of(context).textTheme.bodySmall
                    ?.copyWith(color: scheme.onSurfaceVariant),
              ),
            ],
          ],
        ),
      ),
    );
  }

  Widget _buildCaptchaStatus() {
    final scheme = Theme.of(context).colorScheme;
    if (_solving) {
      return Row(
        children: [
          const SizedBox(
            width: 16,
            height: 16,
            child: CircularProgressIndicator(strokeWidth: 2),
          ),
          const SizedBox(width: 8),
          Text('人机验证计算中…（后台进行，不阻塞操作）',
              style: Theme.of(context).textTheme.bodySmall),
        ],
      );
    }
    if (_nonce != null) {
      return Row(
        children: [
          Icon(Icons.check_circle_outline, size: 18, color: scheme.primary),
          const SizedBox(width: 8),
          Text('人机验证完成',
              style: Theme.of(context)
                  .textTheme
                  .bodySmall
                  ?.copyWith(color: scheme.primary)),
        ],
      );
    }
    return Row(
      children: [
        Icon(Icons.error_outline, size: 18, color: scheme.error),
        const SizedBox(width: 8),
        Expanded(
          child: Text(
            _captchaFailed ? '验证服务暂时不可用' : '等待人机验证…',
            style: Theme.of(context).textTheme.bodySmall,
          ),
        ),
        TextButton(
          onPressed: _solving ? null : _prepareCaptcha,
          child: const Text('重试'),
        ),
      ],
    );
  }
}

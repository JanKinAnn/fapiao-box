import 'package:flutter/material.dart';

import '../services/api_client.dart';
import '../services/auth_service.dart';

/// 修改密码页：
/// - 普通改密（设置页入口）：需旧密码；
/// - 强制改密（管理员重置后 forced=true）：无需旧密码，改密前不可继续使用。
class ChangePasswordPage extends StatefulWidget {
  const ChangePasswordPage({super.key, this.forced = false});

  final bool forced;

  @override
  State<ChangePasswordPage> createState() => _ChangePasswordPageState();
}

class _ChangePasswordPageState extends State<ChangePasswordPage> {
  final _oldCtrl = TextEditingController();
  final _newCtrl = TextEditingController();
  final _confirmCtrl = TextEditingController();
  bool _busy = false;

  @override
  void dispose() {
    _oldCtrl.dispose();
    _newCtrl.dispose();
    _confirmCtrl.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    if (_busy) return;
    final oldPassword = _oldCtrl.text;
    final newPassword = _newCtrl.text;
    final confirm = _confirmCtrl.text;
    if (!widget.forced && oldPassword.isEmpty) {
      _toast('请输入旧密码');
      return;
    }
    if (newPassword.length < 8) {
      _toast('新密码至少需要 8 位');
      return;
    }
    if (newPassword != confirm) {
      _toast('两次输入的新密码不一致');
      return;
    }
    if (!widget.forced && oldPassword == newPassword) {
      _toast('新密码不能与旧密码相同');
      return;
    }
    setState(() => _busy = true);
    try {
      final user = await ApiClient.instance.changePassword(
        oldPassword: widget.forced ? null : oldPassword,
        newPassword: newPassword,
      );
      await AuthService.instance.updateUser(user);
      if (!mounted) return;
      _toast('密码已修改');
      Navigator.of(context).pop(true);
    } on AuthException catch (e) {
      if (await AuthService.instance.handleAuthError(context, e)) return;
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
      appBar: AppBar(
        title: Text(widget.forced ? '设置新密码' : '修改密码'),
        automaticallyImplyLeading: !widget.forced,
      ),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(20, 12, 20, 24),
        children: [
          if (widget.forced)
            Padding(
              padding: const EdgeInsets.only(bottom: 14),
              child: Row(
                children: [
                  Icon(Icons.warning_amber_rounded, color: scheme.error, size: 20),
                  const SizedBox(width: 8),
                  Expanded(
                    child: Text(
                      '管理员已重置密码，请设置新密码后才能继续使用。',
                      style: Theme.of(context).textTheme.bodySmall
                          ?.copyWith(color: scheme.error),
                    ),
                  ),
                ],
              ),
            ),
          if (!widget.forced) ...[
            TextField(
              controller: _oldCtrl,
              obscureText: true,
              decoration: const InputDecoration(
                labelText: '旧密码',
                prefixIcon: Icon(Icons.lock_outline),
              ),
            ),
            const SizedBox(height: 14),
          ],
          TextField(
            controller: _newCtrl,
            obscureText: true,
            decoration: const InputDecoration(
              labelText: '新密码',
              helperText: '至少 8 位',
              prefixIcon: Icon(Icons.lock_reset_outlined),
            ),
          ),
          const SizedBox(height: 14),
          TextField(
            controller: _confirmCtrl,
            obscureText: true,
            decoration: const InputDecoration(
              labelText: '再次输入新密码',
              prefixIcon: Icon(Icons.lock_reset_outlined),
            ),
          ),
          const SizedBox(height: 22),
          FilledButton(
            onPressed: _busy ? null : _submit,
            style: FilledButton.styleFrom(
              padding: const EdgeInsets.symmetric(vertical: 14),
            ),
            child: _busy
                ? const SizedBox(
                    width: 20,
                    height: 20,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  )
                : const Text('确认修改'),
          ),
        ],
      ),
    );
  }
}

import 'package:flutter/material.dart';

import '../models/user_state.dart';
import '../services/api_client.dart';
import '../services/auth_service.dart';

/// 激活码激活页（登录后从账号与权益/邮箱设置页进入）：
/// 按激活码有效期升级付费会员（1 个月 / 1 年 / 永久），解锁 4 位自定义邮箱前缀
class ActivatePage extends StatefulWidget {
  const ActivatePage({super.key});

  @override
  State<ActivatePage> createState() => _ActivatePageState();
}

class _ActivatePageState extends State<ActivatePage> {
  final _codeCtrl = TextEditingController();
  bool _busy = false;

  @override
  void dispose() {
    _codeCtrl.dispose();
    super.dispose();
  }

  Future<void> _activate() async {
    if (_busy) return;
    final code = _codeCtrl.text.trim();
    if (code.isEmpty) {
      _toast('请输入激活码');
      return;
    }
    setState(() => _busy = true);
    try {
      final result = await ApiClient.instance.activate(code);
      await AuthService.instance.updateUser(result.user);
      if (!mounted) return;
      final duration = result.duration ?? result.user.purchase.duration;
      final expiresDate =
          formatExpiryDate(result.expiresAt ?? result.user.purchase.expiresAt);
      final String validity;
      if (duration == 'forever' || (duration == null && expiresDate == null)) {
        validity = '永久有效';
      } else if (expiresDate != null) {
        final label = durationLabel(duration);
        validity =
            '${label.isNotEmpty ? '$label，' : ''}有效期至 $expiresDate';
      } else {
        validity = durationLabel(duration);
      }
      await showDialog<void>(
        context: context,
        builder: (dialogContext) => AlertDialog(
          title: const Text('激活成功'),
          content: Text(
            '付费会员已生效：$validity。\n\n'
            '已解锁「自定义邮箱前缀」，可在「邮箱设置」中设置 4 位专属邮箱前缀。',
          ),
          actions: [
            FilledButton(
              onPressed: () => Navigator.pop(dialogContext),
              child: const Text('知道了'),
            ),
          ],
        ),
      );
      if (mounted) Navigator.of(context).pop(true);
    } on AuthException catch (e) {
      if (!mounted) return;
      if (await AuthService.instance.handleAuthError(context, e)) return;
      if (mounted) _toast(e.message);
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
      appBar: AppBar(title: const Text('激活码激活')),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(20, 12, 20, 24),
        children: [
          Text(
            '输入激活码后，账号将升级为付费会员：按激活码有效期（1 个月 / 1 年 / 永久）生效，'
            '并解锁「自定义邮箱前缀」，可设置 4 位专属邮箱前缀。',
            style: Theme.of(context)
                .textTheme
                .bodySmall
                ?.copyWith(color: scheme.onSurfaceVariant),
          ),
          const SizedBox(height: 16),
          TextField(
            controller: _codeCtrl,
            autocorrect: false,
            textCapitalization: TextCapitalization.characters,
            decoration: const InputDecoration(
              labelText: '激活码',
              hintText: 'XXXX-XXXX-XXXX-XXXX',
              prefixIcon: Icon(Icons.key_outlined),
            ),
          ),
          const SizedBox(height: 20),
          FilledButton.icon(
            onPressed: _busy ? null : _activate,
            icon: _busy
                ? const SizedBox(
                    width: 18,
                    height: 18,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  )
                : const Icon(Icons.verified_outlined),
            label: const Text('激活'),
          ),
        ],
      ),
    );
  }
}

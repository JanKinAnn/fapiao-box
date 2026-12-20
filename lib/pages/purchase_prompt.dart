import 'package:flutter/material.dart';

import '../services/auth_service.dart';
import 'activate_page.dart';
import 'login_page.dart';

/// 未购买（或未登录）点击权益入口时的统一购买提示。
/// 已登录 → 提示去激活；未登录 → 提示去登录。
Future<void> showPurchasePrompt(
  BuildContext context, {
  required String feature,
}) async {
  final user = AuthService.instance.user;
  final title = user == null ? '请先登录' : '需要购买权益';
  final content = user == null
      ? '「$feature」为已购权益，请先登录账号后再解锁。'
      : '「$feature」为已购权益，当前账号尚未购买。\n输入激活码即可解锁（支付功能二期上线）。';
  final actionLabel = user == null ? '去登录' : '去激活';

  final ok = await showDialog<bool>(
    context: context,
    builder: (dialogContext) => AlertDialog(
      title: Text(title),
      content: Text(content),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(dialogContext, false),
          child: const Text('取消'),
        ),
        FilledButton(
          onPressed: () => Navigator.pop(dialogContext, true),
          child: Text(actionLabel),
        ),
      ],
    ),
  );
  if (ok != true || !context.mounted) return;
  await Navigator.of(context).push(
    MaterialPageRoute(
      builder: (_) => user == null ? const LoginPage() : const ActivatePage(),
    ),
  );
}

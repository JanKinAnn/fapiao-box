import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models/user_state.dart';
import '../services/api_client.dart';
import '../services/auth_service.dart';
import '../services/db_service.dart';
import '../services/file_service.dart';
import 'change_password_page.dart';
import 'purchase_prompt.dart';

/// 邮箱设置页：当前收件地址（大号复制按钮）、原地址说明、套餐与自定义 4 位前缀、数据管理。
/// 收件邮箱由发票盒子服务端统一分配（IMAP 凭据随账号下发），
/// 设置自定义前缀后原地址仍保持有效；自定义前缀每月最多修改 3 次，每次修改前均有提示确认。
class MailSettingsPage extends StatefulWidget {
  const MailSettingsPage({super.key});

  @override
  State<MailSettingsPage> createState() => _MailSettingsPageState();
}

class _MailSettingsPageState extends State<MailSettingsPage> {
  bool _refreshing = false;

  @override
  void initState() {
    super.initState();
    AuthService.instance.addListener(_onAuthChanged);
    // 会话恢复后仍处于强制改密状态（管理员重置过密码）：进设置页即引导改密
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final user = AuthService.instance.user;
      if (user != null && user.mustChangePassword && mounted) {
        _openChangePassword(forced: true);
      }
      if (user != null) _refreshStatus();
    });
  }

  void _onAuthChanged() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    AuthService.instance.removeListener(_onAuthChanged);
    super.dispose();
  }

  /// 向服务端刷新邮箱开通状态/收件地址/修改额度/套餐有效期
  Future<void> _refreshStatus({bool showToast = false}) async {
    if (_refreshing) return;
    if (mounted) setState(() => _refreshing = true);
    final fresh = await AuthService.instance.refreshUser();
    if (!mounted) return;
    setState(() => _refreshing = false);
    if (showToast) {
      _toast(fresh != null ? '信息已更新' : '刷新失败，请检查网络');
    }
  }

  Future<void> _openChangePassword({bool forced = false}) async {
    await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        fullscreenDialog: true,
        builder: (_) => ChangePasswordPage(forced: forced),
      ),
    );
  }

  /// 重置邮箱：清空本地邮件列表与删除记录，下次同步重新拉取全部邮件
  /// （不影响已导入的费用/项目数据）
  Future<void> _resetMailbox() async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('重置邮箱'),
        content: const Text(
          '将清空本地已同步的邮件列表与删除记录，'
          '下次同步会重新拉取全部邮件（含之前删除过的）。已导入的费用不受影响。',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            style: FilledButton.styleFrom(
              backgroundColor: Theme.of(context).colorScheme.error,
            ),
            child: const Text('重置'),
          ),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    final files = await DbService.instance.resetMailbox();
    for (final f in files) {
      await FileService.instance.delete(f);
    }
    if (mounted) _toast('已重置，请下拉同步重新拉取邮件');
  }

  /// 本月修改次数已用完提示
  Future<void> _showQuotaExhausted(UserState user) async {
    final quota = user.mailAccount.changeQuota;
    final reset = quota.resetDate ?? formatExpiryDate(quota.resetsAt);
    await showDialog<void>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('本月修改次数已用完'),
        content: Text(
          '自定义邮箱前缀每月最多修改 ${quota.limit} 次，本月已修改 ${quota.used} 次。'
          '${reset != null && reset.isNotEmpty ? '\n\n将于 $reset 重置。' : '\n\n下月自动重置。'}',
        ),
        actions: [
          FilledButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('知道了'),
          ),
        ],
      ),
    );
  }

  /// 付费用户设置 4 位自定义邮箱前缀（先拉取最新额度，再弹窗校验与二次确认）
  Future<void> _openCustomPrefix(UserState user) async {
    if (!user.isPaid) {
      await showPurchasePrompt(context, feature: '自定义邮箱前缀');
      if (mounted) await _refreshStatus();
      return;
    }
    // 以服务端最新额度为准
    final fresh = await AuthService.instance.refreshUser() ?? user;
    if (!mounted) return;
    if (!fresh.isPaid) {
      await showPurchasePrompt(context, feature: '自定义邮箱前缀');
      if (mounted) await _refreshStatus();
      return;
    }
    if (fresh.mailAccount.changeQuota.isExhausted) {
      await _showQuotaExhausted(fresh);
      return;
    }
    final changed = await showDialog<bool>(
      context: context,
      barrierDismissible: false,
      builder: (_) => _PrefixDialog(user: fresh),
    );
    if (!mounted || changed == null) return;
    if (changed) {
      final updated = AuthService.instance.user;
      final remaining = updated?.mailAccount.changeQuota.remaining;
      final addr = updated?.mailAddress ?? '';
      _toast(
        remaining != null
            ? '已更新收件地址：$addr，本月还可修改 $remaining 次'
            : '已更新收件地址：$addr',
      );
    } else {
      _toast('收件地址未变化');
    }
  }

  /// 切回原地址（清除自定义/管理员前缀）；计入每月修改次数，操作前提示剩余次数
  Future<void> _resetPrefix(UserState user) async {
    final fresh = await AuthService.instance.refreshUser() ?? user;
    if (!mounted) return;
    final quota = fresh.mailAccount.changeQuota;
    if (quota.isExhausted) {
      await _showQuotaExhausted(fresh);
      return;
    }
    final originalAddress = fresh.mailAccount.originalAddress ?? '';
    final remainingAfter = quota.remaining > 0 ? quota.remaining - 1 : 0;
    final ok = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('切回原地址'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              fresh.mailAccount.hasAdminPrefix
                  ? '管理员设置的前缀将不再作为收件地址，当前地址切换为原地址：'
                  : '自定义前缀将不再作为收件地址，当前地址切换为原地址：',
            ),
            const SizedBox(height: 6),
            SelectableText(
              originalAddress,
              style: const TextStyle(fontWeight: FontWeight.w700),
            ),
            const SizedBox(height: 10),
            Text(
              '原地址始终有效。此操作计入每月修改次数：本月已修改 ${quota.used} 次，'
              '操作后还可修改 $remainingAfter 次（每月最多 ${quota.limit} 次）。',
              style: Theme.of(context).textTheme.bodySmall?.copyWith(
                color: Theme.of(context).colorScheme.onSurfaceVariant,
              ),
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('确认切回'),
          ),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    try {
      final updated = await ApiClient.instance.resetCustomMailPrefix();
      await AuthService.instance.updateUser(updated);
      if (mounted) {
        _toast(
          '已切回原地址：${updated.mailAddress ?? ''}，'
          '本月还可修改 ${updated.mailAccount.changeQuota.remaining} 次',
        );
      }
    } on AuthException catch (e) {
      if (!mounted) return;
      if (await AuthService.instance.handleAuthError(context, e)) return;
      if (mounted) _toast(e.message);
    } on NetworkUnavailableException {
      if (mounted) _toast('网络不可用，请稍后重试');
    }
  }

  void _toast(String msg) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(msg)));
  }

  /// 复制地址（默认复制当前收件地址）
  Future<void> _copyAddress(
    String? address, {
    String emptyMsg = '暂无收件地址',
    String toast = '已复制收件地址',
  }) async {
    if (address == null || address.isEmpty) {
      _toast(emptyMsg);
      return;
    }
    await Clipboard.setData(ClipboardData(text: address));
    if (mounted) _toast(toast);
  }

  @override
  Widget build(BuildContext context) {
    final user = AuthService.instance.user;
    final titleStyle = Theme.of(context).textTheme.titleSmall
        ?.copyWith(fontWeight: FontWeight.w600);
    return Scaffold(
      appBar: AppBar(
        title: const Text('邮箱设置'),
        actions: [
          if (user != null)
            IconButton(
              tooltip: '刷新状态',
              onPressed: _refreshing
                  ? null
                  : () => _refreshStatus(showToast: true),
              icon: _refreshing
                  ? const SizedBox(
                      width: 18,
                      height: 18,
                      child: CircularProgressIndicator(strokeWidth: 2),
                    )
                  : const Icon(Icons.refresh),
            ),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(16, 4, 16, 24),
        children: [
          if (user == null) ...[
            _buildLoggedOutCard(context),
          ] else ...[
            _buildAddressCard(context, user),
            const SizedBox(height: 20),
            Text('套餐权益', style: titleStyle),
            const SizedBox(height: 8),
            _buildPlanCard(context, user),
            const SizedBox(height: 20),
            Text('数据管理', style: titleStyle),
            const SizedBox(height: 8),
            Card(
              margin: EdgeInsets.zero,
              child: ListTile(
                contentPadding: const EdgeInsets.symmetric(horizontal: 16),
                leading: const Icon(Icons.refresh),
                title: const Text('重置邮箱'),
                subtitle: const Text('清空本机已同步的邮件列表，下次同步重新拉取全部邮件（已导入费用不受影响）'),
                trailing: const Icon(Icons.chevron_right, size: 20),
                onTap: _resetMailbox,
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildLoggedOutCard(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(Icons.markunread_mailbox_outlined, color: scheme.primary),
                const SizedBox(width: 8),
                Text(
                  '未登录',
                  style: Theme.of(context).textTheme.titleSmall
                      ?.copyWith(fontWeight: FontWeight.w700),
                ),
              ],
            ),
            const SizedBox(height: 8),
            Text(
              '登录后由服务器自动分配专用收件地址；付费会员可设置 4 位自定义前缀。',
              style: Theme.of(context).textTheme.bodySmall
                  ?.copyWith(color: scheme.onSurfaceVariant),
            ),
          ],
        ),
      ),
    );
  }

  /// 收件地址卡片：当前地址、大号复制按钮、原地址说明、邮箱服务状态、使用提示
  Widget _buildAddressCard(BuildContext context, UserState user) {
    final scheme = Theme.of(context).colorScheme;
    final textTheme = Theme.of(context).textTheme;
    final address = user.mailAccount.assignedAddress;
    final originalAddress = user.mailAccount.originalAddress;
    final showOriginal = user.mailAccount.hasDifferentOriginal;
    final available = address != null && address.isNotEmpty;
    final mb = user.mailAccount.mailbox;

    final String sourceLabel;
    if (user.mailAccount.hasAdminPrefix) {
      sourceLabel = '管理员设置';
    } else if (user.isPaid && user.mailAccount.hasCustomPrefix) {
      sourceLabel = '自定义前缀';
    } else {
      sourceLabel = '系统分配';
    }

    final String statusText;
    Color statusColor = scheme.onSurfaceVariant;
    if (mb == null) {
      statusText = '邮箱状态未同步，请点击右上角刷新';
    } else if (mb.isReady) {
      statusText = '邮箱服务正常，收件箱可自动同步发票邮件';
      statusColor = const Color(0xFF2B8A3E);
    } else if (mb.status == 'pending') {
      statusText = '邮箱正在开通中，请稍后刷新';
      statusColor = const Color(0xFFE8920C);
    } else if (mb.status == 'error') {
      statusText = '邮箱服务开通失败，请联系管理员';
      statusColor = scheme.error;
    } else {
      statusText = '邮箱服务已停用';
      statusColor = scheme.error;
    }

    final hintText = showOriginal
        ? '开票平台或发件人可发送到当前地址或原地址，两者都能收信；App「邮箱收件」会自动同步收到的发票邮件。'
        : '把此地址提供给开票平台或发件人，App「邮箱收件」会自动同步收到的发票邮件。';

    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  Icons.markunread_mailbox_outlined,
                  size: 20,
                  color: scheme.primary,
                ),
                const SizedBox(width: 8),
                Text(
                  '当前收件地址',
                  style: textTheme.titleSmall?.copyWith(
                    fontWeight: FontWeight.w700,
                  ),
                ),
                const Spacer(),
                Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 10,
                    vertical: 3,
                  ),
                  decoration: BoxDecoration(
                    color: scheme.primary.withValues(alpha: 0.1),
                    borderRadius: BorderRadius.circular(20),
                  ),
                  child: Text(
                    sourceLabel,
                    style: textTheme.labelSmall?.copyWith(
                      color: scheme.primary,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 10),
            SelectableText(
              available ? address : '未分配',
              style: textTheme.titleLarge?.copyWith(
                fontWeight: FontWeight.w800,
                letterSpacing: 0.2,
              ),
            ),
            if (showOriginal && originalAddress != null) ...[
              const SizedBox(height: 10),
              Container(
                width: double.infinity,
                padding: const EdgeInsets.fromLTRB(12, 10, 4, 10),
                decoration: BoxDecoration(
                  color: scheme.surfaceContainerHighest.withValues(alpha: 0.55),
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Row(
                  children: [
                    Icon(
                      Icons.mark_email_read_outlined,
                      size: 18,
                      color: scheme.primary,
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            '原地址 · 同样可以正常收信',
                            style: textTheme.bodySmall?.copyWith(
                              color: scheme.onSurfaceVariant,
                            ),
                          ),
                          const SizedBox(height: 2),
                          SelectableText(
                            originalAddress,
                            style: textTheme.bodyMedium?.copyWith(
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        ],
                      ),
                    ),
                    IconButton(
                      tooltip: '复制原地址',
                      onPressed: () =>
                          _copyAddress(originalAddress, toast: '已复制原地址'),
                      icon: const Icon(Icons.copy_outlined, size: 18),
                    ),
                  ],
                ),
              ),
            ],
            const SizedBox(height: 14),
            SizedBox(
              width: double.infinity,
              height: 48,
              child: FilledButton.tonalIcon(
                onPressed: available ? () => _copyAddress(address) : null,
                icon: const Icon(Icons.copy_rounded, size: 20),
                label: const Text(
                  '复制收件地址',
                  style: TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
                ),
              ),
            ),
            const SizedBox(height: 12),
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Padding(
                  padding: const EdgeInsets.only(top: 5),
                  child: Icon(Icons.circle, size: 8, color: statusColor),
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    statusText,
                    style: textTheme.bodySmall?.copyWith(color: statusColor),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 10),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(
                color: scheme.surfaceContainerHighest.withValues(alpha: 0.6),
                borderRadius: BorderRadius.circular(12),
              ),
              child: Text(
                hintText,
                style: textTheme.bodySmall?.copyWith(
                  color: scheme.onSurfaceVariant,
                  height: 1.4,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  /// 套餐权益卡片：当前套餐 + 自定义 4 位前缀（含本月剩余修改次数）+ 切回原地址
  Widget _buildPlanCard(BuildContext context, UserState user) {
    final scheme = Theme.of(context).colorScheme;
    final textTheme = Theme.of(context).textTheme;
    final paid = user.isPaid;
    final expired = user.planExpired;
    final duration = user.purchase.duration;
    final expiresDate = formatExpiryDate(user.purchase.expiresAt);
    final quota = user.mailAccount.changeQuota;
    final rawDomain = user.mailAccount.effectiveMailDomain;
    final domain = rawDomain.isEmpty ? '未获取' : rawDomain;
    final originalAddress = user.mailAccount.originalAddress ?? '';

    final String planLine;
    if (paid) {
      if (duration == 'forever' || expiresDate == null) {
        planLine = '已购 · 永久有效';
      } else {
        final label = durationLabel(duration);
        planLine = '已购 · ${label.isNotEmpty ? '$label，' : ''}有效期至 $expiresDate';
      }
    } else if (expired) {
      planLine = '付费会员已过期，已恢复为原地址';
    } else {
      planLine = '免费版 · 使用系统分配的 8 位收件地址';
    }

    final badgeText = paid ? '已购' : (expired ? '已过期' : '免费');
    final badgeColor = paid
        ? scheme.primary
        : (expired ? scheme.error : scheme.onSurfaceVariant);

    final String prefixHint;
    if (paid) {
      if (user.mailAccount.hasAdminPrefix) {
        prefixHint =
            '当前地址由管理员设置：${user.mailAccount.adminPrefix}@$domain · 点击可设置 4 位前缀';
      } else if (user.mailAccount.hasCustomPrefix) {
        prefixHint =
            '已设置：${user.mailAccount.customPrefix}@$domain · 本月还可修改 ${quota.remaining} 次';
      } else {
        prefixHint = '设置 4 位专属前缀（小写字母或数字）· 本月还可修改 ${quota.remaining} 次';
      }
    } else if (expired) {
      prefixHint = '会员已过期，重新激活后可恢复自定义前缀';
    } else {
      prefixHint = '付费解锁，设置 4 位专属前缀';
    }

    return Card(
      margin: EdgeInsets.zero,
      child: Column(
        children: [
          ListTile(
            contentPadding: const EdgeInsets.symmetric(horizontal: 16),
            leading: Icon(
              Icons.workspace_premium_outlined,
              color: paid ? scheme.primary : scheme.onSurfaceVariant,
            ),
            title: const Text('当前套餐'),
            subtitle: Text(planLine),
            trailing: Container(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
              decoration: BoxDecoration(
                color: badgeColor.withValues(alpha: 0.12),
                borderRadius: BorderRadius.circular(20),
              ),
              child: Text(
                badgeText,
                style: textTheme.labelSmall?.copyWith(
                  color: badgeColor,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
          ),
          const Divider(height: 1, indent: 56),
          ListTile(
            contentPadding: const EdgeInsets.symmetric(horizontal: 16),
            leading: Icon(
              Icons.alternate_email,
              color: paid ? scheme.primary : scheme.onSurfaceVariant,
            ),
            title: const Text('自定义邮箱前缀'),
            subtitle: Text(prefixHint),
            trailing: paid
                ? const Icon(Icons.chevron_right, size: 20)
                : Icon(
                    Icons.lock_outline,
                    size: 18,
                    color: scheme.onSurfaceVariant,
                  ),
            onTap: () => _openCustomPrefix(user),
          ),
          if (paid && user.mailAccount.canResetPrefix) ...[
            const Divider(height: 1, indent: 56),
            ListTile(
              contentPadding: const EdgeInsets.symmetric(horizontal: 16),
              leading: const Icon(Icons.restart_alt),
              title: const Text('切回原地址'),
              subtitle: Text(
                '当前地址改回原地址${originalAddress.isNotEmpty ? '：$originalAddress' : ''}（原地址始终有效）',
              ),
              trailing: const Icon(Icons.chevron_right, size: 20),
              onTap: () => _resetPrefix(user),
            ),
          ],
        ],
      ),
    );
  }
}

/// 设置 4 位自定义邮箱前缀的弹窗（自持 TextEditingController，随弹窗销毁释放）
class _PrefixDialog extends StatefulWidget {
  const _PrefixDialog({required this.user});

  final UserState user;

  @override
  State<_PrefixDialog> createState() => _PrefixDialogState();
}

class _PrefixDialogState extends State<_PrefixDialog> {
  late final TextEditingController _ctrl;
  String? _error;
  bool _saving = false;

  @override
  void initState() {
    super.initState();
    _ctrl = TextEditingController(
      text: widget.user.mailAccount.customPrefix ?? '',
    );
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    if (_saving) return;
    final user = widget.user;
    final prefix = _ctrl.text.trim().toLowerCase();
    if (!RegExp(r'^[a-z0-9]{4}$').hasMatch(prefix)) {
      setState(() => _error = '请输入 4 位小写字母或数字');
      return;
    }
    if (prefix == user.mailAccount.customPrefix &&
        !user.mailAccount.hasAdminPrefix) {
      Navigator.pop(context, false);
      return;
    }
    final quota = user.mailAccount.changeQuota;
    if (quota.isExhausted) {
      setState(() => _error = '本月修改次数已用完（每月最多 ${quota.limit} 次）');
      return;
    }
    final domain = user.mailAccount.effectiveMailDomain;
    if (domain.isEmpty) {
      setState(() => _error = '未获取邮箱域名，请稍后重试');
      return;
    }
    final originalAddress = user.mailAccount.originalAddress ?? '';
    final newAddress = '$prefix@$domain';
    // 每次修改前提示：确认新地址、原地址仍有效、本次消耗后剩余次数
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('确认修改收件前缀'),
        content: Text(
          '新收件地址：$newAddress\n'
          '${originalAddress.isNotEmpty ? '原地址 $originalAddress 仍可继续收信。\n\n' : '\n'}'
          '本次修改将消耗 1 次修改机会：本月还可修改 ${quota.remaining} 次，'
          '修改后剩余 ${quota.remaining - 1} 次（每月最多 ${quota.limit} 次）。\n\n'
          '确定修改吗？',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('确认修改'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    setState(() {
      _saving = true;
      _error = null;
    });
    try {
      final updated = await ApiClient.instance.setCustomMailPrefix(prefix);
      await AuthService.instance.updateUser(updated);
      if (mounted) Navigator.pop(context, true);
    } on AuthException catch (e) {
      if (!mounted) return;
      if (await AuthService.instance.handleAuthError(context, e)) {
        if (mounted) Navigator.pop(context);
        return;
      }
      if (mounted) {
        setState(() {
          _saving = false;
          _error = e.message;
        });
      }
    } on NetworkUnavailableException {
      if (mounted) {
        setState(() {
          _saving = false;
          _error = '网络不可用，请稍后重试';
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final textTheme = Theme.of(context).textTheme;
    final user = widget.user;
    final rawDomain = user.mailAccount.effectiveMailDomain;
    final domain = rawDomain.isEmpty ? '未获取' : rawDomain;
    final quota = user.mailAccount.changeQuota;
    final originalAddress = user.mailAccount.originalAddress ?? '';
    final raw = _ctrl.text.trim().toLowerCase();
    final preview = raw.isEmpty ? 'xxxx@$domain' : '$raw@$domain';
    return AlertDialog(
      title: const Text('自定义邮箱前缀'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Container(
            width: double.infinity,
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
            decoration: BoxDecoration(
              color: scheme.primary.withValues(alpha: 0.08),
              borderRadius: BorderRadius.circular(10),
            ),
            child: Text(
              '本月还可修改 ${quota.remaining} 次（每月最多 ${quota.limit} 次）',
              style: textTheme.bodySmall?.copyWith(
                color: scheme.primary,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
          const SizedBox(height: 12),
          Text(
            '设置 4 位小写字母或数字作为专属收件前缀。修改后立即生效，'
            '${originalAddress.isNotEmpty ? '原地址 $originalAddress 仍然有效，' : ''}'
            '新旧地址都可以收信。',
            style: textTheme.bodySmall?.copyWith(
              color: scheme.onSurfaceVariant,
            ),
          ),
          const SizedBox(height: 14),
          TextField(
            controller: _ctrl,
            autofocus: true,
            enabled: !_saving,
            autocorrect: false,
            maxLength: 4,
            textCapitalization: TextCapitalization.none,
            inputFormatters: [
              FilteringTextInputFormatter.allow(RegExp(r'[a-zA-Z0-9]')),
              LengthLimitingTextInputFormatter(4),
            ],
            decoration: InputDecoration(
              labelText: '4 位邮箱前缀',
              hintText: '如 ab12',
              prefixIcon: const Icon(Icons.alternate_email),
              suffixText: '@$domain',
              errorText: _error,
              errorMaxLines: 3,
              counterText: '',
            ),
            onChanged: (_) => setState(() => _error = null),
            onSubmitted: (_) => _submit(),
          ),
          const SizedBox(height: 8),
          Text(
            '新收件地址：$preview',
            style: textTheme.bodySmall?.copyWith(fontWeight: FontWeight.w600),
          ),
          if (originalAddress.isNotEmpty) ...[
            const SizedBox(height: 4),
            Text(
              '原地址继续有效：$originalAddress',
              style: textTheme.bodySmall?.copyWith(
                color: scheme.onSurfaceVariant,
              ),
            ),
          ],
        ],
      ),
      actions: [
        TextButton(
          onPressed: _saving ? null : () => Navigator.pop(context),
          child: const Text('取消'),
        ),
        FilledButton(
          onPressed: _saving ? null : _submit,
          child: _saving
              ? const SizedBox(
                  width: 16,
                  height: 16,
                  child: CircularProgressIndicator(strokeWidth: 2),
                )
              : const Text('保存'),
        ),
      ],
    );
  }
}

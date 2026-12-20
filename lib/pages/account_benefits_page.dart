import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models/user_state.dart';
import '../services/api_client.dart';
import '../services/auth_service.dart';
import 'activate_page.dart';
import 'change_password_page.dart';
import 'login_page.dart';
import 'mail_settings_page.dart';

/// 账号与权益页：账号信息、套餐权益（点击权益跳转邮箱设置页）、账号操作。
/// 与邮箱设置页分离：本页只负责账号与权益，邮箱配置在 MailSettingsPage。
class AccountBenefitsPage extends StatefulWidget {
  const AccountBenefitsPage({super.key});

  @override
  State<AccountBenefitsPage> createState() => _AccountBenefitsPageState();
}

class _AccountBenefitsPageState extends State<AccountBenefitsPage> {
  @override
  void initState() {
    super.initState();
    AuthService.instance.addListener(_onAuthChanged);
    // 会话恢复后仍处于强制改密状态（管理员重置过密码）：进页面即引导改密
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final user = AuthService.instance.user;
      if (user != null && user.mustChangePassword && mounted) {
        _openChangePassword(forced: true);
      }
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

  /// 点击权益 → 跳转邮箱设置页（在那里执行解锁/配置动作）
  Future<void> _openMailSettings() async {
    await Navigator.of(context)
        .push(MaterialPageRoute(builder: (_) => const MailSettingsPage()));
  }

  Future<void> _openActivate() async {
    await Navigator.of(context)
        .push(MaterialPageRoute(builder: (_) => const ActivatePage()));
  }

  Future<void> _openChangePassword({bool forced = false}) async {
    await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        fullscreenDialog: true,
        builder: (_) => ChangePasswordPage(forced: forced),
      ),
    );
  }

  Future<void> _logout() async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('退出登录'),
        content: const Text('退出登录后，邮箱收件与自定义邮箱服务将不可用。确定退出吗？'),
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
            child: const Text('退出'),
          ),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    try {
      await AuthService.instance.logout();
    } on Object catch (e) {
      // 网络异常也清本地会话（后端 logout 幂等）
      await AuthService.instance.logoutLocalOnly();
      if (e is! AuthException && e is! NetworkUnavailableException) {
        rethrow;
      }
    }
    if (mounted) _toast('已退出登录');
  }

  Future<void> _deleteAccount() async {
    final user = AuthService.instance.user;
    if (user == null) return;
    final ok = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('注销账号'),
        content: Text(
          '确定注销账号 ${user.email} 吗？\n\n'
          '注销后：账号立即失效、分配给你的收件地址永久停用不复用；'
          '本机已保存的项目、费用、发票附件不受影响。',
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
            child: const Text('确认注销'),
          ),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    try {
      await ApiClient.instance.deleteAccount();
      await AuthService.instance.logoutLocalOnly();
      if (mounted) _toast('账号已注销');
    } on AuthException catch (e) {
      if (!mounted) return;
      if (await AuthService.instance.handleAuthError(context, e)) return;
      if (mounted) _toast(e.message);
    } on NetworkUnavailableException {
      _toast('网络不可用，请稍后重试');
    }
  }

  void _toast(String msg) {
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(msg)));
  }

  /// 复制服务器分配的收件地址（或原地址）
  Future<void> _copyAddress(String? address, {String toast = '已复制收件地址'}) async {
    if (address == null || address.isEmpty || address == '未分配') {
      _toast('暂无收件地址');
      return;
    }
    await Clipboard.setData(ClipboardData(text: address));
    if (mounted) _toast(toast);
  }

  /// 我的权益中「自定义邮箱前缀」的副标题
  String _prefixEntitlementSubtitle(UserState? user) {
    if (user == null) return '登录后查看';
    if (!user.isPaid) return '设置 4 位专属收件前缀（付费解锁）';
    final quota = user.mailAccount.changeQuota;
    if (user.mailAccount.hasAdminPrefix) {
      return '当前地址由管理员设置 · 点击前往邮箱设置页';
    }
    if (user.mailAccount.hasCustomPrefix) {
      final rawDomain = user.mailAccount.effectiveMailDomain;
      final domain = rawDomain.isEmpty ? '未获取' : rawDomain;
      return '已设置：${user.mailAccount.customPrefix}@$domain · 本月还可修改 ${quota.remaining} 次';
    }
    return '已解锁，点击前往邮箱设置页 · 本月还可修改 ${quota.remaining} 次';
  }

  @override
  Widget build(BuildContext context) {
    final user = AuthService.instance.user;
    return Scaffold(
      appBar: AppBar(title: const Text('账号与权益')),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(16, 4, 16, 24),
        children: [
          Text(
            '账号信息',
            style: Theme.of(context).textTheme.titleSmall
                ?.copyWith(fontWeight: FontWeight.w600),
          ),
          const SizedBox(height: 8),
          Card(
            margin: EdgeInsets.zero,
            child: user == null
                ? _buildLoggedOut(context)
                : _buildAccountCard(context, user),
          ),
          const SizedBox(height: 20),
          Text(
            '我的权益',
            style: Theme.of(context).textTheme.titleSmall
                ?.copyWith(fontWeight: FontWeight.w600),
          ),
          const SizedBox(height: 8),
          Card(
            margin: EdgeInsets.zero,
            child: Column(
              children: [
                _entitlementTile(
                  context,
                  icon: Icons.alternate_email,
                  title: '自定义邮箱前缀',
                  locked: user?.isPaid != true,
                  subtitle: _prefixEntitlementSubtitle(user),
                  onTap: _openMailSettings,
                ),
              ],
            ),
          ),
          if (user != null) ...[
            const SizedBox(height: 20),
            Text(
              '账号操作',
              style: Theme.of(context).textTheme.titleSmall
                  ?.copyWith(fontWeight: FontWeight.w600),
            ),
            const SizedBox(height: 8),
            Card(
              margin: EdgeInsets.zero,
              child: Column(
                children: [
                  if (!user.isPaid)
                    ListTile(
                      contentPadding: const EdgeInsets.symmetric(
                        horizontal: 16,
                      ),
                      leading: const Icon(Icons.key_outlined),
                      title: const Text('输入激活码'),
                      subtitle: const Text('升级付费会员，解锁 4 位自定义前缀'),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: _openActivate,
                    ),
                  if (!user.isPaid) const Divider(height: 1, indent: 56),
                  ListTile(
                    contentPadding: const EdgeInsets.symmetric(horizontal: 16),
                    leading: const Icon(Icons.lock_reset_outlined),
                    title: const Text('修改密码'),
                    trailing: const Icon(Icons.chevron_right),
                    onTap: () => _openChangePassword(),
                  ),
                  const Divider(height: 1, indent: 56),
                  ListTile(
                    contentPadding: const EdgeInsets.symmetric(horizontal: 16),
                    leading: Icon(
                      Icons.delete_forever_outlined,
                      color: Theme.of(context).colorScheme.error,
                    ),
                    title: Text(
                      '注销账号',
                      style: TextStyle(
                        color: Theme.of(context).colorScheme.error,
                      ),
                    ),
                    onTap: _deleteAccount,
                  ),
                  const Divider(height: 1, indent: 56),
                  ListTile(
                    contentPadding: const EdgeInsets.symmetric(horizontal: 16),
                    leading: Icon(
                      Icons.logout,
                      color: Theme.of(context).colorScheme.onSurfaceVariant,
                    ),
                    title: const Text('退出登录'),
                    onTap: _logout,
                  ),
                ],
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildAccountCard(BuildContext context, UserState user) {
    final scheme = Theme.of(context).colorScheme;
    final textTheme = Theme.of(context).textTheme;
    final address = user.mailAccount.assignedAddress;
    final originalAddress = user.mailAccount.originalAddress;
    final showOriginal = user.mailAccount.hasDifferentOriginal;
    final available = address != null && address.isNotEmpty;
    return Padding(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  user.email,
                  style: textTheme.titleSmall?.copyWith(
                    fontWeight: FontWeight.w700,
                  ),
                  overflow: TextOverflow.ellipsis,
                ),
              ),
              _planBadge(user),
            ],
          ),
          const SizedBox(height: 16),
          Row(
            children: [
              Icon(
                Icons.markunread_mailbox_outlined,
                size: 18,
                color: scheme.primary,
              ),
              const SizedBox(width: 6),
              Text(
                '当前收件地址',
                style: textTheme.bodySmall?.copyWith(
                  color: scheme.onSurfaceVariant,
                ),
              ),
            ],
          ),
          const SizedBox(height: 4),
          SelectableText(
            available ? address : '未分配',
            style: textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w700),
          ),
          const SizedBox(height: 12),
          SizedBox(
            width: double.infinity,
            height: 44,
            child: FilledButton.tonalIcon(
              onPressed: available ? () => _copyAddress(address) : null,
              icon: const Icon(Icons.copy_rounded, size: 19),
              label: const Text(
                '复制收件地址',
                style: TextStyle(fontSize: 14.5, fontWeight: FontWeight.w600),
              ),
            ),
          ),
          if (showOriginal && originalAddress != null) ...[
            const SizedBox(height: 10),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.fromLTRB(12, 9, 4, 9),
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
          const SizedBox(height: 10),
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Icon(
                Icons.info_outline,
                size: 16,
                color: scheme.onSurfaceVariant,
              ),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  _mailSummary(user),
                  style: textTheme.bodySmall?.copyWith(
                    color: scheme.onSurfaceVariant,
                    height: 1.4,
                  ),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }

  /// 账号卡内的邮箱与套餐摘要说明
  String _mailSummary(UserState user) {
    if (user.isPaid) {
      final duration = user.purchase.duration;
      final expires = formatExpiryDate(user.purchase.expiresAt);
      final validity = (duration == 'forever' || expires == null)
          ? '永久有效'
          : '有效期至 $expires';
      return '付费权益：$validity；App 收件箱会自动同步收件地址收到的发票邮件。';
    }
    if (user.planExpired) {
      return '付费会员已过期，已恢复为原地址收件；重新输入激活码可恢复自定义前缀。';
    }
    return 'App 收件箱会自动同步收件地址收到的发票邮件；付费后可自定义 4 位邮箱前缀。';
  }

  Widget _planBadge(UserState user) {
    final paid = user.isPaid;
    final expired = !paid && user.planExpired;
    final scheme = Theme.of(context).colorScheme;
    final color = paid
        ? scheme.primary
        : expired
        ? scheme.error
        : scheme.onSurfaceVariant;
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
      decoration: BoxDecoration(
        color: paid
            ? scheme.primary.withValues(alpha: 0.12)
            : expired
            ? scheme.error.withValues(alpha: 0.12)
            : scheme.surfaceContainerHighest,
        borderRadius: BorderRadius.circular(20),
      ),
      child: Text(
        paid ? '已购' : (expired ? '已过期' : '免费'),
        style: Theme.of(context).textTheme.labelSmall
            ?.copyWith(color: color, fontWeight: FontWeight.w700),
      ),
    );
  }

  Widget _entitlementTile(
    BuildContext context, {
    required IconData icon,
    required String title,
    required bool locked,
    required String subtitle,
    required VoidCallback onTap,
  }) {
    final scheme = Theme.of(context).colorScheme;
    return ListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: 16),
      leading: Icon(
        icon,
        color: locked ? scheme.onSurfaceVariant : scheme.primary,
      ),
      title: Text(title),
      subtitle: Text(subtitle),
      trailing: locked
          ? Icon(Icons.lock_outline, size: 18, color: scheme.onSurfaceVariant)
          : const Icon(Icons.chevron_right, size: 20),
      onTap: onTap,
    );
  }

  Widget _buildLoggedOut(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            '未登录',
            style: Theme.of(context).textTheme.titleSmall
                ?.copyWith(fontWeight: FontWeight.w700),
          ),
          const SizedBox(height: 4),
          Text(
            '登录后可查看服务器分配的收件地址与套餐权益',
            style: Theme.of(context).textTheme.bodySmall
                ?.copyWith(color: scheme.onSurfaceVariant),
          ),
          const SizedBox(height: 12),
          FilledButton.icon(
            onPressed: () => Navigator.of(context).push<bool>(
              MaterialPageRoute(
                fullscreenDialog: true,
                builder: (_) => const LoginPage(),
              ),
            ),
            icon: const Icon(Icons.login),
            label: const Text('登录 / 注册'),
          ),
        ],
      ),
    );
  }
}

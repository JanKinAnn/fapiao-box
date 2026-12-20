import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_animate/flutter_animate.dart';
import 'package:url_launcher/url_launcher.dart';

import '../services/auth_service.dart';
import '../services/db_service.dart';
import '../services/file_service.dart';
import '../services/import_flow.dart';
import '../services/mail_service.dart';
import '../widgets/widgets.dart';
import 'mail_settings_page.dart';

/// 邮箱收件箱：展示自动抓取的发票邮件，一键归属项目
class MailInboxPage extends StatefulWidget {
  const MailInboxPage({super.key});

  @override
  State<MailInboxPage> createState() => _MailInboxPageState();
}

class _MailInboxPageState extends State<MailInboxPage> {
  List<Map<String, Object?>> _mails = [];
  final Map<int, Future<bool>> _importTasks = {};
  bool _loading = true;
  bool _syncing = false;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    final mails = await DbService.instance.listMails();
    if (mounted) {
      setState(() {
        _mails = mails;
        _loading = false;
      });
    }
  }

  Future<void> _sync() async {
    setState(() => _syncing = true);
    try {
      // 先刷新用户状态，确保使用服务端最新的收件邮箱凭据
      await AuthService.instance.refreshUser();
      final result = await MailService.instance.sync();
      await _load();
      if (!mounted) return;
      HapticFeedback.lightImpact();
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            result.ok
                ? '同步完成：新增 ${result.newMails} 封发票邮件'
                : '同步失败：${result.error}',
          ),
        ),
      );
    } finally {
      if (mounted) setState(() => _syncing = false);
    }
  }

  List<String> _mailLinkList(Map<String, Object?> mail) =>
      ((mail['links'] as String?) ?? '')
          .split('\n')
          .where((l) => l.trim().isNotEmpty)
          .toList();

  /// 弹出链接列表，逐条点击用浏览器打开
  Future<void> _showLinkList(List<String> links) async {
    final picked = await showModalBottomSheet<String>(
      context: context,
      builder: (context) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: Text(
                '下载链接',
                style: Theme.of(context).textTheme.titleMedium
                    ?.copyWith(fontWeight: FontWeight.w700),
              ),
            ),
            Flexible(
              child: ListView(
                shrinkWrap: true,
                children: links
                    .map(
                      (link) => ListTile(
                        leading: const Icon(Icons.open_in_new, size: 18),
                        title: Text(
                          link,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: Theme.of(context).textTheme.bodySmall,
                        ),
                        onTap: () => Navigator.pop(context, link),
                      ),
                    )
                    .toList(),
              ),
            ),
            const SizedBox(height: 8),
          ],
        ),
      ),
    );
    if (picked == null || !mounted) return;
    await _openLinks([picked]);
  }

  Future<void> _openLinks(List<String> links) async {
    for (final link in links) {
      try {
        final ok = await launchUrl(
          Uri.parse(link),
          mode: LaunchMode.externalApplication,
        );
        if (!ok && mounted) {
          ScaffoldMessenger.of(context)
              .showSnackBar(const SnackBar(content: Text('无法打开链接')));
        }
      } catch (_) {
        if (mounted) {
          ScaffoldMessenger.of(context)
              .showSnackBar(const SnackBar(content: Text('无法打开链接')));
        }
      }
    }
  }

  Future<void> _openSettings() async {
    // 门禁点 2：设置入口同样要求登录（防绕过）
    final ok = await AuthService.instance.ensureLoggedIn(context);
    if (!ok || !mounted) return;
    await Navigator.of(context)
        .push(MaterialPageRoute(builder: (_) => const MailSettingsPage()));
    if (mounted) _load();
  }

  Future<void> _importMail(Map<String, Object?> mail) async {
    final mailId = mail['id'] as int;
    final attachments = await DbService.instance.mailAttachments(mailId);
    if (attachments.isEmpty) {
      final links = _mailLinkList(mail);
      if (links.isNotEmpty && mounted) await _showLinkList(links);
      return;
    }
    if (!mounted) return;

    final paths = attachments.map((a) => a['path'] as String).toList();
    final result = await ImportFlow.importFiles(context, paths);
    if (!result.accepted) return;

    final task = _completeMailImport(mailId, paths, result.completion);
    if (!mounted) {
      unawaited(task);
      return;
    }
    setState(() => _importTasks[mailId] = task);
    unawaited(_finishMailImport(mailId, task));
  }

  Future<bool> _completeMailImport(
    int mailId,
    List<String> attachmentPaths,
    Future<bool> completion,
  ) async {
    try {
      final saved = await completion;
      if (!saved) return false;
      await DbService.instance.markMailImported(mailId);
      for (final path in attachmentPaths) {
        await FileService.instance.delete(path);
      }
      return true;
    } catch (_) {
      return false;
    }
  }

  Future<void> _finishMailImport(int mailId, Future<bool> task) async {
    final saved = await task;
    if (!mounted || !identical(_importTasks[mailId], task)) return;
    setState(() => _importTasks.remove(mailId));
    await _load();
    if (!saved && mounted) {
      showToastAboveBottomBar(context, '邮件附件导入失败，可重新尝试');
    }
  }

  /// 滑动删除（带撤销；撤销期结束才清理附件文件；
  /// 标记 uid 已删除，避免下次同步把邮件又拉回来）
  Future<void> _deleteMail(Map<String, Object?> mail) async {
    final mailId = mail['id'] as int;
    final uid = mail['uid'] as int;
    final attachments = await DbService.instance.mailAttachments(mailId);
    await DbService.instance.deleteMail(mailId);
    await DbService.instance.markMailDeleted(uid);
    HapticFeedback.mediumImpact();
    _load();
    if (!mounted) return;
    final messenger = ScaffoldMessenger.of(context);
    messenger.clearSnackBars();
    final controller = messenger.showSnackBar(
      SnackBar(
        content: Text('已删除「${mail['subject'] ?? '邮件'}」'),
        duration: const Duration(seconds: 4),
        action: SnackBarAction(
          label: '撤销',
          onPressed: () async {
            await DbService.instance.unmarkMailDeleted(uid);
            final restoredId = await DbService.instance.insertMail(
              uid: mail['uid'] as int,
              subject: mail['subject'] as String? ?? '',
              sender: mail['sender'] as String? ?? '',
              receivedAt:
                  DateTime.tryParse(mail['received_at'] as String? ?? '') ??
                  DateTime.now(),
              links: ((mail['links'] as String?) ?? '')
                  .split('\n')
                  .where((l) => l.trim().isNotEmpty)
                  .toList(),
            );
            if (restoredId != null) {
              for (final a in attachments) {
                await DbService.instance.insertMailAttachment(
                  restoredId,
                  a['path'] as String,
                  a['kind'] as String,
                );
              }
            }
            _load();
          },
        ),
      ),
    );
    controller.closed.then((reason) async {
      if (reason != SnackBarClosedReason.action) {
        for (final a in attachments) {
          await FileService.instance.delete(a['path'] as String);
        }
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: const Text('邮箱收件'),
        actions: [
          IconButton(
            onPressed: _syncing ? null : _sync,
            icon: _syncing
                ? const SizedBox(
                    width: 20,
                    height: 20,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  )
                : const Icon(Icons.sync),
            tooltip: '立即同步',
          ),
          IconButton(
            onPressed: _openSettings,
            icon: const Icon(Icons.settings_outlined),
            tooltip: '邮箱设置',
          ),
        ],
      ),
      body: SafeArea(
        top: false,
        child: _loading
            ? const SkeletonList()
            : _mails.isEmpty
            ? RefreshIndicator(
                onRefresh: _sync,
                child: ListView(
                  children: [
                    Padding(
                      padding: const EdgeInsets.only(top: 80),
                      child: EmptyState(
                        icon: Icons.mail_outline,
                        title: '收件箱为空',
                        subtitle: '自动抓取收件地址中的发票附件\n或下拉手动同步',
                        action: FilledButton.tonalIcon(
                          onPressed: _openSettings,
                          icon: const Icon(Icons.settings_outlined),
                          label: const Text('查看收件地址'),
                        ),
                      ),
                    ),
                  ],
                ),
              )
            : RefreshIndicator(
                onRefresh: _sync,
                child: ListView(
                  padding: const EdgeInsets.fromLTRB(16, 4, 16, 24),
                  children: _mails.asMap().entries.map((e) {
                    final mail = e.value;
                    final mailId = mail['id'] as int;
                    final imported = (mail['imported'] as int? ?? 0) == 1;
                    final importing = _importTasks.containsKey(mailId);
                    final count = mail['att_count'] as int? ?? 0;
                    final itin = mail['itin_count'] as int? ?? 0;
                    return Padding(
                      padding: const EdgeInsets.only(bottom: 10),
                      child: Dismissible(
                        key: ValueKey('mail-${mail['id']}'),
                        direction: importing
                            ? DismissDirection.none
                            : DismissDirection.endToStart,
                        background: Container(
                          alignment: Alignment.centerRight,
                          padding: const EdgeInsets.only(right: 24),
                          decoration: BoxDecoration(
                            color: scheme.error,
                            borderRadius: BorderRadius.circular(24),
                          ),
                          child: Column(
                            mainAxisAlignment: MainAxisAlignment.center,
                            children: [
                              const Icon(
                                Icons.delete_outline,
                                color: Colors.white,
                              ),
                              const SizedBox(height: 2),
                              Text(
                                '删除',
                                style: Theme.of(context).textTheme.bodySmall
                                    ?.copyWith(color: Colors.white),
                              ),
                            ],
                          ),
                        ),
                        onDismissed: (_) => _deleteMail(mail),
                        child: Card(
                          child: InkWell(
                            borderRadius: BorderRadius.circular(24),
                            onTap: imported || importing
                                ? null
                                : () => _importMail(mail),
                            child: Padding(
                              padding: const EdgeInsets.all(16),
                              child: Row(
                                children: [
                                  Container(
                                    width: 42,
                                    height: 42,
                                    decoration: BoxDecoration(
                                      color: imported
                                          ? scheme.surfaceContainerHighest
                                          : scheme.primary.withValues(
                                              alpha: 0.1,
                                            ),
                                      borderRadius: BorderRadius.circular(14),
                                    ),
                                    child: importing
                                        ? const Padding(
                                            padding: EdgeInsets.all(11),
                                            child: CircularProgressIndicator(
                                              strokeWidth: 2.2,
                                            ),
                                          )
                                        : Icon(
                                            imported
                                                ? Icons.done
                                                : Icons
                                                      .mark_email_unread_outlined,
                                            size: 22,
                                            color: imported
                                                ? scheme.onSurfaceVariant
                                                : scheme.primary,
                                          ),
                                  ),
                                  const SizedBox(width: 12),
                                  Expanded(
                                    child: Column(
                                      crossAxisAlignment:
                                          CrossAxisAlignment.start,
                                      children: [
                                        Text(
                                          mail['subject'] as String? ?? '(无主题)',
                                          style: Theme.of(context)
                                              .textTheme
                                              .titleSmall
                                              ?.copyWith(
                                                fontWeight: FontWeight.w600,
                                              ),
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                        ),
                                        const SizedBox(height: 3),
                                        Text(
                                          mail['sender'] as String? ?? '',
                                          style: Theme.of(context)
                                              .textTheme
                                              .bodySmall
                                              ?.copyWith(
                                                color: scheme.onSurfaceVariant,
                                              ),
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                        ),
                                        const SizedBox(height: 5),
                                        Wrap(
                                          spacing: 6,
                                          runSpacing: 4,
                                          children: [
                                            PillTag(
                                              '$count 个附件',
                                              color: scheme.onSurfaceVariant,
                                            ),
                                            if (itin > 0)
                                              const PillTag(
                                                '含明细',
                                                color: Color(0xFFE8920C),
                                              ),
                                            if (imported)
                                              const PillTag(
                                                '已导入',
                                                color: Color(0xFF2B8A3E),
                                              ),
                                            if (importing)
                                              const PillTag(
                                                '导入中',
                                                color: Color(0xFF1971C2),
                                              ),
                                            if (_mailLinkList(mail)
                                                    .isNotEmpty &&
                                                count == 0 &&
                                                !imported)
                                              const PillTag(
                                                '含下载链接',
                                                color: Color(0xFF1971C2),
                                              ),
                                          ],
                                        ),
                                      ],
                                    ),
                                  ),
                                  const SizedBox(width: 8),
                                  Text(
                                    (mail['received_at'] as String? ?? '')
                                            .isNotEmpty
                                        ? fmtShortDate(
                                            DateTime.parse(
                                              mail['received_at'] as String,
                                            ),
                                          )
                                        : '',
                                    style: Theme.of(context).textTheme.bodySmall
                                        ?.copyWith(
                                          color: scheme.onSurfaceVariant,
                                        ),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ),
                      ),
                    ).animate().fadeIn(
                      delay: (40 + e.key * 30).ms,
                      duration: 250.ms,
                    );
                  }).toList(),
                ),
              ),
      ),
    );
  }
}

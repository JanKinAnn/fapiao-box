import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_animate/flutter_animate.dart';
import 'package:url_launcher/url_launcher.dart';

import '../models/models.dart';
import '../services/auth_service.dart';
import '../services/db_service.dart';
import '../services/file_service.dart';
import '../services/import_flow.dart';
import '../services/share_intent_service.dart';
import '../services/update_service.dart';
import '../widgets/widgets.dart';
import 'account_benefits_page.dart';
import 'login_page.dart';
import 'mail_inbox_page.dart';
import 'new_project_page.dart';
import 'project_detail_page.dart';

class HomePage extends StatefulWidget {
  const HomePage({super.key});

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage>
    with SingleTickerProviderStateMixin, WidgetsBindingObserver {
  List<(Project, double, int)> _projects = [];
  double _yearTotal = 0;
  bool _loading = true;
  bool _handlingShare = false;
  bool _checkingUpdate = false;
  DateTime? _lastResumeRefresh;

  late final TabController _tabController;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _tabController = TabController(length: 2, vsync: this);
    _load();
    ShareIntentService.setArrivedHandler(() {
      if (mounted) _handleSharedFiles();
    });
    WidgetsBinding.instance.addPostFrameCallback((_) => _handleSharedFiles());
    unawaited(
      Future<void>.delayed(const Duration(seconds: 2), () async {
        if (!mounted) return;
        await _autoCheckForUpdates();
      }),
    );
    _tabController.addListener(() => setState(() {}));
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    // 回到前台时静默刷新一次用户状态（网络恢复后自动更新，失败保留缓存会话）
    if (state != AppLifecycleState.resumed ||
        !AuthService.instance.isAuthenticated) {
      return;
    }
    final now = DateTime.now();
    if (_lastResumeRefresh != null &&
        now.difference(_lastResumeRefresh!) < const Duration(seconds: 30)) {
      return;
    }
    _lastResumeRefresh = now;
    unawaited(AuthService.instance.refreshUser());
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    ShareIntentService.clearHandler();
    _tabController.dispose();
    super.dispose();
  }

  List<(Project, double, int)> get _filteredProjects {
    final type = _tabController.index == 0
        ? ProjectType.business
        : ProjectType.daily;
    return _projects.where((t) => t.$1.type == type).toList();
  }

  Future<void> _load() async {
    final projects = await DbService.instance.listProjects();
    final total = await DbService.instance.yearTotal(DateTime.now().year);
    if (mounted) {
      setState(() {
        _projects = projects;
        _yearTotal = total;
        _loading = false;
      });
    }
  }

  Future<void> _createProject() async {
    final project = await Navigator.of(context).push<Project>(
      MaterialPageRoute(
        fullscreenDialog: true,
        builder: (_) => const NewProjectPage(),
      ),
    );
    if (project != null) {
      await DbService.instance.insertProject(project);
      _load();
    }
  }

  Future<void> _openProject(Project project) async {
    await Navigator.of(context).push(
      MaterialPageRoute(builder: (_) => ProjectDetailPage(project: project)),
    );
    _load();
  }

  Future<bool> _confirmDelete(Project project) async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('删除项目'),
        content: Text('确定删除「${project.title}」及其全部费用记录吗？'),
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
            child: const Text('删除'),
          ),
        ],
      ),
    );
    if (ok != true) return false;
    // 收集附件文件一并清理
    final expenses = await DbService.instance.listExpenses(project.id!);
    await DbService.instance.deleteProject(project.id!);
    HapticFeedback.mediumImpact();
    for (final e in expenses) {
      for (final f in {...e.filePaths, ...e.sourceFilePaths}) {
        await FileService.instance.delete(f);
      }
    }
    _load();
    return true;
  }

  // ---------------- 分享接收 ----------------

  Future<void> _handleSharedFiles() async {
    if (_handlingShare) return;
    _handlingShare = true;
    try {
      final files = await ShareIntentService.getPendingFiles();
      if (files.isEmpty) return;
      if (!mounted) return;
      try {
        final result = await ImportFlow.importFiles(context, files);
        _load();
        unawaited(
          result.completion.then((_) async {
            if (mounted) await _load();
          }),
        );
      } finally {
        // Android 原生层先把 content URI 复制到 cache 才传给 Flutter。
        // 无论用户导入还是取消，这些临时副本都不应长期留在缓存中。
        for (final path in files) {
          await FileService.instance.delete(path);
        }
      }
    } finally {
      _handlingShare = false;
    }
  }

  @override
  Widget build(BuildContext context) {
    final isCurrentEmpty = _filteredProjects.isEmpty;
    return Scaffold(
      floatingActionButton: isCurrentEmpty
          ? null
          : FloatingActionButton.extended(
              onPressed: _createProject,
              icon: const Icon(Icons.add),
              label: const Text('新建项目'),
            ),
      body: _loading
          ? const SkeletonList()
          : NestedScrollView(
              headerSliverBuilder: (context, innerBoxIsScrolled) => [
                SliverAppBar(
                  pinned: true,
                  title: const Text(
                    '发票盒子',
                    style: TextStyle(fontSize: 18, fontWeight: FontWeight.w700),
                  ),
                  actions: [
                    IconButton(
                      onPressed: () => _search(),
                      icon: const Icon(Icons.search),
                      tooltip: '搜索项目',
                    ),
                    IconButton(
                      onPressed: () => _openMailInbox(),
                      icon: const Icon(Icons.mail_outline),
                      tooltip: '邮箱收件',
                    ),
                    _buildAccountMenu(),
                  ],
                ),
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.fromLTRB(16, 4, 16, 0),
                    child: SummaryHeaderCard(
                      header: '${DateTime.now().year}年未报销总额',
                      headerIcon: Icons.calendar_today_outlined,
                      amount: _yearTotal,
                    ).animate().fadeIn(duration: 300.ms),
                  ),
                ),
                SliverPersistentHeader(
                  pinned: true,
                  delegate: _StickyTabBarDelegate(
                    TabBar(
                      controller: _tabController,
                      tabs: const [
                        Tab(text: '出差'),
                        Tab(text: '日常'),
                      ],
                    ),
                  ),
                ),
              ],
              body: TabBarView(
                controller: _tabController,
                children: [
                  _buildTabList(ProjectType.business),
                  _buildTabList(ProjectType.daily),
                ],
              ),
            ),
    );
  }

  Widget _buildTabList(ProjectType type) {
    final list = _projects.where((t) => t.$1.type == type).toList();
    if (list.isEmpty) {
      return RefreshIndicator(
        onRefresh: _load,
        child: ListView(
          physics: const AlwaysScrollableScrollPhysics(),
          children: [
            Padding(
              padding: const EdgeInsets.only(top: 60, bottom: 100),
              child: EmptyState(
                icon: type == ProjectType.business
                    ? Icons.flight_takeoff_rounded
                    : Icons.receipt_long_outlined,
                title: '还没有项目记录',
                subtitle: '点击下方按钮，开始记录你的第一个项目',
                action: FilledButton.tonalIcon(
                  onPressed: _createProject,
                  icon: const Icon(Icons.add),
                  label: const Text('新建项目'),
                ),
              ),
            ),
          ],
        ),
      );
    }
    return RefreshIndicator(
      onRefresh: _load,
      child: ListView(
        physics: const AlwaysScrollableScrollPhysics(),
        padding: const EdgeInsets.fromLTRB(16, 20, 16, 110),
        children: [
          Padding(
            padding: const EdgeInsets.only(bottom: 10),
            child: Text(
              '项目记录',
              style: Theme.of(context).textTheme.titleMedium
                  ?.copyWith(fontWeight: FontWeight.w700),
            ),
          ),
          for (var index = 0; index < list.length; index++) ...[
            _ProjectCard(
                  project: list[index].$1,
                  total: list[index].$2,
                  count: list[index].$3,
                  onTap: () => _openProject(list[index].$1),
                  onLongPress: () => _confirmDelete(list[index].$1),
                  onToggleReimbursed: (v) =>
                      _toggleReimbursed(list[index].$1, v),
                )
                .animate()
                .fadeIn(delay: (60 + index * 60).ms, duration: 350.ms)
                .slideY(begin: 0.08, end: 0, curve: Curves.easeOut),
          ],
        ],
      ),
    );
  }

  Future<void> _openMailInbox() async {
    // 登录门禁：未登录弹提示 → 去登录 → 成功自动继续进收件箱
    final ok = await AuthService.instance.ensureLoggedIn(context);
    if (!ok || !mounted) return;
    await Navigator.of(context)
        .push(MaterialPageRoute(builder: (_) => const MailInboxPage()));
    _load();
  }

  /// 主页账号菜单：已登录显示账号信息头部 + 账号与权益/关于；未登录显示登录/注册/关于
  Widget _buildAccountMenu() {
    return ListenableBuilder(
      listenable: AuthService.instance,
      builder: (context, _) {
        final loggedIn = AuthService.instance.isAuthenticated;
        final user = AuthService.instance.user;
        final scheme = Theme.of(context).colorScheme;
        return PopupMenuButton<String>(
          icon: Icon(
            loggedIn ? Icons.account_circle_outlined : Icons.more_vert,
          ),
          tooltip: loggedIn ? '账号与权益' : '更多',
          position: PopupMenuPosition.under,
          offset: const Offset(0, 10),
          color: scheme.surface,
          elevation: 3,
          shadowColor: Colors.black.withValues(alpha: 0.25),
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(14),
          ),
          onSelected: (value) {
            if (value == 'login') {
              Navigator.of(context).push<bool>(
                MaterialPageRoute(
                  fullscreenDialog: true,
                  builder: (_) => const LoginPage(),
                ),
              );
            } else if (value == 'register') {
              Navigator.of(context).push<bool>(
                MaterialPageRoute(
                  fullscreenDialog: true,
                  builder: (_) =>
                      const LoginPage(initialTab: LoginTab.register),
                ),
              );
            } else if (value == 'account') {
              _openAccountEntry();
            } else if (value == 'update') {
              _manualCheckForUpdates();
            } else if (value == 'about') {
              _showAbout();
            }
          },
          itemBuilder: (context) => [
            if (loggedIn && user != null) ...[
              PopupMenuItem<String>(
                enabled: false,
                height: 66,
                padding: const EdgeInsets.fromLTRB(16, 10, 16, 4),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Container(
                          width: 36,
                          height: 36,
                          decoration: BoxDecoration(
                            color: scheme.primary.withValues(alpha: 0.1),
                            shape: BoxShape.circle,
                          ),
                          child: Icon(
                            Icons.person_outline,
                            size: 20,
                            color: scheme.primary,
                          ),
                        ),
                        const SizedBox(width: 12),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                user.email,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  fontSize: 13,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                              const SizedBox(height: 2),
                              Text(
                                user.isPaid
                                    ? '已购权益'
                                    : (user.planExpired ? '会员已过期' : '免费版'),
                                style: TextStyle(
                                  fontSize: 11,
                                  color: scheme.onSurfaceVariant,
                                ),
                              ),
                            ],
                          ),
                        ),
                        Container(
                          padding: const EdgeInsets.symmetric(
                            horizontal: 8,
                            vertical: 2,
                          ),
                          decoration: BoxDecoration(
                            color: user.isPaid
                                ? scheme.primary.withValues(alpha: 0.12)
                                : scheme.surfaceContainerHighest,
                            borderRadius: BorderRadius.circular(20),
                          ),
                          child: Text(
                            user.isPaid ? '已购' : '免费',
                            style: TextStyle(
                              fontSize: 10,
                              fontWeight: FontWeight.w700,
                              color: user.isPaid
                                  ? scheme.primary
                                  : scheme.onSurfaceVariant,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
              PopupMenuItem<String>(
                value: 'account',
                height: 46,
                padding: const EdgeInsets.symmetric(horizontal: 16),
                child: Row(
                  children: [
                    Icon(
                      Icons.account_circle_outlined,
                      size: 20,
                      color: scheme.onSurfaceVariant,
                    ),
                    const SizedBox(width: 12),
                    const Text('账号与权益'),
                  ],
                ),
              ),
            ] else ...[
              PopupMenuItem<String>(
                value: 'login',
                height: 46,
                padding: const EdgeInsets.symmetric(horizontal: 16),
                child: Row(
                  children: [
                    Icon(Icons.login, size: 20, color: scheme.onSurfaceVariant),
                    const SizedBox(width: 12),
                    const Text('登录'),
                  ],
                ),
              ),
              PopupMenuItem<String>(
                value: 'register',
                height: 46,
                padding: const EdgeInsets.symmetric(horizontal: 16),
                child: Row(
                  children: [
                    Icon(
                      Icons.person_add_alt_1,
                      size: 20,
                      color: scheme.onSurfaceVariant,
                    ),
                    const SizedBox(width: 12),
                    const Text('注册'),
                  ],
                ),
              ),
            ],
            const PopupMenuDivider(),
            PopupMenuItem<String>(
              value: 'update',
              height: 46,
              padding: const EdgeInsets.symmetric(horizontal: 16),
              child: Row(
                children: [
                  Icon(
                    Icons.system_update_outlined,
                    size: 20,
                    color: scheme.onSurfaceVariant,
                  ),
                  const SizedBox(width: 12),
                  const Text('检查更新'),
                ],
              ),
            ),
            PopupMenuItem<String>(
              value: 'about',
              height: 46,
              padding: const EdgeInsets.symmetric(horizontal: 16),
              child: Row(
                children: [
                  Icon(
                    Icons.info_outline,
                    size: 20,
                    color: scheme.onSurfaceVariant,
                  ),
                  const SizedBox(width: 12),
                  const Text('关于'),
                ],
              ),
            ),
          ],
        );
      },
    );
  }

  /// 已登录进入「账号与权益」独立页（邮箱设置页已拆分出去）
  Future<void> _openAccountEntry() async {
    final ok = await AuthService.instance.ensureLoggedIn(context);
    if (!ok || !mounted) return;
    await Navigator.of(context)
        .push(MaterialPageRoute(builder: (_) => const AccountBenefitsPage()));
  }

  /// 关于：软件简介、官网与 GitHub 入口
  Future<void> _showAbout() async {
    final version = await UpdateService.instance.getCurrentVersion();
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('关于发票盒子'),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                '发票盒子 ${version.display}',
                style: const TextStyle(fontWeight: FontWeight.w700),
              ),
              const SizedBox(height: 10),
              const Text('一个面向 Android 的本地优先报销工具：'),
              const Text('· 管理出差/日常报销项目与费用'),
              const Text('· 识别发票（PDF 文本 + 中文 OCR 交叉验证）'),
              const Text('· 关联支付凭证单号，自动归类'),
              const Text('· 合并导出 A4 PDF 并盖印支付单号'),
              const Text('· 支持 IMAP 邮箱收件，自动提取发票附件'),
              const Text('· 账号与订阅页面源码开放，权益校验由服务端控制'),
              const SizedBox(height: 10),
              SelectableText('官网：${UpdateService.websiteUrl}'),
              SelectableText('开源：${UpdateService.repoUrl}'),
              const SizedBox(height: 10),
              const Text('隐私：项目、费用、票据与邮件附件仅存本机；登录后的账号信息与权益由服务端处理。'),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => _openUrlFromUi(UpdateService.websiteUrl),
            child: const Text('官网'),
          ),
          TextButton(
            onPressed: () => _openUrlFromUi(UpdateService.repoUrl),
            child: const Text('GitHub'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('知道了'),
          ),
        ],
      ),
    );
  }

  Future<void> _openUrlFromUi(String url) async {
    var ok = false;
    try {
      ok = await launchUrl(
        Uri.parse(url),
        mode: LaunchMode.externalApplication,
      );
    } catch (_) {
      ok = false;
    }
    if (!ok && mounted) {
      ScaffoldMessenger.of(context)
          .showSnackBar(SnackBar(content: Text('无法打开链接：$url')));
    }
  }

  /// 显示不可关闭的进度弹窗，执行 task 后自动关闭。
  Future<T> _showProgressWhile<T>(
    String message,
    Future<T> Function() task,
  ) async {
    BuildContext? dialogContext;
    final dialogFuture = showDialog<void>(
      context: context,
      barrierDismissible: false,
      builder: (ctx) {
        dialogContext = ctx;
        return PopScope(
          canPop: false,
          child: AlertDialog(
            content: Row(
              children: [
                const SizedBox(
                  width: 22,
                  height: 22,
                  child: CircularProgressIndicator(strokeWidth: 2.5),
                ),
                const SizedBox(width: 16),
                Expanded(child: Text(message)),
              ],
            ),
          ),
        );
      },
    );
    await WidgetsBinding.instance.endOfFrame;
    try {
      return await task();
    } finally {
      if (dialogContext != null && dialogContext!.mounted) {
        Navigator.of(dialogContext!).pop();
      }
      await dialogFuture;
    }
  }

  Future<void> _autoCheckForUpdates() async {
    var attempted = false;
    try {
      if (!await UpdateService.instance.shouldAutoCheck()) return;
      attempted = true;
      final result = await UpdateService.instance.checkForUpdate();
      if (!mounted || !result.hasUpdate) return;
      final info = result.info!;
      if (!await UpdateService.instance.shouldAutoPrompt(info.version)) return;
      await UpdateService.instance.markPrompted(info.version);
      if (!mounted) return;
      await _showUpdatePrompt(info);
    } catch (_) {
      // 自动检查保持静默，不打断用户。
    } finally {
      if (attempted) {
        try {
          await UpdateService.instance.recordCheckAttempt();
        } catch (_) {}
      }
    }
  }

  Future<void> _manualCheckForUpdates() async {
    if (_checkingUpdate || !mounted) return;
    _checkingUpdate = true;
    try {
      final result = await _showProgressWhile<UpdateCheckResult>(
        '正在检查更新…',
        () async {
          try {
            return await UpdateService.instance.checkForUpdate();
          } catch (_) {
            final current = await UpdateService.instance.getCurrentVersion();
            return UpdateCheckResult.failure(
              current: current,
              message: '检查更新时发生异常，请稍后重试。',
            );
          } finally {
            await UpdateService.instance.recordCheckAttempt();
          }
        },
      );
      if (!mounted) return;
      if (result.hasUpdate) {
        await _showUpdatePrompt(result.info!);
      } else if (result.hasError) {
        await _showUpdateError(result.errorMessage!);
      } else {
        await showDialog<void>(
          context: context,
          builder: (dialogContext) => AlertDialog(
            title: const Text('已是最新版本'),
            content: Text('当前版本 ${result.current.display} 已是最新版本。'),
            actions: [
              FilledButton(
                onPressed: () => Navigator.pop(dialogContext),
                child: const Text('知道了'),
              ),
            ],
          ),
        );
      }
    } finally {
      _checkingUpdate = false;
    }
  }

  Future<void> _showUpdateError(String message) {
    return showDialog<void>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('检查更新失败'),
        content: Text(message),
        actions: [
          TextButton(
            onPressed: () {
              Navigator.pop(dialogContext);
              _openUrlFromUi('${UpdateService.repoUrl}/releases/latest');
            },
            child: const Text('访问 GitHub Releases'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('知道了'),
          ),
        ],
      ),
    );
  }

  String _cleanReleaseNotes(String raw) {
    final withoutLinks = raw.trim().replaceAllMapped(
      RegExp(r'\[([^\]]+)\]\((https?://[^)\s]+)\)'),
      (m) => '${m[1]}：${m[2]}',
    );
    final withoutHeadings = withoutLinks.replaceAll(
      RegExp(r'^#{1,6}[ \t]*', multiLine: true),
      '',
    );
    return withoutHeadings.replaceAll(RegExp(r'[*_`]+'), '').trim();
  }

  Future<void> _showUpdatePrompt(UpdateInfo info) async {
    final current = await UpdateService.instance.getCurrentVersion();
    if (!mounted) return;
    final rawNotes = _cleanReleaseNotes(info.releaseNotes);
    final notes = rawNotes.length > 1200
        ? '${rawNotes.substring(0, 1200)}…'
        : rawNotes;
    final shouldDownload = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text('发现新版本 v${info.version}'),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text('当前版本：${current.display}'),
              Text('最新版本：${info.display}'),
              const SizedBox(height: 8),
              Text(
                '安装包：${info.assetName}（${UpdateService.assetLabel(info.assetName)}）',
              ),
              const SizedBox(height: 8),
              const Text(
                '更新说明：',
                style: TextStyle(fontWeight: FontWeight.w600),
              ),
              Text(notes.isEmpty ? '暂无更新说明。' : notes),
              const SizedBox(height: 10),
              const Text('升级前请确保本地数据已妥善备份。下载将跳转到系统浏览器，安装时按系统提示确认。'),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('稍后'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('立即更新'),
          ),
        ],
      ),
    );
    if (shouldDownload == true && mounted) {
      await _startUpdateDownload(info);
    }
  }

  Future<void> _startUpdateDownload(UpdateInfo info) async {
    DownloadRoute? route;
    try {
      route = await _showProgressWhile<DownloadRoute?>(
        '正在检测可用下载线路…',
        () => UpdateService.instance.resolveDownloadRoute(info),
      );
    } catch (_) {
      route = null;
    }
    if (!mounted) return;
    if (route == null) {
      await _showDownloadFallbackDialog(info);
      return;
    }
    var launched = false;
    try {
      launched = await launchUrl(
        route.uri,
        mode: LaunchMode.externalApplication,
      );
    } catch (_) {
      launched = false;
    }
    if (!mounted) return;
    await _showDownloadLinkDialog(info, route, launched: launched);
  }

  Future<void> _showDownloadFallbackDialog(UpdateInfo info) {
    return showDialog<void>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('下载线路暂不可用'),
        content: Text(
          '未能检测到可用下载线路（已依次尝试加速线路与 GitHub 直连）。\n\n'
          '你可以打开 GitHub Releases 或官网手动下载 ${info.assetName}。',
        ),
        actions: [
          TextButton(
            onPressed: () {
              Navigator.pop(dialogContext);
              _openUrlFromUi('${UpdateService.repoUrl}/releases/latest');
            },
            child: const Text('GitHub Releases'),
          ),
          TextButton(
            onPressed: () {
              Navigator.pop(dialogContext);
              _openUrlFromUi(UpdateService.websiteUrl);
            },
            child: const Text('官网'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('关闭'),
          ),
        ],
      ),
    );
  }

  Future<void> _showDownloadLinkDialog(
    UpdateInfo info,
    DownloadRoute route, {
    required bool launched,
  }) {
    final link = route.uri.toString();
    return showDialog<void>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(launched ? '已打开系统浏览器' : '无法自动打开浏览器'),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                launched
                    ? '已通过下载线路「${route.label}」打开下载链接，请在浏览器中完成下载并按系统提示安装。'
                    : '未能自动调起浏览器，请复制下方链接到浏览器中下载。',
              ),
              const SizedBox(height: 8),
              Text('安装包：${info.assetName}'),
              Text('下载线路：${route.label}'),
              const SizedBox(height: 8),
              SelectableText(link),
              const SizedBox(height: 8),
              const Text('安装前请确认已备份本地数据。'),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () async {
              await Clipboard.setData(ClipboardData(text: link));
              if (!mounted || !dialogContext.mounted) return;
              Navigator.pop(dialogContext);
              ScaffoldMessenger.of(context)
                  .showSnackBar(const SnackBar(content: Text('下载链接已复制')));
            },
            child: const Text('复制链接'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('知道了'),
          ),
        ],
      ),
    );
  }

  Future<void> _toggleReimbursed(Project project, bool reimbursed) async {
    await DbService.instance.setProjectReimbursed(project.id!, reimbursed);
    HapticFeedback.mediumImpact();
    _load();
  }

  Future<void> _search() async {
    final project = await showSearch<Project?>(
      context: context,
      delegate: _ProjectSearchDelegate(_projects),
    );
    if (project != null && mounted) await _openProject(project);
  }
}

class _StickyTabBarDelegate extends SliverPersistentHeaderDelegate {
  _StickyTabBarDelegate(this.child);

  final TabBar child;

  @override
  double get minExtent => 48;

  @override
  double get maxExtent => 48;

  @override
  Widget build(
    BuildContext context,
    double shrinkOffset,
    bool overlapsContent,
  ) {
    return Material(
      color: Theme.of(context).colorScheme.surface,
      elevation: overlapsContent ? 1 : 0,
      child: Align(alignment: Alignment.bottomCenter, child: child),
    );
  }

  @override
  bool shouldRebuild(_StickyTabBarDelegate oldDelegate) =>
      oldDelegate.child != child;
}

class _ProjectCard extends StatelessWidget {
  const _ProjectCard({
    required this.project,
    required this.total,
    required this.count,
    required this.onTap,
    required this.onLongPress,
    required this.onToggleReimbursed,
  });

  final Project project;
  final double total;
  final int count;
  final VoidCallback onTap;
  final VoidCallback onLongPress;
  final ValueChanged<bool> onToggleReimbursed;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: Opacity(
        opacity: project.reimbursed ? 0.55 : 1.0,
        child: Card(
          child: InkWell(
            borderRadius: BorderRadius.circular(24),
            onTap: onTap,
            onLongPress: onLongPress,
            child: Padding(
              padding: const EdgeInsets.all(18),
              child: Row(
                children: [
                  Hero(
                    tag: 'project-${project.id}',
                    child: Container(
                      width: 48,
                      height: 48,
                      decoration: BoxDecoration(
                        color: scheme.primary.withValues(alpha: 0.1),
                        borderRadius: BorderRadius.circular(16),
                      ),
                      child: Icon(
                        project.type.icon,
                        color: scheme.primary,
                        size: 26,
                      ),
                    ),
                  ),
                  const SizedBox(width: 14),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          project.title,
                          style: Theme.of(context).textTheme.titleMedium
                              ?.copyWith(fontWeight: FontWeight.w700),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                        const SizedBox(height: 5),
                        Text(
                          '${fmtDateRange(project.startDate, project.endDate)} · $count 张发票',
                          style: Theme.of(context).textTheme.bodySmall
                              ?.copyWith(color: scheme.onSurfaceVariant),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(width: 8),
                  Column(
                    crossAxisAlignment: CrossAxisAlignment.end,
                    children: [
                      MoneyText(total, size: 18, color: scheme.primary),
                      const SizedBox(height: 2),
                      Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          ReimbursedButton(
                            reimbursed: project.reimbursed,
                            onToggle: onToggleReimbursed,
                          ),
                          Icon(
                            Icons.chevron_right,
                            size: 20,
                            color: scheme.onSurfaceVariant,
                          ),
                        ],
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// 项目搜索（M3 搜索体验）
class _ProjectSearchDelegate extends SearchDelegate<Project?> {
  _ProjectSearchDelegate(this.projects);

  final List<(Project, double, int)> projects;

  @override
  String get searchFieldLabel => '搜索项目（标题/事由）';

  @override
  List<Widget>? buildActions(BuildContext context) => [
    if (query.isNotEmpty)
      IconButton(
        icon: const Icon(Icons.clear),
        tooltip: '清空',
        onPressed: () => query = '',
      ),
  ];

  @override
  Widget? buildLeading(BuildContext context) =>
      BackButton(onPressed: () => close(context, null));

  @override
  Widget buildResults(BuildContext context) => _buildList(context);

  @override
  Widget buildSuggestions(BuildContext context) => _buildList(context);

  Widget _buildList(BuildContext context) {
    final q = query.trim();
    final filtered = q.isEmpty
        ? projects
        : projects
              .where(
                (t) =>
                    t.$1.title.contains(q) || (t.$1.purpose ?? '').contains(q),
              )
              .toList();
    if (filtered.isEmpty) {
      return const EmptyState(icon: Icons.search_off, title: '没有找到匹配的项目');
    }
    return ListView.builder(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 24),
      itemCount: filtered.length,
      itemBuilder: (context, index) {
        final t = filtered[index];
        return Card(
          child: ListTile(
            contentPadding: const EdgeInsets.symmetric(
              horizontal: 18,
              vertical: 6,
            ),
            leading: const Icon(Icons.flight_takeoff_rounded),
            title: Text(t.$1.title),
            subtitle: Text(
              '${fmtDateRange(t.$1.startDate, t.$1.endDate)} · ¥${fmtMoney(t.$2)}',
            ),
            trailing: const Icon(Icons.chevron_right),
            onTap: () => close(context, t.$1),
          ),
        );
      },
    );
  }
}

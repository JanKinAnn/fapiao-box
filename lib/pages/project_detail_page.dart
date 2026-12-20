import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_animate/flutter_animate.dart';

import '../models/models.dart';
import '../services/db_service.dart';
import '../services/export_cache_service.dart';
import '../services/file_service.dart';
import '../services/pdf_service.dart';
import '../widgets/widgets.dart';
import 'add_expense_page.dart';
import 'attachment_preview_page.dart';

class ProjectDetailPage extends StatefulWidget {
  const ProjectDetailPage({super.key, required this.project});

  final Project project;

  @override
  State<ProjectDetailPage> createState() => _ProjectDetailPageState();
}

class _ProjectDetailPageState extends State<ProjectDetailPage> {
  List<Expense> _expenses = [];
  final Map<int, Expense> _pendingExpenses = {};
  final Map<int, Future<ExpenseSaveOutcome>> _saveTasks = {};
  int _nextPendingId = -1;
  bool _loading = true;
  bool _exporting = false;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    final list = await DbService.instance.listExpenses(widget.project.id!);
    if (mounted) {
      setState(() {
        for (final entry in _pendingExpenses.entries) {
          final index = list.indexWhere((expense) => expense.id == entry.key);
          if (index == -1) {
            list.add(entry.value);
          } else {
            list[index] = entry.value;
          }
        }
        list.sort(_compareExpenses);
        _expenses = list;
        _loading = false;
      });
    }
  }

  double get _total => _expenses.fold(0, (sum, e) => sum + e.amount);

  Future<void> _addExpense() async {
    final saved = await Navigator.of(context).push<ExpenseSaveResult>(
      MaterialPageRoute(
        builder: (_) => AddExpensePage(tripId: widget.project.id!),
      ),
    );
    if (saved != null) _trackSave(saved);
  }

  void _trackSave(ExpenseSaveResult saved) {
    if (!mounted) return;
    final key = saved.expense.id ?? _nextPendingId--;
    final pending = _expenseWithId(saved.expense, key);
    setState(() {
      _pendingExpenses[key] = pending;
      _saveTasks[key] = saved.completion;
      final index = _expenses.indexWhere((expense) => expense.id == key);
      if (index == -1) {
        _expenses.add(pending);
      } else {
        _expenses[index] = pending;
      }
      _expenses.sort(_compareExpenses);
    });
    unawaited(_finishSave(key, saved.completion));
  }

  Future<void> _finishSave(int key, Future<ExpenseSaveOutcome> task) async {
    final outcome = await task;
    if (!mounted || !identical(_saveTasks[key], task)) return;
    setState(() {
      _saveTasks.remove(key);
      _pendingExpenses.remove(key);
    });
    await _load();
    if (!mounted) return;
    if (!outcome.saved) {
      showToastAboveBottomBar(context, '保存失败：${outcome.error ?? '未知错误'}');
    } else if (outcome.mergeSucceeded == false) {
      showToastAboveBottomBar(context, '发票与明细合并失败，可重新编辑并保存重试');
    }
  }

  Future<void> _exportPdf() async {
    final items = <PdfMergeItem>[];
    var exportedTotal = 0.0;
    for (final e in _expenses) {
      if (e.filePaths.isEmpty) continue;
      final nos = PdfService.paymentNosForExpense(e);
      final mode = PdfService.stampModeForExpense(e.category, nos);
      // 同一费用的全部附件（发票+明细/附加票据）作为一组合并导出，
      // 保证 detailOnly / invoiceCorner 等盖印模式按整组页面判定，
      // 而不是把发票与明细拆成独立项导致模式错误退化。
      final first = e.filePaths.first;
      items.add(
        PdfMergeItem(
          first,
          extraPaths: e.filePaths.skip(1).toList(),
          // New merged files already contain the stamp. Legacy merged files
          // without source metadata are restamped on export.
          paymentNos:
              FileService.isMergedInvoicePath(first) &&
                  e.sourceFilePaths.isNotEmpty
              ? const []
              : nos,
          paymentAmounts: e.paymentAmounts,
          notes: e.notes,
          stampMode: mode,
        ),
      );
      exportedTotal += e.amount;
    }
    if (items.isEmpty) {
      showToastAboveBottomBar(context, '暂无发票附件可合并，请先添加发票或拍照');
      return;
    }
    final totalAttachments = items.fold(
      0,
      (sum, item) => sum + item.allPaths.length,
    );
    final projectId = widget.project.id!;
    final signature = _exportSignature();
    // 发票等信息未变化且上次生成的 PDF 还在：直接打开缓存，不再重复合并
    final cached = await ExportCacheService.instance.read(projectId);
    if (cached != null && cached.signature == signature) {
      if (!mounted) return;
      await _openMergedPreview(
        cached.path,
        cached.fileName,
        cached.totalAttachments,
        cached.totalAmount,
      );
      return;
    }
    // 合并成功后才进入预览，失败时 outPath 保持为空
    var outName = '';
    var outPath = '';
    setState(() => _exporting = true);
    try {
      final dir = await FileService.instance.exportDir;
      final safeTitle = widget.project.title.replaceAll(
        RegExp(r'[\\/:*?"<>|\s]+'),
        '_',
      );
      final dateStr =
          '${widget.project.startDate.year}${widget.project.startDate.month.toString().padLeft(2, '0')}${widget.project.startDate.day.toString().padLeft(2, '0')}';
      // 同标题同日期的项目重名导出时追加序号，避免覆盖已有汇总文件
      outName = '${safeTitle}_发票汇总_$dateStr.pdf';
      outPath = '${dir.path}/$outName';
      var suffix = 2;
      while (await File(outPath).exists()) {
        outName = '${safeTitle}_发票汇总_${dateStr}_$suffix.pdf';
        outPath = '${dir.path}/$outName';
        suffix++;
      }
      await PdfService.instance.mergeToPdf(items, outPath);
      // 记录签名，供下次点击时判断能否直接复用
      await ExportCacheService.instance.write(
        projectId,
        ExportCacheEntry(
          signature: signature,
          path: outPath,
          fileName: outName,
          totalAttachments: totalAttachments,
          totalAmount: exportedTotal,
        ),
      );
      HapticFeedback.mediumImpact();
    } catch (e) {
      if (mounted) {
        showToastAboveBottomBar(context, '导出失败: $e');
      }
    } finally {
      if (mounted) setState(() => _exporting = false);
    }
    if (!mounted || outPath.isEmpty) return;
    await _openMergedPreview(outPath, outName, totalAttachments, exportedTotal);
  }

  /// 生成签名：项目信息 + 全部费用的关键字段，任一改动都会触发重新生成。
  ///
  /// 合并/盖印逻辑变化（如章节新增、盖印规则调整）时提升 [_exportSignatureVersion]，
  /// 让旧版本生成的缓存失效。
  static const int _exportSignatureVersion = 1;

  String _exportSignature() {
    final parts = <String>[
      'v$_exportSignatureVersion',
      widget.project.title,
      widget.project.purpose ?? '',
      widget.project.startDate.toIso8601String(),
      widget.project.endDate?.toIso8601String() ?? '',
    ];
    for (final e in _expenses) {
      parts.add(
        [
          e.category.name,
          e.title,
          e.amount.toString(),
          e.date.toIso8601String(),
          e.vendor ?? '',
          e.type.name,
          e.filePaths.join('|'),
          e.sourceFilePaths.join('|'),
          e.paymentNo ?? '',
          e.paymentNos.join('|'),
          e.paymentAmounts.map((a) => a?.toString() ?? '').join('|'),
          e.dateFrom?.toIso8601String() ?? '',
          e.dateTo?.toIso8601String() ?? '',
          e.fromStation ?? '',
          e.toStation ?? '',
          e.notes ?? '',
        ].join('\u0001'),
      );
    }
    return sha256.convert(utf8.encode(parts.join('\u0002'))).toString();
  }

  /// 打开合并结果预览（底部「分享」按钮由用户主动点击才弹出分享菜单）
  Future<void> _openMergedPreview(
    String path,
    String fileName,
    int totalAttachments,
    double total,
  ) async {
    final summary = '共 $totalAttachments 个附件 · 合计 ¥${fmtMoney(total)}';
    final text = '「${widget.project.title}」项目发票汇总（$summary）';
    await Navigator.of(context).push(
      MaterialPageRoute(
        builder: (_) => AttachmentPreviewPage(
          path: path,
          title: fileName,
          subtitle: summary,
          shareText: text,
        ),
      ),
    );
  }

  Future<void> _editExpense(Expense e) async {
    final action = await showModalBottomSheet<_ExpenseAction>(
      context: context,
      builder: (context) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (e.filePaths.isNotEmpty)
              ListTile(
                leading: const Icon(Icons.visibility_outlined),
                title: const Text('查看附件'),
                onTap: () => Navigator.pop(context, _ExpenseAction.view),
              ),
            ListTile(
              leading: Icon(
                Icons.edit_outlined,
                color: Theme.of(context).colorScheme.primary,
              ),
              title: Text(
                '编辑',
                style: TextStyle(color: Theme.of(context).colorScheme.primary),
              ),
              onTap: () => Navigator.pop(context, _ExpenseAction.edit),
            ),
            ListTile(
              leading: Icon(
                Icons.delete_outline,
                color: Theme.of(context).colorScheme.error,
              ),
              title: Text(
                '删除',
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
              onTap: () => Navigator.pop(context, _ExpenseAction.delete),
            ),
          ],
        ),
      ),
    );
    if (action == null) return;
    if (!mounted) return;

    switch (action) {
      case _ExpenseAction.view:
        await _viewFiles(e);
      case _ExpenseAction.delete:
        await _deleteExpense(e);
      case _ExpenseAction.edit:
        final saved = await Navigator.of(context).push<ExpenseSaveResult>(
          MaterialPageRoute(
            builder: (_) =>
                AddExpensePage(tripId: widget.project.id!, expense: e),
          ),
        );
        if (saved != null) _trackSave(saved);
    }
  }

  /// 删除费用：支持撤销（撤销期结束才清理文件）
  Future<void> _deleteExpense(Expense e) async {
    if (e.id != null) {
      setState(() {
        _saveTasks.remove(e.id);
        _pendingExpenses.remove(e.id);
      });
    }
    await DbService.instance.deleteExpense(e.id!);
    HapticFeedback.mediumImpact();
    _load();
    if (!mounted) return;
    final messenger = ScaffoldMessenger.of(context);
    messenger.clearSnackBars();
    final controller = messenger.showSnackBar(
      SnackBar(
        content: Text('已删除「${e.title}」'),
        duration: const Duration(seconds: 4),
        behavior: SnackBarBehavior.floating,
        margin: const EdgeInsets.fromLTRB(16, 0, 16, 84),
        action: SnackBarAction(
          label: '撤销',
          onPressed: () async {
            await DbService.instance.insertExpense(e);
            _load();
          },
        ),
      ),
    );
    controller.closed.then((reason) async {
      if (reason != SnackBarClosedReason.action) {
        for (final f in {...e.filePaths, ...e.sourceFilePaths}) {
          await FileService.instance.delete(f);
        }
      }
    });
  }

  Future<void> _viewFiles(Expense e) async {
    if (e.filePaths.isEmpty) return;
    // 发票与行程单在保存时已合并为单个附件，单附件可直接预览。
    if (e.filePaths.length == 1) {
      await _preview(e.filePaths.first);
      return;
    }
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
                '附件',
                style: Theme.of(context).textTheme.titleMedium
                    ?.copyWith(fontWeight: FontWeight.w700),
              ),
            ),
            for (final f in e.filePaths)
              ListTile(
                leading: Icon(
                  FileService.isImagePath(f)
                      ? Icons.image_outlined
                      : Icons.picture_as_pdf_outlined,
                ),
                title: Text(f.split('/').last),
                onTap: () => Navigator.pop(context, f),
              ),
          ],
        ),
      ),
    );
    if (picked != null && mounted) await _preview(picked);
  }

  Future<void> _preview(String path) async {
    await Navigator.of(context).push(
      MaterialPageRoute(builder: (_) => AttachmentPreviewPage(path: path)),
    );
  }

  @override
  Widget build(BuildContext context) {
    final project = widget.project;
    return Scaffold(
      floatingActionButton: FloatingActionButton.extended(
        onPressed: _addExpense,
        icon: const Icon(Icons.add),
        label: const Text('添加费用'),
      ),
      bottomNavigationBar: _expenses.isEmpty
          ? null
          : SafeArea(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(16, 8, 16, 16),
                child: FilledButton.icon(
                  onPressed: _exporting ? null : _exportPdf,
                  icon: _exporting
                      ? const SizedBox(
                          width: 18,
                          height: 18,
                          child: CircularProgressIndicator(
                            strokeWidth: 2.5,
                            color: Colors.white,
                          ),
                        )
                      : const Icon(Icons.ios_share),
                  label: Text(_exporting ? '正在合并生成…' : '合并导出 PDF'),
                ),
              ),
            ),
      body: _loading
          ? const SkeletonList()
          : RefreshIndicator(
              onRefresh: _load,
              child: CustomScrollView(
                slivers: [
                  SliverAppBar(pinned: true, title: Text(project.title)),
                  SliverToBoxAdapter(
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(16, 4, 16, 0),
                      child: SummaryHeaderCard(
                        header: fmtDateRange(
                          project.startDate,
                          project.endDate,
                        ),
                        leadingHero: Hero(
                          tag: 'project-${project.id}',
                          child: Container(
                            width: 44,
                            height: 44,
                            decoration: BoxDecoration(
                              color: Colors.white.withValues(alpha: 0.2),
                              borderRadius: BorderRadius.circular(14),
                            ),
                            child: const Icon(
                              Icons.flight_takeoff_rounded,
                              size: 22,
                              color: Colors.white,
                            ),
                          ),
                        ),
                        subHeader:
                            (project.purpose == null ||
                                project.purpose!.isEmpty)
                            ? null
                            : project.purpose!,
                        amount: _total,
                        footer: _expenses.isEmpty
                            ? null
                            : '共 ${_expenses.length} 笔费用 · ${_expenses.where((e) => e.filePaths.isNotEmpty).length} 份发票附件',
                      ).animate().fadeIn(duration: 300.ms),
                    ),
                  ),
                  if (_expenses.isEmpty)
                    SliverToBoxAdapter(
                      child: Padding(
                        padding: const EdgeInsets.only(top: 60, bottom: 100),
                        child: EmptyState(
                          icon: Icons.receipt_outlined,
                          title: '还没有费用记录',
                          subtitle: '导入 PDF 电子发票或拍照纸质发票，\n自动识别金额与事项',
                          action: FilledButton.tonalIcon(
                            onPressed: _addExpense,
                            icon: const Icon(Icons.add),
                            label: const Text('添加费用'),
                          ),
                        ),
                      ),
                    )
                  else ...[
                    SliverToBoxAdapter(
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(16, 20, 16, 0),
                        child: _CategorySummary(expenses: _expenses),
                      ),
                    ),
                    SliverToBoxAdapter(
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(16, 20, 16, 10),
                        child: Text(
                          '费用明细',
                          style: Theme.of(context).textTheme.titleMedium
                              ?.copyWith(fontWeight: FontWeight.w700),
                        ),
                      ),
                    ),
                    SliverPadding(
                      padding: const EdgeInsets.fromLTRB(16, 0, 16, 24),
                      sliver: SliverList(
                        delegate: SliverChildBuilderDelegate(
                          (context, index) =>
                              _ExpenseCard(
                                    expense: _expenses[index],
                                    isSaving: _saveTasks.containsKey(
                                      _expenses[index].id,
                                    ),
                                    onTap: () => _editExpense(_expenses[index]),
                                  )
                                  .animate()
                                  .fadeIn(
                                    delay: (40 + index * 40).ms,
                                    duration: 300.ms,
                                  )
                                  .slideY(
                                    begin: 0.06,
                                    end: 0,
                                    curve: Curves.easeOut,
                                  ),
                          childCount: _expenses.length,
                        ),
                      ),
                    ),
                  ],
                ],
              ),
            ),
    );
  }
}

enum _ExpenseAction { view, edit, delete }

int _compareExpenses(Expense a, Expense b) {
  final byDate = a.date.compareTo(b.date);
  if (byDate != 0) return byDate;
  return (a.id ?? 0).compareTo(b.id ?? 0);
}

Expense _expenseWithId(Expense expense, int id) => Expense(
  id: id,
  projectId: expense.projectId,
  category: expense.category,
  title: expense.title,
  amount: expense.amount,
  date: expense.date,
  vendor: expense.vendor,
  type: expense.type,
  filePaths: expense.filePaths,
  sourceFilePaths: expense.sourceFilePaths,
  paymentNo: expense.paymentNo,
  paymentNos: expense.paymentNos,
  paymentAmounts: expense.paymentAmounts,
  dateFrom: expense.dateFrom,
  dateTo: expense.dateTo,
  fromStation: expense.fromStation,
  toStation: expense.toStation,
  notes: expense.notes,
);

/// 分类统计条
class _CategorySummary extends StatelessWidget {
  const _CategorySummary({required this.expenses});

  final List<Expense> expenses;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final totals = {for (final c in ExpenseCategory.values) c: 0.0};
    for (final e in expenses) {
      totals[e.category] = totals[e.category]! + e.amount;
    }
    final used = ExpenseCategory.values.where((c) => totals[c]! > 0).toList();
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              '分类统计',
              style: Theme.of(context).textTheme.bodySmall
                  ?.copyWith(color: scheme.onSurfaceVariant),
            ),
            const SizedBox(height: 12),
            if (used.isEmpty)
              Text(
                '暂无数据',
                style: Theme.of(context).textTheme.bodyMedium
                    ?.copyWith(color: scheme.onSurfaceVariant),
              )
            else
              ...used.map(
                (c) => Padding(
                  padding: const EdgeInsets.symmetric(vertical: 4),
                  child: Row(
                    children: [
                      Icon(c.icon, size: 18, color: c.color),
                      const SizedBox(width: 10),
                      Text(
                        c.label,
                        style: Theme.of(context).textTheme.bodyMedium,
                      ),
                      const Spacer(),
                      MoneyText(totals[c]!, size: 16, color: scheme.onSurface),
                    ],
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }
}

/// 单笔费用卡片
class _ExpenseCard extends StatelessWidget {
  const _ExpenseCard({
    required this.expense,
    required this.isSaving,
    required this.onTap,
  });

  final Expense expense;
  final bool isSaving;
  final VoidCallback onTap;

  static const _attentionColor = Color(0xFFE8920C);

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final hasInvoice = expense.filePaths.isNotEmpty;
    final isPhoto = expense.type == ExpenseType.paperInvoice;
    final hasPaymentNo =
        expense.paymentNos.isNotEmpty || expense.paymentNo != null;
    final nos = expense.paymentNos.isNotEmpty
        ? expense.paymentNos
        : (expense.paymentNo == null ? const <String>[] : [expense.paymentNo!]);
    final needsAttention = !hasInvoice || isPhoto || !hasPaymentNo;

    // 备注小标签
    final badges = <String>[];
    if (!hasInvoice) badges.add('无发票附件');
    if (!hasPaymentNo) badges.add('无支付凭证');
    if (isPhoto) badges.add('照片票据');

    // 附加信息：住宿日期 / 车票行程 / 支付单号
    final extras = <String>[];
    if (expense.dateFrom != null && expense.dateTo != null) {
      final hotel = expense.category == ExpenseCategory.hotel;
      extras.add(
        hotel
            ? '入住 ${fmtShortDate(expense.dateFrom!)} - 离店 ${fmtShortDate(expense.dateTo!)}'
            : '行程 ${fmtShortDate(expense.dateFrom!)} - ${fmtShortDate(expense.dateTo!)}',
      );
    }
    if (expense.notes != null) extras.add(expense.notes!);
    if (expense.fromStation != null && expense.toStation != null) {
      extras.add('${expense.fromStation} → ${expense.toStation}');
    }

    return Padding(
      padding: const EdgeInsets.only(bottom: 10),
      child: Card(
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(24),
          side: needsAttention
              ? BorderSide(
                  color: _attentionColor.withValues(alpha: 0.65),
                  width: 1.2,
                )
              : BorderSide(color: scheme.outlineVariant),
        ),
        child: InkWell(
          borderRadius: BorderRadius.circular(24),
          onTap: isSaving ? null : onTap,
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Row(
              children: [
                CategoryAvatar(expense.category),
                const SizedBox(width: 14),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        expense.title,
                        style: Theme.of(context).textTheme.titleSmall
                            ?.copyWith(fontWeight: FontWeight.w600),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                      const SizedBox(height: 4),
                      Row(
                        children: [
                          if (expense.vendor != null)
                            Flexible(
                              child: Text(
                                expense.vendor!,
                                style: Theme.of(context).textTheme.bodySmall
                                    ?.copyWith(color: scheme.onSurfaceVariant),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                          if (expense.vendor != null)
                            Text(
                              ' · ',
                              style: TextStyle(color: scheme.onSurfaceVariant),
                            ),
                          Text(
                            fmtDate(expense.date),
                            style: Theme.of(context).textTheme.bodySmall
                                ?.copyWith(color: scheme.onSurfaceVariant),
                          ),
                        ],
                      ),
                      for (final extra in extras) ...[
                        const SizedBox(height: 3),
                        Text(
                          extra,
                          style: Theme.of(context).textTheme.bodySmall
                              ?.copyWith(color: scheme.onSurfaceVariant),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ],
                      const SizedBox(height: 5),
                      Wrap(
                        spacing: 6,
                        runSpacing: 4,
                        children: [
                          PillTag(
                            expense.type.label,
                            color: scheme.onSurfaceVariant,
                          ),
                          for (final no in nos.take(2))
                            PillTag('支付单号 $no', color: const Color(0xFF2B8A3E)),
                          if (nos.length > 2)
                            PillTag(
                              '另有 ${nos.length - 2} 笔单号',
                              color: const Color(0xFF2B8A3E),
                            ),
                          ...badges.map(
                            (b) => PillTag(b, color: const Color(0xFF9C6508)),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 8),
                if (isSaving)
                  const Padding(
                    padding: EdgeInsets.only(right: 10),
                    child: SizedBox(
                      width: 20,
                      height: 20,
                      child: CircularProgressIndicator(strokeWidth: 2.2),
                    ),
                  ),
                MoneyText(expense.amount, size: 17, color: scheme.onSurface),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

import 'package:flutter/material.dart';

import '../models/models.dart';
import '../pages/add_expense_page.dart';
import '../pages/new_project_page.dart';
import '../widgets/widgets.dart';
import 'db_service.dart';
import 'file_service.dart';
import 'invoice_parser.dart';
import 'pdf_service.dart';

class ImportFilesResult {
  const ImportFilesResult({required this.accepted, required this.completion});

  final bool accepted;
  final Future<bool> completion;
}

/// 统一的「文件归属项目」导入流程（分享接收 / 邮箱附件共用）
class ImportFlow {
  ImportFlow._();

  /// 把外部文件导入应用并归属项目：
  /// 1. 复制文件进应用私有目录（保证存储路径稳定）
  /// 2. 询问新建项目 / 添加到已有项目
  /// 3. 发票+行程单自动配对，逐个打开添加费用页
  static Future<ImportFilesResult> importFiles(
    BuildContext context,
    List<String> paths,
  ) async {
    if (paths.isEmpty) return _rejected();

    // 复制进应用私有目录
    final imported = <String>[];
    for (final p in paths) {
      try {
        imported.add(await FileService.instance.importFile(p));
      } catch (_) {}
    }
    if (imported.isEmpty) return _rejected();
    if (!context.mounted) {
      await _deleteImported(imported);
      return _rejected();
    }

    final choice = await showModalBottomSheet<String>(
      context: context,
      builder: (context) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: Text(
                '收到 ${imported.length} 个文件，添加到？',
                style: Theme.of(context).textTheme.titleMedium
                    ?.copyWith(fontWeight: FontWeight.w700),
              ),
            ),
            ListTile(
              leading: const Icon(Icons.add_circle_outline),
              title: const Text('新建项目'),
              onTap: () => Navigator.pop(context, 'new'),
            ),
            ListTile(
              leading: const Icon(Icons.luggage_outlined),
              title: const Text('添加到已有项目'),
              onTap: () => Navigator.pop(context, 'existing'),
            ),
            const SizedBox(height: 8),
          ],
        ),
      ),
    );
    if (choice == null || !context.mounted) {
      await _deleteImported(imported);
      return _rejected();
    }

    int? projectId;
    var createdProject = false;
    if (choice == 'new') {
      final project = await Navigator.of(context).push<Project>(
        MaterialPageRoute(
          fullscreenDialog: true,
          builder: (_) => const NewProjectPage(),
        ),
      );
      if (project != null) {
        projectId = await DbService.instance.insertProject(project);
        createdProject = true;
      }
    } else {
      projectId = await _pickProject(context);
    }
    if (projectId == null) {
      await _deleteImported(imported);
      return _rejected();
    }

    // 过滤非发票文档（酒店结账单等），不作为发票导入
    final toImport = <String>[];
    for (final path in imported) {
      if (!FileService.isImagePath(path) &&
          path.toLowerCase().endsWith('.pdf')) {
        try {
          final text = await PdfService.instance.extractText(path);
          if (InvoiceParser.isNonInvoiceDocument(text)) continue;
        } catch (_) {}
      }
      toImport.add(path);
    }
    if (toImport.isEmpty) {
      await _deleteImported(imported);
      if (createdProject) await DbService.instance.deleteProject(projectId);
      if (context.mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(const SnackBar(content: Text('附件中没有可导入的发票')));
      }
      return _rejected();
    }

    // 发票+行程单配对后逐个打开添加费用页
    final groups = await PdfService.groupInvoiceFiles(toImport);
    final savedPaths = <String>{};
    final saveTasks = <Future<ExpenseSaveOutcome>>[];
    for (final group in groups) {
      if (!context.mounted) break;
      final saved = await Navigator.of(context).push<ExpenseSaveResult>(
        MaterialPageRoute(
          builder: (_) => AddExpensePage(
            tripId: projectId!,
            initialFile: group.first,
            initialDetail: group.length > 1 ? group[1] : null,
          ),
        ),
      );
      if (saved != null) {
        savedPaths.addAll(group);
        saveTasks.add(saved.completion);
      }
    }
    for (final path in toImport) {
      if (!savedPaths.contains(path)) await FileService.instance.delete(path);
    }

    for (final p in imported) {
      if (!toImport.contains(p)) await FileService.instance.delete(p);
    }
    if (saveTasks.isEmpty && createdProject) {
      await DbService.instance.deleteProject(projectId);
    }
    if (saveTasks.isEmpty) return _rejected();

    return ImportFilesResult(
      accepted: true,
      completion: _finishImports(
        saveTasks,
        createdProjectId: createdProject ? projectId : null,
      ),
    );
  }

  static ImportFilesResult _rejected() =>
      ImportFilesResult(accepted: false, completion: Future<bool>.value(false));

  static Future<bool> _finishImports(
    List<Future<ExpenseSaveOutcome>> saveTasks, {
    required int? createdProjectId,
  }) async {
    var allSaved = false;
    var anySaved = false;
    try {
      final outcomes = await Future.wait(saveTasks);
      anySaved = outcomes.any((outcome) => outcome.saved);
      allSaved = outcomes.every((outcome) => outcome.saved);
    } catch (_) {}

    if (!anySaved && createdProjectId != null) {
      await DbService.instance.deleteProject(createdProjectId);
    }
    return allSaved;
  }

  static Future<void> _deleteImported(List<String> imported) async {
    for (final p in imported) {
      await FileService.instance.delete(p);
    }
  }

  /// 选择已有项目（先选类型，再选该类型下的项目）
  static Future<int?> _pickProject(BuildContext context) async {
    final type = await showModalBottomSheet<ProjectType>(
      context: context,
      builder: (context) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: Text(
                '选择项目类型',
                style: Theme.of(context).textTheme.titleMedium
                    ?.copyWith(fontWeight: FontWeight.w700),
              ),
            ),
            ListTile(
              leading: const Icon(Icons.flight_takeoff_rounded),
              title: const Text('出差'),
              onTap: () => Navigator.pop(context, ProjectType.business),
            ),
            ListTile(
              leading: const Icon(Icons.receipt_long_outlined),
              title: const Text('日常'),
              onTap: () => Navigator.pop(context, ProjectType.daily),
            ),
            const SizedBox(height: 8),
          ],
        ),
      ),
    );
    if (type == null || !context.mounted) return null;
    final projects = await DbService.instance.listProjects();
    final filtered = projects.where((t) => t.$1.type == type).toList();
    if (!context.mounted) return null;
    if (filtered.isEmpty) {
      ScaffoldMessenger.of(context)
          .showSnackBar(const SnackBar(content: Text('该类型下还没有项目，请先新建项目')));
      return null;
    }
    return showModalBottomSheet<int>(
      context: context,
      builder: (context) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: Text(
                '选择项目',
                style: Theme.of(context).textTheme.titleMedium
                    ?.copyWith(fontWeight: FontWeight.w700),
              ),
            ),
            Flexible(
              child: ListView(
                shrinkWrap: true,
                children: filtered
                    .map(
                      (t) => ListTile(
                        title: Text(t.$1.title),
                        subtitle: Text(
                          '${fmtDateRange(t.$1.startDate, t.$1.endDate)} · ¥${fmtMoney(t.$2)}',
                        ),
                        onTap: () => Navigator.pop(context, t.$1.id),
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
  }
}

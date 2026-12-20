import 'dart:convert';
import 'dart:io';

import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';

/// 合并导出缓存的元信息：记录上次生成时项目/费用的签名与产物路径
class ExportCacheEntry {
  const ExportCacheEntry({
    required this.signature,
    required this.path,
    required this.fileName,
    required this.totalAttachments,
    required this.totalAmount,
  });

  /// 生成内容的签名（项目与全部费用的关键字段哈希）
  final String signature;

  /// 已生成 PDF 的绝对路径
  final String path;

  /// PDF 文件名（预览页标题）
  final String fileName;

  /// 参与合并的附件数量
  final int totalAttachments;

  /// 参与合并的费用合计
  final double totalAmount;

  /// 签名与路径都有效才算可用的缓存记录
  bool get isValid => signature.isNotEmpty && path.isNotEmpty;

  factory ExportCacheEntry.fromJson(Map<String, dynamic> json) =>
      ExportCacheEntry(
        signature: json['signature'] as String? ?? '',
        path: json['path'] as String? ?? '',
        fileName: json['fileName'] as String? ?? '',
        totalAttachments: (json['totalAttachments'] as num?)?.toInt() ?? 0,
        totalAmount: (json['totalAmount'] as num?)?.toDouble() ?? 0,
      );

  Map<String, dynamic> toJson() => {
    'signature': signature,
    'path': path,
    'fileName': fileName,
    'totalAttachments': totalAttachments,
    'totalAmount': totalAmount,
  };
}

/// 合并导出缓存：费用信息未变化时复用上次生成的汇总 PDF，避免每次点击都重新合并。
///
/// 元信息存放在应用支持目录（不上传到导出目录，避免用户看到缓存文件），
/// 缓存文件本身仍在导出目录中，被清理后会自动重新生成。
class ExportCacheService {
  ExportCacheService._();
  static final ExportCacheService instance = ExportCacheService._();

  Future<File> _metaFile(int projectId) async {
    final support = await getApplicationSupportDirectory();
    final dir = Directory(p.join(support.path, 'export_cache'));
    if (!await dir.exists()) await dir.create(recursive: true);
    return File(p.join(dir.path, 'project_$projectId.json'));
  }

  /// 读取可用的缓存记录；缓存不存在、已损坏或 PDF 已丢失时返回 null
  Future<ExportCacheEntry?> read(int projectId) async {
    try {
      final file = await _metaFile(projectId);
      if (!await file.exists()) return null;
      final decoded = jsonDecode(await file.readAsString());
      if (decoded is! Map<String, dynamic>) return null;
      final entry = ExportCacheEntry.fromJson(decoded);
      if (!entry.isValid) return null;
      if (!await File(entry.path).exists()) return null;
      return entry;
    } catch (_) {
      return null;
    }
  }

  /// 记录本次导出结果；写入失败不影响导出本身
  Future<void> write(int projectId, ExportCacheEntry entry) async {
    try {
      final file = await _metaFile(projectId);
      await file.writeAsString(jsonEncode(entry.toJson()));
    } catch (_) {
      // 缓存只是加速手段，失败时下次重新生成即可
    }
  }

  /// 清除指定项目的缓存记录（生成文件保留）
  Future<void> clear(int projectId) async {
    try {
      final file = await _metaFile(projectId);
      if (await file.exists()) await file.delete();
    } catch (_) {}
  }
}

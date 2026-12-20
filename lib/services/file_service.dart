import 'dart:io';

import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';
import 'package:uuid/uuid.dart';

/// 发票文件存储（应用私有目录）
class FileService {
  FileService._();
  static final FileService instance = FileService._();

  static const _uuid = Uuid();

  Future<Directory> get _invoicesDir async {
    final docs = await getApplicationDocumentsDirectory();
    final dir = Directory(p.join(docs.path, 'invoices'));
    if (!await dir.exists()) {
      await dir.create(recursive: true);
    }
    return dir;
  }

  Future<Directory> get exportDir async {
    final docs = await getApplicationDocumentsDirectory();
    final dir = Directory(p.join(docs.path, 'exports'));
    if (!await dir.exists()) {
      await dir.create(recursive: true);
    }
    return dir;
  }

  Future<Directory> get _mailDir async {
    final docs = await getApplicationDocumentsDirectory();
    final dir = Directory(p.join(docs.path, 'mailbox'));
    if (!await dir.exists()) {
      await dir.create(recursive: true);
    }
    return dir;
  }

  /// 保存邮件附件，返回路径
  Future<String> saveMailAttachment(List<int> bytes, String ext) async {
    final dest = p.join((await _mailDir).path, '${_uuid.v4()}$ext');
    await File(dest).writeAsBytes(bytes);
    return dest;
  }

  /// 把选中的文件复制进应用私有目录，返回新路径
  Future<String> importFile(String srcPath) async {
    final ext = p.extension(srcPath).isEmpty ? '.bin' : p.extension(srcPath);
    final dest = p.join((await _invoicesDir).path, '${_uuid.v4()}$ext');
    await File(srcPath).copy(dest);
    return dest;
  }

  /// 保存字节数据为发票文件，返回新路径
  Future<String> saveBytes(List<int> bytes, String ext) async {
    final dest = p.join((await _invoicesDir).path, '${_uuid.v4()}$ext');
    await File(dest).writeAsBytes(bytes);
    return dest;
  }

  /// 在发票目录生成一个新文件路径（不创建文件）
  Future<String> newInvoicePath(String ext) async {
    final e = ext.startsWith('.') ? ext : '.$ext';
    return p.join((await _invoicesDir).path, '${_uuid.v4()}$e');
  }

  /// 发票和行程单保存后合为一个长期附件；前缀让导出时避免重复盖印支付单号。
  Future<String> newMergedInvoicePath() async {
    return p.join((await _invoicesDir).path, 'merged_${_uuid.v4()}.pdf');
  }

  static bool isMergedInvoicePath(String path) =>
      p.basename(path).startsWith('merged_');

  Future<void> delete(String? path) async {
    if (path == null) return;
    try {
      final f = File(path);
      if (await f.exists()) await f.delete();
    } catch (_) {}
  }

  static bool isImagePath(String path) => [
    '.jpg',
    '.jpeg',
    '.png',
    '.webp',
    '.bmp',
  ].contains(p.extension(path).toLowerCase());
}

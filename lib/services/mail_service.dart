import 'package:archive/archive.dart';
import 'package:enough_mail/enough_mail.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:path/path.dart' as p;

import 'auth_service.dart';
import 'db_service.dart';
import 'file_service.dart';
import 'invoice_parser.dart';
import 'pdf_service.dart';

/// 服务端下发的收件邮箱连接参数（仅内部使用）
class _MailEndpoint {
  const _MailEndpoint({
    required this.host,
    required this.port,
    required this.ssl,
    required this.username,
    required this.password,
  });

  final String host;
  final int port;
  final bool ssl;
  final String username;
  final String password;
}

/// 同步结果
class MailSyncResult {
  const MailSyncResult({required this.newMails, this.error, this.retryable = true});

  final int newMails;
  final String? error;

  /// false 表示「非故障却无事可做」（如未登录/邮箱尚未开通），
  /// 后台周期任务不应因此触发系统退避重试。
  final bool retryable;

  bool get ok => error == null;
}

/// 邮箱收发件服务（IMAP，方案 A：App 内轮询，预留方案 B 接口）。
/// 收件邮箱由发票盒子服务端统一分配（地址 + IMAP 凭据随登录用户状态下发），
/// 不再使用本机自定义 SMTP/IMAP 设置。
class MailService {
  MailService._();

  static final MailService instance = MailService._();

  static const _storage = FlutterSecureStorage();
  // 旧版本「自定义邮箱设置」遗留的本地键，升级后清理，不再读取
  static const _legacyConfigKey = 'mail_config';
  static const _legacyLastUidKey = 'mail_last_uid';

  /// 清理旧版本保存在本机的自定义 IMAP 配置（自定义收信设置已下线）
  Future<void> clearLegacyConfig() async {
    try {
      await _storage.delete(key: _legacyConfigKey);
      await _storage.delete(key: _legacyLastUidKey);
    } catch (_) {
      // 测试环境无安全存储插件时忽略
    }
  }

  /// 取当前登录用户的服务端邮箱凭据；未登录/未开通返回 null
  Future<_MailEndpoint?> _resolveEndpoint() async {
    var user = AuthService.instance.user;
    if (user == null) return null;
    // 每次都尝试刷新：管理员改前缀/修改密码/套餐到期回收后，邮箱账号与凭据会变化
    final fresh = await AuthService.instance.refreshUser();
    if (fresh != null) user = fresh;
    final mb = user.mailAccount.mailbox;
    if (mb == null || !mb.isReady) return null;
    return _MailEndpoint(
      host: mb.imapHost!,
      port: mb.imapPort ?? 993,
      ssl: mb.imapSsl,
      username: mb.username!,
      password: mb.password!,
    );
  }

  /// 连接+登录（DNS/网络抖动重试 3 次）
  Future<void> _connectWithRetry(ImapClient client, _MailEndpoint endpoint) async {
    Object? lastError;
    for (var attempt = 0; attempt < 3; attempt++) {
      try {
        await client.connectToServer(endpoint.host, endpoint.port, isSecure: endpoint.ssl);
        await client.login(endpoint.username, endpoint.password);
        return;
      } catch (e) {
        lastError = e;
        if (attempt < 2) {
          await Future.delayed(Duration(milliseconds: 600 * (attempt + 1)));
        }
      }
    }
    throw lastError!;
  }

  // ---------------- 同步 ----------------

  /// 同步邮箱：导入所有「尚未导入过」的发票邮件（历史邮件默认全部同步，
  /// 用户自行选择删除），每批最多 50 封，多次同步逐步导入更早的邮件
  Future<MailSyncResult> sync() async {
    final user = AuthService.instance.user;
    if (user == null) {
      // 未登录不是故障：后台任务返回 ok，避免 workmanager 反复退避重试
      return const MailSyncResult(newMails: 0, error: '请先登录账号', retryable: false);
    }
    final endpoint = await _resolveEndpoint();
    if (endpoint == null) {
      final status = AuthService.instance.user?.mailAccount.mailbox?.status;
      final msg = status == 'pending'
          ? '邮箱正在开通中，请稍后重试'
          : status == 'error'
              ? '邮箱服务开通失败，请联系管理员'
              : '邮箱服务尚未开通';
      return MailSyncResult(newMails: 0, error: msg, retryable: false);
    }

    final client = ImapClient(isLogEnabled: false);
    try {
      await _connectWithRetry(client, endpoint);
      await client.selectInbox();

      final search = await client.uidSearchMessages(searchCriteria: 'ALL');
      final allIds = search.matchingSequence?.toList() ?? const <int>[];
      final targets = selectUidsToImport(
        allIds,
        await DbService.instance.existingMailUids(),
        await DbService.instance.deletedMailUids(),
      );
      if (targets.isEmpty) return const MailSyncResult(newMails: 0);

      var newMails = 0;
      final failures = <String>[];
      for (final uid in targets) {
        try {
          final fetch = await client.uidFetchMessage(uid, '(UID ENVELOPE BODY.PEEK[])');
          if (fetch.messages.isEmpty) {
            await DbService.instance.markMailScanned(uid);
            continue;
          }
          final message = fetch.messages.first;
          if (await _importMessage(message, uid)) {
            newMails++;
          } else {
            await DbService.instance.markMailScanned(uid);
          }
        } catch (e) {
          failures.add('$e');
        }
      }
      if (newMails == 0 && failures.isNotEmpty) {
        return MailSyncResult(newMails: 0, error: '邮件处理失败: ${failures.first}');
      }
      return MailSyncResult(newMails: newMails);
    } on ImapException catch (e) {
      return MailSyncResult(newMails: 0, error: e.message);
    } catch (e) {
      return MailSyncResult(newMails: 0, error: '$e');
    } finally {
      try {
        await client.logout();
      } catch (_) {}
    }
  }

  /// 选择需要导入的邮件：全部 UID 中排除已导入与用户已删除的，
  /// 最多 50 封（新邮件优先）
  static List<int> selectUidsToImport(List<int> allUids, Set<int> importedUids, [Set<int> deletedUids = const {}]) {
    final missing = allUids.where((u) => !importedUids.contains(u) && !deletedUids.contains(u)).toList()..sort();
    if (missing.isEmpty) return const <int>[];
    return missing.length > 50 ? missing.sublist(missing.length - 50) : missing;
  }

  /// 导入单封邮件：保存元数据 + 下载 PDF/图片附件（含 zip 压缩包内的票据），
  /// 并提取正文中的发票下载链接（部分票据需跳转网页下载）
  Future<bool> _importMessage(MimeMessage message, int uid) async {
    final subject = message.decodeSubject() ?? '';
    final from = message.envelope?.from?.first;
    final sender = from == null ? '' : '${from.personalName ?? ''} <${from.email}>';
    final links = extractInvoiceLinks(message, subject);

    // 收集所有附件文件（解压 zip 内的 PDF/图片）
    final attachments = <String>[];
    for (final part in message.allPartsFlat) {
      final top = part.mediaType.top;
      if (top == MediaToptype.text || top == MediaToptype.multipart) continue;
      final bytes = part.decodeContentBinary();
      if (bytes == null || bytes.isEmpty) continue;
      await _importAttachmentPart(bytes, part.decodeFileName(), attachments);
      if (attachments.length >= 50) break;
    }
    // 附件分类（发票/明细附件/未知），仅 PDF 快速判断；
    // 酒店结账单等非发票附件直接丢弃，不作为发票导入
    final kinds = <String>[];
    final kept = <String>[];
    for (final a in attachments) {
      if (!a.toLowerCase().endsWith('.pdf')) {
        kept.add(a);
        kinds.add('unknown');
        continue;
      }
      try {
        final text = await PdfService.instance.extractText(a);
        if (isNonInvoiceDocument(text)) {
          await FileService.instance.delete(a);
          continue;
        }
        kept.add(a);
        kinds.add(InvoiceParser.looksLikeDetailSheet(text) ? 'detail' : 'invoice');
      } catch (_) {
        kept.add(a);
        kinds.add('unknown');
      }
    }
    attachments
      ..clear()
      ..addAll(kept);
    // 部分平台不附加文件，只在邮件正文中提供发票下载链接。
    if (attachments.isEmpty && links.isEmpty) return false;

    final mailId = await DbService.instance.insertMail(
      uid: uid,
      subject: subject,
      sender: sender,
      receivedAt: message.decodeDate() ?? DateTime.now(),
      links: links,
    );
    if (mailId == null) {
      // 前台手动同步与后台任务竞争时，唯一约束可能已由另一个同步写入。
      // 清理本次下载的重复文件，避免邮箱目录中留下孤儿附件。
      for (final path in attachments) {
        await FileService.instance.delete(path);
      }
      return false;
    }
    try {
      for (var i = 0; i < attachments.length; i++) {
        await DbService.instance.insertMailAttachment(mailId, attachments[i], kinds[i]);
      }
    } catch (_) {
      // 不保留只写入一部分附件的邮件，下次同步可完整重试。
      await DbService.instance.deleteMail(mailId);
      for (final path in attachments) {
        await FileService.instance.delete(path);
      }
      rethrow;
    }
    return true;
  }

  /// 是否为「非发票」文档（酒店结账单等），邮件同步时不作为发票导入
  static bool isNonInvoiceDocument(String pdfText) => InvoiceParser.isNonInvoiceDocument(pdfText);

  /// 提取正文中的发票下载链接（部分票据需跳转网页手动下载）
  static List<String> extractInvoiceLinks(MimeMessage message, String subject) {
    final body = StringBuffer();
    for (final part in message.allPartsFlat) {
      if (part.mediaType.top == MediaToptype.text) {
        final t = part.decodeContentText();
        if (t != null && t.isNotEmpty) body.writeln(t);
      }
    }
    final text = body.toString();
    if (text.isEmpty) return const [];

    // 邮件主题/正文与发票相关才收集链接，避免误收集广告链接
    final related = RegExp(
      r'发票|电子客票|购票|行程|invoice|fapiao|dzfp|发票',
      caseSensitive: false,
    ).hasMatch(subject + text.substring(0, text.length.clamp(0, 500)));
    if (!related) return const [];

    final urls = <String>[];
    for (final m in RegExp(r'''https?://[^\s"<>'（）】]+''').allMatches(text)) {
      var u = m.group(0)!.replaceAll(RegExp(r'[.,;（）】]+$'), '');
      final lower = u.toLowerCase();
      // 过滤图片资源与追踪链接（邮件模板图、SES/云追踪）
      if (RegExp(r'\.(png|jpe?g|gif|webp)($|\?)').hasMatch(lower)) continue;
      if (lower.contains('cloudses.com') || lower.contains('aliyuncs.com')) continue;
      if (urls.contains(u)) continue;
      urls.add(u);
      if (urls.length >= 3) break;
    }
    return urls;
  }

  static const _imageExts = ['.jpg', '.jpeg', '.png', '.webp', '.bmp'];

  /// 附件判别不依赖 MIME（实际常为 octet-stream），
  /// 优先按文件名扩展名，其次按魔数识别；zip 则解压出内部票据
  Future<void> _importAttachmentPart(List<int> bytes, String? name, List<String> out) async {
    for (final (ext, content) in expandAttachment(bytes, name)) {
      out.add(await FileService.instance.saveMailAttachment(content, ext));
    }
  }

  /// 把一段附件字节展开为票据文件列表（[(扩展名, 内容)]）：
  /// - PDF/图片按扩展名或魔数识别
  /// - zip 压缩包（12306 发票）解压出内部 PDF/图片，最多一层嵌套
  static List<(String, List<int>)> expandAttachment(List<int> bytes, String? name) {
    const maxFiles = 50;
    const maxArchiveBytes = 32 * 1024 * 1024;
    const maxExpandedBytes = 128 * 1024 * 1024;
    final out = <(String, List<int>)>[];
    final seen = <List<int>>[];
    var expandedBytes = 0;

    bool seenBefore(List<int> b) => seen.any((s) => s.length == b.length && _sameBytes(s, b));

    void add(List<int> b, String e) {
      if (out.length >= maxFiles || expandedBytes + b.length > maxExpandedBytes) return;
      out.add((e, b));
      expandedBytes += b.length;
    }

    late void Function(List<int>, int) unzip;

    void walk(List<int> b, String? n, int depth) {
      if (out.length >= maxFiles) return;
      final lower = (n ?? '').toLowerCase();
      final ext = p.extension(lower).toLowerCase();
      // 邮件模板装饰图片（CID 风格文件名 x@y.png 或极小图片）直接跳过
      final isDecorImage =
          _imageExts.contains(ext) &&
          (RegExp(r'^[A-Za-z0-9]+@[A-Za-z0-9.]+\.(png|jpe?g)$').hasMatch(lower) || (b.length < 8 * 1024));
      if (isDecorImage) return;
      if (ext == '.pdf' || _imageExts.contains(ext)) {
        add(b, ext);
        return;
      }
      if (ext == '.zip') {
        unzip(b, depth);
        return;
      }
      if (_isPdf(b)) {
        add(b, '.pdf');
      } else if (_isZip(b)) {
        unzip(b, depth);
      } else if (b.length > 3 && b[0] == 0xFF && b[1] == 0xD8) {
        add(b, '.jpg');
      } else if (b.length > 8 && b[0] == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47) {
        add(b, '.png');
      }
    }

    unzip = (List<int> b, int depth) {
      if (depth > 1 || out.length >= maxFiles || b.length > maxArchiveBytes) return;
      if (seenBefore(b)) return;
      seen.add(b);
      try {
        final archive = ZipDecoder().decodeBytes(b);
        for (final file in archive.files) {
          if (!file.isFile || file.size <= 0 || file.size > maxArchiveBytes) continue;
          if (expandedBytes + file.size > maxExpandedBytes) return;
          final content = file.readBytes();
          if (content == null || content.isEmpty) continue;
          walk(content, file.name, depth + 1);
          if (out.length >= maxFiles) return;
        }
      } catch (_) {}
    };

    walk(bytes, name, 0);
    return out;
  }

  static bool _sameBytes(List<int> a, List<int> b) {
    for (var i = 0; i < a.length; i++) {
      if (a[i] != b[i]) return false;
    }
    return true;
  }

  static bool _isPdf(List<int> bytes) =>
      bytes.length > 5 && bytes[0] == 0x25 && bytes[1] == 0x50 && bytes[2] == 0x44 && bytes[3] == 0x46; // %PDF

  static bool _isZip(List<int> bytes) => bytes.length > 4 && bytes[0] == 0x50 && bytes[1] == 0x4B; // PK
}

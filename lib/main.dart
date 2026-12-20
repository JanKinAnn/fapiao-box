import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:enough_mail/enough_mail.dart';
import 'package:path_provider/path_provider.dart';
import 'package:pdfrx/pdfrx.dart';
import 'package:workmanager/workmanager.dart';

import 'app_localization.dart';
import 'pages/home_page.dart';
import 'services/auth_service.dart';
import 'services/db_service.dart';
import 'services/invoice_parser.dart';
import 'services/mail_service.dart';
import 'services/pdf_service.dart';
import 'theme.dart';

/// 后台任务入口（workmanager 独立 isolate）
@pragma('vm:entry-point')
void mailSyncDispatcher() {
  WidgetsFlutterBinding.ensureInitialized();
  Workmanager().executeTask((task, inputData) async {
    if (task == 'mail_sync') {
      // 后台 isolate 不经过 main()：只从安全存储恢复本地会话（不阻塞、不主动请求 /me）；
      // 需要最新邮箱凭据时由 MailService.sync() 的 _resolveEndpoint() 按需刷新。
      if (!AuthService.instance.isAuthenticated) {
        try {
          await AuthService.instance.restoreLocal();
        } catch (_) {
          // 恢复失败按未登录处理，sync() 会返回非重试结果
        }
      }
      final result = await MailService.instance.sync();
      // 未登录/邮箱未开通等「非故障」场景视为成功，避免系统按失败退避重试浪费电量
      return result.retryable ? result.ok : true;
    }
    return true;
  });
}

/// 邮箱同步自检（真机联调用：--dart-define=MAIL_DIAG=true 构建）
const bool kMailDiag = bool.fromEnvironment('MAIL_DIAG');

Future<void> _runMailDiag() async {
  final docs = await getApplicationDocumentsDirectory();
  final f = File('${docs.path}/diag_mail.txt');
  final log = IOSink(f.openWrite(mode: FileMode.write));

  Future<void> flush(String line) async {
    log.writeln(line);
    await log.flush();
  }

  try {
    // 使用当前登录账号由服务端分配/下发的收件邮箱（自定义 IMAP 设置已下线）
    final mb = AuthService.instance.user?.mailAccount.mailbox;
    if (mb == null || !mb.isReady) {
      await flush('MAIL_DIAG：当前登录账号未开通邮箱服务（请先登录并确认邮箱状态）。');
      return;
    }
    final diagHost = mb.imapHost!;
    final diagPort = mb.imapPort ?? 993;
    final diagSsl = mb.imapSsl;
    final diagUser = mb.username!;
    final diagPassword = mb.password!;
    final result = await MailService.instance.sync();
    await flush('sync new=${result.newMails} err=${result.error}');

    final mails = await DbService.instance.listMails();
    await flush('mails=${mails.length}');
    for (final m in mails) {
      final subject = m['subject'] ?? '';
      final links = (m['links'] as String? ?? '')
          .split('\n')
          .where((l) => l.isNotEmpty)
          .toList();
      final atts = await DbService.instance.mailAttachments(m['id'] as int);
      await flush('mail: $subject | attachments=${atts.length} | links=$links');
      for (final a in atts) {
        final path = a['path'] as String;
        final name = path.split('/').last;
        if (path.endsWith('.pdf')) {
          final text = await PdfService.instance.extractText(path);
          final r = InvoiceParser.parseEInvoice(text);
          await flush(
            '  附件 $name: amount=${r.amount} date=${r.date} title=${r.title} '
            'train=${r.trainNo} from=${r.fromStation} to=${r.toStation} vendor=${r.vendor}',
          );
        } else {
          await flush('  附件 $name (图片)');
        }
      }
    }

    // 复现同步抓取细节
    try {
      final client = ImapClient(isLogEnabled: false);
      await client.connectToServer(diagHost, diagPort, isSecure: diagSsl);
      await client.login(diagUser, diagPassword);
      await client.selectInbox();
      final s1 = await client.uidSearchMessages(searchCriteria: 'ALL');
      await flush('uidSearch ALL: ${s1.matchingSequence?.toList()}');
      final box = await client.selectInbox();
      final st = await client.statusMailbox(box, [
        StatusFlags.messages,
        StatusFlags.uidNext,
      ]);
      await flush('inbox status uidnext=${st.uidNext}');
      for (final uid in s1.matchingSequence!.toList()) {
        await flush('fetch uid=$uid ...');
        try {
          final fetch = await client
              .uidFetchMessage(uid, '(UID ENVELOPE BODY.PEEK[])')
              .timeout(const Duration(seconds: 30));
          await flush('uid=$uid fetchMessages=${fetch.messages.length}');
          for (final m in fetch.messages) {
            for (final part in m.allPartsFlat) {
              final top = part.mediaType.top;
              if (top == MediaToptype.text || top == MediaToptype.multipart) {
                continue;
              }
              final bytes = part.decodeContentBinary();
              await flush(
                '  part ${part.decodeFileName()} type=${part.mediaType} bytes=${bytes?.length}',
              );
            }
          }
        } catch (e) {
          await flush('uid=$uid fetch err: $e');
        }
      }
      await client.logout();
    } catch (e) {
      await flush('diag imap err: $e');
    }
    await flush('DIAG DONE');
  } catch (e, st) {
    log.writeln('MAIL_DIAG error: $e');
    log.writeln('$st');
  } finally {
    await log.close();
  }
}

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  SystemChrome.setSystemUIOverlayStyle(
    SystemUiOverlayStyle(
      statusBarColor: Colors.transparent,
      systemNavigationBarColor: Colors.transparent,
    ),
  );
  await DbService.instance.db;
  pdfrxFlutterInitialize();
  // 清理旧版本遗留的自定义 IMAP 配置（自定义收信设置已下线，凭据改由服务端下发）
  await MailService.instance.clearLegacyConfig();
  await Workmanager().initialize(mailSyncDispatcher);
  // 会话恢复：本地优先，读取缓存会话立即启动；/me 静默刷新放到 runApp 之后，
  // 网络不可用不阻塞启动、不清理本地会话。
  await AuthService.instance.restoreLocal();
  if (kMailDiag) {
    runApp(const SizedBox());
    await _runMailDiag();
    return;
  }
  runApp(const TripExpenseApp());
  unawaited(AuthService.instance.refreshUser());
  // 注册周期同步任务（约 30 分钟一次，系统可能合并调度）
  try {
    await Workmanager().registerPeriodicTask(
      'mail_sync',
      'mail_sync',
      frequency: const Duration(minutes: 30),
      existingWorkPolicy: ExistingPeriodicWorkPolicy.keep,
    );
  } catch (_) {
    // 某些设备禁用后台调度时不应影响前台记账功能。
  }
}

class TripExpenseApp extends StatelessWidget {
  const TripExpenseApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: '发票盒子',
      debugShowCheckedModeBanner: false,
      // 应用仅提供简体中文界面：日期选择器等 Material 内置文案随 locale 切换。
      locale: appLocale,
      supportedLocales: appSupportedLocales,
      localizationsDelegates: appLocalizationsDelegates,
      theme: AppTheme.light(),
      darkTheme: AppTheme.dark(),
      themeMode: ThemeMode.system,
      home: const HomePage(),
    );
  }
}

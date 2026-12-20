import 'package:flutter/services.dart';
import 'package:share_plus/share_plus.dart';

/// 接收其他 App 分享过来的文件（PDF/图片）
class ShareIntentService {
  ShareIntentService._();

  static const _channel = MethodChannel('app/share_intent');

  /// 拉取待处理的分享文件（取走后清空），返回缓存中的临时路径
  static Future<List<String>> getPendingFiles() async {
    try {
      final result = await _channel.invokeMethod<List<dynamic>>(
        'getPendingFiles',
      );
      return result?.cast<String>() ?? const [];
    } on PlatformException {
      return const [];
    } on MissingPluginException {
      return const [];
    }
  }

  /// App 运行中收到分享时回调
  static void setArrivedHandler(void Function() handler) {
    _channel.setMethodCallHandler((call) async {
      if (call.method == 'sharedFilesArrived') handler();
    });
  }

  static void clearHandler() {
    _channel.setMethodCallHandler(null);
  }

  /// 使用 Android 系统分享面板分享文件。
  ///
  /// 其他平台或原生启动失败时返回 false，由调用方回退到 share_plus。
  static Future<bool> shareFileWithChooser(String path, String text) async {
    try {
      return await _channel.invokeMethod<bool>('shareFileWithChooser', {
            'path': path,
            'text': text,
          }) ??
          false;
    } on PlatformException {
      return false;
    } on MissingPluginException {
      return false;
    }
  }

  /// 分享文件并弹出系统分享菜单：优先走原生分享面板，
  /// 不支持的平台回退到 share_plus。
  static Future<void> shareFile(String path, String text) async {
    final opened = await shareFileWithChooser(path, text);
    if (opened) return;
    await SharePlus.instance.share(
      ShareParams(files: [XFile(path)], text: text),
    );
  }
}

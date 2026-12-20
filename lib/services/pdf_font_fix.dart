import 'dart:async';

import 'package:flutter/services.dart';
import 'package:pdfrx/pdfrx.dart';

/// 修复「PDF 未嵌入中文字体导致渲染缺字」的工具。
///
/// 背景：12306 火车票等 PDF 只引用 SimHei/SimSun/DengXian/KaiTi 等系统字体
/// 而不嵌入字形，PDFium（pdfrx）渲染时中文全部空白（文本层仍可提取）。
///
/// 通过 [fontManager] / [openWithFonts]：内置 NotoSansSC 子集字体，经 pdfrx
/// FontManager 为缺失的中文字体提供替代字体（应用内预览/渲染保持矢量清晰）。
class PdfFontFix {
  PdfFontFix._();

  static final PdfFontFix instance = PdfFontFix._();

  static PdfFontManager? _fontManager;

  /// 为缺失中文字体提供 NotoSansSC 子集字体的管理器（进程内复用）
  static PdfFontManager get fontManager => _fontManager ??= PdfFontManager(resolvers: [_NotoCjkResolver()]);

  /// 打开 PDF：若存在缺失字体，等待字体加载完成后重开文档
  static Future<PdfDocument> openWithFonts(
    String filePath, {
    PdfPasswordProvider? passwordProvider,
    bool useProgressiveLoading = false,
  }) async {
    var doc = await PdfDocument.openFile(
      filePath,
      passwordProvider: passwordProvider,
      useProgressiveLoading: useProgressiveLoading,
    );
    final done = Completer<void>();
    var disposed = false;
    final assoc = doc.associateFontManager(
      fontManager,
      onLoadComplete: (_) {
        if (!done.isCompleted) done.complete();
      },
    );
    try {
      // 等待字体加载（最长约 2 秒；无缺失字体时没有回调，超时即用原文档）
      for (var i = 0; i < 10 && !done.isCompleted; i++) {
        await Future.any([done.future, Future.delayed(const Duration(milliseconds: 200))]);
      }
      if (done.isCompleted) {
        assoc.dispose();
        disposed = true;
        await doc.dispose();
        doc = await PdfDocument.openFile(
          filePath,
          passwordProvider: passwordProvider,
          useProgressiveLoading: useProgressiveLoading,
        );
      }
      return doc;
    } finally {
      if (!disposed) assoc.dispose();
    }
  }
}

/// 为缺失的中文字体提供内置 NotoSansSC 子集字体
class _NotoCjkResolver extends PdfFontResolver {
  static const _supported = {
    PdfFontCharset.gb2312,
    PdfFontCharset.chineseBig5,
    PdfFontCharset.shiftJis,
    PdfFontCharset.hangul,
  };

  @override
  FutureOr<PdfFontResolution?> resolve(PdfFontQuery query, PdfFontResolveContext context) {
    if (!_supported.contains(query.charset)) return null;
    return PdfFontResolution(
      targetFace: query.face,
      loadData: ({onProgress}) async {
        final data = await rootBundle.load('assets/fonts/NotoSansSC-Subset.ttf');
        return data.buffer.asUint8List();
      },
    );
  }
}

import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:pdfrx/pdfrx.dart';
import 'package:syncfusion_flutter_pdf/pdf.dart' as spdf;

import 'file_service.dart';
import 'invoice_parser.dart';
import 'db_service.dart';
import '../models/models.dart';
import 'pdf_font_fix.dart';

/// 盖印模式
enum StampMode {
  /// 单笔：发票页底部居中一行（默认）
  invoiceBottom,

  /// 多笔 + 打车/快递 + 有明细：发票页不盖，明细页底部堆叠多行
  detailOnly,

  /// 多笔且无明细附件（酒店等）：发票缩至 A4 左上角，单号排右侧列，排满转下侧行
  invoiceCorner,
}

/// 合并项：一个费用对应的全部文件（发票+明细附件）+ 支付单号 + 盖印模式
class PdfMergeItem {
  PdfMergeItem(
    this.path, {
    this.paymentNo,
    this.paymentNos = const [],
    this.paymentAmounts = const [],
    this.notes,
    this.extraPaths = const [],
    this.stampMode = StampMode.invoiceBottom,
  });

  /// 主文件（发票 PDF/照片）
  final String path;

  /// 同费用的附加文件（行程单/运单明细等）
  final List<String> extraPaths;

  final String? paymentNo;

  /// 多笔支付单号（住宿续住等多笔交易）
  final List<String> paymentNos;

  /// 与 [paymentNos] 按位置对应的支付金额（可为空）。
  final List<double?> paymentAmounts;

  /// 费用备注，单独一行盖印在支付单号列下方。
  final String? notes;

  /// 盖印模式（导出时按费用类别/明细附件组合设置）
  final StampMode stampMode;

  /// 组内全部文件
  List<String> get allPaths => [path, ...extraPaths];

  List<String> get allNos {
    if (paymentNos.isNotEmpty) return paymentNos;
    return paymentNo == null ? const [] : [paymentNo!];
  }
}

/// PDF 能力：文本提取（pdfrx）、合并与盖印（syncfusion）
class PdfService {
  PdfService._();
  static final PdfService instance = PdfService._();

  static const _pageWidth = 595.0;
  static const _pageHeight = 842.0;
  static const _margin = 24.0;

  final Map<String, Uint8List> _stampCache = {};

  /// Return the payment numbers stored on an expense, including the legacy
  /// single-number column when the multi-number column is empty.
  static List<String> paymentNosForExpense(Expense expense) {
    if (expense.paymentNos.isNotEmpty) return expense.paymentNos;
    final legacy = expense.paymentNo;
    return legacy == null || legacy.isEmpty ? const [] : [legacy];
  }

  /// Select the stamp placement used for a fee export/archive operation.
  /// Detail-only mode is downgraded to invoiceCorner by [_addItemAsA4] when
  /// the supplied group does not actually contain a detail page.
  static StampMode stampModeForExpense(
    ExpenseCategory category,
    List<String> paymentNos,
  ) {
    if (paymentNos.length <= 1) return StampMode.invoiceBottom;
    final rideOrCourier =
        category == ExpenseCategory.taxi || category == ExpenseCategory.courier;
    return rideOrCourier ? StampMode.detailOnly : StampMode.invoiceCorner;
  }

  /// 提取 PDF 全部页文本（用于电子发票解析）
  Future<String> extractText(String pdfPath) async {
    final doc = await PdfDocument.openFile(pdfPath);
    try {
      final buffer = StringBuffer();
      for (final page in doc.pages) {
        final raw = await page.loadText();
        if (raw != null) {
          buffer.writeln(raw.fullText);
        }
      }
      return buffer.toString();
    } finally {
      await doc.dispose();
    }
  }

  /// 渲染 PDF 页面为 PNG（用于 OCR 交叉验证 / 扫描件识别）。
  /// [grayscale] 默认 true：转灰度提升 OCR 对比度、去除彩色干扰。
  Future<Uint8List?> renderPagePng(
    String pdfPath, {
    int pageIndex = 0,
    double scale = 3.0,
    bool grayscale = true,
  }) async {
    final doc = await PdfFontFix.openWithFonts(pdfPath);
    try {
      if (doc.pages.length <= pageIndex) return null;
      final page = doc.pages[pageIndex];
      final image = await page.render(
        fullWidth: page.width * scale,
        fullHeight: page.height * scale,
      );
      if (image == null) return null;

      try {
        final pixels = grayscale
            ? await compute(_grayscalePixels, image.pixels)
            : image.pixels;

        final buffer = await ui.ImmutableBuffer.fromUint8List(pixels);
        final descriptor = ui.ImageDescriptor.raw(
          buffer,
          width: image.width,
          height: image.height,
          pixelFormat: ui.PixelFormat.bgra8888,
        );
        try {
          final codec = await descriptor.instantiateCodec();
          try {
            final frame = await codec.getNextFrame();
            try {
              final data = await frame.image.toByteData(
                format: ui.ImageByteFormat.png,
              );
              return data?.buffer.asUint8List();
            } finally {
              frame.image.dispose();
            }
          } finally {
            codec.dispose();
          }
        } finally {
          descriptor.dispose();
          buffer.dispose();
        }
      } finally {
        image.dispose();
      }
    } finally {
      await doc.dispose();
    }
  }

  /// 合并 PDF + 照片为一个 PDF（可直接打印的 A4 汇总）：
  /// - 每页内容等比适配放入 A4 页（横向内容放横向 A4、竖向放竖向 A4），
  ///   四周留边距、超过 A4 才微缩，保证打印时四边完整
  /// - 按盖印模式在发票页或明细页盖印支付单号与支付金额（纯文字无底色，
  ///   多笔自下而上堆叠），备注仅一条、单独一行盖在支付单号列下方；
  ///
  /// 实现说明：所有页面经 pdfrx(带中文字体回退) 渲染为高清图片再排入
  /// A4 页，彻底避免 syncfusion createTemplate 丢字体、未嵌入字体缺字、
  /// 以及不同查看器渲染差异，导出效果完全一致。
  Future<void> mergeToPdf(List<PdfMergeItem> items, String outPath) async {
    if (items.isEmpty) throw ArgumentError('没有可合并的文件');

    _stampCache.clear();

    final result = spdf.PdfDocument();
    try {
      for (final item in items) {
        await _addItemAsA4(result, item);
      }
      final saved = await result.save();
      await File(outPath).writeAsBytes(Uint8List.fromList(saved));
    } finally {
      result.dispose();
    }
  }

  /// 一个费用组：先扫描组内全部页类型确定有效盖印模式，再逐页渲染排入 A4
  Future<void> _addItemAsA4(spdf.PdfDocument result, PdfMergeItem item) async {
    final nos = item.allNos;

    // 扫描组内全部页类型（图片=发票页）
    final pageKinds = <bool>[];
    var hasDetailPage = false;
    for (final path in item.allPaths) {
      if (FileService.isImagePath(path)) {
        pageKinds.add(true);
        continue;
      }
      final doc = await PdfFontFix.openWithFonts(path);
      try {
        for (final page in doc.pages) {
          final raw = await page.loadText();
          final text = raw?.fullText ?? '';
          final isInvoice = _isInvoicePage(text);
          pageKinds.add(isInvoice);
          if (!isInvoice && InvoiceParser.looksLikeDetailSheet(text)) {
            hasDetailPage = true;
          }
          await Future<void>.delayed(Duration.zero);
        }
      } finally {
        await doc.dispose();
      }
    }

    var effectiveMode = item.stampMode;
    if (effectiveMode == StampMode.detailOnly && !hasDetailPage) {
      effectiveMode = StampMode.invoiceCorner;
    }

    // 逐文件逐页渲染排入
    var kindIndex = 0;
    for (final path in item.allPaths) {
      if (FileService.isImagePath(path)) {
        final isInvoice = pageKinds[kindIndex++];
        final shouldStamp = switch (effectiveMode) {
          StampMode.invoiceBottom => isInvoice ? nos : const [],
          StampMode.detailOnly => isInvoice ? const [] : nos,
          StampMode.invoiceCorner => isInvoice ? nos : const [],
        }.isNotEmpty;
        final bytes = await File(path).readAsBytes();
        final bitmap = spdf.PdfBitmap(bytes);
        final stamps = shouldStamp
            ? await _stampsFor(nos, item.paymentAmounts)
            : const <_StampInfo>[];
        final note = shouldStamp ? await _noteStamp(item.notes) : null;
        await _addRasterA4Page(
          result,
          bitmap,
          bitmap.width.toDouble(),
          bitmap.height.toDouble(),
          stamps,
          note,
          cornerLayout: effectiveMode == StampMode.invoiceCorner && isInvoice,
        );
        continue;
      }
      final doc = await PdfFontFix.openWithFonts(path);
      try {
        for (final page in doc.pages) {
          final isInvoice = pageKinds[kindIndex++];
          final shouldStamp = switch (effectiveMode) {
            StampMode.invoiceBottom => isInvoice ? nos : const [],
            StampMode.detailOnly => isInvoice ? const [] : nos,
            StampMode.invoiceCorner => isInvoice ? nos : const [],
          }.isNotEmpty;
          final png = await _renderPageImage(page);
          final stamps = shouldStamp
              ? await _stampsFor(nos, item.paymentAmounts)
              : const <_StampInfo>[];
          final note = shouldStamp ? await _noteStamp(item.notes) : null;
          await _addRasterA4Page(
            result,
            spdf.PdfBitmap(png),
            page.width,
            page.height,
            stamps,
            note,
            cornerLayout: effectiveMode == StampMode.invoiceCorner && isInvoice,
          );
          // 每页处理完成后让出事件循环，保持导出动画/UI 响应
          await Future<void>.delayed(Duration.zero);
        }
      } finally {
        await doc.dispose();
      }
    }
  }

  Future<List<_StampInfo>> _stampsFor(
    List<String> nos,
    List<double?> amounts,
  ) async {
    if (nos.isEmpty) return const [];
    return [
      for (var i = 0; i < nos.length; i++)
        _StampInfo.fromPng(
          await _stampPng(
            _stampText(nos[i], i < amounts.length ? amounts[i] : null),
          ),
        ),
    ];
  }

  /// 备注盖印（仅一条，单独一行盖在支付单号列下方）。
  Future<_StampInfo?> _noteStamp(String? notes) async {
    final note = notes?.trim();
    if (note == null || note.isEmpty) return null;
    return _StampInfo.fromPng(await _stampPng('备注：$note'));
  }

  /// 盖印文本：支付单号 + 对应支付金额（备注单独一行，不在此处拼入）。
  static String _stampText(String no, double? amount) {
    final parts = <String>['支付单号：$no'];
    if (amount != null) {
      parts.add('支付金额：¥${amount.toStringAsFixed(2)}');
    }
    return parts.join(' ');
  }

  /// 页面是否应盖印（发票页盖印，明细附件等不盖印）
  bool _isInvoicePage(String text) {
    final t = text.replaceAll(' ', '').replaceAll('\u00a0', '');
    if (InvoiceParser.looksLikeDetailSheet(t)) return false;
    return RegExp(r'发票号码|价税合计|开票日期|电子客票|电子发票|发票').hasMatch(t);
  }

  /// 渲染 PDF 页为 PNG（供 A4 排版）。
  /// 2.5x ≈ 180dpi，打印/查看足够清晰；全量页面位图会驻留内存直到保存，
  /// 降低分辨率可显著缓解多页导出（几十张发票）时的内存峰值。
  Future<Uint8List> _renderPageImage(PdfPage page, {double scale = 2.5}) async {
    final image = await page.render(
      fullWidth: page.width * scale,
      fullHeight: page.height * scale,
    );
    if (image == null) throw StateError('页面渲染失败');
    final buffer = await ui.ImmutableBuffer.fromUint8List(image.pixels);
    final descriptor = ui.ImageDescriptor.raw(
      buffer,
      width: image.width,
      height: image.height,
      pixelFormat: ui.PixelFormat.bgra8888,
    );
    try {
      final codec = await descriptor.instantiateCodec();
      try {
        final frame = await codec.getNextFrame();
        try {
          final data = await frame.image.toByteData(
            format: ui.ImageByteFormat.png,
          );
          return data!.buffer.asUint8List();
        } finally {
          frame.image.dispose();
        }
      } finally {
        codec.dispose();
      }
    } finally {
      descriptor.dispose();
      buffer.dispose();
      image.dispose();
    }
  }

  /// 把一张图（PDF 页/照片）等比放入 A4 页并盖印支付单号。
  ///
  /// [cornerLayout] 为 true 时（多笔无明细）：内容缩至打印区左上角，
  /// 单号从上到下排右侧列，排满后从左到右排下侧行，保证内容不过小。
  Future<void> _addRasterA4Page(
    spdf.PdfDocument result,
    spdf.PdfBitmap bitmap,
    double srcW,
    double srcH,
    List<_StampInfo> stamps,
    _StampInfo? note, {
    bool cornerLayout = false,
  }) async {
    final landscape = srcW > srcH;
    final pageW = landscape ? _pageHeight : _pageWidth;
    final pageH = landscape ? _pageWidth : _pageHeight;
    result.pageSettings.orientation = landscape
        ? spdf.PdfPageOrientation.landscape
        : spdf.PdfPageOrientation.portrait;
    result.pageSettings.size = Size(pageW, pageH);
    result.pageSettings.margins.all = _margin;
    final page = result.pages.add();

    if (cornerLayout && (stamps.isNotEmpty || note != null)) {
      await _addCornerLayoutPage(
        page,
        bitmap,
        srcW,
        srcH,
        [...stamps, ?note],
        pageW,
        pageH,
      );
      return;
    }

    final allStamps = [...stamps, ?note];
    final stampZone = allStamps.isEmpty
        ? 0.0
        : allStamps.fold(0.0, (h, s) => h + s.height + 4) + 2;

    // 内容区：四周留边距，底部预留盖印区
    final cw = pageW - _margin * 2;
    final ch = pageH - _margin * 2 - stampZone;
    // 超出内容区才缩小（较小票据保持原尺寸、居中）
    final s = _fitScale(srcW, srcH, cw, ch);
    final scale = s > 1 ? 1.0 : s;
    final w = srcW * scale;
    final h = srcH * scale;
    final xTop = _margin + (cw - w) / 2;
    final yTop = _margin + (ch - h) / 2;
    // 注意：syncfusion 图形原点为页边距内左上角，坐标需减去边距
    page.graphics.drawImage(
      bitmap,
      Rect.fromLTWH(xTop - _margin, yTop - _margin, w, h),
    );

    // 盖印：底部边距区内自下而上堆叠（距内容底 4pt 起），
    // 备注单独一行盖在支付单号列下方，单号仍按多笔自下而上堆叠
    var offset = 4.0;
    void drawStamp(_StampInfo stamp) {
      final xT = (pageW - stamp.width) / 2;
      final yT = pageH - _margin - offset - stamp.height;
      page.graphics.drawImage(
        stamp.bitmap,
        Rect.fromLTWH(xT - _margin, yT - _margin, stamp.width, stamp.height),
      );
      offset += stamp.height + 3;
    }

    if (note != null) drawStamp(note);
    for (final stamp in stamps) {
      drawStamp(stamp);
    }
  }

  /// 多笔无明细排版：发票在顶部尽量铺满内容区，支付记录统一排在发票下方，
  /// 超出内容宽自动换行。
  ///
  /// 旧实现把单号排在发票右侧的竖列（列宽 = 最长单号），多笔时会吃掉近一半
  /// 页宽，发票被缩到 40%~50%，打印后难以辨认。改为「下方横带 + 自动换行」后，
  /// 发票通常只让出 1~3 行单号的高度，A4 发票可保持在 85% 以上。
  Future<void> _addCornerLayoutPage(
    spdf.PdfPage page,
    spdf.PdfBitmap bitmap,
    double srcW,
    double srcH,
    List<_StampInfo> stamps,
    double pageW,
    double pageH,
  ) async {
    final contentW = pageW - _margin * 2;
    final contentH = pageH - _margin * 2;

    // 支付记录按内容宽折行
    final rows = cornerStampRows([for (final s in stamps) s.width], contentW);
    final rowH = stamps.isEmpty
        ? 0.0
        : stamps.map((s) => s.height).reduce((a, b) => a > b ? a : b) + 4;
    final bandH = rows.isEmpty ? 0.0 : rows.length * rowH + 4;

    // 发票：宽度铺满内容区，只让出底部横带的高度
    final scale = cornerImageScale(srcW, srcH, contentW, contentH, bandH);
    final w = srcW * scale;
    final h = srcH * scale;
    page.graphics.drawImage(
      bitmap,
      Rect.fromLTWH((contentW - w) / 2, 0, w, h),
    );

    // 支付记录：每行自左而右，行满换行
    var y = contentH - bandH + 4;
    for (final row in rows) {
      var x = 0.0;
      for (final i in row) {
        final st = stamps[i];
        // 备注可能很长：单条超过内容宽时等比缩到内容宽，避免溢出页面
        final drawW = st.width > contentW ? contentW : st.width;
        final k = drawW / st.width;
        page.graphics.drawImage(
          st.bitmap,
          Rect.fromLTWH(x, y, drawW, st.height * k),
        );
        x += drawW + 8;
      }
      y += rowH;
    }
  }

  /// 把支付记录按宽度上限折成多行，返回每行的下标。
  /// 绘制与几何回归测试共用同一套折行规则。
  static List<List<int>> cornerStampRows(List<double> widths, double maxWidth) {
    final rows = <List<int>>[];
    var row = <int>[];
    var used = 0.0;
    for (var i = 0; i < widths.length; i++) {
      final w = widths[i] > maxWidth ? maxWidth : widths[i];
      if (row.isNotEmpty && used + 8 + w > maxWidth) {
        rows.add(row);
        row = <int>[];
        used = 0;
      }
      used += (row.isEmpty ? 0 : 8) + w;
      row.add(i);
    }
    if (row.isNotEmpty) rows.add(row);
    return rows;
  }

  /// 发票缩放比例：按内容宽排版，只扣除底部支付记录横带的高度。
  static double cornerImageScale(
    double srcW,
    double srcH,
    double contentW,
    double contentH,
    double bandH,
  ) {
    final s = _fitScale(
      srcW,
      srcH,
      contentW,
      (contentH - bandH).clamp(1.0, contentH),
    );
    return s > 1 ? 1.0 : s;
  }

  static double _fitScale(double w, double h, double cw, double ch) {
    final s = cw / w < ch / h ? cw / w : ch / h;
    return s.isFinite && s > 0 ? s : 1;
  }

  Future<Uint8List> _stampPng(String text) async {
    return _stampCache[text] ??= await renderStampPng(text);
  }

  /// 用系统字体渲染盖印文字为 PNG（白底纯文字，页面中视觉无底色）
  static Future<Uint8List> renderStampPng(String text) async {
    const pixelRatio = 3.0;
    final painter = TextPainter(
      text: TextSpan(
        text: text,
        style: const TextStyle(
          fontSize: 11,
          color: Color(0xFF303030),
          fontWeight: FontWeight.w500,
        ),
      ),
      textDirection: TextDirection.ltr,
    )..layout();

    final w = (painter.width + 6) * pixelRatio;
    final h = (painter.height + 4) * pixelRatio;
    final recorder = ui.PictureRecorder();
    final canvas = Canvas(recorder);
    canvas.scale(pixelRatio, pixelRatio);
    // 白底（syncfusion 对透明 PNG 会渲染成黑底，白底与页面融为一体）
    canvas.drawRect(
      Rect.fromLTWH(0, 0, w / pixelRatio, h / pixelRatio),
      Paint()..color = const Color(0xFFFFFFFF),
    );
    painter.paint(canvas, const Offset(3, 2));
    final image = await recorder.endRecording().toImage(w.ceil(), h.ceil());
    try {
      final data = await image.toByteData(format: ui.ImageByteFormat.png);
      return data!.buffer.asUint8List();
    } finally {
      image.dispose();
    }
  }

  /// 合并发票+明细附件为单个长期附件。
  /// 成功后：DB 中该费用的 filePaths 替换为 [mergedPath]，并保留源路径
  /// 供后续编辑恢复；失败时删除未完成的 mergedPath，保留原文件与 DB 记录。
  static Future<bool> mergeInvoiceAndDetailInBackground({
    required int expenseId,
    required String invoicePath,
    required String detailPath,
    required String mergedPath,
  }) async {
    try {
      // Capture the fee metadata before rendering. The generated merged file
      // must carry the same stamp policy as a normal project export.
      final expense = await DbService.instance.getExpense(expenseId);
      if (expense == null ||
          !expense.filePaths.contains(invoicePath) ||
          !expense.filePaths.contains(detailPath)) {
        await FileService.instance.delete(mergedPath);
        return false;
      }
      final nos = paymentNosForExpense(expense);
      await instance.mergeToPdf([
        PdfMergeItem(
          invoicePath,
          extraPaths: [detailPath],
          paymentNos: nos,
          paymentAmounts: expense.paymentAmounts,
          notes: expense.notes,
          stampMode: stampModeForExpense(expense.category, nos),
        ),
      ], mergedPath);
      // 合并期间费用可能已被删除/编辑：仅当原记录仍指向这两个文件时才替换
      final current = await DbService.instance.getExpense(expenseId);
      if (current == null ||
          !current.filePaths.contains(invoicePath) ||
          !current.filePaths.contains(detailPath) ||
          current.category != expense.category ||
          !listEquals(paymentNosForExpense(current), nos) ||
          !listEquals(current.paymentAmounts, expense.paymentAmounts) ||
          current.notes != expense.notes) {
        await FileService.instance.delete(mergedPath);
        return false;
      }
      final updated = Expense(
        id: current.id,
        projectId: current.projectId,
        category: current.category,
        title: current.title,
        amount: current.amount,
        date: current.date,
        vendor: current.vendor,
        type: current.type,
        filePaths: [
          mergedPath,
          ...current.filePaths.where(
            (p) => p != invoicePath && p != detailPath,
          ),
        ],
        sourceFilePaths: [invoicePath, detailPath],
        paymentNo: current.paymentNo,
        paymentNos: current.paymentNos,
        paymentAmounts: current.paymentAmounts,
        dateFrom: current.dateFrom,
        dateTo: current.dateTo,
        fromStation: current.fromStation,
        toStation: current.toStation,
        notes: current.notes,
      );
      await DbService.instance.updateExpense(updated);
      return true;
    } catch (_) {
      await FileService.instance.delete(mergedPath);
      return false;
    }
  }

  /// 文件分组：明细附件跟随其对应的发票（用于分享/邮箱多附件导入）
  /// 规则：
  /// - 发票/图片各成一组
  /// - 明细附件归入其前面最近一个「还没有明细附件」的组
  /// - 明细附件出现在发票之前时，与紧随其后的发票组合并（发票在前）
  static Future<List<List<String>>> groupInvoiceFiles(
    List<String> paths,
  ) async {
    final isDetail = <String, bool>{};
    for (final path in paths) {
      if (FileService.isImagePath(path)) {
        isDetail[path] = false;
        continue;
      }
      try {
        final text = await instance.extractText(path);
        isDetail[path] = InvoiceParser.looksLikeDetailSheet(text);
      } catch (_) {
        isDetail[path] = false;
      }
    }

    final groups = <List<String>>[];
    for (final path in paths) {
      if (isDetail[path]!) {
        // 归入前面最近一个「只有发票、尚无明细附件」的组
        List<String>? target;
        for (var k = groups.length - 1; k >= 0; k--) {
          final g = groups[k];
          if (g.length == 1 && !isDetail[g.first]!) {
            target = g;
            break;
          }
        }
        if (target != null) {
          target.add(path);
        } else {
          groups.add([path]);
        }
      } else {
        groups.add([path]);
      }
    }

    // 明细附件在发票之前的组：与紧随其后第一个不含明细附件的发票组合并
    for (var i = 0; i < groups.length; i++) {
      final g = groups[i];
      if (g.length != 1 || !isDetail[g.first]!) continue;
      for (var j = i + 1; j < groups.length; j++) {
        if (groups[j].any((f) => !isDetail[f]!)) {
          groups[j] = [...groups[j], ...g];
          groups.removeAt(i);
          i--;
          break;
        }
      }
    }
    return groups;
  }
}

class _StampInfo {
  const _StampInfo(this.bitmap, this.width, this.height);

  factory _StampInfo.fromPng(Uint8List pngBytes) {
    final bitmap = spdf.PdfBitmap(pngBytes);
    // 像素 → PDF 点（渲染时 3x 缩放）
    final width = bitmap.width / 3.0;
    final height = bitmap.height / 3.0;
    return _StampInfo(bitmap, width, height);
  }

  final spdf.PdfBitmap bitmap;
  final double width;
  final double height;
}

extension PdfServiceDebug on PdfService {
  bool debugStampable(String text) => _isInvoicePage(text);

  /// 多笔无明细页的排版几何（测试用）：(发票宽, 发票高, 支付记录行数)。
  /// 与 [_addCornerLayoutPage] 使用同一套折行/缩放规则。
  (double, double, int) debugCornerLayout({
    required double srcW,
    required double srcH,
    required double pageW,
    required double pageH,
    required List<double> stampWidths,
    required List<double> stampHeights,
  }) {
    final contentW = pageW - PdfService._margin * 2;
    final contentH = pageH - PdfService._margin * 2;
    final rows = PdfService.cornerStampRows(stampWidths, contentW);
    final rowH = stampHeights.reduce((a, b) => a > b ? a : b) + 4;
    final bandH = rows.length * rowH + 4;
    final scale = PdfService.cornerImageScale(
      srcW,
      srcH,
      contentW,
      contentH,
      bandH,
    );
    return (srcW * scale, srcH * scale, rows.length);
  }
}

/// 在后台 isolate 执行的灰度转换（原 buffer 就地改写并返回）
Uint8List _grayscalePixels(Uint8List px) {
  for (var i = 0; i + 3 < px.length; i += 4) {
    final b = px[i], g = px[i + 1], r = px[i + 2];
    final y = (0.299 * r + 0.587 * g + 0.114 * b).round().clamp(0, 255);
    px[i] = y;
    px[i + 1] = y;
    px[i + 2] = y;
    px[i + 3] = 255;
  }
  return px;
}

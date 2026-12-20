import 'dart:io';

import 'package:google_mlkit_text_recognition/google_mlkit_text_recognition.dart';
import 'package:path_provider/path_provider.dart';

import 'invoice_parser.dart';
import 'pdf_service.dart';

/// 拍照/图片 OCR 识别
class OcrService {
  OcrService._();
  static final OcrService instance = OcrService._();

  Future<RecognizedText> _recognizeResult(String imagePath) async {
    final recognizer = TextRecognizer(script: TextRecognitionScript.chinese);
    try {
      final inputImage = InputImage.fromFilePath(imagePath);
      final result = await recognizer.processImage(inputImage);
      return result;
    } finally {
      await recognizer.close();
    }
  }

  Future<String> _recognize(String imagePath) async =>
      (await _recognizeResult(imagePath)).text;

  /// 识别纸质发票照片
  Future<ParsedInvoice> recognizeInvoice(String imagePath) async {
    final text = await _recognize(imagePath);
    return InvoiceParser.parsePaperReceipt(text);
  }

  /// 识别支付凭证，提取交易单号/转账单号等
  Future<PaymentVoucherInfo> recognizePaymentVoucher(String imagePath) async {
    final recognized = await _recognizeResult(imagePath);
    final parsed = InvoiceParser.parsePaymentVoucher(recognized.text);
    final positioned = _paymentNumberFromLayout(recognized);
    if (positioned == null) return parsed;
    return PaymentVoucherInfo(
      no: positioned.$2,
      noLabel: positioned.$1,
      amount: parsed.amount,
      date: parsed.date,
    );
  }

  /// 账单截图常按分栏顺序返回 OCR 文本，标签和值在全文中并不相邻。
  /// 使用文本行坐标匹配标签同行右侧最近的编号，避免误取商品编号。
  static (String, String)? _paymentNumberFromLayout(RecognizedText recognized) {
    final lines = [for (final block in recognized.blocks) ...block.lines];
    final labels = <(String, RegExp)>[
      ('交易单号', RegExp(r'^交易\s*单号$')),
      ('转账单号', RegExp(r'^转账\s*单号$')),
      ('商户单号', RegExp(r'^商[户戶]\s*单号$')),
      ('流水号', RegExp(r'^流水\s*号$')),
      ('订单号', RegExp(r'^订单\s*号$')),
      ('单号', RegExp(r'^单号$')),
    ];
    final numberPattern = RegExp(r'[A-Za-z0-9\-]{8,64}');

    for (final (label, labelPattern) in labels) {
      for (final labelLine in lines) {
        final labelText = labelLine.text.replaceAll(RegExp(r'\s+'), '');
        if (!labelPattern.hasMatch(labelText)) continue;
        final labelBox = labelLine.boundingBox;
        TextLine? bestLine;
        String? bestNumber;
        double? bestScore;
        for (final candidate in lines) {
          if (identical(candidate, labelLine)) continue;
          final matches = numberPattern.allMatches(
            candidate.text.replaceAll(RegExp(r'\s+'), ''),
          );
          if (matches.isEmpty) continue;
          final candidateBox = candidate.boundingBox;
          final labelCenterY = labelBox.top + labelBox.height / 2;
          final candidateCenterY = candidateBox.top + candidateBox.height / 2;
          final verticalDistance = (candidateCenterY - labelCenterY).abs();
          final tolerance =
              (labelBox.height > candidateBox.height
                  ? labelBox.height
                  : candidateBox.height) *
              1.5;
          if (verticalDistance > tolerance) continue;
          if (candidateBox.left < labelBox.right - 12) continue;
          final horizontalDistance = candidateBox.left - labelBox.right;
          final score = verticalDistance * 4 + horizontalDistance.abs();
          if (bestScore == null || score < bestScore) {
            bestLine = candidate;
            bestNumber = matches.first.group(0);
            bestScore = score;
          }
        }
        if (bestLine != null && bestNumber != null) {
          return (label, bestNumber);
        }
      }
    }
    return null;
  }

  /// 把 PDF 页面渲染为图片后 OCR（交叉验证 / 扫描件兜底）
  Future<ParsedInvoice> recognizePdfInvoice(String pdfPath) async {
    final png = await PdfService.instance.renderPagePng(pdfPath);
    if (png == null) throw StateError('PDF 页面渲染失败');
    final tmpDir = await getTemporaryDirectory();
    final tmp = File(
      '${tmpDir.path}/ocr_${DateTime.now().millisecondsSinceEpoch}.png',
    );
    try {
      await tmp.writeAsBytes(png);
      final text = await _recognize(tmp.path);
      return InvoiceParser.parseEInvoice(text);
    } finally {
      try {
        await tmp.delete();
      } catch (_) {}
    }
  }
}

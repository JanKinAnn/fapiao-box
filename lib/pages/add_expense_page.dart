import 'dart:async';

import 'package:file_picker/file_picker.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:image_picker/image_picker.dart';

import '../models/models.dart';
import '../services/db_service.dart';
import '../services/file_service.dart';
import '../services/invoice_parser.dart';
import '../services/ocr_service.dart';
import '../services/pdf_service.dart';
import '../widgets/widgets.dart';

/// 保存费用后的返回结果；写库、文件清理和 PDF 合并由项目页跟踪。
class ExpenseSaveResult {
  const ExpenseSaveResult({required this.expense, required this.completion});

  final Expense expense;
  final Future<ExpenseSaveOutcome> completion;
}

/// 后台保存的最终结果。
class ExpenseSaveOutcome {
  const ExpenseSaveOutcome({
    required this.expenseId,
    this.mergeSucceeded,
    this.error,
  });

  final int? expenseId;
  final bool? mergeSucceeded;
  final Object? error;

  bool get saved => expenseId != null;
}

enum _VoucherDiffAction { photo, note, ignore }

/// showDatePicker 要求 initialDate 落在 [firstDate, lastDate] 内。
/// 发票日期可能来自补开的旧票（如 2019 年），固定从 2020 年起会触发断言；
/// 这里按当前值动态放宽区间，保证任何已识别/已保存的日期都能正常打开选择器。
(DateTime, DateTime) _datePickerBounds(DateTime initial) {
  final first = initial.isBefore(DateTime(2020)) ? initial : DateTime(2020);
  final last = initial.isAfter(DateTime(2100, 12, 31))
      ? initial
      : DateTime(2100, 12, 31);
  return (first, last);
}

/// 添加或编辑一笔费用：导入 PDF / 拍照纸质票 / 手动记录
class AddExpensePage extends StatefulWidget {
  const AddExpensePage({
    super.key,
    required this.tripId,
    this.expense,
    this.initialFile,
    this.initialDetail,
  });

  final int tripId;

  /// 非空时进入编辑模式
  final Expense? expense;

  /// 外部传入的待导入文件（分享接收场景）
  final String? initialFile;

  /// 外部传入的明细附件文件（与 initialFile 配对，滴滴等场景）
  final String? initialDetail;

  @override
  State<AddExpensePage> createState() => _AddExpensePageState();
}

class _AddExpensePageState extends State<AddExpensePage> {
  final _formKey = GlobalKey<FormState>();
  final _titleCtrl = TextEditingController();
  final _amountCtrl = TextEditingController();
  final _vendorCtrl = TextEditingController();
  final _fromCtrl = TextEditingController();
  final _toCtrl = TextEditingController();
  final _notesCtrl = TextEditingController();
  DateTime _date = DateTime.now();
  DateTime? _dateFrom;
  DateTime? _dateTo;
  ExpenseCategory _category = ExpenseCategory.other;
  String? _filePath;
  String? _detailPath;

  /// 附加票据照片（如滴滴代扣的通行费纸质票）
  final List<String> _extraPaths = [];

  /// 多笔支付凭证（住宿续住等多笔交易）
  final List<_Voucher> _vouchers = [];
  final Set<String> _ownedPaths = {};
  bool _isDidi = false;
  bool _busy = false;
  bool _saving = false;
  bool _saved = false;

  @override
  void initState() {
    super.initState();
    final e = widget.expense;
    if (e != null) {
      _titleCtrl.text = e.title;
      _amountCtrl.text = e.amount.toStringAsFixed(2);
      _vendorCtrl.text = e.vendor ?? '';
      _fromCtrl.text = e.fromStation ?? '';
      _toCtrl.text = e.toStation ?? '';
      _date = e.date;
      _dateFrom = e.dateFrom;
      _dateTo = e.dateTo;
      _category = e.category;
      _notesCtrl.text = e.notes ?? '';
      _isDidi = e.title.contains('滴滴') || (e.vendor?.contains('滴滴') ?? false);
      if (e.sourceFilePaths.isNotEmpty) {
        // 新版合并记录固定按 [发票, 明细] 保存源文件，无需再次依赖
        // PDF 文本识别猜测类型；识别失败也必须能正确恢复并重新合并。
        _filePath = e.sourceFilePaths.first;
        if (e.sourceFilePaths.length > 1) {
          _detailPath = e.sourceFilePaths[1];
          if (e.category == ExpenseCategory.taxi) _isDidi = true;
        }
        final sourcePaths = e.sourceFilePaths.toSet();
        _extraPaths.addAll([
          ...e.sourceFilePaths.skip(2),
          ...e.filePaths.where(
            (path) =>
                !FileService.isMergedInvoicePath(path) &&
                !sourcePaths.contains(path),
          ),
        ]);
      } else {
        final editPaths = e.filePaths;
        if (editPaths.isNotEmpty) _filePath = editPaths.first;
        if (editPaths.length > 1) {
          _busy = true;
          unawaited(_restoreAdditionalAttachments(editPaths.skip(1).toList()));
        }
      }
      _vouchers.addAll([
        for (var i = 0; i < e.paymentNos.length; i++)
          _Voucher(
            no: e.paymentNos[i],
            amount: i < e.paymentAmounts.length ? e.paymentAmounts[i] : null,
          ),
      ]);
    }
    if (widget.initialFile != null) {
      _ownedPaths.add(widget.initialFile!);
      if (widget.initialDetail != null) {
        _ownedPaths.add(widget.initialDetail!);
      }
      WidgetsBinding.instance.addPostFrameCallback((_) async {
        if (mounted) setState(() => _busy = true);
        try {
          await _processFile(widget.initialFile!);
          if (widget.initialDetail != null) {
            await _attachDetail(widget.initialDetail!);
          }
        } catch (e) {
          if (mounted) _toast('处理附件失败：$e');
        } finally {
          if (mounted) setState(() => _busy = false);
        }
      });
    }
  }

  Future<void> _restoreAdditionalAttachments(List<String> paths) async {
    String? detail;
    final extras = <String>[];
    for (final path in paths) {
      if (FileService.isMergedInvoicePath(path)) continue;
      var isDetail = false;
      if (!FileService.isImagePath(path) &&
          path.toLowerCase().endsWith('.pdf')) {
        try {
          final text = await PdfService.instance.extractText(path);
          isDetail = InvoiceParser.looksLikeDetailSheet(text);
        } catch (_) {}
      }
      if (isDetail && detail == null) {
        detail = path;
      } else {
        extras.add(path);
      }
    }
    if (!mounted) return;
    setState(() {
      _detailPath = detail;
      if (detail != null && _category == ExpenseCategory.taxi) {
        _isDidi = true;
      }
      _extraPaths
        ..clear()
        ..addAll(extras);
      _busy = false;
    });
  }

  @override
  void dispose() {
    if (!_saved) {
      for (final path in _ownedPaths) {
        unawaited(FileService.instance.delete(path));
      }
    }
    _titleCtrl.dispose();
    _amountCtrl.dispose();
    _vendorCtrl.dispose();
    _fromCtrl.dispose();
    _toCtrl.dispose();
    _notesCtrl.dispose();
    super.dispose();
  }

  Future<void> _importPdf() async {
    if (_busy) return;
    final result = await FilePicker.platform.pickFiles(
      type: FileType.custom,
      allowedExtensions: ['pdf'],
    );
    final src = result?.files.single.path;
    if (src == null) return;
    setState(() => _busy = true);
    try {
      final saved = await FileService.instance.importFile(src);
      _ownedPaths.add(saved);
      await _processFile(saved);
    } catch (e) {
      if (mounted) _toast('解析 PDF 失败: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _takePhoto() async {
    if (_busy) return;
    final picked = await ImagePicker().pickImage(
      source: ImageSource.camera,
      maxWidth: 2200,
      imageQuality: 85,
    );
    if (picked == null) return;
    setState(() => _busy = true);
    try {
      final saved = await FileService.instance.importFile(picked.path);
      _ownedPaths.add(saved);
      await _processFile(saved);
    } catch (e) {
      if (mounted) _toast('识别失败: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  /// 处理发票文件（PDF 解析 / 照片 OCR），预填表单
  Future<void> _processFile(String path) async {
    final oldPath = _filePath;
    final isPdf = !FileService.isImagePath(path);

    if (!isPdf) {
      // 照片纸质发票：仅 OCR
      final parsed = await OcrService.instance.recognizeInvoice(path);
      if (parsed.amount == null && parsed.date == null) {
        if (mounted) _toast('未识别到金额/日期，请手动填写');
      }
      _applyParsed(parsed, path);
    } else {
      // 非发票文档（酒店结账单等）：不识别、不自动填写
      final preText = await PdfService.instance.extractText(path);
      if (InvoiceParser.isNonInvoiceDocument(preText)) {
        if (mounted) _toast('该文件是结账单等非发票文件，未自动填写');
        await FileService.instance.delete(path);
        _ownedPaths.remove(path);
        return;
      }
      // PDF：文本解析；金额/日期未识别全时才渲染 OCR 交叉验证（扫描件兜底），
      // 文本解析完整的发票不再额外消耗一次渲染 + 中文识别。
      final text = preText;
      final textParsed = InvoiceParser.parseEInvoice(text);

      ParsedInvoice? ocrParsed;
      if (textParsed.amount == null || textParsed.date == null) {
        try {
          ocrParsed = await OcrService.instance.recognizePdfInvoice(path);
        } catch (_) {}
      }

      ParsedInvoice chosen;
      if (ocrParsed != null &&
          !InvoiceParser.isConsistent(textParsed, ocrParsed)) {
        // 结果冲突：让用户确认
        final resolved = await _resolveConflict(textParsed, ocrParsed);
        if (resolved == null) {
          // 用户选择「都不采用，手动填写」：不预填任何识别结果
          chosen = const ParsedInvoice();
          if (mounted) _toast('已按你的选择清空识别结果，请手动填写');
        } else {
          chosen = resolved;
        }
      } else {
        chosen = InvoiceParser.merge(
          textParsed,
          ocrParsed ?? const ParsedInvoice(),
        );
      }

      if (chosen.amount == null &&
          chosen.date == null &&
          chosen.vendor == null) {
        if (mounted) _toast('未能从发票中识别到信息，请手动填写');
      }
      _applyParsed(chosen, path);
    }

    // 页面内刚导入又被替换的临时文件可以立即清理。
    // 编辑已有费用时的原附件必须等数据库保存成功后再删除，
    // 否则用户替换后取消会让原记录指向不存在的文件。
    if (oldPath != null && oldPath != path && _ownedPaths.remove(oldPath)) {
      await FileService.instance.delete(oldPath);
    }
  }

  /// 文本解析与 OCR 结果冲突时，让用户选择
  Future<ParsedInvoice?> _resolveConflict(
    ParsedInvoice text,
    ParsedInvoice ocr,
  ) {
    return showModalBottomSheet<ParsedInvoice>(
      context: context,
      isScrollControlled: true,
      builder: (context) => _CompareSheet(text: text, ocr: ocr),
    );
  }

  void _applyParsed(ParsedInvoice parsed, String filePath) {
    setState(() {
      _filePath = filePath;
      if (parsed.title != null) _titleCtrl.text = parsed.title!;
      if (parsed.amount != null) {
        _amountCtrl.text = parsed.amount!.toStringAsFixed(2);
      }
      if (parsed.vendor != null) _vendorCtrl.text = parsed.vendor!;
      if (parsed.date != null) _date = parsed.date!;
      if (parsed.category != null) _category = parsed.category!;
      if (parsed.dateFrom != null) _dateFrom = parsed.dateFrom;
      if (parsed.dateTo != null) _dateTo = parsed.dateTo;
      if (parsed.fromStation != null) _fromCtrl.text = parsed.fromStation!;
      if (parsed.toStation != null) _toCtrl.text = parsed.toStation!;
      if (parsed.isDidi) _isDidi = true;
      if (parsed.notes != null && _notesCtrl.text.isEmpty) {
        _notesCtrl.text = parsed.notes!;
      }
    });
  }

  /// 导入明细附件（滴滴等），保存时与发票自动合并为单文件
  Future<void> _importDetail() async {
    if (_busy) return;
    final result = await FilePicker.platform.pickFiles(
      type: FileType.custom,
      allowedExtensions: ['pdf'],
    );
    final src = result?.files.single.path;
    if (src == null) return;
    setState(() => _busy = true);
    try {
      final saved = await FileService.instance.importFile(src);
      _ownedPaths.add(saved);
      await _attachDetail(saved);
    } catch (e) {
      if (mounted) _toast('导入明细附件失败: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _attachDetail(String path) async {
    final oldPath = _detailPath;
    final text = await PdfService.instance.extractText(path);
    final parsed = InvoiceParser.parseEInvoice(text);
    if (!InvoiceParser.looksLikeDetailSheet(text)) {
      if (mounted) _toast('该 PDF 看起来不是明细附件，请确认');
    }
    setState(() {
      _detailPath = path;
      if (parsed.dateFrom != null) _dateFrom = parsed.dateFrom;
      if (parsed.dateTo != null) _dateTo = parsed.dateTo;
      if (parsed.notes != null && _notesCtrl.text.isEmpty) {
        _notesCtrl.text = parsed.notes!;
      }
    });
    if (oldPath != null && oldPath != path && _ownedPaths.remove(oldPath)) {
      await FileService.instance.delete(oldPath);
    }
    if (mounted) _toast('明细附件已添加，保存时自动与发票合并');
  }

  /// 导入支付凭证（图库/拍照）：识别单号/金额/日期后加入凭证列表，
  /// 金额与发票金额不一致时提示差额（如滴滴代扣的通行费）
  Future<void> _importPaymentVoucher(ImageSource source) async {
    if (_busy) return;
    final picked = await ImagePicker().pickImage(
      source: source,
      maxWidth: 2200,
      imageQuality: 85,
    );
    if (picked == null) return;
    setState(() => _busy = true);
    try {
      final info = await OcrService.instance.recognizePaymentVoucher(
        picked.path,
      );
      if (!mounted) return;
      if (info.no == null && info.amount == null) {
        _toast('未识别到单号或金额，请手动添加');
        return;
      }
      setState(
        () => _vouchers.add(
          _Voucher(
            no: info.no,
            noLabel: info.noLabel,
            amount: info.amount,
            date: info.date,
          ),
        ),
      );
      if (info.no != null) {
        _toast('已识别${info.noLabel ?? '单号'}：${info.no}');
      }
    } catch (e) {
      if (mounted) _toast('识别支付凭证失败: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  /// 手动添加一笔支付凭证
  Future<void> _addVoucherManually() async {
    final v = await showDialog<_Voucher>(
      context: context,
      builder: (context) => const _ManualVoucherDialog(),
    );
    if (v == null) return;
    setState(() => _vouchers.add(v));
  }

  /// 保存前：凭证合计与发票金额比对，不一致时提示差额
  /// 返回用户选择的处理方式；null 表示直接关闭。
  Future<_VoucherDiffAction?> _promptVoucherDiff(
    double invoiceAmount,
    double voucherSum,
  ) async {
    final diff = invoiceAmount - voucherSum;
    if (diff.abs() < 0.01) return _VoucherDiffAction.ignore;
    if (!mounted) return null;

    final action = await showModalBottomSheet<_VoucherDiffAction>(
      context: context,
      builder: (context) => _VoucherDiffSheet(
        invoiceAmount: invoiceAmount,
        voucherSum: voucherSum,
      ),
    );
    return action;
  }

  /// 拍照/相册添加差额票据（如通行费纸质票），OCR 识别金额并附到附件列表
  Future<void> _addDiffPhoto(double diff) async {
    if (_busy) return;
    final picked = await ImagePicker().pickImage(
      source: ImageSource.camera,
      maxWidth: 2200,
      imageQuality: 85,
    );
    if (picked == null) {
      if (mounted) _appendNote('支付凭证与发票差额 ¥${fmtMoney(diff)}');
      return;
    }
    setState(() => _busy = true);
    try {
      final saved = await FileService.instance.importFile(picked.path);
      _ownedPaths.add(saved);
      setState(() => _extraPaths.add(saved));
      double? ticketAmount;
      try {
        final parsed = await OcrService.instance.recognizeInvoice(saved);
        ticketAmount = parsed.amount;
      } catch (_) {}
      final buf = StringBuffer('支付凭证与发票差额 ¥${fmtMoney(diff)}');
      if (ticketAmount != null) {
        buf.write('（差额票据金额 ¥${fmtMoney(ticketAmount)}）');
      }
      _appendNote(buf.toString());
      if (mounted) _toast('差额票据已添加为附件');
    } catch (e) {
      if (mounted) _toast('添加票据失败: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _appendNote(String s) {
    setState(() {
      final cur = _notesCtrl.text.trim();
      _notesCtrl.text = cur.isEmpty ? s : '$cur；$s';
    });
  }

  void _removeMainAttachment() {
    final path = _filePath;
    setState(() => _filePath = null);
    _deleteIfOwned(path);
  }

  void _removeDetail() {
    final path = _detailPath;
    setState(() => _detailPath = null);
    _deleteIfOwned(path);
  }

  void _removeExtraAt(int index) {
    final path = _extraPaths[index];
    setState(() => _extraPaths.removeAt(index));
    _deleteIfOwned(path);
  }

  void _deleteIfOwned(String? path) {
    if (path != null && _ownedPaths.remove(path)) {
      unawaited(FileService.instance.delete(path));
    }
  }

  Future<void> _save() async {
    if (_busy || _saving) return;
    if (!_formKey.currentState!.validate()) return;
    // Lock before the first await. Otherwise rapid taps can open stacked
    // voucher-difference sheets and start duplicate database inserts.
    setState(() => _saving = true);
    final editing = widget.expense;

    // 保存前提示：凭证合计与发票金额不一致（如滴滴代扣的通行费）
    final invoiceAmount = double.parse(_amountCtrl.text.trim());
    final voucherSum = _vouchers.fold(0.0, (s, v) => s + (v.amount ?? 0));
    if (voucherSum > 0 && (invoiceAmount - voucherSum).abs() >= 0.01) {
      final action = await _promptVoucherDiff(invoiceAmount, voucherSum);
      if (!mounted) return;
      // 用户直接划掉弹层未表态：放弃本次保存，避免违背用户意图入库
      if (action == null) {
        setState(() => _saving = false);
        return;
      }
      switch (action) {
        case _VoucherDiffAction.photo:
          await _addDiffPhoto((invoiceAmount - voucherSum).abs());
        case _VoucherDiffAction.note:
          _appendNote(
            '支付凭证与发票差额 ¥${fmtMoney((invoiceAmount - voucherSum).abs())}',
          );
        case _VoucherDiffAction.ignore:
          break;
      }
      // 拍照/选图期间用户可能返回上一页，此时控制器已随页面销毁
      if (!mounted) return;
    }

    final nos = _vouchers
        .where((v) => v.no != null && v.no!.isNotEmpty)
        .map((v) => v.no!)
        .toList();
    final paymentAmounts = _vouchers
        .where((v) => v.no != null && v.no!.isNotEmpty)
        .map((v) => v.amount)
        .toList();
    final filePath = _filePath;
    final detailPath = _detailPath;
    final savedPaths = [?filePath, ?detailPath, ..._extraPaths];
    final expense = Expense(
      id: editing?.id,
      projectId: widget.tripId,
      category: _category,
      title: _titleCtrl.text.trim(),
      amount: double.parse(_amountCtrl.text.trim()),
      date: _date,
      vendor: _vendorCtrl.text.trim().isEmpty ? null : _vendorCtrl.text.trim(),
      type: filePath == null
          ? ExpenseType.manual
          : FileService.isImagePath(filePath)
          ? ExpenseType.paperInvoice
          : ExpenseType.pdfInvoice,
      filePaths: savedPaths,
      // 当前保存先记录原始附件，后台合并成功后再填充源文件字段。
      sourceFilePaths: const [],
      paymentNo: nos.isEmpty ? null : nos.first,
      paymentNos: nos,
      paymentAmounts: paymentAmounts,
      dateFrom: _dateFrom,
      dateTo: _dateTo,
      fromStation: _fromCtrl.text.trim().isEmpty ? null : _fromCtrl.text.trim(),
      toStation: _toCtrl.text.trim().isEmpty ? null : _toCtrl.text.trim(),
      notes: _notesCtrl.text.trim().isEmpty ? null : _notesCtrl.text.trim(),
    );

    // 所有文件所有权交给后台任务，页面退出时不再清理它们。
    _saved = true;
    final completion = _persistExpenseInBackground(
      expense: expense,
      previous: editing,
      ownedPaths: Set<String>.of(_ownedPaths),
      invoicePath: filePath,
      detailPath: detailPath,
    );
    HapticFeedback.mediumImpact();
    if (!mounted) return;
    Navigator.pop(
      context,
      ExpenseSaveResult(expense: expense, completion: completion),
    );
  }

  Future<void> _pickDate() async {
    final (first, last) = _datePickerBounds(_date);
    final d = await showDatePicker(
      context: context,
      initialDate: _date,
      firstDate: first,
      lastDate: last,
    );
    if (d != null) setState(() => _date = d);
  }

  Future<void> _pickStayDate({required bool isCheckOut}) async {
    final initial = isCheckOut
        ? (_dateTo ?? _dateFrom ?? _date)
        : (_dateFrom ?? _date);
    final (first, last) = _datePickerBounds(initial);
    final d = await showDatePicker(
      context: context,
      initialDate: initial,
      firstDate: first,
      lastDate: last,
    );
    if (d == null) return;
    setState(() {
      if (isCheckOut) {
        _dateTo = d;
        if (_dateFrom != null && d.isBefore(_dateFrom!)) _dateFrom = d;
      } else {
        _dateFrom = d;
        if (_dateTo != null && d.isAfter(_dateTo!)) _dateTo = d;
      }
    });
  }

  void _toast(String msg) {
    showToastAboveBottomBar(context, msg);
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final showStay =
        _dateFrom != null ||
        _dateTo != null ||
        _category == ExpenseCategory.hotel;
    final showRoute = _fromCtrl.text.isNotEmpty || _toCtrl.text.isNotEmpty;
    return Scaffold(
      appBar: AppBar(title: Text(widget.expense == null ? '添加费用' : '编辑费用')),
      body: Stack(
        children: [
          Form(
            key: _formKey,
            child: ListView(
              padding: const EdgeInsets.fromLTRB(16, 4, 16, 120),
              children: [
                Row(
                  children: [
                    Expanded(
                      child: _SourceButton(
                        icon: Icons.picture_as_pdf_outlined,
                        label: '导入 PDF 发票',
                        onTap: _importPdf,
                      ),
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: _SourceButton(
                        icon: Icons.photo_camera_outlined,
                        label: '拍照纸质发票',
                        onTap: _takePhoto,
                      ),
                    ),
                  ],
                ),
                if (_filePath != null) ...[
                  const SizedBox(height: 12),
                  Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 14,
                      vertical: 10,
                    ),
                    decoration: BoxDecoration(
                      color: scheme.primary.withValues(alpha: 0.08),
                      borderRadius: BorderRadius.circular(14),
                    ),
                    child: Row(
                      children: [
                        Icon(
                          Icons.check_circle,
                          size: 18,
                          color: scheme.primary,
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Text(
                            '已添加附件：${FileService.isImagePath(_filePath!) ? '发票照片' : '发票 PDF'}（识别结果已预填）',
                            style: Theme.of(context).textTheme.bodySmall
                                ?.copyWith(color: scheme.primary),
                          ),
                        ),
                        IconButton(
                          icon: const Icon(Icons.close, size: 18),
                          onPressed: _removeMainAttachment,
                        ),
                      ],
                    ),
                  ),
                ],
                if (_detailPath != null) ...[
                  const SizedBox(height: 12),
                  Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 14,
                      vertical: 10,
                    ),
                    decoration: BoxDecoration(
                      color: const Color(0xFF2B8A3E).withValues(alpha: 0.1),
                      borderRadius: BorderRadius.circular(14),
                    ),
                    child: Row(
                      children: [
                        const Icon(
                          Icons.route,
                          size: 18,
                          color: Color(0xFF2B8A3E),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Text(
                            '已添加明细附件（独立附件，导出时与发票合并）',
                            style: Theme.of(context).textTheme.bodySmall
                                ?.copyWith(color: const Color(0xFF2B8A3E)),
                          ),
                        ),
                        IconButton(
                          icon: const Icon(Icons.close, size: 18),
                          onPressed: _removeDetail,
                        ),
                      ],
                    ),
                  ),
                ] else if (_isDidi) ...[
                  const SizedBox(height: 12),
                  Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 14,
                      vertical: 12,
                    ),
                    decoration: BoxDecoration(
                      color: const Color(0xFFE8920C).withValues(alpha: 0.12),
                      borderRadius: BorderRadius.circular(14),
                      border: Border.all(
                        color: const Color(0xFFE8920C).withValues(alpha: 0.5),
                      ),
                    ),
                    child: Row(
                      children: [
                        const Icon(
                          Icons.route_outlined,
                          size: 18,
                          color: Color(0xFF9C6508),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Text(
                            '滴滴出行发票：建议补充明细附件',
                            style: Theme.of(context).textTheme.bodySmall
                                ?.copyWith(color: const Color(0xFF9C6508)),
                          ),
                        ),
                        OutlinedButton(
                          onPressed: _busy ? null : _importDetail,
                          style: OutlinedButton.styleFrom(
                            visualDensity: VisualDensity.compact,
                            foregroundColor: const Color(0xFF9C6508),
                          ),
                          child: const Text('导入明细附件'),
                        ),
                      ],
                    ),
                  ),
                ],
                if (_extraPaths.isNotEmpty) ...[
                  const SizedBox(height: 12),
                  Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 14,
                      vertical: 10,
                    ),
                    decoration: BoxDecoration(
                      color: const Color(0xFFE8920C).withValues(alpha: 0.1),
                      borderRadius: BorderRadius.circular(14),
                    ),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(
                          children: [
                            const Icon(
                              Icons.receipt_outlined,
                              size: 18,
                              color: Color(0xFF9C6508),
                            ),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                '附加票据 ${_extraPaths.length} 张（如通行费纸质票），保存后随发票一起合并导出',
                                style: Theme.of(context).textTheme.bodySmall
                                    ?.copyWith(color: const Color(0xFF9C6508)),
                              ),
                            ),
                          ],
                        ),
                        for (var i = 0; i < _extraPaths.length; i++)
                          Padding(
                            padding: const EdgeInsets.only(top: 6),
                            child: Row(
                              children: [
                                Expanded(
                                  child: Text(
                                    _extraPaths[i].split('/').last,
                                    style: Theme.of(context)
                                        .textTheme
                                        .bodySmall,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                ),
                                IconButton(
                                  icon: const Icon(Icons.close, size: 16),
                                  onPressed: () => _removeExtraAt(i),
                                ),
                              ],
                            ),
                          ),
                      ],
                    ),
                  ),
                ],
                const SizedBox(height: 20),
                TextFormField(
                  controller: _titleCtrl,
                  decoration: const InputDecoration(
                    labelText: '费用事项',
                    hintText: '如：住宿费·XX酒店',
                  ),
                  validator: (v) =>
                      v == null || v.trim().isEmpty ? '请输入费用事项' : null,
                ),
                const SizedBox(height: 14),
                TextFormField(
                  controller: _amountCtrl,
                  keyboardType: const TextInputType.numberWithOptions(
                    decimal: true,
                  ),
                  decoration: const InputDecoration(
                    labelText: '金额（元）',
                    prefixText: '¥ ',
                  ),
                  validator: (v) {
                    final d = double.tryParse(v?.trim() ?? '');
                    return d == null || d <= 0 ? '请输入有效金额' : null;
                  },
                ),
                const SizedBox(height: 14),
                TextFormField(
                  controller: _vendorCtrl,
                  decoration: const InputDecoration(labelText: '开票方/商户（可选）'),
                ),
                const SizedBox(height: 14),
                InkWell(
                  onTap: _pickDate,
                  borderRadius: BorderRadius.circular(14),
                  child: Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 16,
                      vertical: 16,
                    ),
                    decoration: BoxDecoration(
                      color: scheme.surfaceContainerLow,
                      borderRadius: BorderRadius.circular(14),
                    ),
                    child: Row(
                      children: [
                        Icon(
                          Icons.event_outlined,
                          size: 20,
                          color: scheme.onSurfaceVariant,
                        ),
                        const SizedBox(width: 12),
                        Text(
                          '日期',
                          style: Theme.of(context).textTheme.bodyMedium,
                        ),
                        const Spacer(),
                        Text(
                          fmtDate(_date),
                          style: Theme.of(context).textTheme.bodyMedium
                              ?.copyWith(fontWeight: FontWeight.w600),
                        ),
                        const SizedBox(width: 4),
                        Icon(
                          Icons.chevron_right,
                          size: 18,
                          color: scheme.onSurfaceVariant,
                        ),
                      ],
                    ),
                  ),
                ),
                if (showStay) ...[
                  const SizedBox(height: 14),
                  Row(
                    children: [
                      Expanded(
                        child: DateTile(
                          label: _category == ExpenseCategory.hotel
                              ? '入住日期'
                              : '起始日期',
                          date: _dateFrom,
                          onTap: () => _pickStayDate(isCheckOut: false),
                        ),
                      ),
                      const SizedBox(width: 12),
                      Expanded(
                        child: DateTile(
                          label: _category == ExpenseCategory.hotel
                              ? '离店日期'
                              : '结束日期',
                          date: _dateTo,
                          onTap: () => _pickStayDate(isCheckOut: true),
                        ),
                      ),
                    ],
                  ),
                ],
                if (showRoute) ...[
                  const SizedBox(height: 14),
                  Row(
                    children: [
                      Expanded(
                        child: TextFormField(
                          controller: _fromCtrl,
                          decoration: const InputDecoration(labelText: '出发站'),
                        ),
                      ),
                      const SizedBox(width: 12),
                      Expanded(
                        child: TextFormField(
                          controller: _toCtrl,
                          decoration: const InputDecoration(labelText: '到达站'),
                        ),
                      ),
                    ],
                  ),
                ],
                const SizedBox(height: 14),
                TextFormField(
                  controller: _notesCtrl,
                  decoration: const InputDecoration(labelText: '备注（可选）'),
                ),
                const SizedBox(height: 20),
                Text(
                  '费用类别',
                  style: Theme.of(context).textTheme.titleSmall
                      ?.copyWith(fontWeight: FontWeight.w600),
                ),
                const SizedBox(height: 10),
                Wrap(
                  spacing: 10,
                  runSpacing: 10,
                  children: ExpenseCategory.values.map((c) {
                    final selected = c == _category;
                    return ChoiceChip(
                      label: Text(c.label),
                      avatar: Icon(
                        c.icon,
                        size: 18,
                        color: selected ? scheme.onPrimaryContainer : c.color,
                      ),
                      selected: selected,
                      showCheckmark: false,
                      onSelected: (_) => setState(() => _category = c),
                    );
                  }).toList(),
                ),
                const SizedBox(height: 24),
                Text(
                  '支付凭证（可选）',
                  style: Theme.of(context).textTheme.titleSmall
                      ?.copyWith(fontWeight: FontWeight.w600),
                ),
                const SizedBox(height: 4),
                Text(
                  '导入截图识别交易单号/转账单号，可添加多笔（如住宿每天续住的交易）',
                  style: Theme.of(context).textTheme.bodySmall
                      ?.copyWith(color: scheme.onSurfaceVariant),
                ),
                const SizedBox(height: 10),
                Row(
                  children: [
                    Expanded(
                      child: OutlinedButton.icon(
                        onPressed: _busy
                            ? null
                            : () => _importPaymentVoucher(ImageSource.gallery),
                        icon: const Icon(Icons.image_outlined, size: 20),
                        label: const Text('导入凭证'),
                      ),
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: OutlinedButton.icon(
                        onPressed: _busy
                            ? null
                            : () => _importPaymentVoucher(ImageSource.camera),
                        icon: const Icon(Icons.photo_camera_outlined, size: 20),
                        label: const Text('拍照凭证'),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 8),
                Align(
                  alignment: Alignment.centerLeft,
                  child: TextButton.icon(
                    onPressed: _busy ? null : _addVoucherManually,
                    icon: const Icon(Icons.edit_note_outlined, size: 18),
                    label: const Text('手动添加单号'),
                  ),
                ),
                for (var i = 0; i < _vouchers.length; i++) ...[
                  const SizedBox(height: 6),
                  Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 12,
                      vertical: 8,
                    ),
                    decoration: BoxDecoration(
                      color: scheme.surfaceContainerLow,
                      borderRadius: BorderRadius.circular(12),
                    ),
                    child: Row(
                      children: [
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                _vouchers[i].noLabel == null
                                    ? '支付单号：${_vouchers[i].no ?? '（未识别）'}'
                                    : '${_vouchers[i].noLabel}：${_vouchers[i].no ?? '（未识别）'}',
                                style: Theme.of(context).textTheme.bodySmall
                                    ?.copyWith(fontWeight: FontWeight.w600),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                              if (_vouchers[i].amount != null ||
                                  _vouchers[i].date != null) ...[
                                const SizedBox(height: 2),
                                Text(
                                  [
                                    if (_vouchers[i].amount != null)
                                      '¥${fmtMoney(_vouchers[i].amount!)}',
                                    if (_vouchers[i].date != null)
                                      fmtDate(_vouchers[i].date!),
                                  ].join(' · '),
                                  style: Theme.of(context).textTheme.bodySmall
                                      ?.copyWith(
                                        color: scheme.onSurfaceVariant,
                                      ),
                                ),
                              ],
                            ],
                          ),
                        ),
                        IconButton(
                          icon: const Icon(Icons.close, size: 18),
                          onPressed: () =>
                              setState(() => _vouchers.removeAt(i)),
                        ),
                      ],
                    ),
                  ),
                ],
                if (_vouchers.isNotEmpty) ...[
                  const SizedBox(height: 8),
                  Builder(
                    builder: (context) {
                      final invoiceAmount =
                          double.tryParse(_amountCtrl.text.trim()) ?? 0;
                      final sum = _vouchers.fold(
                        0.0,
                        (s, v) => s + (v.amount ?? 0),
                      );
                      final diff = sum > 0 ? invoiceAmount - sum : 0.0;
                      final showSum = _vouchers.length > 1 || sum > 0;
                      final showDiff =
                          sum > 0 && invoiceAmount > 0 && diff.abs() >= 0.01;
                      if (!showSum && !showDiff) return const SizedBox.shrink();
                      return Container(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 12,
                          vertical: 8,
                        ),
                        decoration: BoxDecoration(
                          color: showDiff
                              ? const Color(0xFFE8920C).withValues(alpha: 0.1)
                              : scheme.surfaceContainerLow,
                          borderRadius: BorderRadius.circular(12),
                        ),
                        child: Row(
                          children: [
                            Icon(
                              showDiff
                                  ? Icons.warning_amber_outlined
                                  : Icons.balance_outlined,
                              size: 18,
                              color: showDiff
                                  ? const Color(0xFF9C6508)
                                  : scheme.onSurfaceVariant,
                            ),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                [
                                  if (showSum)
                                    '${_vouchers.length} 笔合计 ¥${fmtMoney(sum)}',
                                  if (showDiff)
                                    '与发票金额差额 ¥${fmtMoney(diff.abs())}',
                                ].join(' · '),
                                style: Theme.of(context).textTheme.bodySmall
                                    ?.copyWith(
                                      color: showDiff
                                          ? const Color(0xFF9C6508)
                                          : scheme.onSurfaceVariant,
                                      fontWeight: showDiff
                                          ? FontWeight.w600
                                          : FontWeight.w400,
                                    ),
                              ),
                            ),
                          ],
                        ),
                      );
                    },
                  ),
                ],
              ],
            ),
          ),
          Positioned(
            left: 16,
            right: 16,
            bottom: 12 + MediaQuery.paddingOf(context).bottom,
            child: FilledButton(
              onPressed: _busy || _saving ? null : _save,
              child: _busy || _saving
                  ? const SizedBox(
                      width: 22,
                      height: 22,
                      child: CircularProgressIndicator(
                        strokeWidth: 2.5,
                        color: Colors.white,
                      ),
                    )
                  : const Text('保存'),
            ),
          ),
        ],
      ),
    );
  }
}

/// 一笔支付凭证（单号/金额/日期）
class _Voucher {
  const _Voucher({this.no, this.noLabel, this.amount, this.date});

  final String? no;
  final String? noLabel;
  final double? amount;
  final DateTime? date;
}

class _VoucherDiffSheet extends StatefulWidget {
  const _VoucherDiffSheet({
    required this.invoiceAmount,
    required this.voucherSum,
  });

  final double invoiceAmount;
  final double voucherSum;

  @override
  State<_VoucherDiffSheet> createState() => _VoucherDiffSheetState();
}

class _VoucherDiffSheetState extends State<_VoucherDiffSheet> {
  bool _selected = false;

  void _select(_VoucherDiffAction action) {
    if (_selected) return;
    setState(() => _selected = true);
    Navigator.of(context).pop(action);
  }

  @override
  Widget build(BuildContext context) {
    final diff = widget.invoiceAmount - widget.voucherSum;
    return SafeArea(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(20, 16, 20, 16),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                const Icon(Icons.info_outline, color: Color(0xFFE8920C)),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    '支付凭证与发票金额不一致',
                    style: Theme.of(context).textTheme.titleMedium
                        ?.copyWith(fontWeight: FontWeight.w700),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 12),
            Text(
              '发票金额 ¥${fmtMoney(widget.invoiceAmount)}，'
              '凭证合计 ¥${fmtMoney(widget.voucherSum)}，'
              '差额 ¥${fmtMoney(diff.abs())}'
              '${diff > 0 ? '（凭证少于发票，可能为滴滴代扣的通行费等）' : '（凭证多于发票）'}',
              style: Theme.of(context).textTheme.bodyMedium,
            ),
            const SizedBox(height: 16),
            FilledButton.icon(
              onPressed: _selected
                  ? null
                  : () => _select(_VoucherDiffAction.photo),
              icon: const Icon(Icons.add_a_photo_outlined),
              label: const Text('添加差额票据照片'),
            ),
            const SizedBox(height: 8),
            FilledButton.tonalIcon(
              onPressed: _selected
                  ? null
                  : () => _select(_VoucherDiffAction.note),
              icon: const Icon(Icons.notes_outlined),
              label: const Text('仅记入备注'),
            ),
            const SizedBox(height: 8),
            TextButton(
              onPressed: _selected
                  ? null
                  : () => _select(_VoucherDiffAction.ignore),
              child: const Text('忽略'),
            ),
          ],
        ),
      ),
    );
  }
}

Future<ExpenseSaveOutcome> _persistExpenseInBackground({
  required Expense expense,
  required Expense? previous,
  required Set<String> ownedPaths,
  required String? invoicePath,
  required String? detailPath,
}) async {
  final keep = expense.filePaths.toSet();
  late final int expenseId;
  try {
    if (previous == null) {
      expenseId = await DbService.instance.insertExpense(expense);
    } else {
      await DbService.instance.updateExpense(expense);
      expenseId = previous.id!;
    }
  } catch (error) {
    for (final path in ownedPaths) {
      await FileService.instance.delete(path);
    }
    return ExpenseSaveOutcome(expenseId: null, error: error);
  }

  if (previous != null) {
    for (final old in {...previous.filePaths, ...previous.sourceFilePaths}) {
      if (!keep.contains(old)) {
        await FileService.instance.delete(old);
      }
    }
  }
  for (final orphan in ownedPaths.where((path) => !keep.contains(path))) {
    await FileService.instance.delete(orphan);
  }

  if (invoicePath == null || detailPath == null) {
    return ExpenseSaveOutcome(expenseId: expenseId);
  }

  try {
    final mergedPath = await FileService.instance.newMergedInvoicePath();
    final merged = await PdfService.mergeInvoiceAndDetailInBackground(
      expenseId: expenseId,
      invoicePath: invoicePath,
      detailPath: detailPath,
      mergedPath: mergedPath,
    );
    return ExpenseSaveOutcome(expenseId: expenseId, mergeSucceeded: merged);
  } catch (error) {
    return ExpenseSaveOutcome(
      expenseId: expenseId,
      mergeSucceeded: false,
      error: error,
    );
  }
}

/// 手动添加支付凭证弹窗
class _ManualVoucherDialog extends StatefulWidget {
  const _ManualVoucherDialog();

  @override
  State<_ManualVoucherDialog> createState() => _ManualVoucherDialogState();
}

class _ManualVoucherDialogState extends State<_ManualVoucherDialog> {
  final _noCtrl = TextEditingController();
  final _amountCtrl = TextEditingController();
  DateTime? _date;

  @override
  void dispose() {
    _noCtrl.dispose();
    _amountCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('手动添加支付凭证'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          TextField(
            controller: _noCtrl,
            decoration: const InputDecoration(
              labelText: '支付单号',
              hintText: '交易单号 / 转账单号',
            ),
          ),
          const SizedBox(height: 12),
          TextField(
            controller: _amountCtrl,
            keyboardType: const TextInputType.numberWithOptions(decimal: true),
            decoration: const InputDecoration(labelText: '金额（元，可选）'),
          ),
          const SizedBox(height: 12),
          InkWell(
            onTap: () async {
              final initial = _date ?? DateTime.now();
              final (first, last) = _datePickerBounds(initial);
              final d = await showDatePicker(
                context: context,
                initialDate: initial,
                firstDate: first,
                lastDate: last,
              );
              if (d != null) setState(() => _date = d);
            },
            borderRadius: BorderRadius.circular(12),
            child: Container(
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 12),
              decoration: BoxDecoration(
                color: Theme.of(context).colorScheme.surfaceContainerLow,
                borderRadius: BorderRadius.circular(12),
              ),
              child: Row(
                children: [
                  Icon(
                    Icons.event_outlined,
                    size: 20,
                    color: Theme.of(context).colorScheme.onSurfaceVariant,
                  ),
                  const SizedBox(width: 10),
                  Text(
                    _date == null ? '交易日期（可选）' : fmtDate(_date!),
                    style: Theme.of(context).textTheme.bodyMedium,
                  ),
                ],
              ),
            ),
          ),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('取消'),
        ),
        FilledButton(
          onPressed: () {
            final no = _noCtrl.text.trim();
            if (no.isEmpty) return;
            Navigator.pop(
              context,
              _Voucher(
                no: no,
                noLabel: '单号',
                amount: double.tryParse(_amountCtrl.text.trim()),
                date: _date,
              ),
            );
          },
          child: const Text('添加'),
        ),
      ],
    );
  }
}

class _SourceButton extends StatelessWidget {
  const _SourceButton({
    required this.icon,
    required this.label,
    required this.onTap,
  });

  final IconData icon;
  final String label;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(24),
      child: Container(
        padding: const EdgeInsets.symmetric(vertical: 22),
        decoration: BoxDecoration(
          color: scheme.surfaceContainerLow,
          borderRadius: BorderRadius.circular(24),
          border: Border.all(color: scheme.outlineVariant),
        ),
        child: Column(
          children: [
            Icon(icon, size: 30, color: scheme.primary),
            const SizedBox(height: 8),
            Text(
              label,
              style: Theme.of(context).textTheme.bodyMedium
                  ?.copyWith(fontWeight: FontWeight.w600),
            ),
          ],
        ),
      ),
    );
  }
}

/// 文本解析 vs OCR 结果对比确认弹层
class _CompareSheet extends StatelessWidget {
  const _CompareSheet({required this.text, required this.ocr});

  final ParsedInvoice text;
  final ParsedInvoice ocr;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final rows = <_CompareRow>[
      _CompareRow(
        '金额',
        text.amount == null ? '-' : '¥${fmtMoney(text.amount!)}',
        ocr.amount == null ? '-' : '¥${fmtMoney(ocr.amount!)}',
      ),
      _CompareRow(
        '日期',
        text.date == null ? '-' : fmtDate(text.date!),
        ocr.date == null ? '-' : fmtDate(ocr.date!),
      ),
      _CompareRow('事项', text.title ?? '-', ocr.title ?? '-'),
      _CompareRow('开票方', text.vendor ?? '-', ocr.vendor ?? '-'),
    ];

    return SafeArea(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(20, 0, 20, 20),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              '识别结果不一致，请确认',
              style: Theme.of(context).textTheme.titleMedium
                  ?.copyWith(fontWeight: FontWeight.w700),
            ),
            const SizedBox(height: 4),
            Text(
              '文本解析与图片 OCR 结果存在差异，请选择以哪份为准',
              style: Theme.of(context).textTheme.bodySmall
                  ?.copyWith(color: scheme.onSurfaceVariant),
            ),
            const SizedBox(height: 16),
            Container(
              padding: const EdgeInsets.all(14),
              decoration: BoxDecoration(
                color: scheme.surfaceContainerLow,
                borderRadius: BorderRadius.circular(14),
              ),
              child: Column(
                children: [
                  Row(
                    children: [
                      const SizedBox(width: 64),
                      Expanded(
                        child: Text(
                          '文本解析',
                          textAlign: TextAlign.center,
                          style: Theme.of(context).textTheme.labelSmall
                              ?.copyWith(color: scheme.onSurfaceVariant),
                        ),
                      ),
                      const SizedBox(width: 8),
                      Expanded(
                        child: Text(
                          '图片 OCR',
                          textAlign: TextAlign.center,
                          style: Theme.of(context).textTheme.labelSmall
                              ?.copyWith(color: scheme.onSurfaceVariant),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 6),
                  for (final row in rows)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 5),
                      child: Row(
                        children: [
                          SizedBox(
                            width: 64,
                            child: Text(
                              row.label,
                              style: Theme.of(context).textTheme.bodySmall,
                            ),
                          ),
                          Expanded(
                            child: _ValueBox(
                              value: row.textValue,
                              highlight: row.differs,
                              color: row.differs
                                  ? const Color(0xFF1971C2)
                                  : null,
                            ),
                          ),
                          const SizedBox(width: 8),
                          Expanded(
                            child: _ValueBox(
                              value: row.ocrValue,
                              highlight: row.differs,
                              color: row.differs
                                  ? const Color(0xFFE8590C)
                                  : null,
                            ),
                          ),
                        ],
                      ),
                    ),
                ],
              ),
            ),
            const SizedBox(height: 18),
            FilledButton.icon(
              onPressed: () => Navigator.pop(context, text),
              icon: const Icon(Icons.description_outlined),
              label: const Text('采用文本解析'),
            ),
            const SizedBox(height: 10),
            FilledButton.tonalIcon(
              onPressed: () => Navigator.pop(context, ocr),
              icon: const Icon(Icons.image_outlined),
              label: const Text('采用图片 OCR'),
            ),
            const SizedBox(height: 6),
            TextButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('都不采用，手动填写'),
            ),
          ],
        ),
      ),
    );
  }
}

class _CompareRow {
  const _CompareRow(this.label, this.textValue, this.ocrValue);

  final String label;
  final String textValue;
  final String ocrValue;

  bool get differs => textValue != ocrValue;
}

class _ValueBox extends StatelessWidget {
  const _ValueBox({required this.value, required this.highlight, this.color});

  final String value;
  final bool highlight;
  final Color? color;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 7),
      decoration: BoxDecoration(
        color: highlight
            ? (color ?? scheme.primary).withValues(alpha: 0.1)
            : scheme.surface,
        borderRadius: BorderRadius.circular(8),
        border: highlight
            ? Border.all(
                color: (color ?? scheme.primary).withValues(alpha: 0.5),
              )
            : null,
      ),
      child: Text(
        value,
        maxLines: 1,
        overflow: TextOverflow.ellipsis,
        textAlign: TextAlign.center,
        style: Theme.of(context).textTheme.bodySmall?.copyWith(
          fontWeight: highlight ? FontWeight.w700 : FontWeight.w400,
          color: highlight ? color : scheme.onSurface,
        ),
      ),
    );
  }
}

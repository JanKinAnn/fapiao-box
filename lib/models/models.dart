import 'package:flutter/material.dart';

/// 费用类别
enum ExpenseCategory { transport, taxi, courier, hotel, food, other }

extension ExpenseCategoryX on ExpenseCategory {
  String get label => switch (this) {
    ExpenseCategory.transport => '交通',
    ExpenseCategory.taxi => '打车',
    ExpenseCategory.courier => '快递物流',
    ExpenseCategory.hotel => '住宿',
    ExpenseCategory.food => '餐饮',
    ExpenseCategory.other => '其他',
  };

  IconData get icon => switch (this) {
    ExpenseCategory.transport => Icons.directions_car_filled,
    ExpenseCategory.taxi => Icons.local_taxi,
    ExpenseCategory.courier => Icons.local_shipping,
    ExpenseCategory.hotel => Icons.hotel,
    ExpenseCategory.food => Icons.restaurant,
    ExpenseCategory.other => Icons.receipt_long,
  };

  Color get color => switch (this) {
    ExpenseCategory.transport => const Color(0xFF1971C2),
    ExpenseCategory.taxi => const Color(0xFF7048E8),
    ExpenseCategory.courier => const Color(0xFF0B7285),
    ExpenseCategory.hotel => const Color(0xFF0C8599),
    ExpenseCategory.food => const Color(0xFFE8590C),
    ExpenseCategory.other => const Color(0xFF868E96),
  };

  static ExpenseCategory fromName(String? name) => ExpenseCategory.values
      .firstWhere((c) => c.name == name, orElse: () => ExpenseCategory.other);
}

/// 发票来源类型
enum ExpenseType { pdfInvoice, paperInvoice, manual }

extension ExpenseTypeX on ExpenseType {
  String get label => switch (this) {
    ExpenseType.pdfInvoice => '电子发票',
    ExpenseType.paperInvoice => '纸质发票',
    ExpenseType.manual => '手动记录',
  };

  static ExpenseType fromName(String? name) => ExpenseType.values.firstWhere(
    (t) => t.name == name,
    orElse: () => ExpenseType.manual,
  );
}

/// 报销项目类型
enum ProjectType { business, daily }

extension ProjectTypeX on ProjectType {
  String get label => switch (this) {
    ProjectType.business => '出差',
    ProjectType.daily => '日常',
  };

  IconData get icon => switch (this) {
    ProjectType.business => Icons.flight_takeoff_rounded,
    ProjectType.daily => Icons.receipt_long_outlined,
  };

  static ProjectType fromName(String? name) => ProjectType.values.firstWhere(
    (t) => t.name == name,
    orElse: () => ProjectType.business,
  );
}

/// 报销项目（出差 / 日常）
class Project {
  Project({
    this.id,
    required this.title,
    this.purpose,
    required this.startDate,
    this.endDate,
    this.type = ProjectType.business,
    this.reimbursed = false,
    DateTime? createdAt,
  }) : createdAt = createdAt ?? DateTime.now();

  final int? id;
  final String title;
  final String? purpose;
  final DateTime startDate;
  final DateTime? endDate;

  /// 项目类型：出差 / 日常
  final ProjectType type;

  /// 是否已报销：已报销项目不计入主页未报销总额
  final bool reimbursed;
  final DateTime createdAt;

  Map<String, Object?> toMap() => {
    if (id != null) 'id': id,
    'title': title,
    'purpose': purpose,
    'start_date': _day(startDate),
    'end_date': endDate == null ? null : _day(endDate!),
    'type': type.name,
    'reimbursed': reimbursed ? 1 : 0,
    'created_at': createdAt.toIso8601String(),
  };

  static Project fromMap(Map<String, Object?> m) => Project(
    id: m['id'] as int,
    title: m['title'] as String,
    purpose: m['purpose'] as String?,
    startDate: DateTime.parse(m['start_date'] as String),
    endDate: m['end_date'] == null
        ? null
        : DateTime.parse(m['end_date'] as String),
    type: ProjectTypeX.fromName(m['type'] as String?),
    reimbursed: (m['reimbursed'] as int? ?? 0) == 1,
    createdAt: DateTime.parse(m['created_at'] as String),
  );

  static String _day(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';
}

/// 单笔费用/发票
class Expense {
  Expense({
    this.id,
    required this.projectId,
    required this.category,
    required this.title,
    required this.amount,
    required this.date,
    this.vendor,
    required this.type,
    this.filePaths = const [],
    this.sourceFilePaths = const [],
    this.paymentNo,
    this.paymentNos = const [],
    this.paymentAmounts = const [],
    this.dateFrom,
    this.dateTo,
    this.fromStation,
    this.toStation,
    this.notes,
  });

  final int? id;
  final int projectId;
  final ExpenseCategory category;
  final String title;
  final double amount;
  final DateTime date;
  final String? vendor;
  final ExpenseType type;

  /// 关联发票文件路径（PDF 或照片），存在应用私有目录
  final List<String> filePaths;

  /// 合并附件的原始发票/明细路径，供再次编辑时恢复源文件。
  final List<String> sourceFilePaths;

  /// 支付凭证单号（第一笔；兼容旧数据）
  final String? paymentNo;

  /// 多笔支付凭证单号（如住宿每天续住产生多笔交易）
  final List<String> paymentNos;

  /// 与 [paymentNos] 按位置对应的支付金额（可为空，兼容旧数据）。
  final List<double?> paymentAmounts;

  /// 通用起止日期：住宿=入住/离店，滴滴等交通=行程起止
  final DateTime? dateFrom;
  final DateTime? dateTo;

  /// 火车票：出发站/到达站
  final String? fromStation;
  final String? toStation;

  /// 备注（如行程单行程数）
  final String? notes;

  Map<String, Object?> toMap() => {
    if (id != null) 'id': id,
    'project_id': projectId,
    'category': category.name,
    'title': title,
    'amount': amount,
    'date': _day(date),
    'vendor': vendor,
    'type': type.name,
    'file_paths': filePaths.join('\n'),
    'source_file_paths': sourceFilePaths.join('\n'),
    'payment_no': paymentNo,
    'payment_nos': paymentNos.join('\n'),
    'payment_amounts': paymentAmounts
        .map((amount) => amount?.toString() ?? '')
        .join('\n'),
    'date_from': dateFrom == null ? null : _day(dateFrom!),
    'date_to': dateTo == null ? null : _day(dateTo!),
    'from_station': fromStation,
    'to_station': toStation,
    'notes': notes,
  };

  static Expense fromMap(Map<String, Object?> m) {
    final legacy = m['payment_no'] as String?;
    final nos = (m['payment_nos'] as String? ?? '')
        .split('\n')
        .map((s) => s.trim())
        .where((s) => s.isNotEmpty)
        .toList();
    final rawAmounts = m['payment_amounts'] as String? ?? '';
    final amounts = rawAmounts.trim().isEmpty
        ? const <double?>[]
        : rawAmounts.split('\n').map((s) => double.tryParse(s.trim())).toList();
    final sourcePaths = (m['source_file_paths'] as String? ?? '')
        .split('\n')
        .where((s) => s.isNotEmpty)
        .toList();
    return Expense(
      id: m['id'] as int,
      projectId: m['project_id'] as int,
      category: ExpenseCategoryX.fromName(m['category'] as String?),
      title: m['title'] as String,
      amount: (m['amount'] as num).toDouble(),
      date: DateTime.parse(m['date'] as String),
      vendor: m['vendor'] as String?,
      type: ExpenseTypeX.fromName(m['type'] as String?),
      filePaths: (m['file_paths'] as String? ?? '')
          .split('\n')
          .where((s) => s.isNotEmpty)
          .toList(),
      sourceFilePaths: sourcePaths,
      paymentNo: legacy,
      paymentNos: nos.isEmpty && legacy != null ? [legacy] : nos,
      paymentAmounts: amounts,
      dateFrom: m['date_from'] == null
          ? null
          : DateTime.parse(m['date_from'] as String),
      dateTo: m['date_to'] == null
          ? null
          : DateTime.parse(m['date_to'] as String),
      fromStation: m['from_station'] as String?,
      toStation: m['to_station'] as String?,
      notes: m['notes'] as String?,
    );
  }

  static String _day(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';
}

import '../models/models.dart';

/// 发票解析结果
class ParsedInvoice {
  const ParsedInvoice({
    this.title,
    this.vendor,
    this.amount,
    this.date,
    this.invoiceNo,
    this.category,
    this.dateFrom,
    this.dateTo,
    this.fromStation,
    this.toStation,
    this.trainNo,
    this.isDidi = false,
    this.isDetail = false,
    this.rideCount,
    this.notes,
  });

  final String? title;
  final String? vendor;

  /// 价税合计（费用金额）
  final double? amount;

  /// 费用发生日期：车票=乘车日期，住宿=离店日期（有则用），其余=开票日期
  final DateTime? date;
  final String? invoiceNo;
  final ExpenseCategory? category;

  /// 通用起止日期：住宿=入住/离店，滴滴等交通=行程起止
  final DateTime? dateFrom;
  final DateTime? dateTo;

  /// 火车票：出发站/到达站/车次
  final String? fromStation;
  final String? toStation;
  final String? trainNo;

  /// 滴滴出行发票
  final bool isDidi;

  /// 明细附件（滴滴行程明细/货拉拉行程报销单/顺丰运单明细）
  final bool isDetail;

  /// 行程单中的行程数
  final int? rideCount;

  /// 备注/补充信息
  final String? notes;

  @override
  String toString() =>
      'ParsedInvoice(title: $title, vendor: $vendor, amount: $amount, date: $date, '
      'no: $invoiceNo, category: $category, from: $dateFrom, to: $dateTo, '
      'stations: $fromStation-$toStation, train: $trainNo, '
      'didi: $isDidi, detail: $isDetail, rides: $rideCount)';
}

/// 支付凭证解析结果
class PaymentVoucherInfo {
  const PaymentVoucherInfo({this.no, this.noLabel, this.amount, this.date});

  final String? no;
  final String? noLabel;
  final double? amount;
  final DateTime? date;

  @override
  String toString() =>
      'PaymentVoucherInfo(no: $no, label: $noLabel, amount: $amount, date: $date)';
}

/// 电子发票/票据文本解析（PDF 文本提取或 OCR 结果）
///
/// 注意：PDF 文本提取按对象顺序输出（标签与值分离），
/// 解析器已针对国内电子发票（普票）与铁路电子客票的真实版面适配。
class InvoiceParser {
  InvoiceParser._();

  static final _uppercaseAmount = RegExp(
    r'[零壹贰叁肆伍陆柒捌玖拾佰仟万亿圆元整角分]+\s*[¥￥]\s*([\d,]+\.\d{2})',
  );
  static final _anyYuan = RegExp(r'[¥￥]\s*([\d,]+\.\d{0,2})');
  static final _dateCn = RegExp(r'(\d{4})年(\d{1,2})月(\d{1,2})日');
  static final _vendorKeywords = RegExp(
    r'酒店|宾馆|饭店|食府|客栈|民宿|旅馆|公司|集团|中心|旅行社|票务',
  );
  static final _skipVendorLines = RegExp(r'开票|备注|地址|电话|银行|账号|税号|社会信用|购买方|销售方');

  /// 解析电子发票 PDF 提取的全文
  static ParsedInvoice parseEInvoice(String fullText) {
    final rawLines = fullText
        .split(RegExp(r'[\r\n]+'))
        .map((l) => l.trim())
        .where((l) => l.isNotEmpty)
        .toList();
    final lines = rawLines
        .map((l) => l.replaceAll(' ', '').replaceAll('\u00a0', ''))
        .toList();
    // 合并中文字符之间的空格（PDFium 常把中文拆成单字片段，如「客运服 务费」）
    final cjkLines = rawLines.map(_mergeCjkSpaces).toList();
    final text = lines.join('\n');

    final isTrain =
        text.contains('电子客票') || text.contains('铁路') || text.contains('车次');
    final isDidi = text.contains('滴滴');
    final isCourier =
        text.contains('顺丰') ||
        text.contains('货拉拉') ||
        text.contains('啦啦') ||
        text.contains('快递') ||
        text.contains('物流');
    final isDetail = looksLikeDetailSheet(fullText);

    // 非发票文档（酒店结账单等）：不解析、不预填
    if (isNonInvoiceDocument(fullText)) {
      return const ParsedInvoice();
    }

    // ---- 金额：大写金额后紧跟的 ¥ 为价税合计，否则取全部 ¥ 中最大值 ----
    double? amount;
    final capital = _uppercaseAmount.firstMatch(text);
    if (capital != null) {
      amount = _toDouble(capital.group(1)!);
    } else {
      for (final m in _anyYuan.allMatches(text)) {
        final v = _toDouble(m.group(1)!);
        if (v != null && (amount == null || v > amount)) amount = v;
      }
    }

    // ---- 开票日期：同标签同行，或独立一行 ----
    DateTime? invoiceDate;
    final inlineDate = RegExp(r'开票日期[:：]\s*(\d{4})年(\d{1,2})月(\d{1,2})日');
    final m0 = inlineDate.firstMatch(text);
    if (m0 != null) {
      invoiceDate = _dt(
        int.parse(m0.group(1)!),
        int.parse(m0.group(2)!),
        int.parse(m0.group(3)!),
      );
    } else {
      for (final line in lines) {
        final m = _dateCn.firstMatch(line);
        if (m != null &&
            line.length <= 20 &&
            !line.contains('：') &&
            !line.contains(':')) {
          invoiceDate = _dt(
            int.parse(m.group(1)!),
            int.parse(m.group(2)!),
            int.parse(m.group(3)!),
          );
          break;
        }
      }
    }
    // 新版 12306 版面：「开票日期:2026 08 03」（空格已被剔除）
    if (invoiceDate == null) {
      final inlineDate2 = RegExp(r'开票日期[:：](\d{4})(\d{2})(\d{2})');
      final m2 = inlineDate2.firstMatch(text);
      if (m2 != null) {
        invoiceDate = _dt(
          int.parse(m2.group(1)!),
          int.parse(m2.group(2)!),
          int.parse(m2.group(3)!),
        );
      }
    }

    // ---- 发票号码：同标签同行，或独立纯数字行 ----
    String? invoiceNo;
    final inlineNo = RegExp(r'发票号码[:：]\s*(\d{8,20})');
    final mNo = inlineNo.firstMatch(text);
    if (mNo != null) {
      invoiceNo = mNo.group(1);
    } else {
      for (final line in lines) {
        if (RegExp(r'^\d{18,20}$').hasMatch(line)) {
          invoiceNo = line;
          break;
        }
      }
    }

    // ---- 火车票：出发站 车次 到达站 / 乘车日期 ----
    String? fromStation, toStation, trainNo;
    DateTime? rideDate;
    if (isTrain) {
      final route = RegExp(
        r'([\u4e00-\u9fa5A-Za-z]{2,10})\s+([GDCZTKL]\d{1,4})\s+([\u4e00-\u9fa5A-Za-z]{2,10})',
      );
      for (final line in cjkLines) {
        final m = route.firstMatch(line);
        if (m != null) {
          fromStation = m.group(1);
          trainNo = m.group(2);
          toStation = m.group(3);
          break;
        }
      }
      final ride = RegExp(r'(\d{4})年(\d{1,2})月(\d{1,2})日\s*\d{1,2}:\d{2}开');
      final mRide = ride.firstMatch(text);
      if (mRide != null) {
        rideDate = _dt(
          int.parse(mRide.group(1)!),
          int.parse(mRide.group(2)!),
          int.parse(mRide.group(3)!),
        );
      }
      // 新版版面：站名对一行（马兰 哈密）+ 车次独立一行（C996）
      // 注意用未合并空格的原始行匹配，避免站名被合并
      if (fromStation == null || toStation == null) {
        final pairRe = RegExp(
          r'([\u4e00-\u9fa5]{2,8})\s+([\u4e00-\u9fa5]{2,8})$',
        );
        for (final line in rawLines) {
          final mPair = pairRe.firstMatch(line);
          if (mPair != null) {
            fromStation = mPair.group(1);
            toStation = mPair.group(2);
            break;
          }
        }
      }
      if (trainNo == null) {
        for (final line in lines) {
          final mTrain = RegExp(r'^([GDCZTKL]\d{1,4})$').firstMatch(line);
          if (mTrain != null) {
            trainNo = mTrain.group(1);
            break;
          }
        }
      }
      // 乘车日期兜底：2026 07 29（空格剔除后 20260729）
      if (rideDate == null) {
        final mYmd = RegExp(r'(\d{4})(\d{2})(\d{2})\s*\d{1,2}:\d{2}')
            .firstMatch(text);
        if (mYmd != null) {
          rideDate = _dt(
            int.parse(mYmd.group(1)!),
            int.parse(mYmd.group(2)!),
            int.parse(mYmd.group(3)!),
          );
        }
      }
      if (rideDate == null) {
        for (final line in lines) {
          final mDateLine = RegExp(r'^(\d{4})(\d{2})(\d{2})$').firstMatch(line);
          if (mDateLine != null) {
            rideDate = _dt(
              int.parse(mDateLine.group(1)!),
              int.parse(mDateLine.group(2)!),
              int.parse(mDateLine.group(3)!),
            );
            break;
          }
        }
      }
    }

    // ---- 销售方名称：含行业关键词的值行（跳过地址/银行等行）----
    String? vendor;
    // 1. 「销售方信息 名称：xxx」同行的值（优先；用合并中文空格的行防碎片化）
    final nameInlineRe = RegExp(r'名称[:：]\s*(\S+)');
    for (final line in cjkLines) {
      if (line.contains('购买方')) continue;
      final matches = nameInlineRe.allMatches(line).toList();
      if (matches.isEmpty) continue;
      final value = matches.last.group(1)!.trim();
      if (line.contains('销售') || _vendorKeywords.hasMatch(value)) {
        vendor = value;
        break;
      }
    }
    // 2. 值单独成行（乱序版面）
    if (vendor == null) {
      for (final line in rawLines) {
        if (_skipVendorLines.hasMatch(line)) continue;
        if (line.length > 60) continue;
        if (vendor == null && line.contains('铁路')) vendor = '中国铁路';
        if (_vendorKeywords.hasMatch(line)) {
          for (final token in line.split(RegExp(r'[\s，,;；]+'))) {
            if (_vendorKeywords.hasMatch(token) &&
                !_skipVendorLines.hasMatch(token)) {
              vendor = token.trim();
            }
          }
        }
      }
    }

    // ---- 项目名称：*服务类目*品名（用合并中文空格的行，按空白分隔字段）----
    String? title;
    ExpenseCategory? category;
    final itemRe = RegExp(r'\*([^*\s]+)\*(\S+)');
    for (var i = 0; i < cjkLines.length; i++) {
      final m = itemRe.firstMatch(cjkLines[i]);
      if (m != null) {
        var t = _stripUnit(m.group(2)!);
        // 规格粘连「无」：*生产生活服务*收派服务 无 次 1 246.75 → 「收派服务无」
        if (t.endsWith('无') && t.length > 2) t = t.substring(0, t.length - 1);
        // 名称被拆行截断（如「*交通运输服务*客运服」+ 下一行「务费」）
        if (i + 1 < cjkLines.length) {
          final next = cjkLines[i + 1].trim();
          if (RegExp(r'^[\u4e00-\u9fa5]{1,6}$').hasMatch(next)) {
            t = _stripUnit(t + next);
          }
        }
        title = t;
        category = _categoryHint('${m.group(1)}$title');
        break;
      }
    }

    // ---- 住宿：入住/离店日期 ----
    DateTime? checkIn, checkOut;
    final isHotel = (category == ExpenseCategory.hotel) || text.contains('住宿');
    if (isHotel && !isTrain) {
      // 1. 备注中的入住/离店
      final inOutRe = RegExp(
        r'(\d{4})[年.](?:0?(\d{1,2})|(\d{1,2}))[月.](\d{1,2})[日]?入住[，,；;]?(\d{4})[年.](?:0?(\d{1,2})|(\d{1,2}))[月.](\d{1,2})[日]?离店',
      );
      final mInOut = inOutRe.firstMatch(text);
      if (mInOut != null) {
        checkIn = _dt(
          int.parse(mInOut.group(1)!),
          _mm(mInOut.group(2) ?? mInOut.group(3)),
          int.parse(mInOut.group(4)!),
        );
        checkOut = _dt(
          int.parse(mInOut.group(5)!),
          _mm(mInOut.group(6) ?? mInOut.group(7)),
          int.parse(mInOut.group(8)!),
        );
      }
      if (checkIn == null || checkOut == null) {
        // 2. 备注中的 入住时间：xxx 离店时间：xxx（合并多晚发票常用）。
        //    在剔除全部空白的紧凑文本上匹配，兼容换行/空格把标签、
        //    年月日拆开的各种版面（设备端 PDFium 分行可能与桌面不同）
        final compact = text.replaceAll(RegExp(r'\s+'), '');
        final inOut2Re = RegExp(
          r'入住(?:日期|时间)[:：](\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})日?离店(?:日期|时间)[:：](\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})',
        );
        final mInOut2 = inOut2Re.firstMatch(compact);
        if (mInOut2 != null) {
          checkIn = _dt(
            int.parse(mInOut2.group(1)!),
            int.parse(mInOut2.group(2)!),
            int.parse(mInOut2.group(3)!),
          );
          checkOut = _dt(
            int.parse(mInOut2.group(4)!),
            int.parse(mInOut2.group(5)!),
            int.parse(mInOut2.group(6)!),
          );
        }
        if (checkIn == null || checkOut == null) {
          final inRe = RegExp(
            r'入住(?:日期|时间)[:：](\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})日?',
          );
          final outRe = RegExp(
            r'离店(?:日期|时间)[:：](\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})日?',
          );
          final mIn = inRe.firstMatch(compact);
          final mOut = outRe.firstMatch(compact);
          checkIn ??= mIn == null
              ? null
              : _dt(
                  int.parse(mIn.group(1)!),
                  int.parse(mIn.group(2)!),
                  int.parse(mIn.group(3)!),
                );
          checkOut ??= mOut == null
              ? null
              : _dt(
                  int.parse(mOut.group(1)!),
                  int.parse(mOut.group(2)!),
                  int.parse(mOut.group(3)!),
                );
        }
      }
      if (checkIn == null || checkOut == null) {
        // 3. 备注中的 订单日期:7-30至7-31,共1天
        final orderRe = RegExp(
          r'订单日期[:：]?\s*(\d{1,2})-(\d{1,2})至(\d{1,2})-(\d{1,2})',
        );
        final mOrder = orderRe.firstMatch(text);
        if (mOrder != null) {
          final inM = int.parse(mOrder.group(1)!),
              inD = int.parse(mOrder.group(2)!);
          final outM = int.parse(mOrder.group(3)!),
              outD = int.parse(mOrder.group(4)!);
          final year = invoiceDate?.year ?? DateTime.now().year;
          checkIn = DateTime(year, inM, inD);
          checkOut = DateTime(year, outM, outD);
          // 离店早于入住视为跨月
          if (checkOut.isBefore(checkIn)) {
            final lastDay = DateTime(year, inM + 1, 0).day;
            checkOut = DateTime(year, inM + 1, outD > lastDay ? lastDay : outD);
          }
        }
      }
      if (checkIn == null || checkOut == null) {
        // 4. 兜底：数量/共X天 + 开票日期（开票日期≈离店日期）
        var nights = 0;
        // 注意：text 是去掉了所有空格的版本，列间分隔已消失，
        // 「数量」列的正则必须用保留空白的文本匹配，否则永远匹配不到。
        final spaced = fullText.replaceAll(RegExp(r'\s+'), ' ').replaceAll('\u00a0', ' ');
        final nightsRe1 = RegExp(r'共\s*(\d+)\s*天');
        final nightsRe2 = RegExp(r'\*生产生活服务\*住宿\S*\s+天\s+(\d+)');
        // 住宿行「数量」列：*生产生活服务*住宿费 2 263.698…（两晚合并发票）
        final nightsRe3 = RegExp(r'\*生产生活服务\*住宿\S*\s+(\d+)\s+[\d.]+');
        final mN1 = nightsRe1.firstMatch(spaced);
        final mN2 = nightsRe2.firstMatch(spaced);
        final mN3 = nightsRe3.firstMatch(spaced);
        if (mN1 != null) nights = int.parse(mN1.group(1)!);
        if (mN2 != null) nights = int.parse(mN2.group(1)!);
        if (nights == 0 && mN3 != null) nights = int.parse(mN3.group(1)!);
        if (nights > 0 && invoiceDate != null) {
          // 「共X天」与住宿行数量 X 都表示住店晚数（如 共1天 = 7-30 至 7-31 住 1 晚），
          // 离店当天即开票，故入住 = 开票日 - X 天。
          checkOut = invoiceDate;
          checkIn = invoiceDate.subtract(Duration(days: nights));
        }
      }
    }

    // 火车票无 ¥ 符号的票价兜底（新版 12306：「票价: 151.00」）
    if (amount == null && isTrain) {
      final mFare = RegExp(r'(?:票价|退票费)[:：]?\s*([\d,]+\.\d{2})')
          .firstMatch(text);
      if (mFare != null) amount = _toDouble(mFare.group(1)!);
    }

    category ??= _categoryHint(text);
    if (isCourier && !isTrain && !isDidi) category = ExpenseCategory.courier;
    if (title == null && isTrain) {
      title = fromStation != null && toStation != null
          ? '$fromStation-$toStation'
          : (text.contains('退票') ? '退票费' : '火车票');
    }
    if (title != null && isTrain && text.contains('退票')) title = '退票费·$title';
    title ??= vendor;

    // ---- 明细附件（滴滴行程单/货拉拉行程报销单/顺丰运单明细）：行程起止、条数 ----
    DateTime? tripFrom, tripTo;
    int? rideCount;
    String? notes;
    if (isDetail && !isTrain) {
      // 1. 滴滴式「行程起止日期：2025-06-20 至 2025-06-20」（原规则保留）
      final rangeRe = RegExp(
        r'行程起止日期[:：]\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})[日]?\s*至\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})',
      );
      final mRange = rangeRe.firstMatch(text);
      if (mRange != null) {
        tripFrom = _dt(
          int.parse(mRange.group(1)!),
          int.parse(mRange.group(2)!),
          int.parse(mRange.group(3)!),
        );
        tripTo = _dt(
          int.parse(mRange.group(4)!),
          int.parse(mRange.group(5)!),
          int.parse(mRange.group(6)!),
        );
      }
      // 2. 无标签起止：`2025-11-03 至 2025-11-03`（货拉拉行程单）
      if (tripFrom == null || tripTo == null) {
        final bareRange = RegExp(
          r'(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})[日]?\s*至\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})',
        );
        final mBare = bareRange.firstMatch(text);
        if (mBare != null) {
          tripFrom = _dt(
            int.parse(mBare.group(1)!),
            int.parse(mBare.group(2)!),
            int.parse(mBare.group(3)!),
          );
          tripTo = _dt(
            int.parse(mBare.group(4)!),
            int.parse(mBare.group(5)!),
            int.parse(mBare.group(6)!),
          );
        }
      }
      // 3. 顺丰运单明细：数据行 `1 SF0284956387768 2025/07/08 ...`
      //    注意用未剔除空格的原始行匹配，行号与运单号之间才有空白
      final sfDates = <DateTime>[];
      var sfCount = 0;
      final sfRowRe = RegExp(r'^(\d+)\s+(SF\d{6,})');
      for (final line in rawLines) {
        final mRow = sfRowRe.firstMatch(line);
        if (mRow == null) continue;
        sfCount++;
        final mDate = RegExp(r'(\d{4})/(\d{1,2})/(\d{1,2})').firstMatch(line);
        if (mDate != null) {
          sfDates.add(
            _dt(
              int.parse(mDate.group(1)!),
              int.parse(mDate.group(2)!),
              int.parse(mDate.group(3)!),
            ),
          );
        }
      }
      // 4. 滴滴「共X笔行程」
      final mCnt = RegExp(r'共(\d+)笔行程').firstMatch(text);
      if (mCnt != null) rideCount = int.parse(mCnt.group(1)!);
      // 5. 货拉拉「共 N 条用车记录」
      final mHll = RegExp(r'共\s*(\d+)\s*条用车记录').firstMatch(text);
      if (mHll != null) rideCount = int.parse(mHll.group(1)!);
      // 6. 行程行统计：含年份日期（日期开头或日期+时间），或 MM-DD+时间 行
      final rideDates = <DateTime>[];
      var mmddRows = 0;
      final yearRowRe = RegExp(r'^(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})');
      final yearTimeRe = RegExp(
        r'(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})\s*\d{1,2}:\d{2}',
      );
      final mmddTimeRe = RegExp(r'\d{1,2}-\d{1,2}\s*\d{1,2}:\d{2}');
      for (final line in lines) {
        final starts = yearRowRe.firstMatch(line);
        if (starts != null) {
          rideDates.add(
            _dt(
              int.parse(starts.group(1)!),
              int.parse(starts.group(2)!),
              int.parse(starts.group(3)!),
            ),
          );
          continue;
        }
        final my = yearTimeRe.firstMatch(line);
        if (my != null) {
          rideDates.add(
            _dt(
              int.parse(my.group(1)!),
              int.parse(my.group(2)!),
              int.parse(my.group(3)!),
            ),
          );
          continue;
        }
        if (mmddTimeRe.hasMatch(line)) mmddRows++;
      }
      rideDates.sort();
      if (rideDates.isNotEmpty) {
        rideCount ??= rideDates.length;
        tripFrom ??= rideDates.first;
        tripTo ??= rideDates.last;
      }
      if (rideCount == null && mmddRows > 0) rideCount = mmddRows;
      if (sfCount > 0) {
        rideCount = sfCount;
        if (sfDates.isNotEmpty) {
          sfDates.sort();
          tripFrom = sfDates.first;
          tripTo = sfDates.last;
        }
        notes = '明细：共 $sfCount 条寄件记录';
      } else if (rideCount != null) {
        notes = mHll != null ? '明细：共 $rideCount 条用车记录' : '明细：共 $rideCount 条记录';
      }
      // 已知明细类型直接覆盖事项名（vendor 兜底值如「公司名称」不适用）
      if (text.contains('顺丰')) {
        title = '顺丰运单明细';
      } else if (text.contains('货拉拉') || text.contains('啦啦')) {
        title = '货拉拉行程单';
      } else if (text.contains('滴滴')) {
        title = '滴滴出行行程单';
      } else {
        title ??= '行程明细';
      }
      // 类别：顺丰/货拉拉 → courier；滴滴 → taxi
      if (text.contains('顺丰') || text.contains('货拉拉') || text.contains('啦啦')) {
        category = ExpenseCategory.courier;
      } else {
        category = ExpenseCategory.taxi;
      }
    } else if (isDidi && !isTrain) {
      // 滴滴发票备注中的行程起止
      final range = RegExp(
        r'行程时间[:：]?\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})[日]?\s*[至~\-]\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})[日]?',
      );
      final mRange = range.firstMatch(text);
      if (mRange != null) {
        tripFrom = _dt(
          int.parse(mRange.group(1)!),
          int.parse(mRange.group(2)!),
          int.parse(mRange.group(3)!),
        );
        tripTo = _dt(
          int.parse(mRange.group(4)!),
          int.parse(mRange.group(5)!),
          int.parse(mRange.group(6)!),
        );
      }
      category = ExpenseCategory.taxi;
    }

    // 费用发生日期：车票=乘车日期，住宿=离店，滴滴=行程结束日，否则=开票日期
    DateTime? expenseDate = invoiceDate;
    if (isTrain && rideDate != null) expenseDate = rideDate;
    if (!isTrain && checkOut != null) expenseDate = checkOut;
    if (!isTrain && !isHotel && tripTo != null) expenseDate = tripTo;

    return ParsedInvoice(
      title: title,
      vendor: vendor,
      amount: amount,
      date: expenseDate,
      invoiceNo: invoiceNo,
      category: category,
      dateFrom: isDetail ? tripFrom : (checkIn ?? tripFrom),
      dateTo: isDetail ? tripTo : (checkOut ?? tripTo),
      fromStation: fromStation,
      toStation: toStation,
      trainNo: trainNo,
      isDidi: isDidi,
      isDetail: isDetail,
      rideCount: rideCount,
      notes: notes,
    );
  }

  /// 是否为「非发票」文档（酒店结账单等），不应作为发票导入
  static bool isNonInvoiceDocument(String fullText) {
    final t = fullText.replaceAll(' ', '').replaceAll('\u00a0', '');
    if (t.contains('结账单') && !t.contains('发票号码') && !t.contains('开票日期')) {
      return true;
    }
    return false;
  }

  /// 判断全文是否像「明细附件」（滴滴行程单/货拉拉行程报销单/顺丰运单明细）。
  /// 区别于备注里提到"行程单"的发票：发票必含「价税合计」或「开票日期」。
  static bool looksLikeDetailSheet(String fullText) {
    final t = fullText.replaceAll(' ', '').replaceAll('\u00a0', '');
    if (t.contains('价税合计') || t.contains('开票日期')) return false;
    if (t.contains('运单明细')) return true;
    if (t.contains('行程单')) return true;
    if (!t.contains('行程')) return false;
    return t.contains('序号') ||
        (t.contains('起点') && t.contains('终点')) ||
        t.contains('里程');
  }

  /// 解析 OCR 识别的纸质票据全文（出租车票/通行费票等）
  static ParsedInvoice parsePaperReceipt(String fullText) {
    final text = fullText.replaceAll(' ', '').replaceAll('\u00a0', '');
    final lines = text
        .split(RegExp(r'[\r\n]+'))
        .map((l) => l.trim())
        .where((l) => l.isNotEmpty)
        .toList();

    double? amount;
    for (final line in lines.reversed) {
      final m = _anyYuan.firstMatch(line);
      if (m != null) {
        amount = _toDouble(m.group(1)!);
        break;
      }
    }
    if (amount == null) {
      final m = RegExp(r'([\d,]+\.\d{2})\s*元').firstMatch(text);
      if (m != null) amount = _toDouble(m.group(1)!);
    }
    // 兜底：无 ¥/元 的纯金额行（如「-160.00」）
    if (amount == null) {
      for (final line in lines) {
        final m = RegExp(r'^-?([\d,]+\.\d{2})$').firstMatch(line);
        if (m != null) {
          amount = _toDouble(m.group(1)!);
          break;
        }
      }
    }

    DateTime? date;
    final dateRe = RegExp(r'(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})');
    for (final line in lines) {
      final m = dateRe.firstMatch(line);
      if (m != null) {
        date = _dt(
          int.parse(m.group(1)!),
          int.parse(m.group(2)!),
          int.parse(m.group(3)!),
        );
        break;
      }
    }

    return ParsedInvoice(
      title: null,
      vendor: null,
      amount: amount,
      date: date,
      invoiceNo: null,
      category: _categoryHint(text),
    );
  }

  /// 解析支付凭证 OCR 文本：提取单号/金额/日期
  ///
  /// 注意：OCR 结果里标签与号码可能换行、数字可能被空格拆开，
  /// 因此在去除空格后的全文上匹配（允许换行在标签与号码之间）。
  static PaymentVoucherInfo parsePaymentVoucher(String fullText) {
    final text = fullText.replaceAll(' ', '').replaceAll('\u00a0', '');
    final lines = text
        .split(RegExp(r'[\r\n]+'))
        .map((l) => l.trim())
        .where((l) => l.isNotEmpty)
        .toList();

    String? no;
    String? noLabel;
    // 标签必须位于 OCR 行首，避免从「商品号」「商品订单号」等字段内部
    // 误命中「单号」或「订单号」。标签字符之间允许换行，以兼容 OCR 拆行。
    final noPatterns = [
      ('交易单号', RegExp(r'(?:^|\n)交易\s*单号[:：]?\s*([A-Za-z0-9\-]{8,64})')),
      ('转账单号', RegExp(r'(?:^|\n)转账\s*单号[:：]?\s*([A-Za-z0-9\-]{8,64})')),
      ('商户单号', RegExp(r'(?:^|\n)商户\s*单号[:：]?\s*([A-Za-z0-9\-]{8,64})')),
      ('流水号', RegExp(r'(?:^|\n)流水\s*号[:：]?\s*([A-Za-z0-9\-]{8,64})')),
      ('订单号', RegExp(r'(?:^|\n)订单\s*号[:：]?\s*([A-Za-z0-9\-]{8,64})')),
      // 兜底：OCR 可能漏掉字段名称，只剩独立的「单号」。
      ('单号', RegExp(r'(?:^|\n)单号[:：]?\s*([A-Za-z0-9\-]{8,64})')),
    ];
    for (final (label, re) in noPatterns) {
      final m = re.firstMatch(text);
      if (m != null) {
        no = m.group(1);
        noLabel = label;
        break;
      }
    }
    // 兜底：无标签时仅采用整张图中唯一的纯长数字行。账单常同时包含
    // 商品编号、交易单号和商户单号，多候选时猜第一个极易产生错误数据。
    if (no == null) {
      const nonPaymentLabels = [
        '商品',
        '商品号',
        '商品编号',
        '商品订单号',
        '产品',
        '产品号',
        '产品编号',
        '商家订单号',
      ];
      final candidates = <String>{};
      for (var i = 0; i < lines.length; i++) {
        final line = lines[i];
        if (!RegExp(r'^\d{16,40}$').hasMatch(line)) continue;
        final previous = i == 0 ? '' : lines[i - 1];
        if (nonPaymentLabels.any(previous.contains)) continue;
        candidates.add(line);
      }
      if (candidates.length == 1) {
        no = candidates.single;
        noLabel = '单号';
      }
    }

    final timeRe = RegExp(r'\d{1,2}:\d{2}(:\d{2})?');
    final moneyRe = RegExp(r'(?:[—－−~-]|一)?\d{1,3}(?:,\d{3})*\.\d{2}');
    // 退款金额常同时出现在「退款记录」与「当前状态」中，取最大值避免重复扣减。
    double? refund;
    for (final line in lines) {
      if (!line.contains('退款')) continue;
      final cleaned = line.replaceAll(timeRe, '');
      for (final m in moneyRe.allMatches(cleaned)) {
        final clean = m.group(0)!.replaceAll(RegExp(r'[^0-9.]'), '');
        final v = double.tryParse(clean);
        if (v != null && v > (refund ?? 0)) refund = v;
      }
    }

    double? amount;
    for (final line in lines.reversed) {
      if (line.contains('退款')) continue;
      final m = _anyYuan.firstMatch(line);
      if (m != null) {
        amount = _toDouble(m.group(1)!);
        break;
      }
    }
    // 账单样式金额：-289.52 / 289.52 / —289.52 / - 289 . 52
    // 允许与相邻文字粘连（OCR 可能把金额与上一行文字并成一行），
    // 先剔除时间戳，再在行内搜索金额 token，取最大者
    if (amount == null) {
      final candidates = <double>[];
      for (final line in lines) {
        if (line.contains('退款')) continue;
        final cleaned = line.replaceAll(timeRe, '');
        for (final m in moneyRe.allMatches(cleaned)) {
          final clean = m.group(0)!.replaceAll(RegExp(r'[^0-9.]'), '');
          final v = double.tryParse(clean);
          if (v != null && v > 0) candidates.add(v);
        }
      }
      if (candidates.isNotEmpty) {
        candidates.sort();
        amount = candidates.last;
      }
    }
    if (amount != null && refund != null && refund > 0) {
      final net = amount - refund;
      amount = double.parse((net < 0 ? 0 : net).toStringAsFixed(2));
    }

    DateTime? date;
    final dateRe = RegExp(r'(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})');
    // 退款账单可能把退款时间排在支付时间之前，优先取支付时间标签对应日期。
    final payTimeLabelRe = RegExp(r'(支付时间|支付日期|付款时间|付款日期|转账时间)');
    for (var i = 0; i < lines.length && date == null; i++) {
      if (!payTimeLabelRe.hasMatch(lines[i])) continue;
      final dateLines = [lines[i], if (i + 1 < lines.length) lines[i + 1]];
      for (final line in dateLines) {
        final m = dateRe.firstMatch(line);
        if (m != null) {
          date = _dt(
            int.parse(m.group(1)!),
            int.parse(m.group(2)!),
            int.parse(m.group(3)!),
          );
          break;
        }
      }
    }
    for (final line in lines) {
      if (date != null) break;
      final m = dateRe.firstMatch(line);
      if (m != null) {
        date = _dt(
          int.parse(m.group(1)!),
          int.parse(m.group(2)!),
          int.parse(m.group(3)!),
        );
        break;
      }
    }

    return PaymentVoucherInfo(
      no: no,
      noLabel: noLabel,
      amount: amount,
      date: date,
    );
  }

  /// 两份解析结果是否一致：金额必须完全相同、日期相同，任一缺失不算冲突
  static bool isConsistent(ParsedInvoice a, ParsedInvoice b) {
    final amountAgree =
        a.amount == null || b.amount == null || a.amount == b.amount;
    final dateAgree = a.date == null || b.date == null || a.date == b.date;
    return amountAgree && dateAgree;
  }

  /// 合并两份结果：a 优先，b 补缺
  static ParsedInvoice merge(ParsedInvoice a, ParsedInvoice b) => ParsedInvoice(
    title: a.title ?? b.title,
    vendor: a.vendor ?? b.vendor,
    amount: a.amount ?? b.amount,
    date: a.date ?? b.date,
    invoiceNo: a.invoiceNo ?? b.invoiceNo,
    category: a.category ?? b.category,
    dateFrom: a.dateFrom ?? b.dateFrom,
    dateTo: a.dateTo ?? b.dateTo,
    fromStation: a.fromStation ?? b.fromStation,
    toStation: a.toStation ?? b.toStation,
    trainNo: a.trainNo ?? b.trainNo,
    isDidi: a.isDidi || b.isDidi,
    isDetail: a.isDetail || b.isDetail,
    rideCount: a.rideCount ?? b.rideCount,
    notes: a.notes ?? b.notes,
  );

  /// 合并中文字符之间的空格（保留中文与数字/字母之间的分隔）
  static String _mergeCjkSpaces(String line) => line.replaceAll(
    RegExp(r'(?<=[\u4e00-\u9fa5])\s+(?=[\u4e00-\u9fa5])'),
    '',
  );

  /// 剥离事项名尾部粘上的计量单位（合并中文空格后单位列会粘连）
  static String _stripUnit(String t) {
    var s = t;
    const multiUnits = ['公里', '千米', '小时', '分钟'];
    for (final m in multiUnits) {
      if (s.endsWith(m)) s = s.substring(0, s.length - m.length);
    }
    const singleUnits = '天间次张项个台辆人位晚时分秒年月日周米升元枚份件';
    while (s.isNotEmpty && singleUnits.contains(s[s.length - 1])) {
      s = s.substring(0, s.length - 1);
    }
    return s.isEmpty ? t : s;
  }

  static ExpenseCategory _categoryHint(String text) {
    if (text.contains('滴滴') ||
        text.contains('出租') ||
        text.contains('网约') ||
        text.contains('通行费') ||
        text.contains('高速') ||
        text.contains('国道')) {
      return ExpenseCategory.taxi;
    }
    if (text.contains('顺丰') ||
        text.contains('快递') ||
        text.contains('物流') ||
        text.contains('邮寄') ||
        text.contains('货运') ||
        text.contains('货拉拉') ||
        text.contains('啦啦') ||
        text.contains('快件') ||
        text.contains('包裹')) {
      return ExpenseCategory.courier;
    }
    if (text.contains('电子客票') ||
        text.contains('铁路') ||
        text.contains('车次') ||
        text.contains('航空') ||
        text.contains('机票') ||
        text.contains('民航') ||
        text.contains('长途') ||
        text.contains('运输') ||
        text.contains('客运')) {
      return ExpenseCategory.transport;
    }
    if (text.contains('住宿') ||
        text.contains('酒店') ||
        text.contains('宾馆') ||
        text.contains('旅馆')) {
      return ExpenseCategory.hotel;
    }
    if (text.contains('餐饮') || text.contains('餐费') || text.contains('食品')) {
      return ExpenseCategory.food;
    }
    return ExpenseCategory.other;
  }

  static DateTime _dt(int y, int m, int d) {
    final mm = m.clamp(1, 12);
    final lastDay = DateTime(y, mm + 1, 0).day;
    return DateTime(y, mm, d.clamp(1, lastDay));
  }

  static int _mm(String? s) => int.parse(s ?? '1');

  static double? _toDouble(String s) => double.tryParse(s.replaceAll(',', ''));
}

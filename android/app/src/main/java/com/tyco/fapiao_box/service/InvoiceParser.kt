package com.tyco.fapiao_box.service

import com.tyco.fapiao_box.model.*
import java.util.Calendar
import java.util.Date
import java.util.regex.Pattern

/** 电子发票/票据文本解析：从 Flutter invoice_parser.dart 逐条规则移植。 */
object InvoiceParser {
    private val uppercaseAmount = Regex("""[零壹贰叁肆伍陆柒捌玖拾佰仟万亿圆元整角分]+\s*[¥￥]\s*([\d,]+\.\d{2})""")
    private val anyYuan = Regex("""[¥￥]\s*([\d,]+\.\d{0,2})""")
    private val dateCn = Regex("""(\d{4})年(\d{1,2})月(\d{1,2})日""")
    private val vendorKeywords = Regex("""酒店|宾馆|饭店|食府|客栈|民宿|旅馆|公司|集团|中心|旅行社|票务""")
    private val skipVendorLines = Regex("""开票|备注|地址|电话|银行|账号|税号|社会信用|购买方|销售方""")

    private fun dt(y: Int, m: Int, d: Int): Date {
        val mm = m.coerceIn(1, 12)
        val cal = Calendar.getInstance().apply { clear(); set(y, mm - 1, 1) }
        val lastDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        cal.set(y, mm - 1, d.coerceIn(1, lastDay))
        return cal.time
    }

    private fun toDouble(s: String): Double? = s.replace(",", "").toDoubleOrNull()

    private fun mergeCjkSpaces(line: String): String =
        Regex("""(?<=[\u4e00-\u9fa5])\s+(?=[\u4e00-\u9fa5])""").replace(line, "")

    private fun stripUnit(t: String): String {
        var s = t
        for (m in listOf("公里", "千米", "小时", "分钟")) if (s.endsWith(m)) s = s.dropLast(m.length)
        val single = "天间次张项个台辆人位晚时分秒年月日周米升元枚份件"
        while (s.isNotEmpty() && single.contains(s.last())) s = s.dropLast(1)
        return if (s.isEmpty()) t else s
    }

    private fun categoryHint(text: String): ExpenseCategory {
        if (listOf("滴滴", "出租", "网约", "通行费", "高速", "国道").any { text.contains(it) }) return ExpenseCategory.taxi
        if (listOf("顺丰", "快递", "物流", "邮寄", "货运", "货拉拉", "啦啦", "快件", "包裹").any { text.contains(it) }) return ExpenseCategory.courier
        if (listOf("电子客票", "铁路", "车次", "航空", "机票", "民航", "长途", "运输", "客运").any { text.contains(it) }) return ExpenseCategory.transport
        if (listOf("住宿", "酒店", "宾馆", "旅馆").any { text.contains(it) }) return ExpenseCategory.hotel
        if (listOf("餐饮", "餐费", "食品").any { text.contains(it) }) return ExpenseCategory.food
        return ExpenseCategory.other
    }

    private fun monthValue(s: String?): Int = s?.toIntOrNull() ?: 1

    private fun addDays(d: Date, days: Int): Date = Date(d.time + days * 86400000L)

    private fun startOfDay(d: Date): Date = Calendar.getInstance().apply {
        time = d; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.time

    fun isNonInvoiceDocument(fullText: String): Boolean {
        val t = fullText.replace(" ", "").replace("\u00a0", "")
        return t.contains("结账单") && !t.contains("发票号码") && !t.contains("开票日期")
    }

    fun looksLikeDetailSheet(fullText: String): Boolean {
        val t = fullText.replace(" ", "").replace("\u00a0", "")
        if (t.contains("价税合计") || t.contains("开票日期")) return false
        if (t.contains("运单明细")) return true
        if (t.contains("行程单")) return true
        if (!t.contains("行程")) return false
        return t.contains("序号") || (t.contains("起点") && t.contains("终点")) || t.contains("里程")
    }

    fun parseEInvoice(fullText: String): ParsedInvoice {
        val rawLines = fullText.split(Regex("""[\r\n]+""")).map { it.trim() }.filter { it.isNotEmpty() }
        val lines = rawLines.map { it.replace(" ", "").replace("\u00a0", "") }
        val cjkLines = rawLines.map { mergeCjkSpaces(it) }
        val text = lines.joinToString("\n")

        val isTrain = text.contains("电子客票") || text.contains("铁路") || text.contains("车次")
        val isDidi = text.contains("滴滴")
        val isCourier = listOf("顺丰", "货拉拉", "啦啦", "快递", "物流").any { text.contains(it) }
        val isDetail = looksLikeDetailSheet(fullText)
        if (isNonInvoiceDocument(fullText)) return ParsedInvoice()

        // 金额
        var amount: Double? = null
        uppercaseAmount.find(text)?.let { amount = toDouble(it.groupValues[1]) }
        if (amount == null) {
            for (m in anyYuan.findAll(text)) {
                val v = toDouble(m.groupValues[1])
                if (v != null && (amount == null || v > amount!!)) amount = v
            }
        }

        // 开票日期
        var invoiceDate: Date? = null
        val inlineDate = Regex("""开票日期[:：]\s*(\d{4})年(\d{1,2})月(\d{1,2})日""").find(text)
        if (inlineDate != null) {
            invoiceDate = dt(inlineDate.groupValues[1].toInt(), inlineDate.groupValues[2].toInt(), inlineDate.groupValues[3].toInt())
        } else {
            for (line in lines) {
                val m = dateCn.find(line)
                if (m != null && line.length <= 20 && !line.contains("：") && !line.contains(":")) {
                    invoiceDate = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                    break
                }
            }
        }
        if (invoiceDate == null) {
            val m2 = Regex("""开票日期[:：](\d{4})(\d{2})(\d{2})""").find(text)
            if (m2 != null) invoiceDate = dt(m2.groupValues[1].toInt(), m2.groupValues[2].toInt(), m2.groupValues[3].toInt())
        }

        // 发票号码
        var invoiceNo: String? = null
        Regex("""发票号码[:：]\s*(\d{8,20})""").find(text)?.let { invoiceNo = it.groupValues[1] }
        if (invoiceNo == null) {
            for (line in lines) if (Regex("""^\d{18,20}${'$'}""").matches(line)) { invoiceNo = line; break }
        }

        // 火车票
        var fromStation: String? = null
        var toStation: String? = null
        var trainNo: String? = null
        var rideDate: Date? = null
        if (isTrain) {
            val route = Regex("""([\u4e00-\u9fa5A-Za-z]{2,10})\s+([GDCZTKL]\d{1,4})\s+([\u4e00-\u9fa5A-Za-z]{2,10})""")
            for (line in cjkLines) {
                val m = route.find(line)
                if (m != null) {
                    fromStation = m.groupValues[1]; trainNo = m.groupValues[2]; toStation = m.groupValues[3]
                    break
                }
            }
            val ride = Regex("""(\d{4})年(\d{1,2})月(\d{1,2})日\s*\d{1,2}:\d{2}开""").find(text)
            if (ride != null) rideDate = dt(ride.groupValues[1].toInt(), ride.groupValues[2].toInt(), ride.groupValues[3].toInt())
            if (fromStation == null || toStation == null) {
                val pairRe = Regex("""([\u4e00-\u9fa5]{2,8})\s+([\u4e00-\u9fa5]{2,8})${'$'}""")
                for (line in rawLines) {
                    val m = pairRe.find(line)
                    if (m != null) { fromStation = m.groupValues[1]; toStation = m.groupValues[2]; break }
                }
            }
            if (trainNo == null) {
                for (line in lines) {
                    val m = Regex("""^([GDCZTKL]\d{1,4})${'$'}""").find(line)
                    if (m != null) { trainNo = m.groupValues[1]; break }
                }
            }
            if (rideDate == null) {
                val m = Regex("""(\d{4})(\d{2})(\d{2})\s*\d{1,2}:\d{2}""").find(text)
                if (m != null) rideDate = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
            }
            if (rideDate == null) {
                for (line in lines) {
                    val m = Regex("""^(\d{4})(\d{2})(\d{2})${'$'}""").find(line)
                    if (m != null) { rideDate = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()); break }
                }
            }
        }

        // 销售方
        var vendor: String? = null
        val nameInlineRe = Regex("""名称[:：]\s*(\S+)""")
        for (line in cjkLines) {
            if (line.contains("购买方")) continue
            val matches = nameInlineRe.findAll(line).toList()
            if (matches.isEmpty()) continue
            val value = matches.last().groupValues[1].trim()
            if (line.contains("销售") || vendorKeywords.containsMatchIn(value)) { vendor = value; break }
        }
        if (vendor == null) {
            for (line in rawLines) {
                if (skipVendorLines.containsMatchIn(line)) continue
                if (line.length > 60) continue
                if (vendor == null && line.contains("铁路")) vendor = "中国铁路"
                if (vendorKeywords.containsMatchIn(line)) {
                    for (token in line.split(Regex("""[\s，,;；]+"""))) {
                        if (vendorKeywords.containsMatchIn(token) && !skipVendorLines.containsMatchIn(token)) vendor = token.trim()
                    }
                }
            }
        }

        // 项目名称
        var title: String? = null
        var category: ExpenseCategory? = null
        val itemRe = Regex("""\*([^*\s]+)\*(\S+)""")
        for (i in cjkLines.indices) {
            val m = itemRe.find(cjkLines[i]) ?: continue
            var t = stripUnit(m.groupValues[2])
            if (t.endsWith("无") && t.length > 2) t = t.dropLast(1)
            if (i + 1 < cjkLines.size) {
                val next = cjkLines[i + 1].trim()
                if (Regex("""^[\u4e00-\u9fa5]{1,6}${'$'}""").matches(next)) t = stripUnit(t + next)
            }
            title = t
            category = categoryHint(m.groupValues[1] + title)
            break
        }

        // 住宿
        var checkIn: Date? = null
        var checkOut: Date? = null
        val isHotel = category == ExpenseCategory.hotel || text.contains("住宿")
        if (isHotel && !isTrain) {
            val inOutRe = Regex("""(\d{4})[年.](?:0?(\d{1,2})|(\d{1,2}))[月.](\d{1,2})[日]?入住[，,；;]?(\d{4})[年.](?:0?(\d{1,2})|(\d{1,2}))[月.](\d{1,2})[日]?离店""")
            inOutRe.find(text)?.let { m ->
                checkIn = dt(m.groupValues[1].toInt(), monthValue(m.groups[2]?.value ?: m.groups[3]?.value), m.groupValues[4].toInt())
                checkOut = dt(m.groupValues[5].toInt(), monthValue(m.groups[6]?.value ?: m.groups[7]?.value), m.groupValues[8].toInt())
            }
            if (checkIn == null || checkOut == null) {
                val compact = text.replace(Regex("""\s+"""), "")
                val m = Regex("""入住(?:日期|时间)[:：](\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})日?离店(?:日期|时间)[:：](\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})""").find(compact)
                if (m != null) {
                    checkIn = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                    checkOut = dt(m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt())
                }
                if (checkIn == null || checkOut == null) {
                    val mIn = Regex("""入住(?:日期|时间)[:：](\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})日?""").find(compact)
                    val mOut = Regex("""离店(?:日期|时间)[:：](\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})日?""").find(compact)
                    if (checkIn == null && mIn != null) checkIn = dt(mIn.groupValues[1].toInt(), mIn.groupValues[2].toInt(), mIn.groupValues[3].toInt())
                    if (checkOut == null && mOut != null) checkOut = dt(mOut.groupValues[1].toInt(), mOut.groupValues[2].toInt(), mOut.groupValues[3].toInt())
                }
            }
            if (checkIn == null || checkOut == null) {
                val mOrder = Regex("""订单日期[:：]?\s*(\d{1,2})-(\d{1,2})至(\d{1,2})-(\d{1,2})""").find(text)
                if (mOrder != null) {
                    val inM = mOrder.groupValues[1].toInt(); val inD = mOrder.groupValues[2].toInt()
                    val outM = mOrder.groupValues[3].toInt(); val outD = mOrder.groupValues[4].toInt()
                    val year = invoiceDate?.let { Calendar.getInstance().apply { time = it }.get(Calendar.YEAR) } ?: Calendar.getInstance().get(Calendar.YEAR)
                    checkIn = dt(year, inM, inD)
                    checkOut = dt(year, outM, outD)
                    if (checkOut!!.before(checkIn!!)) {
                        val cal = Calendar.getInstance().apply { clear(); set(year, inM, 1) }
                        val lastDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
                        checkOut = dt(year, inM + 1, if (outD > lastDay) lastDay else outD)
                    }
                }
            }
            if (checkIn == null || checkOut == null) {
                var nights = 0
                val spaced = fullText.replace(Regex("""\s+"""), " ").replace("\u00a0", " ")
                Regex("""共\s*(\d+)\s*天""").find(spaced)?.let { nights = it.groupValues[1].toInt() }
                Regex("""\*生产生活服务\*住宿\S*\s+天\s+(\d+)""").find(spaced)?.let { nights = it.groupValues[1].toInt() }
                if (nights == 0) Regex("""\*生产生活服务\*住宿\S*\s+(\d+)\s+[\d.]+""").find(spaced)?.let { nights = it.groupValues[1].toInt() }
                if (nights > 0 && invoiceDate != null) {
                    checkOut = invoiceDate
                    checkIn = addDays(invoiceDate!!, -nights)
                }
            }
        }

        if (amount == null && isTrain) {
            Regex("""(?:票价|退票费)[:：]?\s*([\d,]+\.\d{2})""").find(text)?.let { amount = toDouble(it.groupValues[1]) }
        }
        if (category == null) category = categoryHint(text)
        if (isCourier && !isTrain && !isDidi) category = ExpenseCategory.courier
        if (title == null && isTrain) {
            title = if (fromStation != null && toStation != null) "$fromStation-$toStation" else if (text.contains("退票")) "退票费" else "火车票"
        }
        if (title != null && isTrain && text.contains("退票")) title = "退票费·$title"
        if (title == null) title = vendor

        // 明细附件
        var tripFrom: Date? = null
        var tripTo: Date? = null
        var rideCount: Int? = null
        var notes: String? = null
        if (isDetail && !isTrain) {
            val rangeRe = Regex("""行程起止日期[:：]\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})[日]?\s*至\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})""")
            rangeRe.find(text)?.let { m ->
                tripFrom = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                tripTo = dt(m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt())
            }
            if (tripFrom == null || tripTo == null) {
                val bareRange = Regex("""(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})[日]?\s*至\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})""")
                bareRange.find(text)?.let { m ->
                    tripFrom = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                    tripTo = dt(m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt())
                }
            }
            val sfDates = mutableListOf<Date>()
            var sfCount = 0
            val sfRowRe = Regex("""^(\d+)\s+(SF\d{6,})""")
            for (line in rawLines) {
                val mRow = sfRowRe.find(line) ?: continue
                sfCount++
                Regex("""(\d{4})/(\d{1,2})/(\d{1,2})""").find(line)?.let { mDate ->
                    sfDates.add(dt(mDate.groupValues[1].toInt(), mDate.groupValues[2].toInt(), mDate.groupValues[3].toInt()))
                }
            }
            Regex("""共(\d+)笔行程""").find(text)?.let { rideCount = it.groupValues[1].toInt() }
            val mHll = Regex("""共\s*(\d+)\s*条用车记录""").find(text)
            if (mHll != null) rideCount = mHll.groupValues[1].toInt()
            val rideDates = mutableListOf<Date>()
            var mmddRows = 0
            val yearRowRe = Regex("""^(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})""")
            val yearTimeRe = Regex("""(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})\s*\d{1,2}:\d{2}""")
            val mmddTimeRe = Regex("""\d{1,2}-\d{1,2}\s*\d{1,2}:\d{2}""")
            for (line in lines) {
                val starts = yearRowRe.find(line)
                if (starts != null) {
                    rideDates.add(dt(starts.groupValues[1].toInt(), starts.groupValues[2].toInt(), starts.groupValues[3].toInt())); continue
                }
                val my = yearTimeRe.find(line)
                if (my != null) {
                    rideDates.add(dt(my.groupValues[1].toInt(), my.groupValues[2].toInt(), my.groupValues[3].toInt())); continue
                }
                if (mmddTimeRe.containsMatchIn(line)) mmddRows++
            }
            rideDates.sortBy { it.time }
            if (rideDates.isNotEmpty()) {
                if (rideCount == null) rideCount = rideDates.size
                if (tripFrom == null) tripFrom = rideDates.first()
                if (tripTo == null) tripTo = rideDates.last()
            }
            if (rideCount == null && mmddRows > 0) rideCount = mmddRows
            if (sfCount > 0) {
                rideCount = sfCount
                if (sfDates.isNotEmpty()) { sfDates.sortBy { it.time }; tripFrom = sfDates.first(); tripTo = sfDates.last() }
                notes = "明细：共 $sfCount 条寄件记录"
            } else if (rideCount != null) {
                notes = if (mHll != null) "明细：共 $rideCount 条用车记录" else "明细：共 $rideCount 条记录"
            }
            title = when {
                text.contains("顺丰") -> "顺丰运单明细"
                text.contains("货拉拉") || text.contains("啦啦") -> "货拉拉行程单"
                text.contains("滴滴") -> "滴滴出行行程单"
                else -> title ?: "行程明细"
            }
            category = if (listOf("顺丰", "货拉拉", "啦啦").any { text.contains(it) }) ExpenseCategory.courier else ExpenseCategory.taxi
        } else if (isDidi && !isTrain) {
            val mRange = Regex("""行程时间[:：]?\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})[日]?\s*[至~\-]\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})[日]?""").find(text)
            if (mRange != null) {
                tripFrom = dt(mRange.groupValues[1].toInt(), mRange.groupValues[2].toInt(), mRange.groupValues[3].toInt())
                tripTo = dt(mRange.groupValues[4].toInt(), mRange.groupValues[5].toInt(), mRange.groupValues[6].toInt())
            }
            category = ExpenseCategory.taxi
        }

        var expenseDate: Date? = invoiceDate
        if (isTrain && rideDate != null) expenseDate = rideDate
        if (!isTrain && checkOut != null) expenseDate = checkOut
        if (!isTrain && !isHotel && tripTo != null) expenseDate = tripTo

        return ParsedInvoice(
            title = title, vendor = vendor, amount = amount, date = expenseDate,
            invoiceNo = invoiceNo, category = category,
            dateFrom = if (isDetail) tripFrom else (checkIn ?: tripFrom),
            dateTo = if (isDetail) tripTo else (checkOut ?: tripTo),
            fromStation = fromStation, toStation = toStation, notes = notes,
            isDidi = isDidi, trainNo = trainNo, isDetail = isDetail, rideCount = rideCount
        )
    }

    fun parsePaperReceipt(fullText: String): ParsedInvoice {
        val text = fullText.replace(" ", "").replace("\u00a0", "")
        val lines = text.split(Regex("""[\r\n]+""")).map { it.trim() }.filter { it.isNotEmpty() }
        var amount: Double? = null
        for (line in lines.asReversed()) {
            val m = anyYuan.find(line)
            if (m != null) { amount = toDouble(m.groupValues[1]); break }
        }
        if (amount == null) {
            Regex("""([\d,]+\.\d{2})\s*元""").find(text)?.let { amount = toDouble(it.groupValues[1]) }
        }
        if (amount == null) {
            for (line in lines) {
                val m = Regex("""^-?([\d,]+\.\d{2})${'$'}""").find(line)
                if (m != null) { amount = toDouble(m.groupValues[1]); break }
            }
        }
        var date: Date? = null
        val dateRe = Regex("""(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})""")
        for (line in lines) {
            val m = dateRe.find(line)
            if (m != null) { date = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()); break }
        }
        return ParsedInvoice(amount = amount, date = date, category = categoryHint(text))
    }

    fun parsePaymentVoucher(fullText: String): PaymentVoucherInfo {
        val text = fullText.replace(" ", "").replace("\u00a0", "")
        val lines = text.split(Regex("""[\r\n]+""")).map { it.trim() }.filter { it.isNotEmpty() }
        var no: String? = null
        var noLabel: String? = null
        val noPatterns = listOf(
            "交易单号" to Regex("""(?:^|\n)交易\s*单号[:：]?\s*([A-Za-z0-9\-]{8,64})"""),
            "转账单号" to Regex("""(?:^|\n)转账\s*单号[:：]?\s*([A-Za-z0-9\-]{8,64})"""),
            "商户单号" to Regex("""(?:^|\n)商户\s*单号[:：]?\s*([A-Za-z0-9\-]{8,64})"""),
            "流水号" to Regex("""(?:^|\n)流水\s*号[:：]?\s*([A-Za-z0-9\-]{8,64})"""),
            "订单号" to Regex("""(?:^|\n)订单\s*号[:：]?\s*([A-Za-z0-9\-]{8,64})"""),
            "单号" to Regex("""(?:^|\n)单号[:：]?\s*([A-Za-z0-9\-]{8,64})""")
        )
        for ((label, re) in noPatterns) {
            val m = re.find(text)
            if (m != null) { no = m.groupValues[1]; noLabel = label; break }
        }
        if (no == null) {
            val nonPaymentLabels = listOf("商品", "商品号", "商品编号", "商品订单号", "产品", "产品号", "产品编号", "商家订单号")
            val candidates = mutableSetOf<String>()
            for (i in lines.indices) {
                val line = lines[i]
                if (!Regex("""^\d{16,40}${'$'}""").matches(line)) continue
                val previous = if (i == 0) "" else lines[i - 1]
                if (nonPaymentLabels.any { previous.contains(it) }) continue
                candidates.add(line)
            }
            if (candidates.size == 1) { no = candidates.first(); noLabel = "单号" }
        }

        val timeRe = Regex("""\d{1,2}:\d{2}(:\d{2})?""")
        val moneyRe = Regex("""(?:[—－−~-]|一)?\d{1,3}(?:,\d{3})*\.\d{2}""")
        var refund: Double? = null
        for (line in lines) {
            if (!line.contains("退款")) continue
            val cleaned = timeRe.replace(line, "")
            for (m in moneyRe.findAll(cleaned)) {
                val clean = m.value.replace(Regex("""[^0-9.]"""), "")
                val v = clean.toDoubleOrNull()
                if (v != null && v > (refund ?: 0.0)) refund = v
            }
        }
        var amount: Double? = null
        for (line in lines.asReversed()) {
            if (line.contains("退款")) continue
            val m = anyYuan.find(line)
            if (m != null) { amount = toDouble(m.groupValues[1]); break }
        }
        if (amount == null) {
            val candidates = mutableListOf<Double>()
            for (line in lines) {
                if (line.contains("退款")) continue
                val cleaned = timeRe.replace(line, "")
                for (m in moneyRe.findAll(cleaned)) {
                    val clean = m.value.replace(Regex("""[^0-9.]"""), "")
                    val v = clean.toDoubleOrNull()
                    if (v != null && v > 0) candidates.add(v)
                }
            }
            if (candidates.isNotEmpty()) amount = candidates.maxOrNull()
        }
        if (amount != null && refund != null && refund!! > 0) {
            val net = amount!! - refund!!
            amount = String.format(java.util.Locale.US, "%.2f", if (net < 0) 0.0 else net).toDouble()
        }

        var date: Date? = null
        val dateRe = Regex("""(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})""")
        val payTimeLabelRe = Regex("""(支付时间|支付日期|付款时间|付款日期|转账时间)""")
        var i = 0
        while (i < lines.size && date == null) {
            if (payTimeLabelRe.containsMatchIn(lines[i])) {
                val dateLines = listOfNotNull(lines[i], lines.getOrNull(i + 1))
                for (line in dateLines) {
                    val m = dateRe.find(line)
                    if (m != null) { date = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()); break }
                }
            }
            i++
        }
        for (line in lines) {
            if (date != null) break
            val m = dateRe.find(line)
            if (m != null) { date = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()); break }
        }
        return PaymentVoucherInfo(no = no, noLabel = noLabel, amount = amount, date = date)
    }

    fun isConsistent(a: ParsedInvoice, b: ParsedInvoice): Boolean {
        val amountAgree = a.amount == null || b.amount == null || a.amount == b.amount
        val dateAgree = a.date == null || b.date == null || a.date == b.date
        return amountAgree && dateAgree
    }

    fun merge(a: ParsedInvoice, b: ParsedInvoice): ParsedInvoice = ParsedInvoice(
        title = a.title ?: b.title, vendor = a.vendor ?: b.vendor, amount = a.amount ?: b.amount,
        date = a.date ?: b.date, invoiceNo = a.invoiceNo ?: b.invoiceNo, category = a.category ?: b.category,
        dateFrom = a.dateFrom ?: b.dateFrom, dateTo = a.dateTo ?: b.dateTo,
        fromStation = a.fromStation ?: b.fromStation, toStation = a.toStation ?: b.toStation,
        trainNo = a.trainNo ?: b.trainNo, isDidi = a.isDidi || b.isDidi, isDetail = a.isDetail || b.isDetail,
        rideCount = a.rideCount ?: b.rideCount, notes = a.notes ?: b.notes
    )
}
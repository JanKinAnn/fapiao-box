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

    private val refundFeeKeywords = listOf(
        "退票服务费", "退票服务", "退票手续费", "退票费", "订票退票服务费", "订票服务费", "订票服务",
        "订票手续费", "订票费", "订退票"
    )
    private val luggageKeywords = listOf(
        "行李托运费", "行李托运", "托运行李", "行李费", "逾重行李", "超重行李"
    )

    private fun refundFeeCategory(text: String): ExpenseCategory? = when {
        luggageKeywords.any { text.contains(it) } -> ExpenseCategory.luggage
        refundFeeKeywords.any { text.contains(it) } -> ExpenseCategory.refundFee
        else -> null
    }

    private fun categoryHint(text: String): ExpenseCategory {
        refundFeeCategory(text)?.let { return it }
        if (listOf("滴滴", "出租", "网约", "通行费", "高速", "国道").any { text.contains(it) }) return ExpenseCategory.taxi
        if (listOf("顺丰", "快递", "物流", "邮寄", "货运", "货拉拉", "啦啦", "快件", "包裹").any { text.contains(it) }) return ExpenseCategory.courier
        if (listOf("航空运输", "航空电子客票", "民航", "航班", "机票", "航空").any { text.contains(it) }) return ExpenseCategory.flight
        if (listOf("电子客票", "铁路", "车次", "火车", "高铁", "动车", "长途", "客运", "汽车票", "公路").any { text.contains(it) }) return ExpenseCategory.ticket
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

    fun parseEInvoice(fullText: String): ParsedInvoice = parseInvoiceCore(fullText, fromPaper = false)

    /** 票据上明确写出的开票日期/开票时间（允许冒号后换行、年月日或 -/. 分隔）。 */
    private fun labeledInvoiceDate(fullText: String): Date? {
        val compact = fullText.replace(Regex("""[ \t\u00a0]+"""), "")
        Regex("""开票(?:日期|时间)[:：]?\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})日?""").find(compact)?.let { m ->
            return dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
        Regex("""开票(?:日期|时间)[:：]?\s*(\d{4})(\d{2})(\d{2})""").find(compact)?.let { m ->
            return dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
        return null
    }

    private fun parseInvoiceCore(fullText: String, fromPaper: Boolean): ParsedInvoice {
        val rawLines = fullText.split(Regex("""[\r\n]+""")).map { it.trim() }.filter { it.isNotEmpty() }
        val lines = rawLines.map { it.replace(" ", "").replace("\u00a0", "") }
        val cjkLines = rawLines.map { mergeCjkSpaces(it) }
        val text = lines.joinToString("\n")

        val isFlight = listOf("航空运输电子客票", "航空电子客票", "民航", "航班", "机票", "航空").any { text.contains(it) }
        val isTrain = !isFlight && (text.contains("电子客票") || text.contains("铁路") || text.contains("车次"))
        val isDidi = text.contains("滴滴")
        val isCourier = listOf("顺丰", "货拉拉", "啦啦", "快递", "物流").any { text.contains(it) }
        val isDetail = !fromPaper && looksLikeDetailSheet(fullText) && !isFlight
        if (!fromPaper && isNonInvoiceDocument(fullText)) return ParsedInvoice()

        // 金额
        var amount: Double? = null
        uppercaseAmount.find(text)?.let { amount = toDouble(it.groupValues[1]) }
        if (amount == null) {
            for (m in anyYuan.findAll(text)) {
                val v = toDouble(m.groupValues[1])
                if (v != null && (amount == null || v > amount!!)) amount = v
            }
        }

        // 开票日期：优先显式的「开票日期 / 开票时间」标签；电子发票兼容标签换行后紧跟短日期行。
        // 纸质票据没有明确标签时保持为空，不猜测。
        var invoiceDate: Date? = labeledInvoiceDate(fullText)
        if (invoiceDate == null && !fromPaper) {
            for (line in lines) {
                val m = dateCn.find(line)
                if (m != null && line.length <= 20 && !line.contains("：") && !line.contains(":")) {
                    invoiceDate = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                    break
                }
            }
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
        var travelFrom: Date? = null
        var travelTo: Date? = null
        if (isTrain) {
            fun cleanStation(raw: String?): String? {
                val s = raw?.trim().orEmpty().replace(Regex("""\s+"""), "")
                if (s.length !in 2..10) return null
                if (!Regex("""^[\u4e00-\u9fa5]+$""").matches(s)) return null
                if (s.count { it == '站' } > 1) return null
                val blocked = setOf(
                    "出发站", "到达站", "始发站", "终到站", "购买方", "销售方", "开票方",
                    "电子客票", "中国铁路", "发票号码", "开票日期", "乘车日期", "车次",
                    "二等座", "一等座", "商务座", "无座", "硬座", "硬卧", "软卧",
                    "票价", "退票费", "全国统一", "发票监制"
                )
                if (s in blocked || s.endsWith("名称") || s.endsWith("日期") ||
                    s.endsWith("号码") || s.contains("铁路") || s.contains("发票")
                ) return null
                return s
            }
            fun setRoute(from: String?, to: String?, train: String?): Boolean {
                val f = cleanStation(from)
                val t = cleanStation(to)
                if (f == null || t == null || f == t) return false
                fromStation = f
                toStation = t
                if (!train.isNullOrBlank()) trainNo = train.trim()
                return true
            }

            // 带标签的版面：出发站：太原南站 / 到达站：西安北站
            Regex("""(?:出发站|始发站)[:：]?\s*([\u4e00-\u9fa5]{2,10}站)""")
                .find(rawLines.joinToString("\n"))?.let { cleanStation(it.groupValues[1])?.let { s -> fromStation = s } }
            Regex("""(?:到达站|终到站)[:：]?\s*([\u4e00-\u9fa5]{2,10}站)""")
                .find(rawLines.joinToString("\n"))?.let { cleanStation(it.groupValues[1])?.let { s -> toStation = s } }
            if (fromStation == null) {
                Regex("""(?:出发站|始发站)[:：]?\s+([\u4e00-\u9fa5]{2,10})(?=\s|$|[，,;；|])""")
                    .find(rawLines.joinToString("\n"))?.let { cleanStation(it.groupValues[1])?.let { s -> fromStation = s } }
            }
            if (toStation == null) {
                Regex("""(?:到达站|终到站)[:：]?\s+([\u4e00-\u9fa5]{2,10})(?=\s|$|[，,;；|])""")
                    .find(rawLines.joinToString("\n"))?.let { cleanStation(it.groupValues[1])?.let { s -> toStation = s } }
            }

            // 常见铁路电子客票版面：
            //   1. 旧版/部分 OCR：出发站 车次 到达站
            //   2. 铁路电子客票 PDF：出发站 到达站+车次（如「太原南站 西安北站D1043」）
            //   3. 站名对一行：出发站 到达站
            val routeRules = listOf(
                Regex("""^([\u4e00-\u9fa5]{2,10}站)\s*([\u4e00-\u9fa5]{2,10}站)\s*([GDCZTKL]\d{1,4})(?!\d)""") to intArrayOf(1, 2, 3),
                Regex("""^([\u4e00-\u9fa5]{2,10})\s+([\u4e00-\u9fa5]{2,10})\s*([GDCZTKL]\d{1,4})(?!\d)""") to intArrayOf(1, 2, 3),
                Regex("""^([\u4e00-\u9fa5]{2,10}站?)\s*([GDCZTKL]\d{1,4})\s*([\u4e00-\u9fa5]{2,10}站?)""") to intArrayOf(1, 3, 2)
            )
            var routeFound = false
            for (line in (rawLines + cjkLines + lines).distinct()) {
                for ((re, groups) in routeRules) {
                    val m = re.find(line) ?: continue
                    if (setRoute(m.groupValues[groups[0]], m.groupValues[groups[1]], m.groupValues[groups[2]])) {
                        routeFound = true
                        break
                    }
                }
                if (routeFound) break
            }
            // 站名分行：西安北站 / 成都东站 / G1234
            if (!routeFound) {
                val stationOnly = rawLines.mapNotNull { line ->
                    val s = cleanStation(line)
                    if (s != null && s.endsWith("站")) s else null
                }.distinct()
                if (stationOnly.size >= 2) setRoute(stationOnly[0], stationOnly[1], null)
            }
            // 站名对一行（马兰 哈密）+ 车次独立一行（C996）
            if (!routeFound && (fromStation == null || toStation == null)) {
                val pairRe = Regex("""^([\u4e00-\u9fa5]{2,8}站?)\s+([\u4e00-\u9fa5]{2,8}站?)${'$'}""")
                for (line in rawLines) {
                    val m = pairRe.find(line) ?: continue
                    if (setRoute(m.groupValues[1], m.groupValues[2], null)) break
                }
            }
            if (trainNo == null) {
                Regex("""车次[:：]?\s*([GDCZTKL]\d{1,4})(?!\d)""").find(text)?.let { trainNo = it.groupValues[1] }
            }
            if (trainNo == null) {
                for (line in lines) {
                    val m = Regex("""^([GDCZTKL]\d{1,4})${'$'}""").find(line)
                    if (m != null) { trainNo = m.groupValues[1]; break }
                }
            }
            val ride = Regex("""(\d{4})年(\d{1,2})月(\d{1,2})日\s*\d{1,2}:\d{2}开""").find(text)
            if (ride != null) rideDate = dt(ride.groupValues[1].toInt(), ride.groupValues[2].toInt(), ride.groupValues[3].toInt())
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
            // 到达日期：部分票据/OCR 会给出「到达日期」「次日 06:00 到」或带时间的到达日；
            // 标准铁路电子客票只印出发日期，此时按当天到达处理，用户仍可在费用里调整到达日期。
            var arrivalDate: Date? = null
            val rideYear = rideDate?.let { Calendar.getInstance().apply { time = it }.get(Calendar.YEAR) }
            val explicitArrival = Regex("""(?:到达|到站)(?:日期|时间)?[:：]?\s*(?:(\d{4})[年\-/.]\s*)?(\d{1,2})[月\-/.](\d{1,2})日?""").find(text)
            if (explicitArrival != null) {
                val y = explicitArrival.groups[1]?.value?.toIntOrNull() ?: rideYear ?: Calendar.getInstance().get(Calendar.YEAR)
                arrivalDate = dt(y, explicitArrival.groupValues[2].toInt(), explicitArrival.groupValues[3].toInt())
            }
            if (arrivalDate == null) {
                val arrExplicitDay = Regex("""(?:(\d{4})年)?(\d{1,2})月(\d{1,2})日(?:次日)?\s*\d{1,2}[:：]\d{2}\s*到""").find(text)
                if (arrExplicitDay != null) {
                    val y = arrExplicitDay.groups[1]?.value?.toIntOrNull() ?: rideYear ?: Calendar.getInstance().get(Calendar.YEAR)
                    arrivalDate = dt(y, arrExplicitDay.groupValues[2].toInt(), arrExplicitDay.groupValues[3].toInt())
                }
            }
            if (arrivalDate == null && rideDate != null) {
                if (Regex("""次日\s*\d{1,2}[:：]\d{2}\s*到""").containsMatchIn(text)) {
                    arrivalDate = addDays(rideDate!!, 1)
                } else {
                    val depClock = Regex("""(\d{1,2})[:：](\d{2})\s*开""").find(text)
                    val arrClock = Regex("""(\d{1,2})[:：](\d{2})\s*到""").find(text)
                    if (depClock != null && arrClock != null) {
                        val depMin = depClock.groupValues[1].toInt() * 60 + depClock.groupValues[2].toInt()
                        val arrMin = arrClock.groupValues[1].toInt() * 60 + arrClock.groupValues[2].toInt()
                        if (arrMin < depMin) arrivalDate = addDays(rideDate!!, 1)
                    }
                }
            }
            travelFrom = rideDate
            travelTo = arrivalDate ?: rideDate
        }

        // 飞机票 / 航空运输电子客票行程单：出发日期、到达日期、行程起止区间
        if (isFlight) {
            fun ymdDate(m: MatchResult, y: Int = 1, mo: Int = 2, d: Int = 3): Date =
                dt(m.groupValues[y].toInt(), m.groupValues[mo].toInt(), m.groupValues[d].toInt())
            val flightRange = Regex("""(?:行程日期|行程时间|出发日期|乘机日期|航班日期)[:：]?\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})日?\s*(?:至|到|~|—|-)\s*(\d{4})[年\-/.]?(\d{1,2})[月\-/.]?(\d{1,2})""").find(text)
            if (flightRange != null) {
                travelFrom = dt(flightRange.groupValues[1].toInt(), flightRange.groupValues[2].toInt(), flightRange.groupValues[3].toInt())
                travelTo = dt(flightRange.groupValues[4].toInt(), flightRange.groupValues[5].toInt(), flightRange.groupValues[6].toInt())
            }
            if (travelFrom == null) {
                val dep = Regex("""(?:出发|起飞|乘机|航班|行程)(?:日期|时间)?[:：]?\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})""").find(text)
                if (dep != null) travelFrom = ymdDate(dep)
            }
            if (travelFrom == null) {
                val ymdRe = Regex("""(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})日?""")
                val dates = mutableListOf<Date>()
                for (line in rawLines) {
                    val cl = line.replace(" ", "")
                    if (cl.contains("开票") || cl.contains("填开")) continue
                    val hasTime = Regex("""\d{1,2}[:：]\d{2}""").containsMatchIn(cl)
                    val hasFlightNo = Regex("""[A-Z]{2}\d{3,4}""").containsMatchIn(cl)
                    for (m in ymdRe.findAll(cl)) {
                        if (hasTime || hasFlightNo || cl.contains("航班") || cl.contains("日期")) {
                            dates.add(dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()))
                        }
                    }
                }
                if (dates.isEmpty()) {
                    for (m in ymdRe.findAll(text)) {
                        val before = text.substring(maxOf(0, m.range.first - 12), m.range.first)
                        if (before.contains("开票") || before.contains("填开")) continue
                        dates.add(dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()))
                    }
                }
                dates.sortBy { it.time }
                if (dates.isNotEmpty()) {
                    travelFrom = dates.first()
                    if (travelTo == null) travelTo = if (dates.size > 1) dates.last() else null
                }
            }
            val arr = Regex("""(?:到达|抵达|返回|降落)(?:日期|时间)?[:：]?\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})""").find(text)
            if (arr != null) travelTo = ymdDate(arr)
            if (travelFrom != null && travelTo == null) {
                travelTo = if (Regex("""次日\s*\d{1,2}[:：]\d{2}""").containsMatchIn(text)) addDays(travelFrom!!, 1) else travelFrom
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

        // 住宿：入住/离店日期（兼容备注栏多种格式、时间、标点、日期在前/标签在前、缺年份、跨年、共 N 天兜底）
        var checkIn: Date? = null
        var checkOut: Date? = null
        var hotelDateGuessed = false
        val isHotel = category == ExpenseCategory.hotel || text.contains("住宿")
        if (isHotel && !isTrain && !isFlight) {
            // 先去掉时间 HH:mm[:ss]（含可选的上午/下午等前缀），避免时间夹在日期与标签之间打断匹配。
            val compact = text.replace(Regex("""\s+"""), "")
                .replace(Regex("""(?:(?:上午|下午|凌晨|晚上|中午)?\d{1,2}[:：]\d{2}(?:[:：]\d{2})?)"""), "")
            val invYear = invoiceDate?.let { Calendar.getInstance().apply { time = it }.get(Calendar.YEAR) } ?: Calendar.getInstance().get(Calendar.YEAR)
            val sep = """[，,;；。、:：\-的]*"""
            // 兼容 PDF 换行把「2026-07-25」抽成「2026-0725」的情况（月日间分隔符缺失）
            val ymd = """(\d{4})\s*[年\-/.]\s*(\d{1,2})\s*(?:[月\-/.]\s*)?(\d{1,2})\s*日?"""
            val md = """(?<![0-9年])(\d{1,2})\s*[月\-/.]\s*(\d{1,2})\s*日?"""
            var inHadYear = true
            var outHadYear = true
            fun ymdDate(m: MatchResult, base: Int): Date =
                dt(m.groupValues[base].toInt(), m.groupValues[base + 1].toInt(), m.groupValues[base + 2].toInt())
            fun mdDate(m: MatchResult, base: Int): Date =
                dt(invYear, m.groupValues[base].toInt(), m.groupValues[base + 1].toInt())
            fun validPair(from: Date?, to: Date?) = from != null && to != null && !to.before(from)
            fun clearIfInvalid() {
                if (!validPair(checkIn, checkOut)) { checkIn = null; checkOut = null }
            }

            // 1. 标签在前的完整区间：入住...日期...离店...日期（时间已剥离，允许标点/冒号分隔）
            Regex("""入住(?:日期|时间|日)?[:：]?$sep$ymd$sep(?:离店|退房)(?:日期|时间|日)?[:：]?$sep$ymd""").find(compact)?.let { m ->
                checkIn = ymdDate(m, 1); checkOut = ymdDate(m, 4)
                inHadYear = true; outHadYear = true
            }
            // 2. 日期在前的完整区间：2026年6月12日入住；2026年6月13离店
            if (!validPair(checkIn, checkOut)) {
                checkIn = null; checkOut = null
                Regex("""$ymd$sep(?:入住|入店)$sep$ymd$sep(?:离店|退房)""").find(compact)?.let { m ->
                    checkIn = ymdDate(m, 1); checkOut = ymdDate(m, 4)
                    inHadYear = true; outHadYear = true
                }
            }
            // 3. 分离的入住日期（标签在前或日期在前）；避免把紧跟「离店/退房」的日期误当入住日
            if (checkIn == null) {
                Regex("""入住(?:日期|时间|日)?[:：]?$sep$ymd(?![0-9日]{0,3}$sep(?:离店|退房))""").find(compact)?.let { m ->
                    checkIn = ymdDate(m, 1); inHadYear = true
                }
            }
            if (checkIn == null) {
                Regex("""$ymd$sep(?:入住|入店)""").find(compact)?.let { m ->
                    checkIn = ymdDate(m, 1); inHadYear = true
                }
            }
            // 4. 分离的离店日期（标签在前或日期在前）
            if (checkOut == null) {
                Regex("""(?:离店|退房)(?:日期|时间|日)?[:：]?$sep$ymd(?![0-9日]{0,3}$sep(?:入住|入店))""").find(compact)?.let { m ->
                    checkOut = ymdDate(m, 1); outHadYear = true
                }
            }
            if (checkOut == null) {
                Regex("""$ymd$sep(?:离店|退房)""").find(compact)?.let { m ->
                    checkOut = ymdDate(m, 1); outHadYear = true
                }
            }
            // 5. 无标签区间：住宿日期：2026-10-11 至 2026-10-12 / 裸日期区间
            if (checkIn == null || checkOut == null) {
                val range = Regex("""(?:住宿|入住)(?:日期|时间)?[:：]?$sep$ymd$sep(?:至|到|~|—|-)$sep$ymd""").find(compact)
                    ?: Regex("""$ymd$sep(?:至|到|~|—)$sep$ymd""").find(compact)
                if (range != null) {
                    checkIn = ymdDate(range, 1); checkOut = ymdDate(range, 4)
                    inHadYear = true; outHadYear = true
                }
            }
            // 6. 只写月日（年份取开票日期；可能日期在前或标签在前）
            val mdPair = """(\d{1,2})\s*[月\-/.]\s*(\d{1,2})\s*日?"""
            Regex("""入住(?:日期|时间|日)?[:：]?$sep$mdPair$sep(?:离店|退房)(?:日期|时间|日)?[:：]?$sep$mdPair""").find(compact)?.let { m ->
                checkIn = dt(invYear, m.groupValues[1].toInt(), m.groupValues[2].toInt())
                checkOut = dt(invYear, m.groupValues[3].toInt(), m.groupValues[4].toInt())
                inHadYear = false; outHadYear = false
            }
            if (checkIn == null || checkOut == null) {
                Regex("""$mdPair$sep(?:入住|入店)$sep$mdPair$sep(?:离店|退房)""").find(compact)?.let { m ->
                    checkIn = dt(invYear, m.groupValues[1].toInt(), m.groupValues[2].toInt())
                    checkOut = dt(invYear, m.groupValues[3].toInt(), m.groupValues[4].toInt())
                    inHadYear = false; outHadYear = false
                }
            }
            if (checkIn == null) {
                Regex("""入住(?:日期|时间|日)?[:：]?$sep$md(?![0-9日]{0,3}$sep(?:离店|退房))""").find(compact)?.let { m ->
                    checkIn = mdDate(m, 1); inHadYear = false
                }
            }
            if (checkIn == null) {
                Regex("""$md$sep(?:入住|入店)""").find(compact)?.let { m ->
                    checkIn = mdDate(m, 1); inHadYear = false
                }
            }
            if (checkOut == null) {
                Regex("""(?:离店|退房)(?:日期|时间|日)?[:：]?$sep$md(?![0-9日]{0,3}$sep(?:入住|入店))""").find(compact)?.let { m ->
                    checkOut = mdDate(m, 1); outHadYear = false
                }
            }
            if (checkOut == null) {
                Regex("""$md$sep(?:离店|退房)""").find(compact)?.let { m ->
                    checkOut = mdDate(m, 1); outHadYear = false
                }
            }
            // 跨年修正：缺年份时，12-31 → 01-01 这类区间按开票年份推算年份
            if (checkIn != null && checkOut != null && checkOut!!.before(checkIn!!)) {
                if (!inHadYear && !outHadYear) {
                    checkIn = Calendar.getInstance().apply { time = checkIn!!; add(Calendar.YEAR, -1) }.time
                } else if (!outHadYear) {
                    checkOut = Calendar.getInstance().apply { time = checkOut!!; add(Calendar.YEAR, 1) }.time
                } else if (!inHadYear) {
                    checkIn = Calendar.getInstance().apply { time = checkIn!!; add(Calendar.YEAR, -1) }.time
                } else {
                    clearIfInvalid()
                }
            }
            // 7. 订单日期：7-30 至 7-31
            if (!validPair(checkIn, checkOut)) {
                val mOrder = Regex("""订单日期[:：]?\s*(\d{1,2})-(\d{1,2})\s*至\s*(\d{1,2})-(\d{1,2})""").find(compact)
                if (mOrder != null) {
                    val inM = mOrder.groupValues[1].toInt(); val inD = mOrder.groupValues[2].toInt()
                    val outM = mOrder.groupValues[3].toInt(); val outD = mOrder.groupValues[4].toInt()
                    val from = dt(invYear, inM, inD)
                    var to = dt(invYear, outM, outD)
                    if (to.before(from)) to = Calendar.getInstance().apply { time = to; add(Calendar.YEAR, 1) }.time
                    if (!to.before(from)) { checkIn = from; checkOut = to }
                }
            }
            // 8. 兜底：共 X 天 + 开票日期（开票日期通常为离店日），仅作推测并提示核对；缺开票日期则留空。
            if (!validPair(checkIn, checkOut)) {
                checkIn = null; checkOut = null
                var nights = 0
                val spaced = fullText.replace(Regex("""\s+"""), " ").replace("\u00a0", " ")
                Regex("""共\s*(\d+)\s*天""").find(spaced)?.let { nights = it.groupValues[1].toInt() }
                Regex("""\*生产生活服务\*住宿\S*\s+天\s+(\d+)""").find(spaced)?.let { nights = it.groupValues[1].toInt() }
                if (nights == 0) Regex("""\*生产生活服务\*住宿\S*\s+(\d+)\s+[\d.]+""").find(spaced)?.let { nights = it.groupValues[1].toInt() }
                if (nights > 0 && invoiceDate != null) {
                    checkOut = invoiceDate
                    checkIn = addDays(invoiceDate!!, -nights)
                    hotelDateGuessed = true
                }
            }
        }

        if (amount == null && isTrain) {
            Regex("""(?:票价|退票费)[:：]?\s*[¥￥]?\s*([\d,]+\.\d{2})""").find(text)?.let { amount = toDouble(it.groupValues[1]) }
        }
        if (category == null) category = categoryHint(text)
        if (isFlight) category = ExpenseCategory.flight else if (isTrain) category = ExpenseCategory.ticket
        if (isCourier && !isTrain && !isFlight && !isDidi) category = ExpenseCategory.courier
        if (title == null && isTrain) {
            title = if (fromStation != null && toStation != null) "$fromStation-$toStation" else if (text.contains("退票")) "退票费" else "火车票"
        }
        if (title == null && isFlight) title = if (text.contains("退票")) "退票费·机票" else "机票"
        if (title != null && isTrain && text.contains("退票") && !title.startsWith("退票费")) title = "退票费·$title"
        if (title == null) title = vendor

        // 明细附件
        var tripFrom: Date? = null
        var tripTo: Date? = null
        var rideCount: Int? = null
        var notes: String? = null
        if (isDetail && !isTrain && !isFlight) {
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
        } else if (isDidi && !isTrain && !isFlight) {
            val mRange = Regex("""行程时间[:：]?\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})[日]?\s*[至~\-]\s*(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})[日]?""").find(text)
            if (mRange != null) {
                tripFrom = dt(mRange.groupValues[1].toInt(), mRange.groupValues[2].toInt(), mRange.groupValues[3].toInt())
                tripTo = dt(mRange.groupValues[4].toInt(), mRange.groupValues[5].toInt(), mRange.groupValues[6].toInt())
            }
            category = ExpenseCategory.taxi
        }
        // 非明细清单中命中「行李托运 / 订退票服务费」时优先归为对应新类别，避免被航空/铁路/快递关键词覆盖
        if (!isDetail) refundFeeCategory(text)?.let { category = it }

        var expenseDate: Date? = invoiceDate
        if (isTrain && rideDate != null) expenseDate = rideDate
        if (isFlight && travelFrom != null) expenseDate = travelFrom
        if (!isTrain && checkOut != null) expenseDate = checkOut
        if (!isTrain && !isFlight && !isHotel && tripTo != null) expenseDate = tripTo

        return ParsedInvoice(
            title = title, vendor = vendor, amount = amount, date = expenseDate,
            invoiceDate = invoiceDate,
            invoiceNo = invoiceNo, category = category,
            dateFrom = when {
                isDetail -> tripFrom
                checkIn != null -> checkIn
                travelFrom != null -> travelFrom
                else -> tripFrom
            },
            dateTo = when {
                isDetail -> tripTo
                checkOut != null -> checkOut
                travelTo != null -> travelTo
                else -> tripTo
            },
            dateGuessed = hotelDateGuessed,
            fromStation = fromStation, toStation = toStation, notes = notes,
            isDidi = isDidi, trainNo = trainNo, isDetail = isDetail, rideCount = rideCount
        )
    }

    fun parsePaperReceipt(fullText: String): ParsedInvoice {
        val base = parseInvoiceCore(fullText, fromPaper = true)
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
        // 纸质票据：优先复用火车/机票/住宿解析得到的实际区间；兜底才取首个任意日期作为业务日期。
        // 开票日期只认显式「开票日期 / 开票时间」标签，没有则为空。
        var fallbackDate: Date? = null
        val dateRe = Regex("""(\d{4})[年\-/.](\d{1,2})[月\-/.](\d{1,2})""")
        for (line in lines) {
            val m = dateRe.find(line)
            if (m != null) { fallbackDate = dt(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()); break }
        }
        val resolvedAmount = amount ?: base.amount
        val resolvedDate = base.date ?: labeledInvoiceDate(fullText) ?: fallbackDate
        return base.copy(
            amount = resolvedAmount,
            date = resolvedDate,
            invoiceDate = labeledInvoiceDate(fullText),
            category = base.category ?: categoryHint(text)
        )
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
        val invoiceDateAgree = a.invoiceDate == null || b.invoiceDate == null || a.invoiceDate == b.invoiceDate
        return amountAgree && dateAgree && invoiceDateAgree
    }

    fun merge(a: ParsedInvoice, b: ParsedInvoice): ParsedInvoice = ParsedInvoice(
        title = a.title ?: b.title, vendor = a.vendor ?: b.vendor, amount = a.amount ?: b.amount,
        date = a.date ?: b.date, invoiceDate = a.invoiceDate ?: b.invoiceDate,
        invoiceNo = a.invoiceNo ?: b.invoiceNo, category = a.category ?: b.category,
        dateFrom = a.dateFrom ?: b.dateFrom, dateTo = a.dateTo ?: b.dateTo,
        dateGuessed = a.dateGuessed || b.dateGuessed,
        fromStation = a.fromStation ?: b.fromStation, toStation = a.toStation ?: b.toStation,
        trainNo = a.trainNo ?: b.trainNo, isDidi = a.isDidi || b.isDidi, isDetail = a.isDetail || b.isDetail,
        rideCount = a.rideCount ?: b.rideCount, notes = a.notes ?: b.notes
    )
}
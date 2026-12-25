package com.tyco.fapiao_box

import com.tyco.fapiao_box.model.*
import com.tyco.fapiao_box.service.InvoiceParser
import com.tyco.fapiao_box.service.MailService
import com.tyco.fapiao_box.service.BlankTicketPage
import com.tyco.fapiao_box.service.PdfMergeItem
import com.tyco.fapiao_box.service.PdfService
import com.tyco.fapiao_box.service.StampMode
import com.tyco.fapiao_box.service.UpdateService
import com.tyco.fapiao_box.service.ExportSettings
import com.tyco.fapiao_box.service.buildExportSignature
import com.tyco.fapiao_box.service.exportSourcePaths
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar
import java.util.Date

class NativeCoreTest {

    private fun d(y: Int, m: Int, day: Int): Date =
        Calendar.getInstance().apply { clear(); set(y, m - 1, day, 0, 0, 0) }.time

    @Test
    fun courierInvoiceParsed() {
        val text = """
电子发票（普通发票） 发票号码：
开票日期：
销
售
方
信
息
统一社会信用代码/纳税人识别号：
购 名称：
买
方
信
息
统一社会信用代码/纳税人识别号：
名称：
25617000000142407927
2025年07月10日
中国人民解放军63672部队 西安顺丰速运有限公司
91610132766990300F
项目名称 规格型号 单 位 数 量 单 价 金 额 税率/征收率 税 额
*物流辅助服务*收派服务 次 1 162.2641509434 162.26 6% 9.74
费
价税合计（大写）
合 计
（小写）
备
注
开票人：
壹佰柒拾贰圆整 ¥172.00
杨柳
¥162.26 ¥9.74
""".trimIndent()
        val r = InvoiceParser.parseEInvoice(text)
        assertEquals(ExpenseCategory.courier, r.category)
        assertEquals(172.00, r.amount!!, 0.001)
        assertEquals("西安顺丰速运有限公司", r.vendor)
        assertFalse(r.isDetail)
    }

    @Test
    fun sfDetailSheetRecognized() {
        val sf = """
1-1
顺丰电子发票 — 运单明细
# 运单号码 寄件时间 寄方 寄件地 收方 收件地 运单金额(元)
1 SF0284956387768 2025/07/08 安政如 西安市 武燕 西安市 11.00
2 SF0284956418988 2025/07/08 安政如 西安市 杨婷 西安市 11.00
3 SF0284185873857 2025/06/24 安政如 西安市 武燕 西安市 11.00
4 SF0284172449954 2025/06/23 安政如 西安市 柏工 巴彦淖尔市 82.00
5 SF0284172495223 2025/06/23 安政如 西安市 武燕 西安市 11.00
6 SF0284172535699 2025/06/23 安政如 西安市 杨婷 西安市 11.00
7 SF0283772172358 2025/06/16 安政如 西安市 武燕 西安市 11.00
8 SF1545761717499 2025/05/29 李海旺 巴音郭楞蒙古自治州 安政如 西安市 24.00
开票时间 发票号码
2025/07/10 25617000000142407927
公司名称
中国人民解放军63672部队
发票总金额(元)
172.00
""".trimIndent()
        assertTrue(InvoiceParser.looksLikeDetailSheet(sf))
        val r = InvoiceParser.parseEInvoice(sf)
        assertTrue(r.isDetail)
        assertEquals("明细：共 8 条寄件记录", r.notes)
        assertEquals(d(2025, 5, 29), r.dateFrom)
        assertEquals(d(2025, 7, 8), r.dateTo)
        assertEquals("顺丰运单明细", r.title)
        assertEquals(ExpenseCategory.courier, r.category)
    }

    @Test
    fun sfInvoiceIsNotDetailSheet() {
        val invoice = """
电子发票（普通发票） 发票号码：
开票日期：
25617000000142407927
2025年07月10日
*物流辅助服务*收派服务费 次 1 162.26 162.26
价税合计（大写） （小写）
壹佰柒拾贰圆整 ¥172.00
""".trimIndent()
        assertFalse(InvoiceParser.looksLikeDetailSheet(invoice))
    }

    @Test
    fun hotelStayDatesParsed() {
        val r = InvoiceParser.parseEInvoice("开票日期：2026年06月19日\n*生产生活服务*住宿费\n入住时间：\n2026年6月17日\n离店时间：\n2026年6月19日")
        assertEquals(d(2026, 6, 17), r.dateFrom)
        assertEquals(d(2026, 6, 19), r.dateTo)
        val r2 = InvoiceParser.parseEInvoice("开票日期：2026年06月19日\n*生产生活服务*住宿费\n入住日期：2026年6月17日\n离店日期：2026年6月19日")
        assertEquals(d(2026, 6, 17), r2.dateFrom)
        assertEquals(d(2026, 6, 19), r2.dateTo)
    }

    @Test
    fun nonInvoiceDocumentFiltered() {
        val bill = "结账单\n西安某某酒店\n房号 1203\n入住日期 2026-06-17 离店日期 2026-06-19\n合计 1234.00"
        assertTrue(InvoiceParser.isNonInvoiceDocument(bill))
    }

    @Test
    fun flightAndTrainInvoicesSplit() {
        val flight = InvoiceParser.parseEInvoice("""
航空运输电子客票行程单
开票日期：2026年06月19日
*运输服务*机票款
票价合计 ¥860.00
""".trimIndent())
        assertEquals(ExpenseCategory.flight, flight.category)
        assertEquals(860.00, flight.amount!!, 0.001)

        val train = InvoiceParser.parseEInvoice("""
电子客票 铁路
开票日期：2026年06月19日
*运输服务*火车票
¥123.00
""".trimIndent())
        assertEquals(ExpenseCategory.ticket, train.category)
        assertEquals(123.00, train.amount!!, 0.001)
    }

    @Test
    fun cornerStampRowsWrap() {
        val widths = listOf(260.0, 260.0, 260.0)
        val rows = PdfService.cornerStampRows(widths, 547.0)
        assertEquals(2, rows.size)
        assertEquals(listOf(0, 1), rows[0])
        assertEquals(listOf(2), rows[1])
        val rows6 = PdfService.cornerStampRows(List(6) { 260.0 }, 547.0)
        assertEquals(3, rows6.size)
    }

    @Test
    fun stampPolicy() {
        assertEquals(StampMode.invoiceBottom, PdfService.stampModeForExpense(ExpenseCategory.hotel, emptyList()))
        assertEquals(StampMode.detailOnly, PdfService.stampModeForExpense(ExpenseCategory.taxi, listOf("1", "2")))
        assertEquals(StampMode.detailOnly, PdfService.stampModeForExpense(ExpenseCategory.courier, listOf("1", "2")))
        assertEquals(StampMode.invoiceCorner, PdfService.stampModeForExpense(ExpenseCategory.ticket, listOf("1", "2")))
        assertEquals(StampMode.invoiceBottom, PdfService.stampModeForExpense(ExpenseCategory.taxi, listOf("1")))
    }

    @Test
    fun paymentNosResolution() {
        val e = Expense(id = 1, projectId = 1, category = ExpenseCategory.taxi, title = "t", amount = 1.0,
            date = Date(), type = ExpenseType.pdfInvoice, paymentNo = "abc", paymentNos = listOf("n1", "n2"))
        assertEquals(listOf("n1", "n2"), PdfService.paymentNosForExpense(e))
        val e2 = e.copy(paymentNos = emptyList())
        assertEquals(listOf("abc"), PdfService.paymentNosForExpense(e2))
    }

    @Test
    fun versionCompare() {
        assertTrue(UpdateService.compareVersions("1.2.0", "1.1.1") > 0)
        assertEquals(0, UpdateService.compareVersions("v1.2.0", "1.2"))
        assertTrue(UpdateService.compareVersions("1.1.0", "1.1.1") < 0)
        assertEquals("1.2.0", UpdateService.normalizeVersion("v1.2.0"))
    }

    @Test
    fun exportSourceRebuildsMergedFilesWhenStampOff() {
        val merged = Expense(id = 1, projectId = 1, category = ExpenseCategory.hotel, title = "t", amount = 10.0,
            date = Date(), type = ExpenseType.pdfInvoice,
            filePaths = listOf("/tmp/merged_1.pdf", "/tmp/extra.pdf"),
            sourceFilePaths = listOf("/tmp/invoice.pdf", "/tmp/detail.pdf"))
        assertEquals(listOf("/tmp/merged_1.pdf", "/tmp/extra.pdf"), exportSourcePaths(merged, true))
        assertEquals(listOf("/tmp/invoice.pdf", "/tmp/detail.pdf", "/tmp/extra.pdf"), exportSourcePaths(merged, false))
        val plain = merged.copy(filePaths = listOf("/tmp/invoice.pdf"), sourceFilePaths = emptyList())
        assertEquals(listOf("/tmp/invoice.pdf"), exportSourcePaths(plain, false))
    }

    @Test
    fun trainAndFlightTravelDatesParsed() {
        val train = InvoiceParser.parseEInvoice("""
电子发票（铁路电子客票）
开票日期：2026年10月16日
西安北站
成都东站
G1234
2026年10月10日
20:00开
到达日期：2026年10月11日
¥263.00
""".trimIndent())
        assertEquals(ExpenseCategory.ticket, train.category)
        assertEquals("西安北站", train.fromStation)
        assertEquals("成都东站", train.toStation)
        assertEquals("G1234", train.trainNo)
        assertEquals(d(2026, 10, 10), train.dateFrom)
        assertEquals(d(2026, 10, 11), train.dateTo)
        assertEquals(d(2026, 10, 16), train.invoiceDate)
        assertEquals(d(2026, 10, 10), train.date)

        val trainNextDay = InvoiceParser.parseEInvoice("""
电子发票（铁路电子客票）
开票日期：2027年01月02日
西安北站 成都东站 G1234
2026年12月31日 23:30开
次日06:10到
¥263.00
""".trimIndent())
        assertEquals("G1234", trainNextDay.trainNo)
        assertEquals(d(2026, 12, 31), trainNextDay.dateFrom)
        assertEquals(d(2027, 1, 1), trainNextDay.dateTo)

        // 铁路电子客票 PDF 文本：到达站与车次紧邻（无空格），如「太原南站 西安北站D1043」
        val refundTrain = InvoiceParser.parseEInvoice("""
电子发票（铁路电子客票）
开票日期：2026年06月03日
太原南站 西安北站D1043
Taiyuannan Xi'anbei
2026年05月29日 20:37开 06车无座
退票费:
￥35.50
""".trimIndent())
        assertEquals("太原南站", refundTrain.fromStation)
        assertEquals("西安北站", refundTrain.toStation)
        assertEquals("D1043", refundTrain.trainNo)
        assertEquals("退票费·太原南站-西安北站", refundTrain.title)
        assertEquals(d(2026, 5, 29), refundTrain.dateFrom)
        assertEquals("西安北站", InvoiceParser.parseEInvoice("""
电子发票（铁路电子客票）
西安北站 太原南站D1908
2026年05月28日 15:33开
￥190.00
""".trimIndent()).fromStation)
        val noSpaceTrain = InvoiceParser.parseEInvoice("""
电子发票（铁路电子客票）
太原南站西安北站D1043
2026年05月29日 20:37开
￥35.50
""".trimIndent())
        assertEquals("太原南站", noSpaceTrain.fromStation)
        assertEquals("西安北站", noSpaceTrain.toStation)
        assertEquals("D1043", noSpaceTrain.trainNo)
        val labeledTrain = InvoiceParser.parseEInvoice("""
电子发票（铁路电子客票）
出发站：太原南站 到达站：西安北站 车次：D1043
2026年05月29日 20:37开
￥35.50
""".trimIndent())
        assertEquals("太原南站", labeledTrain.fromStation)
        assertEquals("西安北站", labeledTrain.toStation)
        assertEquals("D1043", labeledTrain.trainNo)

        val flight = InvoiceParser.parseEInvoice("""
航空运输电子客票行程单
开票日期：2026年10月16日
出发日期：2026年10月15日
到达日期：2026年10月15日
票价合计：¥990.00
""".trimIndent())
        assertEquals(ExpenseCategory.flight, flight.category)
        assertEquals(d(2026, 10, 15), flight.dateFrom)
        assertEquals(d(2026, 10, 15), flight.dateTo)
        assertEquals(d(2026, 10, 16), flight.invoiceDate)

        val flightLegs = InvoiceParser.parseEInvoice("""
航空运输电子客票行程单
开票日期：2026年10月16日
2026-10-10 08:00 MU1234
2026-10-15 18:00 MU5678
票价合计：¥1200.00
""".trimIndent())
        assertEquals(d(2026, 10, 10), flightLegs.dateFrom)
        assertEquals(d(2026, 10, 15), flightLegs.dateTo)
    }

    @Test
    fun hotelRemarkVariantsParsed() {
        val r1 = InvoiceParser.parseEInvoice("""
开票日期：2026年08月03日
*生产生活服务*住宿费
入住日期：2026年7月29日，离店日期：2026年7月30日
""".trimIndent())
        assertEquals(d(2026, 7, 29), r1.dateFrom)
        assertEquals(d(2026, 7, 30), r1.dateTo)

        val r2 = InvoiceParser.parseEInvoice("""
开票日期：2026年06月13日
*生产生活服务*住宿服务
2026年6月12日入住；2026年6月13离店
""".trimIndent())
        assertEquals(d(2026, 6, 12), r2.dateFrom)
        assertEquals(d(2026, 6, 13), r2.dateTo)

        val r3 = InvoiceParser.parseEInvoice("""
开票日期：2026年10月13日
*住宿服务*住宿费
入住时间：2026-10-11 14:00
离店时间：2026-10-12 12:00
""".trimIndent())
        assertEquals(d(2026, 10, 11), r3.dateFrom)
        assertEquals(d(2026, 10, 12), r3.dateTo)

        val r4 = InvoiceParser.parseEInvoice("""
开票日期：2026年10月13日
*住宿服务*住宿费
入住日期：10月11日 离店日期：10月12日
""".trimIndent())
        assertEquals(d(2026, 10, 11), r4.dateFrom)
        assertEquals(d(2026, 10, 12), r4.dateTo)

        val r5 = InvoiceParser.parseEInvoice("""
开票日期：2026年07月31日
*生产生活服务*住宿费
订单日期:7-30至7-31,共1天,共1间
""".trimIndent())
        assertEquals(d(2026, 7, 30), r5.dateFrom)
        assertEquals(d(2026, 7, 31), r5.dateTo)

        // PDF 换行把第二个日期抽成 2026-0725，仍需还原为 7 月 25 日
        val r6 = InvoiceParser.parseEInvoice("""
开票日期：2026年08月03日
*住宿服务*住宿
2026-07-23 至2026-0725 共2天 共1间
""".trimIndent())
        assertEquals(d(2026, 7, 23), r6.dateFrom)
        assertEquals(d(2026, 7, 25), r6.dateTo)
        assertFalse(r6.dateGuessed)

        // 日期与标签间带时间、标点、换行；日期在前；缺年份跨年
        val r7 = InvoiceParser.parseEInvoice("""
开票日期：2026年10月13日
*住宿服务*住宿费
2026-10-11 14:00:00，入住；
2026-10-12 12:00，离店
""".trimIndent())
        assertEquals(d(2026, 10, 11), r7.dateFrom)
        assertEquals(d(2026, 10, 12), r7.dateTo)

        val r8 = InvoiceParser.parseEInvoice("""
开票日期：2026年01月03日
*住宿服务*住宿费
12月31日入住，1月2日离店
""".trimIndent())
        assertEquals(d(2025, 12, 31), r8.dateFrom)
        assertEquals(d(2026, 1, 2), r8.dateTo)

        // 仅「共 N 天 + 开票日期」：可推测但标记 dateGuessed 供 UI 提示
        val r9 = InvoiceParser.parseEInvoice("""
开票日期：2026年06月19日
*生产生活服务*住宿费
共2天
""".trimIndent())
        assertEquals(d(2026, 6, 17), r9.dateFrom)
        assertEquals(d(2026, 6, 19), r9.dateTo)
        assertTrue(r9.dateGuessed)

        // 没有开票日期且无法确定区间时留空，不猜测
        val r10 = InvoiceParser.parseEInvoice("""
电子发票（普通发票）
*生产生活服务*住宿费
共2天
""".trimIndent())
        assertNull(r10.dateFrom)
        assertNull(r10.dateTo)
        assertEquals(d(2026, 6, 19), InvoiceParser.parseEInvoice("开票日期：2026年06月19日\n*住宿服务*住宿费").invoiceDate)
    }

    @Test
    fun paperReceiptReusesStructuredRulesAndKeepsInvoiceDateStrict() {
        val train = InvoiceParser.parsePaperReceipt("""
电子发票（铁路电子客票）
开票日期：2026年10月16日
西安北站
成都东站
G1234
2026年10月10日 20:00开
到达日期：2026年10月11日
¥263.00
""".trimIndent())
        assertEquals(ExpenseCategory.ticket, train.category)
        assertEquals(263.0, train.amount!!, 0.001)
        assertEquals(d(2026, 10, 10), train.dateFrom)
        assertEquals(d(2026, 10, 11), train.dateTo)
        assertEquals(d(2026, 10, 16), train.invoiceDate)
        assertEquals(d(2026, 10, 10), train.date)

        val hotel = InvoiceParser.parsePaperReceipt("""
开票日期：2026年06月19日
住宿费
入住时间：2026-06-17 14:00
离店时间：2026-06-19 12:00
¥580.00
""".trimIndent())
        assertEquals(ExpenseCategory.hotel, hotel.category)
        assertEquals(580.0, hotel.amount!!, 0.001)
        assertEquals(d(2026, 6, 17), hotel.dateFrom)
        assertEquals(d(2026, 6, 19), hotel.dateTo)
        assertEquals(d(2026, 6, 19), hotel.invoiceDate)

        // 无开票日期标签的纸质票据：不把首个任意日期当成开票日期
        val plain = InvoiceParser.parsePaperReceipt("出租车发票\n2026年10月12日\n¥35.00")
        assertEquals(ExpenseCategory.taxi, plain.category)
        assertNull(plain.invoiceDate)
        assertEquals(d(2026, 10, 12), plain.date)
    }

    @Test
    fun mergeAndConsistencyIncludeInvoiceDate() {
        val a = ParsedInvoice(amount = 10.0, date = d(2026, 10, 10), invoiceDate = d(2026, 10, 16))
        val b = ParsedInvoice(amount = 10.0, date = d(2026, 10, 10), invoiceDate = d(2026, 10, 17))
        val c = ParsedInvoice(amount = 10.0, date = d(2026, 10, 10))
        assertTrue(InvoiceParser.isConsistent(a, c))
        assertFalse(InvoiceParser.isConsistent(a, b))
        assertEquals(d(2026, 10, 16), InvoiceParser.merge(a, c).invoiceDate)
        assertEquals(d(2026, 10, 17), InvoiceParser.merge(c, b).invoiceDate)
        assertTrue(InvoiceParser.merge(ParsedInvoice(dateGuessed = true), c).dateGuessed)
    }

    @Test
    fun allowanceExampleCalculatesSixTripDaysAndFourClaimDays() {
        val base = listOf(
            Expense(projectId = 1, category = ExpenseCategory.ticket, title = "西安北-乌鲁木齐", amount = 500.0,
                date = d(2026, 10, 10), type = ExpenseType.manual, dateFrom = d(2026, 10, 10), dateTo = d(2026, 10, 11)),
            Expense(projectId = 1, category = ExpenseCategory.hotel, title = "乌鲁木齐住宿", amount = 300.0,
                date = d(2026, 10, 12), type = ExpenseType.manual, dateFrom = d(2026, 10, 11), dateTo = d(2026, 10, 12)),
            Expense(projectId = 1, category = ExpenseCategory.flight, title = "乌鲁木齐-西安", amount = 990.0,
                date = d(2026, 10, 15), type = ExpenseType.manual, dateFrom = d(2026, 10, 15), dateTo = d(2026, 10, 15))
        )
        val full = AllowanceCalculator.compute(base, AllowanceConfig(100.0, false))
        assertEquals(6, full.totalTripDays)
        assertEquals(6, full.eligibleDays)
        assertEquals(600.0, full.amount, 0.001)

        val selective = AllowanceCalculator.compute(base, AllowanceConfig(100.0, true))
        assertEquals(6, selective.totalTripDays)
        assertEquals(4, selective.eligibleDays)
        assertEquals(400.0, selective.amount, 0.001)
        assertEquals(listOf("2026-10-10", "2026-10-11", "2026-10-12", "2026-10-15"),
            selective.claimDates.map { dayString(it) })

        val custom = AllowanceCalculator.compute(base, AllowanceConfig(120.5, true))
        assertEquals(482.0, custom.amount, 0.001)

        val withRefund = base + Expense(projectId = 1, category = ExpenseCategory.ticket, title = "退票费·西安北-乌鲁木齐",
            amount = 35.5, date = d(2026, 10, 14), type = ExpenseType.manual,
            dateFrom = d(2026, 10, 14), dateTo = d(2026, 10, 14))
        val refundIgnored = AllowanceCalculator.compute(withRefund, AllowanceConfig(100.0, true))
        assertEquals(4, refundIgnored.eligibleDays)
        assertEquals(400.0, refundIgnored.amount, 0.001)

        val notes = AllowanceCalculator.encodeNotes(AllowanceConfig(85.0, true))
        val restored = AllowanceCalculator.configFrom(Expense(projectId = 1, category = ExpenseCategory.allowance,
            title = "差旅补助", amount = 340.0, date = d(2026, 10, 15), type = ExpenseType.manual, notes = notes))
        assertEquals(85.0, restored.dailyAmount, 0.001)
        assertTrue(restored.onlyTravelAndHotel)
    }

    @Test
    fun blankTicketPagesKeepProjectOrderInExport() {
        val item1 = PdfMergeItem(path = "/a.pdf", order = 0)
        val blank = BlankTicketPage(title = "无票", amount = 10.0, date = d(2026, 10, 1),
            category = ExpenseCategory.other, order = 1)
        val item2 = PdfMergeItem(path = "/b.pdf", order = 2)
        assertEquals(listOf("/a.pdf", "blank:无票", "/b.pdf"),
            PdfService.orderedMergeKeys(listOf(item1, item2), listOf(blank)))
    }

    @Test
    fun categorySetsAndDailyIsolation() {
        assertEquals(
            listOf(ExpenseCategory.ticket, ExpenseCategory.flight, ExpenseCategory.refundFee, ExpenseCategory.luggage,
                ExpenseCategory.hotel, ExpenseCategory.taxi, ExpenseCategory.courier, ExpenseCategory.food, ExpenseCategory.other),
            ExpenseCategory.categoriesFor(ProjectType.business))
        assertEquals(
            listOf(ExpenseCategory.taxi, ExpenseCategory.courier, ExpenseCategory.purchase, ExpenseCategory.other),
            ExpenseCategory.categoriesFor(ProjectType.daily))
        assertEquals("市内交通（打车）", ExpenseCategory.displayLabel(ExpenseCategory.taxi, ProjectType.daily))
        assertEquals("打车", ExpenseCategory.displayLabel(ExpenseCategory.taxi, ProjectType.business))
        assertEquals("采购", ExpenseCategory.displayLabel(ExpenseCategory.purchase, ProjectType.daily))
        // 日常历史遗留类别保留原名称展示，但编辑时归一到其他
        assertEquals("住宿", ExpenseCategory.displayLabel(ExpenseCategory.hotel, ProjectType.daily))
        assertEquals(ExpenseCategory.other, ExpenseCategory.normalizeForProject(ExpenseCategory.hotel, ProjectType.daily))
        assertEquals(ExpenseCategory.purchase, ExpenseCategory.normalizeForProject(ExpenseCategory.purchase, ProjectType.daily))
        assertEquals(ExpenseCategory.hotel, ExpenseCategory.normalizeForProject(ExpenseCategory.hotel, ProjectType.business))
    }

    @Test
    fun sortAndDisplayDatePreferActualThenInvoiceThenLegacy() {
        val stay = Expense(projectId = 1, category = ExpenseCategory.hotel, title = "h", amount = 1.0,
            date = d(2026, 10, 12), invoiceDate = d(2026, 10, 13), type = ExpenseType.manual,
            dateFrom = d(2026, 10, 11), dateTo = d(2026, 10, 12))
        assertEquals(d(2026, 10, 11), sortDate(stay))
        assertEquals(d(2026, 10, 11) to d(2026, 10, 12), itineraryRange(stay))
        val stayNoRange = stay.copy(dateFrom = null, dateTo = null)
        assertEquals(d(2026, 10, 13), sortDate(stayNoRange))
        assertNull(itineraryRange(stayNoRange))
        val courier = Expense(projectId = 1, category = ExpenseCategory.courier, title = "c", amount = 1.0,
            date = d(2026, 10, 8), invoiceDate = d(2026, 10, 10), type = ExpenseType.manual,
            dateFrom = d(2026, 10, 1), dateTo = d(2026, 10, 2))
        // 快递不支持行程区间，datFrom 不参与排序
        assertEquals(d(2026, 10, 10), sortDate(courier))
        val legacy = courier.copy(invoiceDate = null)
        assertEquals(d(2026, 10, 8), displayDate(legacy))
    }

    @Test
    fun allowanceFallsBackToInvoiceDateWhenNoItinerary() {
        val list = listOf(
            Expense(projectId = 1, category = ExpenseCategory.ticket, title = "去程", amount = 500.0,
                date = d(2026, 10, 1), invoiceDate = d(2026, 10, 10), type = ExpenseType.manual),
            Expense(projectId = 1, category = ExpenseCategory.hotel, title = "住宿", amount = 300.0,
                date = d(2026, 10, 1), invoiceDate = d(2026, 10, 11), type = ExpenseType.manual),
            Expense(projectId = 1, category = ExpenseCategory.flight, title = "返程", amount = 990.0,
                date = d(2026, 10, 1), invoiceDate = d(2026, 10, 15), type = ExpenseType.manual)
        )
        val r = AllowanceCalculator.compute(list, AllowanceConfig(100.0, true))
        assertEquals(6, r.totalTripDays)
        assertEquals(3, r.eligibleDays)
        assertEquals(300.0, r.amount, 0.001)
    }

    @Test
    fun exportSignatureCoversProjectTypeAndInvoiceDate() {
        val project = Project(id = 1, title = "项目", startDate = d(2026, 10, 10), type = ProjectType.business)
        val expense = Expense(id = 1, projectId = 1, category = ExpenseCategory.ticket, title = "车票",
            amount = 100.0, date = d(2026, 10, 10), invoiceDate = d(2026, 10, 16),
            type = ExpenseType.pdfInvoice, dateFrom = d(2026, 10, 10), dateTo = d(2026, 10, 11))
        val settings = ExportSettings()
        val base = buildExportSignature(project, listOf(expense), settings)
        assertNotEquals(base, buildExportSignature(project.copy(type = ProjectType.daily), listOf(expense), settings))
        assertNotEquals(base, buildExportSignature(project, listOf(expense.copy(invoiceDate = d(2026, 10, 17))), settings))
        assertNotEquals(base, buildExportSignature(project, listOf(expense), settings.copy(blankTicketPages = false)))
        assertNotEquals(base, buildExportSignature(project, listOf(expense), settings.copy(businessSummary = false)))
    }

    @Test
    fun modelHelpers() {
        assertEquals(ExpenseCategory.hotel, ExpenseCategory.fromName("hotel"))
        assertEquals(ExpenseCategory.ticket, ExpenseCategory.fromName("transport"))
        assertEquals(ExpenseCategory.flight, ExpenseCategory.fromName("flight"))
        assertEquals(ExpenseCategory.other, ExpenseCategory.fromName("unknown"))
        assertEquals("1 年", durationLabel("year"))
        assertEquals("2026-12-31", formatExpiryDate("2026-12-31T10:00:00Z"))
        assertEquals(2026, Calendar.getInstance().apply { time = parseIsoDate("2026-12-31T10:00:00.000Z")!! }.get(Calendar.YEAR))
    }

    @Test
    fun selectUidsToImportKeepsNewest50Missing() {
        val all = (1L..60L).toList()
        val imported = setOf(58L)
        val deleted = setOf(59L)
        // missing = [1..57, 60]（58 个），取末尾 50 个 → [9..57, 60]，升序且含 60、不含 58/59
        val expected = (9L..57L).toList() + 60L
        assertEquals(50, expected.size)
        assertEquals(expected, MailService.selectUidsToImport(all, imported, deleted))
        // 超过 50 封只取最新的 50 封
        assertEquals((51L..100L).toList(), MailService.selectUidsToImport((1L..100L).toList(), emptySet()))
    }

    @Test
    fun sanitizeOriginalNameKeepsRealNamesAndStripsPaths() {
        val raw = "dzfp_25432000000065557738_中国人民解放军63672部队_20250520172218.pdf"
        assertEquals(raw, MailService.sanitizeOriginalName(raw, ".pdf"))
        assertEquals("报销发票.pdf", MailService.sanitizeOriginalName("attachments/子目录/报销发票.pdf", ".pdf"))
        assertEquals("invoice.pdf", MailService.sanitizeOriginalName("..\\..\\invoice.pdf", ".pdf"))
        assertEquals("附件.pdf", MailService.sanitizeOriginalName("   ", ".pdf"))
        assertEquals("附件.pdf", MailService.sanitizeOriginalName(null, ".pdf"))
        assertEquals("invoice.pdf", MailService.sanitizeOriginalName("invoice", ".pdf"))
        assertEquals("报表.ofd", MailService.sanitizeOriginalName("folder/报表.ofd", ".ofd"))
        val longName = "发".repeat(220) + ".pdf"
        val cleaned = MailService.sanitizeOriginalName(longName, ".pdf")
        assertEquals(180, cleaned.length)
        assertEquals(true, cleaned.endsWith(".pdf"))
        val ctrl = MailService.sanitizeOriginalName("a\u0000b\nc.pdf", ".pdf")
        assertEquals(true, ctrl.contains("_b_c.pdf"))
    }

    @Test
    fun shouldAutoSyncMailRespectsFiveMinuteInterval() {
        val interval = MailService.AUTO_SYNC_INTERVAL_MS
        assertEquals(5 * 60 * 1000L, interval)
        assertTrue(MailService.shouldAutoSyncMail(0L, 1000L))
        val last = 1_700_000_000_000L
        assertFalse(MailService.shouldAutoSyncMail(last, last + interval - 1))
        assertTrue(MailService.shouldAutoSyncMail(last, last + interval))
        assertTrue(MailService.shouldAutoSyncMail(last, last + 30 * 60 * 1000L))
    }

    @Test
    fun computeUnreimbursedOverviewSplitsTypesAndPriorYears() {
        val rows = listOf(
            Triple("2027", "business", 1000.0),
            Triple("2027", "daily", 300.0),
            Triple("2026", "business", 7656.0),
            Triple("2026", "daily", 200.0),
            Triple("2025", "business", 500.0),
            Triple("2028", "business", 9999.0)
        )
        val cur = computeUnreimbursedOverview(rows, 2027)
        assertEquals(1000.0, cur.yearBusiness, 0.001)
        assertEquals(300.0, cur.yearDaily, 0.001)
        assertEquals(1300.0, cur.yearTotal, 0.001)
        assertEquals(7856.0, cur.prevYearTotal, 0.001)
        assertEquals(500.0, cur.earlierYearsTotal, 0.001)

        val next = computeUnreimbursedOverview(rows, 2026)
        assertEquals(7656.0, next.yearBusiness, 0.001)
        assertEquals(200.0, next.yearDaily, 0.001)
        assertEquals(500.0, next.prevYearTotal, 0.001)
        assertEquals(0.0, next.earlierYearsTotal, 0.001)

        val none = computeUnreimbursedOverview(emptyList(), 2026)
        assertEquals(0.0, none.yearTotal, 0.001)
        assertEquals(0.0, none.prevYearTotal, 0.001)
    }

    @Test
    fun applyPaymentVouchersPreservesMergedPathsAndOnlyUpdatesPaymentFields() {
        val merged = "/data/merged/merged_1.pdf"
        val inv = "/data/orig/invoice.pdf"
        val det = "/data/orig/detail.pdf"
        val latest = Expense(
            id = 42L, projectId = 7L, category = ExpenseCategory.taxi, title = "打车", type = ExpenseType.pdfInvoice,
            amount = 56.5, date = java.util.Date(1700000000000L), vendor = "滴滴",
            filePaths = listOf(merged), sourceFilePaths = listOf(inv, det),
            paymentNo = "OLD1", paymentNos = listOf("OLD1"), paymentAmounts = listOf(50.0),
            notes = "已合并行程单"
        )
        val out = applyPaymentVouchersToExpense(
            latest,
            listOf(
                "NEW1" to 30.0,
                null to 26.5,
                "NEW2" to 26.5
            )
        )
        assertEquals(listOf(merged), out.filePaths)
        assertEquals(listOf(inv, det), out.sourceFilePaths)
        assertEquals("已合并行程单", out.notes)
        assertEquals(latest.invoiceDate, out.invoiceDate)
        assertEquals("NEW1", out.paymentNo)
        assertEquals(listOf("NEW1", "", "NEW2"), out.paymentNos)
        assertEquals(listOf(30.0, 26.5, 26.5), out.paymentAmounts)

        val cleared = applyPaymentVouchersToExpense(out, emptyList())
        assertEquals(listOf(merged), cleared.filePaths)
        assertEquals(null, cleared.paymentNo)
        assertEquals(emptyList<String>(), cleared.paymentNos)
        assertEquals(emptyList<Double?>(), cleared.paymentAmounts)
    }

    @Test
    fun paymentVoucherPairsFiltersBlankNosAndKeepsAmountsAligned() {
        val e = Expense(
            id = 1L, projectId = 2L, category = ExpenseCategory.taxi,
            title = "测试", type = ExpenseType.manual, amount = 100.0, date = java.util.Date(1700000000000L),
            paymentNo = "ABC", paymentNos = listOf("", "ABC", " "), paymentAmounts = listOf(50.0, 100.0, 10.0)
        )
        assertEquals(listOf("ABC" to 100.0), PdfService.paymentVoucherPairs(e))
        assertEquals(listOf("ABC"), PdfService.paymentNosForExpense(e))

        // 仅金额无单号：配对为空，但凭证字段保留占位（不丢金额）
        val amountOnly = e.copy(paymentNo = null, paymentNos = listOf(""), paymentAmounts = listOf(26.5))
        assertEquals(emptyList<Pair<String, Double?>>(), PdfService.paymentVoucherPairs(amountOnly))
        assertEquals(emptyList<String>(), PdfService.paymentNosForExpense(amountOnly))

        // 旧数据回退 paymentNo
        val legacy = amountOnly.copy(paymentNo = "OLD9", paymentNos = emptyList(), paymentAmounts = emptyList())
        assertEquals(listOf("OLD9" to null), PdfService.paymentVoucherPairs(legacy))
    }

    @Test
    fun blankTicketPageDefaultsRemainCompatible() {
        val blank = BlankTicketPage(title = "无票支出", amount = 12.5, date = java.util.Date(1700000000000L), category = ExpenseCategory.taxi)
        assertEquals(emptyList<String>(), blank.paymentNos)
        assertEquals(emptyList<Double?>(), blank.paymentAmounts)
        val withPay = blank.copy(paymentNos = listOf("P1"), paymentAmounts = listOf(12.5))
        assertEquals(listOf("P1"), withPay.paymentNos)
    }
}

package com.tyco.fapiao_box

import com.tyco.fapiao_box.model.AllowanceCalculator
import com.tyco.fapiao_box.model.AllowanceConfig
import com.tyco.fapiao_box.model.Expense
import com.tyco.fapiao_box.model.ExpenseCategory
import com.tyco.fapiao_box.model.ExpenseType
import com.tyco.fapiao_box.model.Project
import com.tyco.fapiao_box.model.ProjectType
import com.tyco.fapiao_box.model.TripSummaryCalculator
import com.tyco.fapiao_box.model.displayDate
import com.tyco.fapiao_box.model.itineraryRange
import com.tyco.fapiao_box.model.sortDate
import com.tyco.fapiao_box.model.supportsItineraryDate
import com.tyco.fapiao_box.service.ExportSettings
import com.tyco.fapiao_box.service.InvoiceParser
import com.tyco.fapiao_box.service.buildExportSignature
import com.tyco.fapiao_box.service.exportFileName
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar
import java.util.Date

class TripSummaryTest {
    private fun d(y: Int, m: Int, day: Int): Date =
        Calendar.getInstance().apply { clear(); set(y, m - 1, day, 0, 0, 0) }.time

    private fun expense(
        category: ExpenseCategory,
        amount: Double,
        title: String = category.label,
        files: List<String> = emptyList(),
        sources: List<String> = emptyList(),
        from: Date? = null,
        to: Date? = null,
        notes: String? = null
    ) = Expense(
        projectId = 1, category = category, title = title, amount = amount,
        date = d(2026, 11, 10), invoiceDate = d(2026, 11, 11), type = ExpenseType.manual,
        filePaths = files, sourceFilePaths = sources, dateFrom = from, dateTo = to, notes = notes
    )

    private val fakeIsImage: (String) -> Boolean = { p -> p.endsWith(".jpg") || p.endsWith(".png") }
    private val fakeIsMerged: (String) -> Boolean = { p -> p.substringAfterLast('/').startsWith("merged_") }

    @Test
    fun newCategoriesRegisteredForBusinessOnly() {
        val expected = listOf(
            ExpenseCategory.ticket, ExpenseCategory.flight, ExpenseCategory.refundFee, ExpenseCategory.luggage,
            ExpenseCategory.hotel, ExpenseCategory.taxi, ExpenseCategory.courier, ExpenseCategory.food, ExpenseCategory.other
        )
        assertEquals(expected, ExpenseCategory.categoriesFor(ProjectType.business))
        assertFalse(ExpenseCategory.categoriesFor(ProjectType.daily).contains(ExpenseCategory.refundFee))
        assertFalse(ExpenseCategory.categoriesFor(ProjectType.daily).contains(ExpenseCategory.luggage))
        assertEquals(ExpenseCategory.other, ExpenseCategory.normalizeForProject(ExpenseCategory.refundFee, ProjectType.daily))
        assertEquals(ExpenseCategory.other, ExpenseCategory.normalizeForProject(ExpenseCategory.luggage, ProjectType.daily))
        assertEquals(ExpenseCategory.refundFee, ExpenseCategory.fromName("refundFee"))
        assertEquals(ExpenseCategory.luggage, ExpenseCategory.fromName("luggage"))
        assertEquals("订退票费", ExpenseCategory.refundFee.label)
        assertEquals("行李托运费", ExpenseCategory.luggage.label)
        assertTrue(supportsItineraryDate(ExpenseCategory.refundFee))
        assertFalse(supportsItineraryDate(ExpenseCategory.luggage))
    }

    @Test
    fun trainRefundFeeKeepsOriginalRideDateAndRoute() {
        val parsed = InvoiceParser.parseEInvoice(
            """
            电子发票（铁路电子客票）
            发票号码：26239260002000011235
            开票日期：2026年06月03日
            太原南站 西安北站D1043
            Taiyuannan Xi'anbei
            2026年05月29日 20:37开 06车无座 二等座
            退票费：¥35.50
            电子客票号：6000220038053090656202026 退票
            """.trimIndent()
        )
        assertEquals(ExpenseCategory.refundFee, parsed.category)
        assertEquals(35.50, parsed.amount ?: 0.0, 0.001)
        assertEquals("退票费·太原南站-西安北站", parsed.title)
        assertEquals(d(2026, 5, 29), parsed.dateFrom)
        assertEquals(d(2026, 5, 29), parsed.dateTo)
        assertEquals("太原南站", parsed.fromStation)
        assertEquals("西安北站", parsed.toStation)

        val expense = Expense(
            projectId = 1, category = ExpenseCategory.refundFee, title = parsed.title!!, amount = parsed.amount!!,
            date = parsed.date ?: d(2026, 6, 3), invoiceDate = parsed.invoiceDate, type = ExpenseType.pdfInvoice,
            dateFrom = parsed.dateFrom, dateTo = parsed.dateTo,
            fromStation = parsed.fromStation, toStation = parsed.toStation
        )
        assertEquals(d(2026, 5, 29), sortDate(expense))
        assertEquals(d(2026, 5, 29), displayDate(expense))
        assertEquals(d(2026, 5, 29) to d(2026, 5, 29), itineraryRange(expense))
    }

    @Test
    fun exportFileNameAndSignatureFollowProjectDate() {
        val base = Project(id = 1, title = "11月新疆", startDate = d(2026, 11, 17), endDate = d(2026, 11, 20))
        assertEquals("11月新疆_发票汇总_20261117.pdf", exportFileName(base))
        val moved = base.copy(startDate = d(2026, 5, 29), endDate = d(2026, 6, 3))
        assertEquals("11月新疆_发票汇总_20260529.pdf", exportFileName(moved))
        assertNotEquals(
            buildExportSignature(base, emptyList(), ExportSettings()),
            buildExportSignature(moved, emptyList(), ExportSettings())
        )
        assertNotEquals(
            buildExportSignature(base, emptyList(), ExportSettings()),
            buildExportSignature(base.copy(title = "改名项目"), emptyList(), ExportSettings())
        )
    }

    @Test
    fun refundAndLuggageKeywordsOverrideFlightTrainCourierHints() {
        val refundAgent = InvoiceParser.parseEInvoice(
            """
            电子发票（普通发票）
            发票号码：25112000000012345678
            开票日期：2026年11月05日
            *经纪代理服务*订票退票服务费 次 1 94.34 6% 5.66
            价税合计（大写） 壹佰圆整 （小写）¥100.00
            备注：机票退票，航班 CA1234 航空运输
            """.trimIndent()
        )
        assertEquals(ExpenseCategory.refundFee, refundAgent.category)

        val refundFeeSimple = InvoiceParser.parseEInvoice(
            """
            电子发票（普通发票）
            发票号码：25112000000012345679
            开票日期：2026年11月06日
            *运输服务*退票费 份 1 80.00 5% 4.00
            价税合计（大写） 捌拾伍圆整 （小写）¥85.00
            备注：铁路退票手续费，车次 G1234
            """.trimIndent()
        )
        assertEquals(ExpenseCategory.refundFee, refundFeeSimple.category)

        val trainRefund = InvoiceParser.parseEInvoice(
            """
            电子发票（铁路电子客票） 退票费
            发票号码：26119100010000123456
            开票日期：2026年10月12日
            西安北站 郑州东站 G1234
            2026年10月10日 08:00开 二等座
            票价：退票费 ¥50.00
            """.trimIndent()
        )
        assertEquals(ExpenseCategory.refundFee, trainRefund.category)

        val luggage = InvoiceParser.parseEInvoice(
            """
            电子发票（普通发票）
            发票号码：25912000000087654321
            开票日期：2026年10月11日
            *运输服务*行李托运费 份 1 150.00 9% 13.50
            价税合计（大写） 壹佰陆拾叁圆伍角整 （小写）¥163.50
            备注：中国航空 CA1234 航班行李托运
            """.trimIndent()
        )
        assertEquals(ExpenseCategory.luggage, luggage.category)

        val paperRefund = InvoiceParser.parsePaperReceipt(
            "发票号码 25112000000012345680\n开票日期 2026年11月05日\n*现代服务*订票服务费\n价税合计 ¥50.00\n航空 机票"
        )
        assertEquals(ExpenseCategory.refundFee, paperRefund.category)

        // 明细清单保持原有快递/打车归类，不被新类别覆盖
        val sfDetail = InvoiceParser.parseEInvoice(
            "顺丰运单明细\n序号 运单号 寄件日期 目的地 金额\n1 SF123 2026-10-01 西安 18.00\n共 1 条"
        )
        assertTrue(sfDetail.isDetail)
        assertEquals(ExpenseCategory.courier, sfDetail.category)

        // 普通类别回归
        val flight = InvoiceParser.parseEInvoice("航空运输电子客票行程单\n开票日期：2026年06月19日\n*运输服务*机票款\n票价合计 ¥860.00")
        assertEquals(ExpenseCategory.flight, flight.category)
        val train = InvoiceParser.parseEInvoice("电子客票 铁路\n开票日期：2026年06月19日\n*运输服务*火车票\n¥123.00")
        assertEquals(ExpenseCategory.ticket, train.category)
        val hotel = InvoiceParser.parseEInvoice("开票日期：2026年06月19日\n*生产生活服务*住宿费\n价税合计 ¥300.00")
        assertEquals(ExpenseCategory.hotel, hotel.category)
    }

    @Test
    fun invoiceCountIgnoresDetailAndFallsBackToOne() {
        val pageCounts = mapOf(
            "/inv.pdf" to 1, "/inv2p.pdf" to 2, "/extra-inv.pdf" to 1, "/detail.pdf" to 0, "/only-detail.pdf" to 0
        )
        val pdfPages: (String) -> Int = { pageCounts[it] ?: 0 }

        // 1. 发票 PDF + 明细 PDF（未合并）→ 1 张
        assertEquals(1, TripSummaryCalculator.countExpenseInvoices(
            expense(ExpenseCategory.taxi, 120.0, files = listOf("/inv.pdf", "/detail.pdf")), pdfPages, fakeIsImage))
        // 2. 已合并：sourceFilePaths=[inv,detail], filePaths=[merged,...] → 1 张（不统计 merged 页）
        assertEquals(1, TripSummaryCalculator.countExpenseInvoices(
            expense(ExpenseCategory.taxi, 120.0, files = listOf("/merged_1.pdf", "/detail.pdf"), sources = listOf("/inv.pdf", "/detail.pdf")),
            pdfPages, fakeIsImage, fakeIsMerged))
        // 3. 纸质发票照片 + 行程单图片 → 1 张
        assertEquals(1, TripSummaryCalculator.countExpenseInvoices(
            expense(ExpenseCategory.hotel, 300.0, files = listOf("/paper.jpg", "/detail.jpg")), pdfPages, fakeIsImage))
        // 4. 无附件/仅支付单号 → 1 张
        assertEquals(1, TripSummaryCalculator.countExpenseInvoices(
            expense(ExpenseCategory.other, 50.0), pdfPages, fakeIsImage))
        // 5. 只有明细清单 PDF → 兜底 1 张
        assertEquals(1, TripSummaryCalculator.countExpenseInvoices(
            expense(ExpenseCategory.other, 50.0, files = listOf("/only-detail.pdf")), pdfPages, fakeIsImage))
        // 6. 主 PDF 2 页发票 + 附加 1 份发票 PDF → 3 张（不计中间明细）
        assertEquals(3, TripSummaryCalculator.countExpenseInvoices(
            expense(ExpenseCategory.food, 500.0, files = listOf("/inv2p.pdf", "/detail.pdf", "/extra-inv.pdf")), pdfPages, fakeIsImage))
    }

    @Test
    fun tripSummaryRowsAllowanceAndTotals() {
        val project = Project(id = 1, title = "西安出差", startDate = d(2026, 11, 10), endDate = d(2026, 11, 14), type = ProjectType.business)
        val list = listOf(
            expense(ExpenseCategory.flight, 1000.0, files = listOf("/f1.pdf"), from = d(2026, 11, 10), to = d(2026, 11, 10)),
            expense(ExpenseCategory.flight, 800.0, files = listOf("/f2.pdf"), from = d(2026, 11, 14), to = d(2026, 11, 14)),
            expense(ExpenseCategory.ticket, 300.0, files = listOf("/t1.pdf", "/detail.pdf"), from = d(2026, 11, 11), to = d(2026, 11, 11)),
            expense(ExpenseCategory.hotel, 600.0, from = d(2026, 11, 11), to = d(2026, 11, 13)),
            expense(ExpenseCategory.refundFee, 60.0, title = "退票费", files = listOf("/r1.pdf")),
            expense(ExpenseCategory.luggage, 120.0, files = listOf("/l1.pdf")),
            expense(ExpenseCategory.food, 240.0, files = listOf("/meal1.pdf")),
            expense(ExpenseCategory.taxi, 80.0, files = listOf("/taxi.pdf", "/taxi-detail.pdf")),
            expense(ExpenseCategory.courier, 20.0),
            expense(ExpenseCategory.other, 50.0)
        )
        // 未设置差旅补助：出差天数按行程来源计算，申领 0 天、金额 0，不计入补助合计
        val mockPdfPages: (String) -> Int = { if (it.contains("detail")) 0 else 1 }
        val noAllowance = TripSummaryCalculator.computeTripSummary(project, list, mockPdfPages, fakeIsImage)!!
        assertEquals(9, noAllowance.rows.size)
        assertEquals(listOf("机票票据", "车票票据", "打车票据", "住宿票票据", "订退票费票据", "行李托运费票据", "餐饮费票据", "其他票据", "差旅补助"),
            noAllowance.rows.map { it.label })
        assertEquals(2, noAllowance.rows[0].ticketCount)
        assertEquals(1800.0, noAllowance.rows[0].amount, 0.001)
        assertEquals(1, noAllowance.rows[1].ticketCount)
        // 打车票据单独成行，位于车票行下方，不再并入其他票据
        assertEquals(1, noAllowance.rows[2].ticketCount)
        assertEquals(80.0, noAllowance.rows[2].amount, 0.001)
        assertEquals(1, noAllowance.rows[3].ticketCount) // 住宿无附件按 1 张
        assertEquals(1, noAllowance.rows[4].ticketCount)
        assertEquals(60.0, noAllowance.rows[4].amount, 0.001)
        assertEquals(1, noAllowance.rows[5].ticketCount)
        assertEquals(1, noAllowance.rows[6].ticketCount)
        // 其他票据仅含快递物流与其他类别（打车已单列）
        assertEquals(2, noAllowance.rows[7].ticketCount) // 快递兜底1 + 其他兜底1
        assertEquals(70.0, noAllowance.rows[7].amount, 0.001)
        // 差旅补助位于最后一行（其他票据下方）
        assertEquals(5, noAllowance.rows[8].tripDays) // 11-10 至 11-14
        assertEquals(0, noAllowance.rows[8].claimDays)
        assertEquals(0.0, noAllowance.rows[8].amount, 0.001)
        assertNull(noAllowance.rows[8].ticketCount)
        assertEquals(10, noAllowance.totalTicketCount) // 2+1+1+1+1+1+1+2
        assertEquals(1800.0 + 300.0 + 80.0 + 600.0 + 60.0 + 120.0 + 240.0 + 70.0, noAllowance.totalAmount, 0.001)
        assertFalse(noAllowance.allowanceConfigured)
        assertEquals("2026-11-10 至 2026-11-14", noAllowance.dateRangeText)
        // 其他票据明细用于备注：快递物流 20、其他 50；未设置补助时备注只列其他票据
        assertEquals(listOf("快递物流", "其他"), noAllowance.otherItems.map { it.title })
        assertEquals(listOf(20.0, 50.0), noAllowance.otherItems.map { it.amount })
        assertEquals("备注：其他票据含：快递物流 ¥20.00、其他 ¥50.00。", TripSummaryCalculator.summaryRemark(noAllowance))

        // 保存差旅补助：100 元/天，仅路途与住宿（去程1 + 回程1 + 车票1 + 住宿3天区间11~13内非重叠日期 → 由计算器精确判定）
        val cfg = AllowanceConfig(100.0, true)
        val savedAllowance = expense(
            ExpenseCategory.allowance,
            AllowanceCalculator.compute(list, cfg).amount,
            notes = AllowanceCalculator.encodeNotes(cfg)
        )
        val withAllowance = TripSummaryCalculator.computeTripSummary(project, list + savedAllowance, mockPdfPages, fakeIsImage)!!
        val expectedR = AllowanceCalculator.compute(list + savedAllowance, cfg)
        assertTrue(withAllowance.allowanceConfigured)
        assertEquals(100.0, withAllowance.allowanceDailyAmount!!, 0.001)
        assertEquals(expectedR.totalTripDays, withAllowance.rows[8].tripDays)
        assertEquals(expectedR.eligibleDays, withAllowance.rows[8].claimDays)
        assertEquals(expectedR.amount, withAllowance.rows[8].amount, 0.001)
        assertEquals(noAllowance.totalTicketCount, withAllowance.totalTicketCount) // 补助不计张数
        assertEquals(noAllowance.totalAmount + expectedR.amount, withAllowance.totalAmount, 0.001)
        assertEquals(withAllowance.totalAmount, TripSummaryCalculator.totalAmountOfExpenses(list + savedAllowance, ProjectType.business), 0.001)
        // 同时有其他票据与每天补助设置时，备注两段都列出
        assertEquals(
            "备注：其他票据含：快递物流 ¥20.00、其他 ¥50.00；差旅补助每天 ¥100.00。",
            TripSummaryCalculator.summaryRemark(withAllowance)
        )

        // 只有补助、没有其他票据时：备注只写每天补助金额
        val onlyAllowance = TripSummaryCalculator.computeTripSummary(project, listOf(savedAllowance), mockPdfPages, fakeIsImage)!!
        assertTrue(onlyAllowance.otherItems.isEmpty())
        assertEquals("备注：差旅补助每天 ¥100.00。", TripSummaryCalculator.summaryRemark(onlyAllowance))

        // 没有其他票据也没有补助设置时：不显示备注
        val plain = TripSummaryCalculator.computeTripSummary(
            project,
            listOf(expense(ExpenseCategory.flight, 1000.0, files = listOf("/f1.pdf"), from = d(2026, 11, 10), to = d(2026, 11, 10))),
            mockPdfPages, fakeIsImage
        )!!
        assertTrue(plain.otherItems.isEmpty())
        assertFalse(plain.allowanceConfigured)
        assertNull(TripSummaryCalculator.summaryRemark(plain))

        // 日常项目不生成统计页，且日常总报销不含历史 allowance
        assertNull(TripSummaryCalculator.computeTripSummary(project.copy(type = ProjectType.daily), list, { 1 }, fakeIsImage))
        assertEquals(100.0, TripSummaryCalculator.totalAmountOfExpenses(listOf(expense(ExpenseCategory.taxi, 100.0), savedAllowance), ProjectType.daily), 0.001)
        // 全空项目不生成统计页
        assertNull(TripSummaryCalculator.computeTripSummary(project, emptyList(), { 1 }, fakeIsImage))
        // 仅有补助记录也可以生成统计页
        assertNotNull(TripSummaryCalculator.computeTripSummary(project, listOf(savedAllowance), { 1 }, fakeIsImage))
    }

    @Test
    fun exportSettingsDefaultAndSignature() {
        assertTrue(ExportSettings().businessSummary)
        val p = Project(id = 1, title = "p", startDate = d(2026, 11, 10), type = ProjectType.business)
        val base = buildExportSignature(p, emptyList(), ExportSettings())
        assertNotEquals(base, buildExportSignature(p, emptyList(), ExportSettings(businessSummary = false)))
    }
}

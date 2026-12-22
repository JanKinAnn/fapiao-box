package com.tyco.fapiao_box

import com.tyco.fapiao_box.model.*
import com.tyco.fapiao_box.service.InvoiceParser
import com.tyco.fapiao_box.service.PdfService
import com.tyco.fapiao_box.service.StampMode
import com.tyco.fapiao_box.service.UpdateService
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
        assertEquals(StampMode.invoiceCorner, PdfService.stampModeForExpense(ExpenseCategory.transport, listOf("1", "2")))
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
    fun modelHelpers() {
        assertEquals(ExpenseCategory.hotel, ExpenseCategory.fromName("hotel"))
        assertEquals(ExpenseCategory.other, ExpenseCategory.fromName("unknown"))
        assertEquals("1 年", durationLabel("year"))
        assertEquals("2026-12-31", formatExpiryDate("2026-12-31T10:00:00Z"))
        assertEquals(2026, Calendar.getInstance().apply { time = parseIsoDate("2026-12-31T10:00:00.000Z")!! }.get(Calendar.YEAR))
    }
}
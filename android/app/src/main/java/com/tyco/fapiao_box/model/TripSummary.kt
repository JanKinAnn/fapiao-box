package com.tyco.fapiao_box.model

import java.text.SimpleDateFormat
import java.util.Locale

data class TripSummaryRow(
    val label: String,
    val ticketCount: Int?,
    val tripDays: Int?,
    val claimDays: Int?,
    val amount: Double
)

/** 统计页「其他票据」明细：费用事项名称与金额（用于备注说明）。 */
data class TripSummaryOtherItem(
    val title: String,
    val amount: Double
)

data class TripSummaryData(
    val projectTitle: String,
    val dateRangeText: String,
    val allowanceDailyAmount: Double?,
    val allowanceConfigured: Boolean,
    val otherItems: List<TripSummaryOtherItem>,
    val rows: List<TripSummaryRow>,
    val totalTicketCount: Int,
    val totalAmount: Double
)

object TripSummaryCalculator {
    private fun round2(v: Double): Double = kotlin.math.round(v * 100.0) / 100.0

    /**
     * 统计单笔非补助费用的发票张数：只计发票，不计行程单/明细清单；没有发票的项目按 1 张计。
     * pdfInvoicePages(path) 返回该 PDF 中判定为发票的页数（由 PDF 解析层提供）。
     */
    fun countExpenseInvoices(
        e: Expense,
        pdfInvoicePages: (String) -> Int,
        isImage: (String) -> Boolean,
        isMerged: (String) -> Boolean = { false }
    ): Int {
        val src = e.sourceFilePaths
        var count = 0
        if (src.isNotEmpty()) {
            // 已合并场景：sourceFilePaths = [主发票, 明细清单]；主发票至少 1 张，明细清单本身不计，仅统计额外附加发票
            val main = src.first()
            count += if (isImage(main)) 1 else maxOf(1, pdfInvoicePages(main))
            val srcSet = src.toSet()
            val extras = e.filePaths.filter { !isMerged(it) && !srcSet.contains(it) }
            for (p in extras) {
                if (!isImage(p)) count += pdfInvoicePages(p).coerceAtLeast(0)
            }
        } else if (e.filePaths.isNotEmpty()) {
            // 未合并场景：首文件为主发票候选（图片计 1，PDF 至少 1），其余 PDF 只累加发票页、图片不重复计
            val main = e.filePaths.first()
            count += if (isImage(main)) 1 else maxOf(1, pdfInvoicePages(main))
            for (p in e.filePaths.drop(1)) {
                if (!isImage(p)) count += pdfInvoicePages(p).coerceAtLeast(0)
            }
        }
        return maxOf(1, count)
    }

    fun computeTripSummary(
        project: Project,
        expenses: List<Expense>,
        pdfInvoicePages: (String) -> Int,
        isImage: (String) -> Boolean,
        isMerged: (String) -> Boolean = { false }
    ): TripSummaryData? {
        if (project.type != ProjectType.business) return null
        val nonAllowance = expenses.filter { it.category != ExpenseCategory.allowance }
        val allowanceExpense = expenses.firstOrNull { it.category == ExpenseCategory.allowance }
        if (nonAllowance.isEmpty() && allowanceExpense == null) return null

        val allowanceResult = AllowanceCalculator.compute(expenses, AllowanceCalculator.configFrom(allowanceExpense))

        fun row(label: String, categories: Set<ExpenseCategory>): TripSummaryRow {
            val items = nonAllowance.filter { categories.contains(it.category) }
            val count = items.sumOf { countExpenseInvoices(it, pdfInvoicePages, isImage, isMerged) }
            val amount = round2(items.sumOf { it.amount })
            return TripSummaryRow(label = label, ticketCount = count, tripDays = null, claimDays = null, amount = amount)
        }

        val flightRow = row("机票票据", setOf(ExpenseCategory.flight))
        val ticketRow = row("车票票据", setOf(ExpenseCategory.ticket))
        val taxiRow = row("打车票据", setOf(ExpenseCategory.taxi))
        val hotelRow = row("住宿票票据", setOf(ExpenseCategory.hotel))
        val refundRow = row("订退票费票据", setOf(ExpenseCategory.refundFee))
        val luggageRow = row("行李托运费票据", setOf(ExpenseCategory.luggage))
        val foodRow = row("餐饮费票据", setOf(ExpenseCategory.food))

        val explicit = setOf(
            ExpenseCategory.flight, ExpenseCategory.ticket, ExpenseCategory.taxi, ExpenseCategory.hotel,
            ExpenseCategory.refundFee, ExpenseCategory.luggage, ExpenseCategory.food,
            ExpenseCategory.allowance
        )
        val otherCategories = ExpenseCategory.values().toSet() - explicit
        val otherRow = row("其他票据", otherCategories)
        val otherItems = nonAllowance
            .filter { otherCategories.contains(it.category) }
            .map { TripSummaryOtherItem(title = it.title.ifBlank { it.category.label }, amount = round2(it.amount)) }

        val allowanceRow = TripSummaryRow(
            label = "差旅补助",
            ticketCount = null,
            tripDays = allowanceResult.totalTripDays,
            claimDays = if (allowanceExpense != null) allowanceResult.eligibleDays else 0,
            amount = round2(allowanceExpense?.amount ?: 0.0)
        )

        val rows = listOf(flightRow, ticketRow, taxiRow, hotelRow, refundRow, luggageRow, foodRow, otherRow, allowanceRow)
        val totalTicketCount = rows.sumOf { it.ticketCount ?: 0 }
        val totalAmount = round2(rows.sumOf { it.amount })

        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val start = allowanceResult.tripStart ?: project.startDate
        val end = allowanceResult.tripEnd ?: project.endDate ?: project.startDate
        val dateRangeText = "${fmt.format(start)} 至 ${fmt.format(end)}"

        return TripSummaryData(
            projectTitle = project.title,
            dateRangeText = dateRangeText,
            allowanceDailyAmount = if (allowanceExpense != null) allowanceResult.config.dailyAmount else null,
            allowanceConfigured = allowanceExpense != null,
            otherItems = otherItems,
            rows = rows,
            totalTicketCount = totalTicketCount,
            totalAmount = totalAmount
        )
    }

    fun totalAmountOfExpenses(expenses: List<Expense>, projectType: ProjectType): Double {
        val nonAllowance = expenses.filter { it.category != ExpenseCategory.allowance }.sumOf { it.amount }
        val allowance = if (projectType == ProjectType.business) {
            expenses.filter { it.category == ExpenseCategory.allowance }.sumOf { it.amount }
        } else 0.0
        return round2(nonAllowance + allowance)
    }

    /**
     * 统计页底部「备注」文案：说明「其他票据」包含的费用事项（名称与金额）以及已设置的每天差旅补助金额。
     * 既没有其他票据、也没有保存差旅补助设置时返回 null，页面不显示备注。
     */
    fun summaryRemark(data: TripSummaryData): String? {
        val parts = mutableListOf<String>()
        if (data.otherItems.isNotEmpty()) {
            val items = data.otherItems.joinToString("、") {
                "${it.title} ¥${String.format(Locale.US, "%,.2f", it.amount)}"
            }
            parts += "其他票据含：$items"
        }
        val daily = data.allowanceDailyAmount
        if (data.allowanceConfigured && daily != null) {
            parts += "差旅补助每天 ¥${String.format(Locale.US, "%,.2f", daily)}"
        }
        if (parts.isEmpty()) return null
        return "备注：" + parts.joinToString("；") + "。"
    }
}

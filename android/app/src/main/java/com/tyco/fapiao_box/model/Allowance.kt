package com.tyco.fapiao_box.model

import org.json.JSONObject
import java.util.Calendar
import java.util.Date

/** 差旅补助设置；保存在 category=allowance 的 Expense.notes JSON 中。 */
data class AllowanceConfig(
    val dailyAmount: Double = AllowanceCalculator.DEFAULT_DAILY_AMOUNT,
    val onlyTravelAndHotel: Boolean = false
)

data class AllowanceSource(
    val category: ExpenseCategory,
    val title: String,
    val from: Date,
    val to: Date,
    val dateText: String
)

data class AllowanceResult(
    val config: AllowanceConfig = AllowanceConfig(),
    val tripStart: Date? = null,
    val tripEnd: Date? = null,
    val totalTripDays: Int = 0,
    val eligibleDays: Int = 0,
    val amount: Double = 0.0,
    val claimDates: List<Date> = emptyList(),
    val sources: List<AllowanceSource> = emptyList()
)

/**
 * 差旅补助计算：
 * - 出差总天数：火车/机票/住宿的最早开始日到最晚结束日（含首尾）。
 * - 仅计算路途和住宿时：只取各段火车/航班在途日期与住宿入住至退房日期的并集（含首尾）。
 * - 退票费记录不计入行程。
 */
object AllowanceCalculator {
    const val DEFAULT_DAILY_AMOUNT = 100.0

    fun encodeNotes(config: AllowanceConfig): String = JSONObject()
        .put("allowance", true)
        .put("dailyAmount", config.dailyAmount)
        .put("onlyTravelAndHotel", config.onlyTravelAndHotel)
        .toString()

    fun configFrom(expense: Expense?): AllowanceConfig {
        val raw = expense?.notes?.trim().orEmpty()
        if (raw.startsWith("{")) {
            try {
                val o = JSONObject(raw)
                val daily = o.optDouble("dailyAmount", DEFAULT_DAILY_AMOUNT)
                return AllowanceConfig(
                    dailyAmount = if (daily.isFinite() && daily > 0) daily else DEFAULT_DAILY_AMOUNT,
                    onlyTravelAndHotel = o.optBoolean("onlyTravelAndHotel", false)
                )
            } catch (_: Exception) {}
        }
        return AllowanceConfig()
    }

    fun compute(expenses: List<Expense>, config: AllowanceConfig = AllowanceConfig()): AllowanceResult {
        val daily = if (config.dailyAmount.isFinite() && config.dailyAmount > 0) config.dailyAmount else 0.0
        val sources = expenses.mapNotNull { e ->
            if (e.category != ExpenseCategory.hotel && e.category != ExpenseCategory.ticket && e.category != ExpenseCategory.flight) return@mapNotNull null
            if (e.title.contains("退票") || e.amount < 0) return@mapNotNull null
            val from = startOfDay(e.dateFrom ?: e.invoiceDate ?: e.date)
            var to = startOfDay(e.dateTo ?: e.dateFrom ?: e.invoiceDate ?: e.date)
            if (to.before(from)) to = from
            AllowanceSource(
                category = e.category,
                title = e.title,
                from = from,
                to = to,
                dateText = if (dateKey(from) == dateKey(to)) dateKey(from) else "${dateKey(from)} ~ ${dateKey(to)}"
            )
        }.sortedWith(compareBy<AllowanceSource>({ it.from.time }, { it.to.time }, { it.category.ordinal }))

        if (sources.isEmpty()) return AllowanceResult(config = config)

        val tripStart = sources.minOf { it.from }
        val tripEnd = sources.maxOf { it.to }
        val allDays = eachDay(tripStart, tripEnd)
        val claimKeys = linkedSetOf<String>()
        if (config.onlyTravelAndHotel) {
            for (s in sources) for (d in eachDay(s.from, s.to)) claimKeys.add(dateKey(d))
        } else {
            for (d in allDays) claimKeys.add(dateKey(d))
        }
        val claimDates = allDays.filter { dateKey(it) in claimKeys }
        val amount = Math.round(daily * claimDates.size * 100.0) / 100.0
        return AllowanceResult(
            config = config.copy(dailyAmount = daily),
            tripStart = tripStart,
            tripEnd = tripEnd,
            totalTripDays = allDays.size,
            eligibleDays = claimDates.size,
            amount = amount,
            claimDates = claimDates,
            sources = sources
        )
    }

    private fun startOfDay(d: Date): Date = Calendar.getInstance().apply {
        time = d
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.time

    private fun dateKey(d: Date): String = dayString(d)

    private fun eachDay(from: Date, to: Date): List<Date> {
        val start = startOfDay(from)
        val end = startOfDay(to)
        if (end.before(start)) return emptyList()
        val out = mutableListOf<Date>()
        val cal = Calendar.getInstance().apply { time = start }
        while (!cal.time.after(end)) {
            out.add(cal.time)
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return out
    }
}
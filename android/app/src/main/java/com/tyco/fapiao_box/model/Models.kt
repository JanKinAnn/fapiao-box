package com.tyco.fapiao_box.model

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExpenseCategory(val label: String, val color: Long) {
    ticket("车票", 0xFF1971C2),
    flight("机票", 0xFF1C7ED6),
    refundFee("订退票费", 0xFFD9480F),
    luggage("行李托运费", 0xFF5F3DC4),
    taxi("打车", 0xFF7048E8),
    courier("快递物流", 0xFF0B7285),
    hotel("住宿", 0xFF0C8599),
    allowance("差旅补助", 0xFF2B8A3E),
    food("餐饮", 0xFFE8590C),
    purchase("采购", 0xFFD6336C),
    other("其他", 0xFF868E96);

    companion object {
        fun fromName(name: String?): ExpenseCategory = when (name) {
            "transport" -> ticket // 兼容旧版本数据库里的「交通」分类
            else -> entries.firstOrNull { it.name == name } ?: other
        }

        /** 可按项目类型选择的费用类别（永远不含差旅补助）。 */
        fun categoriesFor(type: ProjectType): List<ExpenseCategory> = when (type) {
            ProjectType.business -> listOf(ticket, flight, refundFee, luggage, hotel, taxi, courier, food, other)
            ProjectType.daily -> listOf(taxi, courier, purchase, other)
        }

        /** 按项目类型显示类别名；日常历史遗留类别保留原名称，便于识别旧数据。 */
        fun displayLabel(category: ExpenseCategory, type: ProjectType): String = when {
            type == ProjectType.daily && category == taxi -> "市内交通（打车）"
            type == ProjectType.daily && category == courier -> "快递"
            type == ProjectType.daily && category == purchase -> "采购"
            type == ProjectType.daily && category == other -> "其他"
            else -> category.label
        }

        /** 编辑旧记录时，日常项目里不在日常类别集合的分类归一到「其他」。 */
        fun normalizeForProject(category: ExpenseCategory, type: ProjectType): ExpenseCategory {
            if (type == ProjectType.business) return category
            return if (category in categoriesFor(type)) category else other
        }
    }
}

enum class ExpenseType(val label: String) {
    pdfInvoice("电子发票"),
    paperInvoice("纸质发票"),
    manual("手动记录");

    companion object {
        fun fromName(name: String?): ExpenseType = entries.firstOrNull { it.name == name } ?: manual
    }
}

enum class ProjectType(val label: String) {
    business("出差"),
    daily("日常");

    companion object {
        fun fromName(name: String?): ProjectType = entries.firstOrNull { it.name == name } ?: business
    }
}

fun dayString(d: Date): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d)
fun parseIsoDate(s: String?): Date? {
    if (s.isNullOrBlank()) return null
    val t = s.trim()
    val utc = java.util.TimeZone.getTimeZone("UTC")
    val patterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSS", "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd"
    )
    for ((i, p) in patterns.withIndex()) {
        try {
            val f = SimpleDateFormat(p, Locale.US)
            if (i >= 2 && p.endsWith("'Z'")) f.timeZone = utc
            return f.parse(if (p.contains("XXX")) t.replace("Z", "+00:00") else t)
        } catch (_: Exception) {}
    }
    return null
}

fun parseDay(s: String?): Date? {
    if (s.isNullOrBlank()) return null
    return try {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(s.take(10))
    } catch (_: Exception) {
        parseIsoDate(s)
    }
}

fun today(): Date = Date()

data class Project(
    val id: Long? = null,
    val title: String,
    val purpose: String? = null,
    val startDate: Date,
    val endDate: Date? = null,
    val type: ProjectType = ProjectType.business,
    val reimbursed: Boolean = false,
    val createdAt: Date = Date()
)

data class Expense(
    val id: Long? = null,
    val projectId: Long,
    val category: ExpenseCategory,
    val title: String,
    val amount: Double,
    val date: Date,
    val invoiceDate: Date? = null,
    val vendor: String? = null,
    val type: ExpenseType,
    val filePaths: List<String> = emptyList(),
    val sourceFilePaths: List<String> = emptyList(),
    val paymentNo: String? = null,
    val paymentNos: List<String> = emptyList(),
    val paymentAmounts: List<Double?> = emptyList(),
    val dateFrom: Date? = null,
    val dateTo: Date? = null,
    val fromStation: String? = null,
    val toStation: String? = null,
    val notes: String? = null
)

/** 这些类别允许使用实际行程/入住/发生日期参与排序与展示。 */
fun supportsItineraryDate(category: ExpenseCategory): Boolean =
    category == ExpenseCategory.hotel || category == ExpenseCategory.ticket ||
        category == ExpenseCategory.flight || category == ExpenseCategory.taxi ||
        category == ExpenseCategory.refundFee

/** 排序使用的主日期：实际开始日期优先，其次开票日期，最后兼容旧记录 date。 */
fun sortDate(e: Expense): Date = (if (supportsItineraryDate(e.category)) e.dateFrom else null) ?: e.invoiceDate ?: e.date

/** 列表/空白贴票页展示的主日期，与排序口径一致。 */
fun displayDate(e: Expense): Date = sortDate(e)

/** 有实际区间时返回 (起, 止)，否则返回 null。 */
fun itineraryRange(e: Expense): Pair<Date, Date>? {
    if (!supportsItineraryDate(e.category)) return null
    if (e.dateFrom == null && e.dateTo == null) return null
    val from = e.dateFrom ?: e.dateTo!!
    val to = e.dateTo ?: from
    return if (to.before(from)) from to from else from to to
}

// ---------- 账号状态 ----------

data class Entitlements(val customPrefix: Boolean, val customMailboxConfig: Boolean) {
    fun toJson(): JSONObject = JSONObject().put("customPrefix", customPrefix).put("customMailboxConfig", customMailboxConfig)
    companion object {
        fun fromJson(o: JSONObject?): Entitlements = Entitlements(
            customPrefix = o?.optBoolean("customPrefix", false) ?: false,
            customMailboxConfig = o?.optBoolean("customMailboxConfig", false) ?: false
        )
    }
}

data class MailboxConfig(
    val status: String,
    val address: String? = null,
    val username: String? = null,
    val password: String? = null,
    val imapHost: String? = null,
    val imapPort: Int? = null,
    val imapSsl: Boolean = true
) {
    // 迁移 Cloudflare 后服务端只下发状态（active/pending），不再下发 IMAP 连接信息
    val isReady: Boolean
        get() = status == "active"

    fun toJson(): JSONObject = JSONObject()
        .put("status", status).put("address", address ?: JSONObject.NULL)
        .put("username", username ?: JSONObject.NULL).put("password", password ?: JSONObject.NULL)
        .put("imapHost", imapHost ?: JSONObject.NULL).put("imapPort", imapPort ?: JSONObject.NULL)
        .put("imapSsl", imapSsl)

    companion object {
        fun fromJson(o: JSONObject?): MailboxConfig? {
            if (o == null) return null
            return MailboxConfig(
                status = o.optString("status", "pending"),
                address = o.optStringOrNull("address"),
                username = o.optStringOrNull("username"),
                password = o.optStringOrNull("password"),
                imapHost = o.optStringOrNull("imapHost"),
                imapPort = if (o.has("imapPort") && !o.isNull("imapPort")) o.optInt("imapPort") else null,
                imapSsl = o.optBoolean("imapSsl", true)
            )
        }
    }
}

data class PrefixChangeQuota(
    val limit: Int = 3, val used: Int = 0, val remaining: Int = 3,
    val resetsAt: String? = null, val resetDate: String? = null
) {
    val isExhausted: Boolean get() = remaining <= 0
    fun toJson(): JSONObject = JSONObject().put("limit", limit).put("used", used)
        .put("remaining", remaining).put("resetsAt", resetsAt ?: JSONObject.NULL).put("resetDate", resetDate ?: JSONObject.NULL)
    companion object {
        fun fromJson(o: JSONObject): PrefixChangeQuota {
            val limit = o.optInt("limit", 3)
            val used = o.optInt("used", 0)
            val remaining = if (o.has("remaining")) o.optInt("remaining") else maxOf(0, limit - used)
            return PrefixChangeQuota(limit, used, remaining, o.optStringOrNull("resetsAt"), o.optStringOrNull("resetDate"))
        }
    }
}

data class MailAccount(
    val assignedAddress: String? = null,
    val originalAddress: String? = null,
    val prefixLocked: Boolean = false,
    val customPrefix: String? = null,
    val adminPrefix: String? = null,
    val domain: String? = null,
    val prefixChange: PrefixChangeQuota? = null,
    val mailbox: MailboxConfig? = null
) {
    val effectiveMailDomain: String
        get() {
            val d = domain?.trim().orEmpty()
            if (d.isNotEmpty()) return d
            val addr = (assignedAddress ?: originalAddress ?: "").trim()
            val at = addr.indexOf('@')
            return if (at >= 0 && at + 1 < addr.length) addr.substring(at + 1) else ""
        }
    val hasAdminPrefix: Boolean get() = !adminPrefix.isNullOrEmpty()
    val hasCustomPrefix: Boolean get() = !customPrefix.isNullOrEmpty()
    val canResetPrefix: Boolean get() = hasAdminPrefix || hasCustomPrefix
    val hasDifferentOriginal: Boolean get() = !originalAddress.isNullOrEmpty() && originalAddress != assignedAddress
    val changeQuota: PrefixChangeQuota get() = prefixChange ?: PrefixChangeQuota()

    fun toJson(): JSONObject = JSONObject()
        .put("assignedAddress", assignedAddress ?: JSONObject.NULL)
        .put("originalAddress", originalAddress ?: JSONObject.NULL)
        .put("defaultAddress", originalAddress ?: JSONObject.NULL)
        .put("prefixLocked", prefixLocked)
        .put("customPrefix", customPrefix ?: JSONObject.NULL)
        .put("adminPrefix", adminPrefix ?: JSONObject.NULL)
        .put("domain", domain ?: JSONObject.NULL)
        .put("prefixChange", prefixChange?.toJson() ?: JSONObject.NULL)
        .put("mailbox", mailbox?.toJson() ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject?): MailAccount {
            if (o == null) return MailAccount()
            val original = o.optStringOrNull("originalAddress")?.trim()?.takeIf { it.isNotEmpty() }
                ?: o.optStringOrNull("defaultAddress")?.trim()?.takeIf { it.isNotEmpty() }
            return MailAccount(
                assignedAddress = o.optStringOrNull("assignedAddress"),
                originalAddress = original,
                prefixLocked = o.optBoolean("prefixLocked", false),
                customPrefix = o.optStringOrNull("customPrefix"),
                adminPrefix = o.optStringOrNull("adminPrefix"),
                domain = o.optStringOrNull("domain"),
                prefixChange = o.optJSONObject("prefixChange")?.let { PrefixChangeQuota.fromJson(it) },
                mailbox = MailboxConfig.fromJson(o.optJSONObject("mailbox"))
            )
        }
    }
}

data class Purchase(
    val purchasedAt: String? = null,
    val expiresAt: String? = null,
    val duration: String? = null
) {
    fun toJson(): JSONObject = JSONObject().put("purchasedAt", purchasedAt ?: JSONObject.NULL)
        .put("expiresAt", expiresAt ?: JSONObject.NULL).put("duration", duration ?: JSONObject.NULL)
    companion object {
        fun fromJson(o: JSONObject?): Purchase = Purchase(
            purchasedAt = o?.optStringOrNull("purchasedAt"),
            expiresAt = o?.optStringOrNull("expiresAt"),
            duration = o?.optStringOrNull("duration")
        )
    }
}

data class UserState(
    val id: Long,
    val email: String,
    val nickname: String? = null,
    val mustChangePassword: Boolean = false,
    val plan: String = "free",
    val planExpired: Boolean = false,
    val entitlements: Entitlements = Entitlements(false, false),
    val mailAccount: MailAccount = MailAccount(),
    val purchase: Purchase = Purchase()
) {
    val isPaid: Boolean get() = plan == "paid"
    val mailAddress: String? get() = mailAccount.assignedAddress

    fun toJson(): JSONObject = JSONObject().put("id", id).put("email", email)
        .put("nickname", nickname ?: JSONObject.NULL)
        .put("mustChangePassword", mustChangePassword).put("plan", plan)
        .put("planExpired", planExpired)
        .put("entitlements", entitlements.toJson())
        .put("mailAccount", mailAccount.toJson())
        .put("purchase", purchase.toJson())

    companion object {
        fun fromJson(o: JSONObject): UserState = UserState(
            id = o.optLong("id"),
            email = o.optString("email"),
            nickname = o.optStringOrNull("nickname"),
            mustChangePassword = o.optBoolean("mustChangePassword", false),
            plan = o.optString("plan", "free"),
            planExpired = o.optBoolean("planExpired", false),
            entitlements = Entitlements.fromJson(o.optJSONObject("entitlements")),
            mailAccount = MailAccount.fromJson(o.optJSONObject("mailAccount")),
            purchase = Purchase.fromJson(o.optJSONObject("purchase"))
        )
    }
}

fun durationLabel(duration: String?): String = when (duration) {
    "month" -> "1 个月"
    "year" -> "1 年"
    "forever" -> "永久"
    else -> ""
}

fun formatExpiryDate(iso: String?): String? {
    if (iso.isNullOrEmpty()) return null
    return try {
        val d = parseIsoDate(iso)
        if (d == null) null else SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d)
    } catch (_: Exception) {
        null
    }
}

fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key)
}

fun JSONObject.optIntOrNull(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return optInt(key)
}

/** 解析后的发票信息（文本/OCR 通用）。 */
data class ParsedInvoice(
    val title: String? = null,
    val amount: Double? = null,
    val date: Date? = null,
    val invoiceDate: Date? = null,
    val vendor: String? = null,
    val category: ExpenseCategory? = null,
    val dateFrom: Date? = null,
    val dateTo: Date? = null,
    /** 住宿日期由「共 N 天 + 开票日期」推测，UI 应提示核对。 */
    val dateGuessed: Boolean = false,
    val fromStation: String? = null,
    val toStation: String? = null,
    val notes: String? = null,
    val isDidi: Boolean = false,
    val invoiceNo: String? = null,
    val trainNo: String? = null,
    val isDetail: Boolean = false,
    val rideCount: Int? = null
)

data class PaymentVoucherInfo(
    val no: String? = null,
    val noLabel: String? = null,
    val amount: Double? = null,
    val date: Date? = null
)
data class UnreimbursedOverview(
    val yearBusiness: Double,
    val yearDaily: Double,
    val prevYearTotal: Double,
    val earlierYearsTotal: Double
) {
    val yearTotal: Double get() = yearBusiness + yearDaily
}

/** 纯函数：按「项目起始年份 + 项目类型」汇总未报销金额（rows 元素为 (年份字符串, type名称, 金额)）。 */
fun computeUnreimbursedOverview(rows: List<Triple<String, String, Double>>, currentYear: Int): UnreimbursedOverview {
    var yb = 0.0
    var yd = 0.0
    var prev = 0.0
    var earlier = 0.0
    for ((yrStr, type, amt) in rows) {
        val yr = yrStr.trim().take(4).toIntOrNull() ?: continue
        val safe = if (amt.isFinite()) amt else 0.0
        when {
            yr == currentYear -> if (type == "daily") yd += safe else yb += safe
            yr == currentYear - 1 -> prev += safe
            yr < currentYear - 1 -> earlier += safe
        }
    }
    return UnreimbursedOverview(yb, yd, prev, earlier)
}


/** 在数据库最新记录基础上仅更新支付凭证字段（口径与保存时一致），避免覆盖后台已合并的 PDF 路径、开票日期等其它字段。 */
fun applyPaymentVouchersToExpense(latest: Expense, vouchers: List<Pair<String?, Double?>>): Expense {
    // 保留「无单号仅有金额」的凭证（空串占位），paymentNo 存第一条非空单号；展示/盖章时再过滤空占位
    return latest.copy(
        paymentNo = vouchers.firstOrNull { !it.first.isNullOrBlank() }?.first,
        paymentNos = vouchers.map { it.first ?: "" },
        paymentAmounts = vouchers.map { it.second }
    )
}

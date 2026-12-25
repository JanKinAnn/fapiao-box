package com.tyco.fapiao_box.service

import android.content.Context
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.data.FileStore
import com.tyco.fapiao_box.model.Expense
import com.tyco.fapiao_box.model.ExpenseCategory
import com.tyco.fapiao_box.model.Project
import com.tyco.fapiao_box.model.ProjectType
import com.tyco.fapiao_box.model.TripSummaryCalculator
import com.tyco.fapiao_box.model.displayDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale

/** 合并导出 PDF 的设置项。 */
data class ExportSettings(
    val stampPaymentNo: Boolean = true,
    val blankTicketPages: Boolean = true,
    val businessSummary: Boolean = true
)

data class ExportOutcome(
    val path: String,
    val fileName: String,
    val totalAttachments: Int,
    val totalAmount: Double,
    val projectTitle: String
)

private const val EXPORT_PREFS = "fapiao_export_settings"

fun loadExportSettings(context: Context): ExportSettings {
    val p = context.getSharedPreferences(EXPORT_PREFS, Context.MODE_PRIVATE)
    return ExportSettings(
        stampPaymentNo = p.getBoolean("stamp_payment_no", true),
        blankTicketPages = p.getBoolean("blank_ticket_pages", true),
        businessSummary = p.getBoolean("business_summary", true)
    )
}

fun saveExportSettings(context: Context, settings: ExportSettings) {
    context.getSharedPreferences(EXPORT_PREFS, Context.MODE_PRIVATE).edit()
        .putBoolean("stamp_payment_no", settings.stampPaymentNo)
        .putBoolean("blank_ticket_pages", settings.blankTicketPages)
        .putBoolean("business_summary", settings.businessSummary)
        .apply()
}

/**
 * 实际参与合并的附件路径：已合并的发票+明细默认直接用 merged 文件（其中已盖印）；
 * 关闭盖印时改用原始发票和明细重建，否则已烙进 merged 文件的印章无法去掉。
 */
internal fun exportSourcePaths(e: Expense, stampPaymentNo: Boolean): List<String> {
    val merged = e.filePaths.isNotEmpty() && FileStore.isMergedInvoicePath(e.filePaths.first()) && e.sourceFilePaths.isNotEmpty()
    if (!merged || stampPaymentNo) return e.filePaths
    val src = e.sourceFilePaths.toSet()
    return e.sourceFilePaths + e.filePaths.drop(1).filter { !FileStore.isMergedInvoicePath(it) && it !in src }
}

internal fun exportFileName(p: Project): String {
    val safeTitle = p.title.replace(Regex("""[\\/:*?"<>|\s]+"""), "_")
    val dateStr = SimpleDateFormat("yyyyMMdd", Locale.US).format(p.startDate)
    return "${safeTitle}_发票汇总_$dateStr.pdf"
}

internal fun buildExportSignature(p: Project, list: List<Expense>, settings: ExportSettings): String {
    val md = MessageDigest.getInstance("SHA-256")
    val sb = StringBuilder("native-v2|")
    sb.append(p.title).append('|').append(p.purpose ?: "").append('|')
        .append(p.startDate.time).append('|').append(p.endDate?.time ?: 0).append('|')
        .append("type=").append(p.type.name).append('|')
        .append("stamp=").append(settings.stampPaymentNo).append('|')
        .append("blank=").append(settings.blankTicketPages).append('|')
        .append("summary=").append(settings.businessSummary).append('|')
    for (e in list) {
        sb.append(e.category.name).append('\u0001').append(e.title).append('\u0001').append(e.amount)
            .append('\u0001').append(e.date.time).append('\u0001')
            .append(e.invoiceDate?.time ?: 0).append('\u0001').append(e.vendor ?: "")
            .append('\u0001').append(e.type.name).append('\u0001')
            .append(e.filePaths.joinToString("|")).append('\u0001')
            .append(e.sourceFilePaths.joinToString("|")).append('\u0001')
            .append(e.paymentNo ?: "").append('\u0001').append(e.paymentNos.joinToString("|")).append('\u0001')
            .append(e.paymentAmounts.joinToString("|") { it?.toString() ?: "" }).append('\u0001')
            .append(e.dateFrom?.time ?: 0).append('\u0001').append(e.dateTo?.time ?: 0).append('\u0001')
            .append(e.fromStation ?: "").append('\u0001').append(e.toStation ?: "").append('\u0001')
            .append(e.notes ?: "").append('\n')
        for (f in (e.filePaths + e.sourceFilePaths)) {
            try {
                val d = MessageDigest.getInstance("SHA-256").digest(File(f).readBytes())
                sb.append(f).append('=').append(d.joinToString("") { "%02x".format(it) }).append('\n')
            } catch (_: Exception) { sb.append(f).append("=missing\n") }
        }
    }
    sb.append("generator=10")
    return "native-v2:" + md.digest(sb.toString().toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * 生成项目汇总 PDF（带缓存）。返回 null 表示项目不存在或没有任何可导出内容。
 * 该函数自行切到 IO 线程，可从主线程协程中直接调用。
 */
suspend fun exportProjectPdf(
    app: FapiaoApp,
    projectId: Long,
    settings: ExportSettings = ExportSettings()
): ExportOutcome? = withContext(Dispatchers.IO) {
    val p = app.db.getProject(projectId) ?: return@withContext null
    val list = app.db.listExpenses(projectId)
    val items = mutableListOf<PdfMergeItem>()
    val blankPages = mutableListOf<BlankTicketPage>()
    var totalAttachments = 0

    for ((index, e) in list.withIndex()) {
        val pairs = PdfService.paymentVoucherPairs(e)
        val nos = pairs.map { it.first }
        if (e.category == ExpenseCategory.allowance) {
            // 差旅补助只属于出差项目（金额通过 effectiveTotal 与统计页统一计入）；日常项目即使有历史残留也不导出
            continue
        }
        if (e.filePaths.isNotEmpty()) {
            val exportPaths = exportSourcePaths(e, settings.stampPaymentNo)
            val alreadyStamped = exportPaths == e.filePaths &&
                FileStore.isMergedInvoicePath(e.filePaths.first()) && e.sourceFilePaths.isNotEmpty()
            val stampNos = if (settings.stampPaymentNo && !alreadyStamped) nos else emptyList()
            items.add(PdfMergeItem(
                path = exportPaths.first(),
                extraPaths = exportPaths.drop(1),
                paymentNos = stampNos,
                paymentAmounts = if (stampNos.isEmpty()) emptyList() else pairs.map { it.second },
                notes = e.notes,
                stampMode = PdfService.stampModeForExpense(e.category, nos),
                order = index
            ))
            totalAttachments += e.filePaths.size
        } else if (settings.blankTicketPages) {
            // 无发票附件（含仅有支付单号）统一生成横版空白贴票页；支付单号按盖印设置打印在贴票页上
            val blankNos = if (settings.stampPaymentNo) nos else emptyList()
            val blankAmounts = if (blankNos.isEmpty()) emptyList() else pairs.map { it.second }
            blankPages.add(BlankTicketPage(
                title = e.title,
                amount = e.amount,
                date = displayDate(e),
                category = e.category,
                categoryLabel = ExpenseCategory.displayLabel(e.category, p.type),
                vendor = e.vendor,
                notes = e.notes,
                paymentNos = blankNos,
                paymentAmounts = blankAmounts,
                order = index
            ))
            totalAttachments += 1
        }
    }
    val summary = if (p.type == ProjectType.business && settings.businessSummary) {
        TripSummaryCalculator.computeTripSummary(
            p, list,
            pdfInvoicePages = { path -> app.pdf.pdfInvoicePageCount(path) },
            isImage = { path -> FileStore.isImagePath(path) },
            isMerged = { path -> FileStore.isMergedInvoicePath(path) }
        )
    } else null
    if (items.isEmpty() && blankPages.isEmpty() && summary == null) return@withContext null
    val effectiveTotal = TripSummaryCalculator.totalAmountOfExpenses(list, p.type)

    val signature = buildExportSignature(p, list, settings)
    val cached = app.fs.readExportCache(projectId)
    if (cached != null && cached.isValid && cached.signature == signature) {
        return@withContext ExportOutcome(cached.path, cached.fileName, cached.totalAttachments, cached.totalAmount, p.title)
    }

    val dir = app.fs.projectExportDir(projectId)
    val name = exportFileName(p)
    val path = File(dir, name).absolutePath
    app.pdf.mergeToPdf(items, path, blankPages, summary)
    // 只保留最新一份：清理同目录旧文件，以及改名/旧版遗留在 exports 根目录的旧导出
    dir.listFiles()?.forEach { f -> if (f.isFile && f.absolutePath != path) f.delete() }
    if (cached != null && cached.path != path) {
        app.fs.delete(cached.path)
        app.fs.cleanupOldLegacyExports(cached.path, path)
    }
    app.fs.writeExportCache(
        projectId,
        FileStore.ExportCacheEntry(signature, path, name, totalAttachments, effectiveTotal)
    )
    ExportOutcome(path, name, totalAttachments, effectiveTotal, p.title)
}
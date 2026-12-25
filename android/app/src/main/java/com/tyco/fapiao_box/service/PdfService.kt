package com.tyco.fapiao_box.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tyco.fapiao_box.data.Db
import com.tyco.fapiao_box.data.FileStore
import com.tyco.fapiao_box.model.Expense
import com.tyco.fapiao_box.model.ExpenseCategory
import com.tyco.fapiao_box.model.ExpenseType
import com.tyco.fapiao_box.model.TripSummaryCalculator
import com.tyco.fapiao_box.model.TripSummaryData
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class StampMode { invoiceBottom, detailOnly, invoiceCorner }

data class PdfMergeItem(
    val path: String,
    val extraPaths: List<String> = emptyList(),
    val paymentNo: String? = null,
    val paymentNos: List<String> = emptyList(),
    val paymentAmounts: List<Double?> = emptyList(),
    val notes: String? = null,
    val stampMode: StampMode = StampMode.invoiceBottom,
    /** 在项目费用列表中的顺序；空白贴票页与附件页按此顺序交错输出。 */
    val order: Int = 0
) {
    val allPaths: List<String> get() = listOf(path) + extraPaths
    /** 过滤空白占位（兼容「无单号仅有金额」的凭证存储），避免把空串当支付单号盖印。 */
    val allNos: List<String>
        get() = (if (paymentNos.isNotEmpty()) paymentNos else if (paymentNo.isNullOrEmpty()) emptyList() else listOf(paymentNo))
            .filter { it.isNotBlank() }
}

/** 无发票附件的费用：生成横置 A4 空白贴票页，仅支付单号按盖印设置打印在页面上。 */
data class BlankTicketPage(
    val title: String,
    val amount: Double,
    val date: Date,
    val category: ExpenseCategory,
    val categoryLabel: String? = null,
    val vendor: String? = null,
    val notes: String? = null,
    val paymentNos: List<String> = emptyList(),
    val paymentAmounts: List<Double?> = emptyList(),
    val order: Int = Int.MAX_VALUE
)

class PdfService(private val context: Context) {
    private val app = context.applicationContext
    private var pageCounter = 0

    /** 提取 PDF 全部页文本（用于电子发票解析）。 */
    fun extractText(pdfPath: String): String {
        if (FileStore.isImagePath(pdfPath)) return ""
        PDDocument.load(File(pdfPath)).use { doc ->
            val sb = StringBuilder()
            val pages = doc.numberOfPages
            val stripper = PDFTextStripper()
            for (p in 1..pages) {
                stripper.startPage = p
                stripper.endPage = p
                sb.append(stripper.getText(doc)).append("\n")
            }
            return sb.toString()
        }
    }

    fun renderPagePng(pdfPath: String, pageIndex: Int = 0, scale: Double = 3.0, grayscale: Boolean = true): Bitmap? {
        val pages = pdfPageCount(pdfPath)
        if (pages <= pageIndex) return null
        val bmp = renderPageBitmap(pdfPath, pageIndex, scale) ?: return null
        if (!grayscale) return bmp
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val y = (0.299 * r + 0.587 * g + 0.114 * b).roundToInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (y shl 16) or (y shl 8) or y
        }
        val gray = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        gray.setPixels(pixels, 0, w, 0, 0, w, h)
        bmp.recycle()
        return gray
    }

    private fun pdfPageCount(path: String): Int {
        return try {
            PDDocument.load(File(path)).use { it.numberOfPages }
        } catch (_: Exception) {
            try {
                ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { it.pageCount }
                }
            } catch (_: Exception) { 0 }
        }
    }

    /** 用系统 PdfRenderer 渲染页面；失败时回退 PDFBox 渲染。 */
    private fun renderPageBitmap(path: String, pageIndex: Int, scale: Double): Bitmap? {
        try {
            ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    if (pageIndex >= renderer.pageCount) return null
                    renderer.openPage(pageIndex).use { page ->
                        val w = max(1, (page.width * scale).roundToInt())
                        val h = max(1, (page.height * scale).roundToInt())
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        val matrix = android.graphics.Matrix().apply { setScale(w / page.width.toFloat(), h / page.height.toFloat()) }
                        page.render(bmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        return bmp
                    }
                }
            }
        } catch (_: Exception) {
            return try {
                PDDocument.load(File(path)).use { doc ->
                    val page = doc.getPage(pageIndex)
                    val r = com.tom_roush.pdfbox.rendering.PDFRenderer(doc)
                    r.renderImage(pageIndex, (72 * scale).toFloat())
                }
            } catch (_: Exception) { null }
        }
    }

    private fun pdfPageSize(path: String): Pair<Double, Double> {
        try {
            PDDocument.load(File(path)).use { doc ->
                val box = doc.getPage(0).cropBox
                return (box.width.toDouble()) to (box.height.toDouble())
            }
        } catch (_: Exception) {
            return 595.0 to 842.0
        }
    }

    private fun pageTexts(path: String): List<String> {
        if (FileStore.isImagePath(path)) return listOf("")
        return try {
            PDDocument.load(File(path)).use { doc ->
                val list = mutableListOf<String>()
                val stripper = PDFTextStripper()
                for (p in 1..doc.numberOfPages) {
                    stripper.startPage = p; stripper.endPage = p
                    list.add(stripper.getText(doc))
                }
                list
            }
        } catch (_: Exception) {
            List(pdfPageCount(path)) { "" }
        }
    }

    /** 合并 PDF + 照片为可直接打印的 A4 汇总（对应 Flutter _addItemAsA4 / mergeToPdf）。 */
    @Synchronized
    fun mergeToPdf(
        items: List<PdfMergeItem>,
        outPath: String,
        blankPages: List<BlankTicketPage> = emptyList(),
        summaryPage: TripSummaryData? = null
    ) {
        require(items.isNotEmpty() || blankPages.isNotEmpty() || summaryPage != null) { "没有可合并的文件" }
        val doc = PdfDocument()
        try {
            pageCounter = 0
            if (summaryPage != null) addTripSummaryPage(doc, summaryPage, ++pageCounter)
            val steps = orderedMergeSteps(items, blankPages)
            for ((item, blank) in steps) {
                if (item != null) addItemAsA4(doc, item) else if (blank != null) addBlankTicketPage(doc, blank)
            }
            val tmp = File(outPath + ".tmp")
            FileOutputStream(tmp).use { doc.writeTo(it) }
            val dest = File(outPath)
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
        } finally {
            doc.close()
        }
    }

    private fun addItemAsA4(result: PdfDocument, item: PdfMergeItem) {
        val nos = item.allNos
        val pageKinds = mutableListOf<Boolean>()
        var hasDetailPage = false
        for (path in item.allPaths) {
            if (FileStore.isImagePath(path)) {
                pageKinds.add(true)
                continue
            }
            for (text in pageTexts(path)) {
                val isInvoice = isInvoicePage(text)
                pageKinds.add(isInvoice)
                if (!isInvoice && InvoiceParser.looksLikeDetailSheet(text)) hasDetailPage = true
            }
        }
        var effectiveMode = item.stampMode
        if (effectiveMode == StampMode.detailOnly && !hasDetailPage) effectiveMode = StampMode.invoiceCorner

        var kindIndex = 0
        for (path in item.allPaths) {
            if (FileStore.isImagePath(path)) {
                val isInvoice = pageKinds.getOrElse(kindIndex++) { true }
                val shouldStamp = when (effectiveMode) {
                    StampMode.invoiceBottom -> isInvoice && nos.isNotEmpty()
                    StampMode.detailOnly -> !isInvoice && nos.isNotEmpty()
                    StampMode.invoiceCorner -> isInvoice && nos.isNotEmpty()
                }
                val bitmap = BitmapFactory.decodeFile(path) ?: continue
                val srcW = bitmap.width.toDouble(); val srcH = bitmap.height.toDouble()
                val stamps = if (shouldStamp) stampsFor(nos, item.paymentAmounts) else emptyList()
                val note = if (shouldStamp) noteStamp(item.notes) else null
                addRasterA4Page(result, bitmap, srcW, srcH, stamps, note, effectiveMode == StampMode.invoiceCorner && isInvoice)
                bitmap.recycle()
                continue
            }
            val texts = pageTexts(path)
            val (pw, ph) = pdfPageSize(path)
            for (pageIdx in texts.indices) {
                val isInvoice = pageKinds.getOrElse(kindIndex++) { true }
                val shouldStamp = when (effectiveMode) {
                    StampMode.invoiceBottom -> isInvoice && nos.isNotEmpty()
                    StampMode.detailOnly -> !isInvoice && nos.isNotEmpty()
                    StampMode.invoiceCorner -> isInvoice && nos.isNotEmpty()
                }
                val bitmap = renderPageBitmap(path, pageIdx, 2.5) ?: throw IllegalStateException("页面渲染失败")
                val stamps = if (shouldStamp) stampsFor(nos, item.paymentAmounts) else emptyList()
                val note = if (shouldStamp) noteStamp(item.notes) else null
                addRasterA4Page(result, bitmap, pw, ph, stamps, note, effectiveMode == StampMode.invoiceCorner && isInvoice)
                bitmap.recycle()
            }
        }
    }

    private fun addBlankTicketPage(result: PdfDocument, item: BlankTicketPage) {
        // 统一横置 A4（与横版票据页一致）；正文居中于左上 1/4 区域，仅支付单号按盖印设置打印在页面底部居中
        val pageW = 842
        val pageH = 595
        val margin = 24.0
        val page = result.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, ++pageCounter).create())
        val canvas = page.canvas
        val stamps = if (item.paymentNos.isNotEmpty()) stampsFor(item.paymentNos, item.paymentAmounts) else emptyList()
        val quadrantCx = pageW / 4f
        val quadrantCy = pageH / 4f
        val maxTextWidth = (pageW / 2.0 - margin * 2).toFloat()
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF555555.toInt()
            textSize = 13f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF444444.toInt()
            textSize = 11f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        fun fitLine(text: String, paint: Paint): String {
            if (paint.measureText(text) <= maxTextWidth) return text
            var s = text
            while (s.length > 1 && paint.measureText("$s…") > maxTextWidth) s = s.dropLast(1)
            return "$s…"
        }
        val lines = mutableListOf<String>()
        lines.add("在此处粘贴无电子版发票 / 票据")
        lines.add("金额：¥${String.format(Locale.US, "%.2f", item.amount)}")
        lines.add("事项：${item.title.take(38)}")
        lines.add("类别：${item.categoryLabel ?: item.category.label}")
        lines.add("日期：${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(item.date)}")
        item.vendor?.takeIf { it.isNotBlank() }?.let { lines.add("商户：${it.take(38)}") }
        item.notes?.takeIf { it.isNotBlank() }?.let { lines.add("备注：${it.take(44)}") }
        val titleLineH = 17f
        val lineGap = 8f
        val bodyLineH = 20f
        val blockH = titleLineH + lineGap + lines.size * bodyLineH
        val top = quadrantCy - blockH / 2f
        canvas.drawText("空 白 贴 票 页", quadrantCx, top + 13f, titlePaint)
        var y = top + titleLineH + lineGap + 13f
        for (line in lines) {
            canvas.drawText(fitLine(line, bodyPaint), quadrantCx, y, bodyPaint)
            y += bodyLineH
        }
        if (stamps.isNotEmpty()) {
            var offset = 4.0
            for (st in stamps) {
                val drawW = min(st.width.toDouble(), pageW - margin * 2)
                val k = drawW / st.width
                val xT = (pageW - drawW) / 2
                val yT = pageH - margin - offset - st.height * k
                drawStamp(canvas, st, xT.toFloat(), yT.toFloat(), drawW.toFloat())
                offset += st.height * k + 3
            }
        }
        result.finishPage(page)
    }

    private fun isInvoicePage(text: String): Boolean {
        val t = text.replace(" ", "").replace("\u00a0", "")
        if (InvoiceParser.looksLikeDetailSheet(t)) return false
        return Regex("""发票号码|价税合计|开票日期|电子客票|电子发票|发票""").containsMatchIn(t)
    }

    /** 统计 PDF 中被识别为发票页的页数（不含行程单/明细清单页）；供出差统计页按发票计数使用。 */
    internal fun pdfInvoicePageCount(pdfPath: String): Int {
        if (FileStore.isImagePath(pdfPath) || FileStore.isMergedInvoicePath(pdfPath)) return 1
        return try {
            pageTexts(pdfPath).count { isInvoicePage(it) }
        } catch (_: Exception) {
            0
        }
    }

    private fun formatSummaryMoney(v: Double): String = String.format(java.util.Locale.US, "%,.2f", v)

    private fun fitSummaryText(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (paint.measureText(text.take(mid) + "…") <= maxWidth) lo = mid else hi = mid - 1
        }
        return text.take(lo) + "…"
    }

    /** 按可用宽度将说明/备注拆成多行，优先在顿号、分号、逗号或空格后换行，避免拆断金额。 */
    private fun wrapSummaryText(text: String, paint: Paint, maxWidth: Float): List<String> {
        val lines = mutableListOf<String>()
        var rest = text.trim()
        while (rest.isNotEmpty()) {
            if (paint.measureText(rest) <= maxWidth) {
                lines.add(rest)
                break
            }
            var lo = 1
            var hi = rest.length
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (paint.measureText(rest.take(mid)) <= maxWidth) lo = mid else hi = mid - 1
            }
            var cut = lo
            val breakAt = rest.lastIndexOfAny(charArrayOf('、', '；', '，', ' ', '：'), lo - 1)
            if (breakAt >= lo / 2) cut = breakAt + 1
            lines.add(rest.take(cut).trimEnd())
            rest = rest.drop(cut).trimStart()
        }
        return lines
    }

    /** 在横置 A4（842×595）白纸上绘制出差报销统计封面页（矢量绘制，适合黑白打印）。 */
    private fun addTripSummaryPage(result: PdfDocument, data: TripSummaryData, pageNum: Int) {
        val page = result.startPage(PdfDocument.PageInfo.Builder(842, 595, pageNum).create())
        val canvas: Canvas = page.canvas
        canvas.drawColor(Color.WHITE)

        val ink = 0xFF1A1C1E.toInt()
        val muted = 0xFF5A6068.toInt()
        val fontRegular = Typeface.create("sans-serif", Typeface.NORMAL)
        val fontMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        fun textPaint(size: Float, bold: Boolean = false, color: Int = ink): Paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                typeface = if (bold) fontMedium else fontRegular
                isFakeBoldText = bold
                this.color = color
            }

        fun drawCell(text: String, centerX: Float, baseline: Float, paint: Paint, align: Paint.Align, maxW: Float) {
            paint.textAlign = align
            val s = fitSummaryText(text, paint, maxW)
            canvas.drawText(s, centerX, baseline, paint)
        }

        // 标题与副标题
        drawCell("差 旅 费 报 销 统 计 表", 421f, 54f, textPaint(20f, true), Paint.Align.CENTER, 720f)
        drawCell("项目：${data.projectTitle}", 40f, 82f, textPaint(11.5f, false, muted), Paint.Align.LEFT, 420f)
        drawCell("出差日期：${data.dateRangeText}", 802f, 82f, textPaint(11.5f, false, muted), Paint.Align.RIGHT, 380f)

        // 表格几何
        val marginX = 40f
        val tableRight = 802f
        val colW = floatArrayOf(272f, 112f, 108f, 130f, 140f)
        val colX = FloatArray(colW.size + 1)
        colX[0] = marginX
        for (i in colW.indices) colX[i + 1] = colX[i] + colW[i]
        val headerTop = 98f
        val headerH = 34f
        val rowH = 30f
        val dataBottom = headerTop + headerH + data.rows.size * rowH
        val totalH = 36f
        val tableBottom = dataBottom + totalH

        // 表头与合计行浅灰底（黑白打印亦清晰）
        val bgHeader = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF1F3F5.toInt() }
        val bgTotal = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF8F9FA.toInt() }
        canvas.drawRect(marginX, headerTop, tableRight, headerTop + headerH, bgHeader)
        canvas.drawRect(marginX, dataBottom, tableRight, tableBottom, bgTotal)

        val headerLabels = listOf("统计项目", "票据张数", "出差天数", "补助申领天数", "金额（元）")
        val hp = textPaint(12f, true)
        for (i in headerLabels.indices) {
            when (i) {
                0 -> drawCell(headerLabels[i], colX[0] + 12f, headerTop + 22f, hp, Paint.Align.LEFT, colW[0] - 24f)
                4 -> drawCell(headerLabels[i], colX[5] - 14f, headerTop + 22f, hp, Paint.Align.RIGHT, colW[4] - 24f)
                else -> drawCell(headerLabels[i], (colX[i] + colX[i + 1]) / 2f, headerTop + 22f, hp, Paint.Align.CENTER, colW[i] - 8f)
            }
        }

        for ((idx, row) in data.rows.withIndex()) {
            val baseline = headerTop + headerH + idx * rowH + 20f
            val p = textPaint(12f)
            val amountText = "¥" + formatSummaryMoney(row.amount)
            val values = listOf(
                row.label,
                row.ticketCount?.let { "$it 张" } ?: "—",
                row.tripDays?.let { "$it 天" } ?: "—",
                row.claimDays?.let { "$it 天" } ?: "—",
                amountText
            )
            for (i in values.indices) {
                when (i) {
                    0 -> drawCell(values[i], colX[0] + 12f, baseline, p, Paint.Align.LEFT, colW[0] - 24f)
                    4 -> drawCell(values[i], colX[5] - 14f, baseline, p, Paint.Align.RIGHT, colW[4] - 24f)
                    else -> drawCell(values[i], (colX[i] + colX[i + 1]) / 2f, baseline, p, Paint.Align.CENTER, colW[i] - 8f)
                }
            }
        }

        val tp = textPaint(13f, true)
        val totalBaseline = dataBottom + 23f
        drawCell("共报销合计", colX[0] + 12f, totalBaseline, tp, Paint.Align.LEFT, colW[0] - 24f)
        drawCell("共 ${data.totalTicketCount} 张", (colX[1] + colX[2]) / 2f, totalBaseline, textPaint(12f, true), Paint.Align.CENTER, colW[1] - 8f)
        drawCell("—", (colX[2] + colX[3]) / 2f, totalBaseline, tp, Paint.Align.CENTER, colW[2] - 8f)
        drawCell("—", (colX[3] + colX[4]) / 2f, totalBaseline, tp, Paint.Align.CENTER, colW[3] - 8f)
        drawCell("¥" + formatSummaryMoney(data.totalAmount), colX[5] - 14f, totalBaseline, textPaint(14f, true), Paint.Align.RIGHT, colW[4] - 24f)

        // 网格线
        val gridPaint = Paint().apply { color = 0xFFCCCCCC.toInt(); strokeWidth = 0.6f; style = Paint.Style.STROKE }
        val strongPaint = Paint().apply { color = 0xFF333333.toInt(); strokeWidth = 1.2f; style = Paint.Style.STROKE }
        for (i in 1..colX.lastIndex - 1) canvas.drawLine(colX[i], headerTop, colX[i], tableBottom, gridPaint)
        for (r in 1..data.rows.size - 1) {
            val y = headerTop + headerH + r * rowH
            canvas.drawLine(marginX, y, tableRight, y, gridPaint)
        }
        canvas.drawLine(marginX, headerTop + headerH, tableRight, headerTop + headerH, strongPaint)
        canvas.drawLine(marginX, dataBottom, tableRight, dataBottom, strongPaint)
        canvas.drawRect(marginX, headerTop, tableRight, tableBottom, strongPaint)

        // 说明与备注（纵坐标随表格底部动态计算，确保九行表格不重叠，始终单页）
        val noteBaseline = tableBottom + 23f
        val notePaint = textPaint(9.5f, false, muted)
        drawCell(
            "注：票据张数仅统计发票，不含行程单/明细清单；无发票的费用项目按 1 张计。",
            marginX, noteBaseline, notePaint, Paint.Align.LEFT, 762f
        )
        // 备注：说明其他票据包含的费用事项及每天差旅补助金额；两者都没有时不显示
        val remark = TripSummaryCalculator.summaryRemark(data)
        if (remark != null) {
            var baseline = noteBaseline + 17f
            for (line in wrapSummaryText(remark, notePaint, 762f)) {
                if (baseline > 578f) break
                drawCell(line, marginX, baseline, notePaint, Paint.Align.LEFT, 762f)
                baseline += 15f
            }
        }

        result.finishPage(page)
    }

    private data class Stamp(val text: String, val width: Float, val height: Float)

    private fun measureStamp(text: String): Stamp {
        val paint = stampPaint()
        val fm = paint.fontMetrics
        val w = paint.measureText(text) + 6f
        val h = (fm.descent - fm.ascent) + 4f
        return Stamp(text, w, h)
    }

    private fun stampPaint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f
        color = 0xFF303030.toInt()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun stampText(no: String, amount: Double?): String {
        val parts = mutableListOf("支付单号：$no")
        if (amount != null) parts.add("支付金额：¥${String.format(java.util.Locale.US, "%.2f", amount)}")
        return parts.joinToString(" ")
    }

    private fun stampsFor(nos: List<String>, amounts: List<Double?>): List<Stamp> =
        nos.mapIndexed { i, no -> measureStamp(stampText(no, amounts.getOrNull(i))) }

    private fun noteStamp(notes: String?): Stamp? {
        val n = notes?.trim()
        if (n.isNullOrEmpty()) return null
        return measureStamp("备注：$n")
    }

    private fun drawStamp(canvas: Canvas, st: Stamp, x: Float, y: Float, drawW: Float = st.width) {
        val paint = stampPaint()
        val fm = paint.fontMetrics
        val k = drawW / st.width
        canvas.save()
        // 白底与页面融为一体，避免透明背景在部分阅读器发黑
        val bg = Paint().apply { color = Color.WHITE }
        canvas.drawRect(x, y, x + drawW, y + st.height * k, bg)
        canvas.scale(k, k, x, y)
        canvas.drawText(st.text, x + 3f, y + 2f - fm.ascent, paint)
        canvas.restore()
    }

    private fun addRasterA4Page(
        result: PdfDocument, bitmap: Bitmap, srcW: Double, srcH: Double,
        stamps: List<Stamp>, note: Stamp?, cornerLayout: Boolean
    ) {
        val landscape = srcW > srcH
        val pageW = if (landscape) 842.0 else 595.0
        val pageH = if (landscape) 595.0 else 842.0
        val margin = 24.0
        val pageInfo = PdfDocument.PageInfo.Builder(pageW.roundToInt(), pageH.roundToInt(), ++pageCounter).create()
        val page = result.startPage(pageInfo)
        val canvas = page.canvas

        if (cornerLayout && (stamps.isNotEmpty() || note != null)) {
            addCornerLayoutPage(canvas, bitmap, srcW, srcH, stamps + listOfNotNull(note), pageW, pageH, margin)
            result.finishPage(page)
            return
        }

        val allStamps = stamps + listOfNotNull(note)
        val stampZone = if (allStamps.isEmpty()) 0.0 else allStamps.sumOf { it.height + 4.0 } + 2.0
        val cw = pageW - margin * 2
        val ch = pageH - margin * 2 - stampZone
        val s = fitScale(srcW, srcH, cw, ch)
        val scale = if (s > 1) 1.0 else s
        val w = srcW * scale
        val h = srcH * scale
        val xTop = margin + (cw - w) / 2
        val yTop = margin + (ch - h) / 2
        canvas.drawBitmap(bitmap, null, RectF(xTop.toFloat(), yTop.toFloat(), (xTop + w).toFloat(), (yTop + h).toFloat()), null)

        var offset = 4.0
        fun draw(st: Stamp) {
            val xT = (pageW - st.width) / 2
            val yT = pageH - margin - offset - st.height
            drawStamp(canvas, st, xT.toFloat(), yT.toFloat())
            offset += st.height + 3
        }
        if (note != null) draw(note)
        for (st in stamps) draw(st)
        result.finishPage(page)
    }

    private fun addCornerLayoutPage(
        canvas: Canvas, bitmap: Bitmap, srcW: Double, srcH: Double,
        stamps: List<Stamp>, pageW: Double, pageH: Double, margin: Double
    ) {
        val contentW = pageW - margin * 2
        val contentH = pageH - margin * 2
        val rows = cornerStampRows(stamps.map { it.width.toDouble() }, contentW)
        val rowH = if (stamps.isEmpty()) 0.0 else stamps.maxOf { it.height.toDouble() } + 4
        val bandH = if (rows.isEmpty()) 0.0 else rows.size * rowH + 4
        val scale = cornerImageScale(srcW, srcH, contentW, contentH, bandH)
        val w = srcW * scale
        val h = srcH * scale
        canvas.drawBitmap(bitmap, null, RectF(
            (margin + (contentW - w) / 2).toFloat(), margin.toFloat(),
            (margin + (contentW - w) / 2 + w).toFloat(), (margin + h).toFloat()
        ), null)
        var y = margin + contentH - bandH + 4
        for (row in rows) {
            var x = margin
            for (i in row) {
                val st = stamps[i]
                val drawW = min(st.width.toDouble(), contentW)
                val k = drawW / st.width
                drawStamp(canvas, st, x.toFloat(), y.toFloat(), drawW.toFloat())
                x += drawW + 8
            }
            y += rowH
        }
    }

    private fun fitScale(w: Double, h: Double, cw: Double, ch: Double): Double {
        val s = min(cw / w, ch / h)
        return if (s.isFinite() && s > 0) s else 1.0
    }

    /**
     * 合并发票+明细附件为单个长期附件（后台执行）：成功后 DB filePaths=[mergedPath,...其余]，
     * sourceFilePaths=[invoice,detail]；失败删除 merged 并保留原文件与 DB。
     */
    fun mergeInvoiceAndDetailInBackground(db: Db, fs: FileStore, expenseId: Long, invoicePath: String, detailPath: String, mergedPath: String): Boolean {
        try {
            val expense = db.getExpense(expenseId) ?: run { fs.delete(mergedPath); return false }
            if (invoicePath !in expense.filePaths || detailPath !in expense.filePaths) { fs.delete(mergedPath); return false }
            val pairs = paymentVoucherPairs(expense)
            val nos = pairs.map { it.first }
            mergeToPdf(listOf(PdfMergeItem(
                path = invoicePath, extraPaths = listOf(detailPath), paymentNos = nos,
                paymentAmounts = pairs.map { it.second }, notes = expense.notes,
                stampMode = stampModeForExpense(expense.category, nos)
            )), mergedPath)
            val current = db.getExpense(expenseId)
            if (current == null || invoicePath !in current.filePaths || detailPath !in current.filePaths ||
                current.category != expense.category || paymentVoucherPairs(current) != pairs ||
                current.notes != expense.notes) {
                fs.delete(mergedPath); return false
            }
            val updated = current.copy(
                filePaths = listOf(mergedPath) + current.filePaths.filter { it != invoicePath && it != detailPath },
                sourceFilePaths = listOf(invoicePath, detailPath)
            )
            db.updateExpense(updated)
            return true
        } catch (_: Exception) {
            fs.delete(mergedPath)
            return false
        }
    }

    /** 文件分组：明细附件跟随对应发票（用于分享/邮箱多附件导入）。 */
    fun groupInvoiceFiles(paths: List<String>): List<List<String>> {
        val isDetail = mutableMapOf<String, Boolean>()
        for (path in paths) {
            if (FileStore.isImagePath(path)) { isDetail[path] = false; continue }
            isDetail[path] = try { InvoiceParser.looksLikeDetailSheet(extractText(path)) } catch (_: Exception) { false }
        }
        val groups = mutableListOf<MutableList<String>>()
        for (path in paths) {
            if (isDetail[path] == true) {
                var target: MutableList<String>? = null
                for (k in groups.indices.reversed()) {
                    val g = groups[k]
                    if (g.size == 1 && isDetail[g.first()] != true) { target = g; break }
                }
                if (target != null) target.add(path) else groups.add(mutableListOf(path))
            } else groups.add(mutableListOf(path))
        }
        var i = 0
        while (i < groups.size) {
            val g = groups[i]
            if (g.size == 1 && isDetail[g.first()] == true) {
                var merged = false
                for (j in i + 1 until groups.size) {
                    if (groups[j].any { isDetail[it] != true }) {
                        groups[j].addAll(g)
                        groups.removeAt(i)
                        merged = true
                        break
                    }
                }
                if (merged) continue
            }
            i++
        }
        return groups
    }

    companion object {
        /** 按项目原始顺序交错附件页与空白贴票页，避免空白页永远堆在最后。 */
        fun orderedMergeSteps(
            items: List<PdfMergeItem>,
            blankPages: List<BlankTicketPage>
        ): List<Pair<PdfMergeItem?, BlankTicketPage?>> {
            data class Step(val order: Int, val kind: Int, val item: PdfMergeItem?, val blank: BlankTicketPage?)
            val all = mutableListOf<Step>()
            items.forEachIndexed { idx, it -> all.add(Step(it.order, idx * 2, it, null)) }
            blankPages.forEachIndexed { idx, it -> all.add(Step(it.order, idx * 2 + 1, null, it)) }
            return all.sortedWith(compareBy<Step>({ it.order }, { it.kind }))
                .map { it.item to it.blank }
        }

        fun orderedMergeKeys(items: List<PdfMergeItem>, blankPages: List<BlankTicketPage>): List<String> =
            orderedMergeSteps(items, blankPages).map { (item, blank) ->
                item?.path ?: "blank:${blank?.title.orEmpty()}"
            }

        /** 非空支付单号及其对应金额配对（过滤「仅金额无单号」的空占位，保持金额不错位）。 */
        fun paymentVoucherPairs(e: Expense): List<Pair<String, Double?>> {
            val rawNos = if (e.paymentNos.isNotEmpty()) e.paymentNos
            else if (e.paymentNo.isNullOrEmpty()) emptyList()
            else listOf(e.paymentNo)
            val out = mutableListOf<Pair<String, Double?>>()
            for (i in rawNos.indices) {
                val no = rawNos[i].trim()
                if (no.isEmpty()) continue
                out.add(no to e.paymentAmounts.getOrNull(i))
            }
            return out
        }

        fun paymentNosForExpense(e: Expense): List<String> = paymentVoucherPairs(e).map { it.first }

        fun stampModeForExpense(category: ExpenseCategory, paymentNos: List<String>): StampMode {
            if (paymentNos.size <= 1) return StampMode.invoiceBottom
            val rideOrCourier = category == ExpenseCategory.taxi || category == ExpenseCategory.courier
            return if (rideOrCourier) StampMode.detailOnly else StampMode.invoiceCorner
        }

        fun cornerStampRows(widths: List<Double>, maxWidth: Double): List<List<Int>> {
            val rows = mutableListOf<List<Int>>()
            var row = mutableListOf<Int>()
            var used = 0.0
            for (i in widths.indices) {
                val w = min(widths[i], maxWidth)
                if (row.isNotEmpty() && used + 8 + w > maxWidth) {
                    rows.add(row); row = mutableListOf(); used = 0.0
                }
                used += (if (row.isEmpty()) 0.0 else 8.0) + w
                row.add(i)
            }
            if (row.isNotEmpty()) rows.add(row)
            return rows
        }

        fun cornerImageScale(srcW: Double, srcH: Double, contentW: Double, contentH: Double, bandH: Double): Double {
            val avail = (contentH - bandH).coerceIn(1.0, contentH)
            val s = min(contentW / srcW, avail / srcH)
            return if (s > 1) 1.0 else s
        }
    }
}
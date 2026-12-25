package com.tyco.fapiao_box.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.MainActivity
import com.tyco.fapiao_box.data.FileStore
import com.tyco.fapiao_box.model.*
import com.tyco.fapiao_box.service.InvoiceParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private data class Voucher(val no: String?, val amount: Double?, val date: Date? = null)

private enum class DateTarget { FROM, TO }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddExpenseScreen(
    activity: MainActivity,
    projectId: Long,
    expenseId: Long?,
    initialFile: String?,
    initialDetail: String?,
    initialExtras: List<String> = emptyList(),
    onBack: () -> Unit,
    onDone: () -> Unit
) {
    val app = FapiaoApp.from(activity)
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val editing = remember { expenseId?.let { app.db.getExpense(it) } }

    var title by remember { mutableStateOf(editing?.title ?: "") }
    var amountText by remember { mutableStateOf(editing?.amount?.let { String.format(Locale.US, "%.2f", it) } ?: "") }
    var vendor by remember { mutableStateOf(editing?.vendor ?: "") }
    var date by remember { mutableStateOf(editing?.date ?: Date()) }
    var invoiceDate by remember { mutableStateOf(editing?.invoiceDate) }
    var dateGuessed by remember { mutableStateOf(false) }
    var dateFrom by remember { mutableStateOf(editing?.dateFrom) }
    var dateTo by remember { mutableStateOf(editing?.dateTo) }
    var fromStation by remember { mutableStateOf(editing?.fromStation ?: "") }
    var toStation by remember { mutableStateOf(editing?.toStation ?: "") }
    var notes by remember { mutableStateOf(editing?.notes ?: "") }
    var projectType by remember { mutableStateOf<ProjectType?>(null) }
    var category by remember { mutableStateOf(editing?.category ?: ExpenseCategory.ticket) }
    var filePath by remember { mutableStateOf<String?>(null) }
    var detailPath by remember { mutableStateOf<String?>(null) }
    val extraPaths = remember { mutableStateListOf<String>() }
    val vouchers = remember { mutableStateListOf<Voucher>() }
    val ownedPaths = remember { mutableStateListOf<String>() }
    var isDidi by remember { mutableStateOf(false) }

    var busy by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf("正在识别…") }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var dateTarget by remember { mutableStateOf<DateTarget?>(null) }
    var manualVoucherDialog by remember { mutableStateOf(false) }
    var savedPromptExpense by remember { mutableStateOf<Expense?>(null) }
    val promptSaveMutex = remember { Mutex() }
    var conflictText by remember { mutableStateOf<ParsedInvoice?>(null) }
    var conflictOcr by remember { mutableStateOf<ParsedInvoice?>(null) }
    var conflictDeferred by remember { mutableStateOf<CompletableDeferred<ParsedInvoice?>?>(null) }
    var diffDialog by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var diffDeferred by remember { mutableStateOf<CompletableDeferred<String?>?>(null) }
    var pendingDiffNote by remember { mutableStateOf<String?>(null) }
    var pendingCameraMode by remember { mutableStateOf("invoice") } // invoice | voucher | detail
    var pickerSheet by remember { mutableStateOf<String?>(null) } // invoice | voucher | detail
    var tempCameraUri by remember { mutableStateOf<Uri?>(null) }
    var tempCameraFile by remember { mutableStateOf<File?>(null) }
    var pickDateInitial by remember { mutableStateOf(Date()) }

    fun toast(msg: String) { scope.launch { snackbar.showSnackbar(msg) } }

    // 前向声明：供初始化块与相机回调等后续代码引用
    var processInvoice: suspend (String, (String) -> Unit) -> Unit = { _, _ -> }
    var attachDetail: suspend (String, (String) -> Unit) -> Unit = { _, _ -> }
    var finishSave: (String?) -> Unit = {}

    // 初始化已有费用的附件（在下方 LaunchedEffect 中、各函数就绪后执行）
    val restoreInitial: suspend () -> Unit = {
        val e = editing
        if (e != null) {
            isDidi = e.title.contains("滴滴") || (e.vendor?.contains("滴滴") ?: false)
            if (e.sourceFilePaths.isNotEmpty()) {
                filePath = e.sourceFilePaths.first()
                if (e.sourceFilePaths.size > 1) {
                    detailPath = e.sourceFilePaths[1]
                    if (e.category == ExpenseCategory.taxi) isDidi = true
                }
                val srcSet = e.sourceFilePaths.toSet()
                extraPaths.addAll(e.sourceFilePaths.drop(2))
                extraPaths.addAll(e.filePaths.filter { !FileStore.isMergedInvoicePath(it) && it !in srcSet })
            } else {
                if (e.filePaths.isNotEmpty()) filePath = e.filePaths.first()
                if (e.filePaths.size > 1) {
                    busy = true; busyText = "正在加载附件…"
                    val paths = e.filePaths.drop(1)
                    val (det, extras) = withContext(Dispatchers.IO) {
                        var d: String? = null
                        val ex = mutableListOf<String>()
                        for (p in paths) {
                            if (FileStore.isMergedInvoicePath(p)) continue
                            var isDet = false
                            if (!FileStore.isImagePath(p) && p.lowercase().endsWith(".pdf")) {
                                try { isDet = InvoiceParser.looksLikeDetailSheet(app.pdf.extractText(p)) } catch (_: Exception) {}
                            }
                            if (isDet && d == null) d = p else ex.add(p)
                        }
                        d to ex
                    }
                    detailPath = det
                    if (det != null && category == ExpenseCategory.taxi) isDidi = true
                    extraPaths.addAll(extras)
                    busy = false
                }
            }
            val voucherCount = maxOf(e.paymentNos.size, e.paymentAmounts.size)
            for (i in 0 until voucherCount) {
                val no = e.paymentNos.getOrNull(i)?.takeIf { it.isNotBlank() }
                val amt = e.paymentAmounts.getOrNull(i)
                if (no != null || amt != null) vouchers.add(Voucher(no, amt))
            }
            if (vouchers.isEmpty() && !e.paymentNo.isNullOrEmpty()) vouchers.add(Voucher(e.paymentNo, null))
        }
        if (initialFile != null) {
            ownedPaths.add(initialFile)
            if (initialDetail != null) ownedPaths.add(initialDetail)
            if (initialExtras.isNotEmpty()) {
                ownedPaths.addAll(initialExtras)
                extraPaths.addAll(initialExtras)
            }
            busy = true
            try {
                processInvoice(initialFile) { toast(it) }
                if (initialDetail != null) attachDetail(initialDetail) { toast(it) }
            } catch (e: Exception) { toast("处理附件失败：${e.message ?: e}") }
            finally { busy = false }
        }
    }

    fun applyParsed(p: ParsedInvoice, path: String?) {
        if (path != null) filePath = path
        p.title?.let { title = it }
        p.amount?.let { amountText = String.format(Locale.US, "%.2f", it) }
        p.vendor?.let { vendor = it }
        p.invoiceDate?.let { invoiceDate = it }
        p.date?.let { date = it }
        p.category?.let { c ->
            val pt = projectType ?: ProjectType.business
            category = if (pt == ProjectType.daily) ExpenseCategory.normalizeForProject(c, pt) else c
            if (!supportsItineraryDate(category)) { dateFrom = null; dateTo = null }
        }
        p.dateFrom?.let { if (supportsItineraryDate(category)) dateFrom = it }
        p.dateTo?.let { if (supportsItineraryDate(category)) dateTo = it }
        dateGuessed = p.dateGuessed && supportsItineraryDate(category)
        p.fromStation?.let { fromStation = it }
        p.toStation?.let { toStation = it }
        if (p.isDidi) isDidi = true
        p.notes?.let { if (notes.isBlank()) notes = it }
        if (category == ExpenseCategory.refundFee || category == ExpenseCategory.luggage) {
            dateFrom = null; dateTo = null; dateGuessed = false
            fromStation = ""; toStation = ""
        }
    }

    fun selectCategory(c: ExpenseCategory) {
        category = c
        if (!supportsItineraryDate(c)) {
            dateFrom = null
            dateTo = null
            dateGuessed = false
        }
        if (c == ExpenseCategory.refundFee || c == ExpenseCategory.luggage) {
            fromStation = ""
            toStation = ""
        }
    }

    processInvoice = pInv@{ path: String, toastFn: (String) -> Unit ->
        val old = filePath
        val isPdf = !FileStore.isImagePath(path)
        if (!isPdf) {
            val parsed = withContext(Dispatchers.IO) { app.ocr.recognizeInvoice(path) }
            if (parsed.amount == null && parsed.date == null) toastFn("未识别到金额/日期，请手动填写")
            applyParsed(parsed, path)
        } else {
            val preText = withContext(Dispatchers.IO) { app.pdf.extractText(path) }
            if (InvoiceParser.isNonInvoiceDocument(preText)) {
                toastFn("该文件是结账单等非发票文件，未自动填写")
                app.fs.delete(path); ownedPaths.remove(path)
                return@pInv
            }
            val textParsed = InvoiceParser.parseEInvoice(preText)
            var ocrParsed: ParsedInvoice? = null
            if (textParsed.amount == null || textParsed.date == null) {
                try {
                    busyText = "正在识别扫描件…"
                    ocrParsed = withContext(Dispatchers.IO) { app.ocr.recognizePdfInvoice(path) }
                } catch (_: Exception) {}
            }
            val chosen: ParsedInvoice = if (ocrParsed != null && !InvoiceParser.isConsistent(textParsed, ocrParsed)) {
                val d = CompletableDeferred<ParsedInvoice?>()
                conflictText = textParsed; conflictOcr = ocrParsed; conflictDeferred = d
                val resolved = d.await()
                conflictText = null; conflictOcr = null; conflictDeferred = null
                if (resolved == null) { toastFn("已按你的选择清空识别结果，请手动填写"); ParsedInvoice() } else resolved
            } else {
                InvoiceParser.merge(textParsed, ocrParsed ?: ParsedInvoice())
            }
            if (chosen.amount == null && chosen.date == null && chosen.vendor == null) toastFn("未能从发票中识别到信息，请手动填写")
            applyParsed(chosen, path)
        }
        if (old != null && old != path && ownedPaths.remove(old)) app.fs.delete(old)
    }

    attachDetail = aDet@{ path: String, toastFn: (String) -> Unit ->
        val old = detailPath
        if (FileStore.isImagePath(path)) {
            detailPath = path
            if (old != null && old != path && ownedPaths.remove(old)) app.fs.delete(old)
            toastFn("行程单/明细图片已添加，保存时自动与发票合并")
        } else {
            val text = withContext(Dispatchers.IO) { app.pdf.extractText(path) }
            val parsed = InvoiceParser.parseEInvoice(text)
            val isDetail = InvoiceParser.looksLikeDetailSheet(text)
            detailPath = path
            parsed.dateFrom?.let { dateFrom = it }
            parsed.dateTo?.let { dateTo = it }
            parsed.notes?.let { if (notes.isBlank()) notes = it }
            if (old != null && old != path && ownedPaths.remove(old)) app.fs.delete(old)
            toastFn(if (isDetail) "行程单/明细附件已添加，保存时自动与发票合并" else "已作为行程单/明细导入，保存时自动与发票合并")
        }
    }

    suspend fun importAndProcess(srcPath: String) {
        busy = true
        try {
            val saved = app.fs.importFile(srcPath)
            ownedPaths.add(saved)
            processInvoice(saved, ::toast)
        } catch (e: Exception) { toast("解析失败：${e.message ?: e}") }
        finally { busy = false }
    }

    suspend fun importDetailAttachment(srcPath: String) {
        busy = true
        try {
            val saved = app.fs.importFile(srcPath)
            ownedPaths.add(saved)
            if (detailPath == null) attachDetail(saved, ::toast)
            else {
                extraPaths.add(saved)
                toast("已添加为附加明细，导出时一并合并")
            }
        } catch (e: Exception) { toast("导入明细附件失败：${e.message ?: e}") }
        finally { busy = false }
    }

    fun copyUriToCache(uri: Uri, ext: String): String? {
        return try {
            val f = File(activity.cacheDir, "pick_${UUID.randomUUID()}.$ext")
            activity.contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
                ?: return null
            f.absolutePath
        } catch (_: Exception) { null }
    }

    fun extFromUri(uri: Uri): String {
        val mime = activity.contentResolver.getType(uri) ?: ""
        return when (mime) {
            "application/pdf" -> "pdf"
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            else -> "jpg"
        }
    }

    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ext = if (extFromUri(uri) == "pdf") "pdf" else extFromUri(uri)
            if (ext == "pdf") {
                val p = copyUriToCache(uri, ext) ?: return@rememberLauncherForActivityResult
                scope.launch { importAndProcess(p).also { File(p).delete() } }
            } else toast("请选择 PDF 文件")
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val p = copyUriToCache(uri, extFromUri(uri)) ?: return@rememberLauncherForActivityResult
            scope.launch { importAndProcess(p).also { File(p).delete() } }
        }
    }
    val detailPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                var extraCount = 0
                var okCount = 0
                busy = true; busyText = "正在导入行程单/明细…"
                try {
                    for (uri in uris.take(20)) {
                        val ext = extFromUri(uri)
                        if (ext != "pdf" && ext !in listOf("png", "jpg", "webp")) continue
                        val p = copyUriToCache(uri, ext) ?: continue
                        try {
                            val saved = withContext(Dispatchers.IO) { app.fs.importFile(p) }
                            ownedPaths.add(saved)
                            if (detailPath == null) {
                                attachDetail(saved) { msg -> toast(msg) }
                            } else {
                                extraPaths.add(saved)
                                extraCount++
                            }
                            okCount++
                        } catch (e: Exception) {
                            toast("导入行程单/明细失败：${e.message ?: "文件读取失败"}")
                        } finally {
                            File(p).delete()
                        }
                    }
                    if (extraCount > 0) toast("已额外添加 $extraCount 个明细/票据附件，导出时会一并合并")
                    if (okCount == 0 && uris.isNotEmpty()) toast("请选择 PDF 或常见图片格式的行程单/明细")
                } finally {
                    busy = false
                }
            }
        }
    }
    val detailImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val p = copyUriToCache(uri, extFromUri(uri)) ?: return@rememberLauncherForActivityResult
            scope.launch { importDetailAttachment(p).also { File(p).delete() } }
        }
    }
    fun persistPromptVouchers(list: List<Voucher>) {
        val base = savedPromptExpense ?: return
        val pairs = list.map { it.no to it.amount }
        savedPromptExpense = applyPaymentVouchersToExpense(base, pairs)
        val expenseId = base.id ?: return
        app.scope.launch {
            promptSaveMutex.withLock {
                try {
                    withContext(Dispatchers.IO) {
                        val latest = app.db.getExpense(expenseId) ?: return@withContext
                        app.db.updateExpense(applyPaymentVouchersToExpense(latest, pairs))
                    }
                } catch (_: Exception) {}
            }
        }
    }
    val voucherPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val p = copyUriToCache(uri, extFromUri(uri)) ?: return@rememberLauncherForActivityResult
            scope.launch {
                busy = true; busyText = "正在识别支付凭证…"
                try {
                    val info: PaymentVoucherInfo = withContext(Dispatchers.IO) { app.ocr.recognizePaymentVoucher(p) }
                    if (info.no == null && info.amount == null) {
                        if (savedPromptExpense != null) manualVoucherDialog = true else toast("未识别到单号或金额，请手动添加")
                    } else {
                        vouchers.add(Voucher(info.no, info.amount, info.date))
                        if (savedPromptExpense != null) persistPromptVouchers(vouchers.toList())
                        if (info.no != null) toast("已识别${info.noLabel ?: "单号"}：${info.no}")
                    }
                } catch (e: Exception) { toast("识别支付凭证失败：${e.message ?: e}") }
                finally { busy = false; File(p).delete() }
            }
        }
    }
    val diffPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val note = pendingDiffNote ?: ""
        pendingDiffNote = null
        if (uri == null) {
            // 用户取消选图：释放保存状态，界面可继续编辑或保存
            saving = false
            return@rememberLauncherForActivityResult
        }
        val cachePath = copyUriToCache(uri, extFromUri(uri))
        if (cachePath == null) {
            saving = false
            toast("无法读取所选图片")
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            busy = true; busyText = "正在识别差额票据…"
            var finalNote = note
            try {
                val saved = withContext(Dispatchers.IO) { app.fs.importFile(cachePath) }
                ownedPaths.add(saved); extraPaths.add(saved)
                var ticketAmount: Double? = null
                try { ticketAmount = withContext(Dispatchers.IO) { app.ocr.recognizeInvoice(saved).amount } } catch (_: Exception) {}
                val buf = StringBuilder(note)
                if (ticketAmount != null) buf.append("（差额票据金额 ¥${fmtMoney(ticketAmount)}）")
                finalNote = buf.toString()
                toast("差额票据已添加为附件")
            } catch (e: Exception) {
                toast("添加票据失败：${e.message ?: e}")
            } finally {
                busy = false
                File(cachePath).delete()
            }
            // 无论成功或失败都走保存流程（成功带备注与票据附件；失败按原备注保存，避免卡在保存中）
            finishSave(finalNote)
        }
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = tempCameraFile; tempCameraFile = null; tempCameraUri = null
        val mode = pendingCameraMode
        if (!ok || file == null) {
            pendingCameraMode = "invoice"
            file?.delete()
            return@rememberLauncherForActivityResult
        }
        val p = file.absolutePath
        scope.launch {
            try {
                when (mode) {
                    "voucher" -> {
                        pendingCameraMode = "invoice"
                        busy = true; busyText = "正在识别支付凭证…"
                        try {
                            val info: PaymentVoucherInfo = withContext(Dispatchers.IO) { app.ocr.recognizePaymentVoucher(p) }
                            if (info.no == null && info.amount == null) toast("未识别到单号或金额，请手动添加")
                            else {
                                vouchers.add(Voucher(info.no, info.amount, info.date))
                                if (info.no != null) toast("已识别${info.noLabel ?: "单号"}：${info.no}")
                            }
                        } catch (e: Exception) { toast("识别支付凭证失败：${e.message ?: e}") }
                        finally { busy = false }
                    }
                    "detail" -> {
                        pendingCameraMode = "invoice"
                        importDetailAttachment(p)
                    }
                    else -> {
                        pendingCameraMode = "invoice"
                        importAndProcess(p)
                    }
                }
            } finally { file.delete() }
        }
    }

    fun launchCamera(mode: String) {
        var f: File? = null
        try {
            val dir = File(activity.cacheDir, "camera").apply { mkdirs() }
            f = File(dir, "camera_${UUID.randomUUID()}.jpg")
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", f)
            tempCameraUri = uri
            tempCameraFile = f
            pendingCameraMode = mode
            cameraLauncher.launch(uri)
        } catch (e: Exception) {
            f?.delete()
            tempCameraUri = null; tempCameraFile = null; pendingCameraMode = "invoice"
            saving = false // 防御性兜底：相机启动失败时释放保存状态，避免按钮一直显示「正在保存…」
            toast("无法打开相机：${e.message ?: e}")
        }
    }

    fun appendNote(s: String) {
        val cur = notes.trim()
        notes = if (cur.isEmpty()) s else "$cur；$s"
    }

    finishSave = fSave@{ extraNote ->
        if (extraNote != null) appendNote(extraNote)
        val amt = amountText.trim().toDoubleOrNull()
        if (title.isBlank() || amt == null) { toast("请填写事项和有效金额"); saving = false; return@fSave }
        val nos = vouchers.map { it.no ?: "" }
        val amounts = vouchers.map { it.amount }
        val firstNo = vouchers.firstOrNull { !it.no.isNullOrBlank() }?.no
        val savedPaths = listOfNotNull(filePath, detailPath) + extraPaths
        val effectiveFrom = if (supportsItineraryDate(category)) dateFrom?.let { dayStart(it) } else null
        val effectiveTo = if (supportsItineraryDate(category)) dateTo?.let { dayStart(it) } else null
        val expense = Expense(
            id = editing?.id, projectId = projectId, category = category, title = title.trim(), amount = amt,
            date = dayStart(date), invoiceDate = invoiceDate?.let { dayStart(it) },
            vendor = vendor.trim().ifEmpty { null },
            type = if (filePath == null) ExpenseType.manual else if (FileStore.isImagePath(filePath!!)) ExpenseType.paperInvoice else ExpenseType.pdfInvoice,
            filePaths = savedPaths, sourceFilePaths = emptyList(),
            paymentNo = firstNo, paymentNos = nos, paymentAmounts = amounts,
            dateFrom = effectiveFrom, dateTo = effectiveTo,
            fromStation = fromStation.trim().ifEmpty { null }, toStation = toStation.trim().ifEmpty { null },
            notes = notes.trim().ifEmpty { null }
        )
        val keep = savedPaths.toSet()
        val owned = ownedPaths.toList()
        val prev = editing
        val inv = filePath; val det = detailPath
        val promptVoucher = prev == null && (inv != null || initialFile != null)
        saving = true
        scope.launch {
            val inserted = try {
                withContext(Dispatchers.IO) {
                    val eid: Long
                    val toSave = if (prev != null && expense.invoiceDate == null) {
                        // 避免覆盖编辑期间后台补写成功的开票日期
                        val latest = try { app.db.getExpense(prev.id!!)?.invoiceDate } catch (_: Exception) { null }
                        if (latest != null) expense.copy(invoiceDate = latest) else expense
                    } else expense
                    if (prev == null) eid = app.db.insertExpense(toSave)
                    else { app.db.updateExpense(toSave); eid = prev.id!! }
                    if (prev != null) {
                        for (old in (prev.filePaths + prev.sourceFilePaths).distinct()) if (old !in keep) app.fs.delete(old)
                    }
                    for (orphan in owned) if (orphan !in keep) app.fs.delete(orphan)
                    if (inv != null && det != null) {
                        try {
                            app.pdf.mergeInvoiceAndDetailInBackground(app.db, app.fs, eid, inv, det, app.fs.newMergedInvoicePath())
                        } catch (_: Exception) {}
                    }
                    app.db.getExpense(eid) ?: toSave.copy(id = eid)
                }
            } catch (e: Exception) { null }
            saving = false
            if (inserted == null) {
                toast("保存失败，请重试")
            } else {
                saved = true
                if (promptVoucher) savedPromptExpense = inserted
                else { scope.launch { snackbar.showSnackbar("已保存") }; onDone() }
            }
        }
    }

    var handleSave: () -> Unit = {}
    handleSave = hSave@{
        if (busy || saving) return@hSave
        val amt = amountText.trim().toDoubleOrNull()
        if (title.isBlank()) { toast("请填写费用事项"); return@hSave }
        if (amt == null || amt <= 0.0) { toast("请输入有效金额"); return@hSave }
        saving = true
        val voucherSum = vouchers.sumOf { it.amount ?: 0.0 }
        if (voucherSum > 0 && kotlin.math.abs(amt - voucherSum) >= 0.01) {
            val d = CompletableDeferred<String?>()
            diffDeferred = d; diffDialog = amt to voucherSum
            scope.launch {
                val action = d.await()
                diffDeferred = null; diffDialog = null
                when (action) {
                    "note" -> finishSave("支付凭证与发票差额 ¥${fmtMoney(kotlin.math.abs(amt - voucherSum))}")
                    "pick" -> {
                        pendingDiffNote = "支付凭证与发票差额 ¥${fmtMoney(kotlin.math.abs(amt - voucherSum))}"
                        try {
                            diffPicker.launch("image/*")
                        } catch (e: Exception) {
                            pendingDiffNote = null
                            saving = false
                            toast("无法打开相册：${e.message ?: e}")
                        }
                    }
                    "ignore" -> finishSave(null)
                    else -> saving = false
                }
            }
        } else finishSave(null)
    }

    LaunchedEffect(Unit) {
        // 项目类型从数据库 IO 读取，避免主线程读库；类型决定可选类别与默认类别。
        val pt = withContext(Dispatchers.IO) { app.db.getProject(projectId)?.type ?: ProjectType.business }
        projectType = pt
        category = if (editing != null) {
            ExpenseCategory.normalizeForProject(category, pt)
        } else if (pt == ProjectType.daily) {
            ExpenseCategory.taxi
        } else {
            ExpenseCategory.ticket
        }
        if (editing != null && editing.invoiceDate == null) {
            // 旧记录只尝试用 PDF 文本补开票日期；不重跑图片 OCR、不改其它字段。
            val pdfPath = (editing.filePaths + editing.sourceFilePaths).distinct()
                .firstOrNull { !FileStore.isImagePath(it) && it.lowercase().endsWith(".pdf") }
            if (pdfPath != null) {
                val parsedDate = withContext(Dispatchers.IO) {
                    try {
                        val text = app.pdf.extractText(pdfPath)
                        InvoiceParser.parseEInvoice(text).invoiceDate
                    } catch (_: Exception) { null }
                }
                if (parsedDate != null) {
                    val updated = withContext(Dispatchers.IO) {
                        try { app.db.backfillInvoiceDate(editing.id!!, parsedDate) } catch (_: Exception) { false }
                    }
                    if (updated && invoiceDate == null) invoiceDate = parsedDate
                }
            }
        }
        restoreInitial()
    }

    BackHandler {
        if (!busy && !saving) {
            if (!saved) for (p in ownedPaths) app.fs.delete(p)
            onBack()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(if (editing == null) "添加费用" else "编辑费用", fontWeight = FontWeight.W700) },
                navigationIcon = { IconButton(onClick = { if (!busy && !saving) { if (!saved) { for (p in ownedPaths) app.fs.delete(p) }; onBack() } }) { Icon(Icons.Default.ArrowBack, "返回") } }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                Button(onClick = { handleSave() }, enabled = !busy && !saving, modifier = Modifier.fillMaxWidth().padding(16.dp).height(50.dp)) {
                    Text(if (saving) "正在保存…" else "保存", fontWeight = FontWeight.W700)
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 120.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { if (!busy) pdfPicker.launch(arrayOf("application/pdf")) },
                        modifier = Modifier.weight(1f).height(42.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        enabled = !busy
                    ) { Text("导入 PDF 发票", fontSize = 13.sp) }
                    OutlinedButton(
                        onClick = { if (!busy) pickerSheet = "invoice" },
                        modifier = Modifier.weight(1f).height(42.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        enabled = !busy
                    ) { Text("导入纸质发票", fontSize = 13.sp) }
                }

                // 支付凭证：导入入口（拍照 / 图片相册）与手动添加单号
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Text("支付凭证", fontWeight = FontWeight.W600, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { if (!busy) pickerSheet = "voucher" },
                                enabled = !busy,
                                modifier = Modifier.weight(1f).height(40.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text("添加凭证", fontSize = 12.sp) }
                            OutlinedButton(
                                onClick = { manualVoucherDialog = true },
                                modifier = Modifier.weight(1f).height(40.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text("手动添加单号", fontSize = 12.sp) }
                        }
                    }
                }

                // 行程单 / 明细清单：导入入口（拍照 / 图片相册 / 多选 PDF）
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Text("行程单 / 明细清单", fontWeight = FontWeight.W600, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { if (!busy) pickerSheet = "detail" },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().height(40.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) { Text("导入行程单 / 明细清单", fontSize = 12.sp) }
                    }
                }

                Spacer(Modifier.height(16.dp))
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("费用事项 *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = amountText, onValueChange = { amountText = it }, label = { Text("金额（元）*") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = vendor, onValueChange = { vendor = it }, label = { Text("开票方 / 商户") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                val pt = projectType ?: ProjectType.business
                Spacer(Modifier.height(16.dp))
                Text("费用类别", fontWeight = FontWeight.W600, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (c in ExpenseCategory.categoriesFor(pt)) {
                        FilterChip(selected = category == c, onClick = { selectCategory(c) },
                            label = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CategoryIcon(c, Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(ExpenseCategory.displayLabel(c, pt), fontSize = 12.sp)
                                }
                            })
                    }
                }

                val isTicketOrFlight = category == ExpenseCategory.ticket || category == ExpenseCategory.flight
                if (supportsItineraryDate(category)) {
                    val fromLabel = when (category) {
                        ExpenseCategory.hotel -> "入住"
                        ExpenseCategory.ticket, ExpenseCategory.flight -> "出发"
                        else -> "开始"
                    }
                    val toLabel = when (category) {
                        ExpenseCategory.hotel -> "退房"
                        ExpenseCategory.ticket, ExpenseCategory.flight -> "到达"
                        else -> "结束"
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("实际日期", fontWeight = FontWeight.W600, fontSize = 14.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { pickDateInitial = dateFrom ?: date; dateTarget = DateTarget.FROM }, modifier = Modifier.weight(1f)) {
                            Text(dateFrom?.let { "$fromLabel ${fmtShortDate(it)}" } ?: "${fromLabel}日期", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { pickDateInitial = dateTo ?: dateFrom ?: date; dateTarget = DateTarget.TO }, modifier = Modifier.weight(1f)) {
                            Text(dateTo?.let { "$toLabel ${fmtShortDate(it)}" } ?: "${toLabel}日期", fontSize = 12.sp)
                        }
                    }
                    if (category == ExpenseCategory.hotel && dateGuessed) {
                        Spacer(Modifier.height(4.dp))
                        Text("日期由票据上的「共 N 天 + 开票日期」推测，请核对并调整", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                    if (isTicketOrFlight) {
                        Spacer(Modifier.height(4.dp))
                        Text("到达日期按票面填写；票面未注明到达日期时默认与出发同日", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val showRoute = fromStation.isNotBlank() || toStation.isNotBlank() || isTicketOrFlight
                if (showRoute) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(value = fromStation, onValueChange = { fromStation = it }, label = { Text(if (category == ExpenseCategory.flight) "出发地" else "出发站") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = toStation, onValueChange = { toStation = it }, label = { Text(if (category == ExpenseCategory.flight) "到达地" else "到达站") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("备注") }, modifier = Modifier.fillMaxWidth(), minLines = 2)

                // 已添加附件汇总：发票附件 → 主明细（含附加票据）→ 支付单号，统一「移除」按钮
                val hasAttachments = filePath != null || detailPath != null || extraPaths.isNotEmpty() || vouchers.isNotEmpty()
                if (hasAttachments) {
                    Spacer(Modifier.height(16.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                            filePath?.let { path ->
                                AttachedRow(
                                    text = "已添加附件：${if (FileStore.isImagePath(path)) "发票照片" else "发票 PDF"}（识别结果已预填）",
                                    emphasized = true,
                                    onRemove = {
                                        val p = filePath; filePath = null
                                        if (p != null && ownedPaths.remove(p)) app.fs.delete(p)
                                    }
                                )
                            }
                            detailPath?.let { path ->
                                AttachedRow(
                                    text = "主明细：${if (FileStore.isImagePath(path)) "图片" else "PDF"}（与发票合并）",
                                    emphasized = true,
                                    onRemove = {
                                        val p = detailPath; detailPath = null
                                        if (p != null && ownedPaths.remove(p)) app.fs.delete(p)
                                    }
                                )
                            }
                            for ((idx, p) in extraPaths.toList().withIndex()) {
                                AttachedRow(
                                    text = "附加票据 ${idx + 1}（${if (FileStore.isImagePath(p)) "图片" else "PDF"}）",
                                    emphasized = false,
                                    onRemove = { extraPaths.remove(p); if (ownedPaths.remove(p)) app.fs.delete(p) }
                                )
                            }
                            for (v in vouchers.toList()) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                                    PillTag(v.no ?: "（无单号）", MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(8.dp))
                                    Text(v.amount?.let { "¥${fmtMoney(it)}" } ?: "", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.weight(1f))
                                    TextButton(onClick = { vouchers.remove(v) }) { Text("移除", fontSize = 12.sp) }
                                }
                            }
                            if (vouchers.isNotEmpty()) {
                                val vsum = vouchers.sumOf { it.amount ?: 0.0 }
                                val amt = amountText.trim().toDoubleOrNull()
                                if (vsum > 0) {
                                    val mismatch = amt != null && kotlin.math.abs(amt - vsum) >= 0.01
                                    Text(
                                        "凭证合计 ¥${fmtMoney(vsum)}" + (if (mismatch) " · 与发票差额 ¥${fmtMoney(kotlin.math.abs(amt - vsum))}" else ""),
                                        fontSize = 12.sp,
                                        color = if (mismatch) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 2.dp, top = 2.dp, bottom = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Text("开票日期（自动读取，不可修改）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        Text(invoiceDate?.let { fmtDate(it) } ?: "未读取", fontSize = 15.sp, fontWeight = FontWeight.W600)
                    }
                }
            }

            if (busy) {
                Surface(color = MaterialTheme.colorScheme.background.copy(alpha = 0.85f), modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(12.dp))
                        Text(busyText, fontSize = 13.sp)
                    }
                }
            }
        }
    }

    dateTarget?.let { target ->
        AppDatePickerDialog(
            initialDate = pickDateInitial,
            onDismiss = { dateTarget = null },
            onConfirm = { d ->
                when (target) {
                    DateTarget.FROM -> {
                        if (dateTo != null && d.after(dateTo!!)) dateTo = d
                        dateFrom = d
                        date = d
                        dateGuessed = false
                    }
                    DateTarget.TO -> {
                        if (dateFrom != null && d.before(dateFrom!!)) dateFrom = d
                        dateTo = d
                        dateGuessed = false
                    }
                }
                dateTarget = null
            }
        )
    }

    if (manualVoucherDialog) {
        var no by remember { mutableStateOf("") }
        var vAmt by remember { mutableStateOf("") }
        var vDate by remember { mutableStateOf<Date?>(null) }
        var pickVDate by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { manualVoucherDialog = false },
            title = { Text("手动添加支付凭证") },
            text = {
                Column {
                    OutlinedTextField(value = no, onValueChange = { no = it }, label = { Text("支付单号") }, placeholder = { Text("交易单号 / 转账单号") }, singleLine = true)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(value = vAmt, onValueChange = { vAmt = it }, label = { Text("金额（元，可选）") }, singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    Spacer(Modifier.height(10.dp))
                    TextButton(onClick = { pickVDate = true }) { Text(vDate?.let { "交易日期：${fmtDate(it)}" } ?: "交易日期（可选）") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = no.trim(); val a = vAmt.trim().toDoubleOrNull()
                    if (n.isNotEmpty() || a != null) {
                        vouchers.add(Voucher(n.ifEmpty { null }, a, vDate))
                        if (savedPromptExpense != null) persistPromptVouchers(vouchers.toList())
                    }
                    manualVoucherDialog = false
                }) { Text("添加") }
            },
            dismissButton = { TextButton(onClick = { manualVoucherDialog = false }) { Text("取消") } }
        )
        if (pickVDate) {
            AppDatePickerDialog(
                initialDate = vDate ?: Date(),
                onDismiss = { pickVDate = false },
                onConfirm = { vDate = it; pickVDate = false }
            )
        }
    }

    if (savedPromptExpense != null) {
        BackHandler {
            savedPromptExpense = null
            onDone()
        }
    }
    savedPromptExpense?.let { base ->
        AlertDialog(
            onDismissRequest = { savedPromptExpense = null; onDone() },
            title = { Text("发票已保存", fontWeight = FontWeight.W700) },
            text = {
                Column {
                    Text("可继续导入支付凭证截图或输入支付单号，方便报销核对。", fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    Text("发票金额：¥${fmtMoney(base.amount)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (vouchers.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("已添加 ${vouchers.size} 条支付凭证", fontSize = 13.sp, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.primary)
                        val vsum = vouchers.sumOf { it.amount ?: 0.0 }
                        if (vsum > 0) {
                            val diff = kotlin.math.abs(base.amount - vsum)
                            Text(
                                "凭证合计 ¥${fmtMoney(vsum)}" + if (diff >= 0.01) "（与发票差额 ¥${fmtMoney(diff)}）" else "",
                                fontSize = 12.sp,
                                color = if (diff >= 0.01) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { if (!busy) voucherPicker.launch("image/*") },
                        enabled = !busy, modifier = Modifier.fillMaxWidth()
                    ) { Text(if (busy) "正在识别凭证…" else "导入支付凭证截图") }
                    OutlinedButton(
                        onClick = { manualVoucherDialog = true },
                        enabled = !busy, modifier = Modifier.fillMaxWidth()
                    ) { Text("输入支付单号") }
                    TextButton(
                        onClick = { savedPromptExpense = null; onDone() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("完成") }
                }
            }
        )
    }

    val ct = conflictText; val co = conflictOcr
    if (ct != null && co != null) {
        ModalBottomSheet(onDismissRequest = {
            conflictDeferred?.complete(null)
        }) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                Text("识别结果不一致", fontWeight = FontWeight.W700, fontSize = 17.sp)
                Text("同一份发票的文本解析与 OCR 结果不同，请选择采用哪一组：", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                ParsedSummary("文本解析", ct, onClick = { conflictDeferred?.complete(ct) })
                Spacer(Modifier.height(8.dp))
                ParsedSummary("OCR 识别", co, onClick = { conflictDeferred?.complete(co) })
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = { conflictDeferred?.complete(null) }, modifier = Modifier.fillMaxWidth()) { Text("都不采用，手动填写") }
            }
        }
    }

    diffDialog?.let { (invoice, vsum) ->
        val diff = kotlin.math.abs(invoice - vsum)
        AlertDialog(
            onDismissRequest = { diffDeferred?.complete(null) },
            title = { Text("支付凭证与发票金额不一致") },
            text = { Text("发票金额 ¥${fmtMoney(invoice)}，支付凭证合计 ¥${fmtMoney(vsum)}，差额 ¥${fmtMoney(diff)}。\n\n请选择处理方式：") },
            confirmButton = {
                TextButton(onClick = { diffDeferred?.complete("pick") }) { Text("从相册选票据") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { diffDeferred?.complete("ignore") }) { Text("忽略") }
                    TextButton(onClick = { diffDeferred?.complete("note") }) { Text("加备注") }
                }
            }
        )
    }

    pickerSheet?.let { mode ->
        val sheetTitle = when (mode) {
            "invoice" -> "导入纸质发票"
            "voucher" -> "添加支付凭证"
            else -> "导入行程单 / 明细清单"
        }
        val cameraMode = when (mode) {
            "invoice" -> "invoice"
            "voucher" -> "voucher"
            else -> "detail"
        }
        ModalBottomSheet(onDismissRequest = { pickerSheet = null }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                Text(sheetTitle, fontWeight = FontWeight.W700, fontSize = 17.sp)
                Spacer(Modifier.height(14.dp))
                OutlinedButton(
                    onClick = { pickerSheet = null; launchCamera(cameraMode) },
                    modifier = Modifier.fillMaxWidth().height(46.dp)
                ) { Text("拍照") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        pickerSheet = null
                        when (mode) {
                            "invoice" -> imagePicker.launch("image/*")
                            "voucher" -> voucherPicker.launch("image/*")
                            else -> detailImagePicker.launch("image/*")
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(46.dp)
                ) { Text("从图片相册选择") }
                if (mode == "detail") {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { pickerSheet = null; detailPicker.launch(arrayOf("application/pdf")) },
                        modifier = Modifier.fillMaxWidth().height(46.dp)
                    ) { Text("选择 PDF 文件（可多选）") }
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { pickerSheet = null }, modifier = Modifier.fillMaxWidth()) { Text("取消") }
            }
        }
    }
}

@Composable
private fun AttachedRow(text: String, emphasized: Boolean, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(
            text,
            fontSize = 12.sp,
            color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onRemove) { Text("移除", fontSize = 12.sp) }
    }
}

@Composable
private fun ParsedSummary(label: String, p: ParsedInvoice, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium, tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(label, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.primary)
            Text("金额：${p.amount?.let { "¥${fmtMoney(it)}" } ?: "—"}", fontSize = 13.sp)
            Text("日期：${p.date?.let { fmtDate(it) } ?: "—"}", fontSize = 13.sp)
            Text("开票方：${p.vendor ?: "—"}", fontSize = 13.sp)
            Text("事项：${p.title ?: "—"}", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
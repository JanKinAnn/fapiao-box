package com.tyco.fapiao_box.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.MainActivity
import com.tyco.fapiao_box.data.FileStore
import com.tyco.fapiao_box.model.Expense
import com.tyco.fapiao_box.model.Project
import com.tyco.fapiao_box.service.PdfMergeItem
import com.tyco.fapiao_box.service.PdfService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectDetailScreen(
    activity: MainActivity,
    projectId: Long,
    onBack: () -> Unit,
    onAddExpense: (Long) -> Unit,
    onEditExpense: (Long, Long) -> Unit,
    onPreview: (path: String, title: String?, subtitle: String?, shareText: String?) -> Unit
) {
    val app = FapiaoApp.from(activity)
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var project by remember { mutableStateOf<Project?>(null) }
    var expenses by remember { mutableStateOf<List<Expense>>(emptyList()) }
    var exporting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Expense?>(null) }
    var deleteConfirm by remember { mutableStateOf<Expense?>(null) }

    suspend fun load() {
        val (p, list) = withContext(Dispatchers.IO) { app.db.getProject(projectId) to app.db.listExpenses(projectId) }
        project = p; expenses = list
    }

    LaunchedEffect(projectId) { load() }

    fun isMergedWithoutStamp(e: Expense): Boolean =
        e.filePaths.isNotEmpty() && FileStore.isMergedInvoicePath(e.filePaths.first()) && e.sourceFilePaths.isNotEmpty()

    suspend fun buildSignature(p: Project, list: List<Expense>): String {
        val md = MessageDigest.getInstance("SHA-256")
        val sb = StringBuilder("native-v1|")
        sb.append(p.title).append('|').append(p.purpose ?: "").append('|')
            .append(p.startDate.time).append('|').append(p.endDate?.time ?: 0).append('|')
        for (e in list) {
            sb.append(e.category.name).append('\u0001').append(e.title).append('\u0001').append(e.amount)
                .append('\u0001').append(e.date.time).append('\u0001').append(e.vendor ?: "")
                .append('\u0001').append(e.type.name).append('\u0001')
                .append(e.filePaths.joinToString("|")).append('\u0001')
                .append(e.sourceFilePaths.joinToString("|")).append('\u0001')
                .append(e.paymentNo ?: "").append('\u0001').append(e.paymentNos.joinToString("|")).append('\u0001')
                .append(e.paymentAmounts.joinToString("|") { it?.toString() ?: "" }).append('\u0001')
                .append(e.dateFrom?.time ?: 0).append('\u0001').append(e.dateTo?.time ?: 0).append('\u0001')
                .append(e.fromStation ?: "").append('\u0001').append(e.toStation ?: "").append('\u0001')
                .append(e.notes ?: "").append('\u0001')
                .append(isMergedWithoutStamp(e)).append('\n')
            // 文件内容摘要：文件被替换但路径不变时也能让缓存失效
            for (f in (e.filePaths + e.sourceFilePaths)) {
                try {
                    val d = MessageDigest.getInstance("SHA-256").digest(File(f).readBytes())
                    sb.append(f).append('=').append(d.joinToString("") { "%02x".format(it) }).append('\n')
                } catch (_: Exception) { sb.append(f).append("=missing\n") }
            }
        }
        sb.append("generator=2")
        return "native-v1:" + md.digest(sb.toString().toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun exportPdf() {
        val p = project ?: return
        if (exporting) return
        scope.launch {
            val list = expenses
            val items = mutableListOf<PdfMergeItem>()
            var total = 0.0
            for (e in list) {
                if (e.filePaths.isEmpty()) continue
                val nos = PdfService.paymentNosForExpense(e)
                val mode = PdfService.stampModeForExpense(e.category, nos)
                items.add(PdfMergeItem(
                    path = e.filePaths.first(),
                    extraPaths = e.filePaths.drop(1),
                    paymentNos = if (isMergedWithoutStamp(e)) emptyList() else nos,
                    paymentAmounts = e.paymentAmounts,
                    notes = e.notes,
                    stampMode = mode
                ))
                total += e.amount
            }
            if (items.isEmpty()) {
                snackbar.showSnackbar("暂无发票附件可合并，请先添加发票或拍照")
                return@launch
            }
            val totalAttachments = items.sumOf { it.allPaths.size }
            val signature = withContext(Dispatchers.IO) { buildSignature(p, list) }
            val cached = withContext(Dispatchers.IO) { app.fs.readExportCache(projectId) }
            if (cached != null && cached.isValid && cached.signature == signature) {
                onPreview(cached.path, cached.fileName, "共 ${cached.totalAttachments} 个附件 · 合计 ¥${fmtMoney(cached.totalAmount)}",
                    "「${p.title}」项目发票汇总（共 ${cached.totalAttachments} 个附件 · 合计 ¥${fmtMoney(cached.totalAmount)}）")
                return@launch
            }
            exporting = true
            var outName = ""; var outPath = ""
            try {
                val result = withContext(Dispatchers.IO) {
                    val dir = app.fs.exportDir
                    val safeTitle = p.title.replace(Regex("""[\\/:*?"<>|\s]+"""), "_")
                    val dateStr = ymdCompact(p.startDate)
                    var name = "${safeTitle}_发票汇总_$dateStr.pdf"
                    var path = File(dir, name).absolutePath
                    var suffix = 2
                    while (File(path).exists()) {
                        name = "${safeTitle}_发票汇总_${dateStr}_$suffix.pdf"
                        path = File(dir, name).absolutePath
                        suffix++
                    }
                    app.pdf.mergeToPdf(items, path)
                    app.fs.writeExportCache(projectId, FileStore.ExportCacheEntry(signature, path, name, totalAttachments, total))
                    name to path
                }
                outName = result.first; outPath = result.second
            } catch (e: Exception) {
                snackbar.showSnackbar("导出失败: ${e.message ?: e}")
            } finally { exporting = false }
            if (outPath.isEmpty()) return@launch
            onPreview(outPath, outName, "共 $totalAttachments 个附件 · 合计 ¥${fmtMoney(total)}",
                "「${p.title}」项目发票汇总（共 $totalAttachments 个附件 · 合计 ¥${fmtMoney(total)}）")
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(project?.title ?: "项目详情", fontWeight = FontWeight.W700, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { onAddExpense(projectId) },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("添加费用") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = Color.White
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Button(
                    onClick = { exportPdf() }, enabled = !exporting,
                    modifier = Modifier.fillMaxWidth().padding(16.dp).height(50.dp)
                ) { Text(if (exporting) "正在合并生成…" else "合并导出 PDF", fontWeight = FontWeight.W700) }
            }
        }
    ) { pad ->
        val p = project
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            if (p != null) {
                item {
                    val total = expenses.sumOf { it.amount }
                    val attCount = expenses.sumOf { it.filePaths.size }
                    SummaryHeaderCard(
                        header = "项目合计",
                        amount = total,
                        subHeader = listOfNotNull(
                            fmtDateRange(p.startDate, p.endDate),
                            p.purpose?.takeIf { it.isNotBlank() }
                        ).joinToString(" · "),
                        footer = "${expenses.size} 笔费用 · $attCount 个附件 · ${p.type.label}",
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp)
                    )
                }
                if (expenses.isNotEmpty()) {
                    item {
                        val groups = expenses.groupBy { it.category }
                        FlowRowCompat(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            for ((cat, list) in groups) {
                                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 1.dp,
                                    modifier = Modifier.padding(end = 8.dp, bottom = 8.dp)) {
                                    Text("${cat.emoji} ${cat.label} ¥${fmtMoney(list.sumOf { it.amount })}",
                                        fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                                }
                            }
                        }
                    }
                }
            }
            if (expenses.isEmpty()) {
                item { EmptyState("🧾", "还没有费用记录", "点击右下角按钮添加第一笔费用") }
            } else {
                items(expenses, key = { it.id ?: 0L }) { e ->
                    ExpenseCard(e) { selected = e }
                }
            }
        }
    }

    selected?.let { e ->
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Text(e.title, fontWeight = FontWeight.W700, fontSize = 16.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("¥${fmtMoney(e.amount)} · ${fmtDate(e.date)} · ${e.category.emoji} ${e.category.label}",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp))
                Spacer(Modifier.height(8.dp))
                if (e.filePaths.isNotEmpty()) {
                    Text("附件", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                    for ((idx, path) in e.filePaths.withIndex()) {
                        ListTile(
                            leading = { Text(if (FileStore.isImagePath(path)) "🖼" else "📄") },
                            title = { Text("附件 ${idx + 1} · ${if (idx == 0) "发票" else "明细/附加票据"}（${path.substringAfterLast('.', "").uppercase()}）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            subtitle = { Text(if (idx == 0) "点击预览" else "明细/附加票据，点击预览") },
                            onClick = { selected = null; onPreview(path, e.title, "¥${fmtMoney(e.amount)}", null) }
                        )
                    }
                } else {
                    ListTile(leading = { Text("🚫") }, title = { Text("无附件") }, onClick = {})
                }
                HorizontalDivider()
                ListTile(leading = { Text("✏️") }, title = { Text("编辑") }, onClick = { selected = null; e.id?.let { onEditExpense(projectId, it) } })
                ListTile(leading = { Text("🗑") }, title = { Text("删除", color = MaterialTheme.colorScheme.error) },
                    onClick = { selected = null; deleteConfirm = e })
            }
        }
    }

    deleteConfirm?.let { e ->
        AlertDialog(
            onDismissRequest = { deleteConfirm = null },
            title = { Text("删除费用") },
            text = { Text("确定删除「${e.title}」这笔费用吗？") },
            confirmButton = {
                TextButton(onClick = {
                    deleteConfirm = null
                    val eid = e.id ?: return@TextButton
                    scope.launch {
                        withContext(Dispatchers.IO) { app.db.deleteExpense(eid) }
                        load()
                        val res = withTimeoutOrNull(5000) {
                            snackbar.showSnackbar("已删除「${e.title}」", actionLabel = "撤销", duration = SnackbarDuration.Short)
                        }
                        if (res == SnackbarResult.ActionPerformed) {
                            withContext(Dispatchers.IO) { app.db.insertExpense(e.copy(id = null)) }
                            load()
                        } else {
                            withContext(Dispatchers.IO) {
                                for (f in (e.filePaths + e.sourceFilePaths).distinct()) app.fs.delete(f)
                            }
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteConfirm = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun ExpenseCard(e: Expense, onClick: () -> Unit) {
    val hasInvoice = e.filePaths.isNotEmpty()
    val hasPayment = !e.paymentNo.isNullOrEmpty() || e.paymentNos.isNotEmpty()
    val isPaper = e.type.name == "paperInvoice"
    val catColor = Color(e.category.color)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).clickable(onClick = onClick)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(42.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(shape = RoundedCornerShape(13.dp), color = catColor.copy(alpha = 0.13f), modifier = Modifier.fillMaxSize()) {
                    Box(contentAlignment = Alignment.Center) { Text(e.category.emoji, fontSize = 19.sp) }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(e.title, fontWeight = FontWeight.W600, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!e.vendor.isNullOrBlank()) {
                    Text(e.vendor, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                    Text(fmtDate(e.date), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (e.dateFrom != null || e.dateTo != null) {
                        val range = "${e.dateFrom?.let { fmtShortDate(it) } ?: ""}~${e.dateTo?.let { fmtShortDate(it) } ?: ""}"
                        Text(" · $range", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!e.fromStation.isNullOrBlank() || !e.toStation.isNullOrBlank()) {
                        Text(" · ${e.fromStation ?: "?"}→${e.toStation ?: "?"}", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    when {
                        isPaper && !hasInvoice -> PillTag("无发票", Color(0xFFE67700))
                        !hasInvoice -> PillTag("无发票", Color(0xFFE67700))
                    }
                    if (!hasPayment) PillTag("无支付凭证", Color(0xFF868E96))
                    if (e.paymentNos.size > 1 || (e.paymentNos.isNotEmpty() && e.paymentNo.isNullOrEmpty())) {
                        PillTag("支付单 ${e.paymentNos.size} 笔", Color(0xFF1971C2))
                    }
                    if (isPaper) PillTag("纸质票据", Color(0xFF0C8599))
                }
                if (!e.notes.isNullOrBlank()) {
                    Text(e.notes, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                }
            }
            Spacer(Modifier.width(8.dp))
            Text("¥${fmtMoney(e.amount)}", fontWeight = FontWeight.W700, fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlowRowCompat(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(modifier = modifier, content = { content() })
}
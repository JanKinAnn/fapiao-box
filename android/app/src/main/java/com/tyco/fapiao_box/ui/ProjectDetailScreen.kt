package com.tyco.fapiao_box.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.MainActivity
import com.tyco.fapiao_box.data.FileStore
import com.tyco.fapiao_box.model.*
import com.tyco.fapiao_box.service.exportProjectPdf
import com.tyco.fapiao_box.service.loadExportSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectDetailScreen(
    activity: MainActivity,
    projectId: Long,
    onBack: () -> Unit,
    onAddExpense: (Long) -> Unit,
    onEditExpense: (Long, Long) -> Unit,
    onEditAllowance: (Long, Long?) -> Unit,
    onPreview: (path: String, title: String?, subtitle: String?, shareText: String?, exportProjectId: Long?) -> Unit
) {
    val app = FapiaoApp.from(activity)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var project by remember { mutableStateOf<Project?>(null) }
    var expenses by remember { mutableStateOf<List<Expense>>(emptyList()) }
    var exporting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Expense?>(null) }
    var deleteConfirm by remember { mutableStateOf<Expense?>(null) }
    var showSettings by remember { mutableStateOf(false) }

    suspend fun load() {
        val (p, list) = withContext(Dispatchers.IO) { app.db.getProject(projectId) to app.db.listExpenses(projectId) }
        project = p; expenses = list
    }

    LaunchedEffect(projectId) { load() }

    // 从补助设置/编辑费用返回时立即刷新数据
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) scope.launch { load() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun exportPdf() {
        if (project == null || exporting) return
        scope.launch {
            exporting = true
            try {
                val outcome = exportProjectPdf(app, projectId, loadExportSettings(activity))
                if (outcome == null) {
                    snackbar.showSnackbar("暂无可合并的发票或空白贴票页，请先添加费用或发票")
                    return@launch
                }
                val sub = "共 ${outcome.totalAttachments} 个附件 · 合计 ¥${fmtMoney(outcome.totalAmount)}"
                val share = "「${outcome.projectTitle}」项目发票汇总（共 ${outcome.totalAttachments} 个附件 · 合计 ¥${fmtMoney(outcome.totalAmount)}）"
                onPreview(outcome.path, outcome.fileName, sub, share, projectId)
            } catch (e: Exception) {
                snackbar.showSnackbar("导出失败: ${e.message ?: e}")
            } finally { exporting = false }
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
        val visibleExpenses = expenses.filter { it.category != ExpenseCategory.allowance }
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            if (p != null) {
                item {
                    val total = expenses.sumOf { it.amount }
                    val attCount = visibleExpenses.sumOf { it.filePaths.size }
                    SummaryHeaderCard(
                        header = "项目合计",
                        amount = total,
                        subHeader = listOfNotNull(
                            fmtDateRange(p.startDate, p.endDate),
                            p.purpose?.takeIf { it.isNotBlank() }
                        ).joinToString(" · "),
                        footer = "${visibleExpenses.size} 笔费用 · $attCount 个附件 · ${p.type.label}",
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
                        trailing = {
                            IconButton(
                                onClick = { showSettings = true },
                                modifier = Modifier.size(36.dp).background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
                            ) {
                                Icon(Icons.Default.Settings, contentDescription = "项目设置", tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                        }
                    )
                }
                if (p.type == ProjectType.business) {
                    item {
                        val allowanceExpense = expenses.firstOrNull { it.category == ExpenseCategory.allowance }
                        val allowanceResult = AllowanceCalculator.compute(expenses, AllowanceCalculator.configFrom(allowanceExpense))
                        AllowanceSummaryCard(allowanceResult, allowanceExpense != null) {
                            onEditAllowance(projectId, allowanceExpense?.id)
                        }
                    }
                }
                if (visibleExpenses.isNotEmpty()) {
                    item {
                        val groups = visibleExpenses.groupBy { it.category }
                        FlowRowCompat(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            for ((cat, list) in groups) {
                                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 1.dp,
                                    modifier = Modifier.padding(end = 8.dp, bottom = 8.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        CategoryIcon(cat, Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("${ExpenseCategory.displayLabel(cat, p.type)} ¥${fmtMoney(list.sumOf { it.amount })}", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (visibleExpenses.isEmpty()) {
                item { EmptyState("🧾", "还没有费用记录", "点击右下角按钮添加第一笔费用") }
            } else {
                items(visibleExpenses, key = { it.id ?: 0L }) { e ->
                    ExpenseCard(e) { selected = e }
                }
            }
        }
    }

    if (showSettings) {
        project?.let { p ->
            ProjectSettingsSheet(
                project = p,
                onDismiss = { showSettings = false },
                onSaved = { updated ->
                    project = updated
                    showSettings = false
                    scope.launch { snackbar.showSnackbar("已保存") }
                }
            )
        }
    }

    selected?.let { e ->
        val range = itineraryRange(e)
        val dateText = if (e.category == ExpenseCategory.refundFee) fmtDate(displayDate(e))
            else if (range != null) fmtDateRange(range.first, range.second) else fmtDate(displayDate(e))
        val type = project?.type ?: ProjectType.business
        ModalBottomSheet(
            onDismissRequest = { selected = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
        ) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CategoryIconBadge(e.category, 38.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.title, fontWeight = FontWeight.W700, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(3.dp))
                        Text("¥${fmtMoney(e.amount)} · $dateText · ${ExpenseCategory.displayLabel(e.category, type)}",
                            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text("附件", fontSize = 12.sp, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                if (e.filePaths.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            for ((idx, path) in e.filePaths.withIndex()) {
                                if (idx > 0) HorizontalDivider(
                                    Modifier.padding(start = 56.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                                )
                                ListTile(
                                    leading = {
                                        PillTag(
                                            if (FileStore.isImagePath(path)) "图片" else path.substringAfterLast('.', "PDF").uppercase(),
                                            MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    title = { Text("附件 ${idx + 1} · ${if (idx == 0) "发票" else "明细/附加票据"}", fontWeight = FontWeight.W500, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    subtitle = { Text(if (idx == 0) "点击预览" else "明细/附加票据，点击预览", fontSize = 12.sp) },
                                    trailing = { Icon(Icons.Default.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) },
                                    onClick = { selected = null; onPreview(path, e.title, "¥${fmtMoney(e.amount)}", null, null) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                    leadingWidth = 54.dp
                                )
                            }
                        }
                    }
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("未添加发票附件", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp))
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = {
                            selected = null
                            e.id?.let { onEditExpense(projectId, it) }
                        },
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(Icons.Default.Edit, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("编辑", fontWeight = FontWeight.W600)
                    }
                    OutlinedButton(
                        onClick = { selected = null; deleteConfirm = e },
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(Icons.Default.Delete, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("删除", fontWeight = FontWeight.W600)
                    }
                }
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
    val hasPayment = !e.paymentNo.isNullOrBlank() || e.paymentNos.any { it.isNotBlank() } || e.paymentAmounts.any { it != null }
    val isPaper = e.type.name == "paperInvoice"
    val range = itineraryRange(e)
    val dateText = if (e.category == ExpenseCategory.refundFee) fmtDate(displayDate(e))
        else if (range != null) fmtDateRange(range.first, range.second) else fmtDate(displayDate(e))
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).clickable(onClick = onClick)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            CategoryIconBadge(e.category, 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(e.title, fontWeight = FontWeight.W600, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!e.vendor.isNullOrBlank()) {
                    Text(e.vendor, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                    Text(dateText, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!e.fromStation.isNullOrBlank() || !e.toStation.isNullOrBlank()) {
                        Text(" · ${e.fromStation ?: "?"}→${e.toStation ?: "?"}", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (!hasInvoice) PillTag("无发票", Color(0xFFE67700))
                    if (!hasPayment) PillTag("无支付凭证", Color(0xFF868E96))
                    val realNos = e.paymentNos.count { it.isNotBlank() }
                    if (realNos > 1) {
                        PillTag("支付单 $realNos 笔", Color(0xFF1971C2))
                    }
                    if (isPaper) PillTag("纸质票据", Color(0xFF0C8599))
                    if (e.invoiceDate != null) PillTag("开票 ${fmtShortDate(e.invoiceDate)}", Color(0xFF495057))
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
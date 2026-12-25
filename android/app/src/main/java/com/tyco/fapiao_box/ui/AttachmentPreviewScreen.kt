package com.tyco.fapiao_box.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.MainActivity
import com.tyco.fapiao_box.service.ExportSettings
import com.tyco.fapiao_box.service.exportProjectPdf
import com.tyco.fapiao_box.service.loadExportSettings
import com.tyco.fapiao_box.service.saveExportSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentPreviewScreen(
    activity: MainActivity,
    path: String,
    title: String?,
    subtitle: String?,
    shareText: String?,
    exportProjectId: Long? = null,
    onBack: () -> Unit
) {
    val app = FapiaoApp.from(activity)
    val scope = rememberCoroutineScope()
    var currentPath by remember(path) { mutableStateOf(path) }
    var currentTitle by remember(path) { mutableStateOf(title) }
    var currentSubtitle by remember(path) { mutableStateOf(subtitle) }
    var currentShareText by remember(path) { mutableStateOf(shareText) }
    var pages by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }

    val initialSettings = remember { loadExportSettings(app) }
    var settings by remember { mutableStateOf(initialSettings) }
    var appliedSettings by remember { mutableStateOf(initialSettings) }
    var regenerating by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    // 导出文件名固定，重新生成后 currentPath 字符串不变；用计数器强制 LaunchedEffect 重绘新 PDF
    var renderNonce by remember { mutableStateOf(0) }

    fun applySettings(target: ExportSettings) {
        settings = target
        saveExportSettings(app, target)
        val pid = exportProjectId ?: return
        if (target == appliedSettings) return
        scope.launch {
            regenerating = true
            try {
                val outcome = withContext(Dispatchers.IO) { exportProjectPdf(app, pid, target) }
                if (outcome == null) {
                    snackbar.showSnackbar("设置已保存，但没有可导出的费用内容")
                } else {
                    appliedSettings = target
                    currentPath = outcome.path
                    currentTitle = outcome.fileName
                    currentSubtitle = "共 ${outcome.totalAttachments} 个附件 · 合计 ¥${fmtMoney(outcome.totalAmount)}"
                    currentShareText = "「${outcome.projectTitle}」项目发票汇总（共 ${outcome.totalAttachments} 个附件 · 合计 ¥${fmtMoney(outcome.totalAmount)}）"
                    renderNonce += 1
                    snackbar.showSnackbar("设置已保存并生效")
                }
            } catch (e: Exception) {
                snackbar.showSnackbar("设置已保存，重新生成失败：${e.message ?: e}")
            } finally { regenerating = false }
        }
    }

    LaunchedEffect(currentPath, renderNonce) {
        loading = true; error = null
        try {
            pages = withContext(Dispatchers.IO) { renderAll(currentPath) }
        } catch (e: Exception) {
            error = e.message ?: "无法预览该文件"
        } finally { loading = false }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(currentTitle ?: File(currentPath).name, fontWeight = FontWeight.W700, fontSize = 15.sp, maxLines = 1)
                        val sub = currentSubtitle
                        if (!sub.isNullOrBlank()) Text(sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            val ok = activity.shareFileWithChooser(currentPath, currentShareText)
                            if (!ok) scope.launch { snackbar.showSnackbar("分享失败：文件不存在或无法打开") }
                        },
                        enabled = !regenerating,
                        modifier = Modifier.weight(1f).height(50.dp)
                    ) {
                        if (regenerating) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                            Spacer(Modifier.width(8.dp))
                            Text("正在更新 PDF…", fontWeight = FontWeight.W700)
                        } else {
                            Text("分享", fontWeight = FontWeight.W700)
                        }
                    }
                    if (exportProjectId != null) {
                        Spacer(Modifier.width(10.dp))
                        OutlinedButton(
                            onClick = { showSettings = true },
                            enabled = !regenerating,
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.size(50.dp)
                        ) { Icon(Icons.Default.Settings, contentDescription = "导出设置") }
                    }
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().background(ComposeColor(0xFFE9ECEF))) {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                error != null -> EmptyState("⚠️", "预览失败", error)
                pages.isEmpty() -> EmptyState("📄", "没有可预览的内容", null)
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(pages.size) { i ->
                        Surface(shape = RoundedCornerShape(8.dp), tonalElevation = 2.dp, color = ComposeColor.White) {
                            Image(
                                bitmap = pages[i].asImageBitmap(),
                                contentDescription = "第 ${i + 1} 页",
                                modifier = Modifier.fillMaxWidth().padding(8.dp),
                                contentScale = ContentScale.FillWidth
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSettings && exportProjectId != null) {
        var draft by remember(settings) { mutableStateOf(settings) }
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("导出设置", fontWeight = FontWeight.W700) },
            text = {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("盖印支付单号", fontSize = 14.sp, fontWeight = FontWeight.W600)
                            Text("在发票、明细和空白贴票页上打印支付单号和金额", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = draft.stampPaymentNo,
                            onCheckedChange = { draft = draft.copy(stampPaymentNo = it) }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("空白贴票页", fontSize = 14.sp, fontWeight = FontWeight.W600)
                            Text("没有发票附件时打印横版空白贴票页（仅支付单号会盖印在贴票页上）", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = draft.blankTicketPages,
                            onCheckedChange = { draft = draft.copy(blankTicketPages = it) }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("出差统计页", fontSize = 14.sp, fontWeight = FontWeight.W600)
                            Text("在横置 A4 白纸上汇总各类票据张数与金额、出差天数、差旅补助和共报销总额（仅出差项目生效）", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = draft.businessSummary,
                            onCheckedChange = { draft = draft.copy(businessSummary = it) }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showSettings = false
                    applySettings(draft)
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showSettings = false }) { Text("取消") } }
        )
    }
}

private fun renderAll(path: String): List<Bitmap> {
    val file = File(path)
    if (!file.isFile) throw IllegalStateException("文件不存在")
    if (File(path).name.lowercase().let { it.endsWith(".jpg") || it.endsWith(".jpeg") || it.endsWith(".png") || it.endsWith(".webp") || it.endsWith(".bmp") }) {
        val bmp = BitmapFactory.decodeFile(path) ?: throw IllegalStateException("图片解码失败")
        return listOf(bmp)
    }
    val out = mutableListOf<Bitmap>()
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        PdfRenderer(pfd).use { renderer ->
            for (i in 0 until renderer.pageCount) {
                renderer.openPage(i).use { page ->
                    val scale = 2.0
                    val w = maxOf(1, (page.width * scale).toInt())
                    val h = maxOf(1, (page.height * scale).toInt())
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    renderPdfPage(bmp, page)
                    out.add(bmp)
                }
            }
        }
    }
    return out
}

/** 将 PDF 页面按位图尺寸等比缩放铺满（与 PdfService.renderPageBitmap 保持一致）。 */
private fun renderPdfPage(bmp: Bitmap, page: PdfRenderer.Page) {
    val matrix = Matrix().apply {
        setScale(bmp.width / page.width.toFloat(), bmp.height / page.height.toFloat())
    }
    page.render(bmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
}
package com.tyco.fapiao_box.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.data.Db
import com.tyco.fapiao_box.data.FileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MailInboxScreen(
    onBack: () -> Unit,
    onAccount: () -> Unit,
    onPickProjectForImport: (List<String>) -> Unit
) {
    val app = FapiaoApp.from(LocalContext.current)
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var mails by remember { mutableStateOf<List<Db.MailRow>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var syncing by remember { mutableStateOf(false) }
    var detailMail by remember { mutableStateOf<Db.MailRow?>(null) }
    var resetConfirm by remember { mutableStateOf(false) }

    suspend fun load() {
        mails = withContext(Dispatchers.IO) { app.db.listMails() }
        loading = false
    }

    fun sync() {
        if (syncing) return
        syncing = true
        scope.launch {
            val msg = try {
                val res = withContext(Dispatchers.IO) {
                    app.auth.restoreLocal()
                    app.mailService.sync()
                }
                when {
                    res.error != null -> "同步失败：${res.error}"
                    res.newMails > 0 -> "已导入 ${res.newMails} 封新邮件"
                    else -> "已是最新"
                }
            } catch (e: Exception) { "同步失败：${e.message ?: "未知错误"}" }
            syncing = false
            load()
            snackbar.showSnackbar(msg)
        }
    }

    LaunchedEffect(Unit) {
        load()
        sync()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("邮箱收件", fontWeight = FontWeight.W700) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } },
                actions = {
                    if (syncing) {
                        CircularProgressIndicator(Modifier.padding(end = 12.dp).size(20.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { sync() }) { Icon(Icons.Default.Refresh, "刷新同步") }
                    }
                    TextButton(onClick = onAccount) { Text("账号") }
                }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            val u = app.auth.user.collectAsState().value
            val addr = u?.mailAccount?.assignedAddress ?: u?.mailAccount?.originalAddress
            if (!addr.isNullOrEmpty()) {
                Surface(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.07f)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("收票邮箱：$addr", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                        Text("清空", fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.clickable { resetConfirm = true }.padding(4.dp))
                    }
                }
            }
            if (loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else if (mails.isEmpty()) {
                EmptyState("📭", "收件箱为空", "发票邮件会自动收取并保存附件；也可点击右上角刷新同步")
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                    items(mails, key = { it.id }) { m ->
                        Surface(
                            shape = RoundedCornerShape(16.dp), tonalElevation = 1.dp, shadowElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)
                                .clickable { detailMail = m }
                        ) {
                            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(m.subject?.ifBlank { "（无主题）" } ?: "（无主题）", fontWeight = FontWeight.W600, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.height(4.dp))
                                    Text(listOfNotNull(m.sender, fmtDateTime(m.receivedAt)).joinToString(" · "),
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.height(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (m.imported) PillTag("已导入", Color(0xFF2B8A3E))
                                        if (m.attCount > 0) PillTag("附件 ${m.attCount}", Color(0xFF0B7285))
                                        if (m.detailCount > 0) PillTag("明细 ${m.detailCount}", Color(0xFF7048E8))
                                        if (!m.links.isNullOrBlank()) PillTag("含链接", Color(0xFFE67700))
                                    }
                                }
                                Text("›", fontSize = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }

    detailMail?.let { m ->
        var attachments by remember { mutableStateOf<List<Db.MailAttachment>>(emptyList()) }
        val links = remember(m.id) { app.db.mailLinks(m.id) }
        LaunchedEffect(m.id) { attachments = withContext(Dispatchers.IO) { app.db.mailAttachments(m.id) } }
        ModalBottomSheet(onDismissRequest = { detailMail = null }) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                Text(m.subject?.ifBlank { "（无主题）" } ?: "（无主题）", fontWeight = FontWeight.W700, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(m.sender, fmtDateTime(m.receivedAt)).joinToString(" · "), fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                val importable = attachments.filter { isImportableAttachment(it.path) }
                if (attachments.isEmpty()) {
                    Text("这封邮件没有可导入的发票附件", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text("附件（${attachments.size}）", fontWeight = FontWeight.W600, fontSize = 13.sp)
                    for ((i, a) in attachments.withIndex()) {
                        ListTile(
                            contentPadding = PaddingValues(horizontal = 0.dp),
                            leading = { Text(if (FileStore.isImagePath(a.path)) "🖼" else "📄") },
                            title = { Text("${attachmentLabel(a.kind)} ${i + 1}", fontSize = 14.sp) },
                            subtitle = { Text(File(a.path).name, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        )
                    }
                    if (importable.isNotEmpty()) {
                        Button(
                            onClick = {
                                val paths = importable.map { it.path }
                                val mailId = m.id
                                detailMail = null
                                // 复制到私有发票目录，再走统一的「归属项目 → 添加费用」流程
                                val copied = paths.mapNotNull { try { app.fs.importFile(it) } catch (_: Exception) { null } }
                                if (copied.isEmpty()) {
                                    scope.launch { snackbar.showSnackbar("附件导入失败") }
                                } else {
                                    withContextlessMarkImported(app, mailId, scope)
                                    onPickProjectForImport(copied)
                                }
                            },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                        ) { Text("导入到项目") }
                    } else {
                        Text("暂无可直接导入的发票附件（OFD 请从原链接下载 PDF）", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    }
                }
                if (links.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("邮件中的下载链接（${links.size}）", fontWeight = FontWeight.W600, fontSize = 13.sp)
                    for (l in links) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(l, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).clickable {
                                    runCatching { uriHandler.openUri(l) }.onFailure {
                                        scope.launch { snackbar.showSnackbar("无法打开链接，请点击复制") }
                                    }
                                }.padding(vertical = 4.dp))
                            TextButton(onClick = {
                                clipboard.setText(AnnotatedString(l))
                                scope.launch { snackbar.showSnackbar("链接已复制") }
                            }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("复制", fontSize = 12.sp) }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                val mailCopy = m
                val attCopy = attachments
                TextButton(onClick = {
                    detailMail = null
                    scope.launch {
                        val deletedPaths = withContext(Dispatchers.IO) {
                            val paths = attCopy.map { it.path }
                            app.db.deleteMail(mailCopy.id)
                            paths
                        }
                        load()
                        val res = withTimeoutOrNull(5000) {
                            snackbar.showSnackbar("已删除邮件记录", actionLabel = "撤销", duration = SnackbarDuration.Short)
                        }
                        if (res == SnackbarResult.ActionPerformed) {
                            withContext(Dispatchers.IO) { app.db.restoreMail(mailCopy) }
                            load()
                        } else {
                            withContext(Dispatchers.IO) { deletedPaths.forEach { app.fs.delete(it) } }
                        }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("删除这封邮件记录", color = MaterialTheme.colorScheme.error) }
            }
        }
    }

    if (resetConfirm) {
        AlertDialog(
            onDismissRequest = { resetConfirm = false },
            title = { Text("清空收件箱") },
            text = { Text("将删除应用内已收取的全部邮件记录与附件文件，之后重新同步会重新拉取服务器近 7 天内暂存的邮件（已过期清理的不会恢复）。确定清空吗？") },
            confirmButton = {
                TextButton(onClick = {
                    resetConfirm = false
                    scope.launch {
                        val paths = withContext(Dispatchers.IO) {
                            val p = app.db.resetMailbox()
                            p.forEach { app.fs.delete(it) }
                            p
                        }
                        load()
                        snackbar.showSnackbar("已清空 ${paths.size} 个附件")
                    }
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { resetConfirm = false }) { Text("取消") } }
        )
    }
}

private fun withContextlessMarkImported(app: FapiaoApp, mailId: Long, scope: kotlinx.coroutines.CoroutineScope) {
    scope.launch(Dispatchers.IO) { app.db.markMailImported(mailId) }
}

/** 只有 PDF 与常见图片可导入项目；OFD 等格式保留在收件箱附件中，不参与导入。 */
private fun isImportableAttachment(path: String): Boolean {
    val lower = path.lowercase()
    return lower.endsWith(".pdf") || FileStore.isImagePath(path)
}

private fun attachmentLabel(kind: String): String = when (kind) {
    "detail" -> "明细"
    "invoice" -> "发票"
    else -> "附件"
}
package com.tyco.fapiao_box.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.MainActivity
import com.tyco.fapiao_box.data.Db
import com.tyco.fapiao_box.data.FileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data class ProjectDetail(val projectId: Long) : Screen
    data class AddExpense(val projectId: Long, val expenseId: Long? = null, val initialFile: String? = null, val initialDetail: String? = null) : Screen
    data class NewProject(val onCreated: ((Long) -> Unit)? = null) : Screen
    data class AttachmentPreview(val path: String, val title: String? = null, val subtitle: String? = null, val shareText: String? = null) : Screen
    data object Login : Screen
    data object MailInbox : Screen
    data object Account : Screen
    data object Activate : Screen
    data class ChangePassword(val forced: Boolean = false) : Screen
}

class Nav {
    val stack = mutableStateListOf<Screen>(Screen.Home)
    fun push(s: Screen) { stack.add(s) }
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun reset() { stack.clear(); stack.add(Screen.Home) }
}

@Composable
fun AppRoot(activity: MainActivity) {
    val app = FapiaoApp.from(activity)
    val nav = remember { Nav() }
    val imported = remember { mutableStateListOf<String>() }
    var importDialog by remember { mutableStateOf(false) }
    var pickProjectDialog by remember { mutableStateOf(false) }
    var pendingGroups by remember { mutableStateOf<List<List<String>>>(emptyList()) }
    var importProjectId by remember { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current

    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }

    fun clearQueue() { pendingGroups = emptyList() }

    fun startGroups(projectId: Long, files: List<String>) {
        val app = FapiaoApp.from(ctx)
        scope.launch(Dispatchers.IO) {
            val toImport = files.filter { path ->
                if (FileStore.isImagePath(path) || !path.lowercase().endsWith(".pdf")) true
                else try { !com.tyco.fapiao_box.service.InvoiceParser.isNonInvoiceDocument(app.pdf.extractText(path)) } catch (_: Exception) { true }
            }
            if (toImport.isEmpty()) {
                files.forEach { app.fs.delete(it) }
                withContext(Dispatchers.Main) { android.widget.Toast.makeText(ctx, "附件中没有可导入的发票", android.widget.Toast.LENGTH_SHORT).show() }
                return@launch
            }
            val groups = app.pdf.groupInvoiceFiles(toImport)
            withContext(Dispatchers.Main) {
                if (groups.isEmpty()) return@withContext
                val first = groups.first()
                pendingGroups = groups.drop(1)
                importProjectId = projectId
                nav.push(Screen.AddExpense(projectId, initialFile = first.getOrNull(0), initialDetail = first.getOrNull(1)))
            }
        }
    }

    // 接收系统分享文件：复制到应用私有目录 → 询问归属项目
    LaunchedEffect(activity.sharedFiles.size) {
        if (activity.sharedFiles.isEmpty()) return@LaunchedEffect
        val incoming = activity.sharedFiles.toList()
        activity.sharedFiles.clear()
        val copied = withContext(Dispatchers.IO) {
            val list = mutableListOf<String>()
            for (p in incoming) { try { list.add(app.fs.importFile(p)) } catch (_: Exception) {} }
            incoming.forEach { app.fs.delete(it) }
            list
        }
        if (copied.isEmpty()) return@LaunchedEffect
        imported.clear(); imported.addAll(copied)
        importDialog = true
    }

    val current = nav.stack.lastOrNull() ?: Screen.Home
    when (current) {
        is Screen.Home -> HomeScreen(
            activity = activity,
            onOpenProject = { nav.push(Screen.ProjectDetail(it)) },
            onNewProject = { nav.push(Screen.NewProject()) },
            onLogin = { nav.push(Screen.Login) },
            onMail = { nav.push(Screen.MailInbox) },
            onAccount = { nav.push(Screen.Account) }
        )
        is Screen.ProjectDetail -> ProjectDetailScreen(
            activity = activity,
            projectId = current.projectId,
            onBack = { nav.pop() },
            onAddExpense = { pid -> nav.push(Screen.AddExpense(pid)) },
            onEditExpense = { pid, eid -> nav.push(Screen.AddExpense(pid, expenseId = eid)) },
            onPreview = { path, title, subtitle, share -> nav.push(Screen.AttachmentPreview(path, title, subtitle, share)) }
        )
        is Screen.AddExpense -> AddExpenseScreen(
            activity = activity,
            projectId = current.projectId,
            expenseId = current.expenseId,
            initialFile = current.initialFile,
            initialDetail = current.initialDetail,
            onBack = { nav.pop() },
            onDone = {
                nav.pop()
                val next = pendingGroups.firstOrNull()
                if (next != null) {
                    pendingGroups = pendingGroups.drop(1)
                    nav.push(Screen.AddExpense(current.projectId, initialFile = next.getOrNull(0), initialDetail = next.getOrNull(1)))
                }
            }
        )
        is Screen.NewProject -> NewProjectScreen(
            onBack = { nav.pop() },
            onCreated = { id ->
                nav.pop()
                current.onCreated?.invoke(id)
            }
        )
        is Screen.AttachmentPreview -> AttachmentPreviewScreen(
            activity = activity, path = current.path, title = current.title,
            subtitle = current.subtitle, shareText = current.shareText, onBack = { nav.pop() }
        )
        is Screen.Login -> LoginScreen(onBack = { nav.pop() }, onDone = { nav.pop() })
        is Screen.MailInbox -> MailInboxScreen(
            onBack = { nav.pop() },
            onAccount = { nav.push(Screen.Account) },
            onPickProjectForImport = { files -> imported.clear(); imported.addAll(files); pickProjectDialog = true }
        )
        is Screen.Account -> AccountScreen(
            onBack = { nav.pop() }, onLogin = { nav.push(Screen.Login) },
            onActivate = { nav.push(Screen.Activate) },
            onChangePassword = { forced -> nav.push(Screen.ChangePassword(forced)) }
        )
        is Screen.Activate -> ActivateScreen(onBack = { nav.pop() })
        is Screen.ChangePassword -> ChangePasswordScreen(forced = current.forced, onBack = { nav.pop() })
    }

    if (importDialog) {
        AlertDialog(
            onDismissRequest = { importDialog = false; scope.launch(Dispatchers.IO) { imported.forEach { app.fs.delete(it) } }; imported.clear() },
            title = { Text("收到 ${imported.size} 个文件，添加到？") },
            text = { Text("选择这些发票要归属的项目") },
            confirmButton = {
                TextButton(onClick = {
                    importDialog = false
                    val snapshot = imported.toList()
                    nav.push(Screen.NewProject(onCreated = { id -> startGroups(id, snapshot) }))
                }) { Text("新建项目") }
            },
            dismissButton = {
                TextButton(onClick = { importDialog = false; pickProjectDialog = true }) { Text("添加到已有项目") }
            }
        )
    }

    if (pickProjectDialog) {
        var projects by remember { mutableStateOf<List<Db.ProjectSummary>>(emptyList()) }
        LaunchedEffect(pickProjectDialog) {
            if (pickProjectDialog) projects = withContext(Dispatchers.IO) { app.db.listProjects() }
        }
        AlertDialog(
            onDismissRequest = { pickProjectDialog = false; imported.clear() },
            title = { Text("选择项目") },
            text = {
                if (projects.isEmpty()) Text("还没有项目，请先新建项目")
                else LazyColumn { items(projects) { p ->
                    Column(Modifier.fillMaxWidth().clickable {
                        pickProjectDialog = false
                        val snapshot = imported.toList(); imported.clear()
                        startGroups(p.project.id!!, snapshot)
                    }.padding(vertical = 10.dp)) {
                        Text(p.project.title, style = MaterialTheme.typography.bodyLarge)
                        Text("${p.project.type.label} · ${fmtDateRange(p.project.startDate, p.project.endDate)} · ¥${fmtMoney(p.total)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } }
            },
            confirmButton = { TextButton(onClick = {
                pickProjectDialog = false
                val snapshot = imported.toList(); imported.clear()
                nav.push(Screen.NewProject(onCreated = { id -> startGroups(id, snapshot) }))
            }) { Text("新建项目") } },
            dismissButton = { TextButton(onClick = { pickProjectDialog = false; imported.clear() }) { Text("取消") } }
        )
    }
}
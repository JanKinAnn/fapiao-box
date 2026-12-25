package com.tyco.fapiao_box.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.MainActivity
import com.tyco.fapiao_box.data.Db
import com.tyco.fapiao_box.data.FileStore
import com.tyco.fapiao_box.service.InvoiceParser
import com.tyco.fapiao_box.share.ShareBus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data class ProjectDetail(val projectId: Long) : Screen
    data class AddExpense(
        val projectId: Long,
        val expenseId: Long? = null,
        val initialFile: String? = null,
        val initialDetail: String? = null,
        val initialExtras: List<String> = emptyList(),
        val fromImport: Boolean = false
    ) : Screen
    data class Allowance(val projectId: Long, val expenseId: Long? = null) : Screen
    data class NewProject(
        val onCreated: ((Long) -> Unit)? = null,
        val onCanceled: (() -> Unit)? = null
    ) : Screen
    data class AttachmentPreview(
        val path: String,
        val title: String? = null,
        val subtitle: String? = null,
        val shareText: String? = null,
        val exportProjectId: Long? = null
    ) : Screen
    data class Login(val initialTab: Int = 0) : Screen
    data object MailInbox : Screen
    data object Account : Screen
    data object Activate : Screen
    data class ChangePassword(val forced: Boolean = false) : Screen
    data object About : Screen
    data object Onboarding : Screen
}

class Nav {
    val stack = mutableStateListOf<Screen>(Screen.Home)
    var forward by mutableStateOf(true)
    var homeTabIndex by mutableStateOf(0)
    fun push(s: Screen) { forward = true; stack.add(s) }
    fun pop() { if (stack.size > 1) { forward = false; stack.removeAt(stack.lastIndex) } }
    fun reset() { stack.clear(); stack.add(Screen.Home); forward = false }
}

@Composable
fun AppRoot(activity: MainActivity) {
    val app = FapiaoApp.from(activity)
    val nav = remember {
        Nav().apply {
            if (shouldShowOnboarding(activity)) {
                stack.clear()
                stack.add(Screen.Onboarding)
            }
        }
    }
    // 统一承载「系统分享 / 邮箱附件」导入：待处理文件、归属项目选择，以及分批添加费用的队列。
    var importFiles by remember { mutableStateOf<List<String>>(emptyList()) }
    var importChoiceDialog by remember { mutableStateOf(false) }
    var importProjectDialog by remember { mutableStateOf(false) }
    var importProjects by remember { mutableStateOf<List<Db.ProjectSummary>>(emptyList()) }
    var importDone by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    var pendingImportGroups by remember { mutableStateOf<List<List<String>>>(emptyList()) }
    var importCreatedProjectId by remember { mutableStateOf<Long?>(null) }
    var importSavedAny by remember { mutableStateOf(false) }
    var importMailId by remember { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current

    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }

    fun deleteImportFiles(paths: List<String>) {
        val targets = paths.distinct()
        if (targets.isEmpty()) return
        app.scope.launch {
            // 仅清理尚未落库的导入临时文件；已保存费用仍在引用的附件绝不删除。查询异常时保守不删。
            val referenced = try {
                withContext(Dispatchers.IO) {
                    val set = mutableSetOf<String>()
                    for (p in app.db.listProjects()) {
                        val pid = p.project.id ?: continue
                        for (e in app.db.listExpenses(pid)) {
                            set.addAll(e.filePaths)
                            set.addAll(e.sourceFilePaths)
                        }
                    }
                    set
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) {
                return@launch
            }
            targets.forEach { if (it !in referenced) app.fs.delete(it) }
        }
    }

    fun completeImportFlow() {
        val mailToMark = importMailId
        val savedAny = importSavedAny
        importChoiceDialog = false
        importProjectDialog = false
        importFiles = emptyList()
        pendingImportGroups = emptyList()
        importCreatedProjectId = null
        importSavedAny = false
        importMailId = null
        val done = importDone
        importDone = null
        done?.complete(Unit)
        if (mailToMark != null && savedAny) {
            app.scope.launch { try { app.db.markMailImported(mailToMark) } catch (_: Exception) {} }
        }
    }

    fun abortImportFlow(extraFiles: List<String> = emptyList()) {
        val files = (importFiles + pendingImportGroups.flatten() + extraFiles).distinct()
        val created = importCreatedProjectId
        val saved = importSavedAny
        deleteImportFiles(files)
        if (created != null && !saved) {
            app.scope.launch { try { app.db.deleteProject(created) } catch (_: Exception) {} }
        }
        completeImportFlow()
    }

    fun startImportGroups(projectId: Long, files: List<String>, createdProjectId: Long?) {
        importCreatedProjectId = createdProjectId
        importSavedAny = false
        pendingImportGroups = emptyList()
        scope.launch {
            val groups: List<List<String>>? = withContext(Dispatchers.IO) {
                val toImport = files.filter { path ->
                    if (FileStore.isImagePath(path) || !path.lowercase().endsWith(".pdf")) true
                    else try { !InvoiceParser.isNonInvoiceDocument(app.pdf.extractText(path)) } catch (_: Exception) { true }
                }
                files.filter { it !in toImport }.forEach { app.fs.delete(it) }
                if (toImport.isEmpty()) null
                else app.pdf.groupInvoiceFiles(toImport).also { g ->
                    if (g.isEmpty()) toImport.forEach { app.fs.delete(it) }
                }
            }
            if (groups.isNullOrEmpty()) {
                if (createdProjectId != null) {
                    withContext(Dispatchers.IO) { try { app.db.deleteProject(createdProjectId) } catch (_: Exception) {} }
                }
                Toast.makeText(ctx, "附件中没有可导入的发票", Toast.LENGTH_SHORT).show()
                completeImportFlow()
                return@launch
            }
            val first = groups.first()
            pendingImportGroups = groups.drop(1)
            nav.push(
                Screen.AddExpense(
                    projectId,
                    initialFile = first.getOrNull(0),
                    initialDetail = first.getOrNull(1),
                    initialExtras = first.drop(2),
                    fromImport = true
                )
            )
        }
    }

    // 接收系统分享文件：ShareBus 缓存批次 → 复制到应用私有目录 → 询问归属项目。
    // 使用固定 key 的协程按批顺序消费，并在本批流程结束后才接收下一批；
    // 不能把状态列表的 size 作为 LaunchedEffect key（清空列表会取消正在执行的导入）。
    LaunchedEffect(Unit) {
        while (true) {
            val incoming = ShareBus.receive()
            val copied = withContext(Dispatchers.IO) {
                val list = mutableListOf<String>()
                for (p in incoming) { try { list.add(app.fs.importFile(p)) } catch (_: Exception) {} }
                incoming.forEach { app.fs.delete(it) }
                list
            }
            if (copied.isEmpty()) continue
            val done = CompletableDeferred<Unit>()
            importDone = done
            importMailId = null
            importFiles = copied
            importChoiceDialog = true
            done.await()
        }
    }

    val current = nav.stack.lastOrNull() ?: Screen.Home
    AnimatedContent(
        targetState = current,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            val transform = if (nav.forward) {
                (slideInHorizontally(tween(240)) { it / 4 } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(200)) { -it / 5 } + fadeOut(tween(160)))
            } else {
                (slideInHorizontally(tween(240)) { -it / 5 } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(200)) { it / 4 } + fadeOut(tween(160)))
            }
            transform.using(SizeTransform(clip = false))
        },
        label = "screen"
    ) { screen ->
        when (screen) {
            is Screen.Home -> HomeScreen(
                activity = activity,
                selectedTab = nav.homeTabIndex,
                onTabChange = { nav.homeTabIndex = it },
                onOpenProject = { nav.push(Screen.ProjectDetail(it)) },
                onNewProject = { nav.push(Screen.NewProject()) },
                onLogin = { tab -> nav.push(Screen.Login(tab)) },
                onMail = { nav.push(Screen.MailInbox) },
                onAccount = { nav.push(Screen.Account) },
                onAbout = { nav.push(Screen.About) }
            )
            is Screen.ProjectDetail -> ProjectDetailScreen(
                activity = activity,
                projectId = screen.projectId,
                onBack = { nav.pop() },
                onAddExpense = { pid -> nav.push(Screen.AddExpense(pid)) },
                onEditExpense = { pid, eid -> nav.push(Screen.AddExpense(pid, expenseId = eid)) },
                onEditAllowance = { pid, eid -> nav.push(Screen.Allowance(pid, eid)) },
                onPreview = { path, title, subtitle, share, exportId ->
                    nav.push(Screen.AttachmentPreview(path, title, subtitle, share, exportId))
                }
            )
            is Screen.AddExpense -> AddExpenseScreen(
                activity = activity,
                projectId = screen.projectId,
                expenseId = screen.expenseId,
                initialFile = screen.initialFile,
                initialDetail = screen.initialDetail,
                initialExtras = screen.initialExtras,
                onBack = {
                    nav.pop()
                    if (screen.fromImport) abortImportFlow()
                },
                onDone = {
                    nav.pop()
                    if (screen.fromImport) {
                        importSavedAny = true
                        val next = pendingImportGroups.firstOrNull()
                        if (next != null) {
                            pendingImportGroups = pendingImportGroups.drop(1)
                            nav.push(
                                Screen.AddExpense(
                                    screen.projectId,
                                    initialFile = next.getOrNull(0),
                                    initialDetail = next.getOrNull(1),
                                    initialExtras = next.drop(2),
                                    fromImport = true
                                )
                            )
                        } else {
                            completeImportFlow()
                        }
                    }
                }
            )
            is Screen.Allowance -> AllowanceScreen(
                activity = activity,
                projectId = screen.projectId,
                expenseId = screen.expenseId,
                onBack = { nav.pop() },
                onDone = { nav.pop() }
            )
            is Screen.NewProject -> NewProjectScreen(
                onBack = {
                    nav.pop()
                    screen.onCanceled?.invoke()
                },
                onCreated = { id ->
                    nav.pop()
                    screen.onCreated?.invoke(id)
                }
            )
            is Screen.AttachmentPreview -> AttachmentPreviewScreen(
                activity = activity, path = screen.path, title = screen.title,
                subtitle = screen.subtitle, shareText = screen.shareText,
                exportProjectId = screen.exportProjectId, onBack = { nav.pop() }
            )
            is Screen.Login -> LoginScreen(
                initialTab = screen.initialTab,
                onBack = { nav.pop() },
                onDone = { mustChange ->
                    nav.pop()
                    if (mustChange) nav.push(Screen.ChangePassword(true))
                }
            )
            is Screen.MailInbox -> MailInboxScreen(
                onBack = { nav.pop() },
                onAccount = { nav.push(Screen.Account) },
                onPickProjectForImport = { files, mailId ->
                    importFiles = files
                    importMailId = mailId
                    importChoiceDialog = false
                    importProjectDialog = true
                }
            )
            is Screen.Account -> AccountScreen(
                onBack = { nav.pop() }, onLogin = { nav.push(Screen.Login(0)) },
                onActivate = { nav.push(Screen.Activate) },
                onChangePassword = { forced -> nav.push(Screen.ChangePassword(forced)) }
            )
            is Screen.Activate -> ActivateScreen(onBack = { nav.pop() })
            is Screen.ChangePassword -> ChangePasswordScreen(forced = screen.forced, onBack = { nav.pop() })
            is Screen.About -> AboutScreen(onBack = { nav.pop() }, onOnboarding = { nav.push(Screen.Onboarding) })
            is Screen.Onboarding -> OnboardingScreen(
                onSkip = {
                    markOnboardingSeen(activity)
                    if (nav.stack.size > 1) nav.pop() else nav.reset()
                },
                onFinish = {
                    markOnboardingSeen(activity)
                    if (nav.stack.size > 1) nav.pop() else nav.reset()
                }
            )
        }
    }

    if (importChoiceDialog) {
        AlertDialog(
            onDismissRequest = { abortImportFlow() },
            title = { Text("收到 ${importFiles.size} 个文件，添加到？") },
            text = { Text("选择这些发票或截图要归属的项目") },
            confirmButton = {
                TextButton(onClick = {
                    val snapshot = importFiles
                    importChoiceDialog = false
                    importFiles = emptyList()
                    nav.push(Screen.NewProject(
                        onCreated = { id -> startImportGroups(id, snapshot, id) },
                        onCanceled = {
                            deleteImportFiles(snapshot)
                            completeImportFlow()
                        }
                    ))
                }) { Text("新建项目") }
            },
            dismissButton = {
                TextButton(onClick = { importChoiceDialog = false; importProjectDialog = true }) { Text("添加到已有项目") }
            }
        )
    }

    if (importProjectDialog) {
        LaunchedEffect(importProjectDialog) {
            if (importProjectDialog) importProjects = withContext(Dispatchers.IO) { app.db.listProjects() }
        }
        AlertDialog(
            onDismissRequest = { abortImportFlow() },
            title = { Text("选择项目") },
            text = {
                if (importProjects.isEmpty()) Text("还没有项目，请先新建项目")
                else LazyColumn { items(importProjects) { p ->
                    Column(Modifier.fillMaxWidth().clickable {
                        importProjectDialog = false
                        val snapshot = importFiles
                        importFiles = emptyList()
                        startImportGroups(p.project.id!!, snapshot, null)
                    }.padding(vertical = 10.dp)) {
                        Text(p.project.title, style = MaterialTheme.typography.bodyLarge)
                        Text("${p.project.type.label} · ${fmtDateRange(p.project.startDate, p.project.endDate)} · ¥${fmtMoney(p.total)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } }
            },
            confirmButton = { TextButton(onClick = {
                importProjectDialog = false
                val snapshot = importFiles
                importFiles = emptyList()
                nav.push(Screen.NewProject(
                    onCreated = { id -> startImportGroups(id, snapshot, id) },
                    onCanceled = {
                        deleteImportFiles(snapshot)
                        completeImportFlow()
                    }
                ))
            }) { Text("新建项目") } },
            dismissButton = { TextButton(onClick = { abortImportFlow() }) { Text("取消") } }
        )
    }
}
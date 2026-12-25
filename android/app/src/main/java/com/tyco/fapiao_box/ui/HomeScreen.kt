package com.tyco.fapiao_box.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.MainActivity
import com.tyco.fapiao_box.data.Db
import com.tyco.fapiao_box.model.ProjectType
import com.tyco.fapiao_box.model.UnreimbursedOverview
import com.tyco.fapiao_box.model.computeUnreimbursedOverview
import com.tyco.fapiao_box.model.UserState
import com.tyco.fapiao_box.service.UpdateCheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    activity: MainActivity,
    selectedTab: Int = 0,
    onTabChange: (Int) -> Unit = {},
    onOpenProject: (Long) -> Unit,
    onNewProject: () -> Unit,
    onLogin: (Int) -> Unit,
    onMail: () -> Unit,
    onAccount: () -> Unit,
    onAbout: () -> Unit
) {
    val app = FapiaoApp.from(activity)
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var projects by remember { mutableStateOf<List<Db.ProjectSummary>>(emptyList()) }
    var overview by remember { mutableStateOf(UnreimbursedOverview(0.0, 0.0, 0.0, 0.0)) }
    var loading by remember { mutableStateOf(true) }
    val pagerState = rememberPagerState(initialPage = selectedTab.coerceIn(0, 1), pageCount = { 2 })
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Db.ProjectSummary?>(null) }
    var updateInfo by remember { mutableStateOf<com.tyco.fapiao_box.service.UpdateInfo?>(null) }
    val user by app.auth.user.collectAsState()

    val currentYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)

    suspend fun load() {
        val (p, ov) = withContext(Dispatchers.IO) {
            app.db.listProjects() to computeUnreimbursedOverview(app.db.unreimbursedByYearAndType(), currentYear)
        }
        projects = p; overview = ov; loading = false
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.distinctUntilChanged().collect { onTabChange(it) }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { app.auth.restoreLocal() }
        load()
    }

    // 自动检查更新（启动 2 秒后，24 小时节流）
    LaunchedEffect(Unit) {
        delay(2000)
        val svc = app.updateService
        if (!svc.shouldAutoCheck()) return@LaunchedEffect
        val res = withContext(Dispatchers.IO) {
            svc.recordCheckAttempt()
            try { svc.checkForUpdate() } catch (_: Exception) { null }
        }
        if (res is UpdateCheckResult.Available && res.info.assetAvailable && svc.shouldAutoPrompt(res.info.version)) {
            updateInfo = res.info
        }
    }

    // 搜索界面按系统返回只关闭搜索，不直接退出到桌面
    BackHandler(enabled = searchOpen) {
        searchOpen = false
        query = ""
    }

    fun openUrl(url: String) {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    fun manualUpdate() {
        scope.launch {
            val progress = launch { snackbar.showSnackbar("正在检查更新…") }
            val res = withContext(Dispatchers.IO) { try { app.updateService.checkForUpdate() } catch (e: Exception) { UpdateCheckResult.Failure(app.updateService.currentVersion(), e.message ?: "检查失败") } }
            progress.cancel()
            snackbar.currentSnackbarData?.dismiss()
            when (res) {
                is UpdateCheckResult.Available -> {
                    if (res.info.assetAvailable) updateInfo = res.info
                    else snackbar.showSnackbar("发现新版本 ${res.info.display}，但暂无可用安装包")
                }
                is UpdateCheckResult.UpToDate -> snackbar.showSnackbar("当前已是最新版本 ${res.current.display}")
                is UpdateCheckResult.Failure -> snackbar.showSnackbar("检查更新失败：${res.message}")
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            val fabPage = pagerState.currentPage
            val list = projects.filter { it.project.type == if (fabPage == 0) ProjectType.business else ProjectType.daily }
            if (!loading && list.isNotEmpty() && !searchOpen) {
                ExtendedFloatingActionButton(
                    onClick = onNewProject,
                    icon = { Icon(Icons.Default.Add, null) },
                    text = { Text("新建项目") },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = Color.White
                )
            }
        }
    ) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).fillMaxSize()) {
            TopAppBar(
                title = { Text("发票盒子", fontWeight = FontWeight.W700, fontSize = 19.sp) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                actions = {
                    IconButton(onClick = { searchOpen = !searchOpen; query = "" }) { Icon(Icons.Default.Search, "搜索项目") }
                    IconButton(onClick = {
                        if (app.auth.currentUser() != null) onMail()
                        else onLogin(0)
                    }) { Icon(Icons.Default.Email, "邮箱收件") }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(if (user != null) Icons.Default.Person else Icons.Default.MoreVert,
                                if (user != null) "账号与权益" else "更多")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            val u: UserState? = user
                            if (u != null) {
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(u.email, fontWeight = FontWeight.W600, fontSize = 13.sp)
                                            Text(if (u.isPaid) "已购权益" else if (u.planExpired) "会员已过期" else "免费版",
                                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Default.Person, null) },
                                    onClick = { menuOpen = false; onAccount() }
                                )
                                DropdownMenuItem(text = { Text("账号与权益") }, onClick = { menuOpen = false; onAccount() })
                                DropdownMenuItem(text = { Text("退出登录") }, onClick = {
                                    menuOpen = false
                                    scope.launch {
                                        withContext(Dispatchers.IO) { app.auth.logout() }
                                        snackbar.showSnackbar("已退出登录")
                                    }
                                })
                            } else {
                                DropdownMenuItem(text = { Text("登录") }, onClick = { menuOpen = false; onLogin(0) })
                                DropdownMenuItem(text = { Text("注册账号") }, onClick = { menuOpen = false; onLogin(1) })
                            }
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("检查更新") }, onClick = { menuOpen = false; manualUpdate() })
                            DropdownMenuItem(text = { Text("关于") }, onClick = {
                                menuOpen = false
                                onAbout()
                            })
                        }
                    }
                }
            )
            if (searchOpen) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("搜索项目名称或用途") }, singleLine = true,
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清除") }
                            }
                        }
                    )
                    Spacer(Modifier.width(4.dp))
                    TextButton(onClick = { searchOpen = false; query = "" }) { Text("取消") }
                }
                val q = query.trim()
                val results = projects.filter {
                    q.isEmpty() || it.project.title.contains(q, true) || (it.project.purpose ?: "").contains(q, true)
                }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                    items(results, key = { it.project.id ?: 0L }) { item ->
                        Surface(
                            shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)
                                .combinedClickable(onClick = { onOpenProject(item.project.id!!) })
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(item.project.title, fontWeight = FontWeight.W600)
                                Text("${item.project.type.label} · ${fmtDateRange(item.project.startDate, item.project.endDate)} · ¥${fmtMoney(item.total)}",
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (results.isEmpty()) item { EmptyState("🔍", "没有匹配的项目", null) }
                }
            } else {
                SummaryHeaderCard(
                    header = "${currentYear}年未报销总额",
                    amount = overview.yearTotal,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 8.dp),
                    extraContent = {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.25f))
                        Spacer(Modifier.height(10.dp))
                        Row(Modifier.fillMaxWidth()) {
                            Column(Modifier.weight(1f)) {
                                Text("出差总额（未报销）", color = Color.White.copy(alpha = 0.86f), fontSize = 11.sp)
                                Spacer(Modifier.height(3.dp))
                                Text("¥${fmtMoney(overview.yearBusiness)}", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.W700)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("日常总额（未报销）", color = Color.White.copy(alpha = 0.86f), fontSize = 11.sp)
                                Spacer(Modifier.height(3.dp))
                                Text("¥${fmtMoney(overview.yearDaily)}", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.W700)
                            }
                        }
                        if (overview.prevYearTotal > 0.004) {
                            Spacer(Modifier.height(10.dp))
                            Surface(shape = RoundedCornerShape(12.dp), color = Color.White.copy(alpha = 0.18f), modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${currentYear - 1}年未报销总额", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.W600, modifier = Modifier.weight(1f))
                                    Text("¥${fmtMoney(overview.prevYearTotal)}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.W800)
                                }
                            }
                        }
                        if (overview.earlierYearsTotal > 0.004) {
                            Spacer(Modifier.height(6.dp))
                            Surface(shape = RoundedCornerShape(12.dp), color = Color.White.copy(alpha = 0.14f), modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("更早年份未报销合计", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.W600, modifier = Modifier.weight(1f))
                                    Text("¥${fmtMoney(overview.earlierYearsTotal)}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.W700)
                                }
                            }
                        }
                    }
                )
                TabRow(
                    selectedTabIndex = pagerState.currentPage,
                    containerColor = MaterialTheme.colorScheme.background
                ) {
                    val page = pagerState.currentPage
                    Tab(selected = page == 0, onClick = { scope.launch { pagerState.animateScrollToPage(0) } },
                        text = { Text("出差", fontWeight = if (page == 0) FontWeight.W700 else FontWeight.W400) })
                    Tab(selected = page == 1, onClick = { scope.launch { pagerState.animateScrollToPage(1) } },
                        text = { Text("日常", fontWeight = if (page == 1) FontWeight.W700 else FontWeight.W400) })
                }
                HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth().weight(1f)) { tabPage ->
                    val type = if (tabPage == 0) ProjectType.business else ProjectType.daily
                    val list = projects.filter { it.project.type == type }
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 110.dp)) {
                        if (loading) {
                            item { Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                        } else if (list.isEmpty()) {
                            item {
                                EmptyState(
                                    icon = if (tabPage == 0) "✈️" else "🧾",
                                    title = "还没有项目记录",
                                    subtitle = "点击下方按钮，开始记录你的第一个项目",
                                    action = {
                                        FilledTonalButton(onClick = onNewProject) {
                                            Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("新建项目")
                                        }
                                    }
                                )
                            }
                        } else {
                            item {
                                Text("项目记录", fontWeight = FontWeight.W700, fontSize = 15.sp,
                                    modifier = Modifier.padding(start = 18.dp, top = 16.dp, bottom = 6.dp))
                            }
                            items(list, key = { it.project.id ?: 0L }) { item ->
                                val p = item.project
                                Surface(
                                    shape = MaterialTheme.shapes.large,
                                    color = if (p.reimbursed) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surface,
                                    tonalElevation = if (p.reimbursed) 0.dp else 1.dp,
                                    shadowElevation = if (p.reimbursed) 0.dp else 1.dp,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                                        .combinedClickable(
                                            onClick = { onOpenProject(p.id!!) },
                                            onLongClick = { deleteTarget = item }
                                        )
                                ) {
                                    Column(Modifier.padding(16.dp).alpha(if (p.reimbursed) 0.45f else 1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(p.title, fontWeight = FontWeight.W700, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Spacer(Modifier.height(3.dp))
                                                Text(buildString {
                                                    append(fmtDateRange(p.startDate, p.endDate))
                                                    if (!p.purpose.isNullOrBlank()) append(" · ${p.purpose}")
                                                }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                Text("¥${fmtMoney(item.total)}", fontWeight = FontWeight.W700, fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
                                                Text("${item.count} 笔费用", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                        Spacer(Modifier.height(10.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            PillTag(if (p.reimbursed) "已报销" else "未报销",
                                                if (p.reimbursed) Color(0xFF2B8A3E) else Color(0xFFE67700))
                                            Spacer(Modifier.weight(1f))
                                            Text(if (p.reimbursed) "已报销" else "标记为已报销", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Spacer(Modifier.width(6.dp))
                                            Switch(checked = p.reimbursed, onCheckedChange = { v ->
                                                scope.launch {
                                                    withContext(Dispatchers.IO) { app.db.setProjectReimbursed(p.id!!, v) }
                                                    load()
                                                }
                                            }, modifier = Modifier.height(26.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    updateInfo?.let { info ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("发现新版本 ${info.display}") },
            text = { Text(if (info.releaseNotes.isEmpty()) "新版本已发布，建议前往更新。" else info.releaseNotes.take(800)) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) { app.updateService.markPrompted(info.version) }
                    updateInfo = null
                    openUrl(info.releaseUrl)
                }) { Text("前往更新") }
            },
            dismissButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) { app.updateService.markPrompted(info.version) }
                    updateInfo = null
                }) { Text("稍后") }
            }
        )
    }

    deleteTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除项目") },
            text = { Text("确定删除「${item.project.title}」及其全部费用记录吗？") },
            confirmButton = {
                TextButton(onClick = {
                    val pid = item.project.id!!
                    deleteTarget = null
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            val exps = app.db.listExpenses(pid)
                            app.db.deleteProject(pid)
                            for (e in exps) for (f in (e.filePaths + e.sourceFilePaths).distinct()) app.fs.delete(f)
                            app.fs.deleteProjectExports(pid)
                        }
                        load()
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } }
        )
    }
}
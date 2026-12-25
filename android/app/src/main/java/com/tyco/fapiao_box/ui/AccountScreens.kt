package com.tyco.fapiao_box.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.model.durationLabel
import com.tyco.fapiao_box.model.formatExpiryDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 轻量复制图标（material-icons-core 不含 ContentCopy）。 */
private val CopyIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Copy", defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f
    ).apply {
        path(
            fill = SolidColor(Color.Black),
            pathFillType = PathFillType.NonZero
        ) {
            moveTo(16f, 1f); lineTo(4f, 1f); lineTo(4f, 15f); lineTo(6f, 15f); lineTo(6f, 3f); lineTo(16f, 3f); close()
        }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f
        ) {
            moveTo(8f, 5f); lineTo(20f, 5f); lineTo(20f, 21f); lineTo(8f, 21f); close()
        }
    }.build()
}

private var lastAccountRefreshAt = 0L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(initialTab: Int = 0, onBack: () -> Unit, onDone: (Boolean) -> Unit) {
    val app = FapiaoApp.from(LocalContext.current)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var tab by remember { mutableStateOf(initialTab.coerceIn(0, 1)) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var nickname by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = { Text(if (tab == 0) "登录" else "注册账号", fontWeight = FontWeight.W700) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } })
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0; status = "" }, text = { Text("登录") })
                Tab(selected = tab == 1, onClick = { tab = 1; status = "" }, text = { Text("注册") })
            }
            Spacer(Modifier.height(20.dp))
            OutlinedTextField(
                value = email, onValueChange = { email = it }, label = { Text("邮箱") }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = password, onValueChange = { password = it }, label = { Text("密码") }, singleLine = true,
                supportingText = { Text("至少 8 位") },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()
            )
            if (tab == 1) {
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(value = nickname, onValueChange = { nickname = it }, label = { Text("昵称（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    if (loading) return@Button
                    val e = email.trim()
                    val emailOk = Regex("""^[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}${'$'}""").matches(e)
                    if (!emailOk) {
                        scope.launch { snackbar.showSnackbar("请输入有效邮箱地址") }
                        return@Button
                    }
                    if (password.length < 8) {
                        scope.launch { snackbar.showSnackbar("密码至少需要 8 位") }
                        return@Button
                    }
                    loading = true
                    scope.launch {
                        try {
                            if (tab == 0) {
                                status = "正在登录…"
                                app.auth.login(e, password) { msg -> status = msg }
                            } else {
                                status = "正在获取验证码…"
                                val cap = app.auth.fetchCaptcha() ?: throw Exception("无法获取验证码，请检查网络后重试")
                                status = "正在完成安全验证…"
                                val nonce = app.auth.solveCaptcha(cap.challenge, cap.difficulty) ?: throw Exception("安全验证超时，请重试")
                                status = "正在注册…"
                                app.auth.register(e, password, nickname.trim().ifEmpty { null }, cap.challenge, nonce)
                            }
                            val mustChange = app.auth.currentUser()?.mustChangePassword == true
                            status = ""
                            onDone(mustChange)
                        } catch (ex: Exception) {
                            status = ""
                            snackbar.showSnackbar(ex.message ?: "操作失败，请稍后重试")
                        } finally { loading = false }
                    }
                },
                enabled = !loading, modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                if (loading) { CircularProgressIndicator(Modifier.size(20.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)) }
                Text(if (tab == 0) "登录" else "注册", fontWeight = FontWeight.W700)
            }
            if (status.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Text(status, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(16.dp))
            Text("登录后可同步账号权益、使用专属收票邮箱并自动导入发票附件。默认收件邮箱与自定义前缀需在账号与权益中查看。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountScreen(onBack: () -> Unit, onLogin: () -> Unit, onActivate: () -> Unit, onChangePassword: (Boolean) -> Unit) {
    val app = FapiaoApp.from(LocalContext.current)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val user by app.auth.user.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var prefixDialog by remember { mutableStateOf(false) }
    var deleteDialog by remember { mutableStateOf(false) }

    suspend fun silentRefresh() {
        val now = System.currentTimeMillis()
        if (now - lastAccountRefreshAt < 60_000L) return
        lastAccountRefreshAt = now
        withContext(Dispatchers.IO) { try { app.auth.refreshUser() } catch (_: Exception) {} }
    }

    LaunchedEffect(Unit) {
        if (app.auth.currentUser() == null) withContext(Dispatchers.IO) { app.auth.restoreLocal() }
        silentRefresh()
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) scope.launch { silentRefresh() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = { Text("账号与权益", fontWeight = FontWeight.W700) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } })
        }
    ) { pad ->
        val u = user
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            if (u == null) {
                EmptyState("👤", "尚未登录", "登录后可查看账号权益与收票邮箱")
                Button(onClick = onLogin, modifier = Modifier.fillMaxWidth()) { Text("去登录 / 注册") }
                return@Column
            }
            AccountHeaderCard(
                email = u.email,
                footer = when {
                    u.isPaid -> "已购权益 · ${durationLabel(u.purchase.duration).ifEmpty { "会员" }} · 到期 ${formatExpiryDate(u.purchase.expiresAt) ?: "长期"}"
                    u.planExpired -> "会员已过期"
                    else -> "免费版"
                },
                badge = when {
                    u.isPaid -> "已开通会员"
                    u.planExpired -> "会员已过期"
                    else -> "免费版"
                }
            )
            Spacer(Modifier.height(14.dp))
            if (u.mustChangePassword) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.1f))) {
                    Column(Modifier.padding(14.dp)) {
                        Text("为保障账号安全，请先修改初始密码", fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(6.dp))
                        Button(onClick = { onChangePassword(true) }) { Text("修改密码") }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            Text("收票邮箱", fontWeight = FontWeight.W700, fontSize = 15.sp, modifier = Modifier.padding(start = 4.dp))
            Spacer(Modifier.height(8.dp))
            val ma = u.mailAccount
            val addr = ma.assignedAddress ?: ma.originalAddress
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("专属收票地址", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    SelectionContainer {
                        Text(addr ?: "尚未分配，正在自动同步…", fontWeight = FontWeight.W700, fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                    if (ma.hasDifferentOriginal) {
                        Spacer(Modifier.height(4.dp))
                        Text("默认地址：${ma.originalAddress}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            val a = addr ?: return@Button
                            clipboard.setText(AnnotatedString(a))
                            scope.launch { snackbar.showSnackbar("已复制收票地址：$a") }
                        },
                        enabled = !addr.isNullOrEmpty(),
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth().height(46.dp)
                    ) {
                        Icon(CopyIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("复制收票地址", fontWeight = FontWeight.W600)
                    }
                    if (addr.isNullOrEmpty()) {
                        Text("收票地址尚未同步，请稍候，页面会自动刷新", fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                if (u?.isPaid != true) {
                                    scope.launch { snackbar.showSnackbar("自定义邮箱前缀为付费专属权益，开通会员后可使用") }
                                } else {
                                    prefixDialog = true
                                }
                            }, enabled = !busy,
                            shape = RoundedCornerShape(22.dp), modifier = Modifier.weight(1f)
                        ) { Text("自定义前缀") }
                        if (u?.isPaid == true && ma.canResetPrefix) {
                            OutlinedButton(
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        try {
                                            val nu = withContext(Dispatchers.IO) { app.auth.api.resetCustomMailPrefix() }
                                            app.auth.updateUser(nu)
                                            snackbar.showSnackbar("已恢复默认前缀")
                                        } catch (e: Exception) { snackbar.showSnackbar(e.message ?: "操作失败") }
                                        finally { busy = false }
                                    }
                                },
                                enabled = !busy,
                                shape = RoundedCornerShape(22.dp), modifier = Modifier.weight(1f)
                            ) { Text("恢复默认") }
                        }
                    }
                    Text("本月还剩 ${ma.changeQuota.remaining}/${ma.changeQuota.limit} 次修改机会" +
                        (ma.changeQuota.resetDate?.let { "（$it 重置）" } ?: ""),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("权益与操作", fontWeight = FontWeight.W700, fontSize = 15.sp, modifier = Modifier.padding(start = 4.dp))
            Spacer(Modifier.height(8.dp))
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest)
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    ListTile(
                        leading = { AccountActionIcon(Icons.Default.Star) },
                        title = { Text("激活码兑换", fontWeight = FontWeight.W500) },
                        subtitle = { Text("输入激活码开通或续期会员权益", fontSize = 12.sp) },
                        trailing = { Icon(Icons.Default.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                        onClick = onActivate, leadingWidth = 42.dp,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                    )
                    HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    ListTile(
                        leading = { AccountActionIcon(Icons.Default.Lock) },
                        title = { Text("修改密码", fontWeight = FontWeight.W500) },
                        trailing = { Icon(Icons.Default.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                        onClick = { onChangePassword(false) }, leadingWidth = 42.dp,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                    )
                    HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    ListTile(
                        leading = { AccountActionIcon(Icons.Default.ExitToApp) },
                        title = { Text("退出登录", fontWeight = FontWeight.W500) },
                        trailing = { Icon(Icons.Default.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                        leadingWidth = 42.dp,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { app.auth.logout() }
                                onBack()
                            }
                        }
                    )
                    HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    ListTile(
                        leading = { AccountActionIcon(Icons.Default.Warning, MaterialTheme.colorScheme.error) },
                        title = { Text("注销账号", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.W500) },
                        subtitle = { Text("注销后账号与云端数据将无法恢复", fontSize = 12.sp) },
                        onClick = { deleteDialog = true },
                        leadingWidth = 42.dp,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "购买说明：当前版本不提供应用内支付。如需开通或续期，请在官网或联系作者获取激活码，再到「激活码兑换」中兑换。",
                    fontSize = 12.sp, lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp)
                )
            }
        }
    }

    if (prefixDialog && user?.isPaid == true) {
        var prefix by remember { mutableStateOf("") }
        val u = user
        AlertDialog(
            onDismissRequest = { prefixDialog = false },
            title = { Text("自定义邮箱前缀") },
            text = {
                Column {
                    val curDomain = u?.mailAccount?.effectiveMailDomain.orEmpty()
                    Text("当前自定义地址：${u?.mailAccount?.assignedAddress ?: u?.mailAccount?.originalAddress ?: "—"}", fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = prefix, onValueChange = { prefix = it },
                        label = { Text("新前缀（小写字母/数字）") },
                        suffix = if (curDomain.isNotEmpty()) ({ Text("@$curDomain") }) else null,
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    if (u?.mailAccount?.prefixLocked == true) {
                        Spacer(Modifier.height(6.dp))
                        Text("当前前缀已锁定，不可修改", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val p = prefix.trim().lowercase()
                    if (p.isEmpty()) return@TextButton
                    busy = true
                    scope.launch {
                        try {
                            val nu = withContext(Dispatchers.IO) { app.auth.api.setCustomMailPrefix(p) }
                            app.auth.updateUser(nu)
                            prefixDialog = false
                            snackbar.showSnackbar("前缀已更新")
                        } catch (e: Exception) { snackbar.showSnackbar(e.message ?: "修改失败") }
                        finally { busy = false }
                    }
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { prefixDialog = false }) { Text("取消") } }
        )
    }

    if (deleteDialog) {
        var deletePwd by remember { mutableStateOf("") }
        var deleteBusy by remember { mutableStateOf(false) }
        var deleteError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { if (!deleteBusy) deleteDialog = false },
            title = { Text("注销账号") },
            text = {
                Column {
                    Text(
                        "注销后账号数据、收票邮箱与云端权益将无法恢复，本地费用记录不会被删除。请输入当前登录密码确认注销：",
                        fontSize = 14.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = deletePwd,
                        onValueChange = { deletePwd = it; if (deleteError != null) deleteError = null },
                        label = { Text("当前登录密码") },
                        singleLine = true,
                        enabled = !deleteBusy,
                        isError = deleteError != null,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (deleteError != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(deleteError ?: "", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = deletePwd.isNotEmpty() && !deleteBusy && !busy,
                    onClick = {
                        if (deleteBusy || deletePwd.isEmpty()) return@TextButton
                        deleteBusy = true
                        deleteError = null
                        scope.launch {
                            try {
                                app.auth.deleteAccount(deletePwd)
                                deleteDialog = false
                                snackbar.showSnackbar("账号已注销")
                                onBack()
                            } catch (e: Exception) {
                                val ae = e as? com.tyco.fapiao_box.service.AuthException
                                if (ae != null && ae.sessionExpired) {
                                    app.auth.clearLocal()
                                    deleteDialog = false
                                    snackbar.showSnackbar("登录状态已失效，请重新登录后再操作")
                                } else {
                                    deleteError = e.message ?: "注销失败，请稍后重试"
                                }
                            } finally {
                                deleteBusy = false
                            }
                        }
                    }
                ) {
                    Text(if (deleteBusy) "正在注销…" else "确认注销", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(enabled = !deleteBusy, onClick = { deleteDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun AccountHeaderCard(email: String, footer: String, badge: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = Color.Transparent,
        shadowElevation = 2.dp
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(Brush.linearGradient(listOf(Color(0xFF0B7285), Color(0xFF0C8599), Color(0xFF1098AD))))
                .padding(20.dp)
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(48.dp).background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Person, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("账号与权益", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.W700)
                        Spacer(Modifier.height(3.dp))
                        Text(email, color = Color.White.copy(alpha = 0.92f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.height(14.dp))
                Surface(color = Color.White.copy(alpha = 0.2f), shape = RoundedCornerShape(50)) {
                    Text(badge, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.W600,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                }
                Spacer(Modifier.height(8.dp))
                Text(footer, color = Color.White.copy(alpha = 0.92f), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun AccountActionIcon(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.primary) {
    Box(
        Modifier.size(34.dp).background(tint.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivateScreen(onBack: () -> Unit) {
    val app = FapiaoApp.from(LocalContext.current)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var code by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { TopAppBar(title = { Text("激活码兑换", fontWeight = FontWeight.W700) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } }) }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(16.dp)) {
            OutlinedTextField(value = code, onValueChange = { code = it }, label = { Text("激活码") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            Button(onClick = {
                if (code.isBlank() || loading) return@Button
                loading = true
                scope.launch {
                    try {
                        val res = withContext(Dispatchers.IO) { app.auth.api.activate(code.trim()) }
                        app.auth.updateUser(res.user)
                        val msg = "已激活${durationLabel(res.duration)}权益" + (res.expiresAt?.let { "，到期 ${formatExpiryDate(it) ?: it}" } ?: "")
                        snackbar.showSnackbar(msg)
                        code = ""
                    } catch (e: Exception) { snackbar.showSnackbar(e.message ?: "激活失败") }
                    finally { loading = false }
                }
            }, enabled = !loading && code.isNotBlank(), modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(if (loading) "正在兑换…" else "兑换", fontWeight = FontWeight.W700)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangePasswordScreen(forced: Boolean, onBack: () -> Unit) {
    val app = FapiaoApp.from(LocalContext.current)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var oldPwd by remember { mutableStateOf("") }
    var newPwd by remember { mutableStateOf("") }
    var confirmPwd by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { TopAppBar(title = { Text("修改密码", fontWeight = FontWeight.W700) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } }) }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(16.dp)) {
            if (forced) {
                Text("当前账号使用初始密码，为保障安全请先修改密码。", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(10.dp))
            }
            if (!forced) {
                OutlinedTextField(value = oldPwd, onValueChange = { oldPwd = it }, label = { Text("当前密码") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
            }
            OutlinedTextField(value = newPwd, onValueChange = { newPwd = it }, label = { Text("新密码（至少 8 位）") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(value = confirmPwd, onValueChange = { confirmPwd = it }, label = { Text("确认新密码") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(20.dp))
            Button(onClick = {
                if (loading) return@Button
                if (newPwd.length < 8) { scope.launch { snackbar.showSnackbar("新密码至少需要 8 位") }; return@Button }
                if (newPwd != confirmPwd) { scope.launch { snackbar.showSnackbar("两次输入的新密码不一致") }; return@Button }
                loading = true
                scope.launch {
                    try {
                        val nu = withContext(Dispatchers.IO) { app.auth.api.changePassword(if (forced) null else oldPwd, newPwd) }
                        app.auth.updateUser(nu)
                        snackbar.showSnackbar("密码已修改")
                        onBack()
                    } catch (e: Exception) { snackbar.showSnackbar(e.message ?: "修改失败") }
                    finally { loading = false }
                }
            }, enabled = !loading, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(if (loading) "正在提交…" else "确认修改", fontWeight = FontWeight.W700)
            }
        }
    }
}
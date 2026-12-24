package com.tyco.fapiao_box.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.MainActivity
import com.tyco.fapiao_box.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AllowanceScreen(
    activity: MainActivity,
    projectId: Long,
    expenseId: Long?,
    onBack: () -> Unit,
    onDone: () -> Unit
) {
    val app = FapiaoApp.from(activity)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var existing by remember { mutableStateOf<Expense?>(null) }
    var expenses by remember { mutableStateOf<List<Expense>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var dailyText by remember { mutableStateOf(formatDaily(AllowanceCalculator.DEFAULT_DAILY_AMOUNT)) }
    var onlyTravelAndHotel by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }

    LaunchedEffect(projectId, expenseId) {
        val (e, list) = withContext(Dispatchers.IO) {
            val all = app.db.listExpenses(projectId)
            val target = expenseId?.let { app.db.getExpense(it) }
                ?: all.firstOrNull { it.category == ExpenseCategory.allowance }
            target to all
        }
        existing = e
        expenses = list
        val cfg = AllowanceCalculator.configFrom(e)
        dailyText = formatDaily(cfg.dailyAmount)
        onlyTravelAndHotel = cfg.onlyTravelAndHotel
        loading = false
    }

    val daily = dailyText.trim().toDoubleOrNull() ?: 0.0
    val config = AllowanceConfig(dailyAmount = daily, onlyTravelAndHotel = onlyTravelAndHotel)
    val result = remember(expenses, dailyText, onlyTravelAndHotel) {
        AllowanceCalculator.compute(expenses, config)
    }

    fun toast(msg: String) { scope.launch { snackbar.showSnackbar(msg) } }

    fun save() {
        if (saving) return
        if (daily <= 0.0) { toast("请输入有效的每日补助金额"); return }
        saving = true
        val expense = Expense(
            id = existing?.id,
            projectId = projectId,
            category = ExpenseCategory.allowance,
            title = "差旅补助",
            amount = result.amount,
            date = result.tripEnd ?: existing?.date ?: java.util.Date(),
            vendor = null,
            type = ExpenseType.manual,
            dateFrom = result.tripStart,
            dateTo = result.tripEnd,
            notes = AllowanceCalculator.encodeNotes(config)
        )
        app.scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (existing?.id == null) app.db.insertExpense(expense) else app.db.updateExpense(expense)
                }
                onDone()
            } catch (e: Exception) {
                saving = false
                toast("保存失败：${e.message ?: e}")
            }
        }
    }

    BackHandler { if (!saving && !removing) onBack() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("差旅补助", fontWeight = FontWeight.W700) },
                navigationIcon = { IconButton(onClick = { if (!saving && !removing) onBack() }) { Icon(Icons.Default.ArrowBack, "返回") } }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                Button(onClick = { save() }, enabled = !saving && !removing && !loading,
                    modifier = Modifier.fillMaxWidth().padding(16.dp).height(50.dp)) {
                    Text(if (saving) "正在保存…" else "保存差旅补助", fontWeight = FontWeight.W700)
                }
            }
        }
    ) { pad ->
        if (loading) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp)) {
            Spacer(Modifier.height(8.dp))
            SummaryHeaderCard(
                header = "差旅补助",
                amount = result.amount,
                subHeader = if (result.sources.isEmpty()) "等待车票 / 住宿票" else "出差 ${result.totalTripDays} 天 · 补助 ${result.eligibleDays} 天",
                footer = when {
                    result.sources.isEmpty() -> "添加火车票、机票或住宿后自动计算"
                    result.tripStart != null && result.tripEnd != null ->
                        "${fmtDate(result.tripStart)} 至 ${fmtDate(result.tripEnd)} · ${fmtMoney(daily)} 元/天"
                    else -> "${fmtMoney(daily)} 元/天"
                },
                icon = "💰"
            )

            Spacer(Modifier.height(18.dp))
            Text("每日补助金额", fontWeight = FontWeight.W700, fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = dailyText,
                onValueChange = { v ->
                    if (v.length <= 10 && v.all { it.isDigit() || it == '.' }) dailyText = v
                },
                label = { Text("标准（元/天）") },
                trailingIcon = { Text("元/天", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Text("默认 100 元/天，可按单位差旅标准自行修改。", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp, start = 2.dp))

            Spacer(Modifier.height(18.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("仅计算路途上和住宿发票天数", fontWeight = FontWeight.W600, fontSize = 14.sp)
                            Spacer(Modifier.height(4.dp))
                            Text("路途按火车/航班出发至到达日期，住宿按入住至退房日期，均含首尾；关闭时按整个出差区间连续计算。",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(checked = onlyTravelAndHotel, onCheckedChange = { onlyTravelAndHotel = it })
                    }
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "提示：火车票、飞机票票面通常只显示出发日期，不显示到达日期。跨天行程请到对应车票/机票的编辑页，确认「出发」日期并把「到达」日期改为实际下车或落地日期，否则路途只能按出发当天计算，补助天数可能偏少。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            lineHeight = 18.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            Text("计算明细", fontWeight = FontWeight.W700, fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    AllowanceRow("出差总天数", if (result.sources.isEmpty()) "—" else "${result.totalTripDays} 天")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    AllowanceRow("应领取补助天数", if (result.sources.isEmpty()) "—" else "${result.eligibleDays} 天")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    AllowanceRow("每日金额", "¥${fmtMoney(daily)}")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    AllowanceRow("补助合计", "¥${fmtMoney(result.amount)}", emphasize = true)
                }
            }

            if (result.claimDates.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text("计入补助日期", fontSize = 12.sp, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Text(result.claimDates.joinToString("、") { fmtShortDate(it) },
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, lineHeight = 18.sp)
            }

            Spacer(Modifier.height(18.dp))
            Text("识别到的行程", fontWeight = FontWeight.W700, fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))
            if (result.sources.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("还没有可用于计算的票据", fontWeight = FontWeight.W600, fontSize = 14.sp)
                        Spacer(Modifier.height(4.dp))
                        Text("请先在项目中添加火车票、机票或住宿票；退票费不计入行程。",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        for ((idx, s) in result.sources.withIndex()) {
                            if (idx > 0) HorizontalDivider(
                                Modifier.padding(start = 62.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                CategoryIconBadge(s.category, 36.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(s.title, fontSize = 14.sp, fontWeight = FontWeight.W600, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${s.category.label} · ${s.dateText}", fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("提示：火车票/机票若跨天，可在费用编辑页调整「出发 / 到达」日期；住宿票会从备注栏识别入住与离店日期。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 16.sp)

            if (existing != null) {
                Spacer(Modifier.height(18.dp))
                OutlinedButton(
                    onClick = { confirmRemove = true },
                    enabled = !saving && !removing,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(if (removing) "正在移除…" else "移除差旅补助", fontWeight = FontWeight.W600)
                }
            }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { if (!removing) confirmRemove = false },
            title = { Text("移除差旅补助") },
            text = { Text("将删除本项目的差旅补助记录，之后可重新设置。确定移除吗？") },
            confirmButton = {
                TextButton(onClick = {
                    val id = existing?.id ?: return@TextButton
                    removing = true
                    app.scope.launch {
                        try {
                            withContext(Dispatchers.IO) { app.db.deleteExpense(id) }
                            confirmRemove = false
                            removing = false
                            onDone()
                        } catch (e: Exception) {
                            removing = false
                            toast("移除失败：${e.message ?: e}")
                        }
                    }
                }) { Text("移除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }, enabled = !removing) { Text("取消") } }
        )
    }
}

@Composable
private fun AllowanceRow(label: String, value: String, emphasize: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, fontSize = if (emphasize) 17.sp else 14.sp,
            fontWeight = if (emphasize) FontWeight.W800 else FontWeight.W600,
            color = if (emphasize) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
fun AllowanceSummaryCard(
    result: AllowanceResult,
    configured: Boolean,
    onClick: () -> Unit
) {
    val hasSources = result.sources.isNotEmpty()
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shadowElevation = 1.dp,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            CategoryIconBadge(ExpenseCategory.allowance, 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("差旅补助", fontWeight = FontWeight.W600, fontSize = 15.sp)
                    Spacer(Modifier.width(7.dp))
                    PillTag(if (configured) "自动计算" else "可设置", Color(ExpenseCategory.allowance.color))
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    if (!hasSources) "添加车票 / 住宿后自动计算"
                    else "出差 ${result.totalTripDays} 天 · 补助 ${result.eligibleDays} 天 × ¥${fmtMoney(result.config.dailyAmount)}/天",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            if (!hasSources || !configured) {
                Text("去设置", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.W600)
            } else {
                Text("¥${fmtMoney(result.amount)}", fontWeight = FontWeight.W700, fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.primary)
            }
            Icon(Icons.Default.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

private fun formatDaily(v: Double): String {
    val s = String.format(Locale.US, "%.2f", v)
    return s.trimEnd('0').trimEnd('.')
}
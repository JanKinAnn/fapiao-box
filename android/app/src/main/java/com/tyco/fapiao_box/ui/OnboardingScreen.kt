package com.tyco.fapiao_box.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tyco.fapiao_box.FapiaoApp

/** 首次安装（且本地没有历史数据库）时显示新手引导。 */
fun shouldShowOnboarding(context: Context): Boolean {
    val p = context.getSharedPreferences(FapiaoApp.ONBOARDING_PREFS, Context.MODE_PRIVATE)
    return !p.getBoolean(FapiaoApp.KEY_ONBOARDING_SEEN, false) &&
        !p.getBoolean(FapiaoApp.KEY_HAS_EXISTING_DATA, false)
}

fun markOnboardingSeen(context: Context) {
    context.getSharedPreferences(FapiaoApp.ONBOARDING_PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(FapiaoApp.KEY_ONBOARDING_SEEN, true).apply()
}

private data class IntroStep(val title: String, val subtitle: String, val points: List<String>)

private val steps = listOf(
    IntroStep(
        title = "新建报销事项",
        subtitle = "出差和日常报销分开管理，每一趟行程、每一次采购都可以单独建一个项目。",
        points = listOf(
            "填写项目名称、用途与起止日期",
            "选择项目类型：出差或日常",
            "项目内的费用、发票和导出结果相互独立"
        )
    ),
    IntroStep(
        title = "从任意 App 分享发票到本应用",
        subtitle = "不局限于邮箱收票：在微信、QQ、钉钉、邮箱或文件管理器等任意 App 中，都可以直接把发票分享到本应用导入。",
        points = listOf(
            "在任意 App 打开或选中发票文件 → 点「分享」→ 选「发票盒子」",
            "支持 PDF 电子发票、发票截图/图片，支持一次多选分享",
            "分享后选择「已有项目」或「新建项目」，自动识别金额和开票信息",
            "行程单、明细清单也可一起勾选或导入，整理进同一项目"
        )
    ),
    IntroStep(
        title = "登录并查看收票邮箱",
        subtitle = "登录后可获得专属收票地址，把电子发票转发或发送到该地址，附件会自动同步到「收票邮箱」。",
        points = listOf(
            "在「账号与权益」中复制收票地址",
            "进入邮箱页会自动查询更新（间隔 5 分钟），也可手动刷新",
            "收到发票附件后勾选发票、行程单再导入指定项目"
        )
    ),
    IntroStep(
        title = "编辑费用页：发票、凭证与明细",
        subtitle = "添加或编辑费用时，顶部集中放置发票、支付凭证、行程单三类导入入口，底部汇总已添加的附件，保存后自动合并导出。",
        points = listOf(
            "导入发票：可「导入 PDF 发票」，或「导入纸质发票」后选择拍照 / 从图片相册选择",
            "支付凭证：「添加凭证」可拍照或从图片相册识别单号与金额，也可「手动添加单号」",
            "行程单 / 明细清单：点击导入后可拍照、从图片相册选择，或多选 PDF 一次导入多份",
            "底部汇总区：已添加附件、主明细与支付单号依次列出，点「移除」即可删除对应项",
            "费用类别、实际日期、出发/到达站与备注按需补充；开票日期自动读取，不可手动修改"
        )
    ),
    IntroStep(
        title = "费用类别与差旅补助",
        subtitle = "出差项目包含车票、机票、订退票费、行李托运费、住宿等类别，并按票据自动计算差旅补助；日常项目只保留日常类别。",
        points = listOf(
            "示例：10/10 出发、10/15 返程共 6 天，仅算路途+住宿时为 4 天",
            "默认 100 元/天，可按单位标准修改，补助自动更新",
            "跨天车票/机票请在编辑页确认「到达日期」"
        )
    ),
    IntroStep(
        title = "合并导出与打印",
        subtitle = "一个项目内的发票、明细与空白贴票页可合并为一个 A4 PDF，按费用顺序交错排列；出差项目还会在首页附带一页横置 A4 的报销统计表。",
        points = listOf(
            "可盖印支付单号与备注，支持多笔支付单；无电子发票的费用会生成空白贴票页",
            "出差统计表依次列出：机票、车票、打车、住宿、订退票费、行李托运费、餐饮、其他票据的张数与金额，最后为差旅补助和共报销金额",
            "统计张数只以发票为准，不含行程单等清单；没有发票的项目按 1 张计算",
            "统计页默认显示，导出设置位于附件预览页的「导出设置」"
        )
    )
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(onSkip: () -> Unit, onFinish: () -> Unit) {
    var page by remember { mutableStateOf(0) }
    val last = page == steps.lastIndex

    BackHandler {
        if (page > 0) page-- else onSkip()
    }

    Scaffold(
        topBar = {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("新手指南", fontSize = 20.sp, fontWeight = FontWeight.W800, modifier = Modifier.weight(1f))
                TextButton(onClick = onSkip) { Text("跳过", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        bottomBar = {
            Surface(tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        repeat(steps.size) { i ->
                            Box(
                                Modifier.padding(horizontal = 3.dp).size(if (i == page) 8.dp else 6.dp)
                                    .background(
                                        if (i == page) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant,
                                        RoundedCornerShape(50)
                                    )
                            )
                        }
                    }
                    if (page > 0) {
                        TextButton(
                            onClick = { page-- },
                            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
                        ) { Text("上一步", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    Button(
                        onClick = {
                            if (last) onFinish() else page++
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) {
                        Text(if (last) "开始使用" else "下一步", fontWeight = FontWeight.W700, fontSize = 15.sp)
                    }
                }
            }
        }
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 16.dp)
        ) {
            AnimatedContent(
                targetState = page,
                transitionSpec = {
                    (slideInHorizontally(tween(220)) { it / 5 } + fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(180)) { -it / 6 } + fadeOut(tween(140)))
                },
                label = "onboarding-step"
            ) { p ->
                val s = steps[p]
                Column {
                    OnboardingArt(p)
                    Spacer(Modifier.height(18.dp))
                    Text("第 ${p + 1} 步 / ${steps.size}", fontSize = 12.sp, fontWeight = FontWeight.W600,
                        color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(6.dp))
                    Text(s.title, fontSize = 22.sp, fontWeight = FontWeight.W800)
                    Spacer(Modifier.height(8.dp))
                    Text(s.subtitle, fontSize = 14.sp, lineHeight = 21.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(14.dp))
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            for (pt in s.points) {
                                Row(Modifier.padding(vertical = 4.dp)) {
                                    Text("·", fontWeight = FontWeight.W800, color = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(8.dp))
                                    Text(pt, fontSize = 13.sp, lineHeight = 19.sp)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("界面与数据均为固定示例，不会读取或写入你的本地记录。",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun OnboardingArt(page: Int) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth().heightIn(min = 246.dp)
    ) {
        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            when (page) {
                0 -> NewProjectArt()
                1 -> ShareFromAppArt()
                2 -> MailArt()
                3 -> InvoiceArt()
                4 -> AllowanceArt()
                else -> ExportArt()
            }
        }
    }
}

@Composable
private fun NewProjectArt() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MockChip("出差", selected = true, Modifier.weight(1f))
            MockChip("日常", selected = false, Modifier.weight(1f))
        }
        MockCard {
            Text("项目名称", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("示例：西安出差", fontSize = 15.sp, fontWeight = FontWeight.W700)
            Spacer(Modifier.height(6.dp))
            Text("2026-10-10 ~ 2026-10-15", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        MockCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CategoryIconBadge(com.tyco.fapiao_box.model.ExpenseCategory.ticket, 34.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("出差项目", fontSize = 13.sp, fontWeight = FontWeight.W600)
                    Text("车票 / 机票 / 订退票 / 行李托运 / 住宿", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("￥128.00", fontSize = 13.sp, fontWeight = FontWeight.W700, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun ShareFromAppArt() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        MockCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("任意 App（微信 / QQ / 邮箱 / 文件管理器…）", fontSize = 12.sp, fontWeight = FontWeight.W600)
                    Spacer(Modifier.height(4.dp))
                    Text("电子发票.pdf / 发票截图.png", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.W700)
                }
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primary) {
                    Text("分享", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.W700,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                }
            }
        }
        Text("↓  选择“分享到”应用", fontSize = 12.sp, fontWeight = FontWeight.W700, color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("发票盒子", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.W800, modifier = Modifier.weight(1f))
                Text("直接接收导入", color = Color.White, fontSize = 12.sp)
            }
        }
        MockCard {
            Text("选择项目（已有项目 / 新建项目）", fontSize = 12.sp, fontWeight = FontWeight.W600)
            Spacer(Modifier.height(3.dp))
            Text("→ 自动识别发票信息，可继续补充支付凭证与明细", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MailArt() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        MockCard {
            Text("专属收票地址", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            Text("demo-ling@fpbox.email", fontSize = 15.sp, fontWeight = FontWeight.W700)
            Spacer(Modifier.height(6.dp))
            Text("示例地址 · 实际地址请登录后在账号页查看", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth().height(42.dp)
        ) {
            Box(contentAlignment = Alignment.Center) { Text("复制收票地址", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.W700) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            Text("发送发票到该地址", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text("→ 收票邮箱 → 导入项目", fontSize = 12.sp, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun InvoiceArt() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            MockButton("导入 PDF 发票", Modifier.weight(1f))
            MockButton("导入纸质发票", Modifier.weight(1f))
        }
        MockCard {
            Text("支付凭证", fontSize = 11.sp, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                MockButton("添加凭证", Modifier.weight(1f))
                MockButton("手动添加单号", Modifier.weight(1f))
            }
        }
        MockCard {
            Text("行程单 / 明细清单", fontSize = 11.sp, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            MockButton("导入行程单 / 明细清单", Modifier.fillMaxWidth())
        }
        MockCard {
            MockAttachedRow("已添加附件：发票 PDF（识别结果已预填）", emphasized = true)
            MockAttachedRow("主明细：图片（与发票合并）", emphasized = true)
            MockAttachedRow("DEMO202610100001 · ¥128.00", emphasized = false)
        }
    }
}

@Composable
private fun MockButton(text: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.height(30.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, fontSize = 10.5.sp, fontWeight = FontWeight.W600, maxLines = 1)
        }
    }
}

@Composable
private fun MockAttachedRow(text: String, emphasized: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            text, fontSize = 10.5.sp, maxLines = 1,
            color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text("移除", fontSize = 10.5.sp, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun AllowanceArt() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        MockCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CategoryIconBadge(com.tyco.fapiao_box.model.ExpenseCategory.allowance, 36.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("差旅补助", fontSize = 14.sp, fontWeight = FontWeight.W700)
                    Text("示例：出差 6 天 · 补助 4 天", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("¥400.00", fontSize = 15.sp, fontWeight = FontWeight.W800, color = MaterialTheme.colorScheme.primary)
            }
        }
        MockCard {
            Text("示例行程", fontSize = 11.sp, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            Text("10/10 20:00 上车 → 10/11 06:00 到达", fontSize = 12.sp)
            Text("10/11 入住 → 10/12 退房", fontSize = 12.sp)
            Text("10/15 返程", fontSize = 12.sp)
        }
        Text("100 元/天 × 4 天 = 400.00（仅计算路途和住宿）",
            fontSize = 12.sp, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth())
        Text("跨天行程请核对「到达日期」", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ExportArt() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        MockCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("项目发票汇总.pdf", fontSize = 14.sp, fontWeight = FontWeight.W700, modifier = Modifier.weight(1f))
                PillTag("A4 PDF", MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MockPage("统计表")
                MockPage("发票")
                MockPage("贴票页")
            }
        }
        MockCard {
            MockToggleRow("盖印支付单号", true)
            Spacer(Modifier.height(6.dp))
            MockToggleRow("生成空白贴票页", true)
            Spacer(Modifier.height(6.dp))
            MockToggleRow("显示出差统计页", true)
        }
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("出差项目默认附带横置 A4 报销统计表，可在「导出设置」关闭",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.W600,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp))
        }
    }
}

@Composable
private fun MockCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), content = content)
    }
}

@Composable
private fun MockChip(text: String, selected: Boolean, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
    ) {
        Text(
            text,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.W700 else FontWeight.W500,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 8.dp)
        )
    }
}

@Composable
private fun MockPage(label: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.width(66.dp).height(72.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MockToggleRow(text: String, on: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Surface(
            shape = RoundedCornerShape(50),
            color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier.width(34.dp).height(18.dp)
        ) {}
    }
}
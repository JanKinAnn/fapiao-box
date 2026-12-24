package com.tyco.fapiao_box.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tyco.fapiao_box.FapiaoApp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onBack: () -> Unit, onOnboarding: () -> Unit = {}) {
    val app = FapiaoApp.from(LocalContext.current)
    val version = app.updateService.currentVersion().display
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("关于", fontWeight = FontWeight.W700) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } }
            )
        }
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 26.dp, horizontal = 20.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(68.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("票", color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.W800)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("发票盒子", fontSize = 21.sp, fontWeight = FontWeight.W800)
                    Spacer(Modifier.height(4.dp))
                    Text(version, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    PillTag("Kotlin 原生版 · Android", MaterialTheme.colorScheme.primary)
                }
            }

            Spacer(Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onOnboarding)
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("新手指南", fontWeight = FontWeight.W700, fontSize = 15.sp)
                        Spacer(Modifier.height(3.dp))
                        Text("5 步了解新建项目、收票邮箱、发票识别、差旅补助与合并导出", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("查看", fontSize = 13.sp, fontWeight = FontWeight.W600, color = MaterialTheme.colorScheme.primary)
                }
            }

            Spacer(Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("功能简介", fontWeight = FontWeight.W700, fontSize = 15.sp)
                    Spacer(Modifier.height(10.dp))
                    val items = listOf(
                        "管理出差 / 日常报销项目与每笔费用",
                        "识别电子发票（PDF 文本 + 中文 OCR 交叉验证）",
                        "记录支付凭证单号与金额，支持多笔合并",
                        "合并导出 A4 PDF，可盖印支付单号并生成空白贴票页",
                        "通过专属收票邮箱自动收取发票附件（云端 HTTPS 同步）",
                        "账号登录、权益激活与修改密码"
                    )
                    for (item in items) {
                        Row(Modifier.padding(vertical = 4.dp)) {
                            Text("·", fontWeight = FontWeight.W700, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text(item, fontSize = 13.sp, lineHeight = 19.sp)
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("隐私说明", fontWeight = FontWeight.W700, fontSize = 15.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "报销项目、费用记录、发票原件与已拉取的邮件附件保存在本机；登录凭证通过系统密钥库加密保存。收票邮件会在服务器临时暂存（默认 7 天，到期自动清理），服务器另保存账号状态与权益信息。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            Text(
                "感谢使用发票盒子",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}
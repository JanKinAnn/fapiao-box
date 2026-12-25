package com.tyco.fapiao_box.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val LightColors = lightColorScheme(
    primary = Color(0xFF0B7285),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC5F0F8),
    onPrimaryContainer = Color(0xFF00252E),
    secondary = Color(0xFF4A6267),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD1E8EC),
    onSecondaryContainer = Color(0xFF0B343B),
    tertiary = Color(0xFF0C8599),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFC9EEF3),
    onTertiaryContainer = Color(0xFF00343D),
    background = Color(0xFFF6F8F9),
    onBackground = Color(0xFF16242A),
    surface = Color(0xFFF6F8F9),
    onSurface = Color(0xFF16242A),
    surfaceVariant = Color(0xFFDDE7E9),
    onSurfaceVariant = Color(0xFF52606D),
    surfaceTint = Color(0xFF0B7285),
    surfaceDim = Color(0xFFD7E1E3),
    surfaceBright = Color(0xFFF9FBFC),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7FAFB),
    surfaceContainer = Color(0xFFF1F5F6),
    surfaceContainerHigh = Color(0xFFEAF0F2),
    surfaceContainerHighest = Color(0xFFE2EBED),
    outline = Color(0xFF7B8A90),
    outlineVariant = Color(0xFFC4D0D3),
    error = Color(0xFFC92A2A)
)

@Composable
fun FapiaoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = LightColors, content = content)
}

fun fmtMoney(v: Double): String = String.format(Locale.US, "%,.2f", v)
fun fmtDate(d: Date): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d)
fun fmtShortDate(d: Date): String = SimpleDateFormat("MM-dd", Locale.US).format(d)
fun fmtDateRange(start: Date, end: Date?): String =
    if (end == null) fmtDate(start) else "${fmtDate(start)} ~ ${fmtDate(end)}"

fun fmtDateTime(iso: String?): String {
    if (iso.isNullOrEmpty()) return ""
    return try {
        val d = com.tyco.fapiao_box.model.parseIsoDate(iso) ?: return iso.take(16)
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(d)
    } catch (_: Exception) { iso.take(16) }
}

/** 轻量列表行（替代 Material3 ListTile，保持统一交互）。 */
@Composable
fun ListTile(
    leading: (@Composable () -> Unit)? = null,
    title: @Composable () -> Unit,
    subtitle: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
    leadingWidth: Dp = 30.dp
) {
    val modifier = Modifier.fillMaxWidth().then(
        if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    ).padding(contentPadding)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (leading != null) {
            Box(Modifier.width(leadingWidth), contentAlignment = Alignment.CenterStart) { leading() }
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            title()
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant,
                    content = subtitle
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(6.dp))
            trailing()
        }
    }
}

@Composable
fun SummaryHeaderCard(
    header: String,
    amount: Double,
    modifier: Modifier = Modifier,
    subHeader: String? = null,
    footer: String? = null,
    icon: String = "🧾",
    showAmount: Boolean = true,
    onClick: (() -> Unit)? = null,
    extraContent: (@Composable ColumnScope.() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        color = Color.Transparent,
        onClick = onClick ?: {}
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(Brush.linearGradient(listOf(cs.primary, Color(0xFF0C8599), Color(0xFF1098AD))))
                .padding(20.dp)
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(44.dp).background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) { Text(icon, fontSize = 20.sp) }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(header, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
                        if (!subHeader.isNullOrEmpty()) {
                            Text(subHeader, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, maxLines = 1)
                        }
                    }
                    if (trailing != null) {
                        Spacer(Modifier.width(8.dp))
                        trailing()
                    }
                }
                if (showAmount) {
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("¥", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.W600)
                        Spacer(Modifier.width(4.dp))
                        Text(fmtMoney(amount), color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.W800)
                    }
                }
                if (!footer.isNullOrEmpty()) {
                    Spacer(Modifier.height(if (showAmount) 6.dp else 12.dp))
                    Text(footer, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                }
                if (extraContent != null) {
                    Spacer(Modifier.height(14.dp))
                    Column(Modifier.fillMaxWidth(), content = extraContent)
                }
            }
        }
    }
}

@Composable
fun PillTag(text: String, color: Color, modifier: Modifier = Modifier) {
    Surface(color = color.copy(alpha = 0.12f), shape = RoundedCornerShape(20.dp), modifier = modifier) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.W600,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp), maxLines = 1)
    }
}

@Composable
fun EmptyState(icon: String, title: String, subtitle: String?, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(icon, fontSize = 44.sp)
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.W700)
        if (!subtitle.isNullOrEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) { Spacer(Modifier.height(16.dp)); action() }
    }
}

fun dayStart(d: Date): Date = Calendar.getInstance().apply {
    time = d; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.time

fun ymdCompact(d: Date): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(d)
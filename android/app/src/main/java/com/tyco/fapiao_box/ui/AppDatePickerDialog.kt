package com.tyco.fapiao_box.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.Calendar
import java.util.Date
import java.util.TimeZone

/** DatePicker 使用 UTC 零点表示日期；把本地日期转成同日 UTC 零点，避免时区造成日期偏移。 */
fun pickerMillisForDate(date: Date): Long {
    val local = Calendar.getInstance().apply { time = date }
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
    }
    return utc.timeInMillis
}

fun dateFromPickerMillis(millis: Long): Date {
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = millis }
    return Calendar.getInstance().apply {
        clear()
        set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
    }.time
}

private fun daysAgo(days: Int): Date {
    val base = dayStart(Date())
    return Calendar.getInstance().apply {
        time = base
        add(Calendar.DAY_OF_YEAR, -days)
    }.time
}

/**
 * 统一的现代日期选择对话框：快捷日期 + 紧凑圆角卡片 + 明确的取消/完成操作。
 * 用于新建项目、费用日期、入住退房日期及支付凭证日期。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDatePickerDialog(
    initialDate: Date?,
    onDismiss: () -> Unit,
    onConfirm: (Date) -> Unit
) {
    var seed by remember(initialDate) { mutableStateOf(pickerMillisForDate(initialDate ?: Date())) }
    val today = remember { dayStart(Date()) }
    val presets = remember(today) {
        listOf(
            "今天" to today,
            "昨天" to daysAgo(1),
            "3 天前" to daysAgo(3),
            "7 天前" to daysAgo(7)
        )
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 4.dp,
                shadowElevation = 10.dp,
                modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp)
            ) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 18.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                    ) {
                        Text("选择日期", fontSize = 18.sp, fontWeight = FontWeight.W700, modifier = Modifier.weight(1f))
                        TextButton(onClick = onDismiss) { Text("取消") }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)
                    ) {
                        for ((label, date) in presets) {
                            val millis = pickerMillisForDate(date)
                            FilterChip(
                                selected = seed == millis,
                                onClick = { seed = millis },
                                label = { Text(label, fontSize = 12.sp) }
                            )
                        }
                    }
                    key(seed) {
                        val state = rememberDatePickerState(initialSelectedDateMillis = seed)
                        val selected = state.selectedDateMillis ?: seed
                        DatePicker(
                            state = state,
                            showModeToggle = false,
                            title = null,
                            headline = null,
                            colors = DatePickerDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { onConfirm(dateFromPickerMillis(state.selectedDateMillis ?: seed)) },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(50.dp)
                        ) {
                            Text("完成 · ${fmtDate(dateFromPickerMillis(selected))}", fontWeight = FontWeight.W700)
                        }
                        Spacer(Modifier.height(2.dp))
                    }
                }
            }
        }
    }
}
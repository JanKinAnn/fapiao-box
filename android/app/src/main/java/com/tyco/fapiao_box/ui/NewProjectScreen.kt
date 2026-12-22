package com.tyco.fapiao_box.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.model.Project
import com.tyco.fapiao_box.model.ProjectType
import com.tyco.fapiao_box.model.dayString
import com.tyco.fapiao_box.model.parseDay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewProjectScreen(onBack: () -> Unit, onCreated: ((Long) -> Unit)? = null) {
    val app = FapiaoApp.from(LocalContext.current)
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("") }
    var purpose by remember { mutableStateOf("") }
    var start by remember { mutableStateOf(Date()) }
    var end by remember { mutableStateOf<Date?>(null) }
    var type by remember { mutableStateOf(ProjectType.business) }
    var pickingStart by remember { mutableStateOf(false) }
    var pickingEnd by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("新建项目", fontWeight = FontWeight.W700) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("项目名称 *") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(value = purpose, onValueChange = { purpose = it }, label = { Text("用途 / 出差目的（可选）") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { pickingStart = true }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.DateRange, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("开始 ${dayString(start)}")
                }
                OutlinedButton(onClick = { pickingEnd = true }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.DateRange, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(end?.let { "结束 ${dayString(it)}" } ?: "结束日期（可选）")
                }
            }
            Spacer(Modifier.height(18.dp))
            Text("项目类型", fontWeight = FontWeight.W600)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(selected = type == ProjectType.business, onClick = { type = ProjectType.business },
                    label = { Text("✈️ 出差") })
                FilterChip(selected = type == ProjectType.daily, onClick = { type = ProjectType.daily },
                    label = { Text("🧾 日常") })
            }
            Spacer(Modifier.height(28.dp))
            Button(
                onClick = {
                    if (title.isBlank() || saving) return@Button
                    saving = true
                    scope.launch {
                        val p = Project(title = title.trim(), purpose = purpose.trim().ifEmpty { null },
                            startDate = dayStart(start), endDate = end?.let { dayStart(it) }, type = type)
                        val id = withContext(Dispatchers.IO) { app.db.insertProject(p) }
                        saving = false
                        onCreated?.invoke(id) ?: onBack()
                    }
                },
                enabled = title.isNotBlank() && !saving,
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) { Text("创建项目", fontWeight = FontWeight.W700) }
        }
    }

    if (pickingStart) {
        val st = rememberDatePickerState(initialSelectedDateMillis = start.time)
        DatePickerDialog(onDismissRequest = { pickingStart = false },
            confirmButton = { TextButton(onClick = {
                st.selectedDateMillis?.let { start = Date(it) }; pickingStart = false
            }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { pickingStart = false }) { Text("取消") } }
        ) { DatePicker(st) }
    }
    if (pickingEnd) {
        val st = rememberDatePickerState(initialSelectedDateMillis = end?.time ?: start.time)
        DatePickerDialog(onDismissRequest = { pickingEnd = false },
            confirmButton = { TextButton(onClick = {
                st.selectedDateMillis?.let { end = Date(it) }; pickingEnd = false
            }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { pickingEnd = false }) { Text("取消") } }
        ) { DatePicker(st) }
    }
}
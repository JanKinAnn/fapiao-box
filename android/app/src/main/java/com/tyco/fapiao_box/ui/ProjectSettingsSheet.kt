package com.tyco.fapiao_box.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tyco.fapiao_box.FapiaoApp
import com.tyco.fapiao_box.model.Project
import com.tyco.fapiao_box.model.dayString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectSettingsSheet(
    project: Project,
    onDismiss: () -> Unit,
    onSaved: (Project) -> Unit
) {
    val app = FapiaoApp.from(LocalContext.current)
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var title by remember(project.id) { mutableStateOf(project.title) }
    var purpose by remember(project.id) { mutableStateOf(project.purpose ?: "") }
    var start by remember(project.id) { mutableStateOf(project.startDate) }
    var end by remember(project.id) { mutableStateOf(project.endDate) }
    var pickingStart by remember { mutableStateOf(false) }
    var pickingEnd by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = { if (!saving) onDismiss() }, sheetState = sheetState) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("项目设置", fontWeight = FontWeight.W700, fontSize = 18.sp)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("项目名称 *") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = purpose,
                onValueChange = { purpose = it },
                label = { Text("用途 / 出差目的（可选）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(14.dp))
            Text("项目日期", fontWeight = FontWeight.W600, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { pickingStart = true }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.DateRange, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("开始 ${dayString(start)}", fontSize = 12.sp, maxLines = 1)
                }
                OutlinedButton(onClick = { pickingEnd = true }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.DateRange, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(end?.let { "结束 ${dayString(it)}" } ?: "结束日期（可选）", fontSize = 12.sp, maxLines = 1)
                }
            }
            if (end != null) {
                TextButton(onClick = { end = null }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("清除结束日期", fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    if (title.isBlank() || saving) return@Button
                    saving = true
                    val updated = project.copy(
                        title = title.trim(),
                        purpose = purpose.trim().ifEmpty { null },
                        startDate = dayStart(start),
                        endDate = end?.let { dayStart(it) }
                    )
                    scope.launch {
                        withContext(Dispatchers.IO) { app.db.updateProject(updated) }
                        saving = false
                        onSaved(updated)
                    }
                },
                enabled = title.isNotBlank() && !saving,
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) { Text(if (saving) "正在保存…" else "保存设置", fontWeight = FontWeight.W700) }
        }
    }

    if (pickingStart) {
        AppDatePickerDialog(
            initialDate = start,
            onDismiss = { pickingStart = false },
            onConfirm = { d ->
                start = d
                if (end != null && end!!.before(d)) end = d
                pickingStart = false
            }
        )
    }
    if (pickingEnd) {
        AppDatePickerDialog(
            initialDate = end ?: start,
            onDismiss = { pickingEnd = false },
            onConfirm = { d ->
                end = if (d.before(start)) start else d
                pickingEnd = false
            }
        )
    }
}
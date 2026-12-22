package com.tyco.fapiao_box.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tyco.fapiao_box.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentPreviewScreen(
    activity: MainActivity,
    path: String,
    title: String?,
    subtitle: String?,
    shareText: String?,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var pages by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(path) {
        loading = true; error = null
        try {
            pages = withContext(Dispatchers.IO) { renderAll(path) }
        } catch (e: Exception) {
            error = e.message ?: "无法预览该文件"
        } finally { loading = false }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title ?: File(path).name, fontWeight = FontWeight.W700, fontSize = 15.sp, maxLines = 1)
                        if (!subtitle.isNullOrBlank()) Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Button(
                    onClick = {
                        val ok = activity.shareFileWithChooser(path, shareText)
                        if (!ok) scope.launch { snackbar.showSnackbar("分享失败：文件不存在或无法打开") }
                    },
                    modifier = Modifier.fillMaxWidth().padding(16.dp).height(50.dp)
                ) { Text("分享", fontWeight = FontWeight.W700) }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFFE9ECEF))) {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                error != null -> EmptyState("⚠️", "预览失败", error)
                pages.isEmpty() -> EmptyState("📄", "没有可预览的内容", null)
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(pages.size) { i ->
                        Surface(shape = RoundedCornerShape(8.dp), tonalElevation = 2.dp, color = androidx.compose.ui.graphics.Color.White) {
                            Image(
                                bitmap = pages[i].asImageBitmap(),
                                contentDescription = "第 ${i + 1} 页",
                                modifier = Modifier.fillMaxWidth().padding(8.dp),
                                contentScale = ContentScale.FillWidth
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun renderAll(path: String): List<Bitmap> {
    val file = File(path)
    if (!file.isFile) throw IllegalStateException("文件不存在")
    if (File(path).name.lowercase().let { it.endsWith(".jpg") || it.endsWith(".jpeg") || it.endsWith(".png") || it.endsWith(".webp") || it.endsWith(".bmp") }) {
        val bmp = BitmapFactory.decodeFile(path) ?: throw IllegalStateException("图片解码失败")
        return listOf(bmp)
    }
    val out = mutableListOf<Bitmap>()
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        PdfRenderer(pfd).use { renderer ->
            for (i in 0 until renderer.pageCount) {
                renderer.openPage(i).use { page ->
                    val scale = 2.0
                    val w = maxOf(1, (page.width * scale).toInt())
                    val h = maxOf(1, (page.height * scale).toInt())
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    out.add(bmp)
                }
            }
        }
    }
    return out
}
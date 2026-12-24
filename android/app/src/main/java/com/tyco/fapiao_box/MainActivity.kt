package com.tyco.fapiao_box

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.FileProvider
import com.tyco.fapiao_box.share.ShareBus
import com.tyco.fapiao_box.ui.AppRoot
import com.tyco.fapiao_box.ui.FapiaoTheme
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val maxSharedFileBytes = 64L * 1024 * 1024

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        )
        handleIntent(intent)
        setContent {
            FapiaoTheme {
                AppRoot(activity = this)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** 使用普通 startActivity(createChooser)，避免部分 Android/微信组合把微信页面留在本应用任务栈。 */
    fun shareFileWithChooser(path: String, text: String?): Boolean {
        val file = File(path)
        if (!file.isFile) return false
        return try {
            val shareDir = File(cacheDir, "outbound_shares").apply { mkdirs() }
            val sharedFile = File(shareDir, file.name)
            file.copyTo(sharedFile, overwrite = true)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", sharedFile)
            val mime = when (file.name.substringAfterLast('.', "").lowercase()) {
                "pdf" -> "application/pdf"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                else -> "application/octet-stream"
            }
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
                clipData = ClipData.newRawUri(sharedFile.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "分享发票汇总"))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun handleIntent(intent: Intent?) {
        val action = intent?.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return
        val uris = mutableListOf<Uri>()
        if (action == Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            runCatching { intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull()?.let { uris.addAll(it) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull()?.let { uris.add(it) }
        }
        // 兼容通过 ClipData / data 传递附件 URI 的分享方（部分相册/文件管理器只填 ClipData）
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { if (it !in uris) uris.add(it) }
        }
        intent.data?.let { if (it !in uris) uris.add(it) }
        val candidates = uris.distinct().take(50)
        if (candidates.isEmpty()) return
        val fallbackMime = intent.type
        val app = application as? FapiaoApp ?: return
        // 流式复制到 cache 放在应用级 IO 作用域，避免大图/PDF 阻塞主线程，
        // 也避免 Activity 重建导致分享批次丢失。
        app.scope.launch {
            val copied = mutableListOf<String>()
            for (uri in candidates) {
                val ext = guessExt(uri, fallbackMime) ?: continue
                val file = File(app.cacheDir, "share_${System.currentTimeMillis()}_${UUID.randomUUID()}.$ext")
                val ok = try {
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        file.outputStream().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var total = 0L
                            var withinLimit = true
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > maxSharedFileBytes) { withinLimit = false; break }
                                output.write(buffer, 0, count)
                            }
                            withinLimit
                        }
                    } ?: false
                } catch (_: Exception) {
                    false
                }
                if (ok) copied.add(file.absolutePath) else file.delete()
            }
            if (copied.isNotEmpty()) ShareBus.enqueue(copied)
        }
    }

    private fun guessExt(uri: Uri, fallbackMime: String? = null): String? {
        val resolver = applicationContext.contentResolver
        val mime = runCatching { resolver.getType(uri) }.getOrNull().takeUnless { it.isNullOrBlank() }
            ?: fallbackMime?.takeUnless { it.isBlank() }
        val normalizedMime = mime?.substringBefore(';')?.trim()?.lowercase()
        val fromMime = when (normalizedMime) {
            "application/pdf" -> "pdf"
            "image/png", "image/x-png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/bmp", "image/x-ms-bmp" -> "bmp"
            else -> null
        }
        if (fromMime != null) return fromMime
        // 一些邮件/文件 App 只给 content URI 标记 octet-stream，
        // 从展示文件名兜底，避免用户分享后应用毫无反应。
        val name = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) { null }
        return when (name?.substringAfterLast('.', "")?.lowercase()) {
            "pdf" -> "pdf"
            "png" -> "png"
            "jpg", "jpeg" -> "jpg"
            "webp" -> "webp"
            "bmp" -> "bmp"
            else -> null
        }
    }
}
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
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.FileProvider
import com.tyco.fapiao_box.ui.AppRoot
import com.tyco.fapiao_box.ui.FapiaoTheme
import java.io.File
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val maxSharedFileBytes = 64L * 1024 * 1024
    val sharedFiles = mutableStateListOf<String>()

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
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
        }
        // 兼容通过 ClipData / data 传递附件 URI 的分享方
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { if (it !in uris) uris.add(it) }
        }
        intent.data?.let { if (it !in uris) uris.add(it) }
        val fallbackMime = intent.type
        for (uri in uris.distinct().take(50)) {
            val ext = guessExt(uri, fallbackMime) ?: continue
            val file = File(cacheDir, "share_${System.currentTimeMillis()}_${UUID.randomUUID()}.$ext")
            try {
                val copied = contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > maxSharedFileBytes) return@use false
                            output.write(buffer, 0, count)
                        }
                        true
                    }
                } ?: false
                if (copied) sharedFiles.add(file.absolutePath) else file.delete()
            } catch (_: Exception) {
                file.delete()
            }
        }
    }

    private fun guessExt(uri: Uri, fallbackMime: String? = null): String? {
        val mime = (try { contentResolver.getType(uri) } catch (_: Exception) { null }) ?: fallbackMime
        val fromMime = when (mime) {
            "application/pdf" -> "pdf"
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/bmp" -> "bmp"
            else -> null
        }
        if (fromMime != null) return fromMime
        val name = try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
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
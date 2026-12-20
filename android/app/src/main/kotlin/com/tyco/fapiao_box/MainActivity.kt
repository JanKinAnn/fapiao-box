package com.tyco.fapiao_box

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.util.UUID

class MainActivity : FlutterActivity() {
    private val maxSharedFileBytes = 64L * 1024 * 1024
    private val pending = mutableListOf<String>()
    private var channel: MethodChannel? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        channel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "app/share_intent")
        channel?.setMethodCallHandler { call, result ->
            when (call.method) {
                "getPendingFiles" -> {
                    val files = pending.toList()
                    pending.clear()
                    result.success(files)
                }
                "shareFileWithChooser" -> {
                    val path = call.argument<String>("path")
                    val text = call.argument<String>("text")
                    result.success(path != null && shareFileWithChooser(path, text))
                }
                else -> result.notImplemented()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
        channel?.invokeMethod("sharedFilesArrived", true)
    }

    /**
     * 使用系统分享面板，但不向 chooser 索取选择结果。
     *
     * share_plus 为了返回 ShareResult 会通过 startActivityForResult 启动
     * chooser。部分 Android/微信组合会因此把微信页面留在调用方的
     * 任务栈里，再次点击本应用图标仍会恢复微信。普通启动可保留标准
     * 系统分享体验，并让目标应用使用自己的任务栈。
     */
    private fun shareFileWithChooser(path: String, text: String?): Boolean {
        val file = File(path)
        if (!file.isFile) return false
        return try {
            val shareDir = File(cacheDir, "outbound_shares").apply { mkdirs() }
            val sharedFile = File(shareDir, file.name)
            file.copyTo(sharedFile, overwrite = true)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", sharedFile)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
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
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
        }
        for (uri in uris.take(50)) {
            val ext = guessExt(uri) ?: continue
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
                if (copied) {
                    pending.add(file.absolutePath)
                } else {
                    file.delete()
                }
            } catch (_: Exception) {
                file.delete()
            }
        }
    }

    private fun guessExt(uri: Uri): String? {
        val mime = contentResolver.getType(uri)
        val fromMime = when {
            mime == "application/pdf" -> "pdf"
            mime == "image/png" -> "png"
            mime == "image/jpeg" || mime == "image/jpg" -> "jpg"
            mime == "image/webp" -> "webp"
            mime == "image/bmp" -> "bmp"
            else -> null
        }
        if (fromMime != null) return fromMime

        // 一些邮件/文件 App 只给 content URI 标记 octet-stream，
        // 从展示文件名兜底，避免用户分享后应用毫无反应。
        val name = try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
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

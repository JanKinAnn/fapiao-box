package com.tyco.fapiao_box.data

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 应用私有文件存储：与 Flutter path_provider 的文档/支持目录保持一致。 */
class FileStore(private val context: Context) {
    // Flutter path_provider: getApplicationDocumentsDirectory() 在 Android 为
    // context.getDir("flutter", MODE_PRIVATE)（即 app_flutter/{invoices,exports,mailbox}）。
    // 旧数据要能直接沿用，必须指向同一目录。
    private val docs: File get() = context.getDir("flutter", Context.MODE_PRIVATE)
    private val support: File get() = context.filesDir
    private val invoicesDir: File get() = File(docs, "invoices").apply { mkdirs() }
    val exportDir: File get() = File(docs, "exports").apply { mkdirs() }
    private val mailDir: File get() = File(docs, "mailbox").apply { mkdirs() }

    fun importFile(srcPath: String): String {
        val src = File(srcPath)
        val ext = src.name.substringAfterLast('.', "").let { if (it.isEmpty()) "bin" else it }
        val dest = File(invoicesDir, "${UUID.randomUUID()}.$ext")
        src.copyTo(dest, overwrite = true)
        return dest.absolutePath
    }

    fun saveBytes(bytes: ByteArray, ext: String): String {
        val e = if (ext.startsWith(".")) ext else ".$ext"
        val dest = File(invoicesDir, "${UUID.randomUUID()}$e")
        dest.writeBytes(bytes)
        return dest.absolutePath
    }

    fun newMergedInvoicePath(): String = File(invoicesDir, "merged_${UUID.randomUUID()}.pdf").absolutePath
    fun newInvoicePath(ext: String): String {
        val e = if (ext.startsWith(".")) ext else ".$ext"
        return File(invoicesDir, "${UUID.randomUUID()}$e").absolutePath
    }

    fun saveMailAttachment(bytes: ByteArray, ext: String): String {
        val dest = File(mailDir, "${UUID.randomUUID()}$ext")
        dest.writeBytes(bytes)
        return dest.absolutePath
    }

    fun delete(path: String?) {
        if (path == null) return
        try { File(path).delete() } catch (_: Exception) {}
    }

    // Export cache: getApplicationSupportDirectory() == filesDir on Android, subdir export_cache
    private fun exportCacheFile(projectId: Long): File =
        File(File(support, "export_cache").apply { mkdirs() }, "project_$projectId.json")

    data class ExportCacheEntry(
        val signature: String, val path: String, val fileName: String,
        val totalAttachments: Int, val totalAmount: Double
    ) {
        val isValid: Boolean get() = signature.isNotEmpty() && path.isNotEmpty()
    }

    fun readExportCache(projectId: Long): ExportCacheEntry? {
        return try {
            val f = exportCacheFile(projectId)
            if (!f.exists()) return null
            val o = JSONObject(f.readText())
            val e = ExportCacheEntry(
                o.optString("signature"), o.optString("path"), o.optString("fileName"),
                o.optInt("totalAttachments"), o.optDouble("totalAmount", 0.0)
            )
            if (!e.isValid || !File(e.path).exists()) null else e
        } catch (_: Exception) { null }
    }

    fun writeExportCache(projectId: Long, e: ExportCacheEntry) {
        try {
            exportCacheFile(projectId).writeText(JSONObject()
                .put("signature", e.signature).put("path", e.path).put("fileName", e.fileName)
                .put("totalAttachments", e.totalAttachments).put("totalAmount", e.totalAmount).toString())
        } catch (_: Exception) {}
    }

    fun updateStateFile(): File = File(support, "update_state.json")

    companion object {
        fun isMergedInvoicePath(path: String): Boolean = File(path).name.startsWith("merged_")
        fun isImagePath(path: String): Boolean {
            val lower = path.lowercase()
            return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") ||
                lower.endsWith(".webp") || lower.endsWith(".bmp")
        }
    }
}
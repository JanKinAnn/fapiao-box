package com.tyco.fapiao_box.service

import com.tyco.fapiao_box.data.Db
import com.tyco.fapiao_box.data.FileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Date
import java.util.Properties
import java.util.zip.ZipInputStream
import javax.mail.BodyPart
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeUtility

data class MailSyncResult(val newMails: Int, val error: String? = null, val retryable: Boolean = true) {
    val ok: Boolean get() = error == null
}

/**
 * 邮箱收件服务：邮件经 Cloudflare Email Routing 进入云端（Worker → R2/D1 → 国内后端暂存，由管理员手动清理），
 * App 只经国内 HTTPS API 拉取 .eml 原文并解析，处理成功后 ack；不再直连 IMAP。
 * 本地 uid 统一取 -serverId（负数），避免与历史 IMAP 版本的正数 uid 冲突。
 */
class MailService(
    private val db: Db, private val fs: FileStore, private val pdf: PdfService, private val auth: AuthService
) {
    private val parseSession: Session by lazy { Session.getInstance(Properties()) }
    private val syncMutex = Mutex()

    suspend fun sync(): MailSyncResult = syncMutex.withLock {
        withContext(Dispatchers.IO) {
        // 更新 auth.user（收件页顶部「收票邮箱：$addr」读的就是它）；内部已吞异常，仅 sessionExpired 才 clearLocal()
        auth.refreshUser()
        if (auth.user.value == null) return@withContext MailSyncResult(0, "请先登录账号", false)
        try {
            val ids = auth.api.listMailIds()                       // 服务端升序（最近 5000 封）
            val known = db.existingMailUids()                      // mails ∪ mail_scanned
            val deleted = db.deletedMailUids()                     // mail_deleted
            val knownServerIds = known.filter { it < 0 }.map { -it }.toSet()
            val deletedServerIds = deleted.filter { it < 0 }.map { -it }.toSet()

            val targets = selectUidsToImport(ids, knownServerIds, deletedServerIds) // 最新最多 50 封
            if (targets.isEmpty()) return@withContext MailSyncResult(0)

            var newMails = 0
            val failures = mutableListOf<String>()
            for (id in targets) {
                val bytes = try {
                    auth.api.fetchMailRaw(id)
                } catch (e: AuthException) {
                    if (e.statusCode == 404) {                     // 仅 delete-on-ack 模式下被其他端 ack 删除时出现
                        db.markMailScanned(-id)
                        continue
                    }
                    throw e
                }
                try {
                    val msg = try {
                        MimeMessage(parseSession, ByteArrayInputStream(bytes))
                    } catch (_: Exception) {
                        // MIME 本身损坏无法构造：落一条可见占位记录，避免静默丢失和无限重下
                        db.insertMail(-id, "（邮件原文解析失败，请联系发件方重发）", "", Date(), emptyList())
                        null
                    }
                    if (msg != null) {
                        if (importMessage(msg, -id)) newMails++ else db.markMailScanned(-id)
                    }
                    // 默认只记录 acked_at（best-effort）；即使邮件处理失败也由管理员统一清理，不会自动删除
                    runCatching { auth.api.ackMail(id) }
                } catch (e: Exception) {
                    // DB/磁盘写入异常：不标 mail_scanned、不 ack，下一轮重新拉取重试（不静默丢信）
                    failures.add(e.message ?: e.toString())
                }
            }
            // newMails > 0 时不带 error，避免收件页把已导入的新邮件误报为「同步失败」
            if (newMails == 0 && failures.isNotEmpty()) MailSyncResult(0, "邮件处理失败: ${failures.first()}", true)
            else MailSyncResult(newMails)
        } catch (e: AuthException) {
            // 管理员强制改密期间后端对 /me/mail/* 返回 403 FORBIDDEN_MUST_CHANGE_PASSWORD：
            // 静默跳过（不提示、不让 MailSyncWorker 无限 retry），改密后下次同步自动恢复
            if (e.code == "FORBIDDEN_MUST_CHANGE_PASSWORD") return@withContext MailSyncResult(0, null, false)
            val msg = if (e.sessionExpired) "登录状态已失效，请重新登录" else "同步邮件失败：${e.message}"
            MailSyncResult(0, msg, retryable = !e.sessionExpired)
        } catch (e: NetworkUnavailableException) {
            MailSyncResult(0, "网络异常，请稍后重试", true)
        } catch (e: Exception) {
            MailSyncResult(0, e.message ?: e.toString(), true)
        }
            }
    }

    /**
     * 轻量探测服务端是否有本地尚未导入（也未被本地删除）的新邮件：
     * 仅请求一次邮件 ID 列表并与本地记录比对，不拉原文、不 ack、不刷新用户信息，供收件页前 60 秒轮询使用。
     */
    suspend fun hasNewServerMails(): Boolean = withContext(Dispatchers.IO) {
        try {
            val ids = auth.api.listMailIds()
            if (ids.isEmpty()) return@withContext false
            val knownServerIds = db.existingMailUids().filter { it < 0 }.map { -it }.toSet()
            val deletedServerIds = db.deletedMailUids().filter { it < 0 }.map { -it }.toSet()
            selectUidsToImport(ids, knownServerIds, deletedServerIds).isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    private fun importMessage(message: MimeMessage, uid: Long): Boolean {
        val subject = try { MimeUtility.decodeText(message.subject ?: "") } catch (_: Exception) { message.subject ?: "" }
        val from = try { (message.from?.firstOrNull() as? InternetAddress) } catch (_: Exception) { null }
        val sender = if (from == null) "" else "${from.personal ?: ""} <${from.address ?: ""}>"
        val bodyText = StringBuilder()
        val attachments = mutableListOf<String>()
        val originalNames = mutableListOf<String>()
        collectParts(message, bodyText, attachments, originalNames)
        val links = extractLinks(bodyText.toString(), subject)

        val kinds = mutableListOf<String>()
        val kept = mutableListOf<String>()
        val keptNames = mutableListOf<String>()
        for (i in attachments.indices) {
            val a = attachments[i]
            if (!a.lowercase().endsWith(".pdf")) { kept.add(a); keptNames.add(originalNames[i]); kinds.add("unknown"); continue }
            try {
                val text = pdf.extractText(a)
                if (InvoiceParser.isNonInvoiceDocument(text)) { fs.delete(a); continue }
                kept.add(a); keptNames.add(originalNames[i]); kinds.add(if (InvoiceParser.looksLikeDetailSheet(text)) "detail" else "invoice")
            } catch (_: Exception) { kept.add(a); keptNames.add(originalNames[i]); kinds.add("unknown") }
        }
        val finalLinks = if (links.isNotEmpty()) links else extractFallbackLinks(bodyText.toString())
        // 只有「无有效附件 + 无链接 + 连主题都没有」的纯空邮件才丢弃；其余都保留进列表
        if (kept.isEmpty() && finalLinks.isEmpty() && subject.isBlank()) {
            attachments.forEach { fs.delete(it) }
            return false
        }
        val receivedAt = try { message.receivedDate ?: message.sentDate } catch (_: Exception) { null } ?: Date()
        val mailId = db.insertMail(uid, subject, sender, receivedAt, finalLinks)
        if (mailId == null) { attachments.forEach { fs.delete(it) }; return false }
        try {
            for (i in kept.indices) db.insertMailAttachment(mailId, kept[i], kinds[i], keptNames[i])
        } catch (e: Exception) {
            attachments.forEach { fs.delete(it) }
            runCatching { db.deleteMailForRetry(mailId, uid) }
            throw e
        }
        return true
    }

    private fun collectParts(part: Part, bodyText: StringBuilder, attachments: MutableList<String>, originalNames: MutableList<String>) {
        if (attachments.size >= 50) return
        try {
            val disposition = try { part.disposition } catch (_: Exception) { null }
            val fileName = try { part.fileName?.let { MimeUtility.decodeText(it) } } catch (_: Exception) { part.fileName }
            if (part.isMimeType("multipart/*")) {
                val mp = part.content as? Multipart ?: return
                for (i in 0 until mp.count) {
                    val bp = mp.getBodyPart(i)
                    if (bp.isMimeType("multipart/*") || bp.contentType.lowercase().startsWith("multipart/")) collectParts(bp, bodyText, attachments, originalNames)
                    else handleLeaf(bp, bodyText, attachments, originalNames)
                }
            } else if (part.isMimeType("text/*") && fileName == null && disposition != Part.ATTACHMENT) {
                val t = try { part.content as? String ?: part.inputStream.bufferedReader().use { it.readText() } } catch (_: Exception) { null }
                if (!t.isNullOrEmpty()) bodyText.append(t).append("\n")
            } else if (fileName != null || disposition == Part.ATTACHMENT) {
                val bytes = try { part.inputStream.use { it.readBytes() } } catch (_: Exception) { ByteArray(0) }
                if (bytes.isNotEmpty()) expandAttachment(bytes, fileName, attachments, originalNames)
            }
        } catch (_: Exception) {}
    }

    private fun handleLeaf(bp: BodyPart, bodyText: StringBuilder, attachments: MutableList<String>, originalNames: MutableList<String>) {
        val fileName = try { bp.fileName?.let { MimeUtility.decodeText(it) } } catch (_: Exception) { bp.fileName }
        val disposition = try { bp.disposition } catch (_: Exception) { null }
        if (bp.isMimeType("multipart/*")) { collectParts(bp, bodyText, attachments, originalNames); return }
        if (bp.isMimeType("text/*") && fileName == null && disposition != Part.ATTACHMENT) {
            val t = try { bp.content as? String ?: bp.inputStream.bufferedReader().use { it.readText() } } catch (_: Exception) { null }
            if (!t.isNullOrEmpty()) bodyText.append(t).append("\n")
            return
        }
        if (fileName == null && disposition != Part.ATTACHMENT) return
        val bytes = try { bp.inputStream.use { it.readBytes() } } catch (_: Exception) { ByteArray(0) }
        if (bytes.isNotEmpty()) expandAttachment(bytes, fileName, attachments, originalNames)
    }

    private fun expandAttachment(bytes: ByteArray, name: String?, out: MutableList<String>, outNames: MutableList<String>) {
        val maxFiles = 50; val maxArchiveBytes = 32 * 1024 * 1024; val maxExpandedBytes = 128L * 1024 * 1024
        val seen = mutableSetOf<String>()
        var expandedBytes = 0L
        val imageExts = listOf(".jpg", ".jpeg", ".png", ".webp", ".bmp")

        fun add(b: ByteArray, ext: String, rawName: String?) {
            if (out.size >= maxFiles || expandedBytes + b.size > maxExpandedBytes) return
            out.add(fs.saveMailAttachment(b, ext))
            outNames.add(sanitizeOriginalName(rawName, ext))
            expandedBytes += b.size
        }
        fun isPdf(b: ByteArray) = b.size > 5 && b[0] == 0x25.toByte() && b[1] == 0x50.toByte() && b[2] == 0x44.toByte() && b[3] == 0x46.toByte()
        fun isZip(b: ByteArray) = b.size > 4 && b[0] == 0x50.toByte() && b[1] == 0x4B.toByte()

        var walk: (ByteArray, String?, Int) -> Unit = { _, _, _ -> }

        fun unzip(b: ByteArray, depth: Int) {
            if (depth > 1 || out.size >= maxFiles || b.size > maxArchiveBytes) return
            val digest = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
            if (!seen.add(digest)) return
            try {
                ZipInputStream(ByteArrayInputStream(b)).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        if (entry.isDirectory || entry.size <= 0 || entry.size > maxArchiveBytes) continue
                        if (expandedBytes + entry.size > maxExpandedBytes) return
                        val baos = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0L
                        while (true) {
                            val n = zis.read(buf); if (n < 0) break
                            total += n; if (total > maxArchiveBytes) break
                            baos.write(buf, 0, n)
                        }
                        if (baos.size() == 0 || total > maxArchiveBytes) continue
                        walk(baos.toByteArray(), entry.name, depth + 1)
                        if (out.size >= maxFiles) return
                    }
                }
            } catch (_: Exception) {}
        }

        walk = wlk@{ b, n, depth ->
            if (out.size >= maxFiles) return@wlk
            val lower = (n ?: "").lowercase()
            val ext = if (lower.contains('.')) "." + lower.substringAfterLast('.') else ""
            // OFD 电子发票本质是 ZIP 容器：必须先按扩展名原样保留，避免落到下方 isZip 被当 ZIP 解开
            if (ext == ".ofd") { add(b, ".ofd", n); return@wlk }
            val isDecor = ext in imageExts && (Regex("""^[a-z0-9]+@[a-z0-9.]+\.(png|jpe?g)${'$'}""").matches(lower) || b.size < 8 * 1024)
            if (isDecor) return@wlk
            if (ext == ".pdf" || ext in imageExts) { add(b, ext, n); return@wlk }
            if (ext == ".zip") { unzip(b, depth); return@wlk }
            when {
                isPdf(b) -> add(b, ".pdf", n)
                isZip(b) -> unzip(b, depth)
                b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> add(b, ".jpg", n)
                b.size > 8 && b[0] == 0x89.toByte() && b[1] == 0x50.toByte() && b[2] == 0x4E.toByte() && b[3] == 0x47.toByte() -> add(b, ".png", n)
            }
        }
        walk(bytes, name, 0)
    }

    private fun extractLinks(text: String, subject: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val head = subject + text.take(500)
        if (!Regex("""发票|电子客票|购票|行程|invoice|fapiao|dzfp""", RegexOption.IGNORE_CASE).containsMatchIn(head)) return emptyList()
        val urls = mutableListOf<String>()
        for (m in Regex("""https?://[^\s"<>'（）】]+""").findAll(text)) {
            val u = m.value.replace(Regex("""[.,;（）】]+${'$'}"""), "")
            val lower = u.lowercase()
            if (Regex("""\.(png|jpe?g|gif|webp)($|\?)""").containsMatchIn(lower)) continue
            if (lower.contains("cloudses.com") || lower.contains("aliyuncs.com")) continue
            if (u in urls) continue
            urls.add(u)
            if (urls.size >= 3) break
        }
        return urls
    }

    /** 兜底：未命中发票关键词也无附件时，仍保留正文中的 URL（不限关键词、不排除 OSS，最多 5 条），避免漏掉通知类发票邮件。 */
    private fun extractFallbackLinks(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val urls = mutableListOf<String>()
        for (m in Regex("""https?://[^\s"<>'（）】]+""").findAll(text)) {
            val u = m.value.replace(Regex("""[.,;（）】]+${'$'}"""), "")
            if (u in urls) continue
            urls.add(u)
            if (urls.size >= 5) break
        }
        return urls
    }

    companion object {
        const val AUTO_SYNC_INTERVAL_MS = 5 * 60 * 1000L
        fun shouldAutoSyncMail(lastAt: Long, now: Long, intervalMs: Long = AUTO_SYNC_INTERVAL_MS): Boolean =
            lastAt <= 0L || now - lastAt >= intervalMs

        /**
         * 清洗附件原始文件名（仅用于展示/记录元数据，磁盘仍存 UUID 文件）：
         * 去掉路径目录部分、控制字符、首尾点与空白，过长截断保留扩展名；为空给默认名。
         */
        fun sanitizeOriginalName(rawName: String?, ext: String): String {
            val cleanExt = ext.trim().let { if (it.isNotEmpty() && !it.startsWith('.')) ".$it" else it }.lowercase()
            var base = (rawName ?: "").replace('\\', '/').substringAfterLast('/')
            base = base.map { c -> if (c.code < 32 || c.code == 127) '_' else c }.joinToString("")
            base = base.trim().trim('.').trim()
            if (base.isEmpty()) base = "附件"
            if (cleanExt.isNotEmpty() && !base.lowercase().endsWith(cleanExt)) {
                val dotIdx = base.lastIndexOf('.')
                val tail = if (dotIdx >= 0) base.substring(dotIdx + 1) else ""
                if (dotIdx < 0 || tail.length > 10 || !tail.all { it.isLetterOrDigit() }) base += cleanExt
            }
            if (base.length > 180) {
                val keepExt = if (cleanExt.isNotEmpty() && base.lowercase().endsWith(cleanExt)) cleanExt else ""
                val stemLen = (180 - keepExt.length).coerceAtLeast(1)
                base = base.substring(0, stemLen).trimEnd('.', ' ') + keepExt
            }
            return base
        }

        fun selectUidsToImport(allUids: List<Long>, importedUids: Set<Long>, deletedUids: Set<Long> = emptySet()): List<Long> {
            val missing = allUids.filter { it !in importedUids && it !in deletedUids }.sorted()
            if (missing.isEmpty()) return emptyList()
            return if (missing.size > 50) missing.subList(missing.size - 50, missing.size) else missing
        }
    }
}
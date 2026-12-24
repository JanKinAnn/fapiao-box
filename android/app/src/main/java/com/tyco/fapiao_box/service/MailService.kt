package com.tyco.fapiao_box.service

import com.tyco.fapiao_box.data.Db
import com.tyco.fapiao_box.data.FileStore
import com.tyco.fapiao_box.model.MailboxConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Date
import java.util.Properties
import java.util.zip.ZipInputStream
import javax.mail.BodyPart
import javax.mail.Folder
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeUtility

data class MailSyncResult(val newMails: Int, val error: String? = null, val retryable: Boolean = true) {
    val ok: Boolean get() = error == null
}

/** 邮箱收发件服务（IMAP，服务端下发凭据；每批最多 50 封，UID 升序处理）。 */
class MailService(
    private val db: Db, private val fs: FileStore, private val pdf: PdfService, private val auth: AuthService
) {
    data class Endpoint(val host: String, val port: Int, val ssl: Boolean, val username: String, val password: String)

    private suspend fun resolveEndpoint(): Endpoint? {
        var user = auth.user.value ?: return null
        val fresh = auth.refreshUser()
        if (fresh != null) user = fresh
        val mb: MailboxConfig = user.mailAccount.mailbox ?: return null
        if (!mb.isReady) return null
        return Endpoint(mb.imapHost!!, mb.imapPort ?: 993, mb.imapSsl, mb.username!!, mb.password!!)
    }

    suspend fun sync(): MailSyncResult = withContext(Dispatchers.IO) {
        val user = auth.user.value ?: return@withContext MailSyncResult(0, "请先登录账号", false)
        val endpoint = resolveEndpoint() ?: run {
            val status = auth.user.value?.mailAccount?.mailbox?.status
            val msg = when (status) {
                "pending" -> "邮箱正在开通中，请稍后重试"
                "error" -> "邮箱服务开通失败，请联系管理员"
                else -> "邮箱服务尚未开通"
            }
            return@withContext MailSyncResult(0, msg, false)
        }
        var store: javax.mail.Store? = null
        try {
            val props = Properties().apply {
                put("mail.store.protocol", if (endpoint.ssl) "imaps" else "imap")
                put("mail.imaps.host", endpoint.host); put("mail.imaps.port", endpoint.port.toString())
                put("mail.imap.host", endpoint.host); put("mail.imap.port", endpoint.port.toString())
                put("mail.imaps.connectiontimeout", "15000"); put("mail.imaps.timeout", "20000")
                put("mail.imap.connectiontimeout", "15000"); put("mail.imap.timeout", "20000")
                put("mail.imaps.ssl.trust", "*"); put("mail.imap.ssl.trust", "*")
            }
            val session = Session.getInstance(props)
            var lastError: Exception? = null
            var connected = false
            for (attempt in 0 until 3) {
                try {
                    val s = session.getStore(if (endpoint.ssl) "imaps" else "imap")
                    s.connect(endpoint.host, endpoint.port, endpoint.username, endpoint.password)
                    store = s; connected = true; break
                } catch (e: javax.mail.AuthenticationFailedException) {
                    lastError = e
                    break
                } catch (e: Exception) {
                    lastError = e
                    if (attempt < 2) Thread.sleep(600L * (attempt + 1))
                }
            }
            if (!connected) {
                val authFailed = lastError is javax.mail.AuthenticationFailedException
                val msg = if (authFailed) "邮箱密码验证失败，请刷新账号状态或重新登录后重试"
                    else "连接邮箱失败：${lastError?.message ?: lastError}"
                return@withContext MailSyncResult(0, msg, !authFailed)
            }

            val inbox = store!!.getFolder("INBOX")
            inbox.open(Folder.READ_ONLY)
            try {
                val msgs = inbox.messages
                val uidFolder = inbox as? javax.mail.UIDFolder
                val allUids = if (uidFolder == null) emptyList() else msgs.mapNotNull { runCatching { uidFolder.getUID(it) }.getOrNull() }
                val imported = db.existingMailUids()
                val deleted = db.deletedMailUids()
                val targets = selectUidsToImport(allUids, imported, deleted)
                if (targets.isEmpty()) return@withContext MailSyncResult(0)
                var newMails = 0
                val failures = mutableListOf<String>()
                for (uid in targets) {
                    try {
                        val msg = (inbox as? javax.mail.UIDFolder)?.getMessageByUID(uid)
                        if (msg == null) { db.markMailScanned(uid); continue }
                        if (importMessage(msg as MimeMessage, uid)) newMails++ else db.markMailScanned(uid)
                    } catch (e: Exception) {
                        failures.add(e.message ?: e.toString())
                    }
                }
                if (newMails == 0 && failures.isNotEmpty()) MailSyncResult(0, "邮件处理失败: ${failures.first()}")
                else MailSyncResult(newMails)
            } finally {
                try { inbox.close(false) } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            MailSyncResult(0, e.message ?: e.toString())
        } finally {
            try { store?.close() } catch (_: Exception) {}
        }
    }

    private fun importMessage(message: MimeMessage, uid: Long): Boolean {
        val subject = try { MimeUtility.decodeText(message.subject ?: "") } catch (_: Exception) { message.subject ?: "" }
        val from = try { (message.from?.firstOrNull() as? InternetAddress) } catch (_: Exception) { null }
        val sender = if (from == null) "" else "${from.personal ?: ""} <${from.address ?: ""}>"
        val bodyText = StringBuilder()
        val attachments = mutableListOf<String>()
        collectParts(message, bodyText, attachments)
        val links = if (attachments.size >= 50) extractLinks(bodyText.toString(), subject) else extractLinks(bodyText.toString(), subject)

        val kinds = mutableListOf<String>()
        val kept = mutableListOf<String>()
        for (a in attachments) {
            if (!a.lowercase().endsWith(".pdf")) { kept.add(a); kinds.add("unknown"); continue }
            try {
                val text = pdf.extractText(a)
                if (InvoiceParser.isNonInvoiceDocument(text)) { fs.delete(a); continue }
                kept.add(a); kinds.add(if (InvoiceParser.looksLikeDetailSheet(text)) "detail" else "invoice")
            } catch (_: Exception) { kept.add(a); kinds.add("unknown") }
        }
        if (kept.isEmpty() && links.isEmpty()) return false
        val receivedAt = try { message.receivedDate ?: message.sentDate } catch (_: Exception) { null } ?: Date()
        val mailId = db.insertMail(uid, subject, sender, receivedAt, links)
        if (mailId == null) { kept.forEach { fs.delete(it) }; return false }
        try {
            for (i in kept.indices) db.insertMailAttachment(mailId, kept[i], kinds[i])
        } catch (e: Exception) {
            db.deleteMail(mailId); kept.forEach { fs.delete(it) }; throw e
        }
        return true
    }

    private fun collectParts(part: Part, bodyText: StringBuilder, attachments: MutableList<String>) {
        if (attachments.size >= 50) return
        try {
            val disposition = try { part.disposition } catch (_: Exception) { null }
            val fileName = try { part.fileName?.let { MimeUtility.decodeText(it) } } catch (_: Exception) { part.fileName }
            if (part.isMimeType("multipart/*")) {
                val mp = part.content as? Multipart ?: return
                for (i in 0 until mp.count) {
                    val bp = mp.getBodyPart(i)
                    if (bp.isMimeType("multipart/*") || bp.contentType.lowercase().startsWith("multipart/")) collectParts(bp, bodyText, attachments)
                    else handleLeaf(bp, bodyText, attachments)
                }
            } else if (part.isMimeType("text/*") && fileName == null && disposition != Part.ATTACHMENT) {
                val t = try { part.content as? String ?: part.inputStream.bufferedReader().use { it.readText() } } catch (_: Exception) { null }
                if (!t.isNullOrEmpty()) bodyText.append(t).append("\n")
            } else if (fileName != null || disposition == Part.ATTACHMENT) {
                val bytes = try { part.inputStream.use { it.readBytes() } } catch (_: Exception) { ByteArray(0) }
                if (bytes.isNotEmpty()) expandAttachment(bytes, fileName, attachments)
            }
        } catch (_: Exception) {}
    }

    private fun handleLeaf(bp: BodyPart, bodyText: StringBuilder, attachments: MutableList<String>) {
        val fileName = try { bp.fileName?.let { MimeUtility.decodeText(it) } } catch (_: Exception) { bp.fileName }
        val disposition = try { bp.disposition } catch (_: Exception) { null }
        if (bp.isMimeType("multipart/*")) { collectParts(bp, bodyText, attachments); return }
        if (bp.isMimeType("text/*") && fileName == null && disposition != Part.ATTACHMENT) {
            val t = try { bp.content as? String ?: bp.inputStream.bufferedReader().use { it.readText() } } catch (_: Exception) { null }
            if (!t.isNullOrEmpty()) bodyText.append(t).append("\n")
            return
        }
        if (fileName == null && disposition != Part.ATTACHMENT) return
        val bytes = try { bp.inputStream.use { it.readBytes() } } catch (_: Exception) { ByteArray(0) }
        if (bytes.isNotEmpty()) expandAttachment(bytes, fileName, attachments)
    }

    private fun expandAttachment(bytes: ByteArray, name: String?, out: MutableList<String>) {
        val maxFiles = 50; val maxArchiveBytes = 32 * 1024 * 1024; val maxExpandedBytes = 128L * 1024 * 1024
        val seen = mutableSetOf<String>()
        var expandedBytes = 0L
        val imageExts = listOf(".jpg", ".jpeg", ".png", ".webp", ".bmp")

        fun add(b: ByteArray, ext: String) {
            if (out.size >= maxFiles || expandedBytes + b.size > maxExpandedBytes) return
            out.add(fs.saveMailAttachment(b, ext)); expandedBytes += b.size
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
            val isDecor = ext in imageExts && (Regex("""^[a-z0-9]+@[a-z0-9.]+\.(png|jpe?g)${'$'}""").matches(lower) || b.size < 8 * 1024)
            if (isDecor) return@wlk
            if (ext == ".pdf" || ext in imageExts) { add(b, ext); return@wlk }
            if (ext == ".zip") { unzip(b, depth); return@wlk }
            when {
                isPdf(b) -> add(b, ".pdf")
                isZip(b) -> unzip(b, depth)
                b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> add(b, ".jpg")
                b.size > 8 && b[0] == 0x89.toByte() && b[1] == 0x50.toByte() && b[2] == 0x4E.toByte() && b[3] == 0x47.toByte() -> add(b, ".png")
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

    companion object {
        fun selectUidsToImport(allUids: List<Long>, importedUids: Set<Long>, deletedUids: Set<Long> = emptySet()): List<Long> {
            val missing = allUids.filter { it !in importedUids && it !in deletedUids }.sorted()
            if (missing.isEmpty()) return emptyList()
            return if (missing.size > 50) missing.subList(missing.size - 50, missing.size) else missing
        }
    }
}
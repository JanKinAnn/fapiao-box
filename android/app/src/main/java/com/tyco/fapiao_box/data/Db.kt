package com.tyco.fapiao_box.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.tyco.fapiao_box.model.*
import java.util.Date

/** SQLite 数据访问（v13：mail_attachments 增加附件原始文件名 original_name）。 */
class Db(context: Context, databaseName: String = "trip_expense.db") : SQLiteOpenHelper(context, databaseName, null, 13) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.execSQL("PRAGMA foreign_keys = ON")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE projects (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, purpose TEXT, start_date TEXT NOT NULL, end_date TEXT, type TEXT NOT NULL DEFAULT 'business', reimbursed INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL)")
        db.execSQL("CREATE TABLE expenses (id INTEGER PRIMARY KEY AUTOINCREMENT, project_id INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE, category TEXT NOT NULL, title TEXT NOT NULL, amount REAL NOT NULL, date TEXT NOT NULL, invoice_date TEXT, vendor TEXT, type TEXT NOT NULL, file_paths TEXT NOT NULL DEFAULT '', payment_no TEXT, payment_nos TEXT NOT NULL DEFAULT '', payment_amounts TEXT NOT NULL DEFAULT '', source_file_paths TEXT NOT NULL DEFAULT '', date_from TEXT, date_to TEXT, from_station TEXT, to_station TEXT, notes TEXT)")
        db.execSQL("CREATE TABLE mails (id INTEGER PRIMARY KEY AUTOINCREMENT, uid INTEGER NOT NULL, subject TEXT, sender TEXT, received_at TEXT, imported INTEGER NOT NULL DEFAULT 0, links TEXT, UNIQUE(uid))")
        db.execSQL("CREATE TABLE mail_attachments (id INTEGER PRIMARY KEY AUTOINCREMENT, mail_id INTEGER NOT NULL REFERENCES mails(id) ON DELETE CASCADE, path TEXT NOT NULL, kind TEXT NOT NULL DEFAULT 'unknown', original_name TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE TABLE mail_deleted (uid INTEGER PRIMARY KEY)")
        db.execSQL("CREATE TABLE mail_scanned (uid INTEGER PRIMARY KEY)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE expenses ADD COLUMN payment_no TEXT")
            db.execSQL("ALTER TABLE expenses ADD COLUMN check_in TEXT")
            db.execSQL("ALTER TABLE expenses ADD COLUMN check_out TEXT")
            db.execSQL("ALTER TABLE expenses ADD COLUMN from_station TEXT")
            db.execSQL("ALTER TABLE expenses ADD COLUMN to_station TEXT")
        }
        if (oldVersion < 3) {
            val names = columns(db, "expenses")
            if ("date_from" !in names) db.execSQL("ALTER TABLE expenses ADD COLUMN date_from TEXT")
            if ("check_in" in names) db.execSQL("UPDATE expenses SET date_from = check_in WHERE date_from IS NULL")
            if ("date_to" !in names) db.execSQL("ALTER TABLE expenses ADD COLUMN date_to TEXT")
            if ("check_out" in names) db.execSQL("UPDATE expenses SET date_to = check_out WHERE date_to IS NULL")
            if ("notes" !in names) db.execSQL("ALTER TABLE expenses ADD COLUMN notes TEXT")
            db.execSQL("CREATE TABLE IF NOT EXISTS mails (id INTEGER PRIMARY KEY AUTOINCREMENT, uid INTEGER NOT NULL, subject TEXT, sender TEXT, received_at TEXT, imported INTEGER NOT NULL DEFAULT 0, UNIQUE(uid))")
            db.execSQL("CREATE TABLE IF NOT EXISTS mail_attachments (id INTEGER PRIMARY KEY AUTOINCREMENT, mail_id INTEGER NOT NULL REFERENCES mails(id) ON DELETE CASCADE, path TEXT NOT NULL, kind TEXT NOT NULL DEFAULT 'unknown')")
        }
        if (oldVersion < 4) {
            val names = columns(db, "expenses")
            if ("payment_nos" !in names) {
                db.execSQL("ALTER TABLE expenses ADD COLUMN payment_nos TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE expenses SET payment_nos = payment_no WHERE payment_no IS NOT NULL AND payment_no != ''")
            }
        }
        if (oldVersion < 5) {
            if ("links" !in columns(db, "mails")) db.execSQL("ALTER TABLE mails ADD COLUMN links TEXT")
        }
        if (oldVersion < 6) db.execSQL("CREATE TABLE IF NOT EXISTS mail_deleted (uid INTEGER PRIMARY KEY)")
        if (oldVersion < 7) db.execSQL("CREATE TABLE IF NOT EXISTS mail_scanned (uid INTEGER PRIMARY KEY)")
        if (oldVersion < 8) {
            if (tableExists(db, "trips") && "reimbursed" !in columns(db, "trips")) {
                db.execSQL("ALTER TABLE trips ADD COLUMN reimbursed INTEGER NOT NULL DEFAULT 0")
            }
        }
        if (oldVersion < 9) migrateV9(db)
        if (oldVersion < 10) db.execSQL("ALTER TABLE expenses ADD COLUMN source_file_paths TEXT NOT NULL DEFAULT ''")
        if (oldVersion < 11) db.execSQL("ALTER TABLE expenses ADD COLUMN payment_amounts TEXT NOT NULL DEFAULT ''")
        if (oldVersion < 12) {
            if ("invoice_date" !in columns(db, "expenses")) {
                // 旧记录的 date 对已解析票据是乘车/离店日而非真实开票日期，不能回填，统一留空。
                db.execSQL("ALTER TABLE expenses ADD COLUMN invoice_date TEXT")
            }
            // 早期版本可能给日常项目生成过差旅补助，升级时清理。
            db.execSQL("DELETE FROM expenses WHERE category='allowance' AND project_id IN (SELECT id FROM projects WHERE type='daily')")
        }
        if (oldVersion < 13) {
            if (tableExists(db, "mail_attachments") && "original_name" !in columns(db, "mail_attachments")) {
                db.execSQL("ALTER TABLE mail_attachments ADD COLUMN original_name TEXT NOT NULL DEFAULT ''")
            }
        }
    }

    private fun tableExists(db: SQLiteDatabase, name: String): Boolean {
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name)).use { return it.moveToFirst() }
    }

    private fun columns(db: SQLiteDatabase, table: String): Set<String> {
        val set = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) set.add(c.getString(c.getColumnIndexOrThrow("name"))) }
        return set
    }

    private fun migrateV9(db: SQLiteDatabase) {
        if (tableExists(db, "trips")) db.execSQL("ALTER TABLE trips RENAME TO projects")
        if ("trip_id" in columns(db, "expenses")) db.execSQL("ALTER TABLE expenses RENAME COLUMN trip_id TO project_id")
        if (tableExists(db, "projects") && "type" !in columns(db, "projects")) {
            db.execSQL("ALTER TABLE projects ADD COLUMN type TEXT NOT NULL DEFAULT 'business'")
        }
        if (tableExists(db, "mail_attachments")) db.execSQL("UPDATE mail_attachments SET kind='detail' WHERE kind='itinerary'")
    }

    // ---------- Project ----------

    fun insertProject(p: Project): Long {
        val v = ContentValues().apply {
            put("title", p.title); put("purpose", p.purpose)
            put("start_date", dayString(p.startDate)); put("end_date", p.endDate?.let { dayString(it) })
            put("type", p.type.name); put("reimbursed", if (p.reimbursed) 1 else 0)
            put("created_at", isoDate(p.createdAt))
        }
        return writableDatabase.insert("projects", null, v)
    }

    fun updateProject(p: Project) {
        val v = ContentValues().apply {
            put("title", p.title); put("purpose", p.purpose)
            put("start_date", dayString(p.startDate)); put("end_date", p.endDate?.let { dayString(it) })
            put("type", p.type.name); put("reimbursed", if (p.reimbursed) 1 else 0)
            put("created_at", isoDate(p.createdAt))
        }
        writableDatabase.update("projects", v, "id = ?", arrayOf(p.id.toString()))
    }

    fun deleteProject(id: Long) {
        writableDatabase.delete("projects", "id = ?", arrayOf(id.toString()))
    }

    data class ProjectSummary(val project: Project, val total: Double, val count: Int)

    fun listProjects(): List<ProjectSummary> {
        val out = mutableListOf<ProjectSummary>()
        writableDatabase.rawQuery("SELECT t.*, COALESCE(SUM(e.amount), 0) AS total, COUNT(CASE WHEN e.category != 'allowance' THEN e.id END) AS cnt FROM projects t LEFT JOIN expenses e ON e.project_id = t.id GROUP BY t.id ORDER BY t.start_date DESC, t.id DESC", null).use { c ->
            while (c.moveToNext()) out.add(ProjectSummary(projectFromCursor(c), c.getDouble(c.getColumnIndexOrThrow("total")), c.getInt(c.getColumnIndexOrThrow("cnt"))))
        }
        return out
    }

    fun getProject(id: Long): Project? {
        readableDatabase.query("projects", null, "id = ?", arrayOf(id.toString()), null, null, null).use { c ->
            return if (c.moveToFirst()) projectFromCursor(c) else null
        }
    }

    fun setProjectReimbursed(id: Long, reimbursed: Boolean) {
        writableDatabase.update("projects", ContentValues().apply { put("reimbursed", if (reimbursed) 1 else 0) }, "id = ?", arrayOf(id.toString()))
    }

    // ---------- Expense ----------

    fun insertExpense(e: Expense): Long {
        val id = writableDatabase.insert("expenses", null, expenseValues(e))
        if (id > 0) refreshAllowance(e.projectId)
        return id
    }

    fun updateExpense(e: Expense) {
        val oldProjectId = getExpense(e.id ?: -1)?.projectId
        writableDatabase.update("expenses", expenseValues(e), "id = ?", arrayOf(e.id.toString()))
        refreshAllowance(e.projectId)
        if (oldProjectId != null && oldProjectId != e.projectId) refreshAllowance(oldProjectId)
    }

    fun deleteExpense(id: Long) {
        val projectId = getExpense(id)?.projectId
        writableDatabase.delete("expenses", "id = ?", arrayOf(id.toString()))
        if (projectId != null) refreshAllowance(projectId)
    }

    /** 差旅补助只属于出差项目；车票/机票/住宿变化后自动重算金额与出差区间。 */
    private fun refreshAllowance(projectId: Long) {
        val project = getProject(projectId) ?: return
        if (project.type != ProjectType.business) return
        val list = listExpenses(projectId)
        val allowance = list.firstOrNull { it.category == ExpenseCategory.allowance } ?: return
        val result = AllowanceCalculator.compute(list, AllowanceCalculator.configFrom(allowance))
        val v = ContentValues().apply {
            put("amount", result.amount)
            put("date", dayString(result.tripEnd ?: allowance.date))
            put("date_from", result.tripStart?.let { dayString(it) })
            put("date_to", result.tripEnd?.let { dayString(it) })
        }
        // 直接 update，不经过 updateExpense，避免递归触发 refreshAllowance。
        writableDatabase.update("expenses", v, "id = ?", arrayOf(allowance.id.toString()))
    }

    /** 升级旧记录时仅补充开票日期：不覆盖已有值，不改其它列，也不触发补助刷新。 */
    fun backfillInvoiceDate(id: Long, date: Date): Boolean {
        val v = ContentValues().apply { put("invoice_date", dayString(date)) }
        return writableDatabase.update("expenses", v, "id = ? AND invoice_date IS NULL", arrayOf(id.toString())) > 0
    }

    fun listExpenses(projectId: Long): List<Expense> {
        val out = mutableListOf<Expense>()
        readableDatabase.rawQuery(
            "SELECT * FROM expenses WHERE project_id = ? ORDER BY " +
                "CASE WHEN category IN ('hotel','ticket','flight','taxi') AND date_from IS NOT NULL THEN date_from " +
                "ELSE COALESCE(invoice_date, date) END ASC, id ASC",
            arrayOf(projectId.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(expenseFromCursor(c))
        }
        return out
    }

    fun getExpense(id: Long): Expense? {
        readableDatabase.query("expenses", null, "id = ?", arrayOf(id.toString()), null, null, null).use { c ->
            return if (c.moveToFirst()) expenseFromCursor(c) else null
        }
    }

    /** 按年份与类型汇总未报销金额（口径与 yearTotal 完全一致）。 */
    fun unreimbursedByYearAndType(): List<Triple<String, String, Double>> {
        val out = mutableListOf<Triple<String, String, Double>>()
        readableDatabase.rawQuery(
            "SELECT substr(t.start_date, 1, 4) AS yr, t.type AS tp, COALESCE(SUM(e.amount), 0) AS total FROM expenses e JOIN projects t ON t.id = e.project_id WHERE t.reimbursed = 0 AND NOT (t.type = 'daily' AND e.category = 'allowance') GROUP BY yr, tp",
            null
        ).use { c ->
            while (c.moveToNext()) out.add(Triple(c.getString(0) ?: "", c.getString(1) ?: "", c.getDouble(2)))
        }
        return out
    }

    /** 年度未报销合计：按项目起始日期归属年份，已报销项目不计入。 */
    fun yearTotal(year: Int): Double {
        readableDatabase.rawQuery("SELECT COALESCE(SUM(e.amount), 0) AS total FROM expenses e JOIN projects t ON t.id = e.project_id WHERE t.start_date LIKE ? AND t.reimbursed = 0 AND NOT (t.type = 'daily' AND e.category = 'allowance')", arrayOf("$year%")).use { c ->
            return if (c.moveToFirst()) c.getDouble(0) else 0.0
        }
    }

    private fun expenseValues(e: Expense): ContentValues = ContentValues().apply {
        if (e.id != null) put("id", e.id)
        put("project_id", e.projectId); put("category", e.category.name); put("title", e.title)
        put("amount", e.amount); put("date", dayString(e.date)); put("invoice_date", e.invoiceDate?.let { dayString(it) }); put("vendor", e.vendor)
        put("type", e.type.name); put("file_paths", e.filePaths.joinToString("\n"))
        put("source_file_paths", e.sourceFilePaths.joinToString("\n"))
        put("payment_no", e.paymentNos.firstOrNull { it.isNotBlank() } ?: e.paymentNo)
        put("payment_nos", e.paymentNos.joinToString("\n"))
        put("payment_amounts", e.paymentAmounts.joinToString("\n") { it?.toString() ?: "" })
        put("date_from", e.dateFrom?.let { dayString(it) }); put("date_to", e.dateTo?.let { dayString(it) })
        put("from_station", e.fromStation); put("to_station", e.toStation); put("notes", e.notes)
    }

    private fun str(c: Cursor, name: String): String? {
        val i = c.getColumnIndex(name)
        return if (i < 0 || c.isNull(i)) null else c.getString(i)
    }

    private fun projectFromCursor(c: Cursor): Project = Project(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        title = c.getString(c.getColumnIndexOrThrow("title")),
        purpose = str(c, "purpose"),
        startDate = parseDay(c.getString(c.getColumnIndexOrThrow("start_date"))) ?: Date(),
        endDate = parseDay(str(c, "end_date")),
        type = ProjectType.fromName(str(c, "type")),
        reimbursed = (c.getColumnIndex("reimbursed").let { if (it < 0 || c.isNull(it)) 0 else c.getInt(it) }) == 1,
        createdAt = parseIsoDate(str(c, "created_at")) ?: Date()
    )

    private fun expenseFromCursor(c: Cursor): Expense {
        val id = c.getLong(c.getColumnIndexOrThrow("id"))
        val legacy = str(c, "payment_no")?.takeIf { it.isNotBlank() }
        val rawNos = str(c, "payment_nos") ?: ""
        val parsedNos = if (rawNos.isEmpty()) emptyList() else rawNos.split("\n").map { it.trim() }
        val rawAmounts = str(c, "payment_amounts") ?: ""
        val amounts = if (rawAmounts.trim().isEmpty()) emptyList() else rawAmounts.split("\n").map { it.trim().toDoubleOrNull() }
        // 保留空单号占位（仅金额凭证）：按 amount 行数补齐空串，避免与金额错位；旧数据回退 payment_no
        val nos: List<String> = when {
            parsedNos.isNotEmpty() -> if (parsedNos.size >= amounts.size) parsedNos else parsedNos + List(amounts.size - parsedNos.size) { "" }
            amounts.isNotEmpty() && legacy == null -> List(amounts.size) { "" }
            legacy != null -> listOf(legacy)
            else -> emptyList()
        }
        return Expense(
            id = id,
            projectId = c.getLong(c.getColumnIndexOrThrow("project_id")),
            category = ExpenseCategory.fromName(str(c, "category")),
            title = c.getString(c.getColumnIndexOrThrow("title")),
            amount = c.getDouble(c.getColumnIndexOrThrow("amount")),
            date = parseDay(c.getString(c.getColumnIndexOrThrow("date"))) ?: Date(),
            invoiceDate = parseDay(str(c, "invoice_date")),
            vendor = str(c, "vendor"),
            type = ExpenseType.fromName(str(c, "type")),
            filePaths = (str(c, "file_paths") ?: "").split("\n").filter { it.isNotEmpty() },
            sourceFilePaths = (str(c, "source_file_paths") ?: "").split("\n").filter { it.isNotEmpty() },
            paymentNo = legacy,
            paymentNos = nos,
            paymentAmounts = amounts,
            dateFrom = parseDay(str(c, "date_from")),
            dateTo = parseDay(str(c, "date_to")),
            fromStation = str(c, "from_station"),
            toStation = str(c, "to_station"),
            notes = str(c, "notes")
        )
    }

    // ---------- Mail ----------

    fun insertMail(uid: Long, subject: String, sender: String, receivedAt: Date, links: List<String>?): Long? {
        val db = writableDatabase
        db.query("mails", arrayOf("id"), "uid = ?", arrayOf(uid.toString()), null, null, null).use { c ->
            if (c.moveToFirst()) return null
        }
        val v = ContentValues().apply {
            put("uid", uid); put("subject", subject); put("sender", sender)
            put("received_at", isoDate(receivedAt))
            if (!links.isNullOrEmpty()) put("links", links.joinToString("\n"))
        }
        return db.insert("mails", null, v)
    }

    fun mailLinks(mailId: Long): List<String> {
        readableDatabase.query("mails", arrayOf("links"), "id = ?", arrayOf(mailId.toString()), null, null, null).use { c ->
            if (!c.moveToFirst() || c.isNull(0)) return emptyList()
            return (c.getString(0) ?: "").split("\n").filter { it.trim().isNotEmpty() }
        }
    }

    fun insertMailAttachment(mailId: Long, path: String, kind: String, originalName: String = "") {
        writableDatabase.insert("mail_attachments", null, ContentValues().apply {
            put("mail_id", mailId); put("path", path); put("kind", kind); put("original_name", originalName)
        })
    }

    fun existingMailUids(): Set<Long> {
        val set = mutableSetOf<Long>()
        writableDatabase.rawQuery("SELECT uid FROM mails UNION SELECT uid FROM mail_scanned", null).use { c ->
            while (c.moveToNext()) set.add(c.getLong(0))
        }
        return set
    }

    fun markMailScanned(uid: Long) {
        writableDatabase.insertWithOnConflict("mail_scanned", null, ContentValues().apply { put("uid", uid) }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    data class MailRow(val id: Long, val uid: Long, val subject: String?, val sender: String?, val receivedAt: String?, val imported: Boolean, val links: String?, val attCount: Int, val detailCount: Int)

    fun listMails(): List<MailRow> {
        val out = mutableListOf<MailRow>()
        writableDatabase.rawQuery("SELECT m.*, COUNT(a.id) AS att_count, (SELECT COUNT(*) FROM mail_attachments a2 WHERE a2.mail_id = m.id AND a2.kind = 'detail') AS itin_count FROM mails m LEFT JOIN mail_attachments a ON a.mail_id = m.id GROUP BY m.id ORDER BY m.received_at DESC", null).use { c ->
            while (c.moveToNext()) out.add(MailRow(
                id = c.getLong(c.getColumnIndexOrThrow("id")), uid = c.getLong(c.getColumnIndexOrThrow("uid")),
                subject = str(c, "subject"), sender = str(c, "sender"), receivedAt = str(c, "received_at"),
                imported = c.getInt(c.getColumnIndexOrThrow("imported")) == 1, links = str(c, "links"),
                attCount = c.getInt(c.getColumnIndexOrThrow("att_count")), detailCount = c.getInt(c.getColumnIndexOrThrow("itin_count"))
            ))
        }
        return out
    }

    data class MailAttachment(val id: Long, val mailId: Long, val path: String, val kind: String, val originalName: String = "")

    fun mailAttachments(mailId: Long): List<MailAttachment> {
        val out = mutableListOf<MailAttachment>()
        writableDatabase.query("mail_attachments", null, "mail_id = ?", arrayOf(mailId.toString()), null, null, "id ASC").use { c ->
            while (c.moveToNext()) out.add(MailAttachment(c.getLong(c.getColumnIndexOrThrow("id")), c.getLong(c.getColumnIndexOrThrow("mail_id")), c.getString(c.getColumnIndexOrThrow("path")), c.getString(c.getColumnIndexOrThrow("kind")), str(c, "original_name") ?: ""))
        }
        return out
    }

    fun markMailImported(mailId: Long) {
        writableDatabase.update("mails", ContentValues().apply { put("imported", 1) }, "id = ?", arrayOf(mailId.toString()))
    }

    fun deleteMail(mailId: Long) {
        val db = writableDatabase
        db.query("mails", arrayOf("uid"), "id = ?", arrayOf(mailId.toString()), null, null, null).use { c ->
            if (c.moveToFirst()) {
                db.insertWithOnConflict("mail_deleted", null, ContentValues().apply { put("uid", c.getLong(0)) }, SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
        db.delete("mails", "id = ?", arrayOf(mailId.toString()))
    }

    /** 内部导入失败回滚专用：清理半成品，不写入 mail_deleted，避免后续同步永久跳过该邮件 */
    fun deleteMailForRetry(mailId: Long, uid: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("mail_attachments", "mail_id = ?", arrayOf(mailId.toString()))
            db.delete("mails", "id = ?", arrayOf(mailId.toString()))
            db.delete("mail_deleted", "uid = ?", arrayOf(uid.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deletedMailUids(): Set<Long> {
        val set = mutableSetOf<Long>()
        readableDatabase.query("mail_deleted", arrayOf("uid"), null, null, null, null, null).use { c -> while (c.moveToNext()) set.add(c.getLong(0)) }
        return set
    }

    fun resetMailbox(): List<String> {
        val paths = mutableListOf<String>()
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.query("mail_attachments", arrayOf("path"), null, null, null, null, null).use { c -> while (c.moveToNext()) paths.add(c.getString(0)) }
            db.delete("mail_attachments", null, null)
            db.delete("mails", null, null)
            db.delete("mail_scanned", null, null)
            db.delete("mail_deleted", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return paths
    }

    fun restoreMail(mail: MailRow, attachments: List<MailAttachment> = emptyList()) {
        // 撤销删除：重新插入 mails 记录（uid 唯一；不存在才插入），并恢复附件关联与已导入标记
        val newId = insertMail(mail.uid, mail.subject ?: "", mail.sender ?: "", parseIsoDate(mail.receivedAt) ?: Date(), mail.links?.split("\n"))
        if (newId != null) {
            for (a in attachments) insertMailAttachment(newId, a.path, a.kind, a.originalName)
            if (mail.imported) markMailImported(newId)
        }
        writableDatabase.delete("mail_deleted", "uid = ?", arrayOf(mail.uid.toString()))
    }

    companion object {
        fun isoDate(d: Date): String = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", java.util.Locale.US).format(d)
        fun parseIsoDate(s: String?): Date? = com.tyco.fapiao_box.model.parseIsoDate(s)
    }
}
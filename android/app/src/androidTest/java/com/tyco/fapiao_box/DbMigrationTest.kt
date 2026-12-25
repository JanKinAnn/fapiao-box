package com.tyco.fapiao_box

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tyco.fapiao_box.data.Db
import com.tyco.fapiao_box.model.Expense
import com.tyco.fapiao_box.model.ExpenseCategory
import com.tyco.fapiao_box.model.ExpenseType
import com.tyco.fapiao_box.model.ProjectType
import com.tyco.fapiao_box.model.dayString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar
import java.util.Date

/** 真实 SQLite 上的 v11 → v12 迁移回归。 */
@RunWith(AndroidJUnit4::class)
class DbMigrationTest {
    private val dbName = "v12_migration_test.db"
    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = InstrumentationRegistry.getInstrumentation().targetContext
        ctx.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        ctx.deleteDatabase(dbName)
    }

    private fun day(y: Int, m: Int, d: Int): Date = Calendar.getInstance().apply {
        set(y, m - 1, d, 12, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.time

    private fun cv(vararg pairs: Pair<String, Any?>): ContentValues = ContentValues().apply {
        for ((k, v) in pairs) when (v) {
            null -> putNull(k)
            is String -> put(k, v)
            is Double -> put(k, v)
            is Long -> put(k, v)
            is Int -> put(k, v)
            else -> put(k, v.toString())
        }
    }

    private fun createLegacyV11(): SQLiteDatabase {
        val file = ctx.getDatabasePath(dbName)
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.execSQL("CREATE TABLE projects (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, purpose TEXT, start_date TEXT NOT NULL, end_date TEXT, type TEXT NOT NULL DEFAULT 'business', reimbursed INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL)")
        db.execSQL("CREATE TABLE expenses (id INTEGER PRIMARY KEY AUTOINCREMENT, project_id INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE, category TEXT NOT NULL, title TEXT NOT NULL, amount REAL NOT NULL, date TEXT NOT NULL, vendor TEXT, type TEXT NOT NULL, file_paths TEXT NOT NULL DEFAULT '', payment_no TEXT, payment_nos TEXT NOT NULL DEFAULT '', payment_amounts TEXT NOT NULL DEFAULT '', source_file_paths TEXT NOT NULL DEFAULT '', date_from TEXT, date_to TEXT, from_station TEXT, to_station TEXT, notes TEXT)")
        db.execSQL("CREATE TABLE mails (id INTEGER PRIMARY KEY AUTOINCREMENT, uid INTEGER NOT NULL, subject TEXT, sender TEXT, received_at TEXT, imported INTEGER NOT NULL DEFAULT 0, links TEXT, UNIQUE(uid))")
        db.execSQL("CREATE TABLE mail_attachments (id INTEGER PRIMARY KEY AUTOINCREMENT, mail_id INTEGER NOT NULL REFERENCES mails(id) ON DELETE CASCADE, path TEXT NOT NULL, kind TEXT NOT NULL DEFAULT 'unknown')")
        db.execSQL("CREATE TABLE mail_deleted (uid INTEGER PRIMARY KEY)")
        db.execSQL("CREATE TABLE mail_scanned (uid INTEGER PRIMARY KEY)")

        db.insert("projects", null, cv(
            "id" to 1, "title" to "出差项目", "purpose" to "测试", "start_date" to "2026-10-10",
            "end_date" to "2026-10-15", "type" to "business", "reimbursed" to 0,
            "created_at" to "2026-10-01T00:00:00.000"
        ))
        db.insert("projects", null, cv(
            "id" to 2, "title" to "日常项目", "start_date" to "2026-10-01",
            "type" to "daily", "reimbursed" to 0, "created_at" to "2026-10-01T00:00:00.000"
        ))

        db.insert("expenses", null, cv(
            "id" to 1, "project_id" to 1, "category" to "ticket", "title" to "火车票",
            "amount" to 500.0, "date" to "2026-10-10", "type" to "pdfInvoice",
            "file_paths" to "/files/ticket.pdf", "source_file_paths" to "/files/ticket-src.pdf",
            "payment_no" to "PAY1", "payment_nos" to "PAY1", "payment_amounts" to "500.0",
            "date_from" to "2026-10-10", "date_to" to "2026-10-11",
            "from_station" to "西安北", "to_station" to "成都东", "notes" to "旧备注"
        ))
        db.insert("expenses", null, cv(
            "id" to 2, "project_id" to 1, "category" to "hotel", "title" to "住宿",
            "amount" to 300.0, "date" to "2026-10-12", "type" to "pdfInvoice",
            "vendor" to "酒店", "date_from" to "2026-10-11", "date_to" to "2026-10-12"
        ))
        db.insert("expenses", null, cv(
            "id" to 3, "project_id" to 1, "category" to "allowance", "title" to "差旅补助",
            "amount" to 400.0, "date" to "2026-10-15", "type" to "manual",
            "date_from" to "2026-10-10", "date_to" to "2026-10-15",
            "notes" to """{"allowance":true,"dailyAmount":100,"onlyTravelAndHotel":true}"""
        ))
        db.insert("expenses", null, cv(
            "id" to 4, "project_id" to 2, "category" to "taxi", "title" to "打车",
            "amount" to 35.0, "date" to "2026-10-02", "type" to "manual"
        ))
        db.insert("expenses", null, cv(
            "id" to 5, "project_id" to 2, "category" to "allowance", "title" to "差旅补助",
            "amount" to 100.0, "date" to "2026-10-03", "type" to "manual",
            "notes" to """{"allowance":true,"dailyAmount":100,"onlyTravelAndHotel":true}"""
        ))
        db.insert("expenses", null, cv(
            "id" to 6, "project_id" to 1, "category" to "flight", "title" to "机票",
            "amount" to 990.0, "date" to "2026-10-15", "type" to "pdfInvoice",
            "date_from" to "2026-10-15", "date_to" to "2026-10-15",
            "from_station" to "成都东", "to_station" to "西安北"
        ))
        db.version = 11
        db.close()
        return db
    }

    private fun columns(db: SQLiteDatabase, table: String): Set<String> {
        val out = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            while (c.moveToNext()) out.add(c.getString(c.getColumnIndexOrThrow("name")))
        }
        return out
    }

    @Test
    fun migrateV11ToV12PreservesDataAndMigratesAllowanceRules() {
        createLegacyV11()
        val helper = Db(ctx, dbName)
        val db = helper.writableDatabase
        try {
            assertEquals(13, db.version)
            assertTrue("invoice_date" in columns(db, "expenses"))

            // 旧记录不回填 date，invoice_date 一律为空
            db.rawQuery("SELECT COUNT(*) FROM expenses WHERE invoice_date IS NOT NULL", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }

            val ticket = helper.getExpense(1)
            assertNotNull(ticket)
            ticket!!
            assertEquals(ExpenseCategory.ticket, ticket.category)
            assertEquals(500.0, ticket.amount, 0.0)
            assertEquals("2026-10-10", dayString(ticket.date))
            assertNull(ticket.invoiceDate)
            assertEquals(listOf("/files/ticket.pdf"), ticket.filePaths)
            assertEquals(listOf("/files/ticket-src.pdf"), ticket.sourceFilePaths)
            assertEquals("PAY1", ticket.paymentNo)
            assertEquals(listOf("PAY1"), ticket.paymentNos)
            assertEquals(listOf<Double?>(500.0), ticket.paymentAmounts)
            assertEquals("2026-10-10", dayString(ticket.dateFrom!!))
            assertEquals("2026-10-11", dayString(ticket.dateTo!!))
            assertEquals("西安北", ticket.fromStation)
            assertEquals("成都东", ticket.toStation)
            assertEquals("旧备注", ticket.notes)

            // 出差补助保留；日常补助被清理；日常普通费用保留
            val businessAllowance = helper.getExpense(3)
            assertNotNull(businessAllowance)
            assertEquals(ExpenseCategory.allowance, businessAllowance!!.category)
            assertEquals(400.0, businessAllowance.amount, 0.0)
            assertEquals("""{"allowance":true,"dailyAmount":100,"onlyTravelAndHotel":true}""", businessAllowance.notes)
            assertNull(helper.getExpense(5))
            val dailyTaxi = helper.getExpense(4)
            assertNotNull(dailyTaxi)
            assertEquals(35.0, dailyTaxi!!.amount, 0.0)
            assertNull(dailyTaxi.invoiceDate)

            val summaries = helper.listProjects().associateBy { it.project.id }
            val businessSummary = summaries[1]!!
            assertEquals(ProjectType.business, businessSummary.project.type)
            assertEquals(2190.0, businessSummary.total, 0.0)
            assertEquals(3, businessSummary.count) // 不含补助，但金额含补助
            val dailySummary = summaries[2]!!
            assertEquals(35.0, dailySummary.total, 0.0)
            assertEquals(1, dailySummary.count)
            assertEquals(2225.0, helper.yearTotal(2026), 0.0)

            // 列表排序：行程/入住开始日优先，普通/补助按 invoice_date 或旧 date；同日期按 id
            assertEquals(listOf(1L, 2L, 3L, 6L), helper.listExpenses(1).map { it.id })

            // 开票日期只补空值，不覆盖已有值
            assertTrue(helper.backfillInvoiceDate(1, day(2026, 10, 16)))
            assertFalse(helper.backfillInvoiceDate(1, day(2026, 10, 17)))
            assertEquals("2026-10-16", dayString(helper.getExpense(1)!!.invoiceDate!!))
            assertEquals(500.0, helper.getExpense(1)!!.amount, 0.0)
            assertEquals("旧备注", helper.getExpense(1)!!.notes)

            // 补助带开票日期时，车票变化触发重算仍保留 invoice_date 与 notes
            assertTrue(helper.backfillInvoiceDate(3, day(2026, 10, 16)))
            val ticketNow = helper.getExpense(1)!!.copy(amount = 510.0)
            helper.updateExpense(ticketNow)
            val allowanceAfter = helper.getExpense(3)!!
            assertEquals("2026-10-16", dayString(allowanceAfter.invoiceDate!!))
            assertEquals("""{"allowance":true,"dailyAmount":100,"onlyTravelAndHotel":true}""", allowanceAfter.notes)
            assertEquals(400.0, allowanceAfter.amount, 0.0)
            assertNotNull(allowanceAfter.dateFrom)
            assertEquals("2026-10-10", dayString(allowanceAfter.dateFrom!!))

            // 普通类别无行程日期时按 invoice_date 参与排序
            val courierId = helper.insertExpense(Expense(
                projectId = 1, category = ExpenseCategory.courier, title = "快递",
                amount = 12.0, date = day(2026, 10, 1), invoiceDate = day(2026, 10, 13),
                type = ExpenseType.manual
            ))
            // 补助行已补 invoice_date=10-16，因而排在 10-15 的机票之后
            assertEquals(listOf(1L, 2L, courierId, 6L, 3L), helper.listExpenses(1).map { it.id })

            // 日常项目即便出现补助行，refreshAllowance 也不改写（仅出差项目生效）
            val dailyAllowanceId = helper.insertExpense(Expense(
                projectId = 2, category = ExpenseCategory.allowance, title = "手工补助",
                amount = 99.0, date = day(2026, 10, 4), type = ExpenseType.manual,
                notes = """{"allowance":true,"dailyAmount":100,"onlyTravelAndHotel":true}"""
            ))
            assertEquals(99.0, helper.getExpense(dailyAllowanceId)!!.amount, 0.0)
        } finally {
            helper.close()
        }
    }
}
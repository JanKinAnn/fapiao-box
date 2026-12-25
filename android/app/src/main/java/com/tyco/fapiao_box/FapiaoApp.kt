package com.tyco.fapiao_box

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.tyco.fapiao_box.data.Db
import com.tyco.fapiao_box.data.FileStore
import com.tyco.fapiao_box.data.SecureStore
import com.tyco.fapiao_box.data.TokenStore
import com.tyco.fapiao_box.service.ApiClient
import com.tyco.fapiao_box.service.AuthService
import com.tyco.fapiao_box.service.MailService
import com.tyco.fapiao_box.service.OcrService
import com.tyco.fapiao_box.service.PdfService
import com.tyco.fapiao_box.service.UpdateService
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class FapiaoApp : Application() {
    lateinit var db: Db
    lateinit var fs: FileStore
    lateinit var secure: SecureStore
    lateinit var tokenStore: TokenStore
    lateinit var api: ApiClient
    lateinit var auth: AuthService
    lateinit var pdf: PdfService
    lateinit var ocr: OcrService
    lateinit var updateService: UpdateService
    lateinit var mailService: MailService
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var startedActivityCount = 0
    private val lastForegroundSyncAt = AtomicLong(0L)
    private val mailSyncPrefs by lazy { getSharedPreferences(MAIL_SYNC_PREFS, MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        PDFBoxResourceLoader.init(applicationContext)
        // 覆盖安装的老用户不弹新装引导：初始化数据库前先记录是否已有数据文件
        val onboardingPrefs = getSharedPreferences(ONBOARDING_PREFS, MODE_PRIVATE)
        if (!onboardingPrefs.getBoolean(KEY_HAS_EXISTING_DATA, false) &&
            getDatabasePath("trip_expense.db").exists()
        ) {
            onboardingPrefs.edit().putBoolean(KEY_HAS_EXISTING_DATA, true).apply()
        }
        db = Db(this)
        fs = FileStore(this)
        secure = SecureStore(this)
        tokenStore = TokenStore(secure)
        api = ApiClient(tokenStore)
        auth = AuthService(tokenStore, api)
        pdf = PdfService(this)
        ocr = OcrService(pdf)
        updateService = UpdateService(fs)
        mailService = MailService(db, fs, pdf, auth)
        scheduleMailSync()
    }

    private fun scheduleMailSync() {
        scope.launch {
            try {
                // 静置周期同步：15 分钟（WorkManager 周期任务最小间隔）；UPDATE 把老版本 30 分钟任务原地更新为 15 分钟
                val req = PeriodicWorkRequestBuilder<MailSyncWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
                WorkManager.getInstance(applicationContext)
                    .enqueueUniquePeriodicWork("mail_sync", ExistingPeriodicWorkPolicy.UPDATE, req)
            } catch (_: Exception) {}
        }
        registerForegroundMailSync()
    }

    /** 冷启动或切回前台（started Activity 数 0→1）时自动触发一次邮箱同步。 */
    private fun registerForegroundMailSync() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivityCount++
                if (startedActivityCount == 1) enqueueForegroundMailSync()
            }
            override fun onActivityStopped(activity: Activity) {
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** 读取当前账号上次成功自动/手动同步时间（持久化，跨进程重启仍生效）。 */
    fun lastMailAutoSyncAt(): Long =
        mailSyncPrefs.getLong("last_sync_at_" + (auth.currentUser()?.email ?: "default"), 0L)

    /** 记录一次成功同步时间，供进收件页与前台自动同步共用 5 分钟间隔判断。 */
    fun recordMailAutoSyncNow(now: Long = System.currentTimeMillis()) {
        mailSyncPrefs.edit().putLong("last_sync_at_" + (auth.currentUser()?.email ?: "default"), now).apply()
    }

    /** 立即排入一次唯一邮箱同步任务：要求网络连接，与上次成功同步间隔不足 5 分钟时跳过（手动刷新不走此入口）。 */
    fun enqueueForegroundMailSync(minIntervalMs: Long = MailService.AUTO_SYNC_INTERVAL_MS) {
        val now = System.currentTimeMillis()
        if (!MailService.shouldAutoSyncMail(lastMailAutoSyncAt(), now, minIntervalMs)) return
        val prev = lastForegroundSyncAt.get()
        if (now - prev < 10_000L) return
        if (!lastForegroundSyncAt.compareAndSet(prev, now)) return
        try {
            val req = OneTimeWorkRequestBuilder<MailSyncWorker>()
                .setInputData(workDataOf(INPUT_CHECK_INTERVAL to true))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(applicationContext)
                .enqueueUniqueWork("mail_sync_foreground", ExistingWorkPolicy.KEEP, req)
        } catch (_: Exception) {}
    }

    companion object {
        const val ONBOARDING_PREFS = "fapiao_onboarding"
        const val KEY_ONBOARDING_SEEN = "onboarding_v1_seen"
        const val KEY_HAS_EXISTING_DATA = "has_existing_data"
        const val MAIL_SYNC_PREFS = "fapiao_mail_sync"
        const val INPUT_CHECK_INTERVAL = "check_interval"
        lateinit var instance: FapiaoApp
            private set
        fun from(context: Context): FapiaoApp = context.applicationContext as FapiaoApp
    }
}

class MailSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            val app = FapiaoApp.from(applicationContext)
            app.auth.restoreLocal()
            // 未登录时无需刷新用户信息或拉取邮箱，直接结束
            if (!app.auth.isAuthenticated || !app.api.isConfigured) return Result.success()
            if (inputData.getBoolean(FapiaoApp.INPUT_CHECK_INTERVAL, false) &&
                !MailService.shouldAutoSyncMail(app.lastMailAutoSyncAt(), System.currentTimeMillis())
            ) return Result.success()
            val res = app.mailService.sync()
            if (res.error == null) app.recordMailAutoSyncNow()
            if (res.error != null && res.retryable) Result.retry() else Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
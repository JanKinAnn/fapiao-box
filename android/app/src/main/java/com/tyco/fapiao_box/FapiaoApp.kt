package com.tyco.fapiao_box

import android.app.Application
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.Constraints
import androidx.work.WorkManager
import androidx.work.WorkerParameters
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
                // 接管旧 Flutter WorkManager 的 mail_sync：先取消旧任务，再以 KEEP 注册原生周期任务
                val op = WorkManager.getInstance(applicationContext).cancelUniqueWork("mail_sync")
                try { op.result.get() } catch (_: Exception) {}
                // 等待取消落库后再入队，避免 KEEP 撞上待取消的旧任务
                val req = PeriodicWorkRequestBuilder<MailSyncWorker>(30, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
                WorkManager.getInstance(applicationContext)
                    .enqueueUniquePeriodicWork("mail_sync", ExistingPeriodicWorkPolicy.KEEP, req)
            } catch (_: Exception) {}
        }
    }

    companion object {
        const val ONBOARDING_PREFS = "fapiao_onboarding"
        const val KEY_ONBOARDING_SEEN = "onboarding_v1_seen"
        const val KEY_HAS_EXISTING_DATA = "has_existing_data"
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
            val res = app.mailService.sync()
            if (res.error != null && res.retryable) Result.retry() else Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
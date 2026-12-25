package com.tyco.fapiao_box.service

/**
 * 邮箱收件页同步策略（纯 Kotlin 无 Android 依赖，便于 JVM 单测）：
 * 1. 手动刷新不占用自动同步冷却时间（不更新 lastMailAutoSyncAt）；
 * 2. 进入收件页后前 60 秒按固定节奏做轻量轮询。
 */
object MailSyncPolicy {
    const val ENTRY_POLL_WINDOW_MS: Long = 60_000L
    const val ENTRY_POLL_INTERVAL_MS: Long = 9_000L // 9s（8~10s 区间），60s 内约第 9/18/27/36/45/54s 各一次

    fun shouldRecordAutoSyncTimestamp(isManual: Boolean, succeeded: Boolean): Boolean =
        !isManual && succeeded

    fun isWithinEntryPollWindow(elapsedMs: Long): Boolean =
        elapsedMs in 0L until ENTRY_POLL_WINDOW_MS

    /** 距下一次轮询需要 sleep 的毫秒数；已超出 60s 窗口返回 null 表示结束轮询 */
    fun pollSleepMs(elapsedMs: Long): Long? {
        if (!isWithinEntryPollWindow(elapsedMs)) return null
        return minOf(ENTRY_POLL_INTERVAL_MS, ENTRY_POLL_WINDOW_MS - elapsedMs)
    }

    /**
     * @param manual 是否用户手动点击刷新（决定提示文案与冷却时间记录规则）
     * @param force 是否跳过 5 分钟自动同步冷却检查（手动刷新与轮询已确认有新邮件时为 true）
     */
    data class SyncRequest(val manual: Boolean, val force: Boolean)
}

enum class SyncDecision { START_NOW, QUEUED_FIRST, ALREADY_QUEUED }

/**
 * 邮箱同步合并排队状态（单线程协程循环使用）：
 * running 表示当前有执行循环在运行，pending 为最多一次待补刷请求。
 * 合并时 manual 取 OR、force 取 OR（排队项里只要包含手动刷新，补刷就按手动刷新对待），保证不并发、不静默丢弃、不无限连锁。
 */
class MailSyncQueue {
    private var running: Boolean = false
    private var pending: MailSyncPolicy.SyncRequest? = null

    fun isRunning(): Boolean = running
    fun hasPending(): Boolean = pending != null

    fun request(req: MailSyncPolicy.SyncRequest): SyncDecision {
        if (!running) {
            running = true
            pending = null
            return SyncDecision.START_NOW
        }
        val old = pending
        pending = if (old == null) req else MailSyncPolicy.SyncRequest(manual = old.manual || req.manual, force = old.force || req.force)
        return if (old == null) SyncDecision.QUEUED_FIRST else SyncDecision.ALREADY_QUEUED
    }

    /** 当前一轮执行结束调用：有排队则取出并保持 running=true；无排队则置 running=false 并返回 null */
    fun finishRound(): MailSyncPolicy.SyncRequest? {
        if (!running) return null
        val next = pending
        return if (next != null) {
            pending = null
            next
        } else {
            running = false
            null
        }
    }

    /** 协程被取消或页面销毁时清理状态，避免残留 running=true 导致后续点击只排队不执行 */
    fun reset() {
        running = false
        pending = null
    }
}

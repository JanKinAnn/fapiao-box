package com.tyco.fapiao_box

import com.tyco.fapiao_box.service.MailSyncPolicy
import com.tyco.fapiao_box.service.MailSyncQueue
import com.tyco.fapiao_box.service.SyncDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MailSyncPolicyTest {
    @Test
    fun manualRefreshDoesNotRecordAutoSyncCooldown() {
        assertFalse(MailSyncPolicy.shouldRecordAutoSyncTimestamp(isManual = true, succeeded = true))
        assertFalse(MailSyncPolicy.shouldRecordAutoSyncTimestamp(isManual = true, succeeded = false))
        assertTrue(MailSyncPolicy.shouldRecordAutoSyncTimestamp(isManual = false, succeeded = true))
        assertFalse(MailSyncPolicy.shouldRecordAutoSyncTimestamp(isManual = false, succeeded = false))
    }

    @Test
    fun entryPollRunsEvery9SecondsWithin60SecondsOnly() {
        assertTrue(MailSyncPolicy.isWithinEntryPollWindow(0L))
        assertTrue(MailSyncPolicy.isWithinEntryPollWindow(59_999L))
        assertFalse(MailSyncPolicy.isWithinEntryPollWindow(60_000L))
        assertFalse(MailSyncPolicy.isWithinEntryPollWindow(65_000L))

        var elapsed = 0L
        val triggers = mutableListOf<Long>()
        while (true) {
            val sleep = MailSyncPolicy.pollSleepMs(elapsed) ?: break
            elapsed += sleep
            if (!MailSyncPolicy.isWithinEntryPollWindow(elapsed)) break
            triggers.add(elapsed)
        }
        assertEquals(listOf(9_000L, 18_000L, 27_000L, 36_000L, 45_000L, 54_000L), triggers)
        assertNull(MailSyncPolicy.pollSleepMs(60_000L))
        assertNull(MailSyncPolicy.pollSleepMs(90_000L))
        assertEquals(9_000L, MailSyncPolicy.pollSleepMs(0L))
    }

    @Test
    fun concurrentRequestsAreMergedIntoSingleFollowUp() {
        val q = MailSyncQueue()
        assertFalse(q.isRunning())
        assertEquals(SyncDecision.START_NOW, q.request(MailSyncPolicy.SyncRequest(manual = true, force = true)))
        assertTrue(q.isRunning())
        assertFalse(q.hasPending())

        assertEquals(SyncDecision.QUEUED_FIRST, q.request(MailSyncPolicy.SyncRequest(manual = true, force = true)))
        assertTrue(q.hasPending())
        assertEquals(SyncDecision.ALREADY_QUEUED, q.request(MailSyncPolicy.SyncRequest(manual = true, force = true)))
        assertEquals(SyncDecision.ALREADY_QUEUED, q.request(MailSyncPolicy.SyncRequest(manual = true, force = true)))
        assertEquals(SyncDecision.ALREADY_QUEUED, q.request(MailSyncPolicy.SyncRequest(manual = false, force = true)))

        val followUp = q.finishRound()
        assertEquals(MailSyncPolicy.SyncRequest(manual = true, force = true), followUp)
        assertTrue("补刷期间 running 保持 true，不会并发启动第二个循环", q.isRunning())
        assertFalse("补刷取出后队列清空，不会无限连锁", q.hasPending())

        assertNull(q.finishRound())
        assertFalse(q.isRunning())
        assertNull(q.finishRound())
    }

    @Test
    fun mergedRequestInheritsManualAndForceFlags() {
        val q = MailSyncQueue()
        // 首个排队请求的 flags 原样保留（不受已执行完的当前轮次 flags 干扰）
        assertEquals(SyncDecision.START_NOW, q.request(MailSyncPolicy.SyncRequest(manual = false, force = true)))
        q.request(MailSyncPolicy.SyncRequest(manual = true, force = false))
        assertEquals(MailSyncPolicy.SyncRequest(manual = true, force = false), q.finishRound())

        val q2 = MailSyncQueue()
        q2.request(MailSyncPolicy.SyncRequest(manual = false, force = false))
        q2.request(MailSyncPolicy.SyncRequest(manual = true, force = false))
        q2.request(MailSyncPolicy.SyncRequest(manual = false, force = true))
        assertEquals(MailSyncPolicy.SyncRequest(manual = true, force = true), q2.finishRound())
    }

    @Test
    fun resetClearsStuckRunningState() {
        val q = MailSyncQueue()
        q.request(MailSyncPolicy.SyncRequest(manual = true, force = true))
        q.request(MailSyncPolicy.SyncRequest(manual = true, force = true))
        q.reset()
        assertFalse(q.isRunning())
        assertFalse(q.hasPending())
        assertEquals(SyncDecision.START_NOW, q.request(MailSyncPolicy.SyncRequest(manual = true, force = true)))
    }
}

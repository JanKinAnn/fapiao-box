package com.tyco.fapiao_box.share

import kotlinx.coroutines.channels.Channel

/**
 * 进程内待处理的系统分享文件队列。
 *
 * MainActivity 在收到 ACTION_SEND / ACTION_SEND_MULTIPLE 后，把复制到 cache 的
 * 临时文件路径作为一批投递进来；AppRoot 按批顺序消费并等待该批导入流程结束，
 * 避免 Compose 状态变化取消导入协程，也避免连续分享时互相覆盖。
 */
object ShareBus {
    private val batches = Channel<List<String>>(Channel.UNLIMITED)

    fun enqueue(paths: List<String>) {
        if (paths.isNotEmpty()) batches.trySend(paths.toList())
    }

    suspend fun receive(): List<String> = batches.receive()
}
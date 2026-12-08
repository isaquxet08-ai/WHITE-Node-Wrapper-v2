package com.white.engine.core

import java.util.concurrent.ConcurrentHashMap

/**
 * BlackBox — 全核心跳 + 进程外哨兵 (v4.9.4-native-B / T87-B)
 *
 * 日志策略 (T87-B): 零加工。心跳不再写独立 心跳.log, 改为每秒通过
 *   FileLogger → android.util.Log 原样打出, 由 LogcatCapture 收进**通用日志.log**。
 *
 * 验尸官必须比病人活得久: :blackbox 独立进程哨兵保留 (主进程 SIGSEGV 时唯一活着的
 *   验尸官), 死亡现场同样 dump 进通用日志.log — 崩溃时实时 logcat 线程已断,
 *   这份 dump 是唯一能拿到 crash 缓冲的途径。
 */
object BlackBox {

    @Volatile private var booted = false
    private val beats = ConcurrentHashMap<String, Pair<Long, String>>()

    /** Boot: onCreate 第一个调用 (先于一切) */
    fun boot(context: android.content.Context) {
        if (booted) return
        booted = true
        FileLogger.boot(context)   // 崩溃钩子 (原样打印)

        // :blackbox 独立进程哨兵 — 主进程崩溃时唯一存活的验尸官
        try {
            val svc = android.content.Intent(context, BlackBoxService::class.java)
                .putExtra("pid", android.os.Process.myPid())
            if (android.os.Build.VERSION.SDK_INT >= 26) context.startForegroundService(svc)
            else context.startService(svc)
        } catch (ignored: Exception) {}

        startHeartbeat()
    }

    /** 核心跳上报 — 各核心在主循环里廉价调用 (无锁 map put) */
    fun beat(core: String, status: String) {
        beats[core] = System.nanoTime() to status
    }

    /** 兼容旧调用 (T87-B 起无会话目录概念) */
    fun relocate() {}

    /** 每秒把全核心跳原样打进 logcat → 通用日志; >5s 无心跳的核标注 */
    private fun startHeartbeat() {
        Thread {
            var n = 0
            while (true) {
                try {
                    Thread.sleep(1_000)
                    n++
                    val now = System.nanoTime()
                    val sb = StringBuilder("心跳#$n")
                    for ((k, v) in beats) {
                        val age = (now - v.first) / 1_000_000
                        sb.append(" $k=${v.second}(${age}ms)")
                        if (age > 5_000) sb.append(" [STALE:$k]")
                    }
                    if (beats.isEmpty()) sb.append(" (无上报)")
                    FileLogger.w("Heartbeat", sb.toString())
                } catch (ignored: Exception) {}
            }
        }.apply { isDaemon = true; name = "white-heartbeat"; priority = Thread.MIN_PRIORITY; start() }
    }
}

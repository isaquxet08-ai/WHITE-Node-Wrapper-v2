package com.white.engine.core

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicReference

/**
 * LogcatCapture — 通用日志落盘 (v4.9.4-native-C / T87-C)
 *
 * 一条规则: 程序用 android.util.Log 原样打印, 这里把 logcat 的输出原封不动
 * 写进**一个**文件, 不分类、不拼格式、不加任何装饰:
 *
 *   /storage/emulated/0/WHITE/日志/通用日志.log   (外部不可写 → filesDir 同路径)
 *
 * ★ T87-C 修复 (T87-B "打不开" 的两个 bug):
 *   1. 去掉 -b crash — 第三方 App 无权限读 /dev/log/crash, 整条 logcat 命令失败退出 → 日志几乎为空。
 *      改用默认 main buffer (Java FATAL EXCEPTION 也在 main; native tombstone 由 :blackbox 哨兵单独 dump)。
 *   2. relocate 异步化 + sink 原子切换 — T87-B 在 UI 线程同步 copy 32MB 日志卡死主线程 = 授权后打不开。
 *   3. 启动先 logcat -d dump 历史 — 抓到 BlackBox.boot / onCreate 早期日志 (实时流从连接那刻起, 早期全丢)。
 *
 * 体积控制: 超 32MB 自动轮转 (只保留最新现场) — 唯一的兜底, 不改内容。
 */
object LogcatCapture {

    private val sinkRef = AtomicReference<File>()
    private var thread: Thread? = null
    private var ctx: Context? = null
    private const val MAX_BYTES = 32_000_000L

    fun start(context: android.content.Context) {
        ctx = context.applicationContext
        if (thread?.isAlive == true) return
        val f = resolveSink() ?: return
        sinkRef.set(f)
        try { if (f.exists() && f.length() > MAX_BYTES) f.writeText("") } catch (ignored: Exception) {}
        // 先 dump 启动以来已有的缓冲 (BlackBox.boot / onCreate 早期日志, 实时流抓不到)
        dumpHistory(f)
        thread = Thread({
            var proc: Process? = null
            try {
                // 默认 main buffer — 第三方 App 唯一可读的缓冲, "--pid" 只取本进程
                proc = Runtime.getRuntime().exec(arrayOf(
                    "logcat", "-v", "threadtime", "--pid=${android.os.Process.myPid()}"
                ))
                BufferedReader(InputStreamReader(proc!!.inputStream)).use { r ->
                    var path = sinkRef.get().absolutePath
                    var w = java.io.BufferedWriter(java.io.FileWriter(path, true))
                    var size = sinkRef.get().length()
                    while (true) {
                        val line = r.readLine() ?: break
                        val target = sinkRef.get()
                        if (target.absolutePath != path) {   // relocate 切换了落点 → 换 writer
                            w.flush(); w.close()
                            path = target.absolutePath
                            w = java.io.BufferedWriter(java.io.FileWriter(path, true))
                            size = target.length()
                        }
                        w.write(line); w.newLine(); w.flush()
                        size += line.length + 1
                        if (size > MAX_BYTES) { w.flush(); target.writeText(""); size = 0L }
                    }
                    w.close()
                }
            } catch (ignored: Exception) {
            } finally {
                proc?.destroy()
            }
        }, "white-universal-log").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    /** 把启动前的 logcat 缓冲原样 dump 进文件 (仅本进程, 无 -b crash) */
    private fun dumpHistory(f: File) {
        try {
            val p = Runtime.getRuntime().exec(arrayOf(
                "logcat", "-d", "-v", "threadtime", "--pid=${android.os.Process.myPid()}"
            ))
            p.inputStream.bufferedReader().useLines { lines ->
                java.io.BufferedWriter(java.io.FileWriter(f, true)).use { w ->
                    lines.forEach { w.write(it); w.newLine() }
                }
            }
        } catch (ignored: Exception) {}
    }

    /**
     * 存储权限授予后: 切到外部通用日志。
     * ★ 异步 copy — 绝不在 UI 线程搬 32MB 文件 (T87-B 卡死主线程的真凶)。
     */
    fun relocate() {
        val c = ctx ?: return
        val want = try {
            val d = File(FileLogger.EXTERNAL_DIR)
            if ((d.isDirectory || d.mkdirs()) && d.canWrite()) File(d, FileLogger.UNIVERSAL_LOG) else null
        } catch (ignored: Exception) { null } ?: return
        val cur = sinkRef.get() ?: return
        if (cur.absolutePath == want.absolutePath) return
        Thread {
            try { if (cur.exists()) cur.copyTo(want, overwrite = true) } catch (ignored: Exception) {}
            sinkRef.set(want)   // 抓取线程下一条日志自动切到新文件
        }.apply { isDaemon = true; name = "white-log-relocate"; start() }
    }

    private fun resolveSink(): File? {
        val c = ctx ?: return null
        try {
            val d = File(FileLogger.EXTERNAL_DIR)
            if ((d.isDirectory || d.mkdirs()) && d.canWrite()) return File(d, FileLogger.UNIVERSAL_LOG)
        } catch (ignored: Exception) {}
        return try {
            val p = File(c.filesDir, "logs")
            if ((p.isDirectory || p.mkdirs()) && p.canWrite()) File(p, FileLogger.UNIVERSAL_LOG) else null
        } catch (ignored: Exception) { null }
    }
}

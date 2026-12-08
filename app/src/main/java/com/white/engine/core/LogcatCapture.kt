package com.white.engine.core

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * LogcatCapture — 通用日志落盘 (v4.9.4-native-B / T87-B)
 *
 * 一条规则: 程序用 android.util.Log 原样打印, 这里把 logcat 的输出原封不动
 * 写进**一个**文件, 不分类、不拼格式、不加任何装饰:
 *
 *   /storage/emulated/0/WHITE/日志/通用日志.log   (外部不可写 → filesDir 同路径)
 *
 * 抓取命令用 logcat 原生 threadtime 格式 (日期 时间 pid tid 优先级 tag: 原文),
 * main + crash 两个缓冲合并 → JS/引擎日志与 native SIGSEGV/tombstone 都在同一个文件。
 *
 * 体积控制: 超 32MB 自动轮转 (只保留最新现场) — 唯一的兜底, 不改内容。
 */
object LogcatCapture {

    private var thread: Thread? = null
    private var sink: File? = null
    private var ctx: Context? = null
    @Volatile private var stopping = false
    private const val MAX_BYTES = 32_000_000L

    fun start(context: android.content.Context) {
        ctx = context.applicationContext
        if (thread?.isAlive == true) return
        val f = resolveSink() ?: return
        sink = f
        stopping = false
        try { if (f.exists() && f.length() > MAX_BYTES) f.writeText("") } catch (ignored: Exception) {}
        thread = Thread({
            var proc: Process? = null
            try {
                // -b main,crash: JS/引擎日志在 main, native SIGSEGV/abort/tombstone 摘要在 crash
                proc = Runtime.getRuntime().exec(arrayOf(
                    "sh", "-c", "logcat -v threadtime -b main,crash --pid=${android.os.Process.myPid()}"
                ))
                BufferedReader(InputStreamReader(proc!!.inputStream)).use { r ->
                    // append 模式: 程序吐什么写什么, 逐行 flush (崩溃瞬间来得及落盘)
                    val w = java.io.BufferedWriter(java.io.FileWriter(f, true))
                    w.use {
                        var size = f.length()
                        while (!stopping) {
                            val line = r.readLine() ?: break
                            it.write(line); it.newLine(); it.flush()
                            size += line.length + 1
                            if (size > MAX_BYTES) {
                                it.flush(); f.writeText(""); size = 0L
                            }
                        }
                    }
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

    /** 存储权限授予后: 若当前落在私有目录, 迁到外部通用日志并重启抓取 */
    fun relocate() {
        val c = ctx ?: return
        val want = try {
            val d = File(FileLogger.EXTERNAL_DIR)
            if ((d.isDirectory || d.mkdirs()) && d.canWrite()) File(d, FileLogger.UNIVERSAL_LOG) else null
        } catch (ignored: Exception) { null } ?: return
        val cur = sink ?: return
        if (cur.absolutePath == want.absolutePath) return
        try { if (cur.exists()) cur.copyTo(want, overwrite = true) } catch (ignored: Exception) {}
        stopping = true
        thread = null
        start(c)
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

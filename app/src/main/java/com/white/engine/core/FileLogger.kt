package com.white.engine.core

import android.util.Log
import java.io.File
import java.io.BufferedWriter
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * FileLogger — 通用日志入口 (v4.9.4-native-B / T87-B; T90: 应用直写双保险)
 *
 * 职责一: 原样交给 android.util.Log (零加工, LogcatCapture 全量收进通用日志.log)。
 * 职责二 (★ T90 新增): 同步直接写 应用直写.log —— 绕开 logcat 进程。
 *
 * ★ 为什么必须直写: logcat 是独立进程读系统缓冲, 高负载/崩溃/卡死时缓冲被冲、进程被带崩,
 *   导致最关键的启动期日志整段丢失 (T89 fulllog 版日志断在 onCreate 一行即此因)。
 *   直写日志每行当场 append 落盘, 崩溃前最后一行都在, 与 logcat 无依赖关系。
 *
 * 两条日志并存, 都不分类不拼框线:
 *   通用日志.log  — LogcatCapture 抓 logcat 全量 (系统+所有进程)
 *   应用直写.log  — 本类同步直写 (应用自身每一行, 抗崩溃)
 * 落点: /storage/emulated/0/WHITE/日志/  (不可写 → filesDir/logs/)
 */
object FileLogger {
    const val EXTERNAL_DIR = "/storage/emulated/0/WHITE/日志"
    const val UNIVERSAL_LOG = "通用日志.log"
    const val DIRECT_LOG = "应用直写.log"

    @Volatile private var dir: File? = null
    private val lock = Any()
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /** 确定直写落点: 外部优先, 回退私有 (仅从 boot 传入 context 时解析) */
    private fun resolveDir(context: android.content.Context): File? {
        val ext = File(EXTERNAL_DIR)
        return try {
            if ((ext.isDirectory || ext.mkdirs()) && ext.canWrite()) ext
            else {
                val p = File(context.filesDir, "logs")
                if ((p.isDirectory || p.mkdirs()) && p.canWrite()) p else null
            }
        } catch (e: Throwable) { null }
    }

    /** 崩溃钩子: 原样打印 + 直写, 不做任何加工 */
    fun boot(context: android.content.Context) {
        dir = resolveDir(context)
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val line = "thread=${t.name} ${e.javaClass.name}: ${e.message}"
                Log.e("CRASH", line)
                Log.e("CRASH", Log.getStackTraceString(e))
                direct("E", "CRASH", line)
                direct("E", "CRASH", Log.getStackTraceString(e))
            } catch (ignored: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }

    /** 存储权限授予后外部目录可用了 → 重解析落点 */
    fun relocate() { synchronized(lock) { dir = null } }

    /** 同步直写一行 (崩溃钩子也走这里) — 绝不让写日志的异常影响业务 */
    private fun direct(level: String, tag: String, msg: String) {
        try {
            val d = dir ?: return   // boot 前未解析则跳过 (BOOT 横幅在 boot 前, 由 logcat 通道兜底)
            synchronized(lock) {
                BufferedWriter(FileWriter(File(d, DIRECT_LOG), true)).use { w ->
                    w.write("${fmt.format(java.util.Date())} $level/$tag: $msg")
                    w.newLine()
                }
            }
        } catch (ignored: Throwable) {}
    }

    fun w(tag: String, msg: String) { Log.w(tag, msg); direct("W", tag, msg) }
    fun i(tag: String, msg: String) { Log.i(tag, msg); direct("I", tag, msg) }
    fun d(tag: String, msg: String) { Log.d(tag, msg); direct("D", tag, msg) }
    fun e(tag: String, msg: String) { Log.e(tag, msg); direct("E", tag, msg) }
}

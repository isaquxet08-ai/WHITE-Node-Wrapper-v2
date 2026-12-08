package com.white.engine.core

/**
 * FileLogger — 通用日志入口 (v4.9.4-native-B / T87-B)
 *
 * 唯一职责: 把程序打印的东西原样交给 android.util.Log。
 *   不拼时间戳、不加框线/emoji、不截断、不分类 —— 零加工。
 *
 * 落盘统一交给 LogcatCapture: 一条 logcat 流原样写进
 *   /storage/emulated/0/WHITE/日志/通用日志.log
 * 于是"程序打印什么 = 日志里就是什么", 时间戳/优先级/pid 由 Android 原生给出。
 */
object FileLogger {
    const val EXTERNAL_DIR = "/storage/emulated/0/WHITE/日志"
    const val UNIVERSAL_LOG = "通用日志.log"

    /** 崩溃钩子: 原样打印堆栈, 不做任何加工 */
    fun boot(context: android.content.Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                android.util.Log.e("CRASH", "thread=${t.name} ${e.javaClass.name}: ${e.message}")
                android.util.Log.e("CRASH", android.util.Log.getStackTraceString(e))
            } catch (ignored: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }

    /** 兼容旧调用: 落盘路径由 LogcatCapture 统一管理, 无需迁移 */
    fun relocate() {}

    fun w(tag: String, msg: String) { android.util.Log.w(tag, msg) }
    fun i(tag: String, msg: String) { android.util.Log.i(tag, msg) }
    fun d(tag: String, msg: String) { android.util.Log.d(tag, msg) }
    fun e(tag: String, msg: String) { android.util.Log.e(tag, msg) }
}

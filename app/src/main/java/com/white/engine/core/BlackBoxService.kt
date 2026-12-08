package com.white.engine.core

import java.io.File

/**
 * BlackBoxService — 独立进程黑匣子哨兵 (v4.9.4-native-B / T87-B)
 *
 * 跑在 android:process=":blackbox": 主进程 SIGSEGV 时 AMS 只杀主进程, :blackbox 不受牵连
 *   → 唯一能在死后 dump crash 缓冲的验尸官。
 *
 * T87-B: 死亡现场原样追加到**通用日志.log** (与主进程实时 logcat 同一文件, 无框线无分类)。
 *   若文件缺失 = 主进程被 force-stop/冻结强杀 (哨兵一并死) → 本身即诊断信息。
 */
class BlackBoxService : android.app.Service() {

    @Volatile private var watching = true
    @Volatile private var intentPid = 0

    override fun onCreate() {
        super.onCreate()
        try {
            val pi = if (android.os.Build.VERSION.SDK_INT >= 26)
                android.app.NotificationChannel("blackbox", "黑匣子", android.app.NotificationManager.IMPORTANCE_MIN).let {
                    (getSystemService(android.app.NotificationManager::class.java) as android.app.NotificationManager).createNotificationChannel(it); it
                } else null
            val b = if (android.os.Build.VERSION.SDK_INT >= 26)
                android.app.Notification.Builder(this, pi!!.id) else android.app.Notification.Builder(this)
            b.setSmallIcon(android.R.drawable.ic_menu_info_details).setContentTitle("WHITE").setContentText("哨兵")
            startForeground(0xB0, b.build())
        } catch (ignored: Throwable) {}
        FileLogger.w("BlackBox", ":blackbox 哨兵就绪 pid=${android.os.Process.myPid()}")
    }

    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        val pid = intent?.getIntExtra("pid", 0) ?: 0
        if (pid > 0) { intentPid = pid; startWatching(pid) }
        return android.app.Service.START_STICKY
    }

    private fun startWatching(pid: Int) {
        if (pid <= 0) return
        synchronized(this) { if (watching && intentPid == pid) return; intentPid = pid; watching = true }
        Thread {
            val t0 = System.currentTimeMillis()
            while (watching && t0 + 6 * 60 * 60_000L > System.currentTimeMillis()) {
                try { Thread.sleep(300) } catch (ignored: InterruptedException) { return@Thread }
                if (!File("/proc/$pid").exists()) { writeDeathScene(pid); watching = false; return@Thread }
            }
        }.apply { isDaemon = true; name = "blackbox-watch"; priority = Thread.MIN_PRIORITY; start() }
        FileLogger.w("BlackBox", ":blackbox 监控主进程 $pid")
    }

    /** 主进程已消失 — 把 crash/main 缓冲原样追加到通用日志.log (此刻我们仍活着) */
    private fun writeDeathScene(pid: Int) {
        val dirs = arrayOf(
            File(FileLogger.EXTERNAL_DIR, FileLogger.UNIVERSAL_LOG),
            File(filesDir, "logs/${FileLogger.UNIVERSAL_LOG}")
        )
        val out = dirs.firstOrNull { try { it.parentFile?.mkdirs(); it.parentFile?.canWrite() == true } catch (e: Exception) { false } }
            ?: dirs.last()
        try {
            out.bufferedWriter().use { w ->
                w.write("---- :blackbox sentinel: pid $pid gone at ${java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())} ----\n")
                w.write("---- crash buffer ----\n")
                dump("logcat -d -b crash -v threadtime", pid, w)
                w.write("---- main buffer tail ----\n")
                dump("logcat -d -v threadtime", pid, w)
            }
        } catch (ignored: Throwable) {}
        stopSelf()
    }

    /** 原样 dump, 只按 pid 过滤, 不加任何装饰 */
    private fun dump(cmd: String, pid: Int, w: java.io.Writer) {
        try {
            val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
            val r = p.inputStream.bufferedReader()
            var n = 0
            while (true) {
                val line = r.readLine() ?: break
                if (line.contains("($pid)") || line.contains("$pid)") || cmd.contains("crash")) {
                    w.write(line); w.write("\n"); n++
                    if (n > 500) break
                }
            }
        } catch (e: Throwable) { w.write("dump failed: ${e.message}\n") }
    }

    override fun onBind(intent: android.content.Intent?) = null
}

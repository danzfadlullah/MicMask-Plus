package com.taocrypt.micmask.inject

import android.os.Process
import java.io.File

/**
 * Injection process (shell / root identity; Shizuku user service or auto-started ShellMain) singleton and cleanup record (2.1.1 exitstuck).
 *
 * Background: the injection process is not the App process, so vivo "one-tap cleanup" / force-stopping the App does not end it. Previously it relied only on "App death → System.exit",
 * and once that exit got stuck (or the App spawned a new injection process without ending the old one), the old process kept holding the AudioPolicy injection and the user could only reboot the phone.
 *
 * Only the service-independent parts are handled here:
 *  - [acquire]: keep only one injection process at a time, "newest wins" — on finding an older injection process, first write a stop request (stop.<pid>; the other side's watchdog
 *    unregisters the policy and, after restoring, kills itself within 1 s), then SIGKILL on timeout; on finding a newer one, step aside ourselves. Also occupies a lock name via an abstract socket for troubleshooting.
 *  - [stopRequested]: stop-request files polled by the watchdog (written by the App via Shizuku / su, or by a new injection process).
 *  - [record]: cleanup records appended to [LOG]; when the App next connects / starts it imports them into its own log (the App may already be gone, so at minimum they land in a file).
 */
object InjectorGuard {
    const val DIR = "/data/local/tmp/micmask-models"
    const val LOG = "$DIR/injector-cleanup.log"
    /** Stop request: DIR/stop.<pid> (stop only this process) or DIR/stop.all (mtime later than process start → stop) */
    const val STOP_PREFIX = "stop."
    const val LOCK_NAME = "com.taocrypt.micmask.injector.lock"

    @Volatile private var lock: android.net.LocalServerSocket? = null
    val startWallMs = System.currentTimeMillis()

    private val fmt = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)

    /** Append one cleanup record line (with time and this process's pid); if the file exceeds 64 KB, keep only the latter half */
    fun record(line: String) {
        runCatching {
            val f = File(LOG)
            f.parentFile?.mkdirs()
            if (f.length() > 64 * 1024) runCatching { val t = f.readText(); f.writeText(t.substring(t.length / 2)) }
            f.appendText(synchronized(fmt) { fmt.format(java.util.Date()) } + " [pid ${Process.myPid()} uid ${Process.myUid()}] " + line + "\n")
        }
    }

    /** All processes named <pkg>:injector in /proc (excluding ourselves) */
    fun scan(pkg: String): List<Int> {
        val me = Process.myPid()
        val name = "$pkg:injector"
        return (File("/proc").list() ?: emptyArray()).mapNotNull { it.toIntOrNull() }.filter { it != me }.filter { pid ->
            runCatching { File("/proc/$pid/cmdline").readBytes().takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8) == name }.getOrDefault(false)
        }
    }

    /** Column 22 of /proc/<pid>/stat: process start time (clock ticks since boot), used to compare age; -1 if unreadable */
    fun startTicks(pid: Int): Long = runCatching {
        val s = File("/proc/$pid/stat").readText()
        s.substring(s.lastIndexOf(')') + 2).split(' ')[19].toLong()
    }.getOrDefault(-1L)

    fun alive(pid: Int) = File("/proc/$pid").exists()

    /**
     * Singleton: returns true = this process keeps acting as the injection process; false = a newer injection process already exists and this process should exit.
     * [log] writes the service log (moved out via TX_LOG_DUMP once the App connects). Takes at most about 4 s.
     */
    fun acquire(pkg: String, log: (Char, String) -> Unit): Boolean {
        val me = Process.myPid()
        val myStart = startTicks(me)
        val deadline = System.currentTimeMillis() + 4000
        var killedAny = false
        while (true) {
            val others = scan(pkg)
            val newer = others.filter { val t = startTicks(it); t > myStart || (t == myStart && it > me) }
            if (newer.isNotEmpty()) {
                log('W', "注入进程单例：已有更新的注入进程 $newer，本进程（pid=$me）让路退出")
                record("单例：已有更新的注入进程 $newer，本进程让路退出")
                return false
            }
            if (others.isNotEmpty()) {
                killedAny = true
                log('W', "注入进程单例：发现旧注入进程 $others，先发停止请求（等其注销注入并还原后自行退出）")
                for (p in others) runCatching { File(DIR, STOP_PREFIX + p).apply { parentFile?.mkdirs() }.writeText("singleton $me\n") }
                val t0 = System.currentTimeMillis()
                while (System.currentTimeMillis() - t0 < 2000 && others.any { alive(it) }) Thread.sleep(100)
                for (p in others) {
                    if (!alive(p)) {
                        log('I', "注入进程单例：旧注入进程 pid=$p 已自行退出（${System.currentTimeMillis() - t0}ms）")
                        record("单例：旧注入进程 pid=$p 收到停止请求后已退出")
                    } else {
                        val r = runCatching { android.system.Os.kill(p, android.system.OsConstants.SIGKILL); "已发送" }.getOrElse { "Failed: ${it.message}" }
                        log('W', "注入进程单例：旧注入进程 pid=$p 2 s 未退出，SIGKILL $r")
                        record("单例：旧注入进程 pid=$p 停止请求超时，SIGKILL $r")
                    }
                    runCatching { File(DIR, STOP_PREFIX + p).delete() }
                }
                Thread.sleep(150)
            }
            if (lock == null) lock = runCatching { android.net.LocalServerSocket(LOCK_NAME) }.getOrNull()
            if (lock != null && scan(pkg).isEmpty()) break
            if (System.currentTimeMillis() > deadline) {
                log('W', "注入进程单例：4 s 内没拿到锁 / 仍有其他注入进程 ${scan(pkg)}（可能身份不同杀不掉），继续启动")
                record("单例：4 s 内未能独占（剩余 ${scan(pkg)}），继续启动")
                break
            }
            Thread.sleep(200)
        }
        if (killedAny) log('I', "注入进程单例：本进程 pid=$me 已独占")
        return true
    }

    /** Watchdog poll: a stop request for this process or all injection processes exists → return its source description and delete the request file */
    fun stopRequested(): String? {
        val me = Process.myPid()
        val mine = File(DIR, STOP_PREFIX + me)
        if (mine.exists()) {
            val who = runCatching { mine.readText().trim() }.getOrDefault("").ifEmpty { "App" }
            runCatching { mine.delete() }
            return "停止请求（$who）"
        }
        val all = File(DIR, STOP_PREFIX + "all")
        if (all.exists() && all.lastModified() >= startWallMs) return "停止全部注入进程的请求"
        return null
    }

    // ------------------------------------------------------------ callfail diagnostics: leave clues after an injection process crashes / is killed

    /** Startup registration: DIR/inj.<pid>.start (content = startup wall-clock ms). Deleted on clean self-exit; on next start, "registration present, process gone" = unclean end last time */
    private fun startMark(pid: Int) = File(DIR, "inj.$pid.start")
    /** File where this process's stdout/stderr lands (including output written directly to fd 2 by native libraries) */
    fun stdioFile(pid: Int) = File(DIR, "stdio.$pid.log")
    /** Crash / unclean-exit record (Java uncaught exception + the previous process's shell-side logcat snippet), imported and deleted when the App connects / starts / exports logs */
    fun crashFile(pid: Int) = File(DIR, "crash-$pid.txt")

    fun markStart() { runCatching { File(DIR).mkdirs(); startMark(Process.myPid()).writeText("$startWallMs\n") } }
    /** Normal clean self-exit: delete the registration and stdio (nothing abnormal, not worth keeping) */
    fun markCleanExit() { runCatching { startMark(Process.myPid()).delete() }; runCatching { stdioFile(Process.myPid()).delete() } }

    /** Redirect fd 1/2 to [stdioFile] (no-op if already a regular file, e.g. ROOT auto-start already wrote shellmain.log); returns a description (for logging) */
    fun redirectStdio(): String = runCatching {
        val cur = runCatching { android.system.Os.readlink("/proc/self/fd/2") }.getOrDefault("?")
        if (cur.startsWith("/data/")) return "保持 $cur"
        val f = stdioFile(Process.myPid()); f.parentFile?.mkdirs()
        val fd = android.system.Os.open(f.path, android.system.OsConstants.O_WRONLY or android.system.OsConstants.O_CREAT or android.system.OsConstants.O_APPEND, "644".toInt(8))
        android.system.Os.dup2(fd, 1); android.system.Os.dup2(fd, 2); android.system.Os.close(fd)
        System.setOut(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true))
        System.setErr(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.err), true))
        "原 $cur → ${f.path}"
    }.getOrElse { "Failed: ${it.javaClass.simpleName} ${it.message}" }

    /** Java uncaught exception: append to [crashFile] (the process is about to die; the App imports it later) */
    fun writeJavaCrash(thread: String, stack: String) {
        runCatching {
            crashFile(Process.myPid()).appendText(synchronized(fmt) { fmt.format(java.util.Date()) } +
                " 注入进程 pid=${Process.myPid()} uid=${Process.myUid()} 未捕获异常（线程 $thread）：\n$stack\n")
        }
    }

    /**
     * Shell command to grab logcat related to an injection process (runnable by the injection process uid 2000 / the App via Shizuku or su; shell has READ_LOGS).
     * Fetch main/system/crash/events logcat buffers after [sinceWallMs], filtered by pid or keywords: tombstone (DEBUG / crash_dump), libc Fatal,
     * AndroidRuntime FATAL, lmkd kills, avc denied in the shell domain, Shizuku user service, kill signals. When [pid] ≤ 0, filter by keywords only.
     */
    fun crashLogCmd(pid: Int, sinceWallMs: Long, maxLines: Int = 300): String {
        val t = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date(sinceWallMs))
        val byPid = if (pid > 0) "(^|[^0-9.:])$pid([^0-9]|\$)|" else ""
        val re = byPid + "crash_dump|tombstone|DEBUG +:|libc +:.*(Fatal|abort|FORTIFY)|AndroidRuntime|FATAL EXCEPTION|lowmemorykiller|lmkd|killinfo|" +
            "avc: +denied.*u:r:(shell|su|magisk)|ShizukuServer|UserService|micmask:injector|SIGKILL|SIGSEGV|SIGABRT|SIGBUS"
        return "logcat -d -b main,system,crash,events -v threadtime -T '$t' 2>&1 | grep -E '$re' | tail -n $maxLines"
    }

    private fun exec(cmd: String, timeoutMs: Long = 6000): String = runCatching {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val out = StringBuilder()
        val r = Thread { runCatching { p.inputStream.bufferedReader().use { br -> br.forEachLine { if (out.length < 96 * 1024) out.append(it).append('\n') } } } }
        r.start(); r.join(timeoutMs)
        if (r.isAlive) { p.destroy(); out.append("（超时 ${timeoutMs}ms，已截断）\n") }
        out.toString().trimEnd()
    }.getOrElse { "ERR ${it.javaClass.simpleName}: ${it.message}" }

    /**
     * At injection-process start (background thread): find the previous injection process that ended without cleaning up (crash / killed by system or user with kill -9 / killed by Shizuku),
     * write that process's shell-side logcat and the tail of its stdout/stderr into [crashFile] for the App to import into its own log when it connects. Returns the pid found.
     */
    fun capturePrevious(log: (Char, String) -> Unit): List<Int> {
        val me = Process.myPid()
        val found = ArrayList<Int>()
        val files = File(DIR).listFiles() ?: return found
        for (f in files) {
            val m = Regex("inj\\.(\\d+)\\.start").matchEntire(f.name) ?: continue
            val pid = m.groupValues[1].toInt()
            if (pid == me || alive(pid)) continue
            val started = runCatching { f.readText().trim().toLong() }.getOrDefault(f.lastModified())
            val lc = exec(crashLogCmd(pid, started - 1000))
            val so = stdioFile(pid).takeIf { it.exists() }?.let { s -> runCatching { s.readLines().takeLast(80).joinToString("\n") }.getOrDefault("") }.orEmpty()
            val n = lc.lines().count { it.isNotBlank() }
            runCatching {
                crashFile(pid).appendText(buildString {
                    append(synchronized(fmt) { fmt.format(java.util.Date()) }).append(" 上次注入进程 pid=").append(pid)
                    append(" 启动于 ").append(synchronized(fmt) { fmt.format(java.util.Date(started)) })
                    append(" 没有经过自清理就结束（崩溃 / 被 kill -9 / 被系统查杀；由新注入进程 pid=").append(me).append(" 发现）\n")
                    append("--- shell 侧 logcat（pid 或关键词，").append(n).append(" 行）---\n").append(lc.ifBlank { "（无匹配，可能日志缓冲已滚动）" }).append('\n')
                    if (so.isNotBlank()) append("--- stdout/stderr 尾部 ---\n").append(so).append('\n')
                })
            }
            runCatching { f.delete() }; runCatching { stdioFile(pid).delete() }
            log('W', "上次注入进程 pid=$pid 异常结束（未自清理），已抓取 shell 侧 logcat $n 行 → ${crashFile(pid).name}（App 连上后导入日志）")
            record("发现上次注入进程 pid=$pid 异常结束，logcat $n 行已存 ${crashFile(pid).name}")
            found += pid
        }
        // Delete leftover old stdio files from normal exits (no registration) along the way
        files.filter { it.name.startsWith("stdio.") }.forEach { s ->
            val pid = s.name.removePrefix("stdio.").removeSuffix(".log").toIntOrNull() ?: return@forEach
            if (pid != me && !alive(pid) && !startMark(pid).exists()) runCatching { s.delete() }
        }
        return found
    }

    /** Whether the App's main process is still alive: /proc/<pid> exists and the process name is the package name */
    fun appAlive(pid: Int, pkg: String): Boolean = runCatching {
        File("/proc/$pid/cmdline").readBytes().takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8) == pkg
    }.getOrDefault(false)

    /** Whether the App process is frozen by the system (cgroup v2 freezer, cached-app freezing): true / false / null (unreadable) */
    fun appFrozen(pid: Int, uid: Int): Boolean? = runCatching {
        val f = File("/sys/fs/cgroup/uid_$uid/pid_$pid/cgroup.freeze")
        if (!f.exists()) null else f.readText().trim() == "1"
    }.getOrNull()

    /**
     * round10 P0: determine whether the App is frozen via multiple paths and return the basis that matched (for logging); null = not detected / unreadable.
     * Used only as a diagnostic and as a basis for "do not exit while idle"; whether to withdraw injection while injecting depends only on whether the App process / token still exist (OEM-owned freeze mechanisms such as vivo OriginOS often cannot be read).
     *  1. cgroup v2: /sys/fs/cgroup/uid_x/pid_y/cgroup.freeze = 1, or find frozen 1 in cgroup.freeze / cgroup.events via the 0:: path from /proc/pid/cgroup;
     *  2. cgroup v1 freezer: the freezer path in /proc/pid/cgroup contains frozen, or freezer.state = FROZEN;
     *  3. main thread /proc/pid/wchan is do_freezer_trap / __refrigerator / freezer-related (inferred; OEM freezes often land here too).
     */
    fun appFrozenWhy(pid: Int, uid: Int): String? {
        if (appFrozen(pid, uid) == true) return "cgroup.freeze=1"
        runCatching {
            for (line in File("/proc/$pid/cgroup").readLines()) {
                val parts = line.split(":", limit = 3)
                if (parts.size < 3) continue
                val ctl = parts[1]; val path = parts[2]
                if (ctl.isEmpty()) {
                    val d = File("/sys/fs/cgroup$path")
                    if (runCatching { File(d, "cgroup.freeze").readText().trim() == "1" }.getOrDefault(false)) return "cgroup v2 $path freeze=1"
                    if (runCatching { File(d, "cgroup.events").readLines().any { it.trim() == "frozen 1" } }.getOrDefault(false)) return "cgroup v2 $path frozen"
                } else if (ctl.split(",").contains("freezer")) {
                    if (path.contains("frozen", ignoreCase = true)) return "freezer v1 $path"
                    val st = runCatching { File("/sys/fs/cgroup/freezer$path/freezer.state").readText().trim() }.getOrNull()
                    if (st == "FROZEN" || st == "FREEZING") return "freezer v1 $path $st"
                }
            }
        }
        runCatching {
            val w = File("/proc/$pid/wchan").readText().trim()
            if (w.contains("freezer", true) || w.contains("refrigerator", true) || w.contains("frozen", true)) return "wchan=$w"
        }
        return null
    }
}

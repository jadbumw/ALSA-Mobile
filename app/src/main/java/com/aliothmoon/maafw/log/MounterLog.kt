package com.aliothmoon.maafw.log

import android.os.Build
import android.os.Process
import android.util.Log
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 挂载器日志：App 自身、proot 会话、崩溃现场、ALAS 日志镜像与运行上下文统一写入
 * `log/mounter/yyyy-MM-dd_mounter.log`
 *
 * 用 object 是因为写入方跨 DI 边界：MaaFwApp 启动早期、CrashHandler、ProotHost 的
 * stdout/stderr drain 线程、ALAS 日志镜像与 Timber 的 FileLogTree 都要写同一份日志。
 * 每条记录同步落盘并 flush，崩溃时不会丢最后一段现场。
 *
 * 写入方向是单向的：挂载器日志会收录 ALAS 日志以及 task / action / scene / load 摘要，
 * 但 ALAS 目录下的原生日志文件不做任何改动。
 */
object MounterLog {
    private val lock = ReentrantLock()
    @Volatile
    private var logDir: File? = null
    private var stream: BufferedOutputStream? = null
    private var streamDate: LocalDate? = null

    fun init(rootLogDir: File) {
        lock.withLock {
            val dir = File(rootLogDir, MounterLogFormat.DIR_NAME)
            dir.mkdirs()
            logDir = dir
            closeLocked()
            pruneOldLocked(dir, LocalDate.now())
        }
    }

    fun dir(): File? = logDir

    /** 会话头写在当天文件最前面；App 每次启动调用一次 */
    fun sessionHeader(versionName: String, versionCode: Int, buildType: String) {
        event("INFO", "system", "===== mounter log session start =====")
        event(
            "INFO",
            "system",
            "app=$versionName($versionCode) $buildType | pid=${Process.myPid()} | " +
                "device=${Build.MANUFACTURER} ${Build.MODEL} | android=${Build.VERSION.RELEASE} " +
                "(API ${Build.VERSION.SDK_INT}) | abi=${Build.SUPPORTED_ABIS.joinToString(",")} | " +
                "tz=${TimeZone.getDefault().id}",
        )
        event(
            "INFO",
            "system",
            "format=yyyy-MM-dd HH:mm:ss.SSS | LEVEL | source | message | " +
                "retention=${LogRetention.KEEP_DAYS} calendar days (today + previous two)",
        )
    }

    /** Timber FileLogTree 入口 */
    fun submit(priority: Int, tag: String?, message: String, throwable: Throwable?) {
        val level = when (priority) {
            Log.VERBOSE, Log.DEBUG -> "DEBUG"
            Log.INFO -> "INFO"
            Log.WARN -> "WARNING"
            Log.ERROR, Log.ASSERT -> "ERROR"
            else -> "INFO"
        }
        write(level, tag, message, throwable?.stackTraceToString())
    }

    fun event(level: String, source: String, message: String, timestamp: String? = null) {
        write(level, source, message, null, timestamp)
    }

    /**
     * 镜像 ALAS 日志：保留 ALAS 原时间戳、级别与消息，source 用 `alas` / `alas-runner` / `alas-gui`
     *
     * 只写挂载器日志，不回写 ALAS 文件，因此 ALAS 日志不会反向混入挂载器内容
     */
    fun alas(source: String, timestamp: String?, level: String, message: String) {
        write(level, source, message, null, timestamp)
    }

    /** proot stdout/stderr 的原始行，不加解释、不丢内容 */
    fun raw(source: String, line: String) {
        write("RAW", source, line, null)
    }

    fun crash(thread: Thread, throwable: Throwable) {
        write(
            "ERROR",
            "crash",
            "FATAL EXCEPTION thread=${thread.name}",
            throwable.stackTraceToString(),
        )
    }

    private fun write(
        level: String,
        source: String?,
        message: String?,
        stackTrace: String?,
        timestamp: String? = null,
    ) {
        lock.withLock {
            runCatching {
                val now = System.currentTimeMillis()
                val dir = logDir ?: return
                val ts = timestamp?.takeIf { it.isNotBlank() }
                    ?: MounterLogFormat.formatTimestamp(now)
                // ALAS 行沿用 ALAS 自己的时间戳，跨零点时仍落到对应日期的文件
                val date = MounterLogFormat.parseDatePrefix(ts)
                    ?: Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
                ensureStreamLocked(dir, date)
                val out = stream ?: return
                val lines = MounterLogFormat.formatRecords(
                    timestamp = ts,
                    level = level,
                    source = source.orEmpty(),
                    message = message,
                    stackTrace = stackTrace,
                )
                lines.forEach { line ->
                    out.write(line.toByteArray(Charsets.UTF_8))
                    out.write('\n'.code)
                }
                out.flush()
            }.onFailure {
                Log.w(TAG, "Failed to write mounter log", it)
                closeLocked()
            }
        }
    }

    private fun ensureStreamLocked(dir: File, date: LocalDate) {
        if (stream != null && streamDate == date) return
        closeLocked()
        pruneOldLocked(dir, date)
        val file = File(dir, MounterLogFormat.fileName(date))
        file.parentFile?.mkdirs()
        stream = BufferedOutputStream(FileOutputStream(file, true), BUFFER_SIZE)
        streamDate = date
    }

    private fun pruneOldLocked(dir: File, today: LocalDate) {
        val cutoff = LogRetention.cutoffDay(today)
        runCatching {
            dir.listFiles()
                ?.filter { it.isFile }
                ?.forEach { file ->
                    val date = MounterLogFormat.dateOfLogFile(file.name) ?: return@forEach
                    if (date.isBefore(cutoff)) file.delete()
                }
        }
    }

    private fun closeLocked() {
        runCatching { stream?.close() }
        stream = null
        streamDate = null
    }

    private const val TAG = "MounterLog"
    private const val BUFFER_SIZE = 16 * 1024
}
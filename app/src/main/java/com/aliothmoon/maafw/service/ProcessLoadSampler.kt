package com.aliothmoon.maafw.service

import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream

/**
 * 一次 /proc 负载快照（累计 CPU tick + 常驻内存），同时给 App 进程与特权 shell 进程使用。
 *
 * CPU 用累计 tick 差值计算，调用方保存上一份快照即可，不需要特权侧自己 sleep 采样；
 * 内存用 statm 的常驻页数（RSS），跨进程可读且足够轻量。
 */
data class ProcessLoadSample(
    val totalTicks: Long,
    val appTicks: Long,
    val appRssKb: Long,
    val gameTicks: Long,
    val gameRssKb: Long,
    val appProcesses: Int,
    val gameProcesses: Int,
    val source: String = "local",
) {
    fun toJson(): String = JSONObject().apply {
        put("total_ticks", totalTicks)
        put("app_ticks", appTicks)
        put("app_rss_kb", appRssKb)
        put("game_ticks", gameTicks)
        put("game_rss_kb", gameRssKb)
        put("app_processes", appProcesses)
        put("game_processes", gameProcesses)
        put("source", source)
    }.toString()

    companion object {
        fun fromJson(raw: String): ProcessLoadSample? = runCatching {
            val j = JSONObject(raw)
            ProcessLoadSample(
                totalTicks = j.optLong("total_ticks"),
                appTicks = j.optLong("app_ticks"),
                appRssKb = j.optLong("app_rss_kb"),
                gameTicks = j.optLong("game_ticks"),
                gameRssKb = j.optLong("game_rss_kb"),
                appProcesses = j.optInt("app_processes"),
                gameProcesses = j.optInt("game_processes"),
                source = j.optString("source", "privileged"),
            )
        }.getOrNull()
    }
}

object ProcessLoadSampler {
    const val APP_PACKAGE = "com.alsamobile"
    const val GAME_PACKAGE = "com.bilibili.azurlane"

    /**
     * 扫描 /proc，汇总「本应用（含 proot/python 等同 UID 进程、:service 特权进程）」与
     * 「碧蓝航线（含 :pushservice 子进程）」的 CPU tick 和内存。
     * 无权限读取的进程会跳过，不抛异常。
     */
    fun sample(
        appUid: Int,
        appPackage: String = APP_PACKAGE,
        gamePackage: String = GAME_PACKAGE,
        source: String = "local",
    ): ProcessLoadSample {
        val pageSizeKb = runCatching {
            Os.sysconf(OsConstants._SC_PAGESIZE) / 1024L
        }.getOrDefault(4L).coerceAtLeast(1L)

        val totalTicks = readPrefix(File("/proc/stat"), 8192)
            ?.let(::parseTotalCpuTicks) ?: 0L
        var appTicks = 0L
        var appRssKb = 0L
        var appProcesses = 0
        var gameTicks = 0L
        var gameRssKb = 0L
        var gameProcesses = 0

        val procDirs = runCatching {
            File("/proc").listFiles { file -> file.isDirectory && file.name.all { it.isDigit() } }
        }.getOrNull() ?: emptyArray()

        for (dir in procDirs) {
            // status 权限不足（hidepid / SELinux）直接跳过，不再读其它文件
            val status = readPrefix(File(dir, "status"), 2048) ?: continue
            val uid = parseUid(status)
            val cmdline = readPrefix(File(dir, "cmdline"), 512)
                ?.replace('\u0000', ' ')
                ?.trim()
                .orEmpty()
            val isGame = cmdline == gamePackage || cmdline.startsWith("$gamePackage:")
            val isApp = !isGame && (
                uid == appUid ||
                    cmdline == appPackage ||
                    cmdline.startsWith("$appPackage:")
                )
            if (!isApp && !isGame) continue

            val ticks = readPrefix(File(dir, "stat"), 512)?.let(::parseStatTicks) ?: 0L
            val rssKb = readPrefix(File(dir, "statm"), 128)?.let { parseRssKb(it, pageSizeKb) } ?: 0L
            if (isGame) {
                gameProcesses++
                gameTicks += ticks
                gameRssKb += rssKb
            } else {
                appProcesses++
                appTicks += ticks
                appRssKb += rssKb
            }
        }
        return ProcessLoadSample(
            totalTicks = totalTicks,
            appTicks = appTicks,
            appRssKb = appRssKb,
            gameTicks = gameTicks,
            gameRssKb = gameRssKb,
            appProcesses = appProcesses,
            gameProcesses = gameProcesses,
            source = source,
        )
    }

    /** /proc/stat 首行 cpu 总计（user..steal 八项，guest 已计入 user 不重复加） */
    internal fun parseTotalCpuTicks(stat: String): Long {
        val line = stat.lineSequence().firstOrNull { it.startsWith("cpu ") } ?: return 0L
        return line.trim().split(WHITESPACE).drop(1).take(8)
            .sumOf { it.toLongOrNull() ?: 0L }
    }

    /** /proc/<pid>/stat 取 utime + stime（跳过 comm 字段，兼容进程名含空格/括号） */
    internal fun parseStatTicks(stat: String): Long? {
        val close = stat.lastIndexOf(')')
        if (close < 0) return null
        val fields = stat.substring(close + 1).trim().split(WHITESPACE)
        if (fields.size <= 12) return null
        val utime = fields[11].toLongOrNull() ?: return null
        val stime = fields[12].toLongOrNull() ?: return null
        return utime + stime
    }

    internal fun parseUid(status: String): Int? {
        val line = status.lineSequence().firstOrNull { it.startsWith("Uid:") } ?: return null
        return line.substringAfter("Uid:").trim().split(WHITESPACE).firstOrNull()?.toIntOrNull()
    }

    internal fun parseRssKb(statm: String, pageSizeKb: Long): Long {
        val resident = statm.trim().split(WHITESPACE).getOrNull(1)?.toLongOrNull() ?: return 0L
        return resident * pageSizeKb
    }

    private fun readPrefix(file: File, maxBytes: Int): String? = runCatching {
        if (!file.exists()) return@runCatching null
        FileInputStream(file).use { input ->
            val buf = ByteArray(maxBytes)
            val n = input.read(buf)
            if (n <= 0) null else String(buf, 0, n, Charsets.UTF_8)
        }
    }.getOrNull()

    private val WHITESPACE = Regex("\\s+")
}
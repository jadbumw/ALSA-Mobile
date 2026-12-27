package com.aliothmoon.maafw.proot

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ALAS_TASK_LINE_REGEX = Regex("""\[Task]\s+([^\s(]+)\s*\(""")
private val ALAS_LOG_TIME_REGEX = Regex("""^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2})""")
private val ALAS_LOG_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

/**
 * 从 ALAS 日志行里取最后一个 `[Task] <Name> (Enable, ...)` 的任务名。
 * [notBeforeEpochMs] 给出时只接受该时刻之后的日志（新一次 runner 启动），
 * 避免 app 重启/重新启动任务时把上一轮残留的旧任务名当成当前任务。
 */
internal fun extractAlasTaskName(lines: List<String>, notBeforeEpochMs: Long? = null): String? {
    for (line in lines.asReversed()) {
        val match = ALAS_TASK_LINE_REGEX.find(line) ?: continue
        if (notBeforeEpochMs != null) {
            val lineAt = parseAlasLogLineEpochMs(line) ?: continue
            // 允许 2s 的日志/启动时间取整误差
            if (lineAt + 2_000L < notBeforeEpochMs) continue
        }
        val name = match.groupValues[1].trim()
        if (name.isNotEmpty()) return name
    }
    return null
}

internal fun parseAlasLogLineEpochMs(line: String): Long? {
    val match = ALAS_LOG_TIME_REGEX.find(line) ?: return null
    return runCatching {
        LocalDateTime.parse(match.groupValues[1], ALAS_LOG_TIME_FORMAT)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
    }.getOrNull()
}

/**
 * wrapper `/status` 同时给出 `started_epoch`（推荐，时区无关）与 `started_at` ISO 字符串；
 * 旧版本 wrapper 只有 `started_at`，按本机时区兜底解析。
 */
internal fun parseRunnerStartedAtEpochMs(
    startedEpochSeconds: Double?,
    startedAtIso: String?,
): Long? {
    if (startedEpochSeconds != null && startedEpochSeconds.isFinite() && startedEpochSeconds > 0) {
        return (startedEpochSeconds * 1000.0).toLong()
    }
    val iso = startedAtIso?.trim().orEmpty()
    if (iso.isEmpty()) return null
    return runCatching {
        LocalDateTime.parse(iso).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrNull()
}

/** 运行时长：不足一天显示 HH:MM:SS，超过一天显示 Xd HH:MM:SS */
internal fun formatRunTime(elapsedMs: Long): String {
    val totalSeconds = elapsedMs.coerceAtLeast(0L) / 1000L
    val days = totalSeconds / 86_400L
    val hours = (totalSeconds % 86_400L) / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (days > 0) {
        String.format(Locale.US, "%dd %02d:%02d:%02d", days, hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }
}
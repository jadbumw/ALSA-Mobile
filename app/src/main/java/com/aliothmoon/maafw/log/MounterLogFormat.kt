package com.aliothmoon.maafw.log

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 挂载器日志的统一文本格式：
 *
 * `yyyy-MM-dd HH:mm:ss.SSS | LEVEL | source | message`
 *
 * - LEVEL：DEBUG / INFO / WARNING / ERROR / RAW（proot 与未带级别的原始输出）
 * - source：host（阶段迁移）、proot-out / proot-err（子进程输出）、crash（未捕获异常）、
 *   system（会话头）、Timber 的 tag；`alas` / `alas-runner` / `alas-gui` 为 ALAS 日志镜像；
 *   `task` / `action` / `scene` / `load` 为挂载器记录的任务、动作、场景与负载摘要
 * - 多行消息与堆栈按行展开，每行都带同一时间、级别和来源，方便 grep 与日志页着色
 */
object MounterLogFormat {
    const val DIR_NAME = "mounter"
    const val FILE_SUFFIX = "_mounter.log"

    private const val DATE_LENGTH = 10
    private const val MAX_SOURCE_LENGTH = 24
    private val TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val DATE = DateTimeFormatter.ISO_LOCAL_DATE

    fun formatTimestamp(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).format(TIMESTAMP)

    fun fileName(date: LocalDate): String = "$date$FILE_SUFFIX"

    fun dateOfLogFile(name: String): LocalDate? {
        if (!name.endsWith(FILE_SUFFIX)) return null
        return parseDatePrefix(name)
    }

    fun isLogFileName(name: String): Boolean = dateOfLogFile(name) != null

    fun parseDatePrefix(name: String): LocalDate? {
        if (name.length < DATE_LENGTH) return null
        return runCatching { LocalDate.parse(name.substring(0, DATE_LENGTH), DATE) }.getOrNull()
    }

    fun dateOfTimestamp(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()

    fun cleanSource(raw: String?): String {
        val cleaned = raw.orEmpty().trim()
            .replace('|', '_')
            .replace(SOURCE_WHITESPACE, "_")
        return cleaned.ifEmpty { "app" }.take(MAX_SOURCE_LENGTH)
    }

    fun formatRecords(
        timestamp: String,
        level: String,
        source: String,
        message: String?,
        stackTrace: String? = null,
    ): List<String> {
        val prefix = "$timestamp | $level | ${cleanSource(source)} | "
        val lines = ArrayList<String>()
        val messageText = message.orEmpty().replace("\r\n", "\n").replace('\r', '\n')
        messageText.split('\n').forEach { lines += prefix + it }
        stackTrace?.takeIf { it.isNotBlank() }?.trimEnd()?.replace("\r\n", "\n")?.replace('\r', '\n')
            ?.split('\n')?.forEach { lines += prefix + it }
        return lines
    }

    private val SOURCE_WHITESPACE = Regex("\\s+")
}
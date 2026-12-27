package com.aliothmoon.maafw.log

import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** 一条待打进 zip 的日志：entryName 决定压缩包里的目录结构 */
data class LogExportEntry(
    val file: File,
    val entryName: String,
)

/**
 * 挑出要打进 zip 的文件；不删源、不写盘，纯函数好测。
 *
 * 两类导出与 [LogCleaner] 共用同一保留窗口（今天 + 前两天），即使清理尚未运行，
 * 导出也不会夹带更早的日志。
 */
object LogExportCollector {

    /** ALAS 日志：zip 条目镜像官方 issue 的 `log/xxx` 相对路径 */
    fun collectAlas(
        alasLogDir: File,
        today: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<LogExportEntry> {
        val cutoffDay = LogRetention.cutoffDay(today)
        val dated = alasLogDir.listFiles()
            ?.filter { it.isFile && AlasLogSource.isDailyLogName(it.name) }
            ?.filter { file ->
                val date = MounterLogFormat.parseDatePrefix(file.name) ?: return@filter false
                !date.isBefore(cutoffDay)
            }
            ?.sortedBy { it.name }
            .orEmpty()
            .map { file ->
                LogExportEntry(
                    file = file,
                    entryName = "log/" + file.relativeTo(alasLogDir).invariantSeparatorsPath,
                )
            }
        val errors = File(alasLogDir, "error").listFiles()
            ?.filter { it.isDirectory && it.name.all(Char::isDigit) }
            ?.filter { dir ->
                val ts = dir.name.toLongOrNull() ?: return@filter false
                !MounterLogFormat.dateOfTimestamp(ts, zone).isBefore(cutoffDay)
            }
            ?.sortedBy { it.name }
            ?.flatMap { dir ->
                dir.walkTopDown()
                    .filter { it.isFile }
                    .sortedBy { it.relativeTo(dir).invariantSeparatorsPath }
                    .map { file ->
                        LogExportEntry(
                            file = file,
                            entryName = "log/" + file.relativeTo(alasLogDir).invariantSeparatorsPath,
                        )
                    }
                    .toList()
            }
            .orEmpty()
        return dated + errors
    }

    /**
     * 挂载器日志：`log/mounter/yyyy-MM-dd_mounter.log` 走 `mounter/` 前缀；
     * 近 3 天 ALAS 原生日志与错误现场作为附件走 `alas/` 前缀（内容原样，仅挂载器包含它们）；
     * `debug/` 下近 3 天的启动诊断作为附件走 `diagnostics/` 前缀
     */
    fun collectMounter(
        mounterDir: File,
        diagnosticsDir: File,
        today: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
        alasLogDir: File? = null,
    ): List<LogExportEntry> {
        val cutoffDay = LogRetention.cutoffDay(today)
        val cutoffStart = LogRetention.dayStartMillis(cutoffDay, zone)
        val logs = mounterDir.listFiles()
            ?.filter { it.isFile && MounterLogFormat.isLogFileName(it.name) }
            ?.filter { file ->
                val date = MounterLogFormat.dateOfLogFile(file.name) ?: return@filter false
                !date.isBefore(cutoffDay)
            }
            ?.sortedBy { it.name }
            .orEmpty()
            .map { file ->
                LogExportEntry(
                    file = file,
                    entryName = "${MounterLogFormat.DIR_NAME}/${file.name}",
                )
            }
        val diagnostics = if (diagnosticsDir.isDirectory) {
            diagnosticsDir.walkTopDown()
                .filter { it.isFile && it.lastModified() >= cutoffStart }
                .sortedBy { it.relativeTo(diagnosticsDir).invariantSeparatorsPath }
                .map { file ->
                    LogExportEntry(
                        file = file,
                        entryName = "diagnostics/" + file.relativeTo(diagnosticsDir).invariantSeparatorsPath,
                    )
                }
                .toList()
        } else {
            emptyList()
        }
        val alas = alasLogDir?.let { dir ->
            collectAlas(dir, today, zone).map { entry ->
                entry.copy(entryName = "alas/${entry.entryName}")
            }
        }.orEmpty()
        return logs + diagnostics + alas
    }
}
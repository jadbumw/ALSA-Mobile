package com.aliothmoon.maafw.log

import timber.log.Timber
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class LogCleanupSummary(
    val deleted: Int = 0,
    val freedBytes: Long = 0L,
    val alasDeleted: Int = 0,
    val mounterDeleted: Int = 0,
    val diagnosticsDeleted: Int = 0,
    val legacyDeleted: Int = 0,
)

/**
 * 日志保留策略的唯一执行者：ALAS 日志与挂载器日志各保留近 3 天（今天 + 前两天），
 * 更早的自动删除；旧版的 app.log / proot/session.log / crash / export 也一并清掉。
 *
 * debug/ 下的启动诊断文件不是用户查看的第三类日志，只作为挂载器导出的诊断附件；
 * 这里同样按保留窗口清理，避免无限增长。
 */
class LogCleaner(
    private val alasLogSource: AlasLogSource,
    private val mounterDir: File,
    private val rootLogDir: File,
    private val diagnosticsDir: File,
) {

    /** 返回清理统计，方便测试和挂载器日志记录；失败项静默跳过，不阻塞启动 */
    fun cleanOutdated(
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): LogCleanupSummary {
        val cutoffDay = LogRetention.cutoffDay(today)
        val cutoffStart = LogRetention.dayStartMillis(cutoffDay, zone)
        var deleted = 0
        var freedBytes = 0L
        var alasDeleted = 0
        var mounterDeleted = 0
        var diagnosticsDeleted = 0
        var legacyDeleted = 0

        // 1) ALAS 日志：按天 txt 按文件名日期，error/<ms> 按目录名时间戳折算到本地自然日
        alasLogSource.dailyLogs().forEach { file ->
            val date = MounterLogFormat.parseDatePrefix(file.name) ?: return@forEach
            if (date.isBefore(cutoffDay)) {
                val size = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deleted++
                    freedBytes += size
                    alasDeleted++
                }
            }
        }
        alasLogSource.errorDirs().forEach { dir ->
            val ts = dir.name.toLongOrNull() ?: return@forEach
            val date = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
            if (date.isBefore(cutoffDay)) {
                val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                if (runCatching { dir.deleteRecursively() }.getOrDefault(false)) {
                    deleted++
                    freedBytes += size
                    alasDeleted++
                }
            }
        }

        // 2) 挂载器日志：yyyy-MM-dd_mounter.log 按文件名日期
        mounterDir.listFiles()
            ?.filter { it.isFile && MounterLogFormat.isLogFileName(it.name) }
            ?.forEach { file ->
                val date = MounterLogFormat.dateOfLogFile(file.name) ?: return@forEach
                if (date.isBefore(cutoffDay)) {
                    val size = file.length()
                    if (runCatching { file.delete() }.getOrDefault(false)) {
                        deleted++
                        freedBytes += size
                        mounterDeleted++
                    }
                }
            }

        // 3) debug/ 诊断附件：没有按天文件名，按 mtime 是否早于保留窗口起点清理
        if (diagnosticsDir.isDirectory) {
            val expired = diagnosticsDir.walkTopDown()
                .filter { it.isFile && it.lastModified() < cutoffStart }
                .toList()
            expired.forEach { file ->
                val size = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deleted++
                    freedBytes += size
                    diagnosticsDeleted++
                }
            }
            // 清掉清空的子目录，保留 debug/ 根目录
            diagnosticsDir.walkTopDown()
                .filter { it.isDirectory && it != diagnosticsDir && it.listFiles().isNullOrEmpty() }
                .sortedByDescending { it.path.length }
                .forEach { runCatching { it.delete() } }
        }

        // 4) 旧版日志文件已不再写入，也不属于新的两类日志，直接移除，避免残留占空间
        legacyFiles().forEach { file ->
            val size = if (file.isFile) file.length() else 0L
            val removed = if (file.isDirectory) {
                runCatching { file.deleteRecursively() }.getOrDefault(false)
            } else {
                runCatching { file.delete() }.getOrDefault(false)
            }
            if (removed) {
                deleted++
                freedBytes += size
                legacyDeleted++
            }
        }
        runCatching {
            File(rootLogDir, "proot").takeIf { it.isDirectory && it.listFiles().isNullOrEmpty() }?.delete()
        }

        Timber.i(
            "LogCleaner: 保留近 %d 天，删除 %d 项（ALAS %d / 挂载器 %d / 诊断 %d / 旧版 %d），释放 %s",
            LogRetention.KEEP_DAYS,
            deleted,
            alasDeleted,
            mounterDeleted,
            diagnosticsDeleted,
            legacyDeleted,
            formatBytes(freedBytes),
        )
        return LogCleanupSummary(
            deleted = deleted,
            freedBytes = freedBytes,
            alasDeleted = alasDeleted,
            mounterDeleted = mounterDeleted,
            diagnosticsDeleted = diagnosticsDeleted,
            legacyDeleted = legacyDeleted,
        )
    }

    private fun legacyFiles(): List<File> {
        val result = ArrayList<File>()
        rootLogDir.listFiles()
            ?.filter { it.isFile && LEGACY_APP_LOG.matches(it.name) }
            ?.let(result::addAll)
        File(rootLogDir, "proot/session.log").takeIf { it.isFile }?.let(result::add)
        File(rootLogDir, "crash").takeIf { it.isDirectory }?.let(result::add)
        val exportDir = File(rootLogDir, "export")
        if (exportDir.isDirectory) {
            exportDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".zip")) result += file
            }
        }
        return result
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024 -> "${bytes / 1024} KB"
        else -> "${bytes / 1024 / 1024} MB"
    }

    private companion object {
        /** 旧版 AppLogWriter 的 app.log / app.<n>.log */
        val LEGACY_APP_LOG = Regex("""app(\.\d+)?\.log""")
    }
}
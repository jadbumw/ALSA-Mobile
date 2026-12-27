package com.aliothmoon.maafw.log

import android.content.Context
import java.io.File

/**
 * ALAS 侧日志目录（proot 内 `/opt/alas/log`，实体在内部存储 rootfs 下）的唯一访问口
 *
 * ALAS 自己和官方格式都不改：按天文件 `yyyy-MM-dd_{config}.txt`（alas / runner / gui）
 * 与 `error/<毫秒时间戳>/` 原样读取、原样导出；env_fix.txt、gui.out、wrapper.lock 等运行期
 * 辅助文件不算按天日志，不进列表也不导出。
 *
 * App 进程直接可读，不走 wrapper HTTP：wrapper 的 /logs 只服务 mtime 最新的一个 txt，
 * 历史 txt 与 error 现场根本拿不到；路径拼法与 `ProotHost` 的 alasDir 一致
 */
class AlasLogSource(private val logDir: File) {

    constructor(context: Context) : this(File(context.filesDir, "rootfs/opt/alas/log"))

    fun logDir(): File = logDir

    /** 按天日志 `yyyy-MM-dd_{config}.txt`，mtime 倒序 */
    fun dailyLogs(): List<File> = runCatching {
        logDir.listFiles()
            ?.filter { it.isFile && isDailyLogName(it.name) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }.getOrDefault(emptyList())

    /** 错误现场 `error/<毫秒时间戳>/`，时间戳倒序；名字非纯数字的目录不收 */
    fun errorDirs(): List<File> = runCatching {
        File(logDir, "error").listFiles()
            ?.filter { it.isDirectory && it.name.all(Char::isDigit) }
            ?.sortedByDescending { it.name.toLongOrNull() ?: 0L }
            .orEmpty()
    }.getOrDefault(emptyList())

    /** 按名单取按天日志；拒绝路径段，防路由参数越出日志目录 */
    fun dailyFile(name: String): File? =
        name.takeIf { isDailyLogName(it) && !it.contains('/') && !it.contains("..") }
            ?.let { File(logDir, it) }
            ?.takeIf { it.isFile }

    /** 按目录名取错误现场；同样是路由参数，先验纯数字 */
    fun errorDir(name: String): File? =
        name.takeIf { it.isNotBlank() && it.all(Char::isDigit) }
            ?.let { File(File(logDir, "error"), it) }
            ?.takeIf { it.isDirectory }

    companion object {
        /** ALAS 真正的按天日志：`yyyy-MM-dd_*.txt`；env_fix.txt 之类的辅助文件不算 */
        private val DAILY_LOG_NAME = Regex("""^\d{4}-\d{2}-\d{2}_.+\.txt$""")

        fun isDailyLogName(name: String): Boolean = DAILY_LOG_NAME.matches(name)
    }
}
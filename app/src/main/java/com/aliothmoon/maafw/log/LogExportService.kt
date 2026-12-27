package com.aliothmoon.maafw.log

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.aliothmoon.maafw.MaaDispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 两类导出各自打包、各自管理旧 zip；底部 sheet 按这个类型决定标题与产物 */
enum class LogExportKind(val filePrefix: String) {
    /**
     * ALAS 日志：zip 条目镜像官方 issue 的 `log/xxx`，保持 ALAS 原始内容与格式
     * （不夹带挂载器日志）
     */
    ALAS("alas_logs_"),

    /** 挂载器日志：近 3 天 `mounter/`、`alas/`、`diagnostics/` 文件，外加设备属性 */
    MOUNTER("mounter_logs_"),
}

/**
 * 把最近 3 天的日志打成 zip 交出去
 *
 * 临时 zip 放在 cacheDir（不再塞进 log/ 目录，避免占日志空间/被再次打包）；
 * 用户选保存位置后由系统 SAF 写入其指定的地址，也可以直接走分享面板发给别人。
 * 不删源：导完仍留在设备上，过期自动清理仍按 3 天窗口执行。
 */
class LogExportService(
    private val context: Context,
    private val mounterDir: () -> File,
    private val diagnosticsDir: () -> File,
    private val alasLogDir: () -> File,
) {

    /** 返回 null = 没有可导出的日志，或打包失败 */
    suspend fun exportZip(kind: LogExportKind): File? = withContext(MaaDispatchers.IO) {
        val today = LocalDate.now(ZoneId.systemDefault())
        val entries = when (kind) {
            LogExportKind.ALAS -> LogExportCollector.collectAlas(alasLogDir(), today)
            LogExportKind.MOUNTER -> LogExportCollector.collectMounter(
                mounterDir = mounterDir(),
                diagnosticsDir = diagnosticsDir(),
                today = today,
                alasLogDir = alasLogDir(),
            )
        }
        if (entries.isEmpty()) {
            Timber.w("没有可导出的日志：%s", kind)
            return@withContext null
        }
        runCatching {
            val dir = File(context.cacheDir, EXPORT_DIR_NAME).apply { mkdirs() }
            // 只留最新一份：旧包对用户没用，留着纯占空间
            dir.listFiles()?.forEach { it.delete() }
            val zip = File(dir, "${kind.filePrefix}${STAMP.format(Date())}.zip")
            writeZip(kind, zip, entries)
            zip
        }.onFailure { Timber.w(it, "导出日志失败：%s", kind) }.getOrNull()
    }

    suspend fun shareIntent(kind: LogExportKind): Intent? = exportZip(kind)?.let(::createShareIntent)

    /** 写进用户经 SAF 选的位置；成功返回显示名。临时 zip 写完即删，不在 cache 里留副本 */
    suspend fun exportTo(kind: LogExportKind, target: Uri): String? = withContext(MaaDispatchers.IO) {
        val zip = exportZip(kind) ?: return@withContext null
        try {
            runCatching {
                context.contentResolver.openOutputStream(target)?.use { out ->
                    zip.inputStream().use { it.copyTo(out) }
                } ?: return@runCatching null
                displayName(target) ?: zip.name
            }.onFailure { Timber.w(it, "写入导出目标失败：%s", target) }.getOrNull()
        } finally {
            zip.delete()
        }
    }

    fun suggestedFileName(kind: LogExportKind): String = "${kind.filePrefix}${STAMP.format(Date())}.zip"

    private fun writeZip(kind: LogExportKind, zip: File, entries: List<LogExportEntry>) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(zip))).use { out ->
            // getprop 常驻附在挂载器包：ROM 差异是排障时最先要问的；ALAS 包按官方 issue 格式不附
            if (kind == LogExportKind.MOUNTER) appendDeviceProperties(out)
            entries.forEach { entryInfo ->
                val entry = ZipEntry(entryInfo.entryName)
                entry.time = entryInfo.file.lastModified()
                out.putNextEntry(entry)
                entryInfo.file.inputStream().use { it.copyTo(out, BUFFER_SIZE) }
                out.closeEntry()
            }
        }
    }

    /** 取不到就跳过：少一份设备属性不该让整个导出失败 */
    private fun appendDeviceProperties(out: ZipOutputStream) {
        runCatching {
            val process = Runtime.getRuntime().exec("getprop")
            out.putNextEntry(ZipEntry(PROPERTIES_ENTRY))
            process.inputStream.use { it.copyTo(out, BUFFER_SIZE) }
            out.closeEntry()
            process.waitFor()
        }.onFailure { Timber.w(it, "收集设备属性失败") }
    }

    /** 走 FileProvider 而非 file://：API 24 起后者直接抛 FileUriExposedException */
    private fun createShareIntent(zip: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zip)
        return Intent(Intent.ACTION_SEND).apply {
            type = MIME_ZIP
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, context.getString(com.aliothmoon.maafw.R.string.log_export_subject))
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
    }.getOrNull()

    private companion object {
        const val EXPORT_DIR_NAME = "log-export"
        const val PROPERTIES_ENTRY = "properties.txt"
        const val MIME_ZIP = "application/zip"
        const val BUFFER_SIZE = 8 * 1024

        val STAMP = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    }
}
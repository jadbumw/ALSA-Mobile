package com.aliothmoon.maafw.log

import android.util.Log
import java.io.File
import java.time.LocalDate

/**
 * 挂载器日志目录（`log/mounter`）扫描：只认 `yyyy-MM-dd_mounter.log`，按日期倒序
 */
object MounterLogScanner {

    fun scan(mounterDir: File): List<File> = runCatching {
        mounterDir.listFiles()
            ?.filter { it.isFile && MounterLogFormat.isLogFileName(it.name) }
            ?.sortedWith(
                compareByDescending<File> { MounterLogFormat.dateOfLogFile(it.name) ?: LocalDate.MIN }
                    .thenByDescending { it.lastModified() },
            )
            .orEmpty()
    }.getOrElse {
        Log.w(TAG, "Failed to scan mounter logs", it)
        emptyList()
    }

    private const val TAG = "MounterLogScanner"
}
package com.aliothmoon.maafw.ui.logs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.aliothmoon.maafw.constant.AppPaths
import com.aliothmoon.maafw.log.MounterLogFormat
import java.io.File

/**
 * 一份挂载器日志的正文（二级页面）
 *
 * [fileName] 是 `yyyy-MM-dd_mounter.log`，解析时校验命名与 canonical 路径，
 * 防路由参数越出挂载器日志目录；正文渲染归共用的尾部加载查看器
 */
@Composable
fun AppLogDetailScreen(
    fileName: String,
    onBack: () -> Unit,
) {
    val file = remember(fileName) {
        runCatching {
            if (!MounterLogFormat.isLogFileName(fileName)) return@runCatching null
            val root = File(AppPaths.LOG_DIR, MounterLogFormat.DIR_NAME).canonicalFile
            val candidate = File(root, fileName).canonicalFile
            candidate.takeIf { it.startsWith(root) && it.isFile }
        }.getOrNull()
    }
    LogTailScreen(title = fileName, file = file, onBack = onBack)
}
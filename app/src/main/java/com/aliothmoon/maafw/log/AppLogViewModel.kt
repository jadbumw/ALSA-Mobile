package com.aliothmoon.maafw.log

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aliothmoon.maafw.MaaDispatchers
import com.aliothmoon.maafw.constant.AppPaths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class AppLogFileInfo(
    /** 挂载器日志文件名：`yyyy-MM-dd_mounter.log` */
    val name: String,
    val sizeBytes: Long,
    val lastModified: Long,
)

data class AppLogUiState(
    val files: List<AppLogFileInfo> = emptyList(),
    val loading: Boolean = true,
)

/**
 * 挂载器日志的文件列表（`log/mounter/yyyy-MM-dd_mounter.log`）；正文归 [LogTailViewModel]
 *
 * 日志只保留近 3 天，不提供手动清空入口，避免误删现场。
 */
class AppLogViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(AppLogUiState())
    val uiState: StateFlow<AppLogUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch { reload() }
    }

    private suspend fun reload() {
        val files = withContext(MaaDispatchers.IO) {
            val dir = File(AppPaths.LOG_DIR, MounterLogFormat.DIR_NAME)
            MounterLogScanner.scan(dir).map {
                AppLogFileInfo(
                    name = it.name,
                    sizeBytes = it.length(),
                    lastModified = it.lastModified(),
                )
            }
        }
        _uiState.value = AppLogUiState(files = files, loading = false)
    }
}
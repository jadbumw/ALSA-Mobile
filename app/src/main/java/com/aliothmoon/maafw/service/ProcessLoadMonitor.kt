package com.aliothmoon.maafw.service

import android.os.Process
import com.aliothmoon.maafw.MaaDispatchers
import com.aliothmoon.maafw.privileged.PrivilegedServicePort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class ProcessLoadState(
    val sampled: Boolean = false,
    val available: Boolean = false,
    val appCpuPercent: Float? = null,
    val gameCpuPercent: Float? = null,
    val totalCpuPercent: Float? = null,
    val appMemoryKb: Long = 0,
    val gameMemoryKb: Long = 0,
    val totalMemoryKb: Long = 0,
    val gameRunning: Boolean = false,
    val source: String? = null,
)

/**
 * 悬浮操作面板的「软件 + 游戏」负载采样器。
 *
 * 优先让 Shizuku/Root 特权进程读 /proc（真机上普通 App 的 hidepid 看不到游戏进程），
 * 特权服务旧版本没有新 AIDL 方法或未连接时，安静回落本进程直接读 /proc。
 * 按引用计数启停：面板显示时 acquire，收起时 release，不在后台常驻轮询。
 */
class ProcessLoadMonitor(
    private val scope: CoroutineScope,
    private val servicePort: PrivilegedServicePort,
) {
    private val _state = MutableStateFlow(ProcessLoadState())
    val state = _state.asStateFlow()

    private val lock = Any()
    private var activeCount = 0
    private var loopJob: Job? = null

    fun acquire() {
        synchronized(lock) {
            activeCount++
            if (loopJob?.isActive != true) {
                loopJob = scope.launch(MaaDispatchers.IO) { runLoop() }
            }
        }
    }

    fun release() {
        synchronized(lock) {
            activeCount = (activeCount - 1).coerceAtLeast(0)
            if (activeCount == 0) {
                loopJob?.cancel()
                loopJob = null
            }
        }
    }

    private suspend fun runLoop() {
        var previous: ProcessLoadSample? = null
        while (currentCoroutineContext().isActive) {
            val current = sample()
            if (current != null) {
                publish(previous, current)
                previous = current
            } else {
                _state.update { it.copy(sampled = true) }
            }
            // 首次快照只建立基线，稍等一个窗口再采第二份算 CPU 差值
            delay(if (previous == null) SAMPLE_WINDOW_MS else SAMPLE_PERIOD_MS)
        }
    }

    private fun sample(): ProcessLoadSample? {
        val service = servicePort.serviceOrNull()
        if (service != null) {
            val raw = runCatching {
                service.sampleProcessLoad(
                    Process.myUid(),
                    ProcessLoadSampler.APP_PACKAGE,
                    ProcessLoadSampler.GAME_PACKAGE,
                )
            }.getOrNull()
            if (!raw.isNullOrBlank()) {
                ProcessLoadSample.fromJson(raw)?.let { return it.copy(source = "privileged") }
            }
        }
        return runCatching {
            ProcessLoadSampler.sample(appUid = Process.myUid(), source = "local")
        }.getOrNull()
    }

    private fun publish(previous: ProcessLoadSample?, current: ProcessLoadSample) {
        val appCpu: Float?
        val gameCpu: Float?
        val totalCpu: Float?
        if (previous != null) {
            val deltaTotal = current.totalTicks - previous.totalTicks
            if (deltaTotal > 0) {
                val deltaApp = (current.appTicks - previous.appTicks).coerceAtLeast(0L)
                val deltaGame = (current.gameTicks - previous.gameTicks).coerceAtLeast(0L)
                // /proc/stat 总计已含所有核心，这里得到的是占整机 CPU 的百分比（0~100）
                appCpu = deltaApp * 100f / deltaTotal
                gameCpu = deltaGame * 100f / deltaTotal
                totalCpu = appCpu + gameCpu
            } else {
                appCpu = null
                gameCpu = null
                totalCpu = null
            }
        } else {
            appCpu = null
            gameCpu = null
            totalCpu = null
        }
        _state.value = ProcessLoadState(
            sampled = true,
            available = current.appProcesses > 0 || current.gameProcesses > 0,
            appCpuPercent = appCpu,
            gameCpuPercent = gameCpu,
            totalCpuPercent = totalCpu,
            appMemoryKb = current.appRssKb,
            gameMemoryKb = current.gameRssKb,
            totalMemoryKb = current.appRssKb + current.gameRssKb,
            gameRunning = current.gameProcesses > 0,
            source = current.source,
        )
    }

    private companion object {
        const val SAMPLE_WINDOW_MS = 900L
        const val SAMPLE_PERIOD_MS = 2_000L
    }
}
package com.aliothmoon.maafw.proot

import android.content.Context
import android.os.SystemClock
import com.aliothmoon.maafw.MaaDispatchers
import com.aliothmoon.maafw.service.AppForegroundTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import timber.log.Timber
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ALAS 调度器运行态：悬浮窗「开始/停止挂机」与日志板的数据源
 *
 * 数据全部来自 wrapper 薄 HTTP（127.0.0.1:22400，rootfs wrapper.py）：
 * - GET /status → runner_alive/pid/config/gui_alive/log_size
 * - POST /start?config=N、POST /stop → 调度器启停（幂等；/stop 内部 SIGTERM→3s→SIGKILL，响应偏慢）
 * - GET /logs?tail=N → 纯文本日志尾。语义：按 mtime 取 log/ 下最新 *.txt——
 *   调度器在跑时是它的 {date}_alas.txt，没跑时多半是 gui 启动日志，均够悬浮窗一瞥
 * - GET /configs → config/ 下的实例配置名列表（运行配置下拉的数据源）
 *
 * 4s 轮询；wrapper 不可达不视为错误（proot 会话没起/正在起，reachable=false 即可）。
 * 运行配置选择持久化在 SharedPreferences，/start 时透传给 runner；
 * 调度器在跑时 /status 回报的 config 才是生效配置，下拉选择下次启动生效。
 * 双头管理注意：WebUI 的启停按钮已被锁定补丁封死（只记 warning），本通道是唯一控制面。
 */
data class AlasRunState(
    val reachable: Boolean = false,
    val runnerAlive: Boolean = false,
    val pid: Int? = null,
    /** 用户主动暂停（proot 下改为停 runner 进程并记住配置，继续时重拉） */
    val paused: Boolean = false,
    /** runner 本次启动时刻（epoch ms）；用于悬浮面板的运行时间与当前任务过滤 */
    val startedAtEpochMs: Long? = null,
    /** 依据 ALAS 日志解析出的当前任务原名，如 Event / Commission / Freebies；空闲为 null */
    val currentTask: String? = null,
    val guiAlive: Boolean = false,
    /** 最新日志文件的字节数；append-only 下与行数同单调，日志板拿它当滚底 key */
    val logSize: Long = 0,
    val logTail: List<String> = emptyList(),
    val busy: Boolean = false,
    val configs: List<String> = emptyList(),
    val selectedConfig: String = DEFAULT_CONFIG,
    /** 正在跑的实例名（/status 回报）；没在跑为 null */
    val runningConfig: String? = null,
    /** ALAS 工具（半自动点击/活动剧情）是否在跑（/status 回报） */
    val toolAlive: Boolean = false,
    /** 在跑的工具名（TOOL_* 常量）；没在跑为 null */
    val toolName: String? = null,
) {
    companion object {
        const val DEFAULT_CONFIG = "alas"

        /** wrapper /tool/start 认识的工具名：半自动点击、活动剧情 */
        const val TOOL_SEMI_AUTO = "daemon"
        const val TOOL_EVENT_STORY = "event_story"
    }
}

class AlasRunController(
    context: Context,
    private val scope: CoroutineScope,
) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        AlasRunState(
            selectedConfig = prefs.getString(KEY_SELECTED_CONFIG, AlasRunState.DEFAULT_CONFIG)
                ?: AlasRunState.DEFAULT_CONFIG,
        )
    )
    val state = _state.asStateFlow()

    private val started = AtomicBoolean(false)
    private val refreshMutex = Mutex()

    /** wrapper /status 连续失败计数与上次记日志时刻（只被 refreshMutex 保护的块读写） */
    private var wrapperFailStreak = 0
    private var lastWrapperFailLogAtMs = 0L

    /** 最近一次 GET 的失败原因：get 不直接记日志，留给 refreshLocked 做节流 */
    private var lastGetFailure: Throwable? = null

    /** 当前 runner 实例解析到的最近任务名；只在 refreshLocked 的锁内读写 */
    private var lastTask: String? = null
    private var lastRunnerPid: Int? = null
    private var lastStartedAtEpochMs: Long? = null

    /** 幂等：挂到 MaaFwApp.postCreate，轮询整个 App 生命周期 */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch(MaaDispatchers.IO) {
            while (true) {
                refreshMutex.withLock { refreshLocked() }
                // 没在跑任何任务且 App 在后台：纯空转，退避到 30s；其余场景维持 4s
                val s = _state.value
                val idle = !s.runnerAlive && !s.toolAlive && !s.paused
                val interval = if (idle && !AppForegroundTracker.foreground.value) IDLE_POLL_MS else POLL_MS
                withTimeoutOrNull(interval) { AppForegroundTracker.poke.first() }
            }
        }
    }

    /** 选择运行配置：持久化，下次 /start 生效；调度器在跑时不拦，但生效要等下次启动 */
    fun selectConfig(name: String) {
        prefs.edit().putString(KEY_SELECTED_CONFIG, name).apply()
        _state.update { it.copy(selectedConfig = name) }
    }

    fun startAlas() {
        val config = URLEncoder.encode(_state.value.selectedConfig, "UTF-8")
        postThenRefresh("$BASE/start?config=$config")
    }

    fun stopAlas() = postThenRefresh("$BASE/stop")

    fun pauseAlas() = postThenRefresh("$BASE/pause")

    fun resumeAlas() = postThenRefresh("$BASE/resume")

    /** 悬浮操作面板唯一任务按钮：暂停中→继续，运行中→暂停，未运行→启动 */
    fun toggleTask() {
        val s = _state.value
        if (!s.reachable || s.busy) return
        when {
            s.paused -> resumeAlas()
            s.runnerAlive -> pauseAlas()
            else -> startAlas()
        }
    }

    /** 全部退出：调度器与工具都停（工具可能正占着虚拟屏继续操作） */
    fun stopAllTasks() = postThenRefresh("$BASE/stop", "$BASE/tool/stop")

    /**
     * 工具启停：与调度器同一条 postThenRefresh 通道。
     * 互斥（启工具先停 runner、启 runner 先停工具）由 wrapper 集中执行，这里不做门控
     */
    fun startTool(name: String) {
        val tool = URLEncoder.encode(name, "UTF-8")
        val config = URLEncoder.encode(_state.value.selectedConfig, "UTF-8")
        postThenRefresh("$BASE/tool/start?name=$tool&config=$config")
    }

    fun stopTool() = postThenRefresh("$BASE/tool/stop")

    private fun postThenRefresh(vararg urls: String) {
        scope.launch(MaaDispatchers.IO) {
            _state.update { it.copy(busy = true) }
            for (url in urls) {
                runCatching {
                    val conn = URL(url).openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.connectTimeout = HTTP_TIMEOUT_MS
                    // /stop 要等进程组死掉（SIGTERM→3s→SIGKILL），读超时给足
                    conn.readTimeout = POST_READ_TIMEOUT_MS
                    val code = conn.responseCode
                    if (code != 200) throw IOException("http $code")
                    conn.inputStream.use { it.readBytes() }
                }.onFailure { Timber.w(it, "alas POST %s failed", url) }
            }
            refreshMutex.withLock { refreshLocked() }
            _state.update { it.copy(busy = false) }
            // 动作后运行态可能翻转（如刚停掉 runner 进入空闲档），唤醒轮询立刻按新节奏跑
            AppForegroundTracker.poke()
        }
    }

    /** 可达即拉日志尾：loopback 读文件尾部开销可忽略，空闲时 gui 启动日志恰是排障现场 */
    private fun refreshLocked() {
        val body = get("$BASE/status", HTTP_TIMEOUT_MS)
        if (body == null) {
            // 失败日志状态沿：首败记一条，持续失败每 5 分钟最多一条心跳，恢复记 recovered
            wrapperFailStreak++
            val now = SystemClock.elapsedRealtime()
            when {
                wrapperFailStreak == 1 -> {
                    Timber.d(lastGetFailure, "wrapper /status unreachable")
                    lastWrapperFailLogAtMs = now
                }
                now - lastWrapperFailLogAtMs >= WRAPPER_FAIL_LOG_HEARTBEAT_MS -> {
                    Timber.d(
                        "wrapper /status still unreachable (streak=%d): %s",
                        wrapperFailStreak, lastGetFailure?.message,
                    )
                    lastWrapperFailLogAtMs = now
                }
            }
            _state.update {
                it.copy(
                    reachable = false, runnerAlive = false, pid = null,
                    paused = false, startedAtEpochMs = null, currentTask = null,
                    guiAlive = false, logSize = 0, logTail = emptyList(),
                    configs = emptyList(), runningConfig = null,
                    toolAlive = false, toolName = null,
                )
            }
            lastTask = null
            lastRunnerPid = null
            lastStartedAtEpochMs = null
            return
        }
        if (wrapperFailStreak > 0) {
            Timber.d("wrapper /status recovered after %d failures", wrapperFailStreak)
            wrapperFailStreak = 0
        }
        val j = runCatching { JSONObject(body) }.getOrNull() ?: return
        val runnerAlive = j.optBoolean("runner_alive")
        val pid = if (j.isNull("pid")) null else j.optInt("pid")
        val paused = j.optBoolean("runner_paused", false)
        val startedAtEpochMs = if (runnerAlive || paused) {
            parseRunnerStartedAtEpochMs(
                startedEpochSeconds = if (j.has("started_epoch") && !j.isNull("started_epoch")) {
                    j.optDouble("started_epoch")
                } else {
                    null
                },
                startedAtIso = if (j.has("started_at") && !j.isNull("started_at")) {
                    j.optString("started_at")
                } else {
                    null
                },
            )
        } else {
            null
        }
        val runningConfig = if (j.isNull("config")) null else j.optString("config")
        val toolAlive = j.optBoolean("tool_alive")
        val toolName = if (j.isNull("tool_name")) null else j.optString("tool_name")
        val guiAlive = j.optBoolean("gui_alive")
        val logSize = j.optLong("log_size")
        val configs = runCatching {
            val arr = JSONObject(get("$BASE/configs", HTTP_TIMEOUT_MS) ?: return@runCatching null)
                .getJSONArray("configs")
            List(arr.length()) { arr.getString(it) }
        }.getOrNull() ?: _state.value.configs
        // 持久化的选择可能已被 WebUI 删掉；列表非空时自愈回第一项
        val selected = _state.value.selectedConfig
        if (configs.isNotEmpty() && selected !in configs) {
            selectConfig(configs.first())
        }
        val logBody = get("$BASE/logs?tail=$LOG_TASK_TAIL", HTTP_TIMEOUT_MS)
        val fullTail = logBody
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            ?.takeIf { it.isNotEmpty() }
            ?: _state.value.logTail
        val tail = fullTail.takeLast(LOG_TAIL)

        if (!runnerAlive && !paused) {
            lastTask = null
            lastRunnerPid = null
            lastStartedAtEpochMs = null
        } else {
            if (runnerAlive) {
                if (lastRunnerPid != null && lastRunnerPid != pid) lastTask = null
                if (lastStartedAtEpochMs != null && startedAtEpochMs != null &&
                    lastStartedAtEpochMs != startedAtEpochMs
                ) {
                    lastTask = null
                }
                lastRunnerPid = pid
                lastStartedAtEpochMs = startedAtEpochMs
            }
            // 暂停中 runner 已停但日志尾仍在：沿用最后一次解析到的任务名，恢复后继续更新
            extractAlasTaskName(
                lines = fullTail,
                notBeforeEpochMs = startedAtEpochMs?.minus(2_000L),
            )?.let { lastTask = it }
        }
        val currentTask = if (runnerAlive || paused) lastTask else null

        _state.update {
            it.copy(
                reachable = true, runnerAlive = runnerAlive, pid = pid,
                paused = paused, startedAtEpochMs = startedAtEpochMs, currentTask = currentTask,
                guiAlive = guiAlive, logSize = logSize, logTail = tail,
                configs = configs, runningConfig = runningConfig,
                toolAlive = toolAlive, toolName = toolName,
            )
        }
    }

    private fun get(url: String, timeoutMs: Int): String? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        if (conn.responseCode != 200) {
            // 非 200 也是失败：记到 lastGetFailure，否则节流日志会挂上一次的旧堆栈
            lastGetFailure = IOException("http ${conn.responseCode}")
            return null
        }
        conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
    }.onFailure { lastGetFailure = it }.getOrNull()

    private companion object {
        const val BASE = "http://127.0.0.1:${ProotHost.WRAPPER_PORT}"
        const val POLL_MS = 4_000L
        const val IDLE_POLL_MS = 30_000L
        const val WRAPPER_FAIL_LOG_HEARTBEAT_MS = 300_000L
        const val HTTP_TIMEOUT_MS = 1_500
        const val POST_READ_TIMEOUT_MS = 12_000
        const val LOG_TAIL = 80
        const val LOG_TASK_TAIL = 600
        const val PREFS_NAME = "alasaos_alas"
        const val KEY_SELECTED_CONFIG = "selected_config"
    }
}

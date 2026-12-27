package com.aliothmoon.maafw.log

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.File
import java.io.RandomAccessFile

/**
 * 把 ALAS 按天日志增量镜像进挂载器日志：
 *
 * - 监听 `rootfs/opt/alas/log/yyyy-MM-dd_*.txt`（alas / runner / gui 等），保持原时间、级别与消息
 * - 主日志 `alas` 额外经过 [AlasLogParser] 提炼 task / action / scene 摘要
 * - 首次启动时已有文件从文件尾开始（不重复灌入历史），之后新出现的文件从头读
 * - 带 UTF-8 半行保护：只消费到最后一个完整换行，半截行等下一次轮询
 *
 * ALAS 原生日志只读不写，因此 ALAS 日志永远不会混入挂载器内容。
 */
class AlasLogMirror(
    private val alasLogDir: File,
    private val emitAlas: (source: String, timestamp: String?, level: String, message: String) -> Unit,
    private val emitEvent: (level: String, source: String, message: String, timestamp: String?) -> Unit,
    private val onAlasMessage: (message: String) -> Unit = {},
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
) {
    private data class TrackedFile(
        var offset: Long,
        var lastTimestamp: String? = null,
        var lastLevel: String? = null,
        var head: ByteArray = ByteArray(0),
    )

    private val tracked = LinkedHashMap<String, TrackedFile>()
    private val parser = AlasLogParser()
    private var primed = false

    fun context(): MounterContext = parser.context()

    /** 记录启动时已经存在的 ALAS 日志长度：这些历史内容已在 ALAS 侧，不重复写入挂载器 */
    fun primeExisting() {
        tracked.clear()
        val files = dailyLogFiles()
        files.forEach { file ->
            tracked[file.name] = TrackedFile(offset = file.length(), head = readHead(file))
        }
        primed = true
    }

    suspend fun run() {
        primeExisting()
        while (currentCoroutineContext().isActive) {
            pollOnce()
            delay(pollIntervalMs)
        }
    }

    /** 读一轮增量；测试直接调用，不依赖协程调度 */
    fun pollOnce() {
        if (!primed) primeExisting()
        val files = dailyLogFiles()
        val names = files.mapTo(HashSet()) { it.name }
        tracked.keys.retainAll(names)
        files.forEach { file ->
            val state = tracked.getOrPut(file.name) { TrackedFile(0L) }
            runCatching { drain(file, sourceOf(file.name), state) }
        }
    }

    private fun dailyLogFiles(): List<File> = runCatching {
        alasLogDir.listFiles()
            ?.filter { it.isFile && AlasLogSource.isDailyLogName(it.name) }
            ?.sortedBy { it.name }
            .orEmpty()
    }.getOrDefault(emptyList())

    private fun sourceOf(fileName: String): String {
        val kind = fileName.substringAfter('_', missingDelimiterValue = "")
            .removeSuffix(".txt")
            .ifBlank { "log" }
        return when (kind) {
            "alas" -> "alas"
            "runner" -> "alas-runner"
            "gui" -> "alas-gui"
            else -> "alas-$kind"
        }
    }

    private fun drain(file: File, source: String, state: TrackedFile) {
        val length = file.length()
        val head = readHead(file)
        // 头部指纹能识别「截断后重写且长度反而变大」的情况；正常追加时旧头一定是新头的前缀
        val replaced = state.offset > 0L &&
            (length < state.offset || (state.head.isNotEmpty() && !head.startsWith(state.head)))
        if (replaced) {
            state.offset = 0L
            state.lastTimestamp = null
            state.lastLevel = null
        }
        state.head = head
        if (length <= state.offset) return

        val toRead = minOf(length - state.offset, MAX_READ_BYTES).toInt()
        val buffer = ByteArray(toRead)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(state.offset)
            raf.readFully(buffer)
        }
        val lastNewline = buffer.lastIndexOf('\n'.code.toByte())
        if (lastNewline < 0) return

        val text = String(buffer, 0, lastNewline + 1, Charsets.UTF_8)
        state.offset += (lastNewline + 1).toLong()
        text.lineSequence().forEach { raw ->
            val line = raw.trimEnd('\r')
            if (line.isNotEmpty()) consumeLine(source, line, state)
        }
    }

    private fun consumeLine(source: String, line: String, state: TrackedFile) {
        val parsed = AlasLogLine.parse(line)
        if (parsed != null) {
            state.lastTimestamp = parsed.timestamp
            state.lastLevel = parsed.level
            emitAlas(source, parsed.timestamp, parsed.level, parsed.message)
            if (source == "alas") onAlasMessage(parsed.message)
            parser.consume(source, parsed.message).forEach { event ->
                emitEvent(event.level, event.source, event.message, parsed.timestamp)
            }
        } else {
            // 续行、横幅等无时间头的 ALAS 输出沿用上一条头信息，原样镜像
            emitAlas(source, state.lastTimestamp, state.lastLevel ?: "RAW", line)
        }
    }

    private fun readHead(file: File): ByteArray {
        val size = minOf(file.length(), HEAD_BYTES.toLong()).toInt()
        if (size <= 0) return ByteArray(0)
        val buffer = ByteArray(size)
        return runCatching {
            RandomAccessFile(file, "r").use { raf -> raf.readFully(buffer) }
            buffer
        }.getOrDefault(ByteArray(0))
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (prefix.size > size) return false
        for (i in prefix.indices) {
            if (this[i] != prefix[i]) return false
        }
        return true
    }

    private companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 500L
        const val MAX_READ_BYTES = 4L * 1024 * 1024
        const val HEAD_BYTES = 64
    }
}
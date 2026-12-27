package com.aliothmoon.maafw.log

import java.util.Locale

data class CpuTimes(
    val total: Long,
    val idle: Long,
)

data class MounterLoadSnapshot(
    val load1: Float? = null,
    val load5: Float? = null,
    val load15: Float? = null,
    val cpuPercent: Float? = null,
    val memAvailableBytes: Long? = null,
    val memTotalBytes: Long? = null,
    val appPssBytes: Long? = null,
    val heapUsedBytes: Long? = null,
    val heapMaxBytes: Long? = null,
)

/** 挂载器负载摘要的纯解析与格式化逻辑，方便单测；实际采样在 [MounterLoadSampler] */
object MounterLoadFormat {

    fun parseCpuStat(text: String): CpuTimes? {
        val line = text.lineSequence().firstOrNull { it.startsWith("cpu ") } ?: return null
        val values = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        if (values.size < 4) return null
        val total = values.take(8).sum()
        val idle = values[3] + (values.getOrNull(4) ?: 0L)
        return CpuTimes(total = total, idle = idle)
    }

    fun parseMemInfo(text: String): Pair<Long, Long>? {
        val values = HashMap<String, Long>()
        text.lineSequence().forEach { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) return@forEach
            val key = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull()
            if (value != null) values[key] = value
        }
        val totalKb = values["MemTotal"] ?: return null
        val availableKb = values["MemAvailable"] ?: values["MemFree"] ?: return null
        return totalKb * 1024L to availableKb * 1024L
    }

    fun parseLoadAvg(text: String): Triple<Float, Float, Float>? {
        val parts = text.trim().split(Regex("\\s+"))
        if (parts.size < 3) return null
        val l1 = parts[0].toFloatOrNull() ?: return null
        val l5 = parts[1].toFloatOrNull() ?: return null
        val l15 = parts[2].toFloatOrNull() ?: return null
        return Triple(l1, l5, l15)
    }

    fun cpuPercent(previous: CpuTimes?, current: CpuTimes?): Float? {
        if (previous == null || current == null) return null
        val totalDelta = current.total - previous.total
        val idleDelta = current.idle - previous.idle
        if (totalDelta <= 0L || idleDelta < 0L) return null
        return ((totalDelta - idleDelta).toDouble() * 100.0 / totalDelta)
            .toFloat()
            .coerceIn(0f, 100f)
    }

    fun format(snapshot: MounterLoadSnapshot, task: String, scene: String): String {
        val avg = if (snapshot.load1 != null && snapshot.load5 != null && snapshot.load15 != null) {
            String.format(Locale.US, "%.2f/%.2f/%.2f", snapshot.load1, snapshot.load5, snapshot.load15)
        } else {
            "n/a"
        }
        val cpu = snapshot.cpuPercent?.let { String.format(Locale.US, "%.1f%%", it) } ?: "n/a"
        val mem = if (snapshot.memAvailableBytes != null && snapshot.memTotalBytes != null) {
            "${formatBytes(snapshot.memAvailableBytes)} free / ${formatBytes(snapshot.memTotalBytes)} total"
        } else {
            "n/a"
        }
        val appPss = snapshot.appPssBytes?.let {
            String.format(Locale.US, "%.1fMB", it / 1024.0 / 1024.0)
        } ?: "n/a"
        val heap = if (snapshot.heapUsedBytes != null && snapshot.heapMaxBytes != null && snapshot.heapMaxBytes > 0) {
            String.format(
                Locale.US,
                "%.1f/%.1fMB",
                snapshot.heapUsedBytes / 1024.0 / 1024.0,
                snapshot.heapMaxBytes / 1024.0 / 1024.0,
            )
        } else {
            "n/a"
        }
        return "avg $avg | cpu $cpu | mem $mem | app pss $appPss | heap $heap | " +
            "task=${clean(task).ifBlank { "idle" }} | scene=${clean(scene).ifBlank { "unknown" }}"
    }

    private fun formatBytes(bytes: Long): String {
        val gb = bytes / 1024.0 / 1024.0 / 1024.0
        return if (gb >= 1.0) {
            String.format(Locale.US, "%.1fGB", gb)
        } else {
            String.format(Locale.US, "%.0fMB", bytes / 1024.0 / 1024.0)
        }
    }

    private fun clean(value: String): String = value
        .replace('|', '/')
        .replace('\n', ' ')
        .replace('\r', ' ')
        .trim()
        .take(MAX_CONTEXT_LENGTH)

    private const val MAX_CONTEXT_LENGTH = 80
}
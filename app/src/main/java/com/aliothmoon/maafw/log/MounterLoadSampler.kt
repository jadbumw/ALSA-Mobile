package com.aliothmoon.maafw.log

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import timber.log.Timber
import java.io.File

/**
 * 周期性把设备/App 负载写进挂载器日志（source=load），并附带当前 task 与 scene。
 *
 * 负载来自 /proc/stat（整机 CPU 利用率）、/proc/loadavg（1/5/15 分钟平均负载）、
 * /proc/meminfo（可用/总内存，失败时退回 ActivityManager）、App PSS 与 JVM 堆。
 * 首次采样先取 CPU 基线，[initialDelayMs] 后再写第一行，避免只能看到 n/a。
 */
class MounterLoadSampler(
    private val context: Context,
    private val contextState: () -> MounterContext,
    private val initialDelayMs: Long = DEFAULT_INITIAL_DELAY_MS,
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
) {
    private var lastCpu: CpuTimes? = null

    suspend fun run() {
        lastCpu = readCpuStat()
        delay(initialDelayMs)
        while (currentCoroutineContext().isActive) {
            runCatching { sampleAndLog() }
                .onFailure { Timber.w(it, "mounter load sample failed") }
            delay(intervalMs)
        }
    }

    private fun sampleAndLog() {
        val currentCpu = readCpuStat()
        val cpuPercent = MounterLoadFormat.cpuPercent(lastCpu, currentCpu)
        if (currentCpu != null) lastCpu = currentCpu
        val load = readFile(PROC_LOADAVG)?.let(MounterLoadFormat::parseLoadAvg)
        val mem = readFile(PROC_MEMINFO)?.let(MounterLoadFormat::parseMemInfo) ?: readAndroidMem()
        val runtime = Runtime.getRuntime()
        val heapUsed = runtime.totalMemory() - runtime.freeMemory()
        val heapMax = runtime.maxMemory()
        val snapshot = MounterLoadSnapshot(
            load1 = load?.first,
            load5 = load?.second,
            load15 = load?.third,
            cpuPercent = cpuPercent,
            memAvailableBytes = mem?.second,
            memTotalBytes = mem?.first,
            appPssBytes = readAppPss(),
            heapUsedBytes = heapUsed,
            heapMaxBytes = heapMax.takeIf { it > 0L },
        )
        val current = contextState()
        MounterLog.event("INFO", "load", MounterLoadFormat.format(snapshot, current.task, current.scene))
    }

    private fun readCpuStat(): CpuTimes? = readFile(PROC_STAT)?.let(MounterLoadFormat::parseCpuStat)

    private fun readFile(path: String): String? = runCatching { File(path).readText() }.getOrNull()

    private fun readAndroidMem(): Pair<Long, Long>? = runCatching {
        val am = context.getSystemService(ActivityManager::class.java) ?: return@runCatching null
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        if (info.totalMem <= 0L) null else info.totalMem to info.availMem
    }.getOrNull()

    private fun readAppPss(): Long? = runCatching {
        val am = context.getSystemService(ActivityManager::class.java) ?: return@runCatching null
        am.getProcessMemoryInfo(intArrayOf(Process.myPid()))
            ?.firstOrNull()
            ?.totalPss
            ?.toLong()
            ?.times(1024L)
    }.getOrNull()

    private companion object {
        const val DEFAULT_INITIAL_DELAY_MS = 2_000L
        const val DEFAULT_INTERVAL_MS = 30_000L
        const val PROC_STAT = "/proc/stat"
        const val PROC_LOADAVG = "/proc/loadavg"
        const val PROC_MEMINFO = "/proc/meminfo"
    }
}
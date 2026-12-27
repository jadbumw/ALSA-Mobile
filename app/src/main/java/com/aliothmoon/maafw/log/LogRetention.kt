package com.aliothmoon.maafw.log

import java.time.LocalDate
import java.time.ZoneId

/**
 * 两类日志共用的保留策略：只保留「今天 + 前两天」这 3 个自然日，
 * 更早的日志在冷启动、跨天写入或定时清理时删除。
 */
object LogRetention {
    const val KEEP_DAYS = 3L

    /** 允许保留的最早一天：今天往前数第 3 天（含边界） */
    fun cutoffDay(today: LocalDate): LocalDate = today.minusDays(KEEP_DAYS - 1)

    fun dayStartMillis(day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long =
        day.atStartOfDay(zone).toInstant().toEpochMilli()
}
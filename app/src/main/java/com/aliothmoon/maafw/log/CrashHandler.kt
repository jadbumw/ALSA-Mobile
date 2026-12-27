package com.aliothmoon.maafw.log

/**
 * 未捕获异常写入当天的挂载器日志（source=crash）
 *
 * 崩溃现场只有一次机会，[MounterLog.crash] 同步落盘并 flush；会话头里已有版本、设备与系统信息
 */
class CrashHandler : Thread.UncaughtExceptionHandler {
    private var previous: Thread.UncaughtExceptionHandler? = null

    fun install() {
        previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        // 这里已经在崩溃路径上，任何一步再抛都会把现场彻底吃掉
        runCatching { MounterLog.crash(thread, throwable) }
        previous?.uncaughtException(thread, throwable)
    }
}
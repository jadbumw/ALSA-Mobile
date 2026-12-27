package com.aliothmoon.maafw.log

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 挂机页「当前资源」：直接采用游戏顶部资源栏的当前值，括号内为本次启动累计变动。
 *
 * - 石油 / 物资 / 钻石：解析 ALAS 顶部 OCR 日志 `[OCR_OIL …]`、`[OCR_COIN …]`、`[OCR_DIAMOND …]`。
 *   当前值每次都跟随顶部最新读数；不把顶部读不到的帧（如钻石读到 0）当真。
 * - 石油变动：本次启动内所有增减的累计净值，减少记负数（UI 红色）、增加记正数（UI 绿色）。
 * - 物资 / 钻石变动：本次启动内只累计增加量，减少只更新当前值、不倒扣增加量（UI 绿色）。
 * - 变动量只存在内存里：App 启动/打开时归零，关闭时清除；不写入 SharedPreferences。
 * - 当前资源值与战斗/完成任务计数仍持久化，仅用于下次打开时先显示上一次读数。
 * - 战斗：每出现一条 `Combat end.` 记 1 场。
 * - 完成任务：每条 `Scheduler: End task` 记 1 个（排除 Restart，重连不算收获）。
 */
data class HangarHarvest(
    val oil: Long? = null,
    val coin: Long? = null,
    val diamond: Long? = null,
    val oilDelta: Long = 0,
    val coinDelta: Long = 0,
    val diamondDelta: Long = 0,
    val battles: Long = 0,
    val tasks: Long = 0,
)

data class HangarHarvestCursor(
    val lastOil: Long? = null,
    val lastCoin: Long? = null,
    val lastDiamond: Long? = null,
)

data class HangarHarvestStep(
    val harvest: HangarHarvest,
    val cursor: HangarHarvestCursor,
)

object HangarHarvestRules {
    private val OCR = Regex("""^\[OCR_(OIL|COIN|DIAMOND)\b[^\]]*]\s*([\d,]+)\s*$""")
    private val END_TASK = Regex("""^Scheduler: End task `([^`]+)`$""")

    /** 消费一条 ALAS 主日志消息；没有任何状态变化时返回 null */
    fun consume(
        message: String,
        harvest: HangarHarvest,
        cursor: HangarHarvestCursor,
    ): HangarHarvestStep? {
        val line = message.trim()
        OCR.matchEntire(line)?.let { match ->
            val value = match.groupValues[2].replace(",", "").toLongOrNull() ?: return null
            return when (match.groupValues[1]) {
                "OIL" -> oilStep(harvest, cursor, value)
                "COIN" -> increaseOnlyStep(harvest, cursor, value, isCoin = true)
                "DIAMOND" -> increaseOnlyStep(harvest, cursor, value, isCoin = false)
                else -> null
            }
        }
        when {
            line == "Combat end." ->
                return HangarHarvestStep(harvest.copy(battles = harvest.battles + 1), cursor)
            END_TASK.matchEntire(line) != null -> {
                val name = END_TASK.matchEntire(line)!!.groupValues[1].trim()
                if (name.isNotEmpty() && name != "Restart") {
                    return HangarHarvestStep(harvest.copy(tasks = harvest.tasks + 1), cursor)
                }
            }
        }
        return null
    }

    private fun oilStep(
        harvest: HangarHarvest,
        cursor: HangarHarvestCursor,
        value: Long,
    ): HangarHarvestStep? {
        val previous = cursor.lastOil
        if (previous == null) {
            // 本次启动第一次读到石油：只记基线与当前值，变动量为 0
            return HangarHarvestStep(harvest.copy(oil = value), cursor.copy(lastOil = value))
        }
        if (value == previous) return null
        return HangarHarvestStep(
            harvest.copy(oil = value, oilDelta = harvest.oilDelta + (value - previous)),
            cursor.copy(lastOil = value),
        )
    }

    private fun increaseOnlyStep(
        harvest: HangarHarvest,
        cursor: HangarHarvestCursor,
        value: Long,
        isCoin: Boolean,
    ): HangarHarvestStep? {
        // 钻石 OCR 读失败时会返回 0；忽略 0，避免把失败帧当作余额或误算成增加量
        if (!isCoin && value <= 0) return null
        val previous = if (isCoin) cursor.lastCoin else cursor.lastDiamond
        if (previous == null) {
            return if (isCoin) {
                HangarHarvestStep(harvest.copy(coin = value), cursor.copy(lastCoin = value))
            } else {
                HangarHarvestStep(harvest.copy(diamond = value), cursor.copy(lastDiamond = value))
            }
        }
        if (value == previous) return null
        return if (isCoin) {
            val delta = if (value > previous) harvest.coinDelta + (value - previous) else harvest.coinDelta
            HangarHarvestStep(
                harvest.copy(coin = value, coinDelta = delta),
                cursor.copy(lastCoin = value),
            )
        } else {
            val delta = if (value > previous) harvest.diamondDelta + (value - previous) else harvest.diamondDelta
            HangarHarvestStep(
                harvest.copy(diamond = value, diamondDelta = delta),
                cursor.copy(lastDiamond = value),
            )
        }
    }
}

class HangarHarvestTracker(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    // 基线只保存在内存里：每次进程启动都是空的，第一次 OCR 只作为本次启动的起点
    private var cursor = HangarHarvestCursor()
    private val _state = MutableStateFlow(
        HangarHarvest(
            oil = prefs.longOrNull(KEY_CURRENT_OIL) ?: prefs.longOrNull(KEY_LEGACY_LAST_OIL),
            coin = prefs.longOrNull(KEY_CURRENT_COIN) ?: prefs.longOrNull(KEY_LEGACY_LAST_COIN),
            diamond = prefs.longOrNull(KEY_CURRENT_DIAMOND),
            battles = prefs.getLong(KEY_BATTLES, 0L),
            tasks = prefs.getLong(KEY_TASKS, 0L),
        ),
    )
    val state = _state.asStateFlow()

    /** 由 AlasLogMirror 在镜像 ALAS 主日志时调用 */
    fun onAlasMessage(message: String) {
        val next = synchronized(lock) {
            val step = HangarHarvestRules.consume(message, _state.value, cursor) ?: return
            cursor = step.cursor
            persist(step.harvest)
            step.harvest
        }
        _state.value = next
    }

    /**
     * 打开/关闭程序时调用：本次启动累计变动归零、OCR 基线清空。
     * 当前资源值保留用于下次读数前的占位，下一次 OCR 到达后直接覆盖。
     */
    fun resetSession() {
        synchronized(lock) {
            cursor = HangarHarvestCursor()
            val current = _state.value
            if (current.oilDelta != 0L || current.coinDelta != 0L || current.diamondDelta != 0L) {
                _state.value = current.copy(oilDelta = 0L, coinDelta = 0L, diamondDelta = 0L)
            }
        }
    }

    private fun persist(harvest: HangarHarvest) {
        val editor = prefs.edit()
        if (harvest.oil != null) editor.putLong(KEY_CURRENT_OIL, harvest.oil) else editor.remove(KEY_CURRENT_OIL)
        if (harvest.coin != null) editor.putLong(KEY_CURRENT_COIN, harvest.coin) else editor.remove(KEY_CURRENT_COIN)
        if (harvest.diamond != null) {
            editor.putLong(KEY_CURRENT_DIAMOND, harvest.diamond)
        } else {
            editor.remove(KEY_CURRENT_DIAMOND)
        }
        editor.putLong(KEY_BATTLES, harvest.battles)
        editor.putLong(KEY_TASKS, harvest.tasks)
        // 旧版累计值不再使用，迁移后清掉，避免残留旧累计数据
        editor.remove(KEY_LEGACY_OIL)
        editor.remove(KEY_LEGACY_COIN)
        editor.remove(KEY_LEGACY_DIAMOND)
        editor.remove(KEY_LEGACY_LAST_OIL)
        editor.remove(KEY_LEGACY_LAST_COIN)
        editor.apply()
    }

    private fun android.content.SharedPreferences.longOrNull(key: String): Long? =
        if (contains(key)) getLong(key, 0L) else null

    private companion object {
        const val PREFS_NAME = "hangar_harvest"
        const val KEY_CURRENT_OIL = "current_oil"
        const val KEY_CURRENT_COIN = "current_coin"
        const val KEY_CURRENT_DIAMOND = "current_diamond"
        const val KEY_BATTLES = "battles"
        const val KEY_TASKS = "tasks"
        const val KEY_LEGACY_OIL = "oil"
        const val KEY_LEGACY_COIN = "coin"
        const val KEY_LEGACY_DIAMOND = "diamond"
        const val KEY_LEGACY_LAST_OIL = "last_oil"
        const val KEY_LEGACY_LAST_COIN = "last_coin"
    }
}
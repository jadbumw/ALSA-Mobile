package com.aliothmoon.maafw.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.proot.AlasRunState

/**
 * 当前任务文案（悬浮操作面板与挂机页共用）：
 * 优先展示正在跑的工具，其次展示 ALAS 日志解析出的任务名；空闲/未就绪/已暂停各有明确文案。
 */
@Composable
fun alasCurrentTaskText(alas: AlasRunState): String = when {
    alas.toolAlive -> when (alas.toolName) {
        AlasRunState.TOOL_SEMI_AUTO -> stringResource(R.string.hangar_tool_semi_auto)
        AlasRunState.TOOL_EVENT_STORY -> stringResource(R.string.hangar_tool_event_story)
        else -> alas.toolName.orEmpty()
    }
    alas.runnerAlive || alas.paused -> {
        val raw = alas.currentTask
        when {
            raw == null -> stringResource(
                if (alas.paused) R.string.overlay_task_paused_generic else R.string.overlay_task_running
            )
            alas.paused -> stringResource(R.string.overlay_task_paused, alasTaskDisplayName(raw))
            else -> alasTaskDisplayName(raw)
        }
    }
    !alas.reachable -> stringResource(R.string.overlay_task_not_ready)
    else -> stringResource(R.string.overlay_task_idle)
}

/** ALAS 日志里的任务英文名映射为常用中文名；未覆盖的任务原样显示 */
@Composable
private fun alasTaskDisplayName(raw: String): String {
    val res = when {
        raw == "Event" || Regex("Event\\d+").matches(raw) -> R.string.alas_task_event
        raw == "EventStory" -> R.string.alas_task_event_story
        raw == "Battle" || Regex("Main\\d*").matches(raw) -> R.string.alas_task_battle
        raw == "Hard" -> R.string.alas_task_hard
        raw == "Freebies" -> R.string.alas_task_freebies
        raw == "Commission" -> R.string.alas_task_commission
        raw == "Tactical" -> R.string.alas_task_tactical
        raw == "Research" -> R.string.alas_task_research
        raw == "Exercise" -> R.string.alas_task_exercise
        raw == "Dorm" -> R.string.alas_task_dorm
        raw == "Meowfficer" -> R.string.alas_task_meowfficer
        raw == "Guild" -> R.string.alas_task_guild
        raw == "Raid" || raw == "RaidDaily" -> R.string.alas_task_raid
        raw == "Daily" -> R.string.alas_task_daily
        raw.startsWith("Opsi") -> R.string.alas_task_opsi
        raw == "WarArchives" -> R.string.alas_task_war_archives
        raw == "Awaken" -> R.string.alas_task_awaken
        raw == "StorageOil" -> R.string.alas_task_storage_oil
        else -> null
    }
    return if (res != null) stringResource(res) else raw
}
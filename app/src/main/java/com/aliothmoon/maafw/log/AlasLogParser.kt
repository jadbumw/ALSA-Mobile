package com.aliothmoon.maafw.log

import java.util.Locale

/** 挂载器当前上下文：负载摘要行会带上它，方便看出当时在执行什么、在哪个场景 */
data class MounterContext(
    val task: String = "idle",
    val scene: String = "unknown",
)

/** 从 ALAS 日志里提炼出的一条挂载器摘要（task / action / scene） */
data class MounterEvent(
    val level: String,
    val source: String,
    val message: String,
)

/** ALAS 按天日志的一条标准头：`yyyy-MM-dd HH:mm:ss.SSS | LEVEL | message` */
data class AlasLogRecord(
    val timestamp: String,
    val level: String,
    val message: String,
)

object AlasLogLine {
    private val HEADER = Regex(
        """^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})\s*\|\s*([A-Za-z]+)\s*\|\s?(.*)$""",
    )

    fun parse(line: String): AlasLogRecord? {
        val match = HEADER.matchEntire(line.trimEnd('\r')) ?: return null
        return AlasLogRecord(
            timestamp = match.groupValues[1],
            level = normalizeLevel(match.groupValues[2]),
            message = match.groupValues[3].trimEnd(),
        )
    }

    fun normalizeLevel(raw: String): String = when (raw.uppercase(Locale.US)) {
        "DEBUG" -> "DEBUG"
        "WARN", "WARNING" -> "WARNING"
        "ERROR", "CRITICAL", "FATAL" -> "ERROR"
        else -> "INFO"
    }
}

/**
 * 从 ALAS 主日志（`yyyy-MM-dd_alas.txt`）提炼结构化上下文：
 *
 * - task：`Scheduler: Start/End task`、`Task call:`、`Campaign run:`
 * - scene：`[UI] page_*`、`Page arrive:`、`Page switch:`、战斗/自动搜索阶段
 * - action：`Click`、`<<< >>>` 阶段标记、战斗与登录里程碑、卡死/错误
 *
 * 只读来自 `source == "alas"` 的行；runner/gui 日志只做原样镜像，不参与状态提炼。
 * 解析失败或普通行返回空列表，绝不影响日志镜像本身。
 */
class AlasLogParser {

    @Volatile
    var currentTask: String = "idle"
        private set

    @Volatile
    var currentScene: String = "unknown"
        private set

    fun context(): MounterContext = MounterContext(task = currentTask, scene = currentScene)

    fun consume(source: String, message: String): List<MounterEvent> {
        if (source != SOURCE_ALAS) return emptyList()
        val events = ArrayList<MounterEvent>(3)
        parseTask(message, events)
        parseScene(message, events)
        parseAction(message, events)
        return events
    }

    private fun parseTask(message: String, events: MutableList<MounterEvent>) {
        START_TASK.matchEntire(message)?.let { match ->
            val name = match.groupValues[1].trim().ifEmpty { "idle" }
            currentTask = name
            events += MounterEvent("INFO", "task", "start: $name")
            return
        }
        END_TASK.matchEntire(message)?.let { match ->
            val name = match.groupValues[1].trim()
            events += MounterEvent("INFO", "task", "end: $name")
            if (currentTask == name) currentTask = "idle"
            return
        }
        TASK_CALL.matchEntire(message)?.let { match ->
            val name = match.groupValues[1].trim()
            if (name.isNotEmpty()) {
                currentTask = name
                events += MounterEvent("INFO", "task", "call: $name")
            }
            return
        }
        CAMPAIGN_RUN.matchEntire(message)?.let { match ->
            val event = match.groupValues[1]
            val map = match.groupValues[2]
            events += MounterEvent(
                "INFO",
                "task",
                "campaign: task=$currentTask event=\"$event\" map=$map",
            )
        }
    }

    private fun parseScene(message: String, events: MutableList<MounterEvent>) {
        val next = sceneFor(message) ?: return
        if (next == currentScene) return
        val previous = currentScene
        currentScene = next
        val text = if (previous == "unknown") next else "$previous -> $next"
        events += MounterEvent("INFO", "scene", text)
    }

    private fun sceneFor(message: String): String? {
        if (message == "Unknown ui page") return "unknown"
        UI_PAGE.matchEntire(message)?.let { return it.groupValues[1] }
        PAGE_ARRIVE.matchEntire(message)?.let { return it.groupValues[1] }
        PAGE_SWITCH.matchEntire(message)?.let { return it.groupValues[1] }
        return when {
            message.startsWith("Auto Search combat ") -> "battle"
            message.startsWith("Battle status ") -> "battle"
            message == "Auto search moving" -> "auto_search_map"
            else -> null
        }
    }

    private fun parseAction(message: String, events: MutableList<MounterEvent>) {
        CLICK.matchEntire(message)?.let { match ->
            events += MounterEvent(
                "INFO",
                "action",
                "click (${match.groupValues[1]},${match.groupValues[2]}) @ ${match.groupValues[3].trim()}",
            )
            return
        }
        STAGE.matchEntire(message)?.let { match ->
            events += MounterEvent("INFO", "action", "stage: ${match.groupValues[1].trim()}")
            return
        }
        when {
            message == "Auto Search combat loading" ->
                events += MounterEvent("INFO", "action", "combat loading")
            message == "Auto Search combat execute" ->
                events += MounterEvent("INFO", "action", "combat execute")
            message == "Auto Search combat status" ->
                events += MounterEvent("INFO", "action", "combat status")
            message == "Auto search moving" ->
                events += MounterEvent("INFO", "action", "auto search moving")
            message == "Combat end." ->
                events += MounterEvent("INFO", "action", "combat end")
            message.startsWith("Battle status ") ->
                events += MounterEvent("INFO", "action", "battle status: ${message.removePrefix("Battle status ")}")
            message == "Login success" ->
                events += MounterEvent("INFO", "action", "login success")
            message.startsWith("GameStuckError:") ->
                events += MounterEvent("ERROR", "action", message)
            message == "Game not running" ->
                events += MounterEvent("WARNING", "action", message)
            message.startsWith("Saving error:") ->
                events += MounterEvent("WARNING", "action", message)
        }
    }

    private companion object {
        const val SOURCE_ALAS = "alas"
        val START_TASK = Regex("""^Scheduler: Start task `([^`]+)`$""")
        val END_TASK = Regex("""^Scheduler: End task `([^`]+)`$""")
        val TASK_CALL = Regex("""^Task call: (.+)$""")
        val CAMPAIGN_RUN = Regex("""^Campaign run: event="([^"]*)", name=(\S+)$""")
        val UI_PAGE = Regex("""^\[UI] (page_[A-Za-z0-9_]+)$""")
        val PAGE_ARRIVE = Regex("""^Page arrive: (page_[A-Za-z0-9_]+)$""")
        val PAGE_SWITCH = Regex("""^Page switch: \S+ -> (page_[A-Za-z0-9_]+)$""")
        val CLICK = Regex("""^Click \(\s*(\d+),\s*(\d+)\) @ (.+)$""")
        val STAGE = Regex("""^<<<\s*(.+?)\s*>>>$""")
    }
}
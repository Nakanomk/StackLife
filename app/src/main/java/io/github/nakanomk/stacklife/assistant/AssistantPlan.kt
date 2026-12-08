package io.github.nakanomk.stacklife.assistant

import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.ExactInterval
import io.github.nakanomk.stacklife.planner.OccurrenceKey
import io.github.nakanomk.stacklife.planner.PlannerCommand
import io.github.nakanomk.stacklife.planner.SchedulePattern
import io.github.nakanomk.stacklife.planner.OccurrenceEdit
import io.github.nakanomk.stacklife.planner.TaskStep
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.json.*
import java.util.PriorityQueue

internal data class StepAlias(val owner: Pair<String, String>, val label: String)

/** Local read provenance, never sent to a provider. A recheck must obtain each identity from its original scope again. */
internal class StepReads {
    val identities = linkedMapOf<JsonObject, MutableMap<String, MutableSet<String>>>()
    val occurrences = mutableMapOf<String, Pair<OccurrenceKey, JsonObject>>()
    val photos = mutableMapOf<String, String>()
    val stepBaselines = mutableMapOf<Pair<String, String>, List<TaskStep>>()
    val createdSteps = mutableMapOf<StepAlias, String>()
}

internal data class PlanStep(val input: JsonObject, val command: PlannerCommand?, val label: String,
    val reads: StepReads, val window: PlanningWindow? = null, val slot: ExactInterval? = null,
    val oldSlot: ExactInterval? = null, val reason: String? = null, val assumption: String? = null) {
    private val displayed = slot ?: when (command) {
        is PlannerCommand.SetSchedule -> if (command.enabled) (command.pattern as? SchedulePattern.Once)?.interval else null
        is PlannerCommand.SetOccurrenceOverride -> (command.edit as? OccurrenceEdit.MoveThis)?.interval
        else -> null
    }
    private val zone = window?.zone ?: displayed?.let { OffsetDateTime.parse(input.getValue("pattern").jsonObject.getValue("start").jsonPrimitive.content).offset }
    val start = displayed?.let { Instant.ofEpochMilli(it.startMillis).atZone(zone).toOffsetDateTime().toString() }
    val end = displayed?.let { Instant.ofEpochMilli(it.endMillis).atZone(zone).toOffsetDateTime().toString() }
}

internal class AssistantPlan(val version: Int, val steps: List<PlanStep>, val baseRevision: Long?) {
    val commands = steps.mapNotNull { it.command }
    val warnings = buildList {
        for (step in steps) {
            step.reason?.let { add("${step.label}: $it") }
            step.assumption?.let { add("${step.label}: $it") }
        }
    }
    val summary = buildString {
        append(uiText({ "Plan $version · ${commands.size} changes" }, { "方案 $version · ${commands.size} 项拟更改" }))
        for ((i, step) in steps.withIndex()) {
            append("\n${i + 1}. ${step.label}")
            if (step.start != null) append(" · ").append(step.start).append(" → ").append(step.end)
            else step.reason?.let { append(" · ").append(it) }
            step.assumption?.let { append(" · ").append(it) }
        }
    }
    fun modelContext(): JsonElement = buildJsonObject {
        put("version", version)
        putJsonArray("steps") { steps.forEachIndexed { i, step -> add(buildJsonObject {
            put("index", i); put("action", step.label)
            step.start?.let { put("start", it); put("end", step.end) }
            step.reason?.let { put("unscheduled", it) }; step.assumption?.let { put("assumption", it) }
        }) } }
    }
}

internal data class PlanInput(val input: JsonObject, val locked: PlanStep? = null, val createdSteps: Map<StepAlias,String> = emptyMap())

internal fun planInputs(args: JsonObject, previous: AssistantPlan?): List<PlanInput> {
    if (previous == null) {
        require("commands" in args) { uiText("Create a plan before revising it.", "请先创建方案，再提交修订。") }
        return args.getValue("commands").jsonArray.map { PlanInput(it.jsonObject) }
    }
    require(args["baseVersion"]?.jsonPrimitive?.intOrNull == previous.version) {
        uiText("Revise the current plan using its exact baseVersion.", "请使用当前方案的 baseVersion 提交修订。")
    }
    val edits = mutableMapOf<Int, PlanInput?>()
    fun change(index: Int, input: PlanInput?) {
        require(index in previous.steps.indices && index !in edits) { uiText("Each changed index must name a different existing step.", "每个修订索引必须指向不同的已有步骤。") }
        edits[index] = input
    }
    args["edits"]?.jsonArray?.forEach { val e = it.jsonObject; change(e.getValue("index").jsonPrimitive.int, PlanInput(e.getValue("command").jsonObject)) }
    args["remove"]?.jsonArray?.forEach { change(it.jsonPrimitive.int, null) }
    val append = args["append"]?.jsonArray.orEmpty()
    require(edits.isNotEmpty() || append.isNotEmpty()) { uiText("Make at least one edit, removal or addition.", "请至少替换、移除或新增一个步骤。") }
    // A locked reference binds to the same producer slot, not whichever replacement declares its name.
    val removedRefs = HashSet<String>(); val removedTasks = HashSet<String>()
    for ((i, replacement) in edits) {
        val old = previous.steps[i].input
        val next = replacement?.input
        val retained = next?.let(::producers).orEmpty()
        for ((name, slot) in producers(old)) if (retained[name] != slot) removedRefs += "@$name"
        if (old.text("kind") == "auto_schedule" && (next?.text("kind") != "auto_schedule" || next.text("taskId") != old.text("taskId")))
            removedTasks += old.getValue("taskId").jsonPrimitive.content
    }
    if (removedRefs.isNotEmpty() || removedTasks.isNotEmpty()) for ((i, step) in previous.steps.withIndex()) if (i !in edits) {
        fun requireKept(kept: Boolean) = require(kept) { uiText("Also revise the step that uses the changed producer.", "请同时修订引用已更换来源的步骤。") }
        symbols(step.input, { _, _ -> }, { id, _ -> requireKept(id !in removedRefs) })
        requireKept(step.input.afterTasks().none { it in removedTasks })
    }
    return buildList {
        previous.steps.forEachIndexed { i, step -> if (i in edits) edits[i]?.let(::add) else add(PlanInput(step.input, step)) }
        append.forEach { add(PlanInput(it.jsonObject)) }
    }
}

private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.content
internal fun JsonObject.afterTasks() = this["afterTaskIds"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()

private val idFields = mapOf("taskId" to "task", "scheduleId" to "task", "graphId" to "graph", "frameId" to "frame",
    "countdownId" to "countdown", "nodeId" to "node", "goalId" to "node", "from" to "node", "to" to "node")
private val idArrays = mapOf("taskIds" to "task", "afterTaskIds" to "task", "countdownIds" to "countdown")

private fun producers(o: JsonObject): Map<String, String> = buildMap {
    val kind = o.text("kind")
    o.text("ref")?.let { put(it, "$kind:ref") }
    o["tasks"]?.jsonArray?.forEachIndexed { i, t -> t.jsonObject.text("ref")?.let { put(it, "$kind:tasks:$i") } }
    o["edits"]?.jsonArray?.forEachIndexed { i, e -> e.jsonObject.text("ref")?.let { put(it, "$kind:edits:$i:${e.jsonObject.text("kind")}") } }
    o["taskRefs"]?.jsonObject?.forEach { (node, ref) -> put(ref.jsonPrimitive.content, "$kind:taskRefs:$node") }
}

private fun symbols(o: JsonObject, declare: (String?, String) -> Unit, use: (String, String) -> Unit) {
    for ((key, value) in o) {
        idFields[key]?.let { use(value.jsonPrimitive.content, it) }
        idArrays[key]?.let { type -> for (id in value.jsonArray) use(id.jsonPrimitive.content, type) }
    }
    (o["source"] as? JsonObject)?.let { symbols(it, declare, use) }
    (o["subject"] as? JsonObject)?.let { symbols(it, declare, use) }
    o["edits"]?.jsonArray?.forEach { symbols(it.jsonObject, declare, use) }
    o["tasks"]?.jsonArray?.forEach { declare(it.jsonObject.text("ref"), "task") }
    o["taskRefs"]?.jsonObject?.forEach { (node, ref) -> use(node, "node"); declare(ref.jsonPrimitive.content, "task") }
    val type = when (o.text("kind")) {
        "task_add" -> "task"; "graph_create" -> "graph"; "countdown_add" -> "countdown"
        "frame_create", "frame_push", "graph_frame" -> "frame"; "add_node", "link_existing" -> "node"; else -> return
    }
    declare(o.text("ref"), type)
}

/** Validate ordered, typed creation refs before compiling even an unschedulable step. Text beginning with @ isn't an ID. */
internal fun validateReferences(inputs: List<PlanInput>) {
    require(inputs.size <= 64) { uiText("A plan can contain at most 64 steps.", "单份方案最多包含 64 步。") }
    val declared = mutableMapOf<String, String>()
    fun declare(name: String?, type: String) {
        if (name == null) return
        require(name.isNotBlank() && name == name.trim() && !name.startsWith('@') && declared.put("@$name", type) == null) {
            uiText("Creation references must be unique, nonblank bare names.", "新建引用必须为非空、不带 @ 且不重复的名称。") }
    }
    fun use(id: String, type: String) {
        if (id.startsWith('@')) require(declared[id] == type) {
            uiText({ "Missing or incompatible reference: $id" }, { "引用未声明或类型不符：$id" }) }
    }
    for (item in inputs) symbols(item.input, ::declare, ::use)
}

/** Stable among ready tasks; a forward dependency changes allocation order, never the business queue. */
internal fun allocationOrder(inputs: List<PlanInput>): List<Int> {
    val taskSteps = mutableMapOf<String, Int>()
    for ((i, item) in inputs.withIndex()) if (item.input.text("kind") == "auto_schedule") {
        require(taskSteps.put(item.input.text("taskId")!!, i) == null) { uiText("Schedule each task only once per plan.", "每份方案中每项任务只能自动安排一次。") }
    }
    val occurrenceSteps = inputs.indices.filter { inputs[it].input.text("kind") == "auto_schedule_occurrence" }
    if (taskSteps.isEmpty()) return occurrenceSteps
    val outgoing = Array(inputs.size) { mutableListOf<Int>() }; val degree = IntArray(inputs.size)
    for ((_, i) in taskSteps) for (id in inputs[i].input.afterTasks().distinct()) {
        val predecessor = requireNotNull(taskSteps[id]) { uiText("A scheduling dependency is missing from the plan.", "方案中缺少排程所依赖的任务。") }
        outgoing[predecessor] += i; degree[i]++
    }
    val ready = PriorityQueue<Int>(); taskSteps.values.filterTo(ready) { degree[it] == 0 }
    ready.addAll(occurrenceSteps)
    return buildList {
        while (ready.isNotEmpty()) {
            val i = ready.remove(); add(i); for (next in outgoing[i]) if (--degree[next] == 0) ready.add(next)
        }
        require(size == taskSteps.size + occurrenceSteps.size) { uiText("Scheduling dependencies contain a cycle.", "排程依赖成环。") }
    }
}

internal fun String.planLabel(): String = if (length <= 120) this else substring(0, if (this[119].isHighSurrogate()) 119 else 120) + "…"

internal fun actionLabel(o: JsonObject, taskName: String?): String {
    val action = when (val kind = o.text("kind")!!) {
        "task_add" -> uiText("Add task", "新增任务"); "task_edit" -> uiText("Edit task", "修改任务")
        "task_finish" -> uiText("Finish task", "完成任务"); "task_remove" -> uiText("Remove task", "删除任务")
        "queue_order" -> uiText("Reorder queue", "调整队列顺序")
        "frame_create" -> uiText("Create frame", "创建栈帧"); "frame_push" -> uiText("Save tasks to frame", "任务压栈")
        "frame_restore" -> uiText("Restore frame", "恢复栈帧"); "frame_add_reason" -> uiText("Amend frame reason", "补充栈帧原因")
        "set_schedule" -> uiText("Change schedule", "更改排程"); "set_occurrence_override" -> uiText("Change occurrence", "更改发生项")
        "set_occurrence_completion" -> uiText("Change completion", "更改完成状态"); "set_reminders" -> uiText("Change reminders", "更改提醒")
        "term_remove" -> uiText("Remove timetable", "移除课表"); "course_import" -> uiText("Import timetable", "导入课表")
        "manual_course_add" -> uiText("Add class", "添加课程"); "graph_create" -> uiText("Create graph", "创建流程图")
        "graph_patch" -> uiText("Edit graph", "修改流程图"); "graph_remove" -> uiText("Remove graph", "移除流程图")
        "graph_queue" -> uiText("Queue graph tasks", "图任务入队"); "graph_frame" -> uiText("Save graph tasks to frame", "图任务入栈")
        "countdown_add" -> uiText("Add countdown", "新增倒数日"); "countdown_edit" -> uiText("Edit countdown", "更改倒数日")
        "countdown_remove" -> uiText("Remove countdown", "移除倒数日"); "countdown_pin" -> uiText("Change pinned countdown", "更改倒数日置顶")
        "countdown_order" -> uiText("Reorder countdowns", "调整倒数日顺序"); "prefs_set" -> uiText("Change settings", "更改设置")
        "prefs_reset" -> uiText("Reset settings", "重置设置"); else -> error(kind)
    }
    return (o.text("title") ?: taskName)?.let { "$action · ${it.planLabel()}" } ?: action
}

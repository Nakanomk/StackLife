package io.github.nakanomk.stacklife.assistant

import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.courses.BellSchedule
import io.github.nakanomk.stacklife.courses.CoursePattern
import io.github.nakanomk.stacklife.courses.ManualSeries
import io.github.nakanomk.stacklife.courses.TermSpec
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*

// This ledger belongs to one turn/consent only. Do not reuse it after the page or grant changes.
internal class PlannerTools(private val api: PlannerApi, private val location: AssistantPage, val disclosure: Disclosure,
    private val nowMillis: Long = System.currentTimeMillis(), private val includePageIds: Boolean = true) {
    private val page = location.takeIf(disclosure::includesCurrent)
    private val seen = ToolIds(page, disclosure, includePageIds)
    private val contexts = mutableMapOf<PlanningWindow, PlanningFacts>()
    // Only private recheck sets this, to the original plan's windows. Provenance-only pages need no retained calendar.
    private var replayWindows: Set<PlanningWindow>? = null
    private var revision: Long? = null
    private var unfenced = false

    private fun bind(value: Long) {
        require(revision == null || revision == value) { changedFacts() }
        revision = value
        unfenced = false
    }

    // An empty ID cannot identify a root. This indexed miss reads only the transaction's revision.
    private suspend fun fence() = bind((api.observe(PlannerQuery.Schedule("")).first() as ScheduleView).revision)

    private suspend fun readFacts(query: PlannerQuery): QueryResult {
        val versioned = when (query) {
            is PlannerQuery.Day, is PlannerQuery.Countdown, PlannerQuery.Countdowns, is PlannerQuery.Reminders, is PlannerQuery.Occurrence,
            is PlannerQuery.Graph, is PlannerQuery.Goal, is PlannerQuery.EnergyHistory -> true
            else -> false
        }
        if (!versioned && revision == null) fence()
        val result = api.observe(query).first()
        when (result) {
            is DayPlan -> bind(result.revision); is CountdownView -> bind(result.revision); is CountdownsView -> bind(result.revision)
            is ReminderView -> bind(result.revision); is GraphDetail -> bind(result.revision); is GoalOrder -> bind(result.revision)
            is OccurrenceView -> bind(result.revision)
            is EnergyHistoryView -> bind(result.revision)
            else -> unfenced = true
        }
        return result
    }

    private suspend fun context(window: PlanningWindow): PlanningFacts {
        require(ReadArea.DAY in disclosure.extra || window.from == window.through && page == AssistantPage.Day(window.from, window.zone)) {
            uiText("Authorize schedules on other dates first.", "请先授权其他日期的日程。")
        }
        contexts[window]?.let { fence(); return it }
        val replay = replayWindows
        require(replay != null || contexts.size < 2) { uiText("Use at most two planning windows per turn.", "每轮最多查询两个排程日期范围。") }
        return PlanningFacts.read(window) { readFacts(it) as DayPlan }.also { if (replay == null || window in replay) contexts[window] = it }
    }

    suspend fun query(arguments: JsonObject): JsonElement = withContext(Dispatchers.Default) { prepareQuery(arguments)() }

    fun prepareQuery(arguments: JsonObject): suspend () -> JsonElement = prepareQuery(arguments, emptyMap())

    private fun prepareQuery(arguments: JsonObject, trusted: Map<String, Set<String>>): suspend () -> JsonElement {
        checkPlannerQuery(arguments)
        val kind = arguments.string("kind")
        val zone = (page as? AssistantPage.Day)?.zone ?: ZoneId.systemDefault()
        fun projection(): ToolProjection {
            seen.origin = arguments
            return ToolProjection(disclosure, seen, arguments.optInt("offset") ?: 0, arguments.optInt("limit") ?: TOOL_PAGE_SIZE, trusted)
        }
        suspend fun restoreTaskDetails(context: PlanningFacts? = null) {
            if (trusted.isEmpty()) return
            for (id in trusted["taskId"].orEmpty()) if (id !in seen.returnedTasks) {
                val scopedDetail = id in trusted["workspaceDetail"].orEmpty() && (ReadArea.WORKSPACE in disclosure.extra || page == AssistantPage.Task(id))
                if (context?.owner(id) == null && !scopedDetail) continue
                val task = (readFacts(PlannerQuery.Task(id)) as TaskView).task ?: continue
                seen.tasks += id; seen.returnedTasks += id; seen.taskNames[id] = task.title.planLabel(); seen.granted("taskId", id)
            }
        }
        require(kind == "energy_summary" || page != null || disclosure.extra.isNotEmpty()) {
            uiText("Planner reads are off for this conversation.", "此对话未授权业务数据查询。")
        }
        if (kind == "energy_summary") {
            val range = EnergyDisclosureRange(date(arguments.string("fromDate")).toEpochDay(),
                date(arguments.string("throughDate")).toEpochDay(), arguments.string("zone"))
            disclosure.authorize(range)
            val query = PlannerQuery.EnergyHistory(range.from, range.through, ZoneId.of(range.zoneId))
            return { projection().project(location, query, readFacts(query), false) }
        }
        if (kind == "planning_context") {
            val z = try { ZoneId.of(arguments.string("zone")) } catch (_: java.time.DateTimeException) {
                throw IllegalArgumentException(uiText("Choose an IANA time zone.", "请选择 IANA 时区。"))
            }
            val window = PlanningWindow(date(arguments.string("fromDate")), date(arguments.string("throughDate")), z)
            return {
                val facts = context(window)
                projection().planning(facts).also { restoreTaskDetails(facts) }
            }
        }
        if (kind == "reminders") {
            val subject = subject(arguments.getValue("subject").jsonObject)
            val read = PlannerQuery.Reminders(subject)
            return { projection().project(location, read, readFacts(read), false) }
        }
        val target = when (kind) {
            "current" -> location
            "queue" -> AssistantPage.Queue
            "task" -> AssistantPage.Task(arguments.string("taskId"))
            "frames" -> AssistantPage.Frames
            "frame" -> AssistantPage.Frame(arguments.string("frameId"))
            "graphs" -> AssistantPage.Graphs
            "graph", "goal" -> AssistantPage.Graph(arguments.string("graphId"))
            "node" -> AssistantPage.Graph(arguments.string("graphId"), arguments.string("nodeId"))
            "countdowns" -> AssistantPage.Countdowns
            "countdown" -> AssistantPage.Countdown(arguments.string("countdownId"))
            "terms" -> AssistantPage.Terms
            "week" -> AssistantPage.Week(arguments.string("termId"), arguments.int("week"))
            "day" -> AssistantPage.Day(date(arguments.string("date")), zone)
            "settings" -> AssistantPage.Settings
            else -> throw IllegalArgumentException(uiText("Unsupported query.", "不支持的查询。"))
        }
        val area = target.area
        val withinGraph = target is AssistantPage.Graph && page is AssistantPage.Graph && page.id == target.id
        require(target == page || withinGraph || (page == AssistantPage.Countdowns && target is AssistantPage.Countdown && target.id in seen.countdowns) || area in disclosure.extra) { uiText("This query is outside the current page. The user must authorize that scope first.", "此查询超出当前页面；请由用户先授权相应范围。") }
        if (target is AssistantPage.CourseDraft) return {
            buildJsonObject { put("draftId", target.draftId); put("termId", target.termId) }
        }
        val read = when (target) {
            is AssistantPage.Day -> PlannerQuery.Day(target.date, target.zone)
            AssistantPage.Queue -> PlannerQuery.Queue
            is AssistantPage.Task -> PlannerQuery.Task(target.id)
            AssistantPage.Frames -> PlannerQuery.Frames
            is AssistantPage.Frame -> PlannerQuery.Frame(target.id)
            AssistantPage.Graphs -> PlannerQuery.Graphs
            is AssistantPage.Graph -> if (kind == "goal") PlannerQuery.Goal(target.id, arguments.string("goalId")) else PlannerQuery.Graph(target.id)
            AssistantPage.Terms -> PlannerQuery.Terms
            is AssistantPage.Week -> PlannerQuery.Week(target.termId, target.week)
            AssistantPage.Countdowns -> PlannerQuery.Countdowns
            is AssistantPage.Countdown -> PlannerQuery.Countdown(target.id)
            AssistantPage.Settings -> PlannerQuery.Settings
            is AssistantPage.CourseDraft -> error(uiText("Drafts provide only a local ID.", "草稿只提供本地 ID。"))
        }
        return { projection().project(target, read, readFacts(read), nodeOnly = kind == "node").also { restoreTaskDetails() } }
    }

    suspend fun proposal(arguments: JsonObject, previous: AssistantPlan? = null): ToolPlan = withContext(Dispatchers.Default) {
        checkPlannerProposal(arguments)
        if ("action" in arguments) {
            require(previous == null) { uiText("Revise or cancel the active plan first.", "请先修订或取消当前方案。") }
            ToolPlan.OpenImporter
        } else {
            previous?.baseRevision?.let { expected ->
                if (revision == null) fence()
                require(revision == expected) { changedFacts() }
            }
            ToolPlan.Commands(compile(planInputs(arguments, previous), Math.incrementExact(previous?.version ?: 0)))
        }
    }

    suspend fun recheck(previous: AssistantPlan): AssistantPlan = withContext(Dispatchers.Default) {
        // Local-only replay, including a fresh ledger. Never grant replayed IDs to a subsequent provider call.
        val fresh = PlannerTools(api, location, disclosure, nowMillis, includePageIds)
        fresh.replayWindows = previous.steps.mapNotNullTo(HashSet()) { it.window }
        fresh.fence()
        val required = linkedMapOf<JsonObject, MutableMap<String, MutableSet<String>>>()
        for (step in previous.steps) for ((q, kinds) in step.reads.identities) {
            val ids = required.getOrPut(q) { mutableMapOf() }
            for ((kind, values) in kinds) ids.getOrPut(kind) { mutableSetOf() }.addAll(values)
        }
        for ((q, ids) in required) fresh.prepareQuery(q, ids)()
        for (step in previous.steps) for ((owner, baseline) in step.reads.stepBaselines) require(fresh.seen.stepLists[owner] == baseline) {
            uiText("These steps changed. Read them again before proposing a replacement.", "步骤已变更，请重新读取后再提议替换。")
        }
        val refreshedWindows = mutableMapOf<PlanningWindow, String>()
        val refreshedTokens = mutableMapOf<String, String>()
        val inputs = previous.steps.map { step ->
            val contextId = step.window?.let { refreshedWindows.getOrPut(it) { fresh.context(it).id } }
            if (step.input.string("kind") == "auto_schedule_occurrence") {
                val token = step.input.string("occurrenceId")
                val facts = fresh.context(requireNotNull(step.window))
                val key = step.reads.occurrences.getValue(token).first
                val row = requireNotNull(facts.pending.find { it.key == key && !it.completed }) { changedFacts() }
                facts.disclosedPending[key] = row
                fresh.seen.origin = step.reads.occurrences.getValue(token).second
                fresh.seen.pendingKeys += row.key
                refreshedTokens[token] = fresh.seen.disclose(key)
            }
            for ((old, proof) in step.reads.occurrences) refreshedTokens.getOrPut(old) {
                fresh.refreshOccurrence(proof.first, proof.second)
            }
            fun refresh(o: JsonObject): JsonObject = JsonObject(o.mapValues { (key, value) -> when {
                key == "occurrenceId" -> JsonPrimitive(refreshedTokens.getValue(value.jsonPrimitive.content))
                key == "imageId" && value != JsonNull -> JsonPrimitive(fresh.seen.freshPhoto(step.reads.photos.getValue(value.jsonPrimitive.content)))
                key == "contextId" -> JsonPrimitive(requireNotNull(contextId))
                value is JsonObject -> refresh(value)
                value is JsonArray -> JsonArray(value.map { if (it is JsonObject) refresh(it) else it })
                else -> value
            } })
            val input = refresh(step.input)
            when (input.string("kind")) {
                "set_reminders" -> {
                    val target = fresh.subject(input.getValue("subject").jsonObject)
                    val id = (target as? ReminderSubject.Schedule)?.id
                    if (id == null || !id.startsWith('@')) fresh.readFacts(PlannerQuery.Reminders(target))
                }
                "prefs_set", "prefs_reset" -> if (page == AssistantPage.Settings || ReadArea.SETTINGS in disclosure.extra)
                    fresh.readFacts(PlannerQuery.Settings)
                "manual_course_add" -> if ("newTerm" in input) fresh.query(buildJsonObject { put("kind", "terms") })
                "course_import" -> require(page is AssistantPage.CourseDraft && page.draftId == input.string("draftId"))
            }
            PlanInput(input, createdSteps = step.reads.createdSteps)
        }
        fresh.compile(inputs, Math.incrementExact(previous.version))
    }

    private suspend fun refreshOccurrence(key: OccurrenceKey, source: JsonObject): String {
        seen.currentToken(key)?.let { return it }
        // A move or a newly inserted row can put the original occurrence off its former page.
        // Resolve the *trusted original key* locally; a model never gets this lookup operation.
        val zone = (page as? AssistantPage.Day)?.zone ?: ZoneId.systemDefault()
        val resolved = readFacts(PlannerQuery.Occurrence(key, zone)) as OccurrenceView
        val row = resolved.occurrence
        require(row != null || resolved.pending != null) { uiText("The original occurrence no longer exists.", "原发生项已不存在。") }
        val kind = source.string("kind")
        val allowed = when {
            kind == "planning_context" -> {
                val facts = context(PlanningWindow(date(source.string("fromDate")), date(source.string("throughDate")), ZoneId.of(source.string("zone"))))
                facts.pending.any { it.key == key && !it.completed }
            }
            kind == "day" || kind == "current" && page is AssistantPage.Day -> ReadArea.DAY in disclosure.extra ||
                page is AssistantPage.Day && (resolved.pending?.completed == false || row != null && PlannerQuery.Day(page.date, page.zone).let {
                    ExactInterval(row.startMillis, row.endMillis).intersects(it.startMillis, it.endMillis) })
            (kind == "week" || kind == "current" && page is AssistantPage.Week) && key is OccurrenceKey.Course ->
                ReadArea.COURSES in disclosure.extra || page is AssistantPage.Week && key.occurrence.termId == page.termId && key.occurrence.week == page.week
            else -> false
        }
        require(allowed) { uiText("The occurrence moved outside the authorized window.", "发生项已移出授权窗口。") }
        seen.origin = source
        resolved.pending?.let { seen.pendingKeys += it.key }
        return seen.disclose(key)
    }

    private suspend fun compile(inputs: List<PlanInput>, version: Int): AssistantPlan {
        validateReferences(inputs)
        val order = allocationOrder(inputs)
        val result = arrayOfNulls<PlanStep>(inputs.size)
        seen.beginStepAliases(inputs)
        for ((i, item) in inputs.withIndex()) {
            if (item.locked != null) result[i] = item.locked
            else if (item.input.string("kind") != "auto_schedule" && item.input.string("kind") != "auto_schedule_occurrence") {
                val reads = StepReads().apply { createdSteps.putAll(item.createdSteps) }
                val cmd = seen.record(reads) { command(item.input) }
                result[i] = PlanStep(item.input, cmd, actionLabel(item.input, item.input.optString("taskId")?.let(seen.taskNames::get)), reads)
            }
        }
        if (order.isNotEmpty()) allocate(inputs, result, order)
        if (unfenced || revision == null && result.any { it != null && it.reads.identities.isNotEmpty() }) fence()
        return AssistantPlan(version, result.map { requireNotNull(it) }, revision)
    }

    private data class TaskChanges(val created: TaskInput? = null, val assumedMinutes: Boolean = false,
        val owner: Owner? = null, val frameId: String? = null, val title: String? = null, val minutes: Int? = null, val defaults: TaskScheduleDefaults? = null)

    private suspend fun allocate(inputs: List<PlanInput>, result: Array<PlanStep?>, order: List<Int>) {
        val calendars = contexts.values.associateWith { it.calendar() }
        fun change(slot: ExactInterval?, delta: Int) {
            if (slot != null) for ((facts, calendar) in calendars) facts.clip(slot)?.let { calendar.change(it, delta) }
        }
        val taskChanges = HashMap<String, TaskChanges>()
        val atStep = arrayOfNulls<TaskChanges>(inputs.size)
        val directRoots = mutableMapOf<String, SchedulePattern?>()
        val directOccurrences = mutableMapOf<OccurrenceKey.Schedule, ExactInterval?>()
        val explicitKeys = mutableSetOf<OccurrenceKey.Schedule>()
        val completionEdits = mutableSetOf<OccurrenceKey>()
        val autoKeys = mutableSetOf<OccurrenceKey>()
        var unknownBusy = false
        val frames = HashMap<String, Set<String>>()
        var restorePolicy: RestorePolicy? = null
        var swapped = false
        val generatedGraphs = result.mapNotNullTo(hashSetOf()) { (it?.command as? PlannerCommand.GraphFrame)?.takeIf { cmd -> cmd.taskRefs.isNotEmpty() }?.graphId }
        val templates = mutableMapOf<String, MutableMap<String, TaskChanges>>()
        suspend fun templatesFor(id: String) = templates.getOrPut(id) {
            val values = mutableMapOf<String, TaskChanges>()
            if (!id.startsWith('@')) for (n in (readFacts(PlannerQuery.Graph(id)) as GraphDetail).nodes) if (n.link == null)
                values[n.id] = TaskChanges(TaskInput(n.title, n.notes, n.minutes, icon = n.icon, scheduleDefaults = neutralDefaults))
            values
        }
        fun owner(id: String, value: Owner, frameId: String? = null) {
            taskChanges[id] = (taskChanges[id] ?: TaskChanges()).copy(owner = value, frameId = frameId)
        }
        for ((i, item) in inputs.withIndex()) {
            val step = result[i]
            if (item.input.string("kind") == "auto_schedule_occurrence") continue
            if (item.input.string("kind") == "auto_schedule") {
                val current = taskChanges[item.input.string("taskId")]
                atStep[i] = if (swapped && current?.owner == null) (current ?: TaskChanges()).copy(owner = Owner.FRAME) else current
                continue
            }
            when (val cmd = step?.command) {
                is PlannerCommand.TaskAdd -> cmd.task.ref?.let {
                    taskChanges["@$it"] = TaskChanges(cmd.task, "minutes" !in item.input, Owner.QUEUE, defaults = cmd.task.scheduleDefaults)
                }
                is PlannerCommand.TaskEdit -> {
                    val before = taskChanges[cmd.taskId] ?: TaskChanges()
                    taskChanges[cmd.taskId] = before.copy(title = cmd.title ?: before.title, minutes = cmd.minutes ?: before.minutes,
                        defaults = cmd.scheduleDefaults ?: before.defaults)
                }
                is PlannerCommand.TaskFinish -> owner(cmd.taskId, Owner.DONE)
                is PlannerCommand.TaskRemove -> owner(cmd.taskId, Owner.REMOVED)
                is PlannerCommand.FramePush -> {
                    val frameId = cmd.ref?.let { "@$it" }
                    if (frameId != null) frames[frameId] = cmd.taskIds.toSet()
                    cmd.taskIds.forEach { owner(it, Owner.FRAME, frameId) }
                }
                is PlannerCommand.FrameCreate -> {
                    val frameId = cmd.ref?.let { "@$it" }; val members = hashSetOf<String>()
                    cmd.tasks.forEachIndexed { n, t -> t.ref?.let {
                        members += "@$it"
                        taskChanges["@$it"] = TaskChanges(t, "minutes" !in item.input.getValue("tasks").jsonArray[n].jsonObject,
                            Owner.FRAME, frameId, defaults = t.scheduleDefaults)
                    } }
                    if (frameId != null) frames[frameId] = members
                }
                is PlannerCommand.GraphPatch -> if (cmd.graphId in generatedGraphs) {
                    val nodes = templatesFor(cmd.graphId)
                    cmd.edits.forEachIndexed { n, e -> when (e) {
                        is GraphEdit.AddNode -> e.ref?.let { nodes["@$it"] = TaskChanges(TaskInput(e.title, e.notes, e.minutes, icon = e.icon, scheduleDefaults = neutralDefaults),
                            assumedMinutes = "minutes" !in item.input.getValue("edits").jsonArray[n].jsonObject) }
                        is GraphEdit.EditNode -> nodes[e.nodeId]?.let { before ->
                            val t = requireNotNull(before.created)
                            nodes[e.nodeId] = before.copy(created = t.copy(title = e.title ?: t.title, notes = e.notes ?: t.notes,
                                minutes = e.minutes ?: t.minutes, icon = e.icon ?: t.icon), assumedMinutes = before.assumedMinutes && e.minutes == null)
                        }
                        is GraphEdit.RemoveNode -> nodes.remove(e.nodeId)
                        else -> Unit
                    } }
                }
                is PlannerCommand.GraphFrame -> {
                    val frameId = cmd.ref?.let { "@$it" }; val members = hashSetOf<String>()
                    if (cmd.taskRefs.isNotEmpty()) {
                        val nodes = templatesFor(cmd.graphId)
                        for ((node, ref) in cmd.taskRefs) {
                            // BatchDraft checks goal reachability; only templates materialize new tasks, with neutral defaults.
                            val template = requireNotNull(nodes[node]) { uiText("A generated task reference must name a template.", "生成任务的引用须指向模板节点。") }
                            members += "@$ref"; taskChanges["@$ref"] = template.copy(owner = Owner.FRAME, frameId = frameId)
                        }
                    }
                    if (frameId != null) frames[frameId] = members
                }
                is PlannerCommand.SetRestorePolicy -> restorePolicy = cmd.policy
                is PlannerCommand.FrameRestore -> {
                    val source = frames.getOrPut(cmd.frameId) {
                        val frame = requireNotNull((readFacts(PlannerQuery.Frame(cmd.frameId)) as FrameDetailResult).frame) { uiText("The frame no longer exists.", "栈帧已不存在。") }
                        frame.items.asSequence().filter { it.restorable }.map { it.taskId }.toSet()
                    }
                    fun stillMember(id: String): Boolean = id in source && taskChanges[id].let { it?.owner == null || it.owner == Owner.FRAME && it.frameId == cmd.frameId }
                    val selected = if (cmd.mode == RestoreMode.ALL) source.filter(::stillMember) else cmd.taskIds.also {
                        require(it.all(::stillMember)) { uiText("The selected tasks no longer belong to this frame.", "所选任务已不属于此栈帧。") }
                    }
                    if (cmd.mode == RestoreMode.ALL) {
                        val policy = restorePolicy ?: (readFacts(PlannerQuery.Settings) as PolicyView).policy.also { restorePolicy = it }
                        if (policy == RestorePolicy.SWAP) {
                            swapped = true
                            taskChanges.replaceAll { _, t -> if (t.owner == Owner.QUEUE) t.copy(owner = Owner.FRAME, frameId = null) else t }
                        }
                    }
                    selected.forEach { owner(it, Owner.QUEUE) }
                }
                is PlannerCommand.SetSchedule -> directRoots[cmd.id] = cmd.pattern.takeIf { cmd.enabled }
                is PlannerCommand.SetOccurrenceOverride -> {
                    explicitKeys += cmd.key
                    if (cmd.scope != EditScope.THIS) unknownBusy = true else directOccurrences[cmd.key] = (cmd.edit as? OccurrenceEdit.MoveThis)?.interval
                }
                is PlannerCommand.SetOccurrenceCompletion -> completionEdits += cmd.key
                is PlannerCommand.CourseImport, is PlannerCommand.ManualCourse -> unknownBusy = true
                else -> Unit
            }
        }
        // The draft replaces a root, even when several commands edit it. Release its original contribution once.
        if (directRoots.isNotEmpty()) {
            for ((facts, calendar) in calendars) facts.releaseOriginal(directRoots.keys, calendar)
            for (pattern in directRoots.values) when (pattern) {
                is SchedulePattern.Once -> change(pattern.interval, 1)
                is SchedulePattern.Series -> unknownBusy = true
                null -> Unit
            }
        }
        for ((key, slot) in directOccurrences) {
            if (key.scheduleId in directRoots) { unknownBusy = true; continue }
            for ((facts, calendar) in calendars) facts.releaseOccurrence(key, calendar)
            change(slot, 1)
        }
        for (step in result) if (step?.slot != null && (step.input.optString("taskId")?.let(directRoots::containsKey) != true)) {
            change(step.oldSlot, -1); change(step.slot, 1)
        }
        val byTask = HashMap<String, PlanStep>()
        var queueIds: Set<String>? = null
        for (i in order) {
            val o = inputs[i].input
            if (o.string("kind") == "auto_schedule_occurrence") {
                val locked = inputs[i].locked
                val token = o.string("occurrenceId")
                val reads = locked?.reads ?: StepReads()
                val key = (if (locked != null) reads.occurrences.getValue(token).first else seen.record(reads) { seen.occurrence(token) }) as? OccurrenceKey.Schedule
                require(key != null && autoKeys.add(key) && key !in explicitKeys && key !in completionEdits) {
                    uiText("Schedule each pending occurrence only once; do not also edit its occurrence.", "每个待排原发生项只能分配一次，不能同时显式修改该次。")
                }
                val owner = taskChanges[key.scheduleId]?.owner
                val changed = unknownBusy || key.scheduleId in directRoots || owner == Owner.DONE || owner == Owner.REMOVED
                if (locked != null) {
                    if (locked.slot != null) require(!changed && locked.slot.startMillis >= nowMillis &&
                        directOccurrences.values.none { it != null && !it.point && !locked.slot.point && it.intersects(locked.slot.startMillis, locked.slot.endMillis) } &&
                        directRoots.values.none { it is SchedulePattern.Once && !it.interval.point && !locked.slot.point &&
                            it.interval.intersects(locked.slot.startMillis, locked.slot.endMillis) }) {
                        uiText("Review the locked occurrence whose slot no longer fits.", "请重新核对时段不再可用的锁定发生项。")
                    }
                    continue
                }
                val facts = requireNotNull(contexts.values.find { it.id == o.string("contextId") }) { changedFacts() }
                val p = requireNotNull(facts.disclosedPending[key]?.takeUnless { it.completed }) {
                    uiText("Read this pending occurrence from this planning context first.", "请先在这个排程上下文中读取本次待排发生项。")
                }
                val windows = o.objects("windows").map { facts.window.interval(it.string("start"), it.string("end")) }
                val duration = o.optInt("durationMinutes")?.times(60_000L) ?: (p.previous.endMillis - p.previous.startMillis)
                val slot = if (changed) null else calendars.getValue(facts).earliest(windows, duration, nowMillis)
                val reason = when {
                    changed -> uiText("Review explicit changes to the series or timetable first.", "请先核对系列或日程的显式更改。")
                    slot == null -> uiText("No continuous free interval in the requested windows.", "所选窗口内没有连续空档。")
                    else -> null
                }
                change(slot, 1)
                result[i] = PlanStep(o, slot?.let { PlannerCommand.SetOccurrenceOverride(key, EditScope.THIS, OccurrenceEdit.MoveThis(it), facts.revision) },
                    p.title.planLabel(), reads, facts.window, slot, reason = reason)
                continue
            }
            val id = o.string("taskId")
            val local = atStep[i]
            val predecessors = o.afterTasks().map(byTask::getValue)
            val after = maxOf(nowMillis, predecessors.maxOfOrNull { it.slot?.endMillis ?: Long.MIN_VALUE } ?: Long.MIN_VALUE)
            val locked = inputs[i].locked
            if (locked != null) {
                if (locked.slot != null) require(predecessors.all { it.slot != null && it.slot.endMillis <= locked.slot.startMillis } &&
                    locked.slot.startMillis >= nowMillis && !unknownBusy && id !in directRoots &&
                    (local?.owner == null || local.owner == Owner.QUEUE) &&
                    !(locked.command is PlannerCommand.PlaceTask && local?.defaults?.repeat != null) &&
                    directOccurrences.values.none { it != null && !it.point && !locked.slot.point && it.intersects(locked.slot.startMillis, locked.slot.endMillis) } &&
                    directRoots.values.none { p -> p is SchedulePattern.Once && !p.interval.point && !locked.slot.point &&
                        p.interval.intersects(locked.slot.startMillis, locked.slot.endMillis) }) {
                    uiText("Also edit the locked step whose time or dependency no longer fits.", "请同时修订时间或依赖已不符合的锁定步骤。")
                }
                byTask[id] = locked; continue
            }
            val facts = requireNotNull(contexts.values.firstOrNull { it.id == o.string("contextId") }) {
                uiText("Query a planning context in this turn first.", "请先在本轮查询排程上下文。") }
            val reads = StepReads()
            seen.record(reads) { seen.task(id); for (pred in o.afterTasks()) seen.task(pred) }
            val windows = o.objects("windows").map { facts.window.interval(it.string("start"), it.string("end")) }
            require(windows.size in 1..28) { uiText("Specify one to 28 time windows.", "请指定 1 至 28 个时间窗口。") }
            var reason: String? = null
            val task = local?.created?.let { QueueTask(id, it.title, it.notes, it.minutes, scheduleDefaults = it.scheduleDefaults) }
                ?: if (id.startsWith('@')) null else (readFacts(PlannerQuery.Task(id)) as TaskView).task
            val root = task?.schedule
            val old = (root?.pattern as? SchedulePattern.Once)?.interval
            val defaults = local?.defaults ?: task?.scheduleDefaults
            val label = (local?.title ?: task?.title ?: id).planLabel()
            val owned = when {
                task == null -> false
                local?.owner != null -> local.owner == Owner.QUEUE
                facts.owner(id) != null -> facts.owner(id) == Owner.QUEUE
                else -> {
                    val ids = queueIds ?: (readFacts(PlannerQuery.Queue) as QueueView).tasks.mapTo(hashSetOf()) { it.id }.also { queueIds = it }
                    id in ids
                }
            }
            if (!owned)
                reason = uiText("Not in the queue.", "任务不在队列中。")
            else if (root != null && !root.enabled) reason = uiText("The existing schedule is disabled; choose whether to enable it.", "已有排程停用，请明确是否重新启用。")
            else if (root?.pattern is SchedulePattern.Series || root == null && defaults?.repeat != null)
                reason = uiText("Choose a first date or an explicit series edit scope.", "请明确重复首日或系列修改范围。")
            else if (unknownBusy || id in directRoots)
                reason = uiText("Verify the explicit timetable changes before allocating this task.", "请先核对显式日程更改，再安排此任务。")
            else if (predecessors.any { it.slot == null }) reason = uiText("A predecessor was not scheduled.", "前置任务尚未排入。")
            val duration = o.optInt("durationMinutes")?.times(60_000L) ?: old?.let { it.endMillis - it.startMillis }
                ?: ((local?.minutes ?: task?.minutes ?: 0) * 60_000L)
            var assumption: String? = null
            if (local?.assumedMinutes == true && o.optInt("durationMinutes") == null && local.minutes == null)
                assumption = uiText("Assumed the new task's default duration of 30 minutes.", "新任务按默认 30 分钟安排。")
            var slot: ExactInterval? = null
            if (reason == null) {
                change(old, -1)
                slot = calendars.getValue(facts).earliest(windows, duration, after)
                if (slot == null) { change(old, 1); reason = uiText("No continuous free interval in the requested windows.", "所选窗口内没有连续空档。") }
                else change(slot, 1)
            }
            val cmd = slot?.let { if (root == null) PlannerCommand.PlaceTask(id, it.startMillis, facts.window.zone.id, duration, expectedRevision = facts.revision)
                else PlannerCommand.SetSchedule(root.id, SchedulePattern.Once(it), expectedRevision = facts.revision) }
            val step = PlanStep(o, cmd, label, reads, facts.window, slot, old, reason, assumption)
            result[i] = step; byTask[id] = step
        }
    }

    private fun command(o: JsonObject): PlannerCommand {
        fun taskId() = seen.task(o.string("taskId"))
        fun taskIds() = o.getValue("taskIds").jsonArray.map { seen.task(it.jsonPrimitive.content) }
        fun graphId() = seen.graph(o.string("graphId"))
        val ref = o.optString("ref")
        return when (o.string("kind")) {
            "task_add" -> PlannerCommand.TaskAdd(o.input())
            "task_edit" -> PlannerCommand.TaskEdit(taskId(), o.optString("title"), o.optString("notes"), o.optInt("minutes"), scheduleDefaults=o.defaults(),
                steps=o.steps("taskId" to o.string("taskId")))
            "task_finish" -> PlannerCommand.TaskFinish(taskId())
            "task_remove" -> PlannerCommand.TaskRemove(taskId())
            "queue_order" -> PlannerCommand.QueueOrder(taskIds())
            "frame_create" -> PlannerCommand.FrameCreate(o.string("reason"), o.objects("tasks").map { it.input() }, ref)
            "frame_push" -> PlannerCommand.FramePush(o.optString("reason").orEmpty(), taskIds(), ref)
            "frame_add_reason" -> PlannerCommand.FrameAddReason(seen.frame(o.string("frameId")), o.string("reason"))
            "frame_restore" -> {
                val mode = if (o.string("mode") == "all") RestoreMode.ALL else RestoreMode.SELECTED
                val selection = if ("taskIds" in o) taskIds() else emptyList()
                require((mode == RestoreMode.ALL) == selection.isEmpty()) { uiText("Restoring a whole frame cannot specify tasks. A partial restore needs nonempty taskIds.", "整帧恢复不能指定任务；选择恢复需要非空 taskIds。") }
                PlannerCommand.FrameRestore(seen.frame(o.string("frameId")), mode, selection)
            }
            "countdown_add" -> PlannerCommand.CountdownAdd(o.string("title"), date(o.string("date")).toEpochDay(),
                o.optString("mode")?.let(CountdownMode::valueOf) ?: CountdownMode.COUNT_DOWN,
                o["pinned"]?.jsonPrimitive?.boolean ?: false, maskOpacity = o["maskOpacity"]?.jsonPrimitive?.float ?: .3f, ref = ref)
            "countdown_edit" -> PlannerCommand.CountdownEdit(seen.countdown(o.string("countdownId")), o.optString("title"),
                o.optString("date")?.let { date(it).toEpochDay() }, o.optString("mode")?.let(CountdownMode::valueOf),
                o["maskOpacity"]?.jsonPrimitive?.float, if (o["removeBackground"]?.jsonPrimitive?.boolean == true) BackgroundChange(null) else null)
            "countdown_pin" -> PlannerCommand.CountdownSetPinned(seen.countdown(o.string("countdownId")),o.getValue("pinned").jsonPrimitive.boolean)
            "countdown_remove" -> PlannerCommand.CountdownRemove(seen.countdown(o.string("countdownId")))
            "countdown_order" -> PlannerCommand.CountdownOrder(o.getValue("pinned").jsonPrimitive.boolean,
                o.getValue("countdownIds").jsonArray.map { seen.countdown(it.jsonPrimitive.content) })
            "graph_create" -> PlannerCommand.GraphCreate(o.string("title"), ref)
            "graph_patch" -> PlannerCommand.GraphPatch(graphId(), o.objects("edits").map(::edit))
            "graph_remove" -> PlannerCommand.GraphRemove(graphId())
            "graph_queue" -> PlannerCommand.GraphQueue(graphId(), seen.node(o.string("goalId")))
            "graph_frame" -> PlannerCommand.GraphFrame(graphId(), seen.node(o.string("goalId")), o.optString("reason"), ref,
                o["taskRefs"]?.jsonObject?.entries?.associate { (node, alias) -> seen.node(node) to alias.jsonPrimitive.content }.orEmpty())
            "set_schedule" -> PlannerCommand.SetSchedule(seen.schedule(o.string("scheduleId")), pattern(o.getValue("pattern").jsonObject),
                o["enabled"]?.jsonPrimitive?.boolean ?: true)
            "set_occurrence_override" -> {
                val key = seen.occurrence(o.string("occurrenceId")) as? OccurrenceKey.Schedule
                    ?: throw IllegalArgumentException(uiText("Course times are edited in the timetable.", "请在课表中编辑课程时刻。"))
                val raw = o.getValue("pattern").jsonObject; val scope = EditScope.valueOf(o.string("scope"))
                require(key.originalDay != null)
                require(key !in seen.pendingKeys || scope == EditScope.THIS) { uiText("A pending occurrence can only change THIS occurrence.", "待排发生项只能修改本次。") }
                val edit = if (raw.string("kind") == "retime") OccurrenceEdit.Retime(raw.int("minuteOfDay"),raw.optString("zone"),
                    raw.int("durationMinutes"),raw.optInt("deltaDays") ?: 0) else when (val p = pattern(raw)) {
                    null -> OccurrenceEdit.Cancel
                    is SchedulePattern.Once -> OccurrenceEdit.MoveThis(p.interval)
                    is SchedulePattern.Series -> p.segments.single().let { s ->
                        if (raw.string("kind") == "daily" && scope == EditScope.FOLLOWING) require(s.fromDay == key.originalDay)
                        require(s.endDay == null || s.rule.end == RepeatEnd.Never)
                        OccurrenceEdit.ReplaceRule(s.anchorDay,s.endDay?.let { s.rule.copy(end = RepeatEnd.Until(it)) } ?: s.rule,s.minute,s.zone,s.minutes)
                    }
                }
                PlannerCommand.SetOccurrenceOverride(key,scope,edit)
            }
            "set_occurrence_completion" -> PlannerCommand.SetOccurrenceCompletion(seen.occurrence(o.string("occurrenceId")),o.getValue("completed").jsonPrimitive.boolean)
            "set_reminders" -> PlannerCommand.SetReminders(subject(o.getValue("subject").jsonObject), ReminderPolicy(
                o.getValue("inherit").jsonPrimitive.boolean, o.objects("rules").map { r ->
                    ReminderRule(r.string("ruleId"), if (r.string("kind") == "at") ReminderWhen.AtInstant(instant(r.string("instant")))
                        else ReminderWhen.BeforeStart(r.int("leadMinutes") * 60_000L))
                }))
            "course_import" -> {
                val id = o.string("draftId")
                require(page is AssistantPage.CourseDraft && page.draftId == id) { uiText("Only the current import draft reviewed by the user can be used.", "只能使用当前已由用户核对的导入草稿。") }
                PlannerCommand.CourseImport(id)
            }
            "term_remove" -> {
                val id = seen.term(o.string("termId"))
                val source = o.optString("source")
                require(source == null || source in seen.sources[id].orEmpty()) { uiText("Query the permitted timetable sources first.", "请先查询已授权的课表来源。") }
                if (source != null) seen.used("sources", id)
                PlannerCommand.TermRemove(id, source)
            }
            "manual_course_add" -> {
                require(disclosure.courseDetails) { uiText("Authorize class names and locations first, or add the class manually in the timetable.", "请先授权课程名称与地点，或在课表中手动添加。") }
                val id = o.string("termId")
                val weeks = o.getValue("weeks").jsonArray.mapTo(mutableSetOf()) { it.jsonPrimitive.int }
                val newTerm = o["newTerm"]?.jsonObject
                val sameWeek = page is AssistantPage.Week && page.termId == id && weeks.singleOrNull() == page.week
                require(ReadArea.COURSES in disclosure.extra || (newTerm == null && sameWeek) ||
                    (newTerm != null && page == AssistantPage.Terms)) { uiText("Authorize other terms and weekly timetables first, or add classes only for this week.", "请先授权其他学期与周课表，或仅添加本周的课程。") }
                val term = newTerm?.let {
                    TermSpec(id, date(it.string("firstMonday")), it.int("totalWeeks"), BellSchedule.valueOf(it.string("initial")),
                        it.optString("switchDate")?.let(::date))
                }
                if (term == null) seen.term(id)
                PlannerCommand.ManualCourse(id, null, ManualSeries(CoursePattern(o.string("title"), o.optString("room").orEmpty(),
                    o.int("day"), o.int("firstPeriod"), o.int("lastPeriod")), weeks), createTerm = term)
            }
            "prefs_set", "prefs_reset" -> {
                val reset = o.string("kind") == "prefs_reset"
                if (o.string("group") == "workspace") PlannerCommand.SetRestorePolicy(
                    if (reset) RestorePolicy.PREPEND else RestorePolicy.valueOf(o.string("restorePolicy")))
                else {
                    val group = AppearanceGroup.entries.first { it.key == o.string("group") }
                    val fields = if (reset) null else o.getValue("values").jsonObject
                    val photos = fields != null && ("background" in fields || "pageBackgrounds" in fields)
                    val baseline = if (photos) requireNotNull(seen.material) { uiText("Query the material settings first.", "请先查询材质设置。") } else null
                    PlannerCommand.EditAppearance(AppearanceFields(group, if (baseline == null) fields else seen.resolvePhotos(requireNotNull(fields), baseline)), baseline)
                }

            }
            else -> throw IllegalArgumentException(uiText("Unsupported write proposal.", "不支持的写提案。"))
        }
    }

    private fun subject(o: JsonObject): ReminderSubject = when (o.string("kind")) {
        "schedule" -> ReminderSubject.Schedule(seen.schedule(o.string("scheduleId")))
        "occurrence" -> ReminderSubject.Occurrence(seen.occurrence(o.string("occurrenceId")))
        else -> {
            require(disclosure.courseDetails && (page == AssistantPage.Terms || page is AssistantPage.Week || ReadArea.COURSES in disclosure.extra)) {
                uiText("Authorize timetable details before accessing course-wide reminders.", "请先授权课表详情，再访问课程默认提醒。") }
            ReminderSubject.CourseDefault
        }
    }
    private fun instant(s: String): Long {
        val at = try { OffsetDateTime.parse(s) } catch (_: DateTimeParseException) {
            throw IllegalArgumentException(uiText("Use an ISO date-time with a UTC offset.", "请使用带 UTC 偏移量的 ISO 日期时间。"))
        }
        require(at.year in 1..9999) { uiText("Choose a year from 1 to 9999.", "请选择 1–9999 年。") }
        return at.toInstant().toEpochMilli()
    }
    private fun pattern(o: JsonObject): SchedulePattern? = when (o.string("kind")) {
        "once" -> instant(o.string("start")).let { SchedulePattern.Once(ExactInterval(it,Math.addExact(it,o.int("durationMinutes") * 60_000L))) }
        "daily", "repeating" -> SchedulePattern.Series(listOf(SeriesSegment(date(o.string("fromDate")).toEpochDay(),o.int("minuteOfDay"),
            o.optString("zone"),o.int("durationMinutes"),o.optString("throughDate")?.let { date(it).toEpochDay() },
            rule=o["rule"]?.jsonObject?.toRepeatRule() ?: RepeatRule(RepeatUnit.DAILY))))
        else -> null
    }
    private fun JsonObject.steps(owner: Pair<String, String>? = null): List<TaskStep>? {
        val raw = this["steps"] ?: return null
        require(disclosure.steps) { uiText("Task steps were not shared for this message.", "本条消息未授权任务步骤。") }
        val existing = if (owner == null || owner.second.startsWith('@')) null else requireNotNull(seen.readSteps(owner)) {
            uiText("Read this live item's steps before replacing them.", "请先读取该当前事项的步骤，再替换。")
        }
        val ids = existing?.mapTo(hashSetOf()) { it.id }
        val namespace = owner ?: seen.anonymousStepList()
        return raw.jsonArray.map { e ->
            val s = e.jsonObject
            val id = s.string("id")
            require(id.isNotBlank()) { uiText("A new step needs a nonblank name.", "新增步骤须有非空标识。") }
            require(ids == null || id in ids || id.startsWith("new:") && id.length > 4) {
                uiText("Use a step ID read on this item, or new:<unique name> for a new step.", "仅可使用本事项已披露的步骤 ID，或用 new:<唯一名称> 明确新增。")
            }
            TaskStep(if (ids != null && id in ids) id else seen.createStep(namespace, id), s.string("title"), s.getValue("checked").jsonPrimitive.boolean)
        }.validatedSteps()
    }
    private fun JsonObject.input() = TaskInput(string("title"), optString("notes").orEmpty(), optInt("minutes") ?: 30,
        optString("ref"), scheduleDefaults = defaults() ?: neutralDefaults, steps = steps(optString("ref")?.let { "taskId" to "@$it" }).orEmpty())
    private fun edit(o: JsonObject): GraphEdit = when (o.string("kind")) {
        "rename" -> GraphEdit.Rename(o.string("title"))
        "add_node" -> GraphEdit.AddNode(o.string("title"), o.optString("notes").orEmpty(), o.optInt("minutes") ?: 30,
            o["x"]?.jsonPrimitive?.float ?: 0f, o["y"]?.jsonPrimitive?.float ?: 0f, o.optString("ref"),
            steps = o.steps(o.optString("ref")?.let { "nodeId" to "@$it" }).orEmpty())
        "link_existing" -> {
            val s = o.getValue("source").jsonObject
            val link = if (s.string("kind") == "task") GraphLink.Task(seen.linkTask(s.string("taskId"))) else {
                val key = seen.occurrence(s.string("occurrenceId")) as? OccurrenceKey.Schedule
                require(key?.originalDay != null) { uiText("Select a dated recurring event, not a class or one-off.", "请选择重复系列的具体发生项，不可选课程或一次性时段。") }
                GraphLink.Occurrence(key.scheduleId, requireNotNull(key.originalDay))
            }
            GraphEdit.LinkExisting(link, o["x"]?.jsonPrimitive?.float ?: 0f, o["y"]?.jsonPrimitive?.float ?: 0f, o.optString("ref"))
        }
        "set_linked_completion" -> GraphEdit.SetLinkedCompletion(seen.node(o.string("nodeId")), o.getValue("completed").jsonPrimitive.boolean)
        "edit_node" -> GraphEdit.EditNode(seen.node(o.string("nodeId")), o.optString("title"), o.optString("notes"), o.optInt("minutes"),
            steps = o.steps("nodeId" to o.string("nodeId")))
        "move_node" -> GraphEdit.MoveNode(seen.node(o.string("nodeId")), o.getValue("x").jsonPrimitive.float, o.getValue("y").jsonPrimitive.float)
        "remove_node" -> GraphEdit.RemoveNode(seen.node(o.string("nodeId")))
        "add_edge" -> GraphEdit.AddEdge(seen.node(o.string("from")), seen.node(o.string("to")))
        "remove_edge" -> GraphEdit.RemoveEdge(seen.node(o.string("from")), seen.node(o.string("to")))
        else -> throw IllegalArgumentException(uiText("Unsupported graph edit.", "不支持的流程图编辑。"))
    }
}

private fun date(value: String): LocalDate {
    val date = try { LocalDate.parse(value) } catch (_: DateTimeParseException) { throw IllegalArgumentException(uiText("Enter a valid date in YYYY-MM-DD format.", "日期须为有效的 YYYY-MM-DD。")) }
    require(date.year in 1..9999) { uiText("The year is outside the supported range.", "日期年份超出范围。") }; return date
}
private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
private fun JsonObject.optString(key: String) = this[key]?.jsonPrimitive?.content
private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
private fun JsonObject.optInt(key: String) = this[key]?.jsonPrimitive?.int
private fun JsonObject.objects(key: String) = getValue(key).jsonArray.map { it.jsonObject }
private fun JsonObject.toRepeatRule() = RepeatRule(RepeatUnit.valueOf(string("unit")),optInt("every") ?: 1,optInt("weekdayMask") ?: 0,
    optInt("monthOrdinal"),this["end"]?.jsonObject?.let { end -> when (end.string("kind")) {
        "count" -> RepeatEnd.Count(end.int("total")); "until" -> RepeatEnd.Until(date(end.string("date")).toEpochDay()); else -> RepeatEnd.Never
    } } ?: RepeatEnd.Never)
private fun JsonObject.defaults() = this["scheduleDefaults"]?.jsonObject?.let { d -> TaskScheduleDefaults(
    d["repeat"]?.jsonObject?.toRepeatRule(),d["reminders"]?.jsonArray?.map { raw -> val r = raw.jsonObject
        ReminderRule(r.string("ruleId"),ReminderWhen.BeforeStart(r.int("leadMinutes")*60_000L)) }) }

internal class ToolIds(private val page: AssistantPage?, private val disclosure: Disclosure, includePageIds: Boolean) {
    private val current = buildJsonObject { put("kind", "current") }
    var origin: JsonObject = current
    private val origins = mutableMapOf<Pair<String, String>, JsonObject>()
    private var recording: StepReads? = null
    private val createdSteps = mutableMapOf<StepAlias, String>()
    private var anonymousList = 0
    fun beginStepAliases(inputs: List<PlanInput>) {
        createdSteps.clear()
        for (item in inputs) for ((alias, id) in item.locked?.reads?.createdSteps ?: item.createdSteps)
            if (alias.owner.first != "anonymous") createdSteps[alias] = id
    }
    fun anonymousStepList() = "anonymous" to (anonymousList++).toString()
    fun createStep(owner: Pair<String,String>, label: String): String {
        val alias = StepAlias(owner,label)
        val local = checkNotNull(recording).createdSteps
        return local.getOrPut(alias) {
            if (owner.first == "anonymous") java.util.UUID.randomUUID().toString()
            else createdSteps.getOrPut(alias) { java.util.UUID.randomUUID().toString() }
        }
    }
    fun <T> record(reads: StepReads, block: () -> T): T {
        recording = reads
        anonymousList = 0
        return try { block() } finally { recording = null }
    }
    fun granted(kind: String, id: String) {
        val key = when (kind) { "from", "to", "selectedNodeId", "goalId" -> "nodeId"; else -> kind }
        origins.putIfAbsent(key to id, origin)
    }
    fun used(kind: String, id: String) {
        val reads = recording ?: return
        val kinds = reads.identities.getOrPut(origins[kind to id] ?: current) { mutableMapOf() }
        kinds.getOrPut(kind) { mutableSetOf() }.add(id)
        if (kind == "taskId" && (ReadArea.WORKSPACE in disclosure.extra || page == AssistantPage.Task(id)))
            kinds.getOrPut("workspaceDetail") { mutableSetOf() }.add(id)
    }
    val tasks = mutableSetOf<String>()
    val taskNames = mutableMapOf<String, String>()
    val returnedTasks = mutableSetOf<String>()
    val stepLists = mutableMapOf<Pair<String, String>, List<TaskStep>>()
    fun readSteps(owner: Pair<String, String>): List<TaskStep>? = stepLists[owner]?.also {
        used("steps:${owner.first}", owner.second)
        recording?.stepBaselines?.put(owner, it)
    }
    val pendingKeys = mutableSetOf<OccurrenceKey.Schedule>()
    var material: Appearance? = null
    private val imageTokens = mutableMapOf<String,String>()
    private val privateImages = mutableMapOf<String,String>()
    fun projectedPhoto(spec: JsonObject): JsonObject {
        val id = spec["imageId"]?.jsonPrimitive?.contentOrNull ?: return spec
        val token = imageTokens.getOrPut(id) { java.util.UUID.randomUUID().toString().also { privateImages[it] = id } }
        return JsonObject(spec + ("imageId" to JsonPrimitive(token)))
    }
    fun resolvePhotos(fields: JsonObject, baseline: Appearance): JsonObject {
        used("group", "material")
        val initial = AppearanceGroup.MATERIAL.project(baseline)
        val result = fields.toMutableMap()
        fun merge(old: JsonObject, patch: JsonObject): JsonObject {
            val changed = patch.toMutableMap()
            // A source change replaces the other source; a crop-only patch preserves both fields.
            if ("imageId" in patch && "preset" !in patch) changed["preset"] = JsonNull
            if (patch["preset"]?.jsonPrimitive?.contentOrNull != null && "imageId" !in patch) changed["imageId"] = JsonNull
            patch["imageId"]?.jsonPrimitive?.contentOrNull?.let { token ->
                val id = requireNotNull(privateImages[token]) { uiText("Use a photo reference from this turn only.", "只能使用本轮披露的图片引用。") }
                recording?.photos?.put(token, id)
                changed["imageId"] = JsonPrimitive(id)
            }
            return JsonObject(old + changed)
        }
        fields["background"]?.let { result["background"] = merge(initial.getValue("background").jsonObject, it.jsonObject) }
        fields["pageBackgrounds"]?.let { edits ->
            val pages = initial.getValue("pageBackgrounds").jsonObject.toMutableMap()
            for ((dest, patch) in edits.jsonObject) if (patch == JsonNull) pages.remove(dest)
                else pages[dest] = merge(pages[dest]?.jsonObject ?: initial.getValue("background").jsonObject, patch.jsonObject)
            result["pageBackgrounds"] = JsonObject(pages)
        }
        return JsonObject(result)
    }
    val countdowns = mutableSetOf<String>()
    val frames = mutableSetOf<String>()
    val graphs = mutableSetOf<String>()
    val nodes = mutableSetOf<String>()
    val terms = mutableSetOf<String>()
    val sources = mutableMapOf<String, Set<String>>()
    val schedules = mutableSetOf<String>()
    private val tokens = mutableMapOf<OccurrenceKey,String>()
    private val keys = mutableMapOf<String,OccurrenceKey>()
    fun disclose(key: OccurrenceKey): String = tokens.getOrPut(key) {
        java.util.UUID.randomUUID().toString().also { keys[it] = key }
    }.also { granted("occurrenceId", it) }
    fun occurrence(token: String) = requireNotNull(keys[token]) { uiText("Query this occurrence in the current scope first.", "请先在当前授权范围内查询本次事件。") }.also {
        used("occurrenceId", token); recording?.occurrences?.put(token, it to origins.getValue("occurrenceId" to token))
    }
    fun currentToken(key: OccurrenceKey) = tokens[key]
    fun freshPhoto(id: String) = requireNotNull(imageTokens[id]) { uiText("The selected wallpaper is no longer in material settings.", "所选壁纸已不在材质设置中。") }
    fun schedule(id: String) = if (id in schedules) id.also { used("scheduleId", it) } else task(id)
    init {
        if (includePageIds) when (page) {
            is AssistantPage.Task -> tasks += page.id
            is AssistantPage.Countdown -> countdowns += page.id
            is AssistantPage.Frame -> frames += page.id
            is AssistantPage.Graph -> { graphs += page.id; page.nodeId?.let(nodes::add) }
            is AssistantPage.Week -> terms += page.termId
            is AssistantPage.CourseDraft -> terms += page.termId
            else -> Unit
        }
    }
    private fun check(id: String, allowed: Set<String>, kind: String, allowAlias: Boolean = true): String {
        require(id in allowed || (allowAlias && id.startsWith('@'))) { uiText("This proposal references an entity that has not been authorized and disclosed this turn. Obtain permission and query it first.", "提案引用了本轮未获准且未披露的实体；请先获授权并查询。") }
        if (id in allowed) used(kind, id)
        return id
    }
    fun countdown(id: String) = check(id, countdowns, "countdownId")
    fun task(id: String) = check(id, tasks, "taskId")
    fun linkTask(id: String) = check(id, returnedTasks, "taskId", allowAlias = false)
    fun frame(id: String) = check(id, frames, "frameId")
    fun graph(id: String) = check(id, graphs, "graphId")
    fun node(id: String) = check(id, nodes, "nodeId")
    fun term(id: String) = check(id, terms, "termId", allowAlias = false)
}

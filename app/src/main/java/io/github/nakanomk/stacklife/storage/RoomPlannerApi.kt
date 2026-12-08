package io.github.nakanomk.stacklife.storage

import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.about.AppDiagnostics
import io.github.nakanomk.stacklife.archive.*
import androidx.room.withTransaction
import io.github.nakanomk.stacklife.courses.*
import io.github.nakanomk.stacklife.graphs.goalOrder
import io.github.nakanomk.stacklife.planner.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.os.SystemClock

class RoomPlannerApi(private val db: PlannerDatabase, private val importCalendars: Map<String, CourseCalendar> = SchoolImports.calendars,
    private val imageExists: (String) -> Boolean = { false }, private val collectBackgrounds: (suspend () -> Unit)? = null,
    private val receiptTimeoutMillis: () -> Long = { 10_000L }, private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val onPlannerChanged: () -> Unit = {},
    private val clock: () -> java.time.Clock = { java.time.Clock.systemDefaultZone() },
    private val afterCommit: suspend () -> Unit = {}) : PlannerApi {
    private val dao = db.plannerDao()
    private val agenda = db.scheduleDao()
    private val reader = ScheduleReader(agenda)
    private val pending = ConcurrentHashMap<String, Proposal>()
    private val courses = db.courseDao()
    private val graphs = db.graphDao()
    private val graphLinks = GraphLinkReader(db)
    private val energy = EnergyReader(db)
    private val countdowns = db.countdownDao()
    private val reviewed = ConcurrentHashMap<String, ReviewedCourses>()
    // Publish the changeset only after the Room transaction has committed. Readers share this gate
    // with normal commits so a late coroutine cannot replace a newer receipt or consume it twice.
    private val writeGate = Mutex()
    private var activeReceipt: WorkspaceReceipt? = null
    private var keptHistory = false

    // Local, user-confirmed data transfer. This capability is not exposed to PlannerTools.
    private val backupTables by lazy { BackupTables(db) }
    internal suspend fun exportBackupTables(parts: Set<BackupPart>, directory: java.io.File) =
        db.withTransaction { backupTables.export(parts, directory) }
    internal fun readBackupTables(parts: Set<BackupPart>, directory: java.io.File, version: Int = 3) = backupTables.read(parts, directory, version)
    internal suspend fun planBackupTables(incoming: IncomingTables, photos: Map<String, String>, files: Map<String, String>) =
        db.withTransaction { backupTables.plan(incoming, photos, files) }
    internal suspend fun replaceBackupTables(incoming: IncomingTables, photos: Map<String, String>, files: Map<String, String>,
        expected: String, activation: DeviceActivation): Long = writeGate.withLock {
        val revision = db.withTransaction {
            val plan = backupTables.plan(incoming, photos, files)
            if (plan.stamp != expected) throw BackupRevisionChanged()
            require(plan.conflicts.isEmpty())
            val next = Math.addExact(dao.settings()?.revision ?: 0L, 1L)
            plan.apply(next)
            activation.commit()
            val settings = dao.settings() ?: SettingsRow()
            dao.saveSettings(settings.copy(revision = next))
            next
        }
        pending.clear(); reviewed.clear(); activeReceipt = null; keptHistory = false
        revision
    }

    internal suspend fun afterBackup(activationWarning: Boolean) = buildList {
        if (activationWarning) add(uiText("Device preferences or credential cleanup will be retried on startup.", "设备偏好或连接文件清理将在重启后重试。"))
        try { onPlannerChanged() } catch (_: Exception) { add(uiText("The launcher refresh is pending.", "桌面组件待刷新。")) }
        try { afterCommit() } catch (_: Exception) { add(uiText("Reminder reconciliation is pending.", "本机提醒待重建。")) }
        try { collectBackgrounds?.invoke() } catch (_: Exception) { add(uiText("Background cleanup is pending.", "背景文件待清理。")) }
    }

    // Every successful commit touches the singleton, including commits that only move slots.
    override fun observe(query: PlannerQuery): Flow<QueryResult> =
        db.invalidationTracker.createFlow("planner_settings").map {
            db.withTransaction {
                val settings = dao.settings() ?: SettingsRow()
                when (query) {
                    PlannerQuery.Workspace -> workspace(settings)
                    PlannerQuery.Queue -> QueueView(taskViews(dao.visibleQueue()))
                    is PlannerQuery.Task -> TaskView(dao.currentTask(query.taskId)?.view(reader.load(query.taskId)?.summary()))
                    PlannerQuery.Frames -> FrameIndex(dao.frameIndex())
                    is PlannerQuery.Frame -> FrameDetailResult(dao.frame(query.frameId)?.let { f ->
                        FrameView(f.id, f.reason, f.savedAtMillis, f.source, frameEntries(dao.frameEntries(f.id)))
                    })
                    PlannerQuery.Settings -> PolicyView(settings.restorePolicy, decodeAppearance(settings.appearance), settings.onboardingVersion, settings.keepRestoredFrames)
                    is PlannerQuery.Schedule -> ScheduleView(settings.revision, reader.load(query.id)?.summary())
                    is PlannerQuery.Occurrence -> {
                        val actual = db.readOccurrence(query.key,query.zone)
                        OccurrenceView(settings.revision,actual,if (actual == null) (query.key as? OccurrenceKey.Schedule)?.let(reader::pending) else null)
                    }
                    PlannerQuery.EnergyPreferences -> EnergyPreferencesView(settings.revision,energy.settings())
                    is PlannerQuery.EnergyDay -> energy.days(query.date,query.date,query.zone,settings.revision).single()
                    is PlannerQuery.EnergyHistory -> EnergyHistoryView(settings.revision,energy.days(query.from,query.through,query.zone,settings.revision))
                    is PlannerQuery.EventEnergy -> energy.event(query.subject,settings.revision,clock())
                    is PlannerQuery.Reminders -> {
                        val p = agenda.policy(query.subject)
                        ReminderView(settings.revision, p, agenda.effectiveRules(query.subject, p))
                    }
                    is PlannerQuery.Upcoming -> db.upcoming(query,settings.revision)
                    is PlannerQuery.Day -> {
                        val start = query.startMillis; val end = query.endMillis
                        val tasks = reader.between(start, end, query.zone)
                        val rows = if (start < end) courses.intersecting(start,end) else emptyList()
                        val occupied = CourseOccupancy(rows,tasks).courses
                        val colors = CourseIndices(courses)
                        val fixed = rows.mapIndexedTo(ArrayList(rows.size)) { i,row -> colors.apply(row.agenda(false, occupied[i])) }
                        reader.markCompleted(fixed)
                        val all = ArrayList<AgendaOccurrence>(fixed.size + tasks.size)
                        all.addAll(tasks)
                        for (o in fixed) all.add(if (o.completed) o.copy(course = requireNotNull(o.course).copy(completed = true)) else o)
                        all.sortWith(agendaOrder)
                        markScheduleConflicts(all)
                        DayPlan(query, settings.revision, dao.dayTray().map { it.view() }, all, reader.pendingPool())
                    }
                    PlannerQuery.Terms -> {
                        val rows = courses.terms()
                        Terms(rows.distinctBy { it.termId }.map(TermRow::spec),
                            rows.filter { it.source != MANUAL_SOURCE }.groupBy({ it.termId }, { it.source }))
                    }
                    is PlannerQuery.Week -> week(query)
                    is PlannerQuery.CourseWeeks -> with(query.pattern) {
                        CourseWeeksView(courses.patternWeeks(query.termId, query.source, title, room, day, firstPeriod, lastPeriod).toSet())
                    }
                    PlannerQuery.Countdowns -> CountdownsView(settings.revision, countdowns.list())
                    is PlannerQuery.Countdown -> CountdownView(settings.revision, countdowns.one(query.id))
                    PlannerQuery.Graphs -> GraphList(graphs.list(), settings.revision)
                    is PlannerQuery.Source -> SourceView(settings.revision, graphLinks.source(query.link))
                    is PlannerQuery.LinkableEvents -> graphLinks.page(query, settings.revision)
                    is PlannerQuery.Graph -> {
                        val graph = graphs.graph(query.graphId)
                        if (graph == null) GraphDetail(settings.revision, null, emptyList(), emptyList())
                        else GraphDetail(settings.revision, graph, graphs.nodes(graph.id).map { it.resolved(graphLinks::source) }, graphs.edges(graph.id))
                    }
                    is PlannerQuery.Goal -> {
                        try {
                            val ordered = goalOrder(graphs.nodes(query.graphId), graphs.edges(query.graphId), query.goalId)
                            GoalOrder(settings.revision, ordered.map { it.resolved(graphLinks::source) })
                        } catch (e: IllegalArgumentException) {
                            GoalOrder(settings.revision, emptyList(), e.message ?: uiText("Could not order tasks for this goal", "无法生成目标顺序"))
                        }
                    }
                }
            }
        }

    private fun week(query: PlannerQuery.Week): CourseWeek {
        val term = courses.terms(query.termId).firstOrNull()?.spec()
            ?: return CourseWeek(null, query.week, emptyList())
        if (query.week !in 1..term.weeks) return CourseWeek(term, query.week, emptyList())
        val range = courses.weekBounds(term.id, query.week)
        val start = range.firstStart ?: return CourseWeek(term, query.week, emptyList())
        val end = range.lastEnd ?: return CourseWeek(term, query.week, emptyList())
        val occupancy = CourseOccupancy(courses.intersecting(start, end), reader.between(start, end, java.time.ZoneId.systemDefault()))
        val inWeek = occupancy.courses.filter { it.termId == term.id && it.meeting.week == query.week }
        val visible = ArrayList<ScheduledCourse>(inWeek.size)
        for (batch in inWeek.chunked(900)) {
            val keys = batch.map { OccurrenceKey.Course(CourseOccurrenceId.of(it.termId, it.source, it.meeting)).storageKey() }
            val done = agenda.completed(keys).toHashSet()
            batch.forEachIndexed { i,c -> visible.add(if (keys[i] in done) c.copy(completed = true) else c) }
        }
        if (visible.isEmpty()) return CourseWeek(term, query.week, visible)
        val titles = visible.mapTo(HashSet()) { it.meeting.title }
        val indices = buildMap {
            courses.orderedTitles(term.id).forEachIndexed { index, title ->
                if (title in titles) put(title, index)
            }
        }
        return CourseWeek(term, query.week, visible, indices)
    }

    override fun stageCourseImport(term: TermSpec, meetings: List<CourseMeeting>, source: String): String {
        val id = UUID.randomUUID().toString()
        reviewed[id] = ReviewedCourses(term, meetings.toList(), source, importCalendars[source])
        return id
    }
    override fun discardCourseImport(draftId: String) { reviewed.remove(draftId) }

    private fun taskViews(fields: List<TaskFields>): List<QueueTask> {
        val loaded = reader.loadMany(fields.map { it.id })
        return fields.map { it.view(loaded[it.id]?.summary()) }
    }
    private fun frameEntries(items: List<ItemState>): List<FrameEntry> {
        val loaded = reader.loadMany(items.mapNotNull { it.current?.id })
        return items.map { (item,current) ->
            val saved = item.savedSchedule()
            FrameEntry(item.taskId,item.originalPosition,item.title,item.notes,item.minutes,saved?.schedule,
                current?.view(loaded[current.id]?.summary()), item.referenceOnly, item.occurrenceDay, saved?.occurrenceInterval, item.icon, item.scheduleDefaultsJson.taskDefaults(),
                item.stepsJson.taskSteps(), item.pendingOccurrence)
        }
    }

    private fun workspace(settings: SettingsRow): Workspace {
        val items = dao.itemStates()
        val entries = HashMap<String, MutableList<FrameEntry>>()
        frameEntries(items).forEachIndexed { i,entry -> entries.getOrPut(items[i].item.frameId) { ArrayList() }.add(entry) }
        return Workspace(settings.revision, taskViews(dao.visibleQueue()), dao.frames().map {
            FrameView(it.id, it.reason, it.savedAtMillis, it.source, entries[it.id].orEmpty())
        }, settings.restorePolicy)
    }

    override suspend fun preview(commands: List<PlannerCommand>): PreviewResult {
        val proposal = try {
            db.withTransaction { BatchDraft(dao, courses, graphs, agenda, reviewed, dao.settings() ?: SettingsRow(), graphLinks::source, countdowns, imageExists, db.energyDao(),clock()).plan(commands) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidCommand) {
            return PreviewResult.Rejected(e.message.orEmpty())
        } catch (e: Exception) {
            return PreviewResult.Rejected(uiText({ "Could not read the workspace: ${e.localizedMessage ?: e.javaClass.simpleName}" }, { "无法读取工作台：${e.localizedMessage ?: e.javaClass.simpleName}" }))
        }
        val id = UUID.randomUUID().toString()
        pending[id] = proposal
        return PreviewResult.Ready(id, proposal.baseRevision, proposal.changes, proposal.refs)
    }

    override fun discard(proposalId: String) {
        pending.remove(proposalId)
    }

    override suspend fun commit(proposalId: String): CommitResult {
        val proposal = pending.remove(proposalId)
            ?: return CommitResult.Rejected(CommitFailure.UNKNOWN_PROPOSAL, uiText("This preview expired or was already used. Preview again.", "预览已失效或已使用，请重新预览。"))
                .also(AppDiagnostics::recordCommit)
        return try {
            writeGate.withLock {
                var captured: WorkspaceReceipt? = null
                val result = db.withTransaction {
                    if ((dao.settings()?.revision ?: 0L) != proposal.baseRevision)
                        return@withTransaction CommitResult.Rejected(CommitFailure.STALE_PREVIEW, uiText("The workspace has changed. Preview again.", "工作台已有变更，请重新预览。"))
                    fun apply() = proposal.applyTo(dao, courses, graphs, agenda, countdowns, db.energyDao(), clock(), imageExists)
                    if (proposal.reversible) {
                        val now = elapsed()
                        val deadline = now + receiptTimeoutMillis().coerceIn(0L, Long.MAX_VALUE - now)
                        captured = WorkspaceReceipt.capture(db, proposalId, deadline, proposal.effects.single(), proposal.energy, ::apply)
                    } else apply()
                    CommitResult.Applied(proposal.settings.revision, proposalId, proposal.effects, proposal.refs, captured?.deadline)
                }
                if (result is CommitResult.Applied && proposal.effects.isNotEmpty()) { activeReceipt = captured; keptHistory = false }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CommitResult.Rejected(CommitFailure.STORAGE, uiText({ "Could not save changes: ${e.localizedMessage ?: e.javaClass.simpleName}" }, { "未能保存更改：${e.localizedMessage ?: e.javaClass.simpleName}" }))
        }.also { result ->
            AppDiagnostics.recordCommit(result)
            if (result is CommitResult.Applied) notifyPlannerChanged()
            if (result is CommitResult.Applied && proposal.backgroundsChanged) try { collectBackgrounds?.invoke() }
            catch (e: Exception) { android.util.Log.w("StackLife", "Saved backgrounds; file cleanup deferred", e) }
            if (result is CommitResult.Applied && proposal.agendaChanged) {
                try { afterCommit() } catch (e: Exception) {
                    android.util.Log.w("StackLife", "Agenda saved; reminder reconciliation failed", e)
                }
            }
        }
    }

    override suspend fun applyWorkspaceReceipt(requestId: String, action: WorkspaceReceiptAction): CommitResult {
        var refresh = false
        val result = try {
            writeGate.withLock {
                val token = activeReceipt
                fun expired() = CommitResult.Rejected(CommitFailure.UNKNOWN_PROPOSAL,
                    uiText("This action has expired or was already used.", "操作已超时或已使用。"))
                if (token == null || token.id != requestId) return@withLock expired()
                val keep = action == WorkspaceReceiptAction.KEEP_HISTORY
                val applied = db.withTransaction {
                    if (elapsed() >= token.deadline) return@withTransaction expired()
                    val settings = requireNotNull(dao.settings())
                    val revision = settings.revision + 1
                    val overlap = token.reverse(db, keep, keptHistory, revision)
                    dao.saveSettings(settings.copy(revision = revision))
                    CommitResult.Applied(revision, UUID.randomUUID().toString(), overlappingSchedule = overlap)
                }
                if (applied is CommitResult.Applied && keep) keptHistory = true
                else { refresh = applied is CommitResult.Applied && token.recheckReminders; activeReceipt = null }
                applied
            }
        } catch (e: InvalidCommand) {
            CommitResult.Rejected(CommitFailure.STALE_PREVIEW, requireNotNull(e.message))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { CommitResult.Rejected(CommitFailure.STORAGE, uiText("Could not save the undo. No changes were applied.", "未能保存撤回，本次更改没有应用。")) }
        AppDiagnostics.recordCommit(result)
        if (result is CommitResult.Applied) notifyPlannerChanged()
        if (refresh) try { afterCommit() } catch (e: Exception) { android.util.Log.w("StackLife", "Undo saved; reminder reconciliation failed", e) }
        return result
    }

    private fun notifyPlannerChanged() {
        try { onPlannerChanged() } catch (e: Exception) { android.util.Log.w("StackLife", "Changes saved; widget refresh deferred", e) }
    }
}

internal fun CourseRow.agenda(done: Boolean, course: ScheduledCourse = ScheduledCourse(termId, source, meeting, completed = done)) =
    AgendaOccurrence(OccurrenceKey.Course(key()),meeting.title,"",meeting.startMillis,meeting.endMillis,done,occurrenceVersion,
        course = course, conflicts = course.conflicts)

/** Caller owns the transaction; notification validation and detail navigation use the same lookup. */
internal fun PlannerDatabase.readOccurrence(key: OccurrenceKey, zone: java.time.ZoneId): AgendaOccurrence? = when (key) {
    is OccurrenceKey.Schedule -> ScheduleReader(scheduleDao()).resolve(key, zone)
    is OccurrenceKey.Course -> with(key.occurrence) {
        courseDao().occurrence(termId,source,week,day,firstPeriod,lastPeriod,title,room)?.agenda(scheduleDao().completed(key.storageKey()))
    }
}

internal class InvalidCommand(message: String) : IllegalArgumentException(message)

/** Owned solely by the pending map. No command or caller-owned collection survives preview. */
internal class Proposal(
    val baseRevision: Long,
    val settings: SettingsRow,
    val changes: List<PlannerChange>,
    private val frames: List<FrameRow>,
    private val amendedFrames: List<FrameRow>,
    private val inserts: List<TaskRow>,
    private val updates: List<TaskRow>,
    private val positions: List<PositionUpdate>,
    private val items: List<FrameItemRow>,
    private val scheduleWrites: AgendaWrites,
    private val courses: List<CourseWrites>,
    private val graphs: List<GraphWrites>,
    private val countdowns: CountdownWrites?,
    val energy: EnergyWrites,
    val refs: Map<String, String>,
    val effects: List<WorkspaceEffect>,
    private val deletedFrames: Set<String>,
    val reversible: Boolean,
    val agendaChanged: Boolean,
    val backgroundsChanged: Boolean,
) {
    fun applyTo(dao: PlannerDao, courseDao: CourseDao, graphDao: GraphDao, agendaDao: ScheduleDao, countdownDao: CountdownDao, energyDao: EnergyDao, clock: java.time.Clock, imageExists: (String)->Boolean) {
        countdowns?.requireImages(imageExists)
        if (backgroundsChanged) changes.firstOrNull { it.entityId == "appearance" }?.let { change ->
            val old = (change.before as AppearanceSnapshot).value.backgroundIds()
            for (id in (change.after as AppearanceSnapshot).value.backgroundIds() - old) if (!imageExists(id))
                throw InvalidCommand(uiText("The selected background is no longer available.", "所选背景已不可用。"))
        }
        if (frames.isNotEmpty()) dao.insertFrames(frames)
        if (amendedFrames.isNotEmpty()) dao.updateFrames(amendedFrames)
        if (inserts.isNotEmpty()) dao.insertTasks(inserts)
        if (updates.isNotEmpty()) dao.updateTasks(updates)
        if (positions.isNotEmpty()) dao.updatePositions(positions)
        if (items.isNotEmpty()) dao.insertItems(items)
        for (write in courses) write.applyTo(courseDao)
        scheduleWrites.apply(agendaDao)
        energy.apply(energyDao,clock)
        for (id in deletedFrames) {
            dao.deleteFrameItems(id)
            check(dao.deleteEmptyFrame(id) == 1)
        }
        for (write in graphs) write.applyTo(graphDao)
        countdowns?.applyTo(countdownDao)
        dao.saveSettings(settings.copy(receiptsImported = dao.settings()?.receiptsImported == true || settings.receiptsImported))
    }
}

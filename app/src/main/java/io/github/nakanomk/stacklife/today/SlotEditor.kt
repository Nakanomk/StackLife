package io.github.nakanomk.stacklife.today

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.ReadPanel
import io.github.nakanomk.stacklife.ReadState
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.appearance.*
import io.github.nakanomk.stacklife.assistant.AssistantPage
import io.github.nakanomk.stacklife.LocalWorkflowNavigation
import io.github.nakanomk.stacklife.countdown.CountdownSeed
import io.github.nakanomk.stacklife.countdown.LocalNewCountdown
import io.github.nakanomk.stacklife.energy.EffortField
import io.github.nakanomk.stacklife.transitions.LocalFrontEntry
import io.github.nakanomk.stacklife.notes.NoteField
import io.github.nakanomk.stacklife.notes.rememberNoteLink
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.reminders.ReminderRuleFields
import io.github.nakanomk.stacklife.workspace.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import io.github.nakanomk.stacklife.i18n.uiText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class SlotEditorKey(val id: String, val title: String, val dateEpochDay: Long, val zoneId: String,
    val minutes: Int, val revision: Long, val occurrence: OccurrenceKey.Schedule? = null, val role: RoutineKind? = null) : NavKey {
    val origin get() = "slot:" + (occurrence?.takeIf { it.originalDay != null }?.storageKey() ?: id)
}

private enum class DirectAction { COMPLETE, STEPS, RETURN, CLEAR }

private val endFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", java.util.Locale.ROOT)

@Composable
internal fun SlotEditor(entry: SlotEditorKey, model: WorkspaceViewModel, onBack: () -> Unit, onSaved: (OccurrenceKey.Schedule?, Instant?) -> Unit) {
    var revision by rememberSaveable(entry) { mutableLongStateOf(entry.revision) }
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    key(revision) {
        val current = remember(entry, revision) { entry.copy(revision = revision) }
        val content: @Composable (LinkedSource?, ScheduleSummary?) -> Unit = { source, summary ->
            val load: @Composable (AgendaOccurrence?, PendingOccurrence?, AgendaOccurrence?) -> Unit = { item, pending, latest ->
                ScheduleForm(current, summary, item, pending, source, model, onBack, onSaved, latest, scroll) { revision = it }
            }
            val occurrence = entry.occurrence
            if (occurrence == null) load(null, null, null) else {
                val records by remember(model, occurrence) { model.read<OccurrenceView>(PlannerQuery.Occurrence(occurrence, ZoneId.of(entry.zoneId))) }
                    .collectAsStateWithLifecycle(initialValue = ReadState.Loading)
                ReadPanel(records) { view ->
                    val original = remember { view }
                    if (original.occurrence == null && original.pending == null) MissingDetail(entry.title, stringResource(R.string.slot_missing), onBack)
                    else load(original.occurrence, original.pending, view.occurrence)
                }
            }
        }
        if (entry.role != null) {
            val schedules by remember(model, entry.id) { model.read<ScheduleView>(PlannerQuery.Schedule(entry.id)) }.collectAsStateWithLifecycle(initialValue = ReadState.Loading)
            ReadPanel(schedules) { content(null, remember { it.summary }) }
        } else {
            val sources by remember(model, entry.id) { model.read<SourceView>(PlannerQuery.Source(GraphLink.Task(entry.id))) }.collectAsStateWithLifecycle(initialValue = ReadState.Loading)
            ReadPanel(sources) { view ->
                val source = remember { view.source }
                if (source == null) MissingDetail(entry.title, stringResource(R.string.slot_missing), onBack)
                else if (source.owner == Owner.FRAME && source.schedule == null) {
                    val open = LocalWorkflowNavigation.current.frame
                    EditorPage(source.title, onBack) { top,bottom -> LazyColumn(contentPadding = dockListPadding(top,bottom)) { item {
                        Hint(uiText("Restore this task to the queue before scheduling it.", "请先恢复到队列，再安排时间。"))
                        if (source.frameId != null && open != null) PreferenceRow(uiText("View owning frame", "查看所属栈帧")) { open(source.frameId) }
                    } } }
                } else content(source, source.schedule)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleForm(entry: SlotEditorKey, summary: ScheduleSummary?, item: AgendaOccurrence?, pending: PendingOccurrence?, source: LinkedSource?,
    model: WorkspaceViewModel, onBack: () -> Unit, onSaved: (OccurrenceKey.Schedule?, Instant?) -> Unit,
    countdownOccurrence: AgendaOccurrence?, scroll: androidx.compose.foundation.lazy.LazyListState, onStepsSaved: (Long) -> Unit) = SettingsHelpHost {
    val defaults = source?.scheduleDefaults ?: neutralDefaults
    val originalNotes = source?.notes ?: item?.notes.orEmpty()
    val pattern = summary?.pattern
    val daily = pattern as? SchedulePattern.Series
    val originalDay = entry.occurrence?.originalDay
    var scope by rememberSaveable { mutableStateOf(if (originalDay == null) EditScope.ALL else EditScope.THIS) }
    val segment = daily?.let { if (scope == EditScope.ALL) it.segments.firstOrNull() else it.segmentFor(originalDay ?: entry.dateEpochDay) }
    val initialRule = segment?.rule ?: if (entry.role != null) RepeatRule(RepeatUnit.DAILY) else if (summary == null) defaults.repeat else null
    var ruleJson by rememberSaveable(scope) { mutableStateOf(initialRule?.let { Json.encodeToString(it) }) }
    val rule = remember(ruleJson) { ruleJson?.let { Json.decodeFromString<RepeatRule>(it) } }
    val repeating = rule != null || daily != null
    val placing = summary == null && entry.role == null
    val exact = !repeating || scope == EditScope.THIS
    val existing = item?.let { ExactInterval(it.startMillis, it.endMillis) } ?: (pattern as? SchedulePattern.Once)?.interval
    val deviceZone = remember(entry.zoneId) { ZoneId.of(entry.zoneId) }
    var zoneId by rememberSaveable(scope) { mutableStateOf(if (entry.role != null) segment?.zone else segment?.zone ?: deviceZone.id.takeIf { it in scheduleZoneIds }) }
    val zone = (if (exact) deviceZone else zoneId?.let(ZoneId::of) ?: deviceZone)
    val initial = remember(scope, exact) {
        when {
            pending != null -> LocalDate.ofEpochDay(entry.dateEpochDay).atTime(Instant.ofEpochMilli(pending.previous.startMillis).atZone(zone).toLocalTime())
            exact && existing != null -> Instant.ofEpochMilli(existing.startMillis).atZone(zone).toLocalDateTime()
            !exact && segment != null -> LocalDate.ofEpochDay(when {
                scope == EditScope.FOLLOWING -> requireNotNull(originalDay)
                summary?.enabled == false -> entry.dateEpochDay
                else -> daily!!.segments.first().fromDay
            } + if (summary?.enabled != false) segment.dateShiftDays else 0).atTime(LocalTime.ofSecondOfDay(segment.minute * 60L))
            existing != null -> Instant.ofEpochMilli(existing.startMillis).atZone(zone).toLocalDateTime()
            else -> LocalDate.ofEpochDay(entry.dateEpochDay).atTime(if (entry.role == RoutineKind.WAKE) 7 else if (entry.role == RoutineKind.SLEEP) 23 else 9, 0)
        }
    }
    var epochDay by rememberSaveable(scope) { mutableLongStateOf(initial.toLocalDate().toEpochDay()) }
    var minute by rememberSaveable(scope) { mutableIntStateOf(initial.hour * 60 + initial.minute) }
    val seed = existing ?: pending?.previous
    val initialMinutes = when {
        !exact && segment != null -> segment.minutes
        exact && seed != null -> ((seed.endMillis - seed.startMillis) / MINUTE_MS).coerceIn(if (seed.point) 0L else 1L, Int.MAX_VALUE.toLong()).toInt()
        else -> entry.minutes
    }
    var minutes by rememberSaveable(scope) { mutableIntStateOf(initialMinutes) }
    var durationChanged by rememberSaveable(scope) { mutableStateOf(false) }
    val endDay = (rule?.end as? RepeatEnd.Until)?.inclusiveDay ?: segment?.endDay
    var chooseStart by rememberSaveable { mutableStateOf(false) }; var chooseEnd by rememberSaveable { mutableStateOf(false) }
    val date = LocalDate.ofEpochDay(epochDay)
    val time = LocalTime.ofSecondOfDay(minute * 60L)
    val local = if (date == initial.toLocalDate() && minute == initial.hour * 60 + initial.minute) initial else date.atTime(time)
    var offsetId by rememberSaveable(scope) { mutableStateOf(seed?.let { Instant.ofEpochMilli(it.startMillis).atZone(zone).offset.id }) }
    val offsets = remember(local, zone) { zone.rules.getValidOffsets(local) }
    val offset = offsets.find { it.id == offsetId } ?: offsets.firstOrNull()
    val missingZone = !exact && entry.role == null && zoneId == null
    val outsideWheel = seed != null && seed.endMillis - seed.startMillis > Int.MAX_VALUE * MINUTE_MS && !durationChanged
    val duration = if (exact && !durationChanged && seed != null) seed.endMillis - seed.startMillis else minutes * MINUTE_MS
    val key = OccurrenceKey.Schedule(entry.id, originalDay)
    val retiming = daily != null && summary?.enabled == true && originalDay != null && scope != EditScope.THIS && rule == initialRule && segment != null
    val delta = Math.toIntExact(epochDay - initial.toLocalDate().toEpochDay())
    val segmentDraft = if (exact || missingZone || outsideWheel || rule == null) null else when {
        retiming -> segment!!.copy(minute=minute,zone=zoneId,minutes=minutes,dateShiftDays=Math.addExact(segment.dateShiftDays,delta))
        !rule.matchesAnchor(date) -> null
        else -> SeriesSegment(epochDay,minute,zoneId,minutes,rule=rule)
    }
    val seriesDate = when { !repeating -> null; retiming || scope == EditScope.THIS -> originalDay; else -> epochDay }
    val requested = offset?.let { local.toInstant(it).toEpochMilli() }
    val actual = if (exact) requested?.let { ExactInterval(it,Math.addExact(it,duration)) }
        else segmentDraft?.intervalOn(seriesDate ?: epochDay,deviceZone)
    val command = when {
        placing && requested != null && !missingZone -> PlannerCommand.PlaceTask(entry.id,requested,zone.id,duration,
            defaultsOverride=defaults.copy(repeat=rule),expectedRevision=entry.revision)
        placing -> null
        exact && actual == null -> null
        scope == EditScope.THIS -> PlannerCommand.SetOccurrenceOverride(key,scope,OccurrenceEdit.MoveThis(requireNotNull(actual)),entry.revision)
        !exact && segmentDraft == null -> null
        daily != null && originalDay != null && summary.enabled && rule != null -> PlannerCommand.SetOccurrenceOverride(key,scope,
            if (retiming) OccurrenceEdit.Retime(minute,zoneId,minutes,delta) else OccurrenceEdit.ReplaceRule(epochDay,rule,minute,zoneId,minutes),entry.revision)
        segmentDraft != null -> PlannerCommand.SetSchedule(entry.id,SchedulePattern.Series(listOf(segmentDraft)),expectedRevision=entry.revision)
        actual != null -> PlannerCommand.SetSchedule(entry.id,SchedulePattern.Once(actual),expectedRevision=entry.revision)
        else -> null
    }
    val changed = when {
        summary?.enabled != true -> true
        exact -> (scope != EditScope.THIS && pattern !is SchedulePattern.Once) || actual != existing
        else -> segment == null || segment.minute != minute || segment.minutes != minutes || segment.zone != zoneId || delta != 0 || rule != initialRule
    }
    val subject = if (exact) ReminderSubject.Occurrence(OccurrenceKey.Schedule(entry.id, if (scope == EditScope.THIS) originalDay else null))
        else ReminderSubject.Schedule(entry.id)
    val note = rememberNoteLink(originalNotes)
    val notesEnabled = source != null && source.owner != Owner.DONE
    val completed = item?.completed ?: pending?.completed ?: (source?.owner == Owner.DONE)
    val completion = when {
        // expectedVersion is the notification guard: a pending key deliberately has no live interval.
        entry.occurrence != null -> PlannerCommand.SetOccurrenceCompletion(entry.occurrence, !completed, entry.revision, item?.version)
        placing && source?.owner == Owner.QUEUE -> PlannerCommand.TaskFinish(entry.id)
        else -> null
    }
    val abandon = { note.release(); onBack() }
    var receiptDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var receiptStart by rememberSaveable { mutableStateOf<Long?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val lookup = rememberCoroutineScope()
    var stepTicket by rememberSaveable { mutableStateOf<String?>(null) }
    var direct by rememberSaveable { mutableStateOf(false) }
    val submission = rememberSubmission(model, onError = { error = it }) { result ->
        if (result == SaveOutcome.APPLIED) { note.release()
            val stepRevision = stepTicket?.let { model.receipt(it)?.revision }
            if (stepRevision != null) onStepsSaved(stepRevision)
            else if (direct) onBack()
            else if (receiptStart == null) onSaved(null,null) else lookup.launch {
                val saved = OccurrenceKey.Schedule(entry.id,receiptDay)
                val view = model.read<OccurrenceView>(PlannerQuery.Occurrence(saved,deviceZone)).first()
                val row = (view as? ReadState.Loaded)?.value?.occurrence
                onSaved(saved.takeIf { row != null },row?.startMillis?.let(Instant::ofEpochMilli))
            }
        }
        else if (result == SaveOutcome.INTERRUPTED) error = uiText("The operation was interrupted. Review before trying again.", "操作中断，请核对后重试。")
        stepTicket = null; direct = false
    }
    val editable = !submission.busy
    val leave = backAfterSettingHelp { if (editable) abandon() }
    BackHandler(enabled = LocalFrontEntry.current && (submission.busy || note.ownsFile || note.opening), onBack = leave)
    val defaultScope = if (originalDay == null) EditScope.ALL else EditScope.THIS
    val energySubject = when {
        entry.role != null && entry.occurrence == null -> null
        scope == EditScope.THIS || entry.role != null -> key.energySubject()
        else -> EnergySubject.Task(entry.id)
    }
    val energyState: ReadState<EventEnergyView?> = if (energySubject == null) ReadState.Loaded(null) else {
        key(energySubject) { remember(model, energySubject) { model.read<EventEnergyView>(PlannerQuery.EventEnergy(energySubject)) }.collectAsStateWithLifecycle(initialValue = ReadState.Loading).value }
    }
    val rules = key(subject) { remember(model,subject) { model.read<ReminderView>(PlannerQuery.Reminders(subject)) }.collectAsStateWithLifecycle(initialValue = ReadState.Loading).value }
    ReadPanel(energyState) { energy -> ReadPanel(rules) { view ->
    val initialPolicy = remember(subject) { if (placing && subject is ReminderSubject.Schedule) ReminderPolicy(false, defaults.reminders ?: initialReminderPolicy.rules) else view.policy }
    var policyJson by rememberSaveable(subject.storageKey()) { mutableStateOf(Json.encodeToString(initialPolicy)) }
    val policy = remember(policyJson) { Json.decodeFromString<ReminderPolicy>(policyJson) }
    val energyEnabled = energy?.settings?.enabled == true && energySubject != null
    val initialEffort = remember(energySubject) { energy?.manual }
    var effort by rememberSaveable(energySubject?.storageKey()) { mutableStateOf(initialEffort) }
    val notesChanged = notesEnabled && note.source != null && note.source != originalNotes
    val changes = buildList {
        if (command != null && changed) add(command)
        if (notesChanged) add(PlannerCommand.TaskEdit(entry.id, notes = note.source, expectedFrameId = source?.frameId, expectedRevision = entry.revision))
        if (policy != initialPolicy) add(PlannerCommand.SetReminders(subject, policy, entry.revision))
        if (energyEnabled && effort != initialEffort) add(PlannerCommand.SetEventEffort(requireNotNull(energySubject),effort,entry.revision))
    }
    val dirty = notesChanged || note.ownsFile && note.source == null || scope != defaultScope || rule != initialRule || policy != initialPolicy ||
        effort != initialEffort || date != initial.toLocalDate() || minute != initial.hour * 60 + initial.minute ||
        durationChanged || offsetId != seed?.let { Instant.ofEpochMilli(it.startMillis).atZone(zone).offset.id } ||
        zoneId != (if (entry.role != null) segment?.zone else segment?.zone ?: deviceZone.id.takeIf { it in scheduleZoneIds })
    var prompt by rememberSaveable { mutableStateOf<DirectAction?>(null) }
    var stepDraft by rememberSaveable { mutableStateOf<String?>(null) }
    var stepEditor by rememberSaveable { mutableStateOf(false) }
    var invalidSteps by remember { mutableIntStateOf(0) }
    val steps = source?.steps.orEmpty()
    val draftSteps = remember(stepDraft, steps) { stepDraft?.taskSteps() ?: steps }
    fun perform(intent: DirectAction) {
        prompt = null; error = null; direct = true
        val batch = when (intent) {
            DirectAction.COMPLETE -> listOf(requireNotNull(completion))
            DirectAction.STEPS -> listOf(PlannerCommand.TaskEdit(entry.id, steps = stepDraft?.taskSteps() ?: steps, expectedFrameId = source?.frameId, expectedRevision = entry.revision))
            DirectAction.RETURN -> returnBatch(key, completed, entry.revision)
            DirectAction.CLEAR -> listOf(if (originalDay != null) PlannerCommand.SetOccurrenceOverride(key, scope, expectedRevision = entry.revision)
                else PlannerCommand.SetSchedule(entry.id, null, expectedRevision = entry.revision))
        }
        submission.submit { model.startReviewed(batch,entry.revision)?.also { if (intent == DirectAction.STEPS) stepTicket = it } }
    }
    fun request(intent: DirectAction) {
        if (dirty || stepEditor && draftSteps != steps && intent != DirectAction.STEPS || intent == DirectAction.RETURN && completed) prompt = intent else perform(intent)
    }
    if (prompt != null) {
        val intent = requireNotNull(prompt)
        val message = when (intent) {
            DirectAction.COMPLETE -> if (entry.occurrence == null) uiText("Finish only this task, discarding unsaved adjustments?", "仅完成当前任务，放弃尚未保存的调整？")
                else uiText("Change completion only for this occurrence, discarding unsaved adjustments?", "仅更改这次事件的完成状态，放弃尚未保存的调整？")
            DirectAction.RETURN -> if (completed) uiText("Reopen and return to the tray? Unsaved adjustments will be discarded.", "重新打开并移回待排？尚未保存的调整将被放弃。")
                else uiText("Return to the tray and discard unsaved adjustments?", "移回待排并放弃尚未保存的调整？")
            DirectAction.STEPS -> uiText("Save only the task steps and discard unsaved adjustments?", "仅保存本任务步骤，放弃尚未保存的调整？")
            DirectAction.CLEAR -> uiText("Cancel the schedule and discard unsaved adjustments?", "取消安排并放弃尚未保存的调整？")
        }
        PlannerAlertDialog(onDismissRequest = { prompt = null }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { perform(intent) }, modifier = Modifier.testTag("slot:confirm")) { Text(uiText("Confirm", "确认")) } },
            dismissButton = { TextButton(onClick = { prompt = null }) { Text(stringResource(R.string.ui_cancel)) } })
    }
    val validation = when {
        missingZone -> stringResource(R.string.slot_pick_zone)
        !exact && outsideWheel -> stringResource(R.string.slot_choose_shorter)
        !exact && segmentDraft == null -> uiText("Start date must match the weekday, monthly position and end date.", "首日须符合所选星期、月序位及截止日期。")
        (exact || placing) && offset == null -> stringResource(R.string.today_skipped_time)
        else -> null
    }
    val review = rememberScheduleReview(model, changes, entry.revision)
    val countdown = LocalNewCountdown.current
    val energyPage = LocalWorkflowNavigation.current.energy
    val activeSlot = summary?.enabled == true && pending == null
    val endLocal = actual?.let { Instant.ofEpochMilli(it.endMillis).atZone(zone) }
    val zoneHelp = if (!exact) null else {
        val name = stringResource(R.string.today_zone, zone.id)
        val offsetsShown = listOfNotNull(offset, endLocal?.offset).distinct().joinToString(" → ") { if (it == ZoneOffset.UTC) "UTC" else "UTC${it.id}" }
        if (offsetsShown.isEmpty()) name else "$name ($offsetsShown)"
    }
    val notices = if (changes.isEmpty() || review.error != null && policy != initialPolicy) emptyList() else scheduleReviewNotices(review)
    EditorPage(stringResource(if (activeSlot) R.string.today_adjust_slot else R.string.today_schedule), leave,
        if (entry.role == null) AssistantPage.Task(entry.id) else AssistantPage.Settings, backEnabled = editable,
        insetScrollViewport = true, headerAction = if (summary?.enabled == true) ({
            WorkflowMenu(editable && !note.opening) { close ->
                if (item?.taskId != null) DropdownMenuItem({ Text(returnLabel(key, item.owner, completed)) }, { close(); request(DirectAction.RETURN) })
                DropdownMenuItem({ Text(stringResource(when {
                    daily == null -> R.string.today_unschedule; scope == EditScope.THIS -> R.string.slot_cancel_this
                    scope == EditScope.FOLLOWING -> R.string.slot_cancel_following; else -> R.string.slot_disable_series
                })) }, { close(); request(DirectAction.CLEAR) })
                if (countdownOccurrence != null && countdown != null) DropdownMenuItem({ Text(stringResource(R.string.countdown_add_occurrence)) },
                    { close(); countdown(CountdownSeed(countdownOccurrence.title, Instant.ofEpochMilli(countdownOccurrence.startMillis).atZone(deviceZone).toLocalDate().toEpochDay())) },
                    modifier = Modifier.testTag("occurrence-add-countdown"))
            }
        }) else null, footer = {
            Actions { Primary(stringResource(R.string.today_save_slot), editable && !stepEditor && command != null && validation == null && review.ready && note.source != null && !note.failed && !note.opening) {
                direct = false; receiptDay = if (!repeating) null else seriesDate
                receiptStart = actual?.startMillis?.takeUnless { entry.role != null && entry.occurrence == null }; error = null
                submission.submit { model.startReviewed(changes, entry.revision) }
            } }
        }) { top,bottom -> FormFrostGroup {
        LazyColumn(state = scroll, contentPadding = dockListPadding(top,bottom), verticalArrangement = listSpacing, modifier = Modifier.testTag("slot:form")) {
            item("identity") { FormGroup(frosted = true) {
                FormRow {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Box(Modifier.align(Alignment.CenterVertically).heightIn(min = 48.dp).padding(end = 8.dp), contentAlignment = Alignment.CenterStart) {
                            TaskIconTitle(source?.icon ?: item?.icon ?: TaskIcon.AUTO) { Text(source?.title ?: entry.title, style = MaterialTheme.typography.titleLarge) }
                        }
                        if (completion != null) TextButton(enabled = editable && !note.opening, onClick = { request(DirectAction.COMPLETE) },
                            modifier = Modifier.align(Alignment.CenterVertically).testTag("slot:complete")) {
                            Text(if (completed) uiText("Reopen", "取消完成") else if (originalDay != null) uiText("Complete this occurrence", "完成这次") else stringResource(R.string.ui_finish_task))
                        }
                    }
                }
                val state = listOfNotNull(when (source?.owner) {
                    Owner.FRAME -> stringResource(R.string.graph_stays_frame); Owner.DONE -> stringResource(R.string.today_done)
                    else -> entry.role?.label()
                }, pending?.let { uiText("Pending · this occurrence only", "本次待排 · 仅这次") },
                    originalDay?.let { uiText("Original date: ", "原发生日：") + LocalDate.ofEpochDay(it) }).joinToString(" · ")
                if (state.isNotEmpty()) FormRow { Text(state, style = MaterialTheme.typography.bodyLarge) }
                error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
            } }
            if (originalDay != null && pending == null) item("scope") { FormGroup(frosted = true) {
                Choice(stringResource(R.string.slot_scope), EditScope.entries, scope, { stringResource(when (it) {
                    EditScope.THIS -> R.string.slot_this; EditScope.FOLLOWING -> R.string.slot_following; EditScope.ALL -> R.string.slot_all
                }) }, Modifier.testTag("slot:scope"), enabled = editable) { scope = it }
            } }
            item("time") { FormGroup(frosted = true) {
            SlotHeading(R.drawable.ic_schedule, stringResource(R.string.today_time), zoneHelp, stringResource(R.string.slot_zone))
            PreferenceRow(stringResource(R.string.today_start_date, date), modifier = Modifier.testTag("slot:date"), leadingIcon = R.drawable.ic_today, labelMaxLines = Int.MAX_VALUE,
                enabled = editable) { chooseStart = true }
            ClockWheelField(time, editable, Modifier.testTag("slot:time")) { minute = it.hour * 60 + it.minute }
            if ((exact || placing) && offsets.size > 1) {
                SectionTitle(stringResource(R.string.today_choose_repeated_offset))
                Column(Modifier.selectableGroup()) { for (o in offsets) Row(Modifier.fillMaxWidth()
                    .selectable(o == offset, editable, Role.RadioButton) { offsetId = o.id }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RadioButton(selected = o == offset, onClick = null); Text("UTC${o.id}")
                } }
            }
            Choice(stringResource(R.string.slot_duration_type), listOf(false, true), minutes == 0,
                { stringResource(if (it) R.string.slot_point else R.string.slot_span) }, Modifier.testTag("slot:length"), leadingIcon = R.drawable.ic_symbol_timer, enabled = editable) {
                if (editable && it != (minutes == 0)) { minutes = if (it) 0 else initialMinutes.takeIf { m -> m > 0 } ?: 30; durationChanged = true }
            }
            if (minutes != 0) DurationWheelField(stringResource(R.string.today_duration_minutes), minutes, editable, Modifier.testTag("slot:duration")) {
                minutes = it; durationChanged = true
            }
            if (outsideWheel && seed != null) Hint(elapsedLabel(seed.endMillis - seed.startMillis))
            if (segmentDraft != null && actual == null) Hint(stringResource(R.string.today_skipped_day))
            if (endLocal != null && actual?.point == false) FormRow { Text(stringResource(R.string.today_end_time, endFormat.format(endLocal))) }
            if (!exact) ScheduleZoneField(zoneId, entry.role != null, editable) { zoneId = it }
            validation?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
            } }
            item("repeat") { FormGroup(frosted = true) {
                if (originalDay == null && daily == null && entry.role == null) Choice(stringResource(R.string.slot_repeat), listOf(false,true), repeating,
                    { if (it && rule != null && rule != RepeatRule(RepeatUnit.DAILY)) rule.summary() else stringResource(if (it) R.string.slot_daily else R.string.slot_once) },
                    Modifier.testTag("slot:repeat"), leadingIcon = R.drawable.ic_symbol_repeat, enabled = editable) { ruleJson = if (it) Json.encodeToString(RepeatRule(RepeatUnit.DAILY)) else null }
                else FormRow {
                    Icon(painterResource(R.drawable.ic_symbol_repeat), null, Modifier.size(24.dp))
                    Text(if (daily != null && rule == null) uiText("Moved occurrence", "移动的发生项") else rule.summary())
                }
                if (scope != EditScope.THIS) {
                    var expanded by rememberSaveable { mutableStateOf(false) }
                    if (entry.role == null) {
                        PreferenceRow(uiText("Edit repeat rule", "编辑重复规则"), enabled = editable) { expanded = !expanded }
                        if (expanded) RepeatFields(rule, editable, allowOnce = daily == null) { ruleJson = it?.let { r -> Json.encodeToString(r) } }
                    }
                    if (!expanded && !exact && rule?.end !is RepeatEnd.Count) PreferenceRow(stringResource(R.string.slot_end_date),
                        endDay?.let { LocalDate.ofEpochDay(it).toString() } ?: stringResource(R.string.slot_unbounded),
                        Modifier.testTag("slot:until"), editable) { chooseEnd = true }
                    if (!expanded && !exact && rule?.end is RepeatEnd.Until) TextButton(onClick = {
                        ruleJson = Json.encodeToString(rule.copy(end = RepeatEnd.Never))
                    }, enabled = editable) { Text(stringResource(R.string.slot_unbounded)) }
                }
            } }
            item("reminders") { FormGroup(frosted = true) {
                SlotHeading(R.drawable.ic_symbol_notifications, stringResource(R.string.reminder_rules),
                    if (exact) null else stringResource(R.string.slot_shared_reminders))
                val occurrenceRules = subject is ReminderSubject.Occurrence
                val fields: @Composable (List<ReminderRule>?) -> Unit = { inherited ->
                    ReminderRuleFields(policy, allowInherit = occurrenceRules, allowAbsolute = occurrenceRules, enabled = editable,
                        title = null, inheritedRules = inherited) { policyJson = Json.encodeToString(it) }
                }
                if (policy.inherit && !placing && occurrenceRules && !view.policy.inherit) {
                    val parent by remember(model, entry.id) { model.read<ReminderView>(PlannerQuery.Reminders(ReminderSubject.Schedule(entry.id))) }
                        .collectAsStateWithLifecycle(initialValue = ReadState.Loading)
                    ReadPanel(parent) { fields(it.effective) }
                } else fields(when {
                    !policy.inherit -> null
                    placing -> defaults.reminders ?: initialReminderPolicy.rules
                    else -> view.effective
                })
                review.error?.takeIf { policy != initialPolicy }?.let { Text(it,color = MaterialTheme.colorScheme.error) }
            } }
            if (energyEnabled && energy != null) item("effort") { FormGroup(frosted = true) {
                SlotHeading(R.drawable.ic_symbol_bolt, uiText("Effort", "耗力量级"))
                EffortField(effort, energy.inherited, energy.suggested, energy.suggestionSamples) { if (editable) effort = it }
                if (energyPage != null) PreferenceRow(uiText("Energy record", "精力记录")) { energyPage(date) }
            } }
            if (source != null) {
                item("steps") { FormGroup(frosted = true) {
                    StepsHeading(steps, if (daily != null) uiText("Shared by all occurrences of this task", "本任务的各次发生共享步骤") else null)
                    if (stepEditor) {
                        TaskStepsEditor(draftSteps, { stepDraft = it.stepsJson() }, enabled = editable, focusInvalid = invalidSteps)
                        Actions {
                            Secondary(stringResource(R.string.ui_cancel), editable) { stepEditor = false; stepDraft = null }
                            Primary(uiText("Save steps", "保存步骤"), editable && draftSteps != steps) {
                                if (draftSteps.any { it.title.isBlank() }) invalidSteps++ else request(DirectAction.STEPS)
                            }
                        }
                    } else {
                        TaskSteps(steps, if (editable && notesEnabled) ({ next -> stepDraft = next.stepsJson(); request(DirectAction.STEPS) }) else null)
                        if (notesEnabled) TextButton(onClick = { stepDraft = null; stepEditor = true }, enabled = editable) {
                            Text(if (steps.isEmpty()) uiText("Add step", "添加步骤") else uiText("Edit steps", "编辑步骤"))
                        }
                    }
                } }
                item("notes") { FormGroup(frosted = true, provideContainerUnderlay = true) {
                    SlotHeading(R.drawable.ic_document, stringResource(R.string.ui_notes), if (repeating) stringResource(R.string.slot_series_notes) else null)
                    NoteField(note, editable && notesEnabled, "slot:notes", full = true)
                } }
            }
            if (notices.isNotEmpty()) item("review") { FormGroup(frosted = true) {
                for (message in notices) FormRow { Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            } }
        } }
    }
    } }
    if (chooseStart) DateWheelDialog(date, { epochDay = it.toEpochDay(); chooseStart = false }, { chooseStart = false })
    if (chooseEnd) DateWheelDialog(LocalDate.ofEpochDay(endDay ?: epochDay), { ruleJson=Json.encodeToString((rule ?: RepeatRule(RepeatUnit.DAILY)).copy(end=RepeatEnd.Until(it.toEpochDay()))); chooseEnd = false }, { chooseEnd = false })
}

@Composable
private fun SlotHeading(icon: Int, title: String, help: String? = null, infoTitle: String = title) {
    FormRow {
        Icon(painterResource(icon), null, Modifier.size(24.dp))
        Box(Modifier.weight(1f, fill = false)) { SectionTitle(title) }
        if (help != null) SettingInfo(help, title = infoTitle)
    }
}

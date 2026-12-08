package io.github.nakanomk.stacklife.workspace

import androidx.compose.ui.res.stringResource
import io.github.nakanomk.stacklife.R

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.unit.dp
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.ReadState
import io.github.nakanomk.stacklife.ReadPanel
import io.github.nakanomk.stacklife.energy.EffortField
import io.github.nakanomk.stacklife.today.RepeatFields
import io.github.nakanomk.stacklife.today.ScheduleReview
import io.github.nakanomk.stacklife.today.ScheduleZoneField
import io.github.nakanomk.stacklife.appearance.DateWheelField
import io.github.nakanomk.stacklife.appearance.ClockWheelField
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.reminders.ReminderRuleFields
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import io.github.nakanomk.stacklife.assistant.AssistantPage
import io.github.nakanomk.stacklife.appearance.DurationWheelField
import io.github.nakanomk.stacklife.notes.NoteField
import io.github.nakanomk.stacklife.notes.rememberNoteLink

internal data class TaskFormDraft(
    val key: Int,
    val title: TextFieldValue = TextFieldValue(),
    val minutes: TextFieldValue = TextFieldValue(),
    val icon: TaskIcon = TaskIcon.TASK,
    val defaults: TaskScheduleDefaults = neutralDefaults, val lastSpan: Int = 30,
    val steps: List<TaskStep> = emptyList(), val effort: EffortLevel? = null,
) {
    fun duration(): Int? = if (minutes.text.isBlank()) 30 else minutes.text.toIntOrNull()
}

private fun List<TaskFormDraft>.position(key: Int, hint: Int) =
    if (getOrNull(hint)?.key == key) hint else indexOfFirst { it.key == key }

private inline fun SnapshotStateList<TaskFormDraft>.edit(key: Int, hint: Int, update: TaskFormDraft.() -> TaskFormDraft) {
    val at = position(key, hint)
    if (at >= 0) this[at] = this[at].update()
}

private fun SaverScope.saveField(field: TextFieldValue): Any = with(TextFieldValue.Saver) { checkNotNull(save(field)) }
private fun Any.restoreField(): TextFieldValue = checkNotNull(TextFieldValue.Saver.restore(this))

internal val taskFormDraftSaver = listSaver<SnapshotStateList<TaskFormDraft>, Any>(
    save = { rows -> rows.map { arrayListOf(it.key, saveField(it.title), saveField(it.minutes), it.icon.name, it.defaults.stored(), it.lastSpan, it.steps.stepsJson(), it.effort?.name) } },
    restore = { values -> (if (values.firstOrNull() is Int) {
        // A form saved by a pre-icon build used flat three-field rows.
        values.chunked(3).map { TaskFormDraft(it[0] as Int, it[1].restoreField(), it[2].restoreField(), TaskIcon.AUTO) }
    } else values.map { packed -> val row = packed as List<*>
        TaskFormDraft(row[0] as Int, checkNotNull(row[1]).restoreField(), checkNotNull(row[2]).restoreField(), TaskIcon.valueOf(row[3] as String),
            (row.getOrNull(4) as? String)?.taskDefaults() ?: neutralDefaults,row.getOrNull(5) as? Int ?: 30,
            (row.getOrNull(6) as? String)?.taskSteps().orEmpty(), (row.getOrNull(7) as? String)?.let(EffortLevel::valueOf))
    }).toMutableStateList() },
)

@Composable
internal fun TaskEditor(
    actions: WorkspaceViewModel,
    onClose: () -> Unit,
    original: QueueTask? = null,
    createFrame: Boolean = false,
    frameId: String? = null,
    expectedRevision: Long? = null,
    stepsEditable: Boolean = true,
    onPlaced: ((AgendaOccurrence) -> Unit)? = null,
) {
    if (original == null) {
        val settings by remember(actions) { actions.read<EnergyPreferencesView>(PlannerQuery.EnergyPreferences) }.collectAsStateWithLifecycle(initialValue = ReadState.Loading)
        ReadPanel(settings) { prefs -> TaskForm(actions, onClose, null, createFrame, frameId, expectedRevision, onPlaced, prefs.settings.enabled, prefs.revision, null, true) }
    } else {
        val energy by remember(actions, original.id) { actions.read<EventEnergyView>(PlannerQuery.EventEnergy(EnergySubject.Task(original.id))) }.collectAsStateWithLifecycle(initialValue = ReadState.Loading)
        ReadPanel(energy) { view -> TaskForm(actions, onClose, original, createFrame, frameId, expectedRevision, onPlaced, view.settings.enabled, view.revision, view, stepsEditable) }
    }
}

@Composable
private fun TaskForm(actions: WorkspaceViewModel, onClose: () -> Unit, original: QueueTask?, createFrame: Boolean, frameId: String?,
    expectedRevision: Long?, onPlaced: ((AgendaOccurrence) -> Unit)?, energyEnabled: Boolean, currentRevision: Long, event: EventEnergyView?, stepsEditable: Boolean) {
    val baseEffort by rememberSaveable { mutableStateOf(event?.manual) }
    val editRevision = rememberSaveable { expectedRevision ?: currentRevision }
    val drafts = rememberSaveable(saver = taskFormDraftSaver) {
        mutableStateListOf(if (original == null) TaskFormDraft(0) else TaskFormDraft(0, TextFieldValue(original.title), TextFieldValue(original.minutes.toString()), original.icon, original.scheduleDefaults, original.minutes.takeIf { it > 0 } ?: 30, original.steps, baseEffort))
    }
    // The lazy item provider can remeasure before TaskEditor recomposes. Give it the
    // same immutable snapshot that owns these note links and the command inputs.
    val rows = drafts.toList()
    val notes = rows.map { row -> key(row.key) { rememberNoteLink(original?.notes.orEmpty()) } }
    val abandon = { notes.forEach { it.release() }; onClose() }
    val scope = rememberCoroutineScope()
    var placementTicket by rememberSaveable { mutableStateOf<String?>(null) }
    var originalDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val action = rememberSubmission(actions,onError = { error = it }) { result ->
        if (result == SaveOutcome.APPLIED) {
            val id = placementTicket?.let { actions.reviewedRef(it,"newTask") }; placementTicket = null
            if (id == null || onPlaced == null) abandon() else scope.launch {
                val view = actions.read<OccurrenceView>(PlannerQuery.Occurrence(OccurrenceKey.Schedule(id,originalDay),ZoneId.systemDefault())).first()
                val actual = (view as? ReadState.Loaded)?.value?.occurrence
                if (actual == null) abandon() else { notes.forEach { it.release() }; onPlaced(actual) }
            }
        }
    }
    var arranging by rememberSaveable { mutableStateOf(false) }
    val initial = remember { ZonedDateTime.now().withSecond(0).withNano(0) }
    var zoneId by rememberSaveable { mutableStateOf(initial.zone.id) }
    var day by rememberSaveable { mutableLongStateOf(initial.toLocalDate().toEpochDay()) }
    var minute by rememberSaveable { mutableIntStateOf(initial.hour*60+initial.minute) }
    var offsetId by rememberSaveable { mutableStateOf(initial.offset.id) }
    val local = LocalDate.ofEpochDay(day).atTime(LocalTime.ofSecondOfDay(minute*60L))
    val zone = remember(zoneId) { ZoneId.of(zoneId) }; val offsets = remember(local,zone) { zone.rules.getValidOffsets(local) }
    val start = (offsets.find { it.id == offsetId } ?: offsets.firstOrNull())?.let { local.toInstant(it).toEpochMilli() }
    var revision by rememberSaveable { mutableLongStateOf(0) }
    val inputs = if (notes.any { it.source == null } || rows.any { it.duration() == null }) emptyList() else rows.mapIndexed { index,row ->
        TaskInput(row.title.text,requireNotNull(notes[index].source),row.duration()!!,
            if (arranging) "newTask" else if (original == null && energyEnabled && row.effort != null) "task${row.key}" else null,
            row.icon,row.defaults,row.steps) }
    fun efforts(rev: Long): List<PlannerCommand> = if (!energyEnabled) emptyList() else rows.mapIndexedNotNull { index, row ->
        if (row.effort == baseEffort) null else PlannerCommand.SetEventEffort(EnergySubject.Task(original?.id ?: "@${inputs[index].ref}"),row.effort,rev)
    }
    var occurrencePolicyJson by rememberSaveable { mutableStateOf(Json.encodeToString(ReminderPolicy(true,emptyList()))) }
    val occurrencePolicy = remember(occurrencePolicyJson) { Json.decodeFromString<ReminderPolicy>(occurrencePolicyJson) }
    val batch = if (!arranging || start == null || inputs.singleOrNull()?.title.isNullOrBlank()) emptyList() else buildList {
        val input = inputs.single(); add(PlannerCommand.TaskAdd(input)); add(PlannerCommand.PlaceTask("@newTask",start,zoneId,expectedRevision=revision))
        if (!occurrencePolicy.inherit) add(PlannerCommand.SetReminders(ReminderSubject.Occurrence(OccurrenceKey.Schedule("@newTask",day.takeIf { input.scheduleDefaults.repeat != null })),occurrencePolicy,revision))
        addAll(efforts(revision))
    }
    var reviewed by remember(batch,currentRevision) { mutableStateOf(false) }
    var nextKey by rememberSaveable { mutableIntStateOf(1) }
    var reason by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val scroll = rememberLazyListState()
    var invalidAttempt by remember { mutableIntStateOf(0) }
    var invalidRow by remember { mutableStateOf<Int?>(null) }
    var scrollToDraft by remember { mutableStateOf<Int?>(null) }
    scrollToDraft?.let { key ->
        // Request placement only once the new keyed item belongs to the composed provider.
        SideEffect {
            val index = rows.indexOfFirst { it.key == key }
            if (index >= 0) scroll.requestScrollToItem(1 + index) // reason precedes the drafts
            scrollToDraft = null
        }
    }
    val close = { if (!action.busy) abandon() }
    BackHandler(enabled = action.busy || notes.any { it.ownsFile || it.opening }, onBack = close)
    val heading = if (createFrame) stringResource(R.string.ui_new_frame) else if (original != null) stringResource(R.string.ui_edit_task) else stringResource(R.string.ui_add_task)
    EditorPage(heading, close, frameId?.let { AssistantPage.Frame(it) } ?: original?.let { AssistantPage.Task(it.id) } ?: if (createFrame) AssistantPage.Frames else AssistantPage.Queue,
        backEnabled = !action.busy, footerStyle = if (original == null && !createFrame) FooterStyle.SEPARATE_ACTIONS else FooterStyle.ADAPTIVE_ACTIONS,
        insetScrollViewport = true, footer = {
            Actions {
                if (createFrame) Secondary(stringResource(R.string.ui_add_another), enabled = !action.busy) {
                    val row = TaskFormDraft(nextKey++)
                    drafts.add(row)
                    scrollToDraft = row.key
                }
                Primary(if (createFrame) stringResource(R.string.ui_save_frame) else if (original != null) stringResource(R.string.ui_save_changes) else if (arranging) uiText("Add and schedule","添加并安排") else stringResource(R.string.ui_add_task_to_queue),
                    enabled = !action.busy && inputs.isNotEmpty() && notes.none { it.opening } && (!arranging || rows.any { it.steps.any { s -> s.title.isBlank() } } || reviewed && currentRevision == revision)) {
                    if (drafts.toList() !== rows) return@Primary
                    rows.indexOfFirst { row -> row.steps.any { it.title.isBlank() } }.takeIf { it >= 0 }?.let { at ->
                        scope.launch {
                            scroll.scrollToItem(at + if (createFrame) 1 else 0)
                            invalidRow = rows[at].key; invalidAttempt++
                        }; return@Primary
                    }
                    if (arranging) {
                        originalDay = day.takeIf { inputs.single().scheduleDefaults.repeat != null }
                        action.submit { actions.startReviewed(batch,revision)?.also { placementTicket = it } }; return@Primary
                    }
                    val command = when {
                        createFrame -> PlannerCommand.FrameCreate(reason.text, inputs)
                        original != null -> inputs.single().let { PlannerCommand.TaskEdit(original.id, it.title, it.notes, it.minutes, expectedFrameId = frameId, expectedRevision = editRevision, icon = it.icon.takeIf { icon -> icon != original.icon },
                            scheduleDefaults = it.scheduleDefaults.takeIf { defaults -> defaults != original.scheduleDefaults },
                            steps = it.steps.takeIf { steps -> steps != original.steps }) }
                        else -> PlannerCommand.TaskAdd(inputs.single())
                    }
                    val rev = if (original == null) currentRevision else editRevision
                    val effortCommands = efforts(rev)
                    if (effortCommands.isEmpty()) action.send(command)
                    else action.submit { actions.startReviewed(listOf(command) + effortCommands, rev) }
                }
            }
        }) { top, bottom ->
        LazyColumn(state = scroll, contentPadding = dockListPadding(top, bottom), verticalArrangement = listSpacing) {
            if (createFrame) item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Hint(stringResource(R.string.ui_new_frame_hint))
                    ReasonField(reason) { reason = it }
                }
            }
            itemsIndexed(rows, key = { _, draft -> draft.key }) { index, row ->
                val note = notes[index]
                FormGroup(frosted = true) {
                    if (createFrame) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(stringResource(R.string.ui_task_number, index + 1), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (rows.size > 1) TextButton(enabled = !action.busy, onClick = {
                            val at = drafts.position(row.key, index)
                            if (at >= 0 && drafts.size > 1) {
                                note.release()
                                drafts.removeAt(at)
                            }
                        }) { Text(stringResource(R.string.ui_delete_item)) }
                    }
                    TextField(row.title, { value -> drafts.edit(row.key, index) { copy(title = value) } }, enabled = !action.busy,
                        modifier = Modifier.fillMaxWidth().testTag("title:$index"), colors = lineFieldColors(),
                        label = { Text(stringResource(R.string.ui_title)) }, singleLine = true)
                    DurationWheelField(stringResource(R.string.ui_estimated_duration), row.duration() ?: 30, !action.busy,
                        Modifier.testTag("duration:$index")) { duration -> drafts.edit(row.key, index) {
                            copy(minutes = TextFieldValue(duration.toString()), lastSpan = duration.takeIf { it > 0 } ?: lastSpan)
                        } }
                    TaskIconField(row.icon, !action.busy, Modifier.testTag("task-icon:$index")) { value -> drafts.edit(row.key, index) { copy(icon = value) } }
                    val editable = !action.busy
                    val repeat = row.defaults.repeat
                    val quick = remember { listOf(null,RepeatRule(RepeatUnit.DAILY)) }
                    Choice(uiText("Repeat","重复"),quick,repeat,{ it.summary() },Modifier.testTag("task-repeat:$index"),enabled=editable) { value ->
                        drafts.edit(row.key, index) { copy(defaults = defaults.copy(repeat = value)) } }
                    var advanced by rememberSaveable { mutableStateOf(false) }
                    ExpandablePreferenceHeader(advanced,{ advanced=it },enabled=editable,modifier=Modifier.testTag("task-advanced:$index"),
                        leading={ Icon(painterResource(R.drawable.ic_apps),null) },title={ SectionTitle(uiText("Advanced settings","高级设置")) },summary={ Hint(repeat.summary()) }) {
                        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            if (original?.schedule != null) Hint(uiText("Used next time this task is placed from the queue", "下次从待排安排时使用"))
                            RepeatFields(repeat,editable) { value -> drafts.edit(row.key, index) { copy(defaults = defaults.copy(repeat = value)) } }
                            Choice(stringResource(R.string.slot_duration_type),listOf(false,true),row.duration()==0,
                                { stringResource(if (it) R.string.slot_point else R.string.slot_span) },enabled=editable) { point ->
                                drafts.edit(row.key, index) {
                                    val span = duration()?.takeIf { it > 0 } ?: lastSpan
                                    copy(minutes = TextFieldValue(if (point) "0" else span.toString()), lastSpan = span)
                                }
                            }
                            val rules = row.defaults.reminders
                            ReminderRuleFields(ReminderPolicy(rules==null,rules.orEmpty()),true,false,editable,
                                uiText("Default reminders for this task","本任务默认提醒"),uiText("Use default: 15 minutes before","沿用默认：提前 15 分钟")) { policy ->
                                drafts.edit(row.key, index) { copy(defaults = defaults.copy(reminders = policy.rules.takeUnless { policy.inherit })) } }
                            if (original?.schedule == null && !arranging) Hint(uiText("Unscheduled · reminders inactive","待排，提醒未启用"))
                        }
                    }
                    if (energyEnabled) {
                        SectionTitle(uiText("Effort", "耗力量级"))
                        EffortField(row.effort, event?.inherited, event?.suggested, event?.suggestionSamples ?: 0) { level ->
                            if (!action.busy) drafts.edit(row.key, index) { copy(effort = level) }
                        }
                    }
                    StepsHeading(row.steps)
                    if (stepsEditable) TaskStepsEditor(row.steps, { steps -> drafts.edit(row.key, index) { copy(steps = steps) } }, enabled = editable,
                        focusInvalid = if (invalidRow == row.key) invalidAttempt else 0) else TaskSteps(row.steps)
                    NoteField(note, !action.busy, "notes:$index")
                }
            }
            if (!createFrame && original == null) item {
                FormGroup(frosted=true) {
                    CheckRow(uiText("Schedule a time","安排时间"),arranging,!action.busy) {
                        arranging = !arranging; if (arranging) revision = currentRevision }
                    if (arranging) {
                        DateWheelField(uiText("Start date","开始日期"),local.toLocalDate(),initial.toLocalDate(),!action.busy,Modifier) { day=it.toEpochDay() }
                        ClockWheelField(local.toLocalTime(),!action.busy,Modifier) { minute=it.hour*60+it.minute }
                        ScheduleZoneField(zoneId,false,!action.busy) { zoneId=requireNotNull(it) }
                        if (offsets.size>1) Choice(stringResource(R.string.today_choose_repeated_offset),offsets,offsets.firstOrNull { it.id==offsetId } ?: offsets.first(),
                            { "UTC${it.id}" },enabled=!action.busy) { offsetId=it.id }
                        if (offsets.isEmpty()) Hint(stringResource(R.string.today_skipped_time))
                        ReminderRuleFields(occurrencePolicy,true,true,!action.busy,title=uiText("First occurrence reminders","首次发生提醒")) { occurrencePolicyJson=Json.encodeToString(it) }
                        val valid=ScheduleReview(actions,batch,revision); SideEffect { reviewed=valid }
                        if (revision != currentRevision) Hint(stringResource(R.string.slot_stale))
                    }
                }
            }
            error?.let { item { Hint(it) } }
        }
    }
}

@Composable
private fun ReasonField(reason: TextFieldValue, onChange: (TextFieldValue) -> Unit) {
    TextField(colors = lineFieldColors(),
        value = reason, onValueChange = onChange, modifier = Modifier.fillMaxWidth().testTag("reason"),
        label = { Text(stringResource(R.string.ui_reason)) }, placeholder = { Text(stringResource(R.string.ui_reason_prompt)) }, maxLines = 4,
    )
}

@Composable
internal fun PushReasonEditor(frameId: String, actions: WorkspaceActions, field: androidx.compose.runtime.MutableState<TextFieldValue>? = null, close: () -> Unit) {
    var reason by field ?: rememberSaveable(frameId, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val focus = LocalFocusManager.current
    var fieldFocused by remember { mutableStateOf(false) }
    fun finish() {
        if (fieldFocused) focus.clearFocus()
        close()
    }
    val action = rememberSubmission(actions) { if (it != SaveOutcome.REJECTED) finish() }
    Row(Modifier.fillMaxWidth().testTag("push-reason-editor"), verticalAlignment = Alignment.CenterVertically) {
        TextField(reason, { reason = it }, Modifier.weight(1f).testTag("push-reason").onFocusChanged { fieldFocused = it.isFocused },
            enabled = !action.busy, singleLine = true, colors = lineFieldColors(), label = { Text(stringResource(R.string.ui_push_reason)) })
        TextButton(onClick = ::finish, enabled = !action.busy) { Text(stringResource(R.string.ui_cancel)) }
        TextButton(onClick = { action.send(PlannerCommand.FrameAddReason(frameId, reason.text)) },
            enabled = !action.busy && reason.text.isNotBlank()) { Text(stringResource(R.string.ui_save)) }
    }
}

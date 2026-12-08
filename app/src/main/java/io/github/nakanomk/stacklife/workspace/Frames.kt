package io.github.nakanomk.stacklife.workspace

import androidx.compose.ui.res.stringResource
import io.github.nakanomk.stacklife.R

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.nakanomk.stacklife.ReadState
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.appearance.FrostedCard
import io.github.nakanomk.stacklife.appearance.LocalAppearance
import io.github.nakanomk.stacklife.appearance.PlannerAlertDialog
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.appearance.scrollBoundaryHaptics
import io.github.nakanomk.stacklife.assistant.AssistantPage
import io.github.nakanomk.stacklife.transitions.CardMetadata
import io.github.nakanomk.stacklife.transitions.CardSummary
import io.github.nakanomk.stacklife.transitions.CardTitle
import io.github.nakanomk.stacklife.transitions.DetailCard
import io.github.nakanomk.stacklife.transitions.DetailListSource
import io.github.nakanomk.stacklife.transitions.detailBodyMotion
import io.github.nakanomk.stacklife.transitions.detailListSource
import io.github.nakanomk.stacklife.transitions.title
import androidx.compose.foundation.shape.CircleShape
import io.github.nakanomk.stacklife.transitions.routeOrigin
import io.github.nakanomk.stacklife.notes.CurrentTaskNote
import io.github.nakanomk.stacklife.markdown.PlannerMarkdown

@Composable
internal fun FrameList(
    frames: List<FrameView>, scroll: LazyListState, onFrame: (String) -> Unit, onCreate: () -> Unit,
    shared: SharedModifier, topClearance: Dp, bottomClearance: Dp, revision: Long, actions: WorkspaceActions,
    flight: WorkspaceFlight?,
) {
    val source = detailListSource(scroll, topClearance, bottomClearance, revision)
    val available = remember(frames) {
        frames.indexOfFirst { it.remaining == 0 }.let { if (it == -1) frames.size else it }
    }
    var clearing by remember { mutableStateOf<List<String>?>(null) }
    var target by rememberSaveable { mutableStateOf<FrameDeletion?>(null) }
    val deletion = rememberSubmission(actions) { clearing = null; target = null }
    val requestDelete: (FrameView) -> Unit = { frame ->
        target = FrameDeletion(frame, revision)
    }
    target?.let { review ->
        ConfirmStackFrameDeletion(review, deletion.busy, { target = null }) { keepTasks ->
            deletion.send(PlannerCommand.FrameDelete(review.id, review.revision, keepTasks = keepTasks))
        }
    }
    clearing?.let { ids -> ConfirmFrameDeletion(ids.size, deletion.busy, { clearing = null }) {
        deletion.send(PlannerCommand.DeleteFrameHistory(ids))
    } }
    LazyColumn(Modifier.fillMaxSize().then(source?.modifier ?: Modifier).scrollBoundaryHaptics(scroll).testTag("frames"), state = scroll,
        contentPadding = dockListPadding(topClearance, bottomClearance), verticalArrangement = listSpacing) {
        item {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { CardMetadata {
                    Text(stringResource(R.string.frames_available, available))
                    Text(stringResource(R.string.frames_emptied, frames.size - available))
                } }
                ActionPill(stringResource(R.string.ui_new_frame), onCreate, Modifier.routeOrigin("create-frame", CircleShape))
            }
        }
        if (frames.isEmpty()) item {
            FrostedCard(Modifier.fillMaxWidth().workspaceCardOutline()) {
                Column(Modifier.frameCardBody(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.ui_no_frames), style = MaterialTheme.typography.titleMedium)
                    Hint(stringResource(R.string.ui_no_frames_hint))
                }
            }
        }
        if (available > 0) item { SectionTitle(stringResource(R.string.ui_recent_frames)) }
        items(available, key = { frames[it].id }) { FrameCard(frames[it], onFrame, shared, source, flight, requestDelete) }
        if (available < frames.size) item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle(stringResource(R.string.ui_emptied_frames)) }
                TextButton(modifier = Modifier.testTag("clear-frame-history"), enabled = !deletion.busy,
                    onClick = { clearing = frames.subList(available, frames.size).map { it.id } }) { Text(stringResource(R.string.agenda_clear_history)) }
            }
        }
        items(frames.size - available, key = { frames[available + it].id }) {
            FrameCard(frames[available + it], onFrame, shared, source, flight, requestDelete)
        }
    }
}

@Composable
private fun FrameCard(frame: FrameView, onFrame: (String) -> Unit, shared: SharedModifier, source: DetailListSource?,
    flight: WorkspaceFlight?, requestDelete: (FrameView) -> Unit) {
    if (flight?.Reserve(true, frame.id) == true) return
    DetailCard(source, "frame", frame.id, onFrame, modifier = shared("frame:${frame.id}").fillMaxWidth().testTag("frame:${frame.id}").workspaceCardOutline(),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        FrameCardBody(frame, shared.title("frame:${frame.id}")) { requestDelete(frame) }
    }
}

@Composable
private fun Modifier.frameCardBody(): Modifier {
    val inset = if (LocalAppearance.current.compact) 6.dp else 10.dp
    return fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 6.dp, top = inset, bottom = inset)
}

@Composable
internal fun FrameCardBody(frame: FrameView, titleModifier: Modifier = Modifier, onDelete: (() -> Unit)? = null) {
    val title = frameLabel(frame.reason, frame.source)
    Row(Modifier.frameCardBody(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            CardTitle(title, titleModifier)
            CardMetadata {
                Text(stringResource(R.string.card_frame_saved_at, savedTime(frame.savedAtMillis)))
                Text(stringResource(R.string.card_frame_original_count, frame.items.size))
                Text(stringResource(R.string.card_frame_remaining_count, frame.remaining))
            }
            if (frame.items.isNotEmpty()) {
                val separator = stringResource(R.string.card_item_separator)
                val titles = remember(frame.items, separator) {
                    frame.items.joinToString(separator, limit = 3, truncated = "…") { it.current?.title ?: it.title }
                }
                CardSummary(titles)
            }
        }
        val label = uiText("Delete frame: $title", "删除栈帧：$title")
        val action = if (onDelete == null) Modifier else Modifier.testTag("delete-frame:${frame.id}")
            .clickable(role = Role.Button, onClick = onDelete).semantics { contentDescription = label }
        Box(action.sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.agenda_delete), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun FrameScreen(id: String, state: Workspace, actions: io.github.nakanomk.stacklife.WorkspaceViewModel, onBack: () -> Unit, shared: SharedModifier,
    onSource: (GraphLink) -> Unit, onEdit: (String) -> Unit) = SettingsHelpHost {
    // Deep links, graph-generated frames and assistant actions have no workspace departure.
    val owner by rememberSaveable(id) { mutableStateOf(actions.transfers.claimFrame(id)) }
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(id, owner, actions, activity) {
        onDispose {
            actions.transfers.current?.takeIf { it.fromFrame == id && it.owner == owner }?.let { transfer ->
                // Navigation retains this entry through its actual pop. Only release the list
                // anchor to the pager once that entry is gone, not while the detail is landing.
                if (transfer.closingFrame) transfer.returningToPager = true
                else if (activity?.isChangingConfigurations != true) actions.transfers.end(transfer)
            }
        }
    }
    val departure = actions.transfers.current?.takeIf { it.fromFrame == id && it.owner == owner }
    val frame = state.frames.find { it.id == id } ?: departure?.before?.frames?.find { it.id == id }
    val front = io.github.nakanomk.stacklife.transitions.LocalFrontEntry.current
    var deleting by rememberSaveable(id) { mutableStateOf<FrameDeletion?>(null) }
    var deleteError by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val deletion = rememberSubmission(actions, onError = { deleteError = it }) { result ->
        deleting = null
        if (result == SaveOutcome.APPLIED) onBack()
    }
    deleting?.let { review ->
        ConfirmStackFrameDeletion(review, deletion.busy, { deleting = null }) {
            // This history-only action keeps the short Undo receipt.
            deletion.submit { actions.startReviewed(listOf(PlannerCommand.DeleteFrameHistory(listOf(review.id))), review.revision) }
        }
    }
    var restoreTicket by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var choosing by rememberSaveable(id) { mutableStateOf(false) }
    var selected by rememberSaveable(id) { mutableStateOf(arrayListOf<String>()) }
    var editingReason by rememberSaveable(id) { mutableStateOf(false) }
    var retirement by rememberSaveable(id) { mutableStateOf<TaskRetirement?>(null) }
    val entries = remember(frame?.items) { frame?.items.orEmpty().sortedBy { it.originalPosition } }
    var openedPosition by rememberSaveable(id) { mutableStateOf<Int?>(null) }
    val stepsAction = rememberSubmission(actions)
    val leaveSelection = { choosing = false; selected = arrayListOf() }
    val action = rememberSubmission(actions) { outcome ->
        val ticket = restoreTicket
        val own = actions.transfers.current?.takeIf { it.submission == ticket && it.owner == owner && it.fromFrame == id }
        val effect = (own?.receipt ?: ticket?.let(actions::receipt))?.effects?.singleOrNull() as? WorkspaceEffect.Restored
        restoreTicket = null
        retirement = null
        if (outcome == SaveOutcome.APPLIED) leaveSelection()
        if (front && outcome == SaveOutcome.APPLIED && effect?.frameId == id && (own != null || owner == null && effect.sourceDeleted)) {
            own?.closingFrame = true
            onBack()
        } else own?.let(actions.transfers::end)
    }
    retirement?.let { ConfirmTaskRetirement(it, action) { retirement = null } }
    fun restore(cmd: PlannerCommand.FrameRestore) = action.submit {
        val origin = actions.transfers.frameOrigin?.takeIf { it.frameId == id && it.owner == owner }
        // After process death the saveable launch owner can still receive a *new* explicit
        // restore, but no geometry from the previous window can participate in its flight.
        actions.start(cmd, owner?.let { WorkspaceTransfer(it, state, id,
            origin?.rows ?: VisibleCards(androidx.compose.ui.unit.IntSize.Zero, emptyMap())) })?.also { restoreTicket = it }
    }
    if (frame == null) {
        MissingDetail(stringResource(R.string.ui_frame_details), stringResource(R.string.ui_frame_missing), onBack)
        return@SettingsHelpHost
    }
    val checked = remember(selected) { selected.toHashSet() }
    val live = remember(choosing, entries) { if (!choosing) emptyList() else entries.mapNotNull { if (it.restorable) it.taskId else null } }
    val allChecked = checked.isNotEmpty() && live.size == checked.size && live.all(checked::contains)
    BackHandler(enabled = choosing || action.busy) { if (!action.busy) leaveSelection() }
    EditorPage(stringResource(R.string.ui_frame_details), backAfterSettingHelp { if (choosing) leaveSelection() else onBack() }, AssistantPage.Frame(id), backEnabled = !action.busy,
        headerAction = if (choosing) ({ WorkflowMenu(!action.busy) { close ->
            DropdownMenuItem({ Text(uiText("Delete selected", "删除所选")) }, {
                close(); retirement = TaskRetirement(selected, state.revision, id)
            }, enabled = selected.isNotEmpty())
        } }) else null, footerStyle = if (choosing || editingReason) FooterStyle.PANEL else FooterStyle.SEPARATE_ACTIONS,
        insetScrollViewport = true, footer = if (editingReason) ({ PushReasonEditor(id, actions) { editingReason = false } })
        else if (!choosing && frame.remaining == 0) null else if (!choosing) ({
            Actions {
                Primary(stringResource(R.string.ui_restore_all), enabled = !action.busy) {
                    restore(PlannerCommand.FrameRestore(id, RestoreMode.ALL, expectedRevision = state.revision))
                }
                Secondary(stringResource(R.string.ui_select_to_restore), enabled = !action.busy) { choosing = true }
            }
        }) else ({
            Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.ui_selected_count, selected.size), style = MaterialTheme.typography.labelLarge)
                Actions {
                    SelectAllButton(allChecked, !action.busy && live.isNotEmpty()) {
                        selected = if (allChecked) arrayListOf() else ArrayList(live)
                    }
                    Primary(stringResource(R.string.ui_restore_selected), enabled = !action.busy && selected.isNotEmpty()) {
                        restore(PlannerCommand.FrameRestore(id, RestoreMode.SELECTED, selected, state.revision))
                    }
                    Secondary(stringResource(R.string.ui_cancel_selection), enabled = !action.busy, onClick = leaveSelection)
                }
            }
        })) { top, bottom -> FormFrostGroup {
        LazyColumn(Modifier.detailBodyMotion(), contentPadding = dockListPadding(top, bottom), verticalArrangement = listSpacing) {
            item {
                FormGroup(frosted = true) {
                    val source = when (frame.source) {
                        FrameSource.PUSH -> stringResource(R.string.ui_source_queue)
                        FrameSource.MANUAL -> stringResource(R.string.ui_source_manual)
                        FrameSource.SWAP -> stringResource(R.string.ui_source_swap)
                        FrameSource.GRAPH -> stringResource(R.string.ui_source_graph)
                    }
                    val title = frameLabel(frame.reason, frame.source)
                    val saved = stringResource(R.string.card_frame_saved_at, savedTime(frame.savedAtMillis))
                    val original = stringResource(R.string.card_frame_original_count, entries.size)
                    val remaining = stringResource(R.string.card_frame_remaining_count, frame.remaining)
                    FormRow {
                        Column(Modifier.weight(1f).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(title, shared.title("frame:$id"), style = MaterialTheme.typography.titleLarge)
                            Text("$original · $remaining", style = MaterialTheme.typography.bodyMedium)
                        }
                        SettingInfo("$source\n$saved", title = title)
                    }
                    if (frame.source == FrameSource.PUSH && frame.reason.isBlank() && !editingReason && !choosing)
                        TextButton(onClick = { editingReason = true }) { Text(stringResource(R.string.ui_add_reason)) }
                    if (frame.remaining == 0)
                        TextButton(modifier = Modifier.testTag("delete-frame-history"), enabled = !action.busy && !deletion.busy && !choosing, onClick = {
                            deleteError = null
                            deleting = FrameDeletion(frame, state.revision)
                        }) {
                            Text(stringResource(R.string.agenda_delete_history), color = MaterialTheme.colorScheme.error)
                        }
                    deleteError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            if (frame.remaining > 0) item {
                val preferences by actions.settings.collectAsStateWithLifecycle()
                val keep = (preferences as? ReadState.Loaded)?.value?.keepRestoredFrames
                val history = when {
                    choosing && selected.size < frame.remaining -> R.string.frame_help_partial
                    keep == true -> R.string.frame_help_kept
                    keep == false -> R.string.frame_help_removed
                    else -> null
                }
                val policy = restoreHint(state.restorePolicy, choosing, state.queue.size)
                val order = if (choosing && state.restorePolicy == RestorePolicy.SWAP)
                    "$policy\n${stringResource(R.string.frame_restore_order)}" else policy
                SettingHeading(stringResource(if (choosing) R.string.ui_select_to_restore else R.string.ui_restore_to_queue),
                    if (history == null) order else "$order\n${stringResource(history)}")
            }
            item {
                val help = when {
                    entries.isNotEmpty() && entries.all { it.referenceOnly } -> stringResource(R.string.graph_no_restorable)
                    frame.remaining == 0 -> stringResource(R.string.ui_empty_frame_hint)
                    entries.any { it.referenceOnly } -> stringResource(R.string.frame_help_mixed)
                    else -> stringResource(R.string.ui_frame_history_hint)
                }
                SettingHeading(stringResource(if (frame.remaining == 0) R.string.ui_saved_list else R.string.ui_frame_tasks), help)
            }
            itemsIndexed(entries, key = { _, item -> item.originalPosition }) { index, item ->
                val expanded = !choosing && openedPosition == item.originalPosition
                val current = item.current
                val title = current?.title ?: item.title
                val notes = current?.notes ?: item.notes
                val minutes = current?.minutes ?: item.minutes
                FormGroup(frosted = true, provideContainerUnderlay = expanded && current != null) {
                    val steps = current?.steps ?: item.steps
                    val selectable = !item.referenceOnly && (item.restorable || item.taskId in checked)
                    FrameItemHeader(item, index, choosing, selectable, item.taskId in checked, expanded, enabled = !action.busy) {
                        if (choosing) selected = ArrayList(selected.toggle(item.taskId))
                        else openedPosition = if (expanded) null else item.originalPosition
                    }
                    if (!expanded) return@FormGroup
                    (if (current != null) current.schedule else item.schedule)?.let { Hint(scheduleText(it)) }
                    if (item.pendingOccurrence) Hint(uiText("Pending when saved", "保存时待排"))
                    item.occurrenceDay?.let { Hint(java.time.LocalDate.ofEpochDay(it).toString()) }
                    item.occurrenceInterval?.let { span ->
                        Hint(if (span.point) savedTime(span.startMillis) else "${savedTime(span.startMillis)} – ${savedTime(span.endMillis)}")
                    }
                    TaskDefaultsInfo(current?.scheduleDefaults ?: item.scheduleDefaults, inactive = current != null && current.schedule == null)
                    if (steps.isNotEmpty()) {
                        StepsHeading(steps)
                        TaskSteps(steps, if (current != null && !action.busy && !stepsAction.busy) ({ next ->
                            stepsAction.send(PlannerCommand.TaskEdit(current.id, expectedFrameId = id, expectedRevision = state.revision, steps = next))
                        }) else null)
                    }
                    if (current != null) CurrentTaskNote(current, state.revision, enabled = !action.busy, frameId = id)
                    else if (notes.isNotBlank()) PlannerMarkdown(notes, Modifier.fillMaxWidth().padding(vertical = 12.dp))
                    TextButton(modifier = Modifier.heightIn(min = 48.dp).testTag("frame-source:${item.originalPosition}"),
                        onClick = { onSource(item.link ?: GraphLink.Task(item.taskId)) }, enabled = !action.busy) {
                        Text(stringResource(R.string.graph_open_source))
                    }
                    if (current != null && (title != item.title || minutes != item.minutes || notes != item.notes || current.icon != item.icon ||
                            current.scheduleDefaults != item.scheduleDefaults || steps != item.steps || current.schedule != item.schedule)) {
                        var expanded by rememberSaveable { mutableStateOf(false) }
                        PreferenceRow(stringResource(R.string.frame_saved_snapshot), leadingIcon = R.drawable.ic_document) { expanded = !expanded }
                        if (expanded) {
                            TaskIconTitle(item.icon) { Text(item.title, style = MaterialTheme.typography.bodyLarge) }
                            Hint(stringResource(R.string.ui_minutes_value, item.minutes))
                            Hint(item.schedule?.let { scheduleText(it) } ?: uiText("Not scheduled", "未安排"))
                            TaskDefaultsInfo(item.scheduleDefaults, false)
                            StepsHeading(item.steps)
                            if (item.steps.isNotEmpty()) TaskSteps(item.steps)
                            if (item.notes.isNotBlank()) PlannerMarkdown(item.notes, Modifier.fillMaxWidth().padding(vertical = 12.dp))
                        }
                    }
                    if (item.restorable) Actions {
                        ActionPill(stringResource(R.string.ui_edit_task), { onEdit(item.taskId) },
                            Modifier.routeOrigin("edit:${item.taskId}", CircleShape).testTag("frame-edit:${item.taskId}"), enabled = !action.busy)
                        ActionPill(uiText("Delete task", "删除任务"), {
                            retirement = TaskRetirement(listOf(item.taskId), state.revision, id)
                        }, Modifier.testTag("frame-delete:${item.taskId}"), enabled = !action.busy)
                    }
                }
            }
        }
    } }
}

@Composable
private fun FrameItemHeader(item: FrameEntry, index: Int, choosing: Boolean, selectable: Boolean, checked: Boolean,
    expanded: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val current = item.current
    val title = current?.title ?: item.title
    val status = stringResource(when { item.referenceOnly -> R.string.graph_linked_event; current != null -> R.string.ui_restorable; else -> R.string.ui_taken })
    val number = stringResource(R.string.frame_item_number, index + 1)
    val minutes = stringResource(R.string.ui_minutes_value, current?.minutes ?: item.minutes)
    val steps = current?.steps ?: item.steps
    val progress = if (steps.isEmpty()) "" else {
        val count = "${steps.count { it.checked }}/${steps.size}"
        uiText("  •  Steps $count", "  ·  步骤 $count")
    }
    val interaction = when {
        !choosing -> {
            val state = if (expanded) uiText("Expanded", "已展开") else uiText("Collapsed", "已收起")
            val label = if (expanded) uiText("Hide details", "收起详情") else uiText("Show details", "展开详情")
            Modifier.clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
                .semantics { stateDescription = state }
        }
        selectable -> Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox) { onClick() }
        else -> Modifier
    }
    Row(Modifier.fillMaxWidth().testTag("frame-item:${item.originalPosition}").then(interaction).heightIn(min = 48.dp)
        .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(painterResource(symbolResource(current?.icon ?: item.icon)), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.secondary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text("$number · $status · $minutes$progress", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!choosing) Icon(painterResource(if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more), null,
            Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        else if (selectable) Checkbox(checked, null, enabled = enabled)
    }
}

private data class FrameDeletion(val id: String, val title: String, val remaining: Int, val revision: Long) : java.io.Serializable {
    constructor(frame: FrameView, revision: Long) : this(frame.id, frameLabel(frame.reason, frame.source), frame.remaining, revision)
}

@Composable
private fun ConfirmStackFrameDeletion(target: FrameDeletion, busy: Boolean, close: () -> Unit, confirm: (Boolean) -> Unit) {
    var keepTasks by rememberSaveable(target) { mutableStateOf(true) }
    val count = target.remaining
    PlannerAlertDialog(onDismissRequest = { if (!busy) close() },
        title = { Text(uiText("Delete “${target.title}”?", "删除「${target.title}」？")) },
        text = {
            if (count == 0) Text(uiText("Only this frame’s saved list will be deleted.", "仅删除此栈帧保存的清单。"))
            else Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(uiText("The saved list will be permanently deleted. Tasks still in this frame: $count.",
                    "将永久删除此栈帧保存的清单。帧内还剩 $count 项任务："))
                Column(Modifier.selectableGroup()) {
                    FrameDeletionOption(uiText("Keep tasks", "保留任务"),
                        uiText("Move them to the end of the queue in frame order. Keep their schedules and reminders.",
                            "按原顺序移到队尾，保留排程和提醒。"), keepTasks, !busy) { keepTasks = true }
                    FrameDeletionOption(uiText("Delete tasks too", "同时删除任务"),
                        uiText("Cancel these tasks’ schedules and reminders.", "取消这些任务的排程和提醒。"),
                        !keepTasks, !busy) { keepTasks = false }
                }
            }
        },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text(stringResource(R.string.ui_cancel)) } },
        confirmButton = { TextButton(onClick = { confirm(keepTasks) }, enabled = !busy, modifier = Modifier.testTag("confirm-stack-frame-delete")) {
            Text(if (keepTasks) uiText("Delete frame", "删除栈帧") else uiText("Delete frame and tasks", "删除栈帧和任务"),
                color = MaterialTheme.colorScheme.error)
        } })
}

@Composable
private fun FrameDeletionOption(title: String, explanation: String, selected: Boolean, enabled: Boolean, select: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = select)
        .heightIn(min = 48.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(explanation, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ConfirmFrameDeletion(count: Int, busy: Boolean, close: () -> Unit, confirm: () -> Unit) {
    PlannerAlertDialog(onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(R.string.agenda_delete_history)) },
        text = { Text(stringResource(R.string.agenda_delete_history_message, count)) },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text(stringResource(R.string.ui_cancel)) } },
        confirmButton = { TextButton(onClick = confirm, enabled = !busy, modifier = Modifier.testTag("confirm-frame-deletion")) {
            Text(stringResource(R.string.agenda_delete), color = MaterialTheme.colorScheme.error)
        } })
}

@Composable
private fun restoreHint(policy: RestorePolicy, selected: Boolean, queueSize: Int): String = when (policy) {
    RestorePolicy.PREPEND -> stringResource(R.string.ui_prepend_detail)
    RestorePolicy.APPEND -> stringResource(R.string.ui_append_detail)
    RestorePolicy.SWAP -> when {
        selected -> stringResource(R.string.ui_swap_selected)
        queueSize == 0 -> stringResource(R.string.ui_swap_empty)
        else -> stringResource(R.string.ui_swap_all, queueSize)
    }
}

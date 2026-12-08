package io.github.nakanomk.stacklife.workspace

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.assistant.AssistantPage
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.transitions.title
import io.github.nakanomk.stacklife.transitions.detailBodyMotion
import io.github.nakanomk.stacklife.transitions.routeOrigin
import io.github.nakanomk.stacklife.notes.CurrentTaskNote
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.nakanomk.stacklife.LocalWorkflowNavigation
import io.github.nakanomk.stacklife.ReadPanel
import io.github.nakanomk.stacklife.ReadState
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.energy.EffortField
import io.github.nakanomk.stacklife.today.SlotEditorKey
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun TaskScreen(id: String, view: SourceView, actions: WorkspaceViewModel, onBack: () -> Unit,
    shared: SharedModifier, onEdit: () -> Unit) = SettingsHelpHost {
    val source = view.source
    val index = source?.queuePosition
    val task = source?.let { QueueTask(id, it.title, it.notes, it.minutes, it.schedule, it.icon, it.scheduleDefaults, it.steps) }
    val nav = LocalWorkflowNavigation.current
    var error by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val change = rememberSubmission(actions, onError = { error = it }) { if (it == SaveOutcome.APPLIED) error = null }
    // Room may publish the removal before our receipt arrives. Await it even without a card.
    var retirement by rememberSaveable(id) { mutableStateOf<TaskRetirement?>(null) }
    val action = rememberSubmission(actions, onError = { error = it }) {
        retirement = null
        if (it == SaveOutcome.APPLIED) onBack()
    }
    retirement?.let { ConfirmTaskRetirement(it, action) { retirement = null } }
    val enabled = !action.busy && !change.busy
    val back = backAfterSettingHelp { if (enabled) onBack() }
    BackHandler(enabled = !enabled) { /* Wait for the receipt. */ }
    if (source == null || task == null) {
        MissingDetail(stringResource(R.string.ui_task_details), stringResource(R.string.graph_source_removed), back)
        return@SettingsHelpHost
    }
    val zone = ZoneId.systemDefault()
    val schedule = task.schedule
    val once = (schedule?.pattern as? SchedulePattern.Once)?.interval
    val date = once?.let { Instant.ofEpochMilli(it.startMillis).atZone(zone).toLocalDate() } ?: LocalDate.now(zone)
    EditorPage(stringResource(R.string.ui_task_details), back, AssistantPage.Task(id), backEnabled = enabled,
        insetScrollViewport = true, headerAction = if (source.owner != Owner.DONE) ({
            WorkflowMenu(enabled) { close ->
                DropdownMenuItem({ Text(if (source.owner == Owner.QUEUE) stringResource(R.string.ui_remove_from_queue) else uiText("Delete task", "删除任务")) },
                    { close(); retirement = TaskRetirement(listOf(id), view.revision, source.frameId) })
            }
        }) else null, footerStyle = FooterStyle.SEPARATE_ACTIONS, footer = {
        Actions {
            if (source.owner == Owner.DONE) Primary(uiText("Reopen", "重新打开"), enabled) {
                change.send(PlannerCommand.TaskReopen(id, view.revision))
            } else Primary(stringResource(if (schedule?.pattern is SchedulePattern.Series) R.string.slot_finish_series else R.string.ui_finish_task), enabled) {
                action.submit { actions.startReviewed(listOf(PlannerCommand.TaskFinish(id)), view.revision) }
            }
            ActionPill(stringResource(R.string.ui_edit_task), onEdit, Modifier.routeOrigin("edit:$id", CircleShape), enabled = enabled)
        }
    }) { top, bottom -> FormFrostGroup {
        LazyColumn(Modifier.detailBodyMotion(), contentPadding = dockListPadding(top, bottom), verticalArrangement = listSpacing) {
            item {
                FormGroup(frosted = true) {
                    FormRow {
                        Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            TaskIconTitle(task.icon) { Text(task.title, shared.title("task:$id"), style = MaterialTheme.typography.titleLarge) }
                            val placement = when {
                                index == 0 -> stringResource(R.string.ui_current_priority)
                                index != null -> stringResource(R.string.ui_queue_position, index + 1)
                                source.owner == Owner.FRAME -> stringResource(R.string.graph_stays_frame)
                                source.owner == Owner.DONE -> stringResource(R.string.today_done)
                                else -> null
                            }
                            if (placement != null) Text(placement, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    error?.let { FormRow { Text(it, color = MaterialTheme.colorScheme.error) } }
                }
            }
            item {
                FormGroup(frosted = true) {
                    FormRow {
                        Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SectionTitle(uiText("Schedule", "安排"))
                            Text(stringResource(R.string.ui_duration_estimate, task.minutes), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    val summary = schedule?.let { scheduleText(it) } ?: uiText("Not scheduled", "未安排")
                    if (source.owner == Owner.FRAME && schedule == null) {
                        FormRow { Text(summary, style = MaterialTheme.typography.bodyLarge) }
                        if (nav.frame != null && source.frameId != null) PreferenceRow(uiText("View owning frame", "查看所属栈帧")) { nav.frame?.invoke(source.frameId) }
                    } else if (nav.slot != null && source.owner != Owner.DONE) {
                        val key = if (once != null && schedule?.enabled == true) OccurrenceKey.Schedule(id) else null
                        PreferenceRow(stringResource(if (schedule?.enabled == true) R.string.today_adjust_slot else R.string.today_schedule), summary,
                            leadingIcon = R.drawable.ic_schedule, valueMaxLines = Int.MAX_VALUE) {
                            nav.slot?.invoke(SlotEditorKey(id, task.title, date.toEpochDay(), zone.id,
                                once?.let { ((it.endMillis - it.startMillis) / 60000L).coerceIn(if (it.point) 0 else 1, Int.MAX_VALUE.toLong()).toInt() } ?: task.minutes,
                                view.revision, key))
                        }
                    } else FormRow { Text(summary, style = MaterialTheme.typography.bodyLarge) }
                    TaskDefaultsInfo(task.scheduleDefaults, schedule == null && source.owner == Owner.QUEUE)
                    val subject = remember(id) { EnergySubject.Task(id) }
                    val energy by remember(actions, subject) { actions.read<EventEnergyView>(PlannerQuery.EventEnergy(subject)) }.collectAsStateWithLifecycle(initialValue = ReadState.Loading)
                    ReadPanel(energy) { value -> if (value.settings.enabled) {
                        FormRow { SectionTitle(uiText("Effort", "耗力量级")) }
                        EffortField(value.manual, value.inherited, value.suggested, value.suggestionSamples) { level ->
                            if (enabled) change.send(PlannerCommand.SetEventEffort(subject, level, view.revision))
                        }
                        if (nav.energy != null) PreferenceRow(uiText("Energy record", "精力记录"), leadingIcon = R.drawable.ic_symbol_bolt) { nav.energy?.invoke(date) }
                    } }
                }
            }
            item {
                FormGroup(frosted = true) {
                    StepsHeading(task.steps, if (schedule?.pattern is SchedulePattern.Series)
                        uiText("Shared by all occurrences of this task", "本任务的各次发生共享步骤") else null)
                    if (task.steps.isNotEmpty()) {
                        TaskSteps(task.steps, if (enabled && source.owner != Owner.DONE) ({ steps ->
                            change.send(PlannerCommand.TaskEdit(id, expectedFrameId = source.frameId, expectedRevision = view.revision, steps = steps))
                        }) else null)
                    } else if (source.owner != Owner.DONE) TextButton(onClick = onEdit, enabled = enabled) { Text(uiText("Add step", "添加步骤")) }
                }
            }
            item {
                FormGroup(frosted = true, provideContainerUnderlay = true) {
                    FormRow { SectionTitle(stringResource(R.string.ui_notes)) }
                    CurrentTaskNote(task, view.revision, enabled = enabled, frameId = source.frameId)
                }
            }
        }
    } }
}

@Composable
internal fun MissingDetail(title: String, message: String, onBack: () -> Unit) {
    EditorPage(title, onBack) { top, bottom ->
        LazyColumn(contentPadding = dockListPadding(top, bottom), verticalArrangement = listSpacing) {
            item { Hint(message) }
        }
    }
}

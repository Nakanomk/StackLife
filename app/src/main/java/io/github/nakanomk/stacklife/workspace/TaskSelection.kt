package io.github.nakanomk.stacklife.workspace

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.appearance.PlannerAlertDialog
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.PlannerCommand

/** Save only stable identities and what the user saw. Room updates behind a confirmation cannot
 * change its target, revision, or series warning. A restored dialog never starts a new write. */
internal data class TaskRetirement(val ids: List<String>, val revision: Long, val frame: String? = null,
    val finishSeries: Int? = null) : java.io.Serializable {
    fun command(): PlannerCommand = if (finishSeries == null) PlannerCommand.TaskRemoveSelection(ids, frame, revision)
        else PlannerCommand.QueueFinishSelection(ids, revision)
}

@Composable
internal fun ConfirmTaskRetirement(target: TaskRetirement, action: Submission, close: () -> Unit) {
    val finish = target.finishSeries
    val count = target.ids.size
    val title = if (finish != null) uiText("Finish selected tasks?", "完成所选任务？") else uiText("Delete tasks?", "删除任务？")
    val message = if (finish != null) {
        uiText("Tasks to finish: $count.", "将完成 $count 项任务。") + if (finish == 0) "" else
            uiText(" Recurring series that will end: $finish.", "其中 $finish 个重复系列将结束。")
    } else uiText("Tasks to delete: $count. Their current schedules and reminders will be cancelled.",
        "将删除 $count 项任务，并取消这些任务当前的排程和提醒。") + if (target.frame == null) "" else
        uiText(" The frame’s saved list will remain.", "栈帧保存时的清单仍会保留。")
    PlannerAlertDialog(onDismissRequest = { if (!action.busy) close() }, title = { Text(title) },
        text = { Text(message) }, dismissButton = {
            TextButton(onClick = close, enabled = !action.busy, modifier = Modifier.testTag("cancel-task-retire")) {
                Text(stringResource(R.string.ui_cancel))
            }
        }, confirmButton = {
            TextButton(onClick = { action.send(target.command()) }, enabled = !action.busy,
                modifier = Modifier.testTag("confirm-task-retire")) {
                if (finish == null) Text(stringResource(R.string.agenda_delete), color = MaterialTheme.colorScheme.error)
                else Text(uiText("Finish", "完成"))
            }
        })
}

@Composable
internal fun SelectAllButton(allChecked: Boolean, enabled: Boolean, change: () -> Unit) {
    TextButton(onClick = change, enabled = enabled, modifier = Modifier.testTag("selection-all")) {
        Text(if (allChecked) uiText("Clear checks", "取消全选") else uiText("Select all", "全选"))
    }
}

package io.github.nakanomk.stacklife.today

import android.database.sqlite.SQLiteException
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.reminders.ReminderRuleLabel

/** Preview the actual batch (including in-batch identities), not a rule detached from its new schedule. */
@Composable
internal fun ScheduleReview(model: WorkspaceViewModel, commands: List<PlannerCommand>, revision: Long): Boolean {
    val review = rememberScheduleReview(model, commands, revision)
    if (commands.isNotEmpty()) for (message in scheduleReviewNotices(review)) {
        Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    return review.ready
}

internal data class ScheduleCheck(val ready: Boolean = false, val error: String? = null, val changes: List<PlannerChange> = emptyList())

@Composable
internal fun rememberScheduleReview(model: WorkspaceViewModel, commands: List<PlannerCommand>, revision: Long): ScheduleCheck {
    var review by remember(model, commands, revision) { mutableStateOf(ScheduleCheck()) }
    val stale = stringResource(R.string.slot_stale)
    val failed = stringResource(R.string.ui_read_failed)
    LaunchedEffect(model, commands, revision) {
        if (commands.isEmpty()) return@LaunchedEffect
        try {
            when (val result = model.planner.preview(commands)) {
                is PreviewResult.Rejected -> review = ScheduleCheck(error = result.message)
                is PreviewResult.Ready -> try {
                    review = if (result.baseRevision == revision) ScheduleCheck(true, changes = result.changes) else ScheduleCheck(error = stale)
                } finally { model.discardProposal(result.proposalId) }
            }
        } catch (_: SQLiteException) { review = ScheduleCheck(error = failed) }
    }
    return review
}

@Composable
internal fun scheduleReviewNotices(review: ScheduleCheck): List<String> = buildList {
    if (!review.ready) add(review.error ?: stringResource(R.string.today_checking_slot))
    for (change in review.changes) when (val after = change.after) {
        is ReminderSnapshot -> {
            for (rule in after.effective) if (rule.id in after.expiredRuleIds) {
                add("${ReminderRuleLabel(rule.time)} · ${stringResource(R.string.reminder_expired)}")
            }
        }
        is SeriesSnapshot -> {
            after.first?.let { first ->
                if (after.requestedStartMillis?.let { it != first.startMillis } == true ||
                    after.requestedDurationMillis?.let { it != first.endMillis - first.startMillis } == true) {
                    add(io.github.nakanomk.stacklife.i18n.uiText("First occurrence: ", "首次发生：") +
                        io.github.nakanomk.stacklife.workspace.scheduledRange(first.startMillis, first.endMillis))
                    add(io.github.nakanomk.stacklife.i18n.uiText("Confirm the civil minute and earlier offset shown above.", "请确认以上民用分钟及重复时刻的较早偏移。"))
                }
            }
            if (after.explicitExceptions > 0) add(stringResource(R.string.slot_kept_exceptions, after.explicitExceptions))
        }
        is OccurrenceSnapshot -> {
            after.overlapCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.slot_overlap_notice, it)) }
        }
        is ScheduleSnapshot -> {
            if (after.overlaps.isNotEmpty()) add(stringResource(R.string.slot_overlap_notice, after.overlaps.size))
        }
        else -> Unit
    }
}

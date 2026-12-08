package io.github.nakanomk.stacklife.assistant

import io.github.nakanomk.stacklife.planner.*

/** Constructed from a local preview only. Neither the ticket nor the policy goes into model context. */
internal data class ApprovalTicket(val proposalId: String, val planVersion: Int, val baseRevision: Long, val generation: Long)

internal object AssistantApprovalPolicy {
    fun enhanced(commands: List<PlannerCommand>, changes: List<PlannerChange>, warnings: List<String>): Boolean {
        if (warnings.isNotEmpty() || commands.isEmpty() || changes.isEmpty()) return true
        if (commands.any { cmd -> when (cmd) {
            is PlannerCommand.TaskAdd -> cmd.task.notes.isNotEmpty() || cmd.task.steps.isNotEmpty() || cmd.task.scheduleDefaults != neutralDefaults
            is PlannerCommand.PlaceTask -> cmd.defaultsOverride?.let { it != neutralDefaults } == true
            is PlannerCommand.SetSchedule -> !cmd.enabled || cmd.pattern !is SchedulePattern.Once
            else -> true
        } }) return true
        return changes.any { (_, before, after) -> when (after) {
            is TaskSnapshot -> before != null || after.owner != Owner.QUEUE || after.notes.isNotEmpty() || after.steps.isNotEmpty() || after.scheduleDefaults != neutralDefaults
            is QueueSnapshot -> before !is QueueSnapshot || after.items.size < before.items.size ||
                before.items.indices.any { before.items[it] != after.items[it] }
            is ScheduleSnapshot -> before != null && before !is ScheduleSnapshot || after.overlaps.isNotEmpty() ||
                (before as? ScheduleSnapshot)?.taskId?.let { it != after.taskId } == true
            // First placement installs the standard reminder; edits to an existing policy are never ordinary.
            is ReminderSnapshot -> before != null || after.subject !is ReminderSubject.Schedule || after.policy != initialReminderPolicy ||
                after.expiredRuleIds.isNotEmpty() || after.effective != initialReminderPolicy.rules ||
                changes.none { it.entityId == "schedule:${after.subject.id}" && it.before == null && it.after is ScheduleSnapshot }
            else -> true
        } }
    }
}

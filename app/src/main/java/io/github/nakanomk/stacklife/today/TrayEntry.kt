package io.github.nakanomk.stacklife.today

import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.*

internal sealed interface TrayEntry {
    val key: OccurrenceKey.Schedule
    val id: String
    val title: String
    val notes: String
    val icon: TaskIcon
    val duration: Long
    val minutes: Int get() = (duration / MINUTE_MS).coerceIn(if (duration == 0L) 0L else 1L, Int.MAX_VALUE.toLong()).toInt()

    data class Task(val task: QueueTask) : TrayEntry {
        override val key = OccurrenceKey.Schedule(task.id)
        override val id get() = task.id
        override val title get() = task.title
        override val notes get() = task.notes
        override val icon get() = task.icon
        override val duration get() = task.minutes * MINUTE_MS
    }
    data class Occurrence(val pending: PendingOccurrence) : TrayEntry {
        override val key get() = pending.key
        override val id = key.storageKey()
        override val title get() = pending.title
        override val notes get() = pending.notes
        override val icon get() = pending.icon
        override val duration get() = pending.previous.endMillis - pending.previous.startMillis
    }
}

internal fun returnLabel(key: OccurrenceKey.Schedule, owner: Owner?, completed: Boolean): String = when {
    completed -> uiText("Reopen and return to tray", "重新打开并移回待排")
    key.originalDay != null -> uiText("Return to tray · this occurrence only", "移回待排 · 仅这次")
    owner == Owner.FRAME -> uiText("Restore and return to tray", "恢复并移回待排")
    else -> uiText("Return to tray", "移回待排")
}

internal fun returnBatch(key: OccurrenceKey.Schedule, completed: Boolean, revision: Long): List<PlannerCommand> = buildList {
    if (completed) add(PlannerCommand.SetOccurrenceCompletion(key, false, revision))
    add(PlannerCommand.ReturnScheduledTaskToTray(key, revision))
}

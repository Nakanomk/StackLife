package io.github.nakanomk.stacklife.assistant

import io.github.nakanomk.stacklife.planner.*
import org.junit.Assert.*
import org.junit.Test

class AssistantApprovalPolicyTest {
    private val slot = ScheduleSnapshot("a", "A", 1000, 2000, "UTC", emptyList())
    private val once = SchedulePattern.Once(ExactInterval(1000, 2000))
    private val move = PlannerCommand.SetSchedule("a", once)
    private val simple = PlannerChange("schedule:a", null, slot)
    private fun high(commands: List<PlannerCommand>, change: PlannerChange, vararg warnings: String) =
        AssistantApprovalPolicy.enhanced(commands, listOf(change), warnings.asList())

    @Test fun checksBothImagesAndTheWholeBatch() {
        assertFalse(high(listOf(move), simple))
        assertFalse(high(listOf(move), simple.copy(before = slot.copy(startMillis = 0))))
        val series = SeriesSnapshot("A", ScheduleSummary("a", SchedulePattern.Series(emptyList())), 1)
        assertTrue(high(listOf(move), simple.copy(before = series)))
        assertTrue(high(listOf(move), simple.copy(before = series.copy(schedule = ScheduleSummary("a", once, false)))))
        assertTrue(high(listOf(move.copy(enabled = false)), simple))
        assertTrue(high(listOf(move, PlannerCommand.TaskRemove("b")), simple))
        assertTrue(high(listOf(move), simple.copy(after = slot.copy(overlaps = listOf(Overlap("b", "B", 1000, 1500))))))
        assertTrue(high(listOf(move), simple, "unplaced"))
    }

    @Test fun onlyOrdinaryNewTasksAndUnchangedDefaultRemindersAreLowRisk() {
        val add = PlannerCommand.TaskAdd(TaskInput("A"))
        val task = TaskSnapshot("A", "", 30, Owner.QUEUE, null, 1)
        assertFalse(high(listOf(add), PlannerChange("task:a", null, task)))
        assertTrue(high(listOf(add), PlannerChange("task:a", null, task.copy(notes="private"))))
        val reminder = ReminderSnapshot("A", ReminderSubject.Schedule("a"), initialReminderPolicy, initialReminderPolicy.rules, emptySet())
        val delta = PlannerChange("rem:a", null, reminder)
        assertFalse(AssistantApprovalPolicy.enhanced(listOf(move), listOf(simple,delta), emptyList()))
        assertTrue(AssistantApprovalPolicy.enhanced(listOf(move), listOf(simple,delta.copy(before = reminder)), emptyList()))
        assertTrue(AssistantApprovalPolicy.enhanced(listOf(move), listOf(simple,delta.copy(after = reminder.copy(expiredRuleIds = setOf(initialReminder.id)))), emptyList()))
        assertTrue(high(listOf(add), PlannerChange("task:a",task,null)))
    }
}

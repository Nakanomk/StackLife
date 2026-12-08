package io.github.nakanomk.stacklife.acceptance

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.StackLifeTheme
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.courses.TermFields
import io.github.nakanomk.stacklife.courses.TermForm
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.today.SlotEditor
import io.github.nakanomk.stacklife.today.SlotEditorKey
import java.time.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WheelInputsTest {
    private val store = WorkspaceFixture()
    private val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(store).around(ui)

    @Test fun physicalWheelClampsDayInLeapFebruaryAndOptionalDateCanBeCancelledOrCleared() {
        val original = LocalDate.of(2024, 1, 31)
        ui.setContent { StackLifeTheme {
            var form by remember { mutableStateOf(TermForm(id = "Term", monday = LocalDate.of(2024, 1, 29), weeks = 6, switchDate = original)) }
            Column(Modifier.verticalScroll(rememberScrollState())) { TermFields(form, true) { form = it } }
        } }
        ui.onNodeWithTag("termId").assertDoesNotExist()
        ui.onNodeWithTag("termSwitchDate").assertDoesNotExist()
        ui.onNodeWithTag("termAdvanced").performScrollTo().performClick()
        val field = ui.onNodeWithTag("termSwitchDate")
        field.performScrollTo().performClick()
        // Tap the next visible item of the actual Android NumberPicker rather than setting its value.
        ui.onNodeWithTag("wheel-month").performTouchInput { click(Offset(centerX, height * .84f)) }
        ui.waitUntil(5_000) { ui.onAllNodes(hasTestTag("wheel-day") and hasStateDescription("29")).fetchSemanticsNodes().isNotEmpty() }
        ui.adjustWheel("wheel-year", 2025)
        ui.onNodeWithTag("wheel-day").assert(hasStateDescription("28"))
        ui.onNodeWithTag("wheel-cancel").performClick()
        field.assertTextContains(original.toString())
        ui.chooseDate("termSwitchDate", LocalDate.of(2024, 2, 29))
        field.assertTextContains("2024-02-29").performClick()
        ui.onNodeWithTag("wheel-clear").performClick()
        field.assertTextContains(ui.activity.getString(R.string.wheel_unset))
        ui.onNodeWithTag("termMonday").performScrollTo().assertTextContains("2024-01-29").performClick()
        ui.onNodeWithTag("wheel-clear").assertDoesNotExist()
    }

    @Test fun completionCanDiscardAnInvalidSkippedHourWithoutPersistingASlot() = runBlocking {
        store.apply(PlannerCommand.TaskAdd(TaskInput("跳时", steps=listOf(TaskStep("s","确认时间")))))
        val before = store.state(); val task = before.queue.single()
        val zone = ZoneId.of("America/New_York"); val date = LocalDate.of(2026,3,8)
        val entry = SlotEditorKey(task.id, task.title, date.toEpochDay(), zone.id, 30, before.revision)
        val left = CompletableDeferred<Unit>()
        ui.setContent { StackLifeTheme {
            SlotEditor(entry, viewModel { WorkspaceViewModel(store.api) }, { left.complete(Unit) }) { _,_ -> error("Unexpected schedule save") }
        } }
        ui.chooseClock("slot:time", 2, 30)
        val complete = hasTestTag("slot:complete")
        fun finish() {
            ui.onNodeWithTag("slot:form").performScrollToNode(complete); ui.onNode(complete).performClick()
        }
        val save = ui.onNodeWithText(ui.activity.getString(R.string.today_save_slot))
        save.assertIsNotEnabled(); finish()
        ui.onNodeWithText(ui.activity.getString(R.string.ui_cancel)).performClick()
        save.assertIsNotEnabled(); assertEquals(before,store.state())
        finish(); ui.onNodeWithTag("slot:confirm").performClick()
        ui.waitUntil(5_000) { left.isCompleted }
        val day = store.api.observe(PlannerQuery.Day(date,zone)).first() as DayPlan
        assertTrue(day.occurrences.isEmpty()); assertTrue(day.tray.isEmpty())
        val source = (store.api.observe(PlannerQuery.Source(GraphLink.Task(task.id))).first() as SourceView).source!!
        assertNull(source.schedule); assertEquals(Owner.DONE,source.owner); assertEquals(task.steps,source.steps)
    }

    @Test fun reminderIsDirectlyEditableAndTimeZoneHelpReturnsToTheSameDraft() = runBlocking {
        val inherited = ReminderRule("five", ReminderWhen.BeforeStart(5 * 60_000L))
        val defaults = TaskScheduleDefaults(reminders = listOf(inherited))
        store.apply(PlannerCommand.TaskAdd(TaskInput("晚课", scheduleDefaults = defaults)))
        val state = store.state()
        val task = state.queue.single()
        val zone = ZoneId.of("Asia/Shanghai")
        val date = LocalDate.of(2027, 1, 15)
        val entry = SlotEditorKey(task.id, task.title, date.toEpochDay(), zone.id, task.minutes, state.revision)
        val saved = CompletableDeferred<Instant?>()
        ui.setContent { StackLifeTheme {
            SlotEditor(entry, viewModel { WorkspaceViewModel(store.api) }, { error("Help closed the form") }) { _, time -> saved.complete(time) }
        } }
        val form = ui.onNodeWithTag("slot:form")
        fun field(matcher: SemanticsMatcher): SemanticsNodeInteraction {
            form.performScrollToNode(matcher)
            return ui.onNode(matcher)
        }
        fun label(res: Int) = ui.activity.getString(res)
        ui.chooseClock("slot:time", 11, 30)
        val zoneText = hasText(zone.id, substring = true)
        val zoneInfo = hasContentDescription(ui.activity.getString(R.string.setting_info, label(R.string.slot_zone)))
        ui.onNode(zoneText).assertDoesNotExist()
        field(zoneInfo).performClick()
        ui.onNode(zoneText).assertIsDisplayed()
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(5_000) { ui.onAllNodes(zoneText).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithTag("slot:time").assertTextContains("11:30", substring = true)

        val five = hasText(ui.activity.getString(R.string.reminder_minutes_before, 5L)) and hasClickAction()
        field(five).performClick()
        ui.onNodeWithText(label(R.string.ui_cancel)).performClick()
        field(hasText(label(R.string.reminder_inherit))).assertIsOn()
        field(hasText(label(R.string.reminder_add)) and hasClickAction()).performClick()
        ui.onNodeWithText(label(R.string.reminder_when)).performClick()
        ui.onNode(hasText(label(R.string.reminder_start)) and isSelectable()).performClick()
        ui.onNodeWithText(label(R.string.ui_ok)).performClick()
        field(five).assertIsDisplayed()
        field(hasText(label(R.string.reminder_inherit))).assertIsOff()
        assertEquals(state.revision, store.state().revision)
        val save = hasText(label(R.string.today_save_slot)) and isEnabled()
        ui.waitUntil(5_000) { ui.onAllNodes(save).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(save).performClick()
        ui.waitUntil(5_000) { saved.isCompleted }
        assertEquals(date.atTime(11, 30).atZone(zone).toInstant(), saved.await())
        val key = OccurrenceKey.Schedule(task.id)
        val single = store.api.observe(PlannerQuery.Reminders(ReminderSubject.Occurrence(key))).first() as ReminderView
        val parent = store.api.observe(PlannerQuery.Reminders(ReminderSubject.Schedule(task.id))).first() as ReminderView
        assertFalse(single.policy.inherit)
        assertEquals(setOf(inherited.time, ReminderWhen.BeforeStart(0)), single.effective.map { it.time }.toSet())
        assertEquals(listOf(inherited), parent.effective)
    }

    @Test fun skippedWallClockIsRejectedAndRepeatedHourCommitsChosenOffset() = runBlocking {
        store.apply(PlannerCommand.TaskAdd(TaskInput("DST")))
        val state = store.state()
        val task = state.queue.single()
        val zone = ZoneId.of("America/New_York")
        val spring = LocalDate.of(2026, 3, 8)
        val fall = LocalDate.of(2026, 11, 1)
        val entry = SlotEditorKey(task.id, task.title, spring.toEpochDay(), zone.id, 30, state.revision)
        val receipt = CompletableDeferred<Instant?>()
        ui.setContent { StackLifeTheme {
            val model: WorkspaceViewModel = viewModel { WorkspaceViewModel(store.api) }
            SlotEditor(entry, model, {}) { _, instant -> receipt.complete(instant) }
        } }
        ui.chooseClock("slot:time", 2, 30)
        ui.onNodeWithText(ui.activity.getString(R.string.today_skipped_time)).performScrollTo().assertIsDisplayed()
        val save = hasText(ui.activity.getString(R.string.today_save_slot)) and hasClickAction()
        ui.onNode(save).assertIsNotEnabled()
        ui.chooseDate("slot:date", fall)
        ui.chooseClock("slot:time", 1, 30)
        ui.onNodeWithText("UTC-05:00").performScrollTo().performClick().assertIsSelected()
        assertEquals(state.revision, store.state().revision)
        ui.waitUntil(5_000) { ui.onAllNodes(save and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(save).assertIsDisplayed().performClick()
        val expected = fall.atTime(1, 30).atOffset(ZoneOffset.ofHours(-5)).toInstant()
        ui.waitUntil(5_000) { receipt.isCompleted }
        assertEquals(expected, receipt.await())
        val day = store.api.observe(PlannerQuery.Day(fall, zone)).first() as DayPlan
        assertEquals(task.id, day.occurrences.single().taskId)
        assertEquals(expected.toEpochMilli(), day.occurrences.single().startMillis)
    }
}

package io.github.nakanomk.stacklife.acceptance

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nakanomk.stacklife.StackLifeTheme
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.energy.EnergyScreen
import io.github.nakanomk.stacklife.planner.*
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

class EnergyDashboardUiTest {
    private val store = WorkspaceFixture()
    private val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(store).around(ui)
    private val zone = ZoneId.systemDefault()
    private val date = LocalDate.now(zone)
    private fun day() = runBlocking { store.api.observe(PlannerQuery.EnergyDay(date,zone)).first() as EnergyDayView }
    private fun open() = ui.setContent { StackLifeTheme(Appearance()) { EnergyScreen(viewModel { WorkspaceViewModel(store.api) }, date, zone, {}) } }
    private fun waitFor(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(8_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }; return ui.onNode(matcher)
    }

    @Test fun realLoadsStaySeparateAndReviewAndCapacityEditTheSelectedDay() {
        val morning = date.atTime(9,0).atZone(zone).toOffsetDateTime()
        runBlocking { store.apply(PlannerCommand.SetEnergySettings(EnergySettings(true),store.state().revision),
            PlannerCommand.TaskAdd(TaskInput("整理讲义",minutes=60,ref="a")), exact("@a",morning,60),
            PlannerCommand.TaskAdd(TaskInput("核对笔记",minutes=30,ref="b")), exact("@b",morning.plusHours(2),30),
            PlannerCommand.SetEventEffort(EnergySubject.Task("@a"),EffortLevel.HEAVY,store.state().revision),
            PlannerCommand.SetEventEffort(EnergySubject.Task("@b"),EffortLevel.NORMAL,store.state().revision),
            PlannerCommand.TaskFinish("@b")) }
        val initial = day(); assertTrue(initial.plannedLoad > initial.recordedLoad && initial.recordedLoad > 0)
        open()
        fun amount(n: Double) = java.text.NumberFormat.getNumberInstance().apply { maximumFractionDigits=2 }.format(n) + " 点"
        waitFor(hasText("已登记") and hasText(amount(initial.recordedLoad))).assertIsDisplayed()
        waitFor(hasText("计划") and hasText(amount(initial.plannedLoad))).assertIsDisplayed()
        val reviewer = waitFor(hasTestTag("energy:review")); reviewer.assertIsEnabled()
        if (InstrumentationRegistry.getArguments().getString("captureEnergy") == "yes") {
            val inst = InstrumentationRegistry.getInstrumentation(); ui.waitForIdle(); inst.uiAutomation.waitForIdle(350,4000)
            val bitmap = requireNotNull(inst.uiAutomation.takeScreenshot())
            try { File(inst.targetContext.getExternalFilesDir(null),"energy-load.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
            finally { bitmap.recycle() }
        }
        reviewer.performClick(); ui.onNodeWithText("刚好").performClick(); ui.onNodeWithText("保存").performClick()
        ui.waitUntil(6_000) { day().review?.rating == 3 }
        waitFor(hasTestTag("energy:capacity")).performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("8"); ui.onNodeWithText("保存").performClick()
        ui.waitUntil(6_000) { day().settings.manualCapacityUnits == 8.0 }
        assertEquals(3,day().review?.rating)
    }

    @Test fun fractionalLoadAndUnitShareOneLineAtOnePlusWidth() = fractionalLoad(1f)
    @Test fun fractionalLoadAndUnitStayVisibleAtDoubleType() = fractionalLoad(2f)

    @OptIn(ExperimentalTestApi::class)
    private fun fractionalLoad(scale: Float) {
        val start = date.atTime(9,0).atZone(zone).toOffsetDateTime()
        runBlocking { store.apply(PlannerCommand.SetEnergySettings(EnergySettings(true),store.state().revision),
            PlannerCommand.TaskAdd(TaskInput("核对讲义", minutes = 200, ref = "log")), exact("@log", start, 200),
            PlannerCommand.SetEventEffort(EnergySubject.Task("@log"), EffortLevel.NORMAL, store.state().revision),
            PlannerCommand.TaskFinish("@log"), PlannerCommand.TaskAdd(TaskInput("收好材料", minutes = 30, ref = "next")),
            exact("@next", start.plusHours(4), 30),
            PlannerCommand.SetEventEffort(EnergySubject.Task("@next"), EffortLevel.LIGHT, store.state().revision)) }
        assertEquals(40.0 / 3, day().recordedLoad, .000001)
        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(363.dp, 800.dp)) then DeviceConfigurationOverride.FontScale(scale)) {
                StackLifeTheme { EnergyScreen(viewModel { WorkspaceViewModel(store.api) }, date, zone, {}) }
            }
        }
        val figure = hasText("已登记") and hasText("13.33 点")
        waitFor(figure).assertIsDisplayed()
        val amount = ui.onNodeWithText("13.33 点", useUnmergedTree = true)
        amount.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
            val result = mutableListOf<TextLayoutResult>()
            assertTrue(get(result))
            val line = result.single()
            assertEquals(1, line.lineCount)
            assertFalse(line.hasVisualOverflow || line.isLineEllipsized(0))
            assertEquals("13.33 点".length, line.getLineEnd(0, visibleEnd = true))
        }
        val logged = ui.onNode(figure).fetchSemanticsNode().boundsInRoot
        val planned = ui.onNode(hasText("计划") and hasAnyAncestor(hasTestTag("energy:load"))).fetchSemanticsNode().boundsInRoot
        if (scale == 1f) assertTrue(logged.right <= planned.left)
        else assertTrue(logged.bottom <= planned.top)
        if (InstrumentationRegistry.getArguments().getString("captureDecimal") == "yes") {
            val image = ui.onNodeWithTag("energy:load").captureToImage().asAndroidBitmap()
            File(ui.activity.getExternalFilesDir(null), "energy-decimal-${scale.toInt()}.png").outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    @Test fun unratedPlanIsUnknownNotZeroAndLearningIsOffUntilChosen() {
        runBlocking { store.apply(PlannerCommand.TaskAdd(TaskInput("未评事项",ref="p")),exact("@p",date.atTime(12,0).atZone(zone).toOffsetDateTime(),30)) }
        open(); waitFor(hasText("计划") and hasText("未知")).assertIsDisplayed(); waitFor(hasText("已登记") and hasText("0 点")).assertIsDisplayed()
        waitFor(hasTestTag("energy:review")).assertIsNotEnabled(); assertFalse(day().settings.enabled)
        ui.onNodeWithText("本机学习").performClick(); ui.waitUntil(6_000) { day().settings.enabled }
        ui.onNodeWithTag("energy:review").assertIsEnabled(); assertEquals(0.0,day().recordedLoad,0.0)
    }
}

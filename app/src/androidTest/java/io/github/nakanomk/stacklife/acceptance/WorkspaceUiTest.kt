package io.github.nakanomk.stacklife.acceptance

import android.graphics.Bitmap
import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.StackLifeApp
import io.github.nakanomk.stacklife.StackLifeTheme
import io.github.nakanomk.stacklife.appearance.LocalAppearance
import io.github.nakanomk.stacklife.appearance.LocalCapsuleBackdrop
import io.github.nakanomk.stacklife.appearance.LocalMotionEnabled
import io.github.nakanomk.stacklife.appearance.LocalPlannerGlassAllowed
import io.github.nakanomk.stacklife.appearance.LocalPlatformAppearance
import io.github.nakanomk.stacklife.appearance.LocalWallpaperRecording
import io.github.nakanomk.stacklife.appearance.PlannerBackdrop
import io.github.nakanomk.stacklife.appearance.PlatformAppearance
import io.github.nakanomk.stacklife.appearance.plannerBackdrop
import io.github.nakanomk.stacklife.notes.NoteEditorKey
import io.github.nakanomk.stacklife.notes.NoteEditorScreen
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.transitions.noCardBounds
import io.github.nakanomk.stacklife.workspace.WorkspaceScreen
import io.github.nakanomk.stacklife.workspace.taskFormDraftSaver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceUiTest {
    private val store = WorkspaceFixture()
    private val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(store).around(ui)

    private fun show() {
        ui.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) }) }
        await(hasTestTag("nav:workspace")).performClick()
        await(hasTestTag("queue"))
    }

    private fun await(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(timeoutMillis = 10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(matcher)
    }

    private fun scrollTo(matcher: SemanticsMatcher) {
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToNode(matcher)
    }

    private fun openFrameItem(position: Int) {
        val header = hasTestTag("frame-item:$position")
        scrollTo(header)
        await(header).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
    }

    private fun awaitQueue(vararg titles: String) = runBlocking {
        withTimeout(8_000) {
            store.api.observe(PlannerQuery.Workspace).first { result ->
                (result as Workspace).queue.map { it.title } == titles.toList()
            } as Workspace
        }
    }

    @Test fun legacyTaskDraftsRestoreWithoutStepsAndCurrentPayloadRetainsStepIdentityOrderAndProgress() {
        val scope = SaverScope { true }
        val title = TextFieldValue("未保存的标题📚", selection=TextRange(1,3))
        val duration = TextFieldValue("45")
        fun field(value: TextFieldValue) = with(TextFieldValue.Saver) { checkNotNull(scope.save(value)) }
        val defaults = TaskScheduleDefaults(RepeatRule(RepeatUnit.WEEKLY),emptyList())
        // Build 48 saved six values per row. Earlier pre-icon builds saved flat triples.
        val oldRow = arrayListOf(17,field(title),field(duration),TaskIcon.PERSON.name,defaults.stored(),45)
        val rows = checkNotNull(taskFormDraftSaver.restore(arrayListOf(oldRow)))
        val draft = rows.single()
        assertEquals(17,draft.key); assertEquals(title,draft.title); assertEquals(duration,draft.minutes)
        assertEquals(defaults,draft.defaults); assertEquals(TaskIcon.PERSON,draft.icon)
        assertTrue(draft.steps.isEmpty()); assertNull(draft.effort)
        val flat = checkNotNull(taskFormDraftSaver.restore(arrayListOf(9,field(duration),field(title)))).single()
        assertEquals(9,flat.key); assertEquals(duration,flat.title); assertEquals(title,flat.minutes)
        assertEquals(TaskIcon.AUTO,flat.icon); assertTrue(flat.steps.isEmpty())

        val ordered = listOf(TaskStep("review","校对📚\n引用",true),TaskStep("draft","继续草稿"))
        rows[0] = draft.copy(steps=ordered,effort=EffortLevel.HEAVY)
        val saved = with(taskFormDraftSaver) { checkNotNull(scope.save(rows)) }
        val parcel = Parcel.obtain()
        val restored = try {
            parcel.writeValue(saved); parcel.setDataPosition(0)
            @Suppress("DEPRECATION")
            checkNotNull(taskFormDraftSaver.restore(checkNotNull(parcel.readValue(javaClass.classLoader))))
        } finally { parcel.recycle() }
        assertEquals(draft.copy(steps=ordered,effort=EffortLevel.HEAVY),restored.single())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun editingStepsAtDoubleScaleKeepsIdentityRejectsBlankAndDoesNotFinishParent() {
        val task = runBlocking {
            store.apply(PlannerCommand.TaskAdd(TaskInput("写文章", steps = listOf(TaskStep("intro","开头"),TaskStep("body","正文")))))
            store.state().queue.single()
        }
        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 800.dp)) then DeviceConfigurationOverride.FontScale(2f)) {
                StackLifeApp(viewModel { WorkspaceViewModel(store.api) }, initialDetail = io.github.nakanomk.stacklife.transitions.DetailTarget("task", task.id))
            }
        }
        await(hasText("编辑任务") and hasClickAction()).performClick()
        fun field(matcher: SemanticsMatcher): SemanticsNodeInteraction {
            scrollTo(matcher); return await(matcher).performScrollTo()
        }
        field(hasText("添加步骤") and hasClickAction()).performClick()
        val added = field(hasSetTextAction() and hasText("第3步"))
        val save = hasText("保存修改") and hasClickAction()
        await(save).performClick()
        added.assertIsFocused(); assertEquals(task, runBlocking { store.state() }.queue.single())
        added.performTextReplacement("校对📚\n引用")
        field(hasTestTag("step-actions:body")).performClick()
        await(hasText("上移") and hasClickAction()).performClick()
        field(hasTestTag("step-actions:intro")).performClick()
        await(hasText("删除步骤") and hasClickAction()).performClick()
        await(save).performClick()
        val steps = runBlocking { withTimeout(8000) {
            (store.api.observe(PlannerQuery.Workspace).first { (it as Workspace).queue.single().steps.first().id == "body" } as Workspace).queue.single().steps
        } }
        assertEquals(listOf("正文","校对📚\n引用"), steps.map { it.title })
        for (step in steps) {
            field(hasTestTag("step:${step.id}") and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()
            ui.waitUntil(8_000) { runBlocking { store.state() }.queue.single().steps.single { it.id == step.id }.checked }
        }
        ui.waitUntil(8_000) { runBlocking { store.state() }.queue.singleOrNull()?.steps?.all { it.checked } == true }
        assertEquals(task.id, runBlocking { store.state() }.queue.single().id)
        assertEquals(steps.map { it.copy(checked=true) }, runBlocking { store.state() }.queue.single().steps)
    }

    @Test fun manualEffortIsCommittedWithItsTaskAndCanBeClearedWithAnEdit() {
        val revision = runBlocking {
            store.apply(PlannerCommand.SetEnergySettings(EnergySettings(enabled=true),store.state().revision))
            store.state().revision
        }
        ui.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) }) }
        await(hasTestTag("add-task")).performClick()
        await(hasTestTag("title:0")).performTextReplacement("图表分析")
        fun pick(label: String) {
            val choice = hasText(label) and hasClickAction()
            scrollTo(choice); await(choice).performScrollTo().performClick()
        }
        pick("很费力")
        assertTrue(runBlocking { store.state() }.queue.isEmpty())
        await(hasText("添加到队列") and isEnabled()).performClick()
        val added = awaitQueue("图表分析")
        val id = added.queue.single().id
        fun effort() = runBlocking { store.api.observe(PlannerQuery.EventEnergy(EnergySubject.Task(id))).first() as EventEnergyView }
        assertEquals(revision+1,added.revision); assertEquals(EffortLevel.HEAVY,effort().manual)
        await(hasTestTag("nav:workspace")).performClick(); await(hasTestTag("task:$id")).performClick()
        await(hasText("编辑任务") and hasClickAction()).performClick()
        await(hasTestTag("title:0")).performTextReplacement("分析完成")
        pick("未设置")
        assertEquals(EffortLevel.HEAVY,effort().manual)
        await(hasText("保存修改") and isEnabled()).performClick()
        assertEquals(added.revision+1,awaitQueue("分析完成").revision); assertNull(effort().manual)
    }

    @Test fun completedTaskCanReopenWithoutChangingStepProgress() {
        val task = runBlocking {
            val p = store.proposal(PlannerCommand.TaskAdd(TaskInput("原项", ref="t", steps = listOf(TaskStep("s","未完成的步骤")))),PlannerCommand.TaskFinish("@t"))
            assertTrue(store.api.commit(p.proposalId) is CommitResult.Applied); p.refs.getValue("t")
        }
        ui.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) }, initialDetail = io.github.nakanomk.stacklife.transitions.DetailTarget("task",task)) }
        val step = hasTestTag("step:s")
        await(hasText("重新打开") and hasClickAction())
        scrollTo(step); await(step).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        ui.onNodeWithText("重新打开").performClick()
        assertEquals(listOf(TaskStep("s","未完成的步骤")), awaitQueue("原项").queue.single().steps)
        await(step and hasClickAction()).performClick()
        ui.waitUntil(8_000) { runBlocking { store.state() }.queue.single().steps.single().checked }
    }

    @Test fun eventIconIsDraftUntilSavedThenMarksTheQueueAndTheZeroMinuteEvent() {
        val now = java.time.ZonedDateTime.now().withSecond(0).withNano(0)
        val id = runBlocking {
            val start = store.proposal(PlannerCommand.TaskAdd(TaskInput("见面", ref = "meet")), exact("@meet", now.toOffsetDateTime(), 0))
            assertTrue(store.api.commit(start.proposalId) is CommitResult.Applied); start.refs.getValue("meet")
        }
        show()
        await(hasTestTag("task:$id")).performClick()
        fun edit() = await(hasText("编辑任务") and hasClickAction()).performClick()
        fun choose(label: String) {
            await(hasTestTag("task-icon:0")).performScrollTo().performClick()
            await(hasText(label) and isSelectable()).performClick()
        }
        fun back() { ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() } }
        edit(); choose("学习"); back()
        assertEquals(TaskIcon.TASK, runBlocking { store.state().queue.single().icon })
        edit(); choose("人物"); await(hasText("保存修改") and hasClickAction()).performClick()
        await(hasContentDescription("人物")); back()
        await(hasTestTag("task:$id") and hasContentDescription("人物")).assertIsDisplayed()
        await(hasTestTag("nav:today")).performClick()
        await(hasTestTag("block:$id") and hasContentDescription("人物")).assertIsDisplayed()
        val saved = runBlocking { store.state().queue.single() }
        assertEquals(TaskIcon.PERSON, saved.icon); assertEquals(id, saved.id)
    }

    @Test fun referenceFrameOpensCompletedTaskAndDatedOccurrenceWithoutChangingTheSnapshot() = runBlocking {
        val date = java.time.LocalDate.now().plusDays(2); val zone = java.time.ZoneId.systemDefault()
        val p = store.proposal(PlannerCommand.TaskAdd(TaskInput("已完成原项", "源笔记", ref="done")),
            PlannerCommand.TaskFinish("@done"), PlannerCommand.TaskAdd(TaskInput("每日原项", ref="d")),
            PlannerCommand.SetSchedule("@d", SchedulePattern.Series(listOf(SeriesSegment(date.toEpochDay(),600,zone.id,0)))),
            PlannerCommand.GraphCreate("依赖", "g"), PlannerCommand.GraphPatch("@g",listOf(
                GraphEdit.LinkExisting(GraphLink.Task("@done"),ref="a"),GraphEdit.LinkExisting(GraphLink.Occurrence("@d",date.toEpochDay()),ref="b"),GraphEdit.AddEdge("@a","@b"))),
            PlannerCommand.GraphFrame("@g","@b","引用快照",ref="f"))
        assertTrue(store.api.commit(p.proposalId) is CommitResult.Applied)
        val frame=store.state().frames.single(); assertEquals(0, frame.remaining)
        ui.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) }, initialDetail=io.github.nakanomk.stacklife.transitions.DetailTarget("frame",frame.id)) }
        val savedHelp = hasContentDescription(ui.activity.getString(R.string.setting_info, ui.activity.getString(R.string.ui_saved_list)))
        await(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        scrollTo(savedHelp); await(savedHelp).performClick()
        await(hasText(ui.activity.getString(R.string.graph_no_restorable))).assertIsDisplayed()
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        openFrameItem(0)
        await(hasTestTag("frame-source:0")).performScrollTo().performClick()
        ui.onNodeWithText("删除任务").assertDoesNotExist()
        await(hasText("已完成原项")).assertIsDisplayed(); await(hasText("已完成")).assertIsDisplayed()
        await(hasText("编辑任务") and hasClickAction()).performClick()
        await(hasTestTag("title:0")).performTextReplacement("编辑后的原项")
        await(hasText("保存修改") and hasClickAction()).performClick()
        await(hasText("编辑后的原项")).assertIsDisplayed()
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle(); openFrameItem(1)
        scrollTo(hasTestTag("frame-source:1")); await(hasTestTag("frame-source:1")).performClick()
        await(hasTestTag("slot:scope")).assertTextContains("仅这次")
        assertEquals(frame,store.state().frames.single()); assertEquals(1,store.state().queue.size)
    }

    @Test fun frameTitleHelpTracksRestoreSelectionPolicyAndDoesNotPerformIt() {
        val baseline = runBlocking {
            store.apply(PlannerCommand.TaskAdd(TaskInput("X", ref = "x")), PlannerCommand.GraphCreate("Graph", "g"),
                PlannerCommand.GraphPatch("@g", listOf(GraphEdit.LinkExisting(GraphLink.Task("@x"), ref = "link"),
                    GraphEdit.AddNode("A", x = 100f, y = 0f, ref = "a"), GraphEdit.AddNode("B", x = 200f, y = 0f, ref = "b"),
                    GraphEdit.AddEdge("@link", "@a"), GraphEdit.AddEdge("@a", "@b"))),
                PlannerCommand.GraphFrame("@g", "@b", "Frame"), PlannerCommand.SetRestorePolicy(RestorePolicy.SWAP))
            store.state()
        }
        ui.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) },
            initialDetail = io.github.nakanomk.stacklife.transitions.DetailTarget("frame", baseline.frames.single().id)) }
        fun text(key: Int, vararg args: Any) = ui.activity.getString(key, *args)
        fun inspect(title: Int, vararg message: String) {
            val anchor = hasContentDescription(text(R.string.setting_info, text(title)))
            scrollTo(anchor)
            await(anchor).assertWidthIsAtLeast(48.dp).performClick()
            val content = message.joinToString("\n")
            await(hasText(content)).assertIsDisplayed()
            ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            ui.waitUntil(5_000) { ui.onAllNodesWithText(content).fetchSemanticsNodes().isEmpty() }
        }
        await(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        inspect(R.string.ui_restore_to_queue, text(R.string.ui_swap_all, 1), text(R.string.frame_help_removed))
        inspect(R.string.ui_frame_tasks, text(R.string.frame_help_mixed))
        val choose = hasText(text(R.string.ui_select_to_restore)) and hasClickAction()
        await(choose).performClick()
        inspect(R.string.ui_select_to_restore, text(R.string.ui_swap_selected), text(R.string.frame_restore_order), text(R.string.frame_help_partial))
        await(hasText(text(R.string.ui_restore_selected)) and hasClickAction()).assertIsNotEnabled()
        val a = hasText("A") and isToggleable()
        scrollTo(a); await(a).performClick()
        val b = hasText("B") and isToggleable()
        scrollTo(b); await(b).performClick()
        inspect(R.string.ui_select_to_restore, text(R.string.ui_swap_selected), text(R.string.frame_restore_order), text(R.string.frame_help_removed))
        ui.onNodeWithText(text(R.string.frame_restore_order)).assertDoesNotExist()
        assertEquals(baseline, runBlocking { store.state() })
        runBlocking { store.apply(PlannerCommand.KeepRestoredFrames(true), PlannerCommand.SetRestorePolicy(RestorePolicy.APPEND)) }
        inspect(R.string.ui_select_to_restore, text(R.string.ui_append_detail), text(R.string.frame_help_kept))
        assertEquals(baseline.frames, runBlocking { store.state().frames })
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun taskActionTargetsStaySeparateAndClearTheLastNoteAtDoubleFontScale() {
        val id = runBlocking { store.apply(PlannerCommand.TaskAdd(TaskInput("Selected task"))); store.state().queue.single().id }
        val size = androidx.compose.runtime.mutableStateOf(DpSize(320.dp, 740.dp))
        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size.value) then DeviceConfigurationOverride.FontScale(2f)) {
                StackLifeApp(viewModel { WorkspaceViewModel(store.api) })
            }
        }
        await(hasTestTag("nav:workspace")).performClick()
        await(hasTestTag("task:$id")).performClick()
        val buttons = listOf(R.string.ui_finish_task, R.string.ui_edit_task)
            .map { hasText(ui.activity.getString(it)) and hasClickAction() } + hasContentDescription("更多操作")
        fun clearance() {
            val note = hasTestTag("task-note:$id")
            scrollTo(note); await(note).performScrollTo()
            val body = await(note).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val bounds = buttons.map { await(it).assertIsDisplayed().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot }
            for ((i, a) in bounds.withIndex()) {
                for (b in bounds.drop(i + 1)) assertTrue("Overlapping task buttons: $a, $b", !a.overlaps(b))
                assertTrue("Action covers the last note control: $a, $body", a.top >= body.bottom || a.bottom <= body.top)
            }
        }
        clearance()
        ui.runOnIdle { size.value = DpSize(680.dp, 320.dp) }
        clearance()
        await(buttons[1]).performTouchInput { click() }
        await(hasTestTag("title:0")).assertTextContains("Selected task")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        await(buttons[2]).performTouchInput { click() }
        await(hasText(ui.activity.getString(R.string.ui_remove_from_queue)) and hasClickAction()).performClick()
        await(hasTestTag("confirm-task-retire")).performClick()
        awaitQueue()
        await(hasTestTag("receipt-undo")).performClick()
        awaitQueue("Selected task")
        val restoredCard = hasTestTag("task:$id")
        val queue = await(hasTestTag("queue"))
        queue.performScrollToNode(restoredCard)
        val row = await(restoredCard).performScrollTo()
        // LazyList content extends behind the dock. Scroll the row above the dock before
        // touching its center, as a user must in the short landscape window.
        val dockTop = await(hasTestTag("navigation-capsule")).fetchSemanticsNode().boundsInRoot.top
        val covered = row.fetchSemanticsNode().boundsInRoot.bottom - dockTop
        if (covered > 0f) queue.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, covered) }
        assertTrue(row.fetchSemanticsNode().boundsInRoot.center.y < dockTop)
        row.assertIsDisplayed().performTouchInput { click() }
        await(buttons[0]).performTouchInput { click() }
        awaitQueue()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun manualFrameActionsKeepTheFocusedTitleClearAndSaveBothDrafts() {
        runBlocking { store.apply(PlannerCommand.EditAppearance(AppearancePatch.Replace(
            Appearance(start = Destination.WORKSPACE, glass = true, reduceMotion = true)))) }
        val size = androidx.compose.runtime.mutableStateOf(DpSize(320.dp, 740.dp))
        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size.value) then DeviceConfigurationOverride.FontScale(2f)) {
                StackLifeApp(viewModel { WorkspaceViewModel(store.api) })
            }
        }
        fun action(label: Int) = await(hasText(ui.activity.getString(label)) and hasClickAction())
        action(R.string.ui_stack).performClick()
        action(R.string.ui_new_frame).performClick()
        fun field(tag: String): SemanticsNodeInteraction {
            val selector = hasTestTag(tag)
            scrollTo(selector)
            return await(selector).performScrollTo()
        }
        field("reason").performTextReplacement("Review")
        field("title:0").performTextReplacement("First")
        val add = action(R.string.ui_add_another)
        val save = action(R.string.ui_save_frame)
        val a = add.assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        val b = save.assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        assertTrue(!a.overlaps(b))
        add.performTouchInput { click() }
        ui.runOnIdle { size.value = DpSize(680.dp, 320.dp) }
        val second = field("title:1")
        second.performTouchInput { click() }
        second.performTextReplacement("Second")
        second.assertIsFocused().performScrollTo()
        val focused = second.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        for (control in listOf(add, save)) {
            assertTrue("Footer covers the focused frame title", !focused.overlaps(control.fetchSemanticsNode().boundsInRoot))
        }
        save.assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
        await(hasTestTag("frames")).assertIsDisplayed()
        assertEquals(listOf("First", "Second"), runBlocking { store.state() }.frames.single().items.map { it.title })
    }

    @Test fun addTaskFloatsAboveCenteredNavigationOnTodayAndInTheQueue() {
        ui.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) }) }
        fun checkPlacement() {
            val fab = await(hasTestTag("add-task")).fetchSemanticsNode().boundsInRoot
            val nav = ui.onNodeWithTag("navigation-capsule").fetchSemanticsNode().boundsInRoot
            val compose = ui.onNodeWithTag("assistant-input").fetchSemanticsNode().boundsInRoot
            assertTrue("Add and the assistant must have independent targets", fab.bottom < compose.top)
            assertTrue("Composer is above destination navigation", compose.bottom <= nav.top)
            val page = ui.onRoot().fetchSemanticsNode().boundsInRoot
            assertTrue("Add belongs above navigation, not alongside it", fab.bottom < nav.top)
            assertTrue("Add belongs on the right of the page", fab.left > page.center.x)
            assertEquals("A page action must not displace navigation", page.center.x, nav.center.x, 1f)
        }
        checkPlacement()
        await(hasTestTag("day-tray-toggle") and hasStateDescription("已展开")).performTouchInput { click() }
        val ball = await(hasTestTag("day-tray-toggle") and hasStateDescription("已收起")).fetchSemanticsNode().boundsInRoot
        val add = ui.onNodeWithTag("add-task").fetchSemanticsNode().boundsInRoot
        assertEquals(add.center.x, ball.center.x, 1f)
        assertTrue(ball.top > add.bottom && ball.bottom < ui.onNodeWithTag("assistant-input").fetchSemanticsNode().boundsInRoot.top)
        ui.onNodeWithTag("add-task").performTouchInput { click() }
        await(hasTestTag("title:0")).performTextInput("从时间轴创建")
        val save = hasText("添加到队列") and hasClickAction()
        ui.onNode(save).assertIsDisplayed()
        ui.onNode(save).performClick()
        val task = awaitQueue("从时间轴创建").queue.single()
        await(hasTestTag("day-tray-toggle") and hasStateDescription("已收起")).performClick()
        await(hasTestTag("tray:${task.id}")).assertIsDisplayed()
        ui.onNodeWithTag("nav:workspace").performClick()
        await(hasTestTag("task:${task.id}")).assertIsDisplayed()
        checkPlacement()
        ui.onNodeWithTag("nav:courses").performClick()
        await(hasTestTag("course-import")).assertIsDisplayed()
        ui.onNodeWithTag("add-task").assertDoesNotExist()
    }

    @Test fun keyboardTraversalVisitsTheVisibleWorkbenchAndSharedDockNotHiddenRoots() {
        show()
        val fab = ui.onNodeWithTag("add-task")
        for (backwards in listOf(false, true)) {
            fab.performSemanticsAction(SemanticsActions.RequestFocus)
            var foundDock = false
            for (i in 0..24) {
                ui.onRoot().performKeyInput {
                    if (backwards) withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } else pressKey(Key.Tab)
                }
                val focused = ui.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
                assertTrue("Keyboard focus left the visible semantics tree", focused.isNotEmpty())
                for (node in focused) {
                    val bounds = node.boundsInRoot
                    assertTrue("Off-screen keyboard target: ${node.id}", bounds.width > 0 && bounds.height > 0)
                    val tag = node.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
                    if (tag.startsWith("nav:") || tag == "assistant-input") foundDock = true
                }
                ui.onNodeWithTag("queue").assertIsDisplayed()
                if (foundDock) break
            }
            assertTrue("Keyboard must reach the shared dock in either direction", foundDock)
        }
    }

    @Test fun pushSelectBThenResumeAThroughTheWorkbench() {
        runBlocking { store.apply(PlannerCommand.TaskAdd(TaskInput("A")), PlannerCommand.TaskAdd(TaskInput("B"))) }
        show()
        ui.onNodeWithTag("queue-push").performSemanticsAction(SemanticsActions.OnClick) { press -> press(); press() }
        val pushed = awaitQueue().frames.single()
        assertEquals("", pushed.reason)
        await(hasTestTag("frame:${pushed.id}")).assertIsDisplayed()
        await(hasText("已压栈 · 2")).assertIsDisplayed()
        ui.onNodeWithTag("push-reason").assertDoesNotExist()
        ui.onNodeWithText("补充原因").performClick()
        await(hasTestTag("push-reason")).performTextInput("去开会")
        ui.onNodeWithText("保存").performClick()
        ui.waitUntil(timeoutMillis = 5_000) { ui.onAllNodesWithTag("push-reason").fetchSemanticsNodes().isEmpty() }
        assertEquals(pushed.copy(reason = "去开会"), runBlocking { store.state() }.frames.single())
        await(hasText("队列") and isSelectable()).performClick()
        await(hasText("队列是空的"))
        ui.onNodeWithContentDescription("新增任务").performClick()
        ui.onNodeWithTag("title:0").performTextInput("X")
        val add = hasText("添加到队列") and hasClickAction()
        ui.onNode(add).assertIsDisplayed()
        ui.onNode(add).performClick()
        val interrupted = awaitQueue("X")
        await(hasText("栈") and hasClickAction()).performClick()
        ui.onNodeWithTag("frame:${interrupted.frames.single().id}").performClick()
        ui.onNodeWithText("选择").assertIsDisplayed().performTouchInput { click() }
        val selectB = hasText("B") and isToggleable()
        scrollTo(selectB)
        ui.onNode(selectB).performScrollTo().assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText("恢复所选").assertIsDisplayed().performTouchInput { click() }
        val partial = awaitQueue("B", "X")
        assertEquals(listOf(true, false), partial.frames.single().items.map { it.restorable })
        ui.waitUntil(timeoutMillis = 5_000) { ui.onAllNodesWithText("恢复所选").fetchSemanticsNodes().isEmpty() }
        await(hasTestTag("task:${partial.queue.first().id}")).assertIsDisplayed()
        await(hasText("栈") and isSelectable()).performClick()
        await(hasTestTag("frame:${pushed.id}")).performClick()
        val all = hasText("全部恢复") and hasClickAction()
        ui.onNode(all).assertIsDisplayed().performTouchInput { click() }
        val restored = awaitQueue("A", "B", "X")
        assertEquals(interrupted.frames.single().items.map { it.taskId } + interrupted.queue.single().id, restored.queue.map { it.id })
        assertTrue(restored.frames.isEmpty())
        val firstRestored = hasTestTag("task:${restored.queue.first().id}")
        await(firstRestored).assertIsDisplayed()
        await(hasTestTag("receipt-keep")).performClick()
        await(firstRestored).assertIsDisplayed()
        await(hasText("栈") and isSelectable()).performClick()
        val kept = await(hasTestTag("frame:${pushed.id}")); kept.assertIsDisplayed()
        assertEquals(0, runBlocking { store.state() }.frames.single().remaining)
        await(hasTestTag("receipt-undo")).performClick()
        assertEquals(partial.copy(revision = restored.revision + 2), awaitQueue("B", "X"))
    }

    @Test fun pushReasonRevealsOneFieldInTheOriginalBottomBarAndCancelsBackToItsReceipt() {
        org.junit.Assume.assumeTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        runBlocking { store.apply(PlannerCommand.TaskAdd(TaskInput("唯一待办"))) }
        show()
        ui.onNodeWithTag("queue-push").performClick()
        val pushed = awaitQueue().frames.single()
        await(hasTestTag("frame:${pushed.id}")).assertIsDisplayed()
        ui.onNodeWithTag("add-task").assertDoesNotExist()
        // The queue owns the FAB; exercise its clearance with the same receipt still open.
        await(hasText("队列") and isSelectable()).performClick()
        await(hasTestTag("add-task")).assertIsDisplayed()
        val edit = await(hasText("补充原因") and isEnabled())
        val shell = ui.onNodeWithTag("push-feedback")
        val before = shell.fetchSemanticsNode()
        val bottom = before.boundsInRoot.bottom
        val editor = ui.onNodeWithTag("push-reason-editor")
        ui.mainClock.autoAdvance = false
        try {
            edit.performClick()
            ui.mainClock.advanceTimeBy(64)
            val revealing = editor.fetchSemanticsNode().boundsInRoot.width
            ui.mainClock.advanceTimeBy(1000)
            val expanded = editor.fetchSemanticsNode().boundsInRoot.width
            assertTrue("An equal-height row still needs a horizontal reveal ($revealing / $expanded)",
                revealing > 0f && revealing < expanded)
            assertEquals(before.id, shell.fetchSemanticsNode().id)
            assertEquals(bottom, shell.fetchSemanticsNode().boundsInRoot.bottom, 1f)
        } finally { ui.mainClock.autoAdvance = true }
        ui.onAllNodes(hasTestTag("push-reason") and isEnabled()).assertCountEquals(1)
        ui.onNodeWithTag("push-reason").performClick().performTextInput("不应保存")
        fun checkClearances() {
            val bar = shell.fetchSemanticsNode().boundsInRoot
            assertTrue(ui.onNodeWithTag("add-task").fetchSemanticsNode().boundsInRoot.bottom <= bar.top)
            assertTrue(bar.bottom <= ui.onNodeWithTag("assistant-input").fetchSemanticsNode().boundsInRoot.top)
        }
        checkClearances()
        ui.onNodeWithText("取消").performClick()
        await(hasText("补充原因") and isEnabled()).assertIsDisplayed()
        ui.onNodeWithTag("push-reason").assertDoesNotExist()
        assertEquals(before.id, shell.fetchSemanticsNode().id)
        checkClearances()
        assertEquals(pushed, runBlocking { store.state() }.frames.single())
    }

    @Test fun reducedMotionPushShowsTheWholeReasonFieldWithoutWaitingForAReveal() {
        runBlocking { store.apply(PlannerCommand.EditAppearance(AppearancePatch.Replace(
            Appearance(start = Destination.WORKSPACE, reduceMotion = true))), PlannerCommand.TaskAdd(TaskInput("立即压栈"))) }
        show()
        ui.onNodeWithTag("queue-push").performClick()
        val pushed = awaitQueue().frames.single()
        val edit = await(hasText("补充原因") and isEnabled())
        ui.mainClock.autoAdvance = false
        try {
            edit.performClick()
            ui.mainClock.advanceTimeByFrame()
            ui.mainClock.advanceTimeByFrame()
            val editor = ui.onNodeWithTag("push-reason-editor")
            val immediate = editor.fetchSemanticsNode().boundsInRoot
            assertTrue(immediate.width > 0f)
            ui.mainClock.advanceTimeBy(1000)
            assertEquals(immediate, editor.fetchSemanticsNode().boundsInRoot)
        } finally { ui.mainClock.autoAdvance = true }
        ui.onNodeWithTag("push-reason").performTextInput("减少动效")
        ui.onNodeWithText("保存").performClick()
        await(hasText("已压栈 · 1")).assertIsDisplayed()
        assertEquals(pushed.copy(reason = "减少动效"), runBlocking { store.state() }.frames.single())
        ui.onNodeWithText("补充原因").assertDoesNotExist()
    }

    @Test fun editTaskInFrameThenRestoreKeepsTheEditAndTheOriginalRecord() {
        val frame = runBlocking {
            store.apply(PlannerCommand.KeepRestoredFrames(true))
            store.apply(PlannerCommand.FrameCreate("复习", listOf(TaskInput("旧标题", "旧备注", 35, steps = listOf(TaskStep("outline","列提纲"))))))
            store.state().frames.single()
        }
        val id = frame.items.single().taskId
        val edit = hasTestTag("frame-edit:$id")
        show()
        await(hasText("栈") and hasClickAction()).performClick()
        await(hasTestTag("frame:${frame.id}")).performClick()
        openFrameItem(0)
        scrollTo(edit)
        ui.onNode(edit).performClick()
        await(hasTestTag("title:0")).performTextReplacement("新标题")
        ui.onNodeWithTag("notes:0").performClick()
        await(hasTestTag("note-source")).performTextReplacement("新备注")
        ui.onNodeWithTag("note-save").performClick()
        await(hasTestTag("title:0")).assertTextContains("新标题")
        assertEquals("旧备注", runBlocking { store.state() }.frames.single().items.single().current!!.notes)
        await(hasText("保存修改") and isEnabled()).performClick()
        await(hasText("帧内任务"))
        scrollTo(hasText("新备注"))
        ui.onNodeWithText("新备注").assertIsDisplayed()
        val item = runBlocking { store.state() }.frames.single().items.single()
        assertEquals("旧标题", item.title)
        assertEquals("旧备注", item.notes)
        assertEquals(QueueTask(id, "新标题", "新备注", 35, icon = TaskIcon.TASK, steps = listOf(TaskStep("outline", "列提纲"))), item.current)
        val step = hasTestTag("step:outline")
        scrollTo(step); await(step).performClick()
        ui.waitUntil(5_000) { runBlocking { store.state() }.frames.single().items.single().current!!.steps.single().checked }
        val snapshot = hasText(ui.activity.getString(R.string.frame_saved_snapshot)) and hasClickAction()
        scrollTo(snapshot); await(snapshot).performClick()
        ui.onAllNodes(step).assertCountEquals(2)
        ui.onNode(step and hasClickAction()).assertIsOn()
        ui.onNode(step and SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick)).assert(hasStateDescription("未完成"))
        val direct = hasTestTag("task-note:$id")
        scrollTo(direct)
        ui.onNode(direct).performClick()
        await(hasTestTag("note-source")).performTextReplacement("**帧内修改**")
        ui.onNodeWithTag("note-save").performClick()
        await(hasText("帧内任务"))
        val edited = runBlocking { store.state() }.frames.single().items.single()
        assertEquals(item.copy(current = item.current!!.copy(notes = "**帧内修改**", steps = listOf(TaskStep("outline","列提纲", true)))), edited)
        val restore = hasText("全部恢复") and hasClickAction()
        ui.onNode(restore).performClick()
        val restored = awaitQueue("新标题")
        assertEquals(edited.current, restored.queue.single())
        assertEquals(edited.copy(current = null), restored.frames.single().items.single())
        await(hasTestTag("task:$id")).assertIsDisplayed().assertTextContains("新标题")
        await(hasText("栈") and isSelectable()).performClick()
        await(hasTestTag("frame:${frame.id}")).performClick()
        scrollTo(hasText("旧标题"))
        openFrameItem(0)
        scrollTo(hasText("旧备注")); ui.onNodeWithText("旧备注").assertIsDisplayed()
        ui.onNode(edit).assertDoesNotExist()
        ui.onNode(direct).assertDoesNotExist()
    }

    @Test fun missingPrivateDraftDisablesSaveInsteadOfPresentingAnEmptyReplacement() {
        val before = runBlocking {
            store.apply(PlannerCommand.TaskAdd(TaskInput("原任务", "**保持原样**")))
            store.state()
        }
        val key = NoteEditorKey(java.util.UUID.randomUUID().toString(), before.queue.single().id, revision = before.revision)
        ui.setContent {
            StackLifeTheme(Appearance()) {
                NoteEditorScreen(key, viewModel { WorkspaceViewModel(store.api) }) { error("Unexpected navigation") }
            }
        }
        await(hasText("无法在此设备上读取或保存这篇笔记草稿。")).assertIsDisplayed()
        ui.onNodeWithTag("note-source").assertDoesNotExist()
        ui.onNodeWithTag("note-save").assertIsNotEnabled()
        assertEquals(before, runBlocking { store.state() })
    }

    @Test fun creatingTaskKeepsAcceptedNoteWhileNestedChangesAreRestoredThenDiscarded() {
        val scenario = ui.activityRule.scenario
        fun attach() = scenario.onActivity { activity ->
            activity.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) }) }
        }
        fun back() = scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        attach()
        await(hasTestTag("add-task")).performClick()
        await(hasTestTag("title:0")).performTextInput("本机笔记测试")
        ui.onNodeWithTag("notes:0").performClick()
        val accepted = "## 标题\n\n**保留内容** 📝\n\n" + "已接受的本机长笔记。".repeat(12_000)
        await(hasTestTag("note-source")).performTextReplacement(accepted)
        ui.onNodeWithTag("note-save").performClick()
        await(hasTestTag("notes:0") and isEnabled()).performClick()
        val working = "未接受的子页修改\n\n" + "单独保留在草稿文件。".repeat(12_000)
        await(hasTestTag("note-source")).performTextReplacement(working)
        scenario.onActivity { activity ->
            val bundle = Bundle()
            InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(activity, bundle)
            val parcel = Parcel.obtain()
            try {
                bundle.writeToParcel(parcel, 0)
                assertTrue("Neither long source belongs in Activity state (${parcel.dataSize()} bytes)",
                    parcel.dataSize() < minOf(accepted.length, working.length))
            } finally { parcel.recycle() }
        }
        scenario.recreate()
        attach()
        await(hasTestTag("note-source")).assertTextContains("未接受的子页修改", substring = true)
        back()
        await(hasText("继续编辑")).performClick()
        ui.onNodeWithTag("note-source").assertTextContains("未接受的子页修改", substring = true)
        back()
        await(hasTestTag("note-discard")).performClick()
        await(hasTestTag("title:0")).assertTextContains("本机笔记测试")
        assertTrue(runBlocking { store.state() }.queue.isEmpty())
        await(hasText("添加到队列") and isEnabled()).performClick()
        val saved = awaitQueue("本机笔记测试").queue.single()
        assertEquals(accepted, saved.notes)
        assertEquals(TaskIcon.TASK, saved.icon)

        await(hasTestTag("add-task")).performClick()
        await(hasTestTag("notes:0")).performClick()
        await(hasTestTag("note-source")).performTextReplacement("不要创建")
        ui.onNodeWithTag("note-save").performClick()
        await(hasTestTag("title:0"))
        back()
        await(hasTestTag("add-task"))
        assertEquals(listOf("本机笔记测试"), runBlocking { store.state().queue.map { it.title } })
    }

    @Test fun directNoteRejectsAnOutdatedRevisionWithoutLosingTheEditableText() {
        val task = runBlocking {
            store.apply(PlannerCommand.TaskAdd(TaskInput("打开时的任务", "原文")))
            store.state().queue.single()
        }
        show()
        await(hasTestTag("task:${task.id}")).performClick()
        await(hasTestTag("task-note:${task.id}")).performClick()
        await(hasTestTag("note-source")).performTextReplacement("我的修改")
        runBlocking { store.apply(PlannerCommand.TaskEdit(task.id, notes = "同时保存的笔记")) }
        ui.onNodeWithTag("note-save").performClick()
        await(hasText("日程已变更", substring = true))
        ui.onNodeWithTag("note-source").assertIsEnabled().assertTextContains("我的修改")
        assertEquals(task.copy(notes = "同时保存的笔记"), runBlocking { store.state().queue.single() })
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        await(hasTestTag("note-discard")).performClick()
        await(hasTestTag("task-note:${task.id}"))
    }

    @Test fun selectedPushKeepsItsReasonTargetAcrossAnotherPushAndRecreation() {
        runBlocking { for (name in listOf("A", "B", "C")) store.apply(PlannerCommand.TaskAdd(TaskInput(name))) }
        val scenario = ui.activityRule.scenario
        fun attach() = scenario.onActivity { activity ->
            activity.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) }) }
        }
        attach()
        await(hasTestTag("nav:workspace")).performClick()
        await(hasTestTag("queue-select")).performClick()
        ui.onNodeWithTag("queue-push").assertIsNotEnabled()
        ui.onNode(hasText("C") and isToggleable()).performClick()
        ui.onNode(hasText("A") and isToggleable()).performClick()
        ui.onNodeWithTag("queue-push").performClick()
        val first = awaitQueue("B").frames.single()
        assertEquals(listOf("A", "C"), first.items.map { it.title })
        await(hasTestTag("frame:${first.id}")).assertIsDisplayed()
        await(hasText("补充原因")).performClick()
        // Nonmodal: B can be pushed while the original editor is still on screen.
        await(hasText("队列") and isSelectable()).performClick()
        await(hasTestTag("push-reason")).assertIsDisplayed()
        await(hasText("压栈") and isEnabled()).performClick()
        val second = awaitQueue().frames.single { it.id != first.id }
        await(hasTestTag("frame:${second.id}")).assertIsDisplayed()
        await(hasTestTag("push-reason")).performTextInput("接电话")
        scenario.recreate()
        attach()
        await(hasTestTag("push-reason")).assertTextContains("接电话")
        ui.onNodeWithText("保存").performClick()
        await(hasText("补充原因")).performClick() // the second push now offers its own action
        await(hasTestTag("push-reason")).performTextInput("不要保存")
        ui.onNodeWithText("取消").performClick()
        val frames = runBlocking { store.state() }.frames
        assertEquals(listOf(second, first.copy(reason = "接电话")), frames)
        await(hasText("栈") and isSelectable()).assertIsSelected()
        await(hasTestTag("frame:${second.id}")).assertTextContains("暂存的队列").performClick()
        await(hasText("暂存的队列")).assertIsDisplayed()
    }

    @Test fun failedDirectPushShowsErrorAndRetryCreatesJustOneFrame() {
        runBlocking { store.apply(PlannerCommand.TaskAdd(TaskInput("A"))) }
        val before = runBlocking { store.state() }
        val db = store.db.openHelper.writableDatabase
        db.execSQL("CREATE TRIGGER reject_push BEFORE INSERT ON frame_items BEGIN SELECT RAISE(ABORT, 'push failure'); END")
        show()
        ui.onNodeWithTag("queue-push").performClick()
        await(hasText("未能保存更改", substring = true)).assertIsDisplayed()
        ui.onNodeWithTag("push-feedback").assertDoesNotExist()
        assertEquals(before, runBlocking { store.state() })
        db.execSQL("DROP TRIGGER reject_push")
        ui.onNodeWithTag("queue-push").performClick()
        await(hasText("已压栈 · 1")).assertIsDisplayed()
        val dismissPush = SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss) and
            (hasText("已压栈 · 1") or hasAnyDescendant(hasText("已压栈 · 1")))
        await(dismissPush).performSemanticsAction(SemanticsActions.Dismiss)
        ui.waitUntil(timeoutMillis = 5_000) { ui.onAllNodesWithTag("push-feedback").fetchSemanticsNodes().isEmpty() }
        val frame = awaitQueue().frames.single()
        assertEquals("", frame.reason)
        assertEquals(listOf(before.queue.single().id), frame.items.map { it.taskId })
    }

    private fun queueControl(tag: String): SemanticsNodeInteraction {
        await(hasTestTag("queue")).performScrollToIndex(0)
        return await(hasTestTag(tag))
    }

    private fun checkQueue(title: String) {
        val match = hasText(title) and isToggleable()
        await(hasTestTag("queue")).performScrollToNode(match)
        await(match).performClick()
    }

    @Test fun queueDeleteConfirmsWholeSelectionAndUndoKeepsTheNewTail() {
        runBlocking { store.apply(*listOf("X", "Y", "Z", "W").map { PlannerCommand.TaskAdd(TaskInput(it)) }.toTypedArray()) }
        val before = runBlocking { store.state() }
        show()
        queueControl("queue-select").performClick()
        queueControl("queue-delete").assertIsNotEnabled()
        queueControl("selection-all").performClick()
        await(hasText("已选 4 项")).assertIsDisplayed()
        queueControl("selection-all").performClick()
        queueControl("queue-finish").assertIsNotEnabled()
        checkQueue("W"); checkQueue("Y")
        queueControl("queue-delete").performClick()
        await(hasText("将删除 2 项任务", substring = true)).assertIsDisplayed()
        await(hasTestTag("cancel-task-retire")).performClick()
        assertEquals(before, runBlocking { store.state() })
        queueControl("queue-delete").performClick()
        await(hasTestTag("confirm-task-retire")).performClick()
        assertEquals(before.revision + 1, awaitQueue("X", "Z").revision)
        await(hasText("已删除 2 项任务")).assertIsDisplayed()
        ui.onNodeWithTag("queue-delete").assertDoesNotExist()
        runBlocking { store.apply(PlannerCommand.TaskAdd(TaskInput("N"))) }
        await(hasTestTag("receipt-undo")).performClick()
        assertEquals(before.queue, awaitQueue("X", "Y", "Z", "W", "N").queue.take(4))
    }

    @Test fun queueFinishWarnsAboutSeriesAndRecreationAwaitsOriginalReceipt() = runBlocking {
        val today = java.time.LocalDate.now().toEpochDay()
        store.apply(PlannerCommand.TaskAdd(TaskInput("X")), PlannerCommand.TaskAdd(TaskInput("Y")),
            PlannerCommand.TaskAdd(TaskInput("Z")), PlannerCommand.TaskAdd(TaskInput("W", ref = "w")),
            PlannerCommand.SetSchedule("@w", SchedulePattern.Series(listOf(SeriesSegment(today, 600, "UTC", 30)))))
        val before = store.state()
        // Hold only the real post-commit reconciliation. Room publishes its new revision while the
        // confirmation still belongs to the in-flight ticket, including across activity recreation.
        val committed = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val api = io.github.nakanomk.stacklife.storage.RoomPlannerApi(store.db, receiptTimeoutMillis = { 60_000L }, afterCommit = {
            committed.complete(Unit); release.await()
        })
        val scenario = ui.activityRule.scenario
        fun attach() = scenario.onActivity { activity ->
            activity.setContent { StackLifeApp(viewModel { WorkspaceViewModel(api) }) }
        }
        attach(); await(hasTestTag("nav:workspace")).performClick()
        queueControl("queue-select").performClick(); checkQueue("W"); checkQueue("Y")
        queueControl("queue-finish").performClick()
        await(hasText("其中 1 个重复系列将结束", substring = true)).assertIsDisplayed()
        val confirm = hasTestTag("confirm-task-retire")
        try {
            await(confirm).performSemanticsAction(SemanticsActions.OnClick) { press -> press(); press() }
            withTimeout(8_000) { committed.await() }
            assertEquals(before.revision + 1, awaitQueue("X", "Z").revision)
            await(confirm).assertIsNotEnabled()
            scenario.recreate(); attach()
            await(confirm).assertIsNotEnabled()
        } finally { release.complete(Unit) }
        await(hasText("已完成 2 项任务")).assertIsDisplayed()
        ui.onNodeWithTag("queue-finish").assertDoesNotExist()
        assertEquals(before.revision + 1, store.state().revision)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun frameSelectionRejectsMovedMemberThenDeletesOnlyAfterExplicitReselection() {
        val before = runBlocking {
            store.apply(PlannerCommand.FrameCreate("F", listOf(TaskInput("A"), TaskInput("B"))), PlannerCommand.TaskAdd(TaskInput("X")))
            store.state()
        }
        val frame = before.frames.single(); val (a, b) = frame.items.map { it.taskId }
        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 760.dp)) then DeviceConfigurationOverride.FontScale(2f)) {
                StackLifeApp(viewModel { WorkspaceViewModel(store.api) },
                    initialDetail = io.github.nakanomk.stacklife.transitions.DetailTarget("frame", frame.id))
            }
        }
        val choose = hasText("选择") and hasClickAction()
        await(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        await(choose).performClick()
        val del = hasText("删除所选") and hasClickAction()
        val more = hasContentDescription("更多操作")
        await(more).performClick()
        await(del).assertIsNotEnabled()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        await(hasTestTag("selection-all")).performClick()
        val buttons = listOf(more, hasTestTag("selection-all"), hasText("恢复所选") and hasClickAction(),
            hasText("取消选择") and hasClickAction()).map {
            await(it).assertIsDisplayed().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        }
        for (i in buttons.indices) for (j in i + 1 until buttons.size)
            assertTrue("Selection buttons overlap at double text size", !buttons[i].overlaps(buttons[j]))
        await(more).performClick()
        await(del).performClick()
        await(hasText("将删除 2 项任务", substring = true)).assertIsDisplayed()
        runBlocking { store.apply(PlannerCommand.FrameRestore(frame.id, RestoreMode.SELECTED, listOf(b), before.revision)) }
        await(hasTestTag("confirm-task-retire")).performClick()
        ui.waitUntil(8_000) { ui.onAllNodesWithTag("confirm-task-retire").fetchSemanticsNodes().isEmpty() }
        await(hasText("已选 2 项")).assertIsDisplayed()
        val stale = hasText("B") and isToggleable()
        scrollTo(stale); await(stale).assertIsOn()
        assertEquals(listOf(a), runBlocking { store.state() }.frames.single().items.filter { it.restorable }.map { it.taskId })
        await(stale).performScrollTo().performTouchInput { click() }
        await(hasText("已选 1 项")).assertIsDisplayed()
        await(more).performClick()
        await(del).performClick()
        await(hasText("将删除 1 项任务", substring = true)).assertIsDisplayed()
        await(hasTestTag("confirm-task-retire")).performClick()
        await(hasText("已删除 1 项任务")).assertIsDisplayed()
        ui.onNode(del).assertDoesNotExist()
        val history = hasTestTag("delete-frame-history")
        scrollTo(history); await(history).assertIsDisplayed()
        val after = runBlocking { store.state() }
        assertEquals(listOf("B", "X"), after.queue.map { it.title })
        assertEquals(frame.items.map { it.copy(current = null) }, after.frames.single().items)
    }

    @Test fun referenceRowCannotDeleteItsSnapshotButLiveFrameSourceCanDeleteTask() {
        val plan = runBlocking {
            val p = store.proposal(PlannerCommand.TaskAdd(TaskInput("Live", ref = "a")), PlannerCommand.GraphCreate("G", "g"),
                PlannerCommand.GraphPatch("@g", listOf(GraphEdit.LinkExisting(GraphLink.Task("@a"), ref = "link"))),
                PlannerCommand.GraphFrame("@g", "@link", "References", ref = "history"),
                PlannerCommand.FramePush("Owned", listOf("@a"), ref = "owned"))
            assertTrue(store.api.commit(p.proposalId) is CommitResult.Applied); p
        }
        val history = plan.refs.getValue("history"); val owned = plan.refs.getValue("owned"); val a = plan.refs.getValue("a")
        ui.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) },
            initialDetail = io.github.nakanomk.stacklife.transitions.DetailTarget("frame", history)) }
        val link = hasTestTag("frame-source:0")
        await(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        openFrameItem(0)
        scrollTo(link); ui.onNodeWithTag("frame-delete:$a").assertDoesNotExist()
        await(link).performClick()
        await(hasContentDescription("更多操作")).performClick()
        await(hasText("删除任务") and hasClickAction()).performClick()
        await(hasText("栈帧保存时的清单仍会保留", substring = true)).assertIsDisplayed()
        await(hasTestTag("confirm-task-retire")).performClick()
        await(hasText("已删除 1 项任务")).assertIsDisplayed()
        scrollTo(link); await(link).assertIsDisplayed()
        val state = runBlocking { store.state() }
        assertEquals(0, state.frames.single { it.id == owned }.remaining)
        assertEquals(GraphLink.Task(a), state.frames.single { it.id == history }.items.single().link)
    }

    @Test fun frameRowDeletesOnlyItsLiveTaskAndUndoRestoresItInPlace() {
        val frame = runBlocking {
            store.apply(PlannerCommand.FrameCreate("F", listOf(TaskInput("A"), TaskInput("B"))))
            store.state().frames.single()
        }
        ui.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) },
            initialDetail = io.github.nakanomk.stacklife.transitions.DetailTarget("frame", frame.id)) }
        val b = frame.items.last().taskId
        val remove = hasTestTag("frame-delete:$b")
        await(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        openFrameItem(1)
        scrollTo(remove); await(remove).performClick()
        await(hasText("将删除 1 项任务", substring = true)).assertIsDisplayed()
        await(hasTestTag("confirm-task-retire")).performClick()
        await(hasText("已删除 1 项任务")).assertIsDisplayed()
        assertEquals(listOf(true, false), runBlocking { store.state() }.frames.single().items.map { it.restorable })
        ui.onNode(remove).assertDoesNotExist()
        await(hasTestTag("receipt-undo")).performClick()
        scrollTo(remove); await(remove).assertIsDisplayed()
        assertEquals(frame, runBlocking { store.state() }.frames.single())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun frameRowsWrapAtDoubleScaleAndOnlyTheOpenedRowShowsItsDetails() {
        val title = "核对下一阶段的现场安排与所需材料"
        val initial = runBlocking {
            store.apply(PlannerCommand.FrameCreate("交接", listOf(
                TaskInput(title, "核对设备清单", 45, steps = listOf(TaskStep("device", "核对设备", true), TaskStep("bag", "收好材料"))),
                TaskInput("通知同事", "确认出发时间"))))
            store.state()
        }
        val frame = initial.frames.single()
        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 760.dp)) then DeviceConfigurationOverride.FontScale(2f)) {
                StackLifeApp(viewModel { WorkspaceViewModel(store.api) },
                    initialDetail = io.github.nakanomk.stacklife.transitions.DetailTarget("frame", frame.id))
            }
        }
        val first = hasTestTag("frame-item:0")
        await(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        scrollTo(first)
        await(first).assertTextContains("步骤 1/2", substring = true).assert(hasStateDescription("已收起"))
        ui.onNode(hasText(title) and hasAnyAncestor(first), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(get(layouts))
                assertTrue(layouts.single().lineCount > 1)
                assertTrue(!layouts.single().hasVisualOverflow)
            }
        ui.onNodeWithTag("step:bag").assertDoesNotExist()
        ui.onNodeWithText("核对设备清单").assertDoesNotExist()
        openFrameItem(0)
        val step = hasTestTag("step:bag")
        scrollTo(step); await(step).performScrollTo().assertIsOff()
        openFrameItem(1)
        val note = hasText("确认出发时间")
        scrollTo(note); await(note).performScrollTo().assertIsDisplayed()
        scrollTo(first); await(first).assert(hasStateDescription("已收起"))
        ui.onNodeWithTag("step:bag").assertDoesNotExist()
        assertEquals(initial, runBlocking { store.state() })
    }

    private fun captureFrame(name: String, bitmap: () -> Bitmap) {
        if (InstrumentationRegistry.getArguments().getString("captureFrames") != "yes") return
        java.io.File(ui.activity.getExternalFilesDir(null), "frame-$name.png").outputStream().use {
            check(bitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun emptyStackReadsTheWallpaperEdgeAndGoesOpaqueWhenTransparencyIsReduced() {
        val empty = runBlocking { store.state() }
        val settings = mutableStateOf(Appearance(glass = true))
        val reversed = mutableStateOf(false)
        ui.setContent {
            MaterialTheme(colorScheme = lightColorScheme(surfaceContainerLow = Color.White)) {
                val layer = rememberGraphicsLayer()
                val donor = remember(layer) { PlannerBackdrop(layer, Color.White, null, null) }
                Box(Modifier.fillMaxSize()) {
                    Canvas(Modifier.matchParentSize().plannerBackdrop(donor)) {
                        drawRect(if (reversed.value) Color.Black else Color.White)
                        drawRect(if (reversed.value) Color.White else Color.Black, size = Size(size.width / 2, size.height))
                    }
                    CompositionLocalProvider(LocalWallpaperRecording provides donor, LocalCapsuleBackdrop provides donor,
                        LocalPlannerGlassAllowed provides true, LocalPlatformAppearance provides PlatformAppearance(accelerated = true),
                        LocalAppearance provides settings.value, LocalMotionEnabled provides false) {
                        WorkspaceScreen(empty, viewModel { WorkspaceViewModel(store.api) }, {}, {}, {}, noCardBounds,
                            stack = true, setStack = {}, onCreateFrame = {}, onAdd = {})
                    }
                }
            }
        }
        val list = await(hasTestTag("frames"))
        val heading = await(hasText(ui.activity.getString(R.string.ui_no_frames))).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val hint = await(hasText(ui.activity.getString(R.string.ui_no_frames_hint))).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val origin = list.fetchSemanticsNode().boundsInRoot.top
        // Sample just above the glyphs, inside the card. A transparent tint would leave the
        // black/white wallpaper edge sharp; an opaque panel would erase it altogether.
        val y = (heading.top - origin - with(ui.density) { 4.dp.toPx() }).toInt()
        fun sample(name: String) = list.captureToImage().let { image ->
            captureFrame(name) {
                val pad = with(ui.density) { 14.dp.roundToPx() }
                val top = (heading.top - origin).toInt() - pad
                val height = (hint.bottom - origin).toInt() + pad - top
                Bitmap.createBitmap(image.asAndroidBitmap(), 0, top, image.width, height)
            }
            val pixels = image.toPixelMap()
            listOf(1, 2, 3).map { pixels[image.width * it / 4, y].red }
        }
        val (dark, edge, light) = sample("empty-glass")
        assertTrue("Empty card did not read both wallpaper bands", light - dark > .35f)
        assertTrue("Empty card replayed a hard edge", edge > dark + .1f && edge < light - .1f)
        ui.runOnIdle { reversed.value = true }
        val (newLeft, _, newRight) = sample("empty-reversed")
        assertTrue("Wallpaper changed but the empty card did not", newLeft - newRight > .35f)
        for ((name, fallback) in listOf("solid" to Appearance(glass = false), "reduced" to Appearance(reduceTransparency = true))) {
            ui.runOnIdle { settings.value = fallback }
            assertEquals(listOf(1f, 1f, 1f), sample("empty-$name"))
        }
    }

    @Test fun stackDeleteRequiresTheReviewedFrameAndKeepsTasksForLiveAndEmptyFrames() {
        val original = runBlocking {
            store.apply(PlannerCommand.TaskAdd(TaskInput("约见", ref = "visit")),
                exact("@visit", java.time.OffsetDateTime.parse("2026-06-12T09:00:00+08:00"), 45),
                PlannerCommand.TaskAdd(TaskInput("记录", ref = "notes")),
                PlannerCommand.FramePush("实地调研", listOf("@visit", "@notes")),
                PlannerCommand.FrameCreate("归档", listOf(TaskInput("阶段记录", ref = "done"))),
                PlannerCommand.TaskFinish("@done"), PlannerCommand.TaskAdd(TaskInput("先处理")))
            store.state()
        }
        val live = original.frames.single { it.remaining == 2 }
        val empty = original.frames.single { it.remaining == 0 }
        val scenario = ui.activityRule.scenario
        fun attach() = scenario.onActivity { activity ->
            activity.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) }) }
        }
        attach()
        await(hasTestTag("nav:workspace")).performClick()
        await(hasText("栈") and isSelectable()).performClick()
        fun request(frame: FrameView) {
            val button = hasTestTag("delete-frame:${frame.id}")
            ui.onNodeWithTag("frames").performScrollToNode(button)
            await(button).assertContentDescriptionContains("删除栈帧：${frame.reason}").assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp).performClick()
            await(hasText("删除「${frame.reason}」？")).assertIsDisplayed()
        }
        val confirm = hasTestTag("confirm-stack-frame-delete")
        val keep = hasText("保留任务") and isSelectable()
        val remove = hasText("同时删除任务") and isSelectable()
        request(live)
        await(hasText("帧内还剩 2 项任务", substring = true)).assertIsDisplayed()
        await(keep).assertIsSelected().assertHeightIsAtLeast(48.dp)
        captureFrame("keep") { ui.onNode(isDialog()).captureToImage().asAndroidBitmap() }
        await(hasText("按原顺序移到队尾", substring = true)).assertIsDisplayed()
        await(remove).assertIsNotSelected().assertHeightIsAtLeast(48.dp).performClick()
        await(confirm).assertTextContains("删除栈帧和任务")
        captureFrame("delete") { ui.onNode(isDialog()).captureToImage().asAndroidBitmap() }
        await(hasText(ui.activity.getString(R.string.ui_cancel)) and hasClickAction()).performClick()
        assertEquals(original, runBlocking { store.state() })
        request(live)
        await(keep).assertIsSelected()
        await(remove).performClick()
        runBlocking { store.apply(PlannerCommand.TaskAdd(TaskInput("刚加入"))) }
        val changed = runBlocking { store.state() }
        scenario.recreate(); attach()
        await(hasText("删除「${live.reason}」？")).assertIsDisplayed()
        await(remove).assertIsSelected()
        await(confirm).performClick()
        ui.waitUntil(8_000) { ui.onAllNodes(confirm).fetchSemanticsNodes().isEmpty() }
        assertEquals(changed, runBlocking { store.state() })
        request(live)
        await(keep).assertIsSelected()
        await(confirm).performClick()
        val moved = awaitQueue("先处理", "刚加入", "约见", "记录")
        assertEquals(live.items.map { it.current }, moved.queue.takeLast(2))
        assertEquals(listOf(empty), moved.frames)
        request(empty)
        await(hasText("仅删除此栈帧保存的清单。")).assertIsDisplayed()
        ui.onNode(keep).assertDoesNotExist(); ui.onNode(remove).assertDoesNotExist()
        await(confirm).performClick()
        ui.waitUntil(8_000) { runBlocking { store.state() }.frames.isEmpty() }
        assertEquals(moved.queue, runBlocking { store.state() }.queue)
        await(hasText(ui.activity.getString(R.string.ui_no_frames))).assertIsDisplayed()
    }

    @Test fun deletingOwnedTasksLeavesTakenTasksAndReferenceOnlyFramesUntouched() = runBlocking {
        store.apply(PlannerCommand.TaskAdd(TaskInput("会议", ref = "meeting")),
            exact("@meeting", java.time.OffsetDateTime.parse("2026-06-12T09:00:00+08:00"), 45),
            PlannerCommand.TaskAdd(TaskInput("回电", ref = "call")),
            PlannerCommand.GraphCreate("流程", "graph"),
            PlannerCommand.GraphPatch("@graph", listOf(GraphEdit.LinkExisting(GraphLink.Task("@call"), ref = "link"))),
            PlannerCommand.GraphFrame("@graph", "@link", "仅引用"),
            PlannerCommand.FramePush("计划", listOf("@meeting", "@call"), "owned"),
            PlannerCommand.FrameRestore("@owned", RestoreMode.SELECTED, listOf("@call")))
        val before = store.state()
        val owned = before.frames.single { it.reason == "计划" }
        val reference = before.frames.single { it.reason == "仅引用" }
        val meeting = owned.items.single { it.restorable }.taskId
        show(); await(hasText("栈") and isSelectable()).performClick()
        fun request(frame: FrameView) {
            val button = hasTestTag("delete-frame:${frame.id}")
            ui.onNodeWithTag("frames").performScrollToNode(button)
            await(button).performClick()
        }
        val confirm = hasTestTag("confirm-stack-frame-delete")
        request(owned)
        await(hasText("帧内还剩 1 项任务", substring = true)).assertIsDisplayed()
        await(hasText("同时删除任务") and isSelectable()).performClick()
        await(confirm).assertTextContains("删除栈帧和任务").performSemanticsAction(SemanticsActions.OnClick) { click -> click(); click() }
        ui.waitUntil(8_000) { ui.onAllNodes(confirm).fetchSemanticsNodes().isEmpty() }
        val after = store.state()
        assertEquals(before.revision + 1, after.revision)
        assertEquals(before.queue, after.queue); assertEquals(listOf(reference), after.frames)
        assertNull((store.api.observe(PlannerQuery.Source(GraphLink.Task(meeting))).first() as SourceView).source)
        request(reference)
        await(hasText("仅删除此栈帧保存的清单。")).assertIsDisplayed()
        ui.onNode(hasText("保留任务") and isSelectable()).assertDoesNotExist()
        ui.onNode(hasText("同时删除任务") and isSelectable()).assertDoesNotExist()
        await(confirm).performClick()
        await(hasText(ui.activity.getString(R.string.ui_no_frames))).assertIsDisplayed()
        assertEquals(before.queue, store.state().queue)
    }

    @Test fun recreatingDuringSaveConsumesTheOriginalReceipt() = runBlocking {
        // Same real Activity, ViewModel owner and saved-state call site before and after recreation.
        val scenario = ui.activityRule.scenario
        fun attach() = scenario.onActivity { activity ->
            activity.setContent { StackLifeApp(viewModel { WorkspaceViewModel(store.api) }) }
        }
        attach()
        await(hasTestTag("nav:workspace")).performClick()
        await(hasContentDescription("新增任务") and hasClickAction()).performClick()
        ui.onNodeWithTag("title:0").performTextInput("只创建一次")
        val add = hasText("添加到队列")
        ui.onNode(add).assertIsDisplayed()

        // Hold the actual Room writer until the new Activity has restored the in-flight form.
        val locked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writer = launch(Dispatchers.IO) {
            store.db.withTransaction { locked.complete(Unit); release.await() }
        }
        try {
            withTimeout(5_000) { locked.await() }
            ui.onNode(add).performClick()
            ui.onNode(add).assertIsNotEnabled()
            scenario.recreate()
            attach()
            await(hasTestTag("title:0")).assertTextContains("只创建一次")
            ui.onNode(add).assertIsDisplayed().assertIsNotEnabled()
        } finally {
            release.complete(Unit)
            writer.join()
        }
        await(hasTestTag("queue")).assertIsDisplayed()
        assertEquals(listOf("只创建一次"), store.state().queue.map { it.title })
        ui.onNodeWithTag("title:0").assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun narrowQueueCardWrapsMetadataAndKeepsItsMoveHandleIndependent() {
        val title = "核对阶段安排与日期".repeat(5)
        val note = "核对报名信息后再提交"
        val id = runBlocking {
            store.apply(PlannerCommand.TaskAdd(TaskInput(title, note, 45, ref = "first")),
                exact("@first", java.time.OffsetDateTime.parse("2026-06-12T09:00:00+08:00"), 45),
                PlannerCommand.TaskAdd(TaskInput("第二项")))
            store.state().queue.first().id
        }
        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 760.dp)) then DeviceConfigurationOverride.FontScale(2f)) {
                StackLifeApp(viewModel { WorkspaceViewModel(store.api) })
            }
        }
        await(hasTestTag("nav:workspace")).performClick()
        val card = hasTestTag("task:$id")
        await(card).assertHeightIsAtLeast(48.dp)
        fun field(text: String, substring: Boolean = false) =
            ui.onNode(hasText(text, substring = substring) and hasAnyAncestor(card), useUnmergedTree = true)
        field(title).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(get(layouts))
            assertEquals(2, layouts.single().lineCount)
            assertTrue(layouts.single().isLineEllipsized(1))
        }
        val scheduled = field("已安排", substring = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val estimate = field("预计 45 分钟").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val summary = field(note).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(estimate.bottom <= scheduled.top && scheduled.bottom <= summary.top)
        ui.onNodeWithContentDescription("移动${title}，拖动排序或点按选择位置")
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performTouchInput { click() }
        await(hasText("移到队尾")).performClick()
        assertEquals(id, awaitQueue("第二项", title).queue.last().id)
    }

    @Test fun draggingAndMenuMoveTheOriginalTasks() {
        runBlocking { store.apply(PlannerCommand.TaskAdd(TaskInput("A")), PlannerCommand.TaskAdd(TaskInput("B"))) }
        val original = runBlocking { store.state().queue }
        show()
        val handle = ui.onNodeWithContentDescription("移动A，拖动排序或点按选择位置")
        val start = handle.fetchSemanticsNode().boundsInRoot.center
        val target = ui.onNodeWithTag("task:${original.last().id}").fetchSemanticsNode().boundsInRoot.center
        val root = ui.onRoot()
        fun dragPastB() {
            root.performTouchInput { down(start) }
            root.performTouchInput {
                for (i in 1..12) moveTo(Offset(start.x, start.y + (target.y - start.y + 16f) * i / 12), delayMillis = 32)
            }
        }
        dragPastB()
        root.performTouchInput { cancel() }
        assertEquals(original, runBlocking { store.state().queue })
        assertEquals(start, handle.fetchSemanticsNode().boundsInRoot.center)
        dragPastB()
        assertEquals(original, runBlocking { store.state().queue })
        root.performTouchInput { up() }
        assertEquals(original.reversed(), awaitQueue("B", "A").queue)
        ui.onNodeWithContentDescription("移动A，拖动排序或点按选择位置").performTouchInput { click() }
        ui.onNodeWithText("移到队首").performClick()
        assertEquals(original, awaitQueue("A", "B").queue)
    }
}

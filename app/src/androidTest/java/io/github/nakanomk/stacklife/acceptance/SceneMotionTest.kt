package io.github.nakanomk.stacklife.acceptance

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.nakanomk.stacklife.StackLifeApp
import io.github.nakanomk.stacklife.StackLifeTheme
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.appearance.BackgroundStore
import io.github.nakanomk.stacklife.appearance.LocalBackgroundStore
import io.github.nakanomk.stacklife.storage.RoomPlannerApi
import io.github.nakanomk.stacklife.about.HelpAboutScreen
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.planner.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class SceneMotionTest {
    private val store = WorkspaceFixture()
    private val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(store).around(ui)
    @OptIn(ExperimentalTestApi::class)
    private fun show(vararg commands: PlannerCommand, reduced: Boolean = false, fontScale: Float? = null, glass: Boolean = true,
        rtl: Boolean = false, appearance: Appearance = Appearance(start = Destination.WORKSPACE, reduceMotion = reduced, glass = glass)) {
        runBlocking {
            store.apply(PlannerCommand.EditAppearance(AppearancePatch.Replace(appearance)), *commands)
        }
        ui.setContent {
            val model = viewModel { WorkspaceViewModel(store.api) }
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LocalLayoutDirection.current) {
                if (fontScale == null) StackLifeApp(model) else
                    DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) { StackLifeApp(model) }
            }
        }
        ui.waitUntil(12_000) { ui.onAllNodesWithTag("queue").fetchSemanticsNodes().size == 1 }
    }

    private fun bounds(tag: String, painted: Boolean = false) =
        ui.onNodeWithTag(tag, useUnmergedTree = painted).fetchSemanticsNode().boundsInRoot
    private fun x(node: SemanticsNode) = ui.runOnIdle {
        assertTrue("The displaced scene must still be placed", node.layoutInfo.isPlaced && node.layoutInfo.coordinates.isAttached)
        node.layoutInfo.coordinates.localToRoot(Offset.Zero).x
    }
    private fun click(node: SemanticsNodeInteraction) {
        val action = node.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        ui.runOnUiThread { action() }
    }
    private fun withClockAndBack(body: (DirectNavigationEventInput) -> Unit) {
        val input = DirectNavigationEventInput()
        ui.runOnIdle { ui.activity.navigationEventDispatcher.addInput(input) }
        ui.mainClock.autoAdvance = false
        try { body(input) } finally {
            ui.mainClock.autoAdvance = true
            ui.runOnUiThread { ui.activity.navigationEventDispatcher.removeInput(input) }
        }
    }
    private fun event(progress: Float) = NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT, progress = progress)
    private fun start(input: DirectNavigationEventInput) {
        ui.runOnUiThread { input.backStarted(event(0f)) }
        ui.mainClock.advanceTimeBy(64)
    }
    private fun seek(input: DirectNavigationEventInput, fraction: Float) {
        ui.runOnUiThread { input.backProgressed(event(fraction)) }
        ui.mainClock.advanceTimeBy(64)
    }
    private fun complete(input: DirectNavigationEventInput) {
        ui.runOnUiThread { input.backCompleted() }
        ui.mainClock.advanceTimeBy(600)
    }

    private fun pixels(awaitFrameCommit: Boolean = !ui.mainClock.autoAdvance): PixelMap {
        if (awaitFrameCommit && android.os.Build.VERSION.SDK_INT >= 29) {
            // Match the submitted RenderNode frame to the held gesture's geometry;
            // Compose's test clock does not advance the platform render thread.
            val submitted = java.util.concurrent.CountDownLatch(1)
            ui.runOnUiThread { with(ui.activity.window.decorView) {
                viewTreeObserver.registerFrameCommitCallback { submitted.countDown() }
                invalidate()
            } }
            assertTrue("Scene frame was not submitted", submitted.await(4, java.util.concurrent.TimeUnit.SECONDS))
        }
        return ui.onRoot().captureToImage().toPixelMap()
    }
    private fun delta(a: Color, b: Color) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    /** Outside the reveal, even the *ink* of the original toolbar, rows and dock must stay
     * put. A stationary semantics tree behind a blank or translucent page is not enough. */
    private fun assertUncoveredPixels(before: PixelMap, during: PixelMap, clip: Rect) {
        val trim = (28 * ui.density.density).roundToInt() // exclude system clock / navigation bar
        val reveal = clip.inflate(2f)
        var edges = 0
        var changed = 0
        for (y in trim until before.height - trim step 3) for (x in 3 until before.width - 3 step 3) {
            if (reveal.contains(Offset(x.toFloat(), y.toFloat()))) continue
            if (delta(before[x, y], before[x + 2, y]) > .15f) edges++
            if (delta(before[x, y], during[x, y]) > .12f) changed++
        }
        assertTrue("Need real uncovered text or controls in this keyframe", edges > 15)
        assertTrue("Detail/chrome leaked or erased the original scene outside $clip: $changed changed / $edges edges",
            changed <= maxOf(8, edges / 12))
    }

    private val swipeAppearance = Appearance(start = Destination.WORKSPACE, glass = false, fullScreenSwipeBack = true)
    private fun openSettings() =
        ui.onNode(hasContentDescription(ui.activity.getString(R.string.ui_settings)) and hasClickAction()).performClick()

    // Start well inside the content, not in the system gesture inset. Leave the finger down
    // across test calls so the preview is sampled before a release could navigate anywhere.
    private fun holdPageSwipe(rtl: Boolean = false) = ui.onRoot().performTouchInput {
        val start = if (rtl) .84f else .16f
        val travel = if (rtl) -.68f else .68f
        down(percentOffset(start, .53f))
        for (step in 1..8) moveTo(percentOffset(start + travel * step / 8, .53f), delayMillis = 32)
    }

    private fun releasePageSwipe() = ui.onRoot().performTouchInput { advanceEventTime(180); up() }

    @Test fun contentSwipeIsOffByDefaultButSystemBackStillPreviewsSettings() {
        show(glass = false)
        openSettings()
        val full = bounds("route:settings")
        holdPageSwipe()
        assertEquals(full, bounds("route:settings"))
        releasePageSwipe()
        assertEquals(full, bounds("route:settings"))
        withClockAndBack { input ->
            start(input); seek(input, .65f)
            assertTrue(bounds("route:settings").width < full.width * .8f)
            complete(input)
        }
        ui.onNodeWithTag("queue").assertIsDisplayed()
    }

    @Test fun contentSwipeRevealsSettingsBeforeLiftRetracesAndPopsOnlyEnergy() {
        show(appearance = swipeAppearance)
        openSettings()
        val row = ui.onNodeWithTag("settings-energy").performScrollTo()
        val settings = pixels()
        row.performClick()
        val page = "route:energy"
        val full = bounds(page)
        holdPageSwipe()
        val held = bounds(page)
        assertTrue("Energy must move while the finger is held", held.height < full.height * .6f)
        assertUncoveredPixels(settings, pixels(awaitFrameCommit = true), held)
        ui.onRoot().performTouchInput { moveTo(percentOffset(.25f, .53f), delayMillis = 160) }
        assertTrue("Reversing the same finger must reopen the live page", bounds(page).height > held.height + full.height * .35f)
        releasePageSwipe()
        assertEquals(full, bounds(page))
        holdPageSwipe(); releasePageSwipe()
        ui.onNodeWithTag(page).assertDoesNotExist()
        ui.onNodeWithTag("settings-energy").assertIsDisplayed() // Not the workspace two levels down.
    }

    @Test fun rtlContentSwipeReturnsOnlyWhenTravellingToTheLeft() {
        show(rtl = true, appearance = swipeAppearance)
        openSettings()
        val full = bounds("route:settings")
        holdPageSwipe()
        assertEquals(full, bounds("route:settings"))
        releasePageSwipe()
        holdPageSwipe(rtl = true)
        assertTrue(bounds("route:settings").width < full.width * .8f)
        releasePageSwipe()
        ui.onNodeWithTag("route:settings").assertDoesNotExist()
        ui.onNodeWithTag("queue").assertIsDisplayed()
    }

    @Test fun contentSwipeCannotPopAboutBehindItsHelpPane() {
        show(appearance = swipeAppearance)
        openSettings()
        ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("route:settings")))
            .performScrollToNode(hasTestTag("settings-about"))
        click(ui.onNodeWithTag("settings-about"))
        val aboutList = ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("pane:HOME")),
            useUnmergedTree = true)
        aboutList.performScrollToNode(hasTestTag("about-help"))
        click(ui.onNodeWithTag("about-help"))
        val pane = bounds("pane:HELP", painted = true)
        val route = bounds("route:about")
        holdPageSwipe()
        assertEquals(pane, bounds("pane:HELP", painted = true))
        assertEquals(route, bounds("route:about"))
        releasePageSwipe()
        val helpPane = hasAnyAncestor(hasTestTag("pane:HELP"))
        ui.onNode(helpPane and hasScrollToIndexAction(), useUnmergedTree = true)
            .performScrollToNode(hasTestTag("open-guidance"))
        ui.onNodeWithTag("open-guidance").assertIsDisplayed()
        ui.onNode(helpPane and hasContentDescription(ui.activity.getString(R.string.ui_back)) and hasClickAction()).performClick()
        ui.onNodeWithTag("about-help").assertIsDisplayed()
        holdPageSwipe(); releasePageSwipe()
        ui.onNodeWithTag("route:about").assertDoesNotExist()
        ui.onNodeWithTag("settings-about").assertIsDisplayed()
    }

    private fun keepFrame(name: String, pixels: PixelMap) {
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("captureMotion") != "yes") return
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = android.graphics.Bitmap.createBitmap(pixels.buffer, pixels.bufferOffset, pixels.stride,
            pixels.width, pixels.height, android.graphics.Bitmap.Config.ARGB_8888)
        try { java.io.File(context.getExternalFilesDir(null), "repair-$name.png").outputStream().use {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        } } finally { bitmap.recycle() }
    }

    /** Compare the row's ink *and* the paper between glyphs. A solid landing tile has
     * the right bounds and background color but erases these edges until disposal. */
    private fun assertLivePatch(before: PixelMap, now: PixelMap, region: Rect) {
        val r = region.deflate(3f)
        var edges = 0
        var different = 0
        for (y in r.top.toInt() until r.bottom.toInt() step 2) for (x in r.left.toInt() until r.right.toInt() step 2) {
            if (delta(before[x, y], before[x + 2, y]) > .15f) edges++
            if (delta(before[x, y], now[x, y]) > .16f) different++
        }
        assertTrue("Expected visible text/controls in $region", edges > 15)
        assertTrue("Landing obscured or displaced the source at $region: $different changed / $edges edges",
            different <= maxOf(8, edges / 10))
    }

    /** Read actual strokes at the new top-left and uniform width scale. An aperture
     * exposing the stationary launcher (or a correctly sized solid tile) cannot pass. */
    private fun assertFlyingPatch(before: PixelMap, now: PixelMap, row: Rect, aperture: Rect, inkRegion: Rect = row) {
        val scale = aperture.width / row.width
        val safe = aperture.deflate(3f)
        var strokes = 0
        var matched = 0
        for (y in inkRegion.top.toInt() + 4 until inkRegion.bottom.toInt() - 4 step 2)
            for (x in inkRegion.left.toInt() + 4 until inkRegion.right.toInt() - 7 step 2) {
                val a = before[x, y]
                val b = before[x + 3, y]
                if (delta(a, b) < .35f) continue
                val px = (aperture.left + (x + .5f - row.left) * scale).toInt()
                val py = (aperture.top + (y + .5f - row.top) * scale).toInt()
                val qx = (aperture.left + (x + 3.5f - row.left) * scale).toInt()
                if (!safe.contains(Offset(px.toFloat(), py.toFloat())) || !safe.contains(Offset(qx.toFloat(), py.toFloat()))) continue
                strokes++
                if ((-1..1).any { dy -> (-1..1).any { dx ->
                        delta(a, now[px + dx, py + dy]) < .24f && delta(b, now[qx + dx, py + dy]) < .24f
                    } }) matched++
            }
        assertTrue("No source strokes in the flying tile $row → $aperture: $matched/$strokes",
            strokes >= 12 && matched >= strokes * .70f)
    }

    private data class EdgeShot(val frame: Rect, val pixels: PixelMap)

    private fun edgeShot(tag: String, full: Rect, progress: Float): EdgeShot {
        val actual = windowRect(ui.onNodeWithTag(tag, useUnmergedTree = true))
        val dx = full.width * progress
        assertEquals("Back must follow the end edge, not a replacement", full.left + dx, actual.left, 2f)
        assertEquals("Do not shrink the clipped-away part", full.right + dx, actual.right, 2f)
        assertEquals(full.top, actual.top, 1f)
        assertEquals(full.bottom, actual.bottom, 1f)
        return EdgeShot(actual, pixels())
    }

    /** Check ink that differs from the *actual* newly uncovered parent. Comparing only
     * backgrounds (or testing bounds alone) would also pass a two-page crossfade. */
    private fun assertOpaqueEdge(full: Rect, front: PixelMap, parent: PixelMap, shot: EdgeShot) {
        assertUncoveredPixels(parent, shot.pixels, shot.frame)
        val dx = (shot.frame.left - full.left).roundToInt()
        keepFrame("orphan-$dx-front", front)
        keepFrame("orphan-$dx-parent", parent)
        keepFrame("orphan-$dx-moving", shot.pixels)
        val trim = (32 * ui.density.density).roundToInt()
        val paper = front[full.right.toInt().coerceAtMost(front.width) - 4, (full.top + .6f * full.height).roundToInt()]
        var distinct = 0
        var unchanged = 0
        var coveredEdges = 0
        var hiddenEdges = 0
        for (y in maxOf(trim, full.top.toInt() + 2) until minOf(front.height - trim, full.bottom.toInt() - 2) step 2) {
            for (x in full.left.toInt() + 2 until minOf(full.right.toInt(), front.width - dx) - 3 step 2) {
                val a = front[x, y]
                val b = front[x + 2, y]
                val movedA = shot.pixels[x + dx, y]
                val movedB = shot.pixels[x + dx + 2, y]
                val parentA = parent[x + dx, y]
                val parentB = parent[x + dx + 2, y]
                if (delta(a, b) < .04f && delta(parentA, parentB) >= .30f &&
                    maxOf(delta(a, parentA), delta(b, parentB)) >= .30f) {
                    coveredEdges++
                    if (delta(movedA, movedB) < .12f) hiddenEdges++
                }
                if (delta(a, b) < .30f) continue
                // The wallpaper under the translated glyph legitimately changes with its
                // screen position. Compare the stroke itself to the same stroke when settled.
                val first = delta(a, paper) >= delta(b, paper)
                val ink = if (first) a else b
                if (delta(ink, if (first) parentA else parentB) < .30f) continue
                distinct++
                if (delta(ink, if (first) movedA else movedB) < .09f) unchanged++
            }
        }
        assertTrue("Moving front-page ink must remain opaque ($unchanged/$distinct)", distinct > 30 && unchanged >= distinct * .95f)
        assertTrue("Parent strokes must not show through the moving page ($hiddenEdges/$coveredEdges)",
            coveredEdges > 30 && hiddenEdges >= coveredEdges * .95f)
    }

    private fun title(key: String) =
        ui.onNodeWithTag("detail-title/$key", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun backHit() = ui.onNode(hasContentDescription("返回") and hasClickAction()).fetchSemanticsNode().boundsInRoot
    private data class DetailFrame(val box: Rect, val title: Rect, val pixels: PixelMap, val headerEnd: Float, val dockStart: Float)
    private fun frame(key: String): DetailFrame {
        val inside = hasAnyAncestor(hasTestTag("detail:$key"))
        val back = ui.onNode(inside and hasContentDescription("返回") and hasClickAction())
        val firstAction = if (key.startsWith("task:")) hasText("完成任务") and hasClickAction() else hasTestTag("assistant-input")
        return DetailFrame(bounds("detail:$key"), title(key), pixels(),
            windowRect(back).bottom, windowRect(ui.onNode(inside and firstAction)).top)
    }

    private fun windowRect(node: SemanticsNodeInteraction): Rect {
        val c = node.fetchSemanticsNode().layoutInfo.coordinates
        return ui.runOnIdle { Rect(c.localToRoot(Offset.Zero), c.localToRoot(Offset(c.size.width.toFloat(), c.size.height.toFloat()))) }
    }

    /** Compare actual title ink at *both ends*, and actual blank paper around it, against
     * the settled page at the measured title scale. Catches truncated glyphs and second
     * copies of row text/drag handles shining through the moving surface. */
    private fun assertDetailInk(open: DetailFrame, moving: DetailFrame) {
        assertTrue("Title ${moving.title} must be visible inside the moving window ${moving.box}", moving.title.width > 0 && moving.title.height > 0)
        val paper = open.pixels[open.box.right.toInt() - 3, open.box.center.y.toInt()]
        fun titleInk(f: DetailFrame, half: Int): Float {
            var dark = 0
            var total = 0
            val x0 = (f.title.left + half * f.title.width / 2).roundToInt()
            val x1 = (f.title.left + (half + 1) * f.title.width / 2).roundToInt()
            for (y in f.title.top.roundToInt() until f.title.bottom.roundToInt())
                for (x in x0 until x1) {
                    total++
                    if (delta(f.pixels[x, y], paper) > .35f) dark++
                }
            return dark.toFloat() / total.coerceAtLeast(1)
        }
        for (half in 0..1) {
            val ink = titleInk(open, half)
            assertTrue("Reference title has no ink in half $half", ink > .02f)
            assertTrue("Missing or ghosted title ink in half $half at ${moving.box}",
                titleInk(moving, half) in ink * .60f..ink * 1.55f)
        }

        val scale = moving.title.width / open.title.width
        var tested = 0
        var foreignInk = 0
        var firstInkY = Int.MAX_VALUE
        var lastInkY = -1
        val inset = 5
        for (y in moving.box.top.toInt() + inset until moving.box.bottom.toInt() - inset step 3)
            for (x in moving.box.left.toInt() + inset until moving.box.right.toInt() - inset step 3) {
                val ox = ((x - moving.title.left) / scale + open.title.left).roundToInt()
                val oy = ((y - moving.title.top) / scale + open.title.top).roundToInt()
                // Only sample definite background, not glyph edges at fractional scale.
                if (oy < open.title.top || oy > open.box.center.y || ox !in inset until open.pixels.width - inset) continue
                if (delta(open.pixels[ox, oy], paper) > .05f) continue
                tested++
                val pixel = moving.pixels[x, y]
                if (delta(pixel, paper) <= .22f) continue
                // Fixed controls reveal their exact settled pixels instead of following the body.
                if ((y <= open.headerEnd || y >= open.dockStart) && delta(pixel, open.pixels[x, y]) < .12f) continue
                if ((-inset..inset step inset).all { dy -> (-inset..inset step inset).all { dx ->
                        delta(open.pixels[ox + dx, oy + dy], paper) <= .05f
                    } }) {
                    foreignInk++
                    firstInkY = minOf(firstInkY, y)
                    lastInkY = maxOf(lastInkY, y)
                }
            }
        assertTrue("Need blank paper within the animated detail", tested > 30)
        assertTrue("Extra ink on detail: $foreignInk/$tested at y=$firstInkY..$lastInkY, title=${moving.title}, window=${moving.box}",
            foreignInk <= maxOf(6, tested / 350))
    }

    private fun between(origin: Rect, box: Rect, page: Rect) {
        assertTrue("Width must interpolate: $origin / $box / $page",
            box.width > origin.width + 1f && box.width < page.width - 1f)
        assertTrue("Height must interpolate: $origin / $box / $page",
            box.height > origin.height + 2f && box.height < page.height - 2f)
        // All four edges use the same bounds transform, from this particular origin.
        val t = (box.height - origin.height) / (page.height - origin.height)
        assertEquals("Top must interpolate from the actual launcher: $origin / $box / $page", origin.top + (page.top - origin.top) * t, box.top, 3f)
        assertEquals(origin.left + (page.left - origin.left) * t, box.left, 3f)
    }

    private fun checkCardTrip(key: String, input: DirectNavigationEventInput) {
        val row = bounds(key)
        val startTitle = windowRect(ui.onNodeWithTag("row-title/$key", useUnmergedTree = true)).topLeft
        fun placedTitle() = windowRect(ui.onNodeWithTag("detail-title/$key", useUnmergedTree = true)).topLeft
        val before = pixels()
        val detail = "detail:$key"
        fun measuredPage() = ui.onNodeWithTag(detail).fetchSemanticsNode().size
        click(ui.onNodeWithTag(key))
        // First click: before destination ink participates the row *itself* must already
        // have lifted into the moving shell, with all other visible items intact.
        val rootHeight = ui.onRoot().fetchSemanticsNode().size.height
        ui.waitUntil(5_000) {
            ui.mainClock.advanceTimeByFrame()
            val window = ui.onAllNodesWithTag(detail).fetchSemanticsNodes().singleOrNull()?.boundsInRoot
            window != null && window.height in
                (row.height + .04f * (rootHeight - row.height))..(row.height + .22f * (rootHeight - row.height))
        }
        val firstCover = pixels()
        val lifted = bounds(detail)
        assertFlyingPatch(before, firstCover, row, lifted)
        assertUncoveredPixels(before, firstCover, lifted)
        keepFrame("shared-${key.substringBefore(':')}-lift", firstCover)
        ui.waitUntil(5_000) {
            ui.mainClock.advanceTimeByFrame()
            val window = ui.onAllNodesWithTag(detail).fetchSemanticsNodes().singleOrNull()?.boundsInRoot
            window != null && window.height >= row.height + .52f * (rootHeight - row.height)
        }
        val middle = frame(key)
        val pushTitle = placedTitle()
        val pushSize = measuredPage()
        ui.mainClock.advanceTimeBy(600)
        val open = frame(key)
        val restingTitle = placedTitle()
        val restingSize = measuredPage()
        fun checkTitlePath(box: Rect, placed: Offset) {
            val fraction = (box.height - row.height) / (open.box.height - row.height)
            val expected = androidx.compose.ui.geometry.lerp(startTitle, restingTitle, fraction)
            assertEquals("The title and aperture must share one x path", expected.x, placed.x, 3f)
            assertEquals("The title and aperture must share one y path", expected.y, placed.y, 3f)
        }
        assertEquals("Opening changes the painted aperture, not the measured page", restingSize, pushSize)
        checkTitlePath(middle.box, pushTitle)
        ui.onNodeWithTag(key).assertDoesNotExist() // The covered row is not an accessible action.
        between(row, middle.box, open.box)
        assertUncoveredPixels(before, middle.pixels, middle.box)
        assertDetailInk(open, middle)

        start(input); seek(input, .35f)
        val nearDetail = bounds(detail)
        between(row, nearDetail, open.box)
        assertEquals("Seeking must retain the resting page constraints", restingSize, measuredPage())
        checkTitlePath(nearDetail, placedTitle())
        assertEquals("Holding Back at 35% must track the finger, not the automatic playback curve",
            open.box.height + (row.height - open.box.height) * .35f, nearDetail.height, 3f)
        seek(input, .70f)
        val nearCard = frame(key)
        keepFrame("shared-${key.substringBefore(':')}-back70", nearCard.pixels)
        between(row, nearCard.box, open.box)
        assertUncoveredPixels(before, nearCard.pixels, nearCard.box)
        assertFlyingPatch(before, nearCard.pixels, row, nearCard.box)
        assertTrue("More back progress must contract the same surface", nearCard.box.height < nearDetail.height - 2f)
        seek(input, .30f)
        checkTitlePath(bounds(detail), placedTitle())
        assertTrue("Dragging the finger back must expand the surface again", bounds(detail).height > nearCard.box.height + 2f)
        assertEquals("Reversing Back must seek the same geometry immediately",
            open.box.height + (row.height - open.box.height) * .30f, bounds(detail).height, 3f)
        ui.runOnUiThread { input.backCancelled() }
        ui.mainClock.advanceTimeBy(600)
        assertEquals("Cancel must keep the original detail fully open", open.box, bounds(detail))
        assertUncoveredPixels(open.pixels, pixels(), Rect.Zero)
        start(input); seek(input, .55f); complete(input)
        assertEquals("Return must restore this ID at its old scroll position", row, bounds(key))
        ui.onNodeWithTag(detail).assertDoesNotExist()
    }

    @Test fun firstTaskPushAndReversiblePredictivePopUseTheScrolledRow() {
        show(*(1..18).map { PlannerCommand.TaskAdd(TaskInput("步骤 $it")) }.toTypedArray())
        val queue = runBlocking { store.state().queue }
        ui.onNodeWithTag("queue").performScrollToIndex(7)
        val originalList = ui.onNodeWithTag("queue").fetchSemanticsNode().id
        withClockAndBack { checkCardTrip("task:${queue[7].id}", it) }
        assertEquals("Back must return the very same live list, not rebuild it at the saved index",
            originalList, ui.onNodeWithTag("queue").fetchSemanticsNode().id)
        assertEquals(queue, runBlocking { store.state().queue })
    }

    @Test fun toolbarBackKeepsRealTaskAndNeighborsPlacedAndPaintedThroughDisposal() {
        show(*(1..3).map { PlannerCommand.TaskAdd(TaskInput("交接步骤 $it", minutes = 21 + it)) }.toTypedArray())
        val keys = runBlocking { store.state().queue.map { "task:${it.id}" } }
        val original = keys.map(::bounds)
        val before = pixels()
        val key = keys[1]
        val tag = "detail:$key"
        ui.onNodeWithTag(key).performClick()
        val full = bounds(tag)
        withClockAndBack {
            click(ui.onNode(hasContentDescription("返回") and hasClickAction()))
            ui.mainClock.advanceTimeBy(192)
            val lastFrames = ArrayDeque<Pair<Rect, PixelMap>>(2)
            var disposedFrames = 0
            var sampled = 0
            while (disposedFrames < 2 && sampled++ < 64) {
                ui.mainClock.advanceTimeByFrame()
                val moving = ui.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                val shot = pixels()
                for (i in keys.indices) assertEquals("The list must reserve the real row, not the moving detail", original[i], bounds(keys[i], painted = true))
                if (moving == null || moving == full) {
                    // A released shared node can report full layout bounds for one frame
                    // before disposal. It must not actually paint any of that rectangle.
                    assertUncoveredPixels(before, shot, Rect.Zero)
                    for (row in original) assertLivePatch(before, shot, row)
                    if (moving == null) disposedFrames++
                } else {
                    assertUncoveredPixels(before, shot, moving)
                    if (lastFrames.size == 2) lastFrames.removeFirst()
                    lastFrames.addLast(moving to shot)
                }
            }
            assertEquals("Need the last two frames before the detail is removed", 2, lastFrames.size)
            keepFrame("entity-source", before)
            for ((i, sample) in lastFrames.withIndex()) keepFrame("entity-landing-$i", sample.second)
            for ((window, shot) in lastFrames) {
                assertFlyingPatch(before, shot, original[1], window)
                for (i in listOf(0, 2)) if (!window.overlaps(original[i])) assertLivePatch(before, shot, original[i])
            }
            assertTrue("Need frames on the other side of detail disposal", disposedFrames >= 2)
        }
    }

    @Test fun chromeIsRevealedInItsOwnSlotNeverCarriedUnderTheRootToolbar() {
        show(PlannerCommand.TaskAdd(TaskInput("报告提纲")), PlannerCommand.TaskAdd(TaskInput("取资料")))
        val key = "task:${runBlocking { store.state().queue.first().id }}"
        val source = bounds(key)
        val rootHeader = bounds("root-toolbar")
        val rootPixels = pixels()
        val inside = hasAnyAncestor(hasTestTag("detail:$key"))
        val heading = ui.onNode(hasText("任务详情") and inside, useUnmergedTree = true)
        val assistant = ui.onNode(hasTestTag("assistant-input") and inside, useUnmergedTree = true)
        withClockAndBack { input ->
            click(ui.onNodeWithTag(key))
            ui.mainClock.advanceTimeBy(144)
            val push = frame(key)
            val pushHeading = windowRect(heading)
            val pushDock = windowRect(assistant)
            ui.mainClock.advanceTimeBy(600)
            val open = frame(key)
            val finalHeading = windowRect(heading)
            val finalDock = windowRect(assistant)
            val paper = open.pixels[open.box.right.toInt() - 3, open.box.center.y.toInt()]
            // PageTitle centers its text in a weighted row. Use the glyphs, not that
            // row's layout width; the left side legitimately contains moving task text.
            var glyphLeft = finalHeading.right.toInt()
            var glyphRight = finalHeading.left.toInt()
            for (y in finalHeading.top.toInt() until finalHeading.bottom.toInt())
                for (x in finalHeading.left.toInt() until finalHeading.right.toInt())
                    if (delta(open.pixels[x, y], paper) > .40f) {
                        glyphLeft = minOf(glyphLeft, x)
                        glyphRight = maxOf(glyphRight, x)
                    }
            assertTrue("Need actual settled heading glyphs", glyphRight - glyphLeft > 30)
            val headerBand = Rect(minOf(rootHeader.left, finalHeading.left), minOf(rootHeader.top, finalHeading.top),
                maxOf(rootHeader.right, finalHeading.right), maxOf(rootHeader.bottom, finalHeading.bottom))
            var rootGlyphs = 0
            var detailGlyphs = 0
            var checkedBlank = 0
            fun check(f: DetailFrame, header: Rect, dock: Rect, detailAlpha: Float) {
                fun assertFixed(label: String, fixed: Rect, now: Rect) {
                    assertEquals(label, fixed.left, now.left, 1f); assertEquals(label, fixed.top, now.top, 1f)
                    assertEquals(label, fixed.right, now.right, 1f); assertEquals(label, fixed.bottom, now.bottom, 1f)
                }
                assertFixed("Detail header must not travel below the root header", finalHeading, header)
                assertFixed("Detail composer must replace the dock in place", finalDock, dock)
                val visible = f.box.deflate(3f)
                val excluded = f.box.inflate(3f)
                val zoom = f.box.width / source.width
                fun handedOff(x: Int, y: Int, destination: Color): Color {
                    if (detailAlpha >= 1f) return destination
                    val sx = (source.left + (x - f.box.left) / zoom).toInt()
                    val sy = (source.top + (y - f.box.top) / zoom).toInt()
                    val cover = if (sx >= source.left && sx < source.right && sy >= source.top && sy < source.bottom)
                        rootPixels[sx, sy] else paper
                    return destination.copy(alpha = detailAlpha).compositeOver(cover)
                }
                var expected = 0
                var wrong = 0
                for (y in headerBand.top.toInt() until headerBand.bottom.toInt() step 2)
                    for (x in headerBand.left.toInt() until headerBand.right.toInt() step 2) {
                        val p = Offset(x.toFloat(), y.toFloat())
                        val ink = when {
                            visible.contains(p) && finalHeading.contains(p) && delta(open.pixels[x, y], paper) > .40f ->
                                handedOff(x, y, open.pixels[x, y]).also { detailGlyphs++ }
                            !excluded.contains(p) && rootHeader.contains(p) && delta(rootPixels[x, y], paper) > .40f ->
                                rootPixels[x, y].also { rootGlyphs++ }
                            else -> continue
                        }
                        expected++
                        // The glass compositor can resample an edge within one physical pixel.
                        if ((-1..1).all { dy -> (-1..1).all { dx -> delta(f.pixels[x + dx, y + dy], ink) > .15f } }) wrong++
                    }
                assertTrue("Wrong toolbar visible in ${f.box}: $wrong/$expected glyph samples",
                    wrong <= maxOf(2, expected / 15))
                // Where there is no settled destination ink the only allowed ink is
                // from the real, uniformly scaled flying tile, not a second header.
                val y0 = maxOf(visible.top, finalHeading.bottom + 4f).toInt()
                val y1 = minOf(visible.bottom, open.box.center.y).toInt()
                val x0 = maxOf(visible.left.toInt(), glyphLeft)
                val x1 = minOf(visible.right.toInt(), glyphRight + 1)
                var probes = 0
                var ghosts = 0
                for (y in y0 until y1 step 3) for (x in x0 until x1 step 3) {
                    if (delta(open.pixels[x, y], paper) > .05f) continue
                    probes++
                    val expectedPaper = handedOff(x, y, paper)
                    if (delta(f.pixels[x, y], expectedPaper) > .28f) ghosts++
                }
                checkedBlank += probes
                assertTrue("Displaced heading ink under the fixed toolbar: $ghosts/$probes", ghosts <= maxOf(2, probes / 700))
            }
            val openAtPush = (push.box.height - source.height) / (open.box.height - source.height)
            fun handoff(u: Float): Float = u.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
            check(push, pushHeading, pushDock, handoff((openAtPush - .22f) / .28f))
            start(input)
            for (progress in listOf(.12f, .30f, .45f, .56f, .68f)) {
                seek(input, progress)
                check(frame(key), windowRect(heading), windowRect(assistant), handoff((1f - progress - .45f) / .30f))
            }
            assertTrue("Need glyphs from both visible toolbars and blank paper between them: $rootGlyphs/$detailGlyphs/$checkedBlank",
                rootGlyphs > 40 && detailGlyphs > 40 && checkedBlank > 200)
            complete(input)
        }
    }

    @Test fun backUsesTheNewLocationOfTheSameTaskAfterReorder() = checkReorderedLanding(glass = true)
    @Test fun solidCardReturnsToTheMovedTask() = checkReorderedLanding(glass = false)

    private fun checkReorderedLanding(glass: Boolean) {
        show(*(1..3).map { PlannerCommand.TaskAdd(TaskInput("步骤 $it")) }.toTypedArray(), glass = glass)
        val (a, b, c) = runBlocking { store.state().queue }
        val key = "task:${b.id}"
        val old = bounds(key)
        ui.onNodeWithTag(key).performClick()
        runBlocking { store.apply(PlannerCommand.QueueOrder(listOf(c.id, a.id, b.id))) }
        ui.waitUntil(12_000) { ui.onAllNodesWithText("队列第 3 项").fetchSemanticsNodes().size == 1 }
        val page = bounds("detail:$key")
        withClockAndBack { input ->
            start(input); seek(input, .65f)
            val middle = bounds("detail:$key")
            complete(input)
            val reordered = bounds(key)
            assertTrue("The source really moved", reordered.top > old.top + 2f)
            between(reordered, middle, page)
        }
    }

    @Test fun partiallyCoveredRowIsNeverUsedAsAFullCardOrigin() {
        show(*(1..18).map { PlannerCommand.TaskAdd(TaskInput("步骤 $it")) }.toTypedArray())
        val key = "task:${runBlocking { store.state().queue[5].id }}"
        val list = ui.onNodeWithTag("queue")
        list.performScrollToIndex(6) // list header is item zero
        val aligned = bounds(key)
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, aligned.height / 2) }
        assertTrue("The row must now straddle the top clearance", bounds(key).top < aligned.top - 2f)
        withClockAndBack { input ->
            click(ui.onNodeWithTag(key)); ui.mainClock.advanceTimeBy(128)
            val first = windowRect(ui.onNodeWithTag("detail:$key"))
            ui.mainClock.advanceTimeBy(600)
            val full = windowRect(ui.onNodeWithTag("detail:$key"))
            assertEquals("A half-obscured row must not supply vertical geometry", full.top, first.top, 1f)
            assertEquals(full.bottom, first.bottom, 1f)
            assertEquals("Do not expand from the hidden part of a row", full.width, first.width, 1f)
            val front = pixels()
            start(input); seek(input, .55f)
            val half = edgeShot("detail:$key", full, .55f)
            seek(input, .25f)
            val reversed = edgeShot("detail:$key", full, .25f)
            complete(input)
            val parent = pixels()
            assertOpaqueEdge(full, front, parent, half)
            assertOpaqueEdge(full, front, parent, reversed)
        }
    }

    @Test fun heldAndReversedBackNeverMovesLargeTypeTitleAcrossBackButton() {
        show(PlannerCommand.TaskAdd(TaskInput("A - Outline")), fontScale = 2f)
        val key = "task:${runBlocking { store.state().queue.single().id }}"
        val source = bounds(key)
        val before = pixels()
        ui.onNodeWithTag(key).performClick()
        val open = frame(key)
        withClockAndBack { input ->
            start(input)
            for (progress in listOf(.12f, .20f, .30f, .50f, .80f, .98f, .50f, .12f)) {
                seek(input, progress)
                val moving = frame(key)
                val rowTitle = windowRect(ui.onNodeWithTag("row-title/$key", useUnmergedTree = true))
                val paintedTitle = if (progress < .4f) moving.title else {
                    val scale = moving.box.width / source.width
                    Rect(moving.box.topLeft + (rowTitle.topLeft - source.topLeft) * scale,
                        moving.box.topLeft + (rowTitle.bottomRight - source.topLeft) * scale)
                }
                assertTrue("The visible title must stay inside the moving surface at $progress",
                    moving.box.inflate(1f).contains(paintedTitle.center))
                if (progress < .4f) assertFalse("The Back control must not cover the detail title", paintedTitle.overlaps(backHit()))
                keepFrame("large-back-${(progress * 100).roundToInt()}", moving.pixels)
                assertUncoveredPixels(before, moving.pixels, moving.box)
                if (progress <= .12f) assertDetailInk(open, moving)
                if (progress >= .50f) assertFlyingPatch(before, moving.pixels, source, moving.box)
            }
            ui.runOnUiThread { input.backCancelled() }
            ui.mainClock.advanceTimeBy(600)
            assertEquals(open.title, title(key))
        }
    }

    @Test fun stackPagesAdjoinUnderFixedToolsAndFrameExpandsFromItsOwnRow() {
        show(PlannerCommand.FrameCreate("开会", listOf(TaskInput("待办"))))
        val id = runBlocking { store.state().frames.single().id }
        val queue = ui.onNodeWithTag("queue").fetchSemanticsNode()
        val origin = x(queue)
        val dock = bounds("navigation-capsule")
        val composer = bounds("assistant-input")
        withClockAndBack { input ->
            click(ui.onNode(hasText("栈") and hasClickAction()))
            ui.mainClock.advanceTimeBy(128)
            val outgoing = x(queue)
            val incoming = x(ui.onNodeWithTag("frames").fetchSemanticsNode())
            assertTrue(outgoing < origin - 1f && incoming > origin + 1f)
            assertEquals("Neither an empty page nor overlapping lists", queue.size.width.toFloat(), incoming - outgoing, 2f)
            assertEquals(dock, bounds("navigation-capsule")); assertEquals(composer, bounds("assistant-input"))
            ui.mainClock.advanceTimeBy(600)
            checkCardTrip("frame:$id", input)
        }
    }

    private fun tracePlacement(value: () -> Float?): List<Pair<Long, Float>> = buildList {
        repeat(60) {
            ui.mainClock.advanceTimeByFrame()
            value()?.let { add(ui.mainClock.currentTime to it) }
        }
    }

    private fun checkSharedOpening(samples: List<Pair<Long, Float>>, start: Float, end: Float) {
        // For BiliPai's from-rest critically damped spring: x=1−(1+ωt)exp(−ωt).
        // Use differences in crossing times, independent of first placement or frame rate.
        val omega = kotlin.math.sqrt(310.0)
        fun time(distance: Double) = (0..800).first {
            val z = omega * it / 1000
            1 - (1 + z) * kotlin.math.exp(-z) >= distance
        }
        val travel = samples.map { (t, y) -> t to (y - start) / (end - start) }
        fun crossing(distance: Float) = travel.zipWithNext().firstNotNullOf { (a, b) ->
            if (a.second <= distance && b.second > distance)
                a.first + (b.first - a.first) * ((distance - a.second) / (b.second - a.second)).toDouble() else null
        }
        for (fraction in listOf(.65f, .95f)) assertEquals("Android shared opening spring: $travel",
            (time(fraction.toDouble()) - time(.30)).toDouble(), crossing(fraction) - crossing(.30f), 24.0)
    }

    private fun checkSpringSettle(samples: List<Pair<Long, Float>>, start: Float, end: Float) {
        val travel = samples.map { (time, position) -> time to (position - start) / (end - start) }
        fun crossing(distance: Float) = travel.zipWithNext().firstNotNullOfOrNull { (a, b) ->
            if (a.second <= distance && b.second > distance)
                a.first + (b.first - a.first) * ((distance - a.second) / (b.second - a.second)).toDouble()
            else null
        } ?: error("No intermediate frame at $distance in $travel")
        // An interrupted gesture can transfer velocity; its return still decelerates into the target.
        val early = crossing(.50f) - crossing(.30f)
        val late = crossing(.94f) - crossing(.74f)
        assertTrue("The real bounds must ease into their landing: $travel", early > 0 && late > early * 1.2)
        assertTrue("The spring must reach the visible endpoint: $travel", travel.any { kotlin.math.abs(it.second - 1f) < .01f })
    }

    @Test fun helpPaneOpensAndRecoversFromBackAlongTheSamePlacedPath() {
        ui.setContent {
            StackLifeTheme(Appearance(theme = ThemeMode.DARK, glass = false)) {
                // Same page paper on both sides. Give the real enclosing AboutCard an
                // unmistakable theme color; the transparent preference row paints none.
                MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(
                    surfaceContainerLow = Color(0xFF754565), onSurface = Color.White)) {
                    HelpAboutScreen(back = { error("Unexpected exit") }, onGuide = { error("Unexpected guide") })
                }
            }
        }
        val launcher = ui.onNodeWithTag("about-help").performScrollTo()
        val location = launcher.fetchSemanticsNode().boundsInRoot
        val label = windowRect(ui.onNode(hasText(ui.activity.getString(R.string.about_help)) and
            hasAnyAncestor(hasTestTag("about-help")), useUnmergedTree = true))
        val sourcePixels = pixels()
        val materialX = (location.left + .62f * location.width).toInt()
        val materialY = location.center.y.toInt()
        val material = sourcePixels[materialX, materialY]
        assertTrue("Card and shared page paper must differ", delta(material, sourcePixels[2, materialY]) > .18f)
        val tag = "pane:HELP"
        fun window() = ui.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()?.boundsInRoot
        withClockAndBack { input ->
            click(launcher)
            // The guide is a LazyColumn item under Scaffold insets, not the
            // container. Compare the actual clipped surface with its real row.
            val opening = tracePlacement { window()?.height }
            val full = checkNotNull(window())
            val helpPixels = pixels()
            checkSharedOpening(opening, location.height, full.height)
            fun checkSeek(progress: Float): Rect {
                val landing = ui.onNodeWithTag("about-help", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                assertEquals("The same row is available throughout the gesture", location, landing)
                val box = checkNotNull(window())
                fun edge(parent: Float, source: Float, actual: Float) = assertEquals(
                    "Pane at $progress: $full → $landing, actual $box", parent + (source - parent) * progress, actual, 3f)
                edge(full.top, landing.top, box.top); edge(full.bottom, landing.bottom, box.bottom)
                edge(full.left, landing.left, box.left); edge(full.right, landing.right, box.right)
                return box
            }
            start(input); checkSeek(0f)
            seek(input, .75f)
            val held = checkSeek(.75f)
            val backPixels = pixels()
            keepFrame("pane-help-source", sourcePixels)
            keepFrame("pane-help-open", helpPixels)
            keepFrame("pane-help-back-75", backPixels)
            assertUncoveredPixels(sourcePixels, backPixels, held)
            assertFlyingPatch(sourcePixels, backPixels, location, held, inkRegion = label)
            for (p in listOf(.90f, .98f, .996f)) {
                seek(input, p)
                val frame = checkSeek(p)
                val scale = frame.width / location.width
                val x = (frame.left + (materialX + .5f - location.left) * scale).toInt()
                val y = (frame.top + (materialY + .5f - location.top) * scale).toInt()
                assertTrue("Pane at $p substituted the shared wallpaper for its actual card",
                    delta(pixels()[x, y], material) < .025f)
            }
            seek(input, .25f); checkSeek(.25f)
            seek(input, .75f); assertEquals(held, checkSeek(.75f))
            ui.runOnUiThread { input.backCancelled() }
            checkSpringSettle(tracePlacement { window()?.height }, held.height, full.height)
            assertEquals(full, window())
            assertUncoveredPixels(helpPixels, pixels(), Rect.Zero)
            start(input); seek(input, .5f); complete(input)
            assertEquals(location, launcher.fetchSemanticsNode().boundsInRoot)
            assertTrue(delta(pixels()[materialX, materialY], material) < .025f)
        }
    }

    @Test fun launcherOpensWithTheSourceCurveAndToolbarBackSpringsToTheSameButton() {
        show()
        val fab = ui.onNodeWithTag("add-task")
        val compact = fab.fetchSemanticsNode().boundsInRoot.height
        val route = "route:add-task"
        fun record(button: SemanticsNodeInteraction): List<Pair<Long, Float>> {
            click(button)
            return tracePlacement { ui.onAllNodesWithTag(route).fetchSemanticsNodes().singleOrNull()?.boundsInRoot?.height }
        }
        withClockAndBack {
            val opening = record(fab)
            val full = bounds(route).height
            checkSharedOpening(opening, compact, full)
            val back = ui.onNode(hasAnyAncestor(hasTestTag(route)) and hasContentDescription("返回") and hasClickAction())
            checkSpringSettle(record(back), full, compact)
            ui.onNodeWithTag(route).assertDoesNotExist()
            assertEquals(compact, bounds("add-task").height, 0f)
        }
    }

    @Test fun fabExpandsIntoEditorAndCancelledBackRetainsTheDraft() {
        show()
        val queue = ui.onNodeWithTag("queue").fetchSemanticsNode()
        val originX = x(queue)
        val fab = bounds("add-task")
        val route = "route:add-task"
        val before = pixels()
        withClockAndBack { input ->
            click(ui.onNodeWithTag("add-task")); ui.mainClock.advanceTimeBy(112)
            val middle = bounds(route)
            assertEquals("The queue behind the editor must stay put", originX, x(queue), 1f)
            assertUncoveredPixels(before, pixels(), middle)
            ui.mainClock.advanceTimeBy(600)
            val field = ui.onNodeWithTag("title:0")
            val page = bounds(route)
            between(fab, middle, page)
            ui.mainClock.autoAdvance = true
            field.performTextInput("未提交的草稿")
            ui.waitForIdle()
            ui.mainClock.autoAdvance = false
            start(input); seek(input, .35f)
            val partial = bounds(route)
            assertEquals("The underlying FAB must not ride the editor's IME", fab, bounds("add-task", painted = true))
            between(fab, partial, page)
            seek(input, .65f)
            val smaller = bounds(route)
            assertEquals("More Back progress must keep the same stationary launcher", fab, bounds("add-task", painted = true))
            between(fab, smaller, page)
            assertTrue(smaller.width < partial.width && smaller.height < partial.height)
            ui.runOnUiThread { input.backCancelled() }; ui.mainClock.advanceTimeBy(600)
            assertEquals(page, bounds(route))
            field.assertTextContains("未提交的草稿")
            start(input); seek(input, .50f); complete(input)
            field.assertDoesNotExist()
        }
        assertTrue(runBlocking { store.state().queue.isEmpty() })
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun darkWallpaperAndGlassKeepBothPagesPaintedThroughPushBackAndCancel() = wallpaperTrip(glass = true)

    @Test fun darkWallpaperAndSolidControlsKeepBothPagesPaintedThroughPushBackAndCancel() = wallpaperTrip(glass = false)

    private fun photoVisible(map: PixelMap): Boolean {
        val left = map[map.width / 4, map.height * 3 / 5]
        val right = map[map.width * 3 / 4, map.height * 3 / 5]
        return left.red - left.blue > .18f && right.blue - right.red > .18f
    }

    private fun withWorkspacePhoto(glass: Boolean, twoPapers: Boolean = false, floatingTray: Boolean? = null,
        frosted: Boolean = false, examine: (String) -> Unit) {
        val context = ui.activity.applicationContext
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "scene-photo-").toFile()
        val id = UUID.randomUUID().toString()
        val settingsPhoto = if (twoPapers) UUID.randomUUID().toString() else null
        val photos = BackgroundStore(object : ContextWrapper(context) { override fun getNoBackupFilesDir() = folder }) { setOfNotNull(id, settingsPhoto) }
        val api = RoomPlannerApi(store.db, imageExists = photos::exists)
        try {
            runBlocking { photos.recover() }
            val photo = Bitmap.createBitmap(64, 128, Bitmap.Config.ARGB_8888)
            try {
                // Dark saturated blue can be nearly invariant under the fixed tray's
                // saturation + translucent wash. Use lighter, less saturated bands for
                // the tray fixture so bare wallpaper cannot pass a material comparison.
                val red = if (floatingTray != null) android.graphics.Color.rgb(176, 93, 81)
                    else android.graphics.Color.rgb(128, 12, 18)
                val blue = if (floatingTray != null) android.graphics.Color.rgb(82, 104, 192)
                    else android.graphics.Color.rgb(12, 18, 144)
                photo.eraseColor(red)
                Canvas(photo).drawRect(32f, 0f, 64f, 128f, Paint().apply { color = blue })
                File(File(folder, "background-images"), id).outputStream().use { check(photo.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                if (settingsPhoto != null) {
                    photo.eraseColor(android.graphics.Color.rgb(12, 144, 18))
                    File(File(folder, "background-images"), settingsPhoto).outputStream().use { check(photo.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
            } finally { photo.recycle() }
            val photoSpec = WallpaperSpec(id, tint = 0f)
            val appearance = Appearance(start = Destination.WORKSPACE, theme = ThemeMode.DARK, glass = glass,
                frostedGlass = frosted, floatingDayTray = floatingTray ?: true,
                background = settingsPhoto?.let { WallpaperSpec(it, tint = 0f) } ?: Appearance().background,
                pageBackgrounds = if (floatingTray == null) mapOf(Destination.WORKSPACE to photoSpec)
                    else mapOf(Destination.WORKSPACE to photoSpec, Destination.TODAY to photoSpec))
            runBlocking {
                val change = api.preview(listOf(PlannerCommand.EditAppearance(AppearancePatch.Replace(appearance)),
                    PlannerCommand.TaskAdd(TaskInput("Pixel witness / 交接")))) as PreviewResult.Ready
                assertTrue(api.commit(change.proposalId) is CommitResult.Applied)
            }
            ui.setContent { CompositionLocalProvider(LocalBackgroundStore provides photos) {
                StackLifeApp(viewModel { WorkspaceViewModel(api) })
            } }
            val taskId = runBlocking { store.state().queue.single().id }
            ui.waitUntil(12_000) { ui.onAllNodesWithTag("queue").fetchSemanticsNodes().isNotEmpty() }
            val material = context.getString(when { !glass -> R.string.ui_solid_capsule
                frosted -> R.string.ui_frosted_capsule; else -> R.string.ui_glass_capsule })
            ui.onAllNodes(hasStateDescription(material)).onFirst().assertExists()
            ui.waitUntil(12_000) { photoVisible(pixels()) }
            examine(taskId)
        } finally { folder.deleteRecursively() }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun actualRowAndBothWallpaperBandsRemainVisibleDuringTaskReturn() {
        withWorkspacePhoto(glass = true) { id ->
            val key = "task:$id"
            val detail = "detail:$key"
            val parent = pixels()
            val row = bounds(key)
            ui.onNodeWithTag(key).performClick()
            val full = bounds(detail)
            val settled = pixels()
            fun checkFlight(name: String, window: Rect) {
                val shot = pixels()
                keepFrame("photo-task-$name", shot)
                assertUncoveredPixels(parent, shot, window)
                assertFlyingPatch(parent, shot, row, window)
                // The launcher is much wider than it is tall. Below its uniformly scaled
                // bottom edge the aperture still has height, but must not have a solid skirt.
                val top = (window.top + row.height * window.width / row.width + 5f).toInt()
                val bottom = (window.bottom - 12 * ui.density.density).toInt()
                assertTrue("Need exposed material inside $window below the shared tile", bottom - top > 10)
                for (x in listOf(shot.width / 4, shot.width * 3 / 4)) {
                    assertTrue(x > window.left && x < window.right)
                    val photo = parent[x, parent.height * 3 / 5]
                    for (y in top until bottom step 3) assertTrue("$name: lost the photo at ($x,$y) inside $window",
                        delta(photo, shot[x, y]) < .06f)
                }
            }
            withClockAndBack { input ->
                start(input); seek(input, .70f)
                checkFlight("held", bounds(detail))
                ui.runOnUiThread { input.backCancelled() }; ui.mainClock.advanceTimeBy(600)
                assertUncoveredPixels(settled, pixels(), Rect.Zero)
                ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
                ui.waitUntil(5_000) {
                    ui.mainClock.advanceTimeByFrame()
                    val box = ui.onAllNodesWithTag(detail).fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                    box != null && (box.height - row.height) / (full.height - row.height) in 0.20f..0.40f
                }
                checkFlight("system-back", bounds(detail))
                ui.mainClock.advanceTimeBy(600)
                assertLivePatch(parent, pixels(), row)
            }
        }
    }

    @Test fun twoWallpaperReturnLandsOnTheScrolledSettingsCardNotTheWallpaper() = settingsMaterialTrip(glass = false)

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun twoWallpaperReturnLandsOnTheScrolledFrostNotTheWallpaper() = settingsMaterialTrip(glass = true)

    private fun settingsMaterialTrip(glass: Boolean) = withWorkspacePhoto(glass, twoPapers = true) {
        val gear = hasContentDescription(ui.activity.getString(R.string.ui_settings)) and hasClickAction()
        ui.onNode(gear).performClick()
        val settings = hasAnyAncestor(hasTestTag("route:settings"))
        val launch = hasTestTag("open-feature:workspace")
        ui.onNode(hasScrollToIndexAction() and settings).performScrollToNode(launch)
        val row = ui.onNode(launch and settings)
        // The tag precedes PreferenceRow's vertical padding. LayoutInfo.coordinates
        // is the inner Row (16dp shorter), not the launcher that Nav3 captured.
        val origin = row.fetchSemanticsNode().boundsInRoot
        ui.waitUntil(10_000) { pixels().let { it[2, origin.center.y.toInt()].let { c -> c.green - c.red > .2f } } }
        val parent = pixels()
        // The row itself is transparent. Its real paint is the enclosing glass/solid
        // form card, not the green paper behind the form. Probe well away from text.
        val sourceX = (origin.left + origin.width * .59f).toInt()
        val sourceY = origin.center.y.toInt()
        val material = parent[sourceX, sourceY]
        val bare = parent[2, sourceY]
        assertTrue("Test requires a different material under the actual launcher ($material vs $bare)",
            delta(material, bare) > .06f)
        row.performClick()
        val tag = "route:feature:workspace"
        ui.waitUntil(10_000) { photoVisible(pixels()) }
        val detail = pixels()
        val page = bounds(tag)

        fun checkFrame(window: Rect, shot: PixelMap, requestedOpen: Float? = null) {
            val open = requestedOpen ?: ((window.height - origin.height) / (page.height - origin.height)).coerceIn(0f, 1f)
            val expectedBox = androidx.compose.ui.geometry.lerp(origin, page, open)
            val path = "open=$open: launcher=$origin page=$page expected=$expectedBox painted=$window"
            assertEquals(path, expectedBox.left, window.left, 3f)
            assertEquals(path, expectedBox.top, window.top, 3f)
            assertEquals(path, expectedBox.right, window.right, 3f)
            assertEquals(path, expectedBox.bottom, window.bottom, 3f)
            val scale = window.width / origin.width
            val x = (window.left + (sourceX + .5f - origin.left) * scale).toInt()
            val y = (window.top + (sourceY + .5f - origin.top) * scale).toInt()
            assertTrue("open=$open: row material $material became ${shot[x,y]} at ($x,$y)",
                delta(material, shot[x, y]) < .035f)
            assertUncoveredPixels(parent, shot, window)
            // Below the lifted row: the aperture still has area, but no source glyphs
            // or card. The wallpaper blend gives way to the real scrolled page beneath
            // the surplus strip. Compare at the same pixel, not a bare page margin.
            val tileBottom = window.top + origin.height * scale
            if (window.bottom - tileBottom > 8f) {
                val py = ((window.bottom + tileBottom) / 2).toInt()
                for (px in listOf(shot.width / 4, shot.width * 3 / 4)) {
                    val side = if (px < shot.width / 2) 2 else shot.width - 3
                    val front = detail[side, py]
                    val ground = parent[side, py]
                    assertTrue("Fixture must provide contrasting real photos", delta(ground, front) > .3f)
                    val mixed = front.copy(alpha = open).compositeOver(ground)
                    val t = ((open - .001f) / .119f).coerceIn(0f, 1f)
                    val expected = mixed.copy(alpha = t * t * (3f - 2f * t)).compositeOver(parent[px, py])
                    assertTrue("open=$open: ($px,$py) paper ${shot[px,py]}, expected $expected over ${parent[px,py]}",
                        delta(shot[px, py], expected) < .045f)
                }
            }
        }
        withClockAndBack { input ->
            start(input)
            for (p in listOf(.64f, .76f, .90f, .98f, .996f, .76f)) {
                seek(input, p)
                // boundsInRoot belongs to the tagged coordinator between the two
                // layers. LayoutInfo.coordinates is after the inverse scale (always
                // full design width), which is correct for text layout, not this probe.
                checkFrame(bounds(tag), pixels(), 1f - p)
            }
            ui.runOnUiThread { input.backCancelled() }; ui.mainClock.advanceTimeBy(700)
            assertUncoveredPixels(detail, pixels(), Rect.Zero)
            // Normal toolbar Back: compare every frame from source-ink ownership through
            // the last two pre-disposal frames, then against the actual returned page.
            click(ui.onNode(hasContentDescription(ui.activity.getString(R.string.ui_back)) and
                hasClickAction() and hasAnyAncestor(hasTestTag(tag))))
            var landingFrames = 0
            var disposed = false
            for (i in 0 until 80) {
                ui.mainClock.advanceTimeByFrame()
                val window = ui.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                if (window == null) { disposed = true; break }
                if (window.height <= origin.height + (page.height - origin.height) * .4f) {
                    checkFrame(window, pixels())
                    landingFrames++
                } else if (landingFrames != 0) assertUncoveredPixels(parent, pixels(), Rect.Zero)
            }
            assertTrue("Normal return must paint at least two landing frames before disposal", disposed && landingFrames >= 2)
            assertEquals(origin, row.fetchSemanticsNode().boundsInRoot)
            assertUncoveredPixels(parent, pixels(), Rect.Zero)
        }
    }

    @Test fun fixedSolidTrayReturnsToItsMaterial() = trayMaterialTrip(floating = false, glass = false)
    @Test fun floatingSolidTrayReturnsToItsMaterial() = trayMaterialTrip(floating = true, glass = false)
    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun fixedFrostTrayReturnsToItsMaterial() = trayMaterialTrip(floating = false, glass = true, frosted = true)
    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun floatingFrostTrayReturnsToItsMaterial() = trayMaterialTrip(floating = true, glass = true, frosted = true)
    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun fixedGlassTrayReturnsToItsMaterial() = trayMaterialTrip(floating = false, glass = true)
    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun floatingGlassTrayReturnsToItsMaterial() = trayMaterialTrip(floating = true, glass = true)

    private fun trayMaterialTrip(floating: Boolean, glass: Boolean, frosted: Boolean = false) =
        withWorkspacePhoto(glass, floatingTray = floating, frosted = frosted) {
            val capture = "tray-$floating-$glass-$frosted"
            val workspace = pixels(awaitFrameCommit = true)
            keepFrame("$capture-paper", workspace)
            val paperY = workspace.height * 3 / 5
            val id = runBlocking {
                store.apply(*(1..8).map { PlannerCommand.TaskAdd(TaskInput("Tray $it")) }.toTypedArray())
                store.state().queue.last().id
            }
            ui.onNodeWithTag("nav:today").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("day-tray").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("day-tray").performScrollToNode(hasTestTag("tray:$id"))
            val row = ui.onNodeWithTag("tray:$id")
            val origin = row.fetchSemanticsNode().boundsInRoot
            val parent = pixels(awaitFrameCommit = true)
            keepFrame("$capture-source", parent)
            val tag = "route:slot:$id"
            // Blank patch of the transparent row, away from the title, help text, and trailing icon.
            // Sample several points so a neighboring label accidentally replayed here is observable.
            val samples = buildList {
                for (y in 2..7) for (x in 10..15) {
                    val px = (origin.left + x * origin.width / 20).toInt()
                    val py = (origin.top + y * origin.height / 10).toInt()
                    val c = parent[px, py]
                    if (delta(c, workspace[px, paperY]) > .06f && (-2..2).all { d ->
                            delta(c, parent[px + d, py]) < .02f && delta(c, parent[px, py + d]) < .02f
                        }) add(px to py)
                }
            }
            assertTrue("Need flat tray material distinct from wallpaper in $origin; " +
                "center=${parent[origin.center.x.toInt(), origin.center.y.toInt()]}, " +
                "paper=${workspace[origin.center.x.toInt(), paperY]}, probes=${samples.size}",
                samples.size >= 12)
            row.performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("slot:time").fetchSemanticsNodes().isNotEmpty() }
            // A semantics node can exist before the editor's opening frame has reached
            // the window. Don't freeze the clock for Back until its full page is placed
            // and submitted, including on the faster solid path.
            ui.waitUntil(10_000) { bounds(tag) == ui.onRoot().fetchSemanticsNode().boundsInRoot }
            keepFrame("$capture-editor", pixels(awaitFrameCommit = true))
            val page = bounds(tag)
            fun checkFrame(window: Rect, shot: PixelMap, stage: String) {
                keepFrame("$capture-$stage", shot)
                val scale = window.width / origin.width
                val matched = samples.count { (x, y) ->
                    val px = (window.left + (x + .5f - origin.left) * scale).toInt()
                    val py = (window.top + (y + .5f - origin.top) * scale).toInt()
                    delta(parent[x, y], shot[px, py]) < .045f
                }
                if (matched < samples.size * .94f) {
                    val (sx, sy) = samples.first()
                    val x = (window.left + (sx + .5f - origin.left) * scale).toInt()
                    val y = (window.top + (sy + .5f - origin.top) * scale).toInt()
                    fail("Tray paint missing ($stage): $origin -> $window; ($sx,$sy)=${parent[sx,sy]} -> " +
                        "($x,$y)=${shot[x,y]}; $matched/${samples.size} probes matched")
                }
                assertFlyingPatch(parent, shot, origin, window)
            }
            withClockAndBack { input ->
                start(input)
                for (p in listOf(.64f, .76f, .90f, .98f, .996f, .76f)) {
                    seek(input, p)
                    val window = bounds(tag)
                    assertEquals("An edge exit is not a landing", origin.width + (page.width - origin.width) * (1f - p),
                        window.width, 3f)
                    val shot = pixels()
                    checkFrame(window, shot, "$p")
                }
                ui.runOnUiThread { input.backCancelled() }; ui.mainClock.advanceTimeBy(700)
                assertEquals(page, bounds(tag))
                click(ui.onNode(hasContentDescription(ui.activity.getString(R.string.ui_back)) and
                    hasClickAction() and hasAnyAncestor(hasTestTag(tag))))
                var checked = 0
                for (i in 0 until 80) {
                    ui.mainClock.advanceTimeByFrame()
                    val window = ui.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()?.boundsInRoot ?: break
                    if (window.height < origin.height + (page.height - origin.height) * .35f) {
                        checkFrame(window, pixels(), "back-$i")
                        checked++
                    }
                }
                assertTrue("Need normal Back landing frames", checked >= 2)
                ui.onNodeWithTag(tag).assertDoesNotExist()
                assertEquals(origin, row.fetchSemanticsNode().boundsInRoot)
                assertLivePatch(parent, pixels(), origin)
            }
        }

    private fun wallpaperTrip(glass: Boolean) {
        withWorkspacePhoto(glass) { taskId ->
            val context = ui.activity.applicationContext
            val route = "route:settings"
            val gear = ui.onNode(hasContentDescription(context.getString(R.string.ui_settings)) and hasClickAction())
            val queueTitle = ui.onNodeWithTag("row-title/task:$taskId", useUnmergedTree = true)
            val parent = pixels()
            val row = windowRect(queueTitle)
            val dock = bounds("navigation-capsule")
            val launcher = windowRect(gear)
            gear.performClick()
            ui.waitForIdle()
            val settled = pixels()
            val page = bounds(route)
            val settingsLabel = ui.onNode(hasAnyAncestor(hasTestTag(route)) and hasText(context.getString(R.string.ui_settings)),
                useUnmergedTree = true)
            val label = windowRect(settingsLabel)
            val wake = windowRect(ui.onNodeWithTag("routine-wake"))
            assertFalse("Settings must not inherit the workspace-only photo", photoVisible(settled))
            val capture = "dark-wallpaper-${if (glass) "glass" else "solid"}"
            keepFrame("$capture-parent", parent)
            keepFrame("$capture-settings", settled)
            ui.onNode(hasAnyAncestor(hasTestTag(route)) and hasContentDescription(context.getString(R.string.ui_back)) and hasClickAction()).performClick()
            ui.waitForIdle()

            // Match pairs of real glyph/control edge pixels, including the neighbour's contrast.
            // A black frame, a plain theme fill, and the wallpaper alone all score zero.
            fun matches(reference: PixelMap, patch: Rect, shot: PixelMap, offset: Offset): Int {
                var matched = 0
                val dx = offset.x.roundToInt()
                val dy = offset.y.roundToInt()
                for (y in patch.top.toInt().coerceAtLeast(0) until patch.bottom.toInt().coerceAtMost(reference.height) step 2)
                    for (x in patch.left.toInt().coerceAtLeast(0) until patch.right.toInt().coerceAtMost(reference.width - 2) step 2) {
                        val xx = x + dx; val yy = y + dy
                        if (xx !in 0 until shot.width - 2 || yy !in 0 until shot.height) continue
                        val a = reference[x, y]; val b = reference[x + 2, y]
                        if (delta(a, b) > .3f && delta(a, shot[xx, yy]) < .16f && delta(b, shot[xx + 2, yy]) < .16f) matched++
                    }
                return matched
            }
            withClockAndBack { input ->
                fun checkFrame(stage: String) {
                    val box = ui.onAllNodesWithTag(route).fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                    val shot = pixels()
                    if (stage == "push 6" || stage == "back 0.2" || stage == "back 0.5" || stage == "back 0.98" || stage == "cancel 4")
                        keepFrame("$capture-${stage.replace(' ', '-')}", shot)
                    val rootInk = matches(parent, row, shot, Offset.Zero) + matches(parent, dock, shot, Offset.Zero)
                    val pageInk = if (box == null) 0 else matches(settled, label, shot, box.topLeft - page.topLeft)
                    assertTrue("$stage: missing actual queue, dock and settings ink ($rootInk/$pageInk), box=$box",
                        rootInk + pageInk >= 12)
                    if (box != null && box.width < page.width - 2f && box.height > page.height * .88f) {
                        assertTrue("$stage: missing settings label inside the nearly open reveal ($pageInk)", pageInk >= 12)
                    }
                    if (stage == "back 0.2") {
                        val reveal = checkNotNull(box).deflate(4f)
                        val offset = box.topLeft - page.topLeft
                        val visibleWake = wake.intersect(reveal.translate(-offset))
                        assertTrue("Need real settings row pixels inside the reveal and outside the launcher",
                            !visibleWake.isEmpty && !visibleWake.translate(offset).overlaps(launcher))
                        val evidence = matches(settled, visibleWake, settled, Offset.Zero)
                        val visible = matches(settled, visibleWake, shot, offset)
                        assertTrue("20% Back: missing live settings row ink in the destination ($visible/$evidence)",
                            evidence >= 12 && visible >= evidence * .8f)
                    }
                    if (box != null && !box.inflate(3f).overlaps(row)) assertLivePatch(parent, shot, row)
                    // Compare the photographic material separately, where neither destination nor
                    // controls can cover it. A still-drawn toolbar must not excuse a lost wallpaper.
                    for (x in listOf(shot.width / 4, shot.width * 3 / 4)) {
                        val y = shot.height * 3 / 5
                        if (box?.inflate(3f)?.contains(Offset(x.toFloat(), y.toFloat())) != true)
                            assertTrue("$stage: missing uncovered workspace wallpaper at ($x,$y)", delta(parent[x, y], shot[x, y]) < .05f)
                    }
                }
                click(gear)
                repeat(22) { i -> ui.mainClock.advanceTimeByFrame(); checkFrame("push $i") }
                ui.mainClock.advanceTimeBy(600)
                assertLivePatch(settled, pixels(), label)
                start(input)
                // Reverse before cancellation as well. At a held fraction the real row must
                // still have its settled width and position relative to the top of the window.
                for (p in listOf(.02f, .20f, .50f, .80f, .20f, .80f, .98f)) {
                    seek(input, p)
                    val frame = bounds(route)
                    val expected = androidx.compose.ui.geometry.lerp(page, launcher, p)
                    assertEquals(expected.left, frame.left, 2f); assertEquals(expected.top, frame.top, 2f)
                    assertEquals(expected.right, frame.right, 2f); assertEquals(expected.bottom, frame.bottom, 2f)
                    assertEquals("Moving page ink must translate on physical pixels", frame.left.roundToInt().toFloat(), frame.left, .001f)
                    assertEquals("Moving page ink must translate on physical pixels", frame.top.roundToInt().toFloat(), frame.top, .001f)
                    val expectedWake = wake.translate(frame.topLeft - page.topLeft)
                    val actualWake = windowRect(ui.onNodeWithTag("routine-wake"))
                    assertEquals(expectedWake.left, actualWake.left, 1f); assertEquals(expectedWake.right, actualWake.right, 1f)
                    assertEquals(expectedWake.top, actualWake.top, 1f); assertEquals(expectedWake.bottom, actualWake.bottom, 1f)
                    checkFrame("back $p")
                }
                ui.runOnUiThread { input.backCancelled() }
                repeat(22) { i -> ui.mainClock.advanceTimeByFrame(); checkFrame("cancel $i") }
                ui.mainClock.advanceTimeBy(600)
                assertLivePatch(settled, pixels(), label)
                start(input); seek(input, .98f)
                assertLivePatch(parent, pixels(), row)
                if (glass) {
                    // A retained hardware layer must still repaint real mutations in the
                    // exposed page even while the gesture and the destination are stationary.
                    val renamed = "WWWWWWWW"
                    runBlocking { store.apply(PlannerCommand.TaskEdit(taskId, title = renamed)) }
                    ui.waitUntil(5_000) {
                        ui.mainClock.advanceTimeByFrame()
                        ui.onAllNodesWithText(renamed, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    val live = pixels()
                    val patch = windowRect(queueTitle)
                    var changed = 0
                    for (y in patch.top.toInt() until patch.bottom.toInt() step 2)
                        for (x in patch.left.toInt() until patch.right.toInt() step 2)
                            if (delta(parent[x, y], live[x, y]) > .25f) changed++
                    assertTrue("Held Back still shows the old task title", changed > 12)
                    complete(input)
                    assertLivePatch(pixels(), live, patch)
                } else {
                    complete(input)
                    assertLivePatch(parent, pixels(), row)
                }
            }
        }
    }

    @Test fun settingsReturnsToTheWindowEdgeWhenAnotherTabReplacesItsGear() {
        show(glass = false)
        val tag = "route:settings"
        val settings = ui.activity.getString(R.string.ui_settings)
        val emptyGraph = ui.activity.getString(R.string.ui_no_graphs)
        ui.onNode(hasContentDescription(settings) and hasClickAction()).performClick()
        val page = windowRect(ui.onNodeWithTag(tag))
        val before = pixels()
        runBlocking { store.apply(PlannerCommand.EditAppearance(AppearancePatch.Replace(
            Appearance(start = Destination.GRAPHS, visible = setOf(Destination.GRAPHS), glass = false)))) }
        withClockAndBack { input ->
            start(input)
            ui.waitUntil(12_000) {
                ui.mainClock.advanceTimeByFrame()
                ui.onAllNodesWithText(emptyGraph, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            seek(input, .5f)
            val midway = edgeShot(tag, page, .5f)
            seek(input, .25f)
            val reversed = edgeShot(tag, page, .25f)
            complete(input)
            val after = pixels()
            assertOpaqueEdge(page, before, after, midway)
            assertOpaqueEdge(page, before, after, reversed)
        }
    }

    @Test fun aFeatureSettingsGearReturnsToTheExistingScrolledSettingsEntry() {
        show()
        val gear = hasContentDescription("设置") and hasClickAction()
        ui.onNode(gear).performClick()
        val jump = hasTestTag("open-feature:workspace")
        val settings = hasAnyAncestor(hasTestTag("route:settings"))
        ui.onNode(hasScrollToIndexAction() and settings).performScrollToNode(jump)
        val row = ui.onNode(jump and settings)
        val position = row.fetchSemanticsNode().boundsInRoot
        row.performClick()
        ui.onNode(gear and hasAnyAncestor(hasTestTag("route:feature:workspace"))).performClick()
        row.assertIsDisplayed()
        assertEquals(position, row.fetchSemanticsNode().boundsInRoot)
        ui.onNode(hasContentDescription("返回") and hasClickAction() and settings).performClick()
        ui.onNodeWithTag("nav:workspace").assertIsSelected()
        ui.onNodeWithTag("route:settings").assertDoesNotExist()
    }

    @Test fun aSettingsRowExpandsWithoutRetractingSettingsIntoItsOwnGear() {
        show()
        ui.onNode(hasContentDescription("设置") and hasClickAction()).performClick()
        val row = ui.onNode(hasText("布局") and hasClickAction())
        val origin = row.fetchSemanticsNode().boundsInRoot
        val parent = bounds("route:settings")
        val before = pixels()
        val tag = "route:appearance:layout"
        withClockAndBack { input ->
            click(row); ui.mainClock.advanceTimeBy(112)
            between(origin, bounds(tag), parent)
            assertUncoveredPixels(before, pixels(), bounds(tag))
            ui.mainClock.advanceTimeBy(500)
            start(input); seek(input, .58f)
            between(origin, bounds(tag), parent)
            assertUncoveredPixels(before, pixels(), bounds(tag))
            complete(input)
            assertEquals(parent, bounds("route:settings"))
            assertEquals(origin, row.fetchSemanticsNode().boundsInRoot)
        }
    }

    @Test fun nestedPredictiveLandingRestoresLauncherInkBeforeCommitAndCanReverse() {
        show()
        ui.onNode(hasContentDescription("设置") and hasClickAction()).performClick()
        val inSettings = hasAnyAncestor(hasTestTag("route:settings"))
        val row = ui.onNode(inSettings and hasText("布局") and hasClickAction())
        val adjacent = ui.onNode(inSettings and hasText("色彩") and hasClickAction())
        val originalRow = row.fetchSemanticsNode()
        val origin = originalRow.boundsInRoot
        val neighbor = adjacent.fetchSemanticsNode().boundsInRoot
        val parent = bounds("route:settings")
        val before = pixels()
        val tag = "route:appearance:layout"
        row.performClick()
        withClockAndBack { input ->
            start(input)
            for (fraction in listOf(.94f, .98f, .995f)) {
                seek(input, fraction)
                ui.onNodeWithTag(tag).assertExists()
                assertEquals(parent, bounds("route:settings", painted = true))
                assertTrue("The same source row must remain placed", originalRow.layoutInfo.isPlaced && originalRow.layoutInfo.coordinates.isAttached)
                assertEquals(origin, originalRow.boundsInRoot)
                val frame = pixels()
                keepFrame("settings-source", before)
                keepFrame("settings-return-${(fraction * 1000).roundToInt()}", frame)
                assertFlyingPatch(before, frame, origin, bounds(tag))
                val reveal = bounds(tag)
                assertUncoveredPixels(before, frame, reveal)
                assertLivePatch(before, frame, neighbor.copy(bottom = minOf(neighbor.bottom, reveal.top - 2f)))
            }
            seek(input, .45f)
            between(origin, bounds(tag), parent)
            ui.runOnUiThread { input.backCancelled() }
            ui.mainClock.advanceTimeBy(600)
            assertEquals(parent, bounds(tag))
            start(input); seek(input, .995f)
            ui.runOnUiThread { input.backCompleted() }
            repeat(4) {
                ui.mainClock.advanceTimeByFrame()
                val actual = ui.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                if (actual != null && actual != parent) assertFlyingPatch(before, pixels(), origin, actual)
                else assertLivePatch(before, pixels(), origin)
            }
            ui.mainClock.advanceTimeBy(600)
            ui.onNodeWithTag(tag).assertDoesNotExist()
            assertEquals(parent, bounds("route:settings"))
            assertLivePatch(before, pixels(), origin)
        }
    }

    @Test fun rootTapMovesBothAdjacentPagesAndSwipingBackUpdatesSelection() {
        show()
        val queue = ui.onNodeWithTag("queue").fetchSemanticsNode()
        val origin = x(queue)
        val dock = bounds("navigation-capsule")
        val composer = bounds("assistant-input")
        withClockAndBack {
            click(ui.onNodeWithTag("nav:graphs")); ui.mainClock.advanceTimeBy(128)
            val outgoing = x(queue)
            val graph = ui.onNodeWithText("还没有流程图")
            val mid = x(graph.fetchSemanticsNode())
            assertTrue(outgoing < origin - 1f)
            ui.mainClock.advanceTimeBy(600)
            val end = x(graph.fetchSemanticsNode())
            assertTrue(mid > end + 1f)
            assertEquals(queue.size.width.toFloat(), (origin - outgoing) + (mid - end), 2f)
            assertEquals(dock, bounds("navigation-capsule")); assertEquals(composer, bounds("assistant-input"))
        }
        ui.onRoot().performTouchInput { swipeRight() }
        ui.onNodeWithTag("nav:workspace").assertIsSelected()
        ui.onNodeWithTag("queue").assertIsDisplayed()
    }

    @Test fun reducedMotionOpensTheEditorInPlaceOnItsFirstFrame() {
        show(reduced = true)
        withClockAndBack {
            click(ui.onNodeWithTag("add-task")); ui.mainClock.advanceTimeBy(48)
            val field = ui.onNodeWithTag("title:0")
            val first = x(field.fetchSemanticsNode())
            ui.mainClock.advanceTimeBy(400)
            assertEquals("No sliding while reduced motion is selected", first, x(field.fetchSemanticsNode()), 1f)
        }
    }

    @Test fun removedSourceNeverShrinksIntoItsReplacement() {
        show(PlannerCommand.TaskAdd(TaskInput("A")), PlannerCommand.TaskAdd(TaskInput("B")))
        val (a, b) = runBlocking { store.state().queue }
        ui.onNodeWithTag("task:${a.id}").performClick()
        val key = "detail:task:${a.id}"
        // The parent will use B in the same list slot while the detail is still open.
        runBlocking { store.apply(PlannerCommand.TaskFinish(a.id)) }
        ui.waitUntil(12_000) { ui.onAllNodes(hasText(ui.activity.getString(io.github.nakanomk.stacklife.R.string.today_done)) and hasAnyAncestor(hasTestTag(key))).fetchSemanticsNodes().size == 1 }
        val full = windowRect(ui.onNodeWithTag(key))
        val before = pixels()
        withClockAndBack { input ->
            start(input); seek(input, .50f)
            val midway = edgeShot(key, full, .50f)
            seek(input, .25f)
            val reversed = edgeShot(key, full, .25f)
            val last = listOf(.98f, .997f).map { p -> seek(input, p); edgeShot(key, full, p) }
            complete(input)
            val after = pixels()
            assertOpaqueEdge(full, before, after, midway)
            assertOpaqueEdge(full, before, after, reversed)
            for (frame in last) assertUncoveredPixels(after, frame.pixels, frame.frame)
        }
        ui.onNodeWithTag("task:${b.id}").assertIsDisplayed()
        ui.onNodeWithTag("task:${a.id}").assertDoesNotExist()
    }

    @Test fun restoredHelpPaneReturnsOpaquelyWithoutBorrowingTheNewLauncher() {
        val restore = StateRestorationTester(ui)
        restore.setContent {
            StackLifeTheme(Appearance(glass = false)) {
                HelpAboutScreen(back = { error("Unexpected exit") }, onGuide = { error("Unexpected guide") })
            }
        }
        ui.onNodeWithTag("about-help").performScrollTo().performClick()
        restore.emulateSavedInstanceStateRestore() // Restores the pane, not a no-longer-placed origin.
        val tag = "pane:HELP"
        val full = windowRect(ui.onNodeWithTag(tag, useUnmergedTree = true))
        val front = pixels()
        withClockAndBack { input ->
            start(input); seek(input, .5f)
            val midway = edgeShot(tag, full, .5f)
            seek(input, .25f)
            val reversed = edgeShot(tag, full, .25f)
            val last = listOf(.98f, .997f).map { p -> seek(input, p); edgeShot(tag, full, p) }
            complete(input)
            val parent = pixels()
            assertOpaqueEdge(full, front, parent, midway)
            assertOpaqueEdge(full, front, parent, reversed)
            for (frame in last) assertUncoveredPixels(parent, frame.pixels, frame.frame)
        }
        ui.onNodeWithTag("about-help").assertIsDisplayed()
    }

    @Test fun losingTheHeldCardCarriesItsCurrentWindowAndCanRetraceIt() {
        show(PlannerCommand.TaskAdd(TaskInput("移动中的任务")), PlannerCommand.TaskAdd(TaskInput("保留的任务")))
        val (a, b) = runBlocking { store.state().queue }
        val source = "task:${a.id}"
        val key = "detail:$source"
        val row = bounds(source)
        ui.onNodeWithTag(source).performClick()
        val full = bounds(key)
        fun checkRect(label: String, expected: Rect) {
            // layoutInfo.coordinates is inside the inverse content transform; its
            // full-size design plane isn't the window the user can see.
            val actual = bounds(key)
            val visible = expected.intersect(full)
            assertEquals(label, visible.left, actual.left, 2f); assertEquals(label, visible.right, actual.right, 2f)
            assertEquals(label, visible.top, actual.top, 2f); assertEquals(label, visible.bottom, actual.bottom, 2f)
        }
        withClockAndBack { input ->
            start(input); seek(input, .4f)
            val held = bounds(key)
            between(row, held, full)
            runBlocking { store.apply(PlannerCommand.TaskFinish(a.id)) }
            ui.waitUntil(12_000) {
                ui.mainClock.advanceTimeByFrame()
                ui.onAllNodes(hasText(ui.activity.getString(R.string.today_done)) and hasAnyAncestor(hasTestTag(key)))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            checkRect("Losing the original cannot change the held frame", held)
            // The queue independently animates its surviving row into the vacant
            // slot. Hold the navigation seek until that real parent is stationary.
            ui.mainClock.advanceTimeBy(1200)
            checkRect("The held gesture cannot drift with the queue's row motion", held)
            seek(input, .7f)
            val carried = held.translate((full.right - held.left) / 2f, 0f)
            checkRect("Carry the painted window, not its old landing rectangle", carried)
            val forward = pixels()
            seek(input, .4f)
            checkRect("Reverse to the exact point of loss", held)
            seek(input, .2f)
            checkRect("Reverse past the point of loss toward the real detail", androidx.compose.ui.geometry.lerp(held, full, .5f))
            complete(input)
            val parent = pixels()
            keepFrame("row-loss-parent", parent); keepFrame("row-loss-carried", forward)
            assertUncoveredPixels(parent, forward, carried)
        }
        ui.onNodeWithTag("task:${b.id}").assertIsDisplayed()
        ui.onNodeWithTag("task:${a.id}").assertDoesNotExist()
    }
}

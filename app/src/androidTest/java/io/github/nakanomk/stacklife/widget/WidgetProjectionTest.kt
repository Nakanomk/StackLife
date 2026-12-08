package io.github.nakanomk.stacklife.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentSender
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Parcel
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nakanomk.stacklife.MainActivity
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.acceptance.WorkspaceFixture
import io.github.nakanomk.stacklife.acceptance.exact
import io.github.nakanomk.stacklife.courses.BellSchedule
import io.github.nakanomk.stacklife.courses.TermSpec
import io.github.nakanomk.stacklife.courses.campusZone
import io.github.nakanomk.stacklife.courses.meeting
import androidx.compose.ui.graphics.toArgb
import io.github.nakanomk.stacklife.courses.courseColor
import io.github.nakanomk.stacklife.planner.PageDirection
import io.github.nakanomk.stacklife.planner.PlannerCommand
import io.github.nakanomk.stacklife.planner.OccurrenceKey
import io.github.nakanomk.stacklife.planner.PlannerCommand.CourseImport
import io.github.nakanomk.stacklife.planner.PlannerCommand.TaskAdd
import io.github.nakanomk.stacklife.planner.PlannerQuery
import io.github.nakanomk.stacklife.planner.TaskInput
import io.github.nakanomk.stacklife.planner.Terms
import io.github.nakanomk.stacklife.planner.EditScope
import io.github.nakanomk.stacklife.planner.ExactInterval
import io.github.nakanomk.stacklife.planner.OccurrenceEdit
import io.github.nakanomk.stacklife.planner.RepeatRule
import io.github.nakanomk.stacklife.planner.RepeatUnit
import io.github.nakanomk.stacklife.planner.SchedulePattern
import io.github.nakanomk.stacklife.planner.SeriesSegment
import io.github.nakanomk.stacklife.reminders.reminderTarget
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetProjectionTest {
    @get:Rule val store = WorkspaceFixture()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val monday = LocalDate.of(2026, 9, 7)
    private val term = TermSpec("Widget sample", monday, 3, BellSchedule.SUMMER)

    @Test fun sameTitleRowsOpenTheirOwnOccurrenceAndChangeAtRealBoundaries() = runBlocking {
        val a = term.meeting(1, 1, "Review", "A", 1, 2)
        val b = term.meeting(1, 1, "Review", "B", 1, 2)
        val start = Instant.ofEpochMilli(a.startMillis)
        store.apply(CourseImport(store.api.stageCourseImport(term, listOf(a, b))), TaskAdd(TaskInput("Review", ref = "t")),
            exact("@t", start.atZone(campusZone).toOffsetDateTime(), 10))
        val tasksAndClasses = store.api.widgetDay(start.minusSeconds(5), campusZone)
        assertEquals(start.toEpochMilli(), tasksAndClasses.nextRefresh)
        assertEquals(3, tasksAndClasses.events.size)
        val targetKeys = tasksAndClasses.events.map { row ->
            val intent = eventIntent(context, row.target)
            assertEquals(MainActivity::class.java.name, intent.component!!.className)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertTrue(intent.getBooleanExtra("io.github.nakanomk.stacklife.OPEN_WIDGET_DETAIL", false))
            val opened = requireNotNull(intent.reminderTarget())
            assertEquals(row.target.key, opened.key)
            assertEquals(row.target.startMillis, opened.startMillis)
            row.target.key
        }.toSet()
        assertEquals(2, targetKeys.count { it is OccurrenceKey.Course })
        assertEquals(1, targetKeys.count { it is OccurrenceKey.Schedule })
        val inside = store.api.widgetDay(start, campusZone)
        assertTrue(inside.events.all { it.ongoing(start.toEpochMilli()) })
        assertEquals(start.plusSeconds(600).toEpochMilli(), inside.nextRefresh)
        val terms = store.api.observe(PlannerQuery.Terms).first() as Terms
        val week = store.api.widgetWeek(terms, null, start, campusZone)
        assertEquals(monday.plusWeeks(1), week.week!!.next)
        val pigment = courseColor(term.id, 0).toArgb() // Only one distinct title in this term's catalog.
        assertEquals(listOf(pigment, pigment), week.events.map { it.courseColorArgb })
        assertEquals(listOf(pigment, pigment), inside.events.filter { it.target.key is OccurrenceKey.Course }.map { it.courseColorArgb })
        assertNull(inside.events.single { it.target.key is OccurrenceKey.Schedule }.courseColorArgb)
        val lanes = weeklyBands(week.events)
        assertEquals(2, lanes.size)
        assertEquals(targetKeys.filterIsInstance<OccurrenceKey.Course>().toSet(), lanes.map { it.first()!!.target.key }.toSet())
        inst.runOnMainSync {
            fun hostRows(fontScale: Float): LinearLayout {
                val scaled = context.createConfigurationContext(Configuration().apply { this.fontScale = fontScale })
                val opts = Bundle().apply {
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 520)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 430)
                }
                val content = widgetViews(scaled, 123, opts, week, start.toEpochMilli()).apply(scaled, FrameLayout(scaled))
                return content.findViewById(R.id.widget_rows)
            }
            val grid = hostRows(1f)
            assertEquals(3, grid.childCount) // weekday strip + two overlapping lanes in the Monday column
            for (i in 1..2) {
                val cell = (grid.getChildAt(i) as LinearLayout).getChildAt(0)
                assertTrue(cell.hasOnClickListeners())
                assertTrue(cell.contentDescription.contains("Review"))
                assertEquals(pigment, (cell.background as ColorDrawable).color)
                val bg = Color.luminance(pigment)
                val ink = Color.luminance((cell as TextView).currentTextColor)
                assertTrue((maxOf(bg, ink) + .05f) / (minOf(bg, ink) + .05f) >= 4.5f)
            }
            val list = hostRows(2f)
            assertEquals(2, list.childCount)
            assertTrue((0..1).all { list.getChildAt(it).findViewById<View>(R.id.widget_event_time) != null })
            for (i in 0..1) assertEquals(pigment, (list.getChildAt(i)
                .findViewById<View>(R.id.widget_marker).background as ColorDrawable).color)
        }
        assertTrue(store.api.widgetWeek(terms, monday.plusWeeks(1), start, campusZone).events.isEmpty())
        val outside = store.api.widgetWeek(terms, null, start.minusSeconds(7 * 86400), campusZone).week!!
        assertNull(outside.number)
        assertEquals(monday, outside.next)
    }

    @Test fun tipKeepsCourseIdentityConflictAndTeachingWeekAcrossAnEmptyWeek() = runBlocking {
        val course = term.meeting(3, 1, "Field study", "North room", 3, 4)
        val start = Instant.ofEpochMilli(course.startMillis)
        store.apply(CourseImport(store.api.stageCourseImport(term, listOf(course))),
            TaskAdd(TaskInput("Later overlapping task", ref = "t")), exact("@t", start.plusSeconds(300).atZone(campusZone).toOffsetDateTime(), 5))
        val far = store.api.widgetTip(monday.atStartOfDay(campusZone).toInstant(), campusZone)
        val event = far.events.single()
        assertEquals("Field study", event.title)
        assertEquals("North room", event.room)
        assertEquals(3, far.tip!!.week)
        assertTrue(far.tip!!.overlap)
        assertEquals(TipState.NEXT, far.tip!!.state)
        val at91 = store.api.widgetTip(start.minusSeconds(91 * 60), campusZone)
        assertEquals(start.minusSeconds(90 * 60).toEpochMilli(), at91.nextRefresh)
        assertEquals(TipState.NEAR, store.api.widgetTip(start.minusSeconds(90 * 60), campusZone).tip!!.state)
        val at31 = store.api.widgetTip(start.minusSeconds(31 * 60), campusZone)
        assertEquals(start.minusSeconds(30 * 60).toEpochMilli(), at31.nextRefresh)
        assertEquals(TipState.SOON, store.api.widgetTip(start.minusSeconds(30 * 60), campusZone).tip!!.state)
        val ongoing = store.api.widgetTip(start.plusSeconds(310), campusZone)
        assertEquals(event.target, ongoing.events.single().target)
        assertEquals(TipState.NOW, ongoing.tip!!.state)
        store.apply(PlannerCommand.SetOccurrenceCompletion(event.target.key, true))
        assertEquals("Later overlapping task", store.api.widgetTip(start.plusSeconds(310), campusZone).events.single().title)
    }

    @Test fun tipRetainsOvernightAndPointExpiryAndSkipsOnlySuspendedOccurrence() = runBlocking {
        val midnight = monday.atStartOfDay(campusZone)
        val instant = midnight.toInstant()
        store.apply(TaskAdd(TaskInput("Carry-in", ref = "n")), exact("@n", midnight.minusMinutes(15).toOffsetDateTime(), 20),
            TaskAdd(TaskInput("Daily point", ref = "p")), PlannerCommand.SetSchedule("@p", SchedulePattern.Series(
                listOf(SeriesSegment(monday.toEpochDay(), 9, campusZone.id, 0, rule = RepeatRule(RepeatUnit.DAILY))))))
        val carry = store.api.widgetTip(instant, campusZone)
        assertEquals("Carry-in", carry.events.single().title)
        assertEquals(instant.plusSeconds(5 * 60).toEpochMilli(), carry.nextRefresh)
        val pointTime = instant.plusSeconds(9 * 60)
        val point = store.api.widgetTip(pointTime, campusZone)
        val key = point.events.single().target.key as OccurrenceKey.Schedule
        assertEquals(monday.toEpochDay(), key.originalDay)
        assertEquals(pointTime.toEpochMilli() + 1, point.nextRefresh)
        val tomorrow = key.copy(originalDay = monday.plusDays(1).toEpochDay())
        assertEquals(tomorrow, store.api.widgetTip(pointTime.plusMillis(1), campusZone).events.single().target.key)
        store.apply(PlannerCommand.ReturnScheduledTaskToTray(key, store.state().revision))
        assertEquals(tomorrow, store.api.widgetTip(pointTime, campusZone).events.single().target.key)
        val moved = pointTime.plusSeconds(300).toEpochMilli()
        store.apply(PlannerCommand.SetOccurrenceOverride(key, EditScope.THIS, OccurrenceEdit.MoveThis(ExactInterval(moved, moved))))
        val rescheduled = store.api.widgetTip(pointTime, campusZone).events.single().target
        assertEquals(key, rescheduled.key)
        assertEquals(moved, rescheduled.startMillis)
        store.apply(PlannerCommand.SetOccurrenceOverride(key, EditScope.THIS, OccurrenceEdit.Cancel))
        assertEquals(tomorrow, store.api.widgetTip(pointTime, campusZone).events.single().target.key)
    }

    @Test fun tipChangesGreetingAtCivilBoundariesAndEmptyRefreshReplacesDetailClick() = runBlocking {
        for ((hour, next) in listOf(0 to 5, 5 to 12, 12 to 14, 14 to 18, 18 to 22, 22 to 24)) {
            val at = monday.atStartOfDay(campusZone).plusHours(hour.toLong()).toInstant()
            val tip = store.api.widgetTip(at, campusZone)
            assertTrue(tip.events.isEmpty())
            assertEquals(monday.atStartOfDay(campusZone).plusHours(next.toLong()).toInstant().toEpochMilli(), tip.nextRefresh)
            if (hour != 0) assertNotEquals(tip.tip!!.greeting, store.api.widgetTip(at.minusMillis(1), campusZone).tip!!.greeting)
        }
        val start = monday.atTime(10, 0).atZone(campusZone)
        store.apply(TaskAdd(TaskInput("Detail target", ref = "t")), exact("@t", start.toOffsetDateTime(), 10))
        val at = start.toInstant()
        val data = store.api.widgetTip(at, campusZone)
        store.apply(PlannerCommand.SetOccurrenceCompletion(data.events.single().target.key, true))
        val cleared = store.api.widgetTip(at, campusZone)
        assertTrue(cleared.events.isEmpty())
        inst.runOnMainSync {
            val scaled = context.createConfigurationContext(Configuration().apply { fontScale = 2f })
            var clicked: IntentSender? = null
            val launcher = object : ContextWrapper(scaled) {
                override fun startIntentSender(intent: IntentSender, fillInIntent: Intent?, flagsMask: Int,
                    flagsValues: Int, extraFlags: Int, options: Bundle?) { clicked = intent }
            }
            val options = Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 136)
            }
            val host = FrameLayout(launcher)
            fun render(s: WidgetSnapshot) = widgetViews(launcher, 123, options, s, at.toEpochMilli())
            val root = render(data).apply(launcher, host)
            assertTrue(root.contentDescription.contains("Detail target"))
            assertTrue(root.performClick())
            val detail = PendingIntent.getActivity(context, WIDGET_DETAIL_REQUEST, eventIntent(context, data.events.single().target),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
            assertEquals(requireNotNull(detail).intentSender, clicked)
            render(cleared).reapply(launcher, root)
            assertFalse(root.contentDescription.contains("Detail target"))
            clicked = null
            assertTrue(root.performClick())
            val today = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(android.net.Uri.parse("stacklife://today"))
            val empty = PendingIntent.getActivity(context, WIDGET_DETAIL_REQUEST, today, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
            assertEquals(requireNotNull(empty).intentSender, clicked)
        }
    }

    @Test @SdkSuppress(minSdkVersion = 31)
    fun responsiveTipAtDoubleFontShowsActualTitleAndAbsoluteTimesBeforeLongLocation() = runBlocking {
        val room = "N-17 " + "North annex west corridor ".repeat(4)
        val course = term.meeting(1, 1, "Lab", room, 1, 2)
        store.apply(CourseImport(store.api.stageCourseImport(term, listOf(course))))
        val now = Instant.ofEpochMilli(course.startMillis).minusSeconds(600)
        val snapshot = store.api.widgetTip(now, campusZone)
        for (locale in listOf(Locale.US, Locale.SIMPLIFIED_CHINESE))
            assertDoubleFontTip(snapshot, now, course.startMillis, course.endMillis, locale)
    }

    private fun assertDoubleFontTip(snapshot: WidgetSnapshot, now: Instant, start: Long, end: Long, locale: Locale) {
        val scaled = context.createConfigurationContext(Configuration().apply { setLocale(locale); fontScale = 2f })
        val clock = java.time.format.DateTimeFormatter.ofPattern(
            if (android.text.format.DateFormat.is24HourFormat(scaled)) "HH:mm" else "h:mm a", locale).withZone(campusZone)
        val absolute = "${clock.format(Instant.ofEpochMilli(start))}–${clock.format(Instant.ofEpochMilli(end))}"
        val narrow = SizeF(180f, 136f); val large = SizeF(440f, 350f)
        val options = Bundle().apply { putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(narrow, large)) }
        inst.runOnMainSync {
            val host = AppWidgetHostView(scaled)
            host.updateAppWidget(widgetViews(scaled, 702, options, snapshot, now.toEpochMilli()))
            fun resize(size: SizeF) {
                val density = scaled.resources.displayMetrics.density
                val w = (size.width * density).roundToInt(); val h = (size.height * density).roundToInt()
                host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                host.layout(0, 0, w, h)
            }
            // Check painted lines, not just assigned text/content descriptions. A TextView can
            // report the right text even when a parent clipped it or the last line was ellipsized.
            fun displayed(id: Int, full: Boolean = true): TextView {
                val view = host.findViewById<TextView>(id)
                val layout = requireNotNull(view.layout)
                val label = "${view.text} in ${host.width}×${host.height}"
                assertEquals(label, View.VISIBLE, view.visibility)
                assertTrue(label, layout.lineCount > 0 && view.width > 0 && view.height > 0)
                val last = layout.lineCount - 1
                assertTrue("Vertically clipped: $label; ${layout.lineCount} lines need ${layout.getLineBottom(last)}px in ${view.width}×${view.height}, status/title=${host.findViewById<View>(R.id.widget_event_time).height}/${host.findViewById<View>(R.id.widget_event_title).height}",
                    layout.getLineBottom(last) <= view.height - view.compoundPaddingTop - view.compoundPaddingBottom)
                if (full) {
                    assertEquals(label, view.text.length, layout.getLineEnd(last))
                    for (i in 0..last) {
                        assertEquals("Ellipsis in $label", 0, layout.getEllipsisCount(i))
                        assertTrue("Line exceeds width: $label", layout.getLineWidth(i) <= layout.width + 1f)
                    }
                }
                val rect = Rect(0, 0, view.width, view.height)
                var child: View = view
                while (child !== host) {
                    val parent = child.parent as ViewGroup
                    rect.offset(child.left - parent.scrollX, child.top - parent.scrollY)
                    assertTrue("Parent clips $label at $rect", Rect(0, 0, parent.width, parent.height).contains(rect))
                    child = parent
                }
                return view
            }
            for (size in listOf(narrow, large)) {
                resize(size)
                val title = displayed(R.id.widget_event_title)
                assertEquals("Lab", title.text.toString())
                assertEquals("Host must render at 200%, not merely select the compact layout",
                    android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 15f, scaled.resources.displayMetrics),
                    title.textSize, 1f)
                assertEquals(scaled.getString(if (size == narrow) TipState.SOON.compactLabel else TipState.SOON.label),
                    displayed(R.id.widget_event_time).text.toString())
                assertEquals(absolute, displayed(R.id.widget_tip_time).text.toString())
                if (size == narrow) {
                    assertNull(host.findViewById<View>(R.id.widget_tip_detail))
                    val description = host.findViewById<View>(R.id.widget_root).contentDescription
                    assertTrue(description.contains(scaled.getString(TipState.SOON.label)) && description.contains("N-17"))
                } else {
                    val location = displayed(R.id.widget_tip_detail, full = false)
                    assertTrue(location.text.startsWith("N-17"))
                    assertTrue(location.layout.getEllipsisCount(0) == 0 || location.layout.getEllipsisStart(0) >= "N-17".length)
                    assertTrue(displayed(R.id.widget_tip_header).text.isNotBlank())
                    assertTrue(displayed(R.id.widget_tip_updated).text.contains(clock.format(now)))
                }
            }
        }
    }

    @Test fun emptyDayRefreshUsesNextLocalMidnightEvenOnShortDay() = runBlocking {
        val zone = ZoneId.of("America/New_York")
        val date = LocalDate.of(2026, 3, 8)
        val start = date.atStartOfDay(zone).toInstant()
        assertEquals(start.plusSeconds(23 * 3600L).toEpochMilli(), store.api.widgetDay(start, zone).nextRefresh)
    }

    @Test fun resizingExposesMoreRealRowsAndEmptyUpdateRemovesOldClickTargets() = runBlocking {
        val start = monday.atTime(10, 0).atZone(campusZone)
        repeat(6) { n -> store.apply(TaskAdd(TaskInput("Reading $n", ref = "t")), exact("@t", start.plusMinutes(n.toLong()).toOffsetDateTime(), 5)) }
        val data = store.api.widgetDay(start.toInstant(), campusZone)
        fun render(height: Int, snapshot: WidgetSnapshot, anchor: Int? = null) = widgetViews(context, 123, Bundle().apply {
            if (anchor != null) { putLong(PAGE_DATE, snapshot.date.toEpochDay()); putInt(PAGE_START, anchor) }
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 240)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
        }, snapshot, start.toInstant().toEpochMilli())
        inst.runOnMainSync {
            val host = FrameLayout(context)
            val content = render(138, data).apply(context, host)
            val rows = content.findViewById<LinearLayout>(R.id.widget_rows)
            val small = rows.childCount
            assertTrue(small in 1..5)
            assertTrue(rows.getChildAt(0).contentDescription.contains("Reading"))
            val previous = content.findViewById<View>(R.id.widget_page_back)
            val next = content.findViewById<View>(R.id.widget_page_forward)
            val label = content.findViewById<TextView>(R.id.widget_page)
            assertFalse(previous.isEnabled)
            assertTrue(next.isEnabled)
            assertFalse(label.performClick())
            render(138, data, 100).reapply(context, content)
            assertTrue(previous.isEnabled)
            assertFalse(next.isEnabled)
            assertFalse(next.performClick())
            val pages = 1 + (data.events.size - 1) / small
            assertEquals(context.getString(R.string.widget_page, pages, pages), label.text.toString())
            assertTrue(rows.getChildAt(rows.childCount - 1).contentDescription.contains("Reading 5"))
            render(720, data).reapply(context, content)
            assertEquals(6, rows.childCount)
            assertEquals(View.GONE, content.findViewById<View>(R.id.widget_page).visibility)
            render(720, data.copy(events = emptyList())).reapply(context, content)
            assertEquals(0, rows.childCount)
            assertEquals(View.VISIBLE, content.findViewById<View>(R.id.widget_message).visibility)
            assertFalse(previous.performClick())
            assertNull(previous.contentDescription)
            assertNull(next.contentDescription)
            assertEquals(View.GONE, next.visibility)
        }
    }

    @Test @SdkSuppress(minSdkVersion = 31)
    fun oneWeeklyUpdateResizesBetweenPagesAndGridWithTheirOwnOccurrenceClicks() = runBlocking {
        val meetings = (1..5).map { day -> term.meeting(1, day, "Lab", "R$day", 1, 2) }
        store.apply(CourseImport(store.api.stageCourseImport(term, meetings)))
        val start = Instant.ofEpochMilli(meetings.first().startMillis)
        val week = store.api.widgetWeek(store.api.observe(PlannerQuery.Terms).first() as Terms, monday, start, campusZone)
        val scaled = context.createConfigurationContext(Configuration().apply { fontScale = 1f })
        val small = SizeF(240f, 180f)
        val tall = SizeF(270f, 271f)
        val wide = SizeF(560f, 305f)
        inst.runOnMainSync {
            var clicked: IntentSender? = null
            // Observe the IntentSender actually dispatched by Android's row/cell click listener
            // without starting MainActivity against a different database than this fixture.
            val launcher = object : ContextWrapper(scaled) {
                override fun startIntentSender(intent: IntentSender, fillInIntent: Intent?, flagsMask: Int,
                    flagsValues: Int, extraFlags: Int, options: Bundle?) { clicked = intent }
            }
            fun click(view: View, day: Int) {
                val expected = eventIntent(context, week.events.single { it.weekday == day }.target)
                val pending = requireNotNull(PendingIntent.getActivity(context, WIDGET_DETAIL_REQUEST, expected,
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE))
                clicked = null
                assertTrue(view.performClick())
                assertEquals("Wrong occurrence for day $day", pending.intentSender, clicked)
            }
            // Exercise exact host sizes and a many-size host whose equivalent capacities must coalesce.
            for (sizes in listOf(listOf(small, tall, wide), listOf(small, tall, wide) + (1..20).map { SizeF(tall.width + it, tall.height) })) {
                val options = Bundle().apply {
                    putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, ArrayList(sizes))
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 240)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180)
                    putLong(PAGE_DATE, monday.toEpochDay())
                    putInt(PAGE_START, 2)
                }
                val host = AppWidgetHostView(launcher)
                val parcel = Parcel.obtain()
                try {
                    widgetViews(scaled, 123, options, week, start.toEpochMilli()).writeToParcel(parcel, 0)
                    parcel.setDataPosition(0)
                    host.updateAppWidget(RemoteViews.CREATOR.createFromParcel(parcel))
                } finally { parcel.recycle() }
                // One delivery above. Only real host measure/layout below: no new provider update on resize.
                fun resize(size: SizeF): LinearLayout {
                    val density = host.resources.displayMetrics.density
                    val w = (size.width * density).roundToInt()
                    val h = (size.height * density).roundToInt()
                    host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                    host.layout(0, 0, w, h)
                    val rows = host.findViewById<LinearLayout>(R.id.widget_rows)
                    for (i in 0 until rows.childCount) {
                        val row = rows.getChildAt(i)
                        assertTrue("Clipped row $i at $size", row.visibility == View.VISIBLE && row.width > 0 &&
                            row.height > 0 && row.top >= 0 && row.bottom <= rows.height)
                    }
                    return rows
                }
                fun titles(rows: LinearLayout) = (0 until rows.childCount).map {
                    rows.getChildAt(it).findViewById<TextView>(R.id.widget_event_title).text.toString()
                }
                val shortPage = resize(small)
                assertEquals(listOf("Lab · R3"), titles(shortPage))
                click(shortPage.getChildAt(0), 3)
                val tallPage = resize(tall)
                assertEquals(listOf("Lab · R1", "Lab · R2", "Lab · R3"), titles(tallPage))
                click(tallPage.getChildAt(1), 2)
                val grid = resize(wide)
                assertEquals(2, grid.childCount) // weekday names + one occupied band
                val thursday = (grid.getChildAt(1) as LinearLayout).getChildAt(3) as TextView
                assertTrue(thursday.text.contains("Lab · R4"))
                assertTrue(thursday.contentDescription.contains("Lab · R4"))
                assertEquals(View.GONE, host.findViewById<View>(R.id.widget_page).visibility)
                click(thursday, 4)
                assertEquals(listOf("Lab · R3"), titles(resize(small)))
            }
        }
    }

    @Test @SdkSuppress(minSdkVersion = 31)
    fun manyDistinctPageCapacitiesStayWithinTwoFullGridsOnTheWire() = runBlocking {
        // Full-length provider fields and every cell occupied; empty cells understate Binder cost.
        val meetings = (1..7).flatMap { day -> (1..8).map { period ->
            term.meeting(1, day, "$day-$period".padEnd(256, 'T'), "Room".padEnd(256, 'R'), period, period)
        } }
        store.apply(CourseImport(store.api.stageCourseImport(term, meetings)))
        val start = Instant.ofEpochMilli(meetings.first().startMillis)
        val week = store.api.widgetWeek(store.api.observe(PlannerQuery.Terms).first() as Terms, monday, start, campusZone)
        assertEquals(56, week.events.size)
        val scaled = context.createConfigurationContext(Configuration().apply { fontScale = 1f })
        fun bytes(sizes: List<SizeF>): Int {
            val options = Bundle().apply { putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, ArrayList(sizes)) }
            val parcel = Parcel.obtain()
            return try {
                widgetViews(scaled, 123, options, week, start.toEpochMilli()).writeToParcel(parcel, 0)
                parcel.dataSize()
            } finally { parcel.recycle() }
        }
        val previousBudget = bytes(listOf(SizeF(560f, 700f), SizeF(700f, 700f)))
        val many = bytes((1..20).map { SizeF(270f, 108f + 48 * it) } +
            (1..8).map { SizeF(560f, 164f + 57 * it) })
        assertTrue("Many-size update: $many bytes; two dense grids: $previousBudget", many <= previousBudget)
    }

    @Test fun timelineUsesStableKeysAcrossTiesAndFindsDistantEventsInBothDirections() = runBlocking {
        val midnight = monday.atStartOfDay(campusZone)
        val pivot = midnight.plusMinutes(5).toInstant()
        store.apply(TaskAdd(TaskInput("Overnight", ref = "t")), exact("@t", midnight.minusMinutes(15).toOffsetDateTime(), 60))
        val simultaneous = midnight.plusMonths(3).withHour(12).toOffsetDateTime()
        (0..20).chunked(7).forEach { group ->
            val commands = buildList<PlannerCommand> { for (i in group) {
                add(TaskAdd(TaskInput("Same title", ref = "t$i")))
                add(exact("@t$i", simultaneous, 30))
            } }
            store.apply(*commands.toTypedArray())
        }
        val first = store.api.widgetTimeline(pivot, campusZone, null, 20)
        assertEquals(20, first.events.size)
        assertEquals("Overnight", first.events.first().title)
        assertTrue(first.events.first().ongoing(pivot.toEpochMilli()))
        val firstPage = requireNotNull(first.timeline)
        val position = firstPage.position
        assertFalse(firstPage.previous)
        assertTrue(firstPage.next)
        assertEquals(midnight.plusMinutes(45).toInstant().toEpochMilli(), first.nextRefresh)
        val second = store.api.widgetTimeline(pivot.plusSeconds(1), campusZone,
            position.copy(boundary = position.last, direction = PageDirection.FORWARD), 20)
        assertEquals(2, second.events.size)
        val secondPage = requireNotNull(second.timeline)
        assertTrue(secondPage.previous)
        assertFalse(secondPage.next)
        assertEquals(22, (first.events + second.events).map { it.target.key }.distinct().size)
        assertEquals(first.nextRefresh, second.nextRefresh)
        val back = store.api.widgetTimeline(pivot.plusSeconds(2), campusZone,
            secondPage.position.copy(boundary = secondPage.position.first, direction = PageDirection.BACKWARD), 20)
        assertEquals(first.events, back.events)
        store.reopen()
        val refreshed = store.api.widgetTimeline(pivot.plusSeconds(3), campusZone, secondPage.position, 1)
        assertEquals(second.events.first(), refreshed.events.single())
        assertEquals(position.pivot, refreshed.timeline!!.position.pivot)
        store.apply(TaskAdd(TaskInput("Unscheduled")))
        val reset = store.api.widgetTimeline(pivot.plusSeconds(4), campusZone, secondPage.position, 1)
        assertEquals("Overnight", reset.events.single().title)
        val resetPosition = requireNotNull(reset.timeline).position
        assertNull(resetPosition.boundary)
        assertNotEquals(position.revision, resetPosition.revision)
        val after = store.api.widgetTimeline(Instant.ofEpochMilli(first.nextRefresh), campusZone, position, 1)
        assertEquals(simultaneous.toInstant().toEpochMilli(), after.events.single().target.startMillis)
        assertNotEquals(position.token, after.timeline!!.position.token)
    }

    @Test fun narrowRtlTimelineKeepsItsTargetsAndFitsOneLargeTypeRow() = runBlocking {
        val zone = ZoneId.of("UTC")
        val start = monday.atTime(9, 0).atZone(zone)
        repeat(3) { store.apply(TaskAdd(TaskInput("Read chapter $it", ref = "t")),
            exact("@t", start.plusDays(it.toLong()).toOffsetDateTime(), 45)) }
        val now = start.toInstant().minusSeconds(10)
        val snapshot = store.api.widgetTimeline(now, zone, null, 3)
        val scaled = context.createConfigurationContext(Configuration().apply {
            fontScale = 2f
            setLayoutDirection(java.util.Locale.forLanguageTag("ar"))
        })
        val opts = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 136)
        }
        inst.runOnMainSync {
            val content = widgetViews(scaled, 913, opts, snapshot, now.toEpochMilli()).apply(scaled, FrameLayout(scaled))
            content.layoutDirection = View.LAYOUT_DIRECTION_RTL
            val density = scaled.resources.displayMetrics.density
            fun dp(value: Int) = (value * density).roundToInt()
            content.measure(View.MeasureSpec.makeMeasureSpec(dp(180), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(136), View.MeasureSpec.EXACTLY))
            content.layout(0, 0, dp(180), dp(136))
            val next = content.findViewById<View>(R.id.widget_forward)
            val previous = content.findViewById<View>(R.id.widget_back)
            assertTrue(next.isEnabled && !previous.isEnabled)
            assertTrue(next.left < previous.left)
            for (button in listOf(next, previous)) assertTrue(button.width >= dp(48) && button.height >= dp(48))
            val rows = content.findViewById<LinearLayout>(R.id.widget_rows)
            assertEquals(1, rows.childCount)
            val row = rows.getChildAt(0)
            assertTrue(row.height >= dp(48) && row.bottom <= rows.height)
            assertNotNull(row.findViewById<View>(R.id.widget_circle))
            assertTrue(row.contentDescription.contains("Read chapter 0"))
            val time = row.findViewById<TextView>(R.id.widget_event_time)
            assertTrue(time.top < row.findViewById<TextView>(R.id.widget_event_title).top)
            assertTrue(time.text.contains(scaled.getString(R.string.widget_minutes, 45)))
        }
    }

    @Test fun timelinePointAtPivotAppearsOnceAndExpiresWithoutASecondTick() = runBlocking {
        val start = monday.atTime(10, 0).atZone(campusZone)
        store.apply(TaskAdd(TaskInput("Point", ref = "p")), exact("@p", start.toOffsetDateTime(), 0))
        val now = start.toInstant()
        val snapshot = store.api.widgetTimeline(now, campusZone, null, 3)
        assertEquals("Point", snapshot.events.single().title)
        assertEquals(now.toEpochMilli() + 1, snapshot.nextRefresh)
        val empty = store.api.widgetTimeline(now.plusMillis(1), campusZone, snapshot.timeline!!.position, 3)
        assertTrue(empty.events.isEmpty())
    }
}

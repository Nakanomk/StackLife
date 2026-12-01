package io.github.nakanomk.stacklife.widget

import android.Manifest
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.planner.OccurrenceKey
import io.github.nakanomk.stacklife.planner.OccurrenceCursor
import io.github.nakanomk.stacklife.planner.storageKey
import io.github.nakanomk.stacklife.reminders.ReminderTarget
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** On the disposable emulator: bind genuine system ids and receive the provider's Binder-delivered views.
 * Does not seed, clear, or edit the application's planner. Never run on the user's ordinary installed package.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class BoundWidgetHostTest {
    @Test fun allProvidersPublishAndStaleControlsCannotPageOtherInstances() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val manager = AppWidgetManager.getInstance(context)
        val host = AppWidgetHost(context, 0x534C5739)
        val providers = manager.getInstalledProvidersForPackage(context.packageName, null).associateBy { it.provider }
        fun bind(type: Class<*>): Pair<Int, AppWidgetHostView> {
            val info = requireNotNull(providers[ComponentName(context, type)])
            val both = android.appwidget.AppWidgetProviderInfo.RESIZE_HORIZONTAL or android.appwidget.AppWidgetProviderInfo.RESIZE_VERTICAL
            assertEquals(both, info.resizeMode and both)
            assertNotEquals(0, info.previewImage)
            if (Build.VERSION.SDK_INT >= 31) assertNotEquals(0, info.previewLayout)
            val id = host.allocateAppWidgetId()
            inst.uiAutomation.adoptShellPermissionIdentity(Manifest.permission.BIND_APPWIDGET)
            try {
                assertTrue(manager.bindAppWidgetIdIfAllowed(id, info.provider, Bundle().apply {
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 260)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 210)
                }))
            } finally { inst.uiAutomation.dropShellPermissionIdentity() }
            lateinit var view: AppWidgetHostView
            inst.runOnMainSync { view = host.createView(context, id, info) }
            return id to view
        }
        fun eventually(predicate: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 5_000
            do {
                var done = false
                inst.runOnMainSync { done = predicate() }
                if (done) return
                SystemClock.sleep(40)
            } while (SystemClock.uptimeMillis() < deadline)
            fail("System host did not receive the expected widget state")
        }
        try {
            host.startListening()
            val (todayId, today) = bind(TodayWidgetProvider::class.java)
            val (secondTodayId, _) = bind(TodayWidgetProvider::class.java)
            val (firstId, firstWeek) = bind(WeekWidgetProvider::class.java)
            val (secondId, secondWeek) = bind(WeekWidgetProvider::class.java)
            val (timelineId, timeline) = bind(TimelineWidgetProvider::class.java)
            val (secondTimelineId, _) = bind(TimelineWidgetProvider::class.java)
            eventually {
                today.findViewById<TextView>(R.id.widget_title)?.text?.let { it.isNotEmpty() && it != "StackLife" } == true &&
                    timeline.findViewById<TextView>(R.id.widget_title)?.text?.let { it.isNotEmpty() && it != "StackLife" } == true &&
                    WidgetPositions.get(context, timelineId) != null && WidgetPositions.get(context, secondTimelineId) != null &&
                    listOf(firstWeek, secondWeek).all { it.findViewById<View>(R.id.widget_week_bar)?.visibility == View.VISIBLE }
            }
            assertNotEquals(WidgetPositions.get(context, timelineId)!!.token, WidgetPositions.get(context, secondTimelineId)!!.token)
            inst.runOnMainSync { assertTrue(firstWeek.findViewById<View>(R.id.widget_current).performClick()) }
            eventually { manager.getAppWidgetOptions(firstId).containsKey(PICKED_WEEK) }
            assertEquals(FOLLOW, manager.getAppWidgetOptions(firstId).getLong(PICKED_WEEK))
            assertFalse(manager.getAppWidgetOptions(secondId).containsKey(PICKED_WEEK))

            // Publish synthetic rows to these real host ids, not to the user's planner. Exercise the
            // immutable buttons dispatched by the host, including a view still cached after midnight.
            val now = Instant.now()
            val zone = ZoneId.systemDefault()
            val date = now.atZone(zone).toLocalDate()
            val rows = (0..8).map {
                val start = now.plusSeconds(600L + it * 60).toEpochMilli()
                WidgetEvent(ReminderTarget(OccurrenceKey.Schedule("fixture-$it"), start), start, "Page fixture $it", false)
            }
            fun publish(dateShown: LocalDate) {
                manager.updateAppWidget(todayId, widgetViews(context, todayId, manager.getAppWidgetOptions(todayId),
                    WidgetSnapshot(dateShown, zone, rows, Long.MAX_VALUE), now.toEpochMilli()))
                eventually { today.findViewById<View>(R.id.widget_item)?.contentDescription?.contains("Page fixture") == true }
                inst.runOnMainSync { assertTrue(today.findViewById<View>(R.id.widget_page_forward).performClick()) }
            }
            publish(date.minusDays(1))
            eventually { today.findViewById<View>(R.id.widget_item)?.contentDescription?.contains("Page fixture") != true }
            assertEquals(-1, manager.getAppWidgetOptions(todayId).getInt(PAGE_START, -1))
            publish(date)
            eventually { manager.getAppWidgetOptions(todayId).getInt(PAGE_START, -1) in 1 until rows.size }
            assertEquals(date.toEpochDay(), manager.getAppWidgetOptions(todayId).getLong(PAGE_DATE))
            assertEquals(-1, manager.getAppWidgetOptions(secondTodayId).getInt(PAGE_START, -1))

            // A smaller host must advance past the last DISPLAYED row, not the last row fetched
            // for the largest host size. The next Binder update comes from the real provider.
            val pos = requireNotNull(WidgetPositions.get(context, timelineId))
            val other = requireNotNull(WidgetPositions.get(context, secondTimelineId))
            val events = rows.map { it.copy(cursor = OccurrenceCursor(it.target.startMillis, it.end, it.target.key.storageKey(), pos.revision)) }
            manager.updateAppWidget(timelineId, widgetViews(context, timelineId, manager.getAppWidgetOptions(timelineId),
                WidgetSnapshot(date, zone, events, pos.expires, timeline = TimelinePage(pos, false, true)), now.toEpochMilli()))
            eventually { timeline.findViewById<View>(R.id.widget_item)?.contentDescription?.contains("Page fixture") == true }
            var edge: OccurrenceCursor? = null
            inst.runOnMainSync {
                val visible = timeline.findViewById<android.view.ViewGroup>(R.id.widget_rows).childCount
                assertTrue(visible in 1 until events.size)
                edge = events[visible - 1].cursor
                assertTrue(timeline.findViewById<View>(R.id.widget_forward).performClick())
            }
            eventually { WidgetPositions.get(context, timelineId)?.boundary == edge &&
                timeline.findViewById<View>(R.id.widget_current)?.isEnabled == true }
            assertEquals(other.token, WidgetPositions.get(context, secondTimelineId)?.token)
            inst.runOnMainSync { assertTrue(timeline.findViewById<View>(R.id.widget_current).performClick()) }
            eventually { WidgetPositions.get(context, timelineId)?.let { it.boundary == null && it.token != pos.token } == true }
        } finally {
            host.stopListening()
            host.deleteHost()
        }
    }
}

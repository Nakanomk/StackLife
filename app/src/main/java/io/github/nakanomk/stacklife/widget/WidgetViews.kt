package io.github.nakanomk.stacklife.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import io.github.nakanomk.stacklife.MainActivity
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.i18n.AppLanguage
import io.github.nakanomk.stacklife.planner.OccurrenceKey
import io.github.nakanomk.stacklife.planner.OccurrenceCursor
import io.github.nakanomk.stacklife.planner.PageDirection
import io.github.nakanomk.stacklife.reminders.ReminderTarget
import io.github.nakanomk.stacklife.workspace.symbolResource
import io.github.nakanomk.stacklife.reminders.uri
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.max

internal const val FOLLOW = Long.MIN_VALUE
internal const val PICKED_WEEK = "stacklife.week.monday"
internal const val PAGE_DATE = "stacklife.page.date"
internal const val PAGE_START = "stacklife.page.start"
internal const val CONTROL = "io.github.nakanomk.stacklife.widget.CONTROL"
internal const val REFRESH = "io.github.nakanomk.stacklife.widget.REFRESH"

internal data class WidgetSize(val width: Int, val height: Int) {
    fun grid(scale: Float) = width >= 7 * max(48f, 48f * scale) + 20 && height >= max(216f, 216f * scale)
    fun capacity(scale: Float, week: Boolean, grid: Boolean): Int {
        val header = 8 + max(48f, 25f * scale) + (if (week) max(48f, 20f * scale) else 0f) +
            (if (grid) max(48f, 6 + 34f * scale) else 0f)
        val row = if (grid) max(48f, 6 + 51f * scale) else max(48f, 6 + 40f * scale)
        return ((height - header) / row).toInt().coerceIn(1, if (grid) 8 else 20)
    }
}

internal fun widgetPage(anchor: Int, count: Int, capacity: Int): Int =
    anchor.coerceIn(0, max(0, count - 1)) / capacity

// Extras do not distinguish PendingIntents. A notification opening the same occurrence uses 0.
internal const val WIDGET_DETAIL_REQUEST = 0x5357

internal fun eventIntent(context: Context, target: ReminderTarget): Intent =
    Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(target.uri())
        .putExtra("io.github.nakanomk.stacklife.OPEN_WIDGET_DETAIL", true)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

private fun control(context: Context, id: Int, verb: String, value: Long, date: LocalDate): PendingIntent? {
    if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return null
    val uri = Uri.Builder().scheme("stacklife-widget").authority("control").appendPath(id.toString())
        .appendPath(verb).appendPath(value.toString()).appendPath(date.toEpochDay().toString()).build()
    return PendingIntent.getBroadcast(context, 0, Intent(context, WidgetRefreshReceiver::class.java).setAction(CONTROL).setData(uri),
        PendingIntent.FLAG_IMMUTABLE)
}

private fun timelineControl(context: Context, id: Int, page: TimelinePosition, action: String, cursor: OccurrenceCursor? = null): PendingIntent? {
    if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return null
    val uri = Uri.Builder().scheme("stacklife-widget").authority("control").appendPath(id.toString())
        .appendPath("timeline").appendPath(action).appendQueryParameter("token", page.token)
    if (cursor != null) uri.appendQueryParameter("start", cursor.startMillis.toString()).appendQueryParameter("end", cursor.endMillis.toString())
        .appendQueryParameter("key", cursor.stableKey)
    return PendingIntent.getBroadcast(context, 0, Intent(context, WidgetRefreshReceiver::class.java).setAction(CONTROL).setData(uri.build()),
        PendingIntent.FLAG_IMMUTABLE)
}

/** Small responsive layouts use a prefix (or a suffix when paging back) of this one bounded query. */
internal fun timelineCapacity(options: Bundle, scale: Float): Int {
    @Suppress("DEPRECATION")
    val height = if (Build.VERSION.SDK_INT >= 31) options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
        ?.asSequence()?.filter { it.width > 0 && it.height > 0 }?.maxOfOrNull { it.height.toInt() } else null
    return WidgetSize(0, height ?: options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT).takeIf { it > 0 } ?: 160)
        .capacity(scale, false, false)
}

internal fun widgetInk(background: Int): Int = if (Color.luminance(background) > .1791288f) Color.BLACK else Color.WHITE

private data class WidgetFit(val grid: Boolean, val capacity: Int) {
    // A list row sends a separate time and icon in addition to the text/description/click of a
    // grid cell. Charge it two slots; a grid band contains its container and seven cells.
    val viewCount get() = 1 + if (grid) (capacity + 1) * 8 else capacity * 2
}

private const val MAX_LAYOUTS = 16 // AOSP RemoteViews.MAX_INIT_VIEW_COUNT
private const val MAX_VIEWS = 2 * (1 + 9 * 8) // No larger a tree than the old two full eight-band grids.

private class SizeTier(val height: Float) {
    var list: WidgetFit? = null
    var grid: WidgetFit? = null
    var gridHeight = Float.POSITIVE_INFINITY
    val layoutCount: Int get() = (if (list == null) 0 else 1) + (if (grid == null) 0 else 1)
    val viewCount: Int get() = (list?.viewCount ?: 0) + (grid?.viewCount ?: 0)

    fun include(fit: WidgetFit, atHeight: Float) {
        if (fit.grid) {
            if (grid == null || fit.capacity < grid!!.capacity) grid = fit
            gridHeight = minOf(gridHeight, atHeight)
        } else if (list == null || fit.capacity < list!!.capacity) list = fit
    }

    fun absorb(next: SizeTier) {
        next.list?.let { include(it, next.height) }
        next.grid?.let { include(it, next.gridHeight) }
    }

    // Capacities are nondecreasing with height within each mode. Missing modes cost no rows.
    fun lostRows(next: SizeTier): Int =
        (if (list != null && next.list != null) next.list!!.capacity - list!!.capacity else 0) +
        (if (grid != null && next.grid != null) (next.grid!!.capacity - grid!!.capacity) * 7 else 0)
}

private fun boundedLayouts(sizes: Map<SizeF, WidgetFit>): Map<SizeF, WidgetFit> {
    if (sizes.size <= MAX_LAYOUTS && sizes.values.sumOf { it.viewCount } <= MAX_VIEWS) return sizes

    val byHeight = sortedMapOf<Float, SizeTier>()
    var minWidth = Float.POSITIVE_INFINITY
    var gridWidth = Float.POSITIVE_INFINITY
    for ((size, fit) in sizes) {
        byHeight.getOrPut(size.height) { SizeTier(size.height) }.include(fit, size.height)
        minWidth = minOf(minWidth, size.width)
        if (fit.grid) gridWidth = minOf(gridWidth, size.width)
    }
    val tiers = mutableListOf<SizeTier>()
    for (tier in byHeight.values) {
        val last = tiers.lastOrNull()
        if (last != null && last.lostRows(tier) == 0) last.absorb(tier) else tiers.add(tier)
    }
    while (tiers.sumOf { it.layoutCount } > MAX_LAYOUTS || tiers.sumOf { it.viewCount } > MAX_VIEWS) {
        // Merge down, preferentially keeping the tallest layout and losing the fewest rows/cells.
        val i = (1..max(1, tiers.lastIndex - 1)).minBy { tiers[it - 1].lostRows(tiers[it]) }
        tiers[i - 1].absorb(tiers.removeAt(i))
    }
    return buildMap {
        for (tier in tiers) {
            // The grid key must be at least as close on BOTH axes as this tier's list key;
            // otherwise Android may choose a nearby narrow list even for a wide grid host.
            tier.list?.let { put(SizeF(minWidth, tier.height), it) }
            tier.grid?.let { put(SizeF(gridWidth, tier.gridHeight), it) }
        }
    }
}

/** For S+ the host itself selects its real size. No guessing the orientation from the largest stretchable option. */
internal fun widgetViews(context: Context, id: Int, options: Bundle, snapshot: WidgetSnapshot, now: Long): RemoteViews {
    val scale = context.resources.configuration.fontScale
    val week = snapshot.week != null
    val bands by lazy(LazyThreadSafetyMode.NONE) { weeklyBands(snapshot.events) }
    fun fit(size: WidgetSize): WidgetFit {
        if (snapshot.tip != null) return WidgetFit(false, when {
            size.width < 132 * scale -> 1
            size.height >= 158 * scale -> 3
            size.height >= 116 * scale -> 2
            else -> 1
        })
        val grid = week && snapshot.events.isNotEmpty() && size.grid(scale)
        val count = if (grid) bands.size else snapshot.events.size
        return WidgetFit(grid, minOf(size.capacity(scale, week, grid), count.coerceAtLeast(1)))
    }
    fun render(fit: WidgetFit) = if (snapshot.tip != null) renderTip(context, id, snapshot, now, fit.capacity)
        else renderSize(context, id, options, snapshot, now, fit, if (fit.grid) bands else emptyList())
    if (Build.VERSION.SDK_INT >= 31) {
        @Suppress("DEPRECATION")
        val sizes = options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
            ?.asSequence()?.filter { it.width > 0 && it.height > 0 }
            ?.associateWith { fit(WidgetSize(it.width.toInt(), it.height.toInt())) }
        if (!sizes.isNullOrEmpty()) return RemoteViews(boundedLayouts(sizes).mapValues { render(it.value) })
    }
    // Legacy launchers provide only cell bounds. Use their conservative minimum rather than maximum resize size.
    return render(fit(WidgetSize(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 230,
        options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT).takeIf { it > 0 } ?: if (week) 240 else 160)))
}

/** Each responsive variant owns its displayed boundaries, including a backward page's suffix. */
private fun navigation(root: RemoteViews, context: Context, id: Int, options: Bundle, snapshot: WidgetSnapshot,
    now: Long, count: Int, capacity: Int, header: String): IntRange {
    val week = snapshot.week
    val timeline = snapshot.timeline
    val rows = snapshot.events
    fun button(view: Int, visible: Boolean, action: PendingIntent?, label: Int) {
        root.setViewVisibility(view, if (visible) View.VISIBLE else View.GONE)
        root.setBoolean(view, "setEnabled", action != null)
        root.setInt(view, "setImageAlpha", if (action == null) 72 else 255)
        root.setContentDescription(view, if (visible && action != null) context.getString(label) else null)
        root.setOnClickPendingIntent(view, action)
    }
    val manual = options.getInt(PAGE_START, -1).takeIf { it >= 0 && options.getLong(PAGE_DATE, FOLLOW) == snapshot.date.toEpochDay() }
    val anchor = manual ?: if (week == null && timeline == null) rows.indexOfFirst { !it.done && (it.end > now || it.target.startMillis >= now) }
        .takeIf { it >= 0 } ?: rows.lastIndex else 0
    val page = widgetPage(anchor, count, capacity)
    val pages = if (count == 0) 0 else 1 + (count - 1) / capacity
    val pageBar = timeline == null && pages > 1
    root.setViewVisibility(R.id.widget_page, if (pageBar) View.VISIBLE else View.GONE)
    root.setTextViewText(R.id.widget_page, if (pageBar) context.getString(R.string.widget_page, page + 1, pages) else "")
    root.setContentDescription(R.id.widget_page, null)
    root.setOnClickPendingIntent(R.id.widget_page, null)
    fun pageStep(step: Int): PendingIntent? = if (!pageBar || page + step !in 0 until pages) null else
        control(context, id, "page", ((page + step) * capacity).toLong(), snapshot.date)
    button(R.id.widget_page_back, pageBar, pageStep(-1), R.string.widget_previous_page)
    button(R.id.widget_page_forward, pageBar, pageStep(1), R.string.widget_next_page)

    val startRow = when {
        timeline == null -> page * capacity
        timeline.position.direction == PageDirection.BACKWARD -> max(0, count - capacity)
        else -> 0
    }
    val range = startRow until minOf(startRow + capacity, count)
    val earlier = timeline != null && (timeline.previous || startRow > 0)
    val later = timeline != null && (timeline.next || range.last < count - 1)
    val timelineBar = timeline != null && (earlier || later || timeline.position.boundary != null)
    root.setViewVisibility(R.id.widget_title, if (timelineBar) View.GONE else View.VISIBLE)
    root.setViewVisibility(R.id.widget_week_bar, if (week != null || timelineBar) View.VISIBLE else View.GONE)
    val back = week?.previous?.let { control(context, id, "week", it.toEpochDay(), snapshot.date) }
        ?: if (earlier) rows.getOrNull(range.first)?.cursor?.let { timelineControl(context, id, timeline!!.position, "earlier", it) } else null
    val forward = week?.next?.let { control(context, id, "week", it.toEpochDay(), snapshot.date) }
        ?: if (later) rows.getOrNull(range.last)?.cursor?.let { timelineControl(context, id, timeline!!.position, "later", it) } else null
    button(R.id.widget_back, week != null || timelineBar, back, if (week != null) R.string.widget_previous_week else R.string.widget_previous_page)
    button(R.id.widget_forward, week != null || timelineBar, forward, if (week != null) R.string.widget_next_week else R.string.widget_next_page)
    val home = when {
        week != null -> control(context, id, "week", FOLLOW, snapshot.date)
        timelineBar && timeline!!.position.boundary != null -> timelineControl(context, id, timeline.position, "now")
        else -> null
    }
    root.setTextViewText(R.id.widget_current, when {
        week != null -> context.getString(R.string.widget_this_week)
        timelineBar -> if (home == null) header else context.getString(R.string.widget_back_now)
        else -> ""
    })
    root.setBoolean(R.id.widget_current, "setEnabled", home != null)
    root.setOnClickPendingIntent(R.id.widget_current, home)
    return range
}

private fun renderSize(context: Context, id: Int, options: Bundle, snapshot: WidgetSnapshot, now: Long,
    fit: WidgetFit, bands: List<List<WidgetEvent?>>): RemoteViews {
    fun views(layout: Int) = RemoteViews(context.packageName, layout)
    val root = views(R.layout.widget_schedule)
    // Hosts may reapply a full update to their old hierarchy, including when the last item is removed.
    root.removeAllViews(R.id.widget_rows)
    val timeline = snapshot.timeline
    val week = snapshot.week
    val rows = snapshot.events
    val locale = AppLanguage.locale
    val grid = fit.grid
    val clock = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", locale).withZone(snapshot.zone)
    val date = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMd"), locale)
    val day = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "EEEMd"), locale)
    val header = if (timeline != null) context.getString(R.string.widget_timeline)
    else if (week == null) "${context.getString(R.string.widget_today)} · ${day.format(snapshot.date)}" else {
        val range = "${date.format(snapshot.date)}–${date.format(snapshot.date.plusDays(6))}"
        week.number?.let { context.getString(R.string.widget_week_label, it, range) } ?: range
    }
    root.setTextViewText(R.id.widget_title, header)
    val count = if (grid) bands.size else rows.size
    val range = navigation(root, context, id, options, snapshot, now, count, fit.capacity, header)
    root.setViewVisibility(R.id.widget_message, if (count == 0) View.VISIBLE else View.GONE)
    if (count == 0) {
        val message = when {
            timeline != null -> R.string.widget_timeline_empty
            week == null -> R.string.widget_day_empty
            !week.hasTerms -> R.string.widget_no_term
            week.number == null -> R.string.widget_outside_term
            else -> R.string.widget_week_empty
        }
        root.setTextViewText(R.id.widget_message, context.getString(message))
        return root
    }
    fun event(view: RemoteViews, viewId: Int, item: WidgetEvent, compact: Boolean) {
        val start = clock.format(Instant.ofEpochMilli(item.target.startMillis))
        val whenText = when {
            timeline != null -> {
                val dateTime = day.format(Instant.ofEpochMilli(item.target.startMillis).atZone(snapshot.zone))
                val elapsed = item.end - item.target.startMillis
                when {
                    elapsed == 0L -> "$dateTime · $start"
                    elapsed % 60_000L == 0L -> "$dateTime · $start · ${context.getString(R.string.widget_minutes, elapsed / 60_000L)}"
                    else -> {
                        val seconds = java.text.NumberFormat.getNumberInstance(locale).format(elapsed / 1_000.0)
                        "$dateTime · $start · ${context.getString(R.string.widget_seconds, seconds)}"
                    }
                }
            }
            else -> {
                val time = if (item.target.startMillis == item.end) start else "$start–${clock.format(Instant.ofEpochMilli(item.end))}"
                if (week == null) time else "${day.format(snapshot.date.plusDays(item.weekday - 1L))} $time"
            }
        }
        val state = when {
            item.done -> context.getString(R.string.widget_done)
            week == null && item.ongoing(now) -> context.getString(R.string.widget_now)
            else -> null
        }
        // Only the launcher excerpt crosses Binder; the detail route retains the full task title.
        val excerpt = if (item.title.length <= 256) item.title else item.title.take(255) + "…"
        val title = if (item.room.isBlank()) excerpt else "$excerpt · ${item.room}"
        val course = item.target.key is OccurrenceKey.Course
        val kind = context.getString(if (course) R.string.widget_class else R.string.widget_event)
        if (compact) {
            view.setTextViewText(viewId, if (state == null) "$start\n$title" else "$start · $state\n$title")
            item.courseColorArgb?.let {
                view.setInt(viewId, "setBackgroundColor", it)
                view.setTextColor(viewId, widgetInk(it))
            }
        } else {
            view.setTextViewText(R.id.widget_event_title, title)
            view.setTextViewText(R.id.widget_event_time, if (state == null) whenText else "$whenText · $state")
            val symbol = item.taskIcon?.let(::symbolResource) ?: if (course) R.drawable.ic_calendar_view_week else R.drawable.ic_schedule
            if (timeline == null) {
                view.setImageViewResource(R.id.widget_event_icon, symbol)
                if (item.courseColorArgb != null) {
                    view.setViewVisibility(R.id.widget_marker, View.VISIBLE)
                    view.setInt(R.id.widget_marker, "setBackgroundColor", item.courseColorArgb)
                }
            } else {
                val circle = item.courseColorArgb ?: context.getColor(R.color.widget_accent)
                view.setImageViewIcon(R.id.widget_circle, Icon.createWithResource(context, R.drawable.widget_circle).setTint(circle))
                view.setImageViewIcon(R.id.widget_event_icon, Icon.createWithResource(context, symbol).setTint(widgetInk(circle)))
            }
        }
        view.setContentDescription(viewId, listOfNotNull(kind, title, whenText, state).joinToString(", "))
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) view.setOnClickPendingIntent(viewId,
            PendingIntent.getActivity(context, WIDGET_DETAIL_REQUEST, eventIntent(context, item.target), PendingIntent.FLAG_IMMUTABLE))
    }
    if (grid) {
        fun band(make: (Int, RemoteViews) -> Unit) {
            val band = views(R.layout.widget_band)
            repeat(7) { i ->
                val cell = views(R.layout.widget_cell)
                make(i, cell)
                band.addView(R.id.widget_cells, cell)
            }
            root.addView(R.id.widget_rows, band)
        }
        band { i, cell ->
            val d = snapshot.date.plusDays(i.toLong())
            cell.setTextViewText(R.id.widget_cell, "${d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, locale)}\n${d.dayOfMonth}")
            cell.setContentDescription(R.id.widget_cell, day.format(d))
        }
        for (row in range) band { i, cell -> bands[row][i]?.let { event(cell, R.id.widget_cell, it, true) } }
    } else for (row in range) {
        val view = views(if (timeline == null) R.layout.widget_event else R.layout.widget_timeline_event)
        event(view, R.id.widget_item, rows[row], false)
        root.addView(R.id.widget_rows, view)
    }
    return root
}

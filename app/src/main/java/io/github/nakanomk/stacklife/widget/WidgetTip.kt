package io.github.nakanomk.stacklife.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.text.format.DateFormat
import android.view.View
import android.widget.RemoteViews
import io.github.nakanomk.stacklife.MainActivity
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.planner.DayPlan
import io.github.nakanomk.stacklife.planner.OccurrenceKey
import io.github.nakanomk.stacklife.planner.PlannerApi
import io.github.nakanomk.stacklife.planner.PlannerQuery
import io.github.nakanomk.stacklife.planner.UpcomingPage
import io.github.nakanomk.stacklife.workspace.symbolResource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first

internal enum class TipState(val label: Int, val compactLabel: Int) {
    NOW(R.string.widget_tip_now, R.string.widget_tip_compact_now),
    SOON(R.string.widget_tip_soon, R.string.widget_tip_compact_soon),
    NEAR(R.string.widget_tip_near, R.string.widget_tip_compact_near),
    NEXT(R.string.widget_tip_next, R.string.widget_tip_compact_next)
}
internal data class WidgetTip(val greeting: Int, val state: TipState?, val overlap: Boolean, val week: Int?)

/** Greeting and 30/90-minute hierarchy inspired by WadwaitaUp. Upcoming owns carry-in, ties,
 * point expiry and recurrence. Consult just the selected event's day for the overlap annotation. */
internal suspend fun PlannerApi.widgetTip(now: Instant, zone: ZoneId): WidgetSnapshot {
    val millis = now.toEpochMilli()
    val page = observe(PlannerQuery.Upcoming(millis, zone, limit = 1)).first() as UpcomingPage
    val event = page.occurrences.firstOrNull()
    val local = now.atZone(zone)
    val date = local.toLocalDate()
    val hour = local.hour
    val (greeting, nextHour) = when (hour) {
        in 5..11 -> R.string.widget_tip_morning to 12
        in 12..13 -> R.string.widget_tip_noon to 14
        in 14..17 -> R.string.widget_tip_afternoon to 18
        in 18..21 -> R.string.widget_tip_evening to 22
        else -> R.string.widget_tip_night to if (hour < 5) 5 else 24
    }
    val clockBoundary = if (nextHour == 24) date.plusDays(1).atStartOfDay(zone) else date.atTime(nextHour, 0).atZone(zone)
    var boundary = minOf(clockBoundary.toInstant().toEpochMilli(), page.nextRefreshMillis ?: Long.MAX_VALUE)
    val state = event?.let {
        val delta = it.startMillis - millis
        val lead = when { delta > 90 * 60_000L -> 90; delta > 30 * 60_000L -> 30; else -> 0 }
        if (lead != 0) boundary = minOf(boundary, it.startMillis - lead * 60_000L)
        when {
            delta <= 0 -> TipState.NOW
            delta <= 30 * 60_000L -> TipState.SOON
            delta <= 90 * 60_000L -> TipState.NEAR
            else -> TipState.NEXT
        }
    }
    val overlap = event != null && run {
        val day = Instant.ofEpochMilli(maxOf(millis, event.startMillis)).atZone(zone).toLocalDate()
        val plan = observe(PlannerQuery.Day(day, zone)).first() as DayPlan
        plan.revision == page.revision && plan.occurrences.any { it.key == event.key && it.conflicts.isNotEmpty() }
    }
    return WidgetSnapshot(date, zone, page.occurrences.widgetEvents(), boundary,
        tip = WidgetTip(greeting, state, overlap, (event?.key as? OccurrenceKey.Course)?.occurrence?.week))
}

internal fun renderTip(context: Context, id: Int, snapshot: WidgetSnapshot, now: Long, tier: Int): RemoteViews {
    val tip = requireNotNull(snapshot.tip)
    val event = snapshot.events.firstOrNull()
    val locale = context.resources.configuration.locales[0]
    val date = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMd"), locale)
    val clock = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", locale).withZone(snapshot.zone)
    val dateText = date.format(snapshot.date)
    val header = context.getString(tip.greeting) + " · " + (tip.week?.let { context.getString(R.string.widget_week_label, it, dateText) } ?: dateText)
    val state = tip.state?.let { context.getString(it.label) }.orEmpty()
    val absolute = event?.let {
        val start = Instant.ofEpochMilli(it.target.startMillis).atZone(snapshot.zone)
        val end = Instant.ofEpochMilli(it.end).atZone(snapshot.zone)
        val sameDay = start.toLocalDate() == end.toLocalDate()
        val from = (if (!sameDay || start.toLocalDate() != snapshot.date) date.format(start) + " " else "") + clock.format(start)
        if (it.end == it.target.startMillis) from else from + "–" + (if (sameDay) "" else date.format(end) + " ") + clock.format(end)
    }.orEmpty()
    val updated = context.getString(R.string.widget_tip_updated, clock.format(Instant.ofEpochMilli(now)))
    val relative = if (event != null && (event.target.startMillis > now || event.end > now)) {
        val future = event.target.startMillis > now
        val remaining = (if (future) event.target.startMillis else event.end) - now
        context.getString(if (future) R.string.widget_tip_until else R.string.widget_tip_left, (remaining - 1) / 60_000 + 1)
    } else null
    val footer = listOfNotNull(relative, updated).joinToString(" · ")
    val room = event?.room?.takeIf { it.isNotBlank() }?.take(120)
    val detail = listOfNotNull(room, context.getString(R.string.widget_tip_overlap).takeIf { tip.overlap }).joinToString(" · ")
    val title = event?.title?.let { if (it.length <= 256) it else it.take(255) + "…" } ?: context.getString(R.string.widget_tip_empty)
    val compact = tier == 1
    return RemoteViews(context.packageName, if (compact) R.layout.widget_tip_compact else R.layout.widget_tip).apply {
        fun text(view: Int, value: String, show: Boolean = true) {
            setTextViewText(view, value)
            setViewVisibility(view, if (show) View.VISIBLE else View.GONE)
        }
        text(R.id.widget_tip_header, header, tier >= 2 || event == null)
        text(R.id.widget_event_time, if (compact && tip.state != null) context.getString(tip.state.compactLabel) else state, event != null)
        text(R.id.widget_event_title, title)
        setInt(R.id.widget_event_title, "setMaxLines", if (tier >= 3 || event == null) 2 else 1)
        text(R.id.widget_tip_time, absolute, event != null)
        if (!compact) text(R.id.widget_tip_detail, detail, tier >= 3 && detail.isNotEmpty())
        text(R.id.widget_tip_updated, footer, tier >= 2 || event == null)
        val accent = context.getColor(R.color.widget_accent)
        setTextColor(R.id.widget_event_time, if (tip.state == TipState.NEXT) context.getColor(R.color.widget_ink) else accent)
        if (!compact) {
            val circle = event?.courseColorArgb ?: accent
            val symbol = event?.taskIcon?.let(::symbolResource) ?: if (tip.week != null) R.drawable.ic_calendar_view_week else R.drawable.ic_schedule
            setImageViewIcon(R.id.widget_circle, Icon.createWithResource(context, R.drawable.widget_circle).setTint(circle))
            setImageViewIcon(R.id.widget_event_icon, Icon.createWithResource(context, symbol).setTint(widgetInk(circle)))
        }
        val description = listOf(header, state, title, absolute, detail, footer).filter { it.isNotBlank() }.joinToString(", ")
        setContentDescription(R.id.widget_root, description)
        val intent = if (event != null) eventIntent(context, event.target) else Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW).setData(Uri.parse("stacklife://today"))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // Replace the one click target even on a same-layout reapply to an empty host.
        setOnClickPendingIntent(R.id.widget_root, if (id == AppWidgetManager.INVALID_APPWIDGET_ID) null else
            PendingIntent.getActivity(context, WIDGET_DETAIL_REQUEST, intent, PendingIntent.FLAG_IMMUTABLE))
    }
}

package io.github.nakanomk.stacklife.widget

import android.content.Context
import android.net.Uri
import io.github.nakanomk.stacklife.planner.OccurrenceCursor
import io.github.nakanomk.stacklife.planner.PageDirection
import io.github.nakanomk.stacklife.planner.PlannerApi
import io.github.nakanomk.stacklife.planner.PlannerQuery
import io.github.nakanomk.stacklife.planner.UpcomingPage
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The boundary used to enter this page is exclusive. Re-reading it with a different capacity
 * preserves its leading (forward) or trailing (backward) edge, without skipping a row. */
@Serializable
internal data class TimelinePosition(val token: String, val pivot: Long, val zone: String, val revision: Long,
    val expires: Long, val boundary: OccurrenceCursor?, val direction: PageDirection,
    val first: OccurrenceCursor?, val last: OccurrenceCursor?) {
    fun valid(now: Long, zoneId: ZoneId) = zone == zoneId.id && now >= pivot && now < expires
}

internal data class TimelinePage(val position: TimelinePosition, val previous: Boolean, val next: Boolean)

internal suspend fun PlannerApi.widgetTimeline(now: Instant, zone: ZoneId, stored: TimelinePosition?, capacity: Int): WidgetSnapshot {
    val time = now.toEpochMilli()
    var position = stored?.takeIf { it.valid(time, zone) }
    suspend fun page(p: TimelinePosition?) = observe(PlannerQuery.Upcoming(p?.pivot ?: time, zone, p?.boundary,
        p?.direction ?: PageDirection.FORWARD, capacity)).first() as UpcomingPage
    var result = page(position)
    if (position != null && result.revision != position.revision) {
        position = null
        result = page(null)
    }
    val events = result.occurrences.widgetEvents(result.revision)
    val date = now.atZone(zone).toLocalDate()
    val expires = minOf(date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
        result.nextRefreshMillis ?: Long.MAX_VALUE, position?.expires ?: Long.MAX_VALUE)
    val first = events.firstOrNull()?.cursor
    val last = events.lastOrNull()?.cursor
    val token = position?.takeIf { it.first == first && it.last == last }?.token ?: UUID.randomUUID().toString()
    val next = TimelinePosition(token, position?.pivot ?: time, zone.id, result.revision, expires, position?.boundary,
        position?.direction ?: PageDirection.FORWARD, first, last)
    return WidgetSnapshot(date, zone, events, expires, timeline = TimelinePage(next, result.hasPrevious, result.hasNext))
}

/** Local to this install; never put stable keys or launcher ids in an exported template. */
internal object WidgetPositions {
    private fun store(context: Context) = context.getSharedPreferences("widget-navigation", Context.MODE_PRIVATE)
    fun get(context: Context, id: Int): TimelinePosition? = store(context).getString("timeline:$id", null)?.let {
        Json.decodeFromString<TimelinePosition>(it)
    }
    fun put(context: Context, id: Int, position: TimelinePosition) {
        val prefs = store(context)
        val encoded = Json.encodeToString(position)
        if (encoded != prefs.getString("timeline:$id", null)) prefs.edit().putString("timeline:$id", encoded).apply()
    }
    fun setDate(context: Context, id: Int, day: Long, expires: Long) {
        val prefs = store(context)
        if (prefs.getLong("date:$id", FOLLOW) != day || prefs.getLong("expires:$id", FOLLOW) != expires)
            prefs.edit().putLong("date:$id", day).putLong("expires:$id", expires).apply()
    }
    fun dateMatches(context: Context, id: Int, day: Long, now: Long): Boolean = store(context).let {
        it.getLong("date:$id", FOLLOW) == day && now < it.getLong("expires:$id", FOLLOW)
    }
    fun clear(context: Context, ids: IntArray) {
        store(context).edit().apply { for (id in ids) { remove("timeline:$id"); remove("date:$id"); remove("expires:$id") } }.apply()
    }
    fun invalidate(context: Context) = store(context).edit().clear().apply()

    fun navigate(context: Context, id: Int, uri: Uri) {
        val p = get(context, id) ?: return
        if (!p.valid(System.currentTimeMillis(), ZoneId.systemDefault()) || uri.getQueryParameter("token") != p.token) return
        val direction = when (uri.pathSegments.getOrNull(2)) {
            "now" -> { clear(context, intArrayOf(id)); return }
            "later" -> PageDirection.FORWARD
            "earlier" -> PageDirection.BACKWARD
            else -> return
        }
        // The host may have selected a smaller responsive layout. Its exact visible edge is in
        // the immutable intent, not necessarily the edge of the maximum-size query result.
        val cursor = OccurrenceCursor(uri.getQueryParameter("start")?.toLongOrNull() ?: return,
            uri.getQueryParameter("end")?.toLongOrNull() ?: return, uri.getQueryParameter("key") ?: return, p.revision)
        put(context, id, p.copy(token = UUID.randomUUID().toString(), boundary = cursor, direction = direction))
    }
}

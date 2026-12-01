package io.github.nakanomk.stacklife.storage

import androidx.room.*
import io.github.nakanomk.stacklife.planner.*
import java.util.PriorityQueue

/** rowid is only a private streaming tie-break inside this read transaction. Public pagination
 * compares the complete stable occurrence key, including when a time pair straddles SQL batches. */
internal data class OnceHit(val ordinal: Long, @Embedded val header: AgendaHeader)
internal data class MoveHit(val ordinal: Long, @Embedded val ex: ExceptionRow)
internal data class ClassHit(val ordinal: Long, @Embedded val course: CourseRow)
@Dao internal interface UpcomingDao {
    @Query("""SELECT s.rowid AS ordinal,s.*, t.title,t.notes,t.icon,t.owner FROM agenda_schedules s LEFT JOIN tasks t ON s.taskId=t.id
        WHERE s.enabled AND t.owner IN ('QUEUE','FRAME') AND s.startMillis IS NOT NULL AND (s.startMillis>=:pivot OR s.endMillis>:pivot)
        AND (s.startMillis,s.endMillis,s.rowid)>(:start,:end,:ordinal)
        ORDER BY s.startMillis ASC,s.endMillis ASC,s.rowid ASC LIMIT 48""")
    fun onceAfter(pivot: Long, start: Long, end: Long, ordinal: Long): List<OnceHit>
    @Query("""SELECT s.rowid AS ordinal,s.*, t.title,t.notes,t.icon,t.owner FROM agenda_schedules s LEFT JOIN tasks t ON s.taskId=t.id
        WHERE s.enabled AND t.owner IN ('QUEUE','FRAME') AND s.startMillis IS NOT NULL AND (s.startMillis>=:pivot OR s.endMillis>:pivot)
        AND (s.startMillis,s.endMillis,s.rowid)<(:start,:end,:ordinal)
        ORDER BY s.startMillis DESC,s.endMillis DESC,s.rowid DESC LIMIT 48""")
    fun onceBefore(pivot: Long, start: Long, end: Long, ordinal: Long): List<OnceHit>
    @Query("""SELECT s.rowid AS ordinal,s.* FROM agenda_exceptions s JOIN agenda_schedules r ON r.id=s.scheduleId LEFT JOIN tasks t ON t.id=r.taskId
        WHERE s.startMillis IS NOT NULL AND r.enabled AND r.startMillis IS NULL AND (r.role IS NOT NULL OR t.owner IN ('QUEUE','FRAME')) AND (s.startMillis>=:pivot OR s.endMillis>:pivot)
        AND (s.startMillis,s.endMillis,s.rowid)>(:start,:end,:ordinal)
        ORDER BY s.startMillis ASC,s.endMillis ASC,s.rowid ASC LIMIT 48""")
    fun movedAfter(pivot: Long, start: Long, end: Long, ordinal: Long): List<MoveHit>
    @Query("""SELECT s.rowid AS ordinal,s.* FROM agenda_exceptions s JOIN agenda_schedules r ON r.id=s.scheduleId LEFT JOIN tasks t ON t.id=r.taskId
        WHERE s.startMillis IS NOT NULL AND r.enabled AND r.startMillis IS NULL AND (r.role IS NOT NULL OR t.owner IN ('QUEUE','FRAME')) AND (s.startMillis>=:pivot OR s.endMillis>:pivot)
        AND (s.startMillis,s.endMillis,s.rowid)<(:start,:end,:ordinal)
        ORDER BY s.startMillis DESC,s.endMillis DESC,s.rowid DESC LIMIT 48""")
    fun movedBefore(pivot: Long, start: Long, end: Long, ordinal: Long): List<MoveHit>
    @Query("""SELECT s.rowid AS ordinal,s.* FROM course_meetings s
        WHERE 1 AND (s.startMillis>=:pivot OR s.endMillis>:pivot)
        AND (s.startMillis,s.endMillis,s.rowid)>(:start,:end,:ordinal)
        ORDER BY s.startMillis ASC,s.endMillis ASC,s.rowid ASC LIMIT 48""")
    fun classesAfter(pivot: Long, start: Long, end: Long, ordinal: Long): List<ClassHit>
    @Query("""SELECT s.rowid AS ordinal,s.* FROM course_meetings s
        WHERE 1 AND (s.startMillis>=:pivot OR s.endMillis>:pivot)
        AND (s.startMillis,s.endMillis,s.rowid)<(:start,:end,:ordinal)
        ORDER BY s.startMillis DESC,s.endMillis DESC,s.rowid DESC LIMIT 48""")
    fun classesBefore(pivot: Long, start: Long, end: Long, ordinal: Long): List<ClassHit>
}

private fun AgendaOccurrence.compareCursor(c: OccurrenceCursor): Int {
    val a = startMillis.compareTo(c.startMillis); if (a != 0) return a
    val b = endMillis.compareTo(c.endMillis); return if (b != 0) b else stableKey.compareTo(c.stableKey)
}

/** Keeps only the best limit+1 rows. Each ordered source can stop beyond the worst retained pair;
 * equal time pairs must be exhausted before their stable keys can be ranked. */
private class PageWindow(val cursor: OccurrenceCursor?, val reverse: Boolean, val capacity: Int) {
    val heap = PriorityQueue(capacity, if (reverse) agendaOrder else agendaOrder.reversed())
    fun acceptsStart(start: Long): Boolean = heap.size < capacity || if (reverse) start >= heap.peek()!!.startMillis else start <= heap.peek()!!.startMillis
    fun add(row: AgendaOccurrence) {
        if (cursor != null && (if (reverse) row.compareCursor(cursor) >= 0 else row.compareCursor(cursor) <= 0)) return
        if (heap.size == capacity) {
            val cmp = agendaOrder.compare(row,heap.peek()!!); if (if (reverse) cmp <= 0 else cmp >= 0) return
            heap.poll()
        }
        heap.add(row)
    }
}
private class UpcomingRead(val db: PlannerDatabase, val q: PlannerQuery.Upcoming) {
    val pivot = q.asOfMillis; val dao = db.upcomingDao(); val schedules = db.scheduleDao(); val reader = ScheduleReader(schedules)
    val series = schedules.series().let { headers -> buildMap {
        for (batch in headers.chunked(900)) {
            val segments = schedules.segments(batch.map { it.root.id }).groupBy({it.scheduleId},{it.segment})
            for (h in batch) put(h.root.id,LoadedSchedule(h,SchedulePattern.Series(segments[h.root.id].orEmpty())))
        }
    } }
    var refresh: Long? = null
    fun read(c: OccurrenceCursor?, reverse: Boolean, capacity: Int, boundary: Boolean = false): List<AgendaOccurrence> {
        val window = PageWindow(c,reverse,capacity)
        fun keepReading(start: Long) = window.acceptsStart(start) || boundary && (refresh == null || start <= refresh!!)
        fun accept(row: AgendaOccurrence) {
            if (row.completed || row.startMillis < pivot && row.endMillis <= pivot) return
            if (boundary) {
                val at = if (row.startMillis > pivot) row.startMillis else if (row.point) Math.addExact(pivot,1) else row.endMillis
                if (refresh == null || at < refresh!!) refresh = at
            }
            window.add(row)
        }
        for ((id, loaded) in series) {
            val segs = (loaded.pattern as SchedulePattern.Series).segments
            for (i in segs.indices) {
                val seg = segs[i]; val duration = seg.minutes*60_000L
                val carry = if (pivot < Long.MIN_VALUE + duration) Long.MIN_VALUE else pivot-duration
                val lo = maxOf(carry, if (!reverse && c != null) c.startMillis else Long.MIN_VALUE)
                val hi = if (reverse && c != null) c.startMillis else Long.MAX_VALUE
                seg.starts(lo,hi,q.zone,segs.getOrNull(i+1)?.fromDay,reverse) { day,span ->
                    if (!keepReading(span.startMillis)) false else {
                        if (schedules.exception(id,day) == null) {
                            val row = loaded.row(OccurrenceKey.Schedule(id,day),span)
                            if (!schedules.completed(row.stableKey)) accept(row)
                        }; true
                    }
                }
            }
        }
        fun <T> stream(fetch:(Long,Long,Long,Long)->List<T>, ordinal:(T)->Long, row:(T)->AgendaOccurrence) {
            var start = c?.startMillis ?: if (reverse) Long.MAX_VALUE else Long.MIN_VALUE
            var end = c?.endMillis ?: if (reverse) Long.MAX_VALUE else Long.MIN_VALUE
            var seq = if (reverse) Long.MAX_VALUE else Long.MIN_VALUE
            while (true) {
                val batch = fetch(pivot,start,end,seq); if (batch.isEmpty()) return
                val rows = batch.mapTo(ArrayList(batch.size),row); reader.markCompleted(rows)
                for (r in rows) { if (!keepReading(r.startMillis)) return; accept(r) }
                if (batch.size < 48) return
                start = rows.last().startMillis; end = rows.last().endMillis; seq = ordinal(batch.last())
            }
        }
        stream(if (reverse) dao::onceBefore else dao::onceAfter,OnceHit::ordinal) { hit ->
            val h = hit.header; val span = ExactInterval(h.root.startMillis!!,h.root.endMillis!!)
            LoadedSchedule(h,SchedulePattern.Once(span)).row(OccurrenceKey.Schedule(h.root.id),span)
        }
        stream(if (reverse) dao::movedBefore else dao::movedAfter,MoveHit::ordinal) { hit ->
            val ex = hit.ex; val s = series.getValue(ex.scheduleId)
            s.row(OccurrenceKey.Schedule(ex.scheduleId,ex.originalDay),ex.actual()!!,maxOf(ex.version,s.header.root.version))
        }
        stream(if (reverse) dao::classesBefore else dao::classesAfter,ClassHit::ordinal) { it.course.agenda(false) }
        return window.heap.sortedWith(agendaOrder)
    }
}
internal fun PlannerDatabase.upcoming(q: PlannerQuery.Upcoming, revision: Long): UpcomingPage {
    val c = q.cursor?.takeIf { it.revision == revision }; val reverse = c != null && q.direction == PageDirection.BACKWARD
    val read = UpcomingRead(this,q); val page = read.read(c,reverse,q.limit+1,boundary = c == null)
    if (c != null) read.read(null,false,1,boundary = true)
    val more = page.size > q.limit
    val rows = if (!more) page else if (reverse) page.subList(1,page.size) else page.subList(0,q.limit)
    val other = c != null && read.read((if (reverse) rows.lastOrNull() else rows.firstOrNull())?.cursor(revision) ?: c,!reverse,1).isNotEmpty()
    val colors = CourseIndices(courseDao())
    return UpcomingPage(revision,rows.map(colors::apply),if (reverse) more else other,if (reverse) other else more,read.refresh)
}
internal class CourseIndices(private val courses: CourseDao) {
    private val terms = HashMap<String,Map<String,Int>>()
    fun apply(o: AgendaOccurrence): AgendaOccurrence {
        val c = o.course ?: return o
        val catalog = terms.getOrPut(c.termId) { courses.orderedTitles(c.termId).withIndex().associate { it.value to it.index } }
        return o.copy(courseColorIndex=catalog.getValue(c.meeting.title))
    }
}

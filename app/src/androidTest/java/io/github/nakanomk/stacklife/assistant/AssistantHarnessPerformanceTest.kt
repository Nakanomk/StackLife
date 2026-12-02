package io.github.nakanomk.stacklife.assistant

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.nakanomk.stacklife.acceptance.WorkspaceFixture
import io.github.nakanomk.stacklife.courses.*
import io.github.nakanomk.stacklife.planner.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okio.utf8Size
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssistantHarnessPerformanceTest {
    @get:Rule val store = WorkspaceFixture()
    private suspend fun sample(stage: String, bytes: Long, body: suspend () -> Unit) {
        repeat(5) { body() }; val times = LongArray(30)
        for (i in times.indices) { val t=System.nanoTime(); body(); times[i]=System.nanoTime()-t }
        times.sort(); Log.i("AssistantBench", "$stage bytes=$bytes n=30 p50us=${times[14]/1000} p95us=${times[28]/1000}")
    }
    @Test fun syntheticRoomAndLocalPlanningStages() = runBlocking {
        val day=LocalDate.of(2026,12,3); val zone=ZoneId.of("Asia/Shanghai"); val now=Instant.parse("2026-12-02T00:00:00Z").toEpochMilli()
        val page=AssistantPage.Day(day,zone); val term=TermSpec("fixture", LocalDate.of(2026,11,30),1,BellSchedule.SUMMER)
        val meetings=(1..9 step 2).map { term.meeting(1,4,"基准课程 $it","",it,it+1) }; val draft=store.api.stageCourseImport(term,meetings)
        store.apply(*((1..30).map { PlannerCommand.TaskAdd(TaskInput("基准任务 $it","滚动样本 $it",20)) }+PlannerCommand.CourseImport(draft)).toTypedArray()); store.api.discardCourseImport(draft)
        val base=store.state(); val days=(0L..6).map { PlannerQuery.Day(day.plusDays(it),zone) }
        fun obj(text: String)=Json.parseToJsonElement(text).jsonObject
        fun tools()=PlannerTools(store.api,page,Disclosure.All,now)
        val q=obj("""{"kind":"planning_context","fromDate":"$day","throughDate":"${day.plusDays(6)}","zone":"Asia/Shanghai"}""")
        val tools=tools(); val context=tools.query(q).jsonObject; val bytes=context.toString().utf8Size()
        assertEquals(30,context.getValue("total").jsonPrimitive.int); assertEquals(24,context.getValue("rows").jsonArray.size)
        sample("new.days7",0) { for (query in days) store.api.observe(query).first() }
        sample("new.context7",bytes) { tools().query(q) }
        val start=days.first().startMillis; val windows=listOf(ExactInterval(start,days.last().endMillis))
        val calendar=SchedulePlanner.from(meetings.map { ExactInterval(it.startMillis,it.endMillis) }); var allocated=0
        sample("new.freebusy30",0) { val c=calendar.copy(); allocated=0; repeat(30) { c.earliest(windows,20*60_000L,start)?.let { slot -> c.change(slot,1); allocated++ } } }
        assertEquals(30,allocated)
        val previewInput=listOf(PlannerCommand.TaskAdd(TaskInput("Plan task")))
        sample("new.preview",0) { store.api.discard((store.api.preview(previewInput) as PreviewResult.Ready).proposalId) }
        val id=context.getValue("contextId").jsonPrimitive.content
        fun auto(minutes:Int)="""{"kind":"auto_schedule","taskId":"${base.queue.first().id}","contextId":"$id","durationMinutes":$minutes,"windows":[{"start":"${day}T00:00:00+08:00","end":"${day}T23:00:00+08:00"}]}"""
        val plan=(tools.proposal(obj("""{"commands":[${auto(20)}]}""")) as ToolPlan.Commands).plan
        val patch=obj("""{"baseVersion":1,"edits":[{"index":0,"command":${auto(30)}}]}""")
        sample("new.revision1",patch.toString().utf8Size()) { tools.proposal(patch,plan) }
        val revised=(tools.proposal(patch,plan) as ToolPlan.Commands).plan
        assertEquals(2,revised.version); val ready=store.api.preview(revised.commands) as PreviewResult.Ready
        assertEquals(30*60_000L,ready.changes.mapNotNull { it.after as? ScheduleSnapshot }.single().let { it.endMillis-it.startMillis }); store.api.discard(ready.proposalId)
        for(n in listOf(30,64)) {
            val batch=buildJsonObject { putJsonArray("commands") { repeat(n) { add(buildJsonObject { put("kind","task_add");put("title","Benchmark task $it");put("minutes",30) }) } } }
            sample("new.compile$n",batch.toString().utf8Size()) { tools().proposal(batch) }
            val large=(tools().proposal(batch) as ToolPlan.Commands).plan; val preview=store.api.preview(large.commands) as PreviewResult.Ready
            assertEquals(n,preview.changes.mapNotNull { it.after as? TaskSnapshot }.size); store.api.discard(preview.proposalId)
        }
        val h=store.db.conversationHistory()
        for(n in listOf(12,300)) {
            val thread=h.sendUser(null,"fixture","text 0",null,emptyList()).conversationId
            for(i in 1 until n) h.append(thread,if(i%2==0) HistoryRole.USER else HistoryRole.ASSISTANT,"text $i")
            val expected=h.recentDialogue(thread,12).asReversed().map { it.text }
            assertEquals(expected,recentDialogue(h.observeMessages(thread).first()).map { it.text })
            sample("new.history$n",expected.sumOf { it.utf8Size() }) { recentDialogue(h.observeMessages(thread).first()) }
        }
        assertEquals(base,store.state())
    }
}

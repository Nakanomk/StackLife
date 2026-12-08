package io.github.nakanomk.stacklife.acceptance

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nakanomk.stacklife.storage.*
import io.github.nakanomk.stacklife.reminders.importReceipts
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.assistant.ChatDocument
import io.github.nakanomk.stacklife.assistant.ChatImage
import io.github.nakanomk.stacklife.assistant.ProposalStatus
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlannerMigrationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun oldDatabase(name: String, version: Int = 8, fill: (SQLiteDatabase) -> Unit) {
        val schema = instrumentation.context.assets.open("${PlannerDatabase::class.java.name}/$version.json")
            .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject.getValue("database").jsonObject }
        context.openOrCreateDatabase(name, 0, null).use { db ->
            db.beginTransaction()
            try {
                for (entity in schema.getValue("entities").jsonArray) {
                    val e = entity.jsonObject; val table = e.getValue("tableName").jsonPrimitive.content
                    fun execute(template: JsonElement) = db.execSQL(template.jsonPrimitive.content.replace("\u0024{TABLE_NAME}", table))
                    execute(e.getValue("createSql"))
                    for (index in e["indices"]?.jsonArray.orEmpty()) execute(index.jsonObject.getValue("createSql"))
                }
                for (q in schema.getValue("setupQueries").jsonArray) db.execSQL(q.jsonPrimitive.content)
                fill(db); db.version = version; db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    private inline fun database(name: String, read: (PlannerDatabase) -> Unit) {
        val db = PlannerDatabase.open(context, name)
        try { read(db) } finally { db.close() }
    }

    @Test fun version19GraphListKeepsItsOrderThenReordersWithoutChangingEdgesAcrossRestart() = runBlocking {
        val name = "graph-order-${UUID.randomUUID()}.db"
        try {
            oldDatabase(name, 19) { old ->
                old.execSQL("INSERT INTO plan_graphs(id,title) VALUES ('z','First'),('a','Second'),('b','Last')")
                old.execSQL("INSERT INTO graph_nodes(graphId,id,title,notes,minutes,creationOrder,x,y) VALUES ('z','n1','A','',1,0,2,3),('z','n2','B','',1,1,4,5)")
                old.execSQL("INSERT INTO graph_edges VALUES ('z','n1','n2')")
            }
            database(name) { db ->
                val api = RoomPlannerApi(db); val list = api.observe(PlannerQuery.Graphs).first() as GraphList
                assertEquals(listOf("b","a","z"), list.graphs.map { it.id })
                val p = api.preview(listOf(PlannerCommand.SwapGraphs("z","a",list.revision))) as PreviewResult.Ready
                assertTrue(api.commit(p.proposalId) is CommitResult.Applied)
                assertTrue(api.preview(listOf(PlannerCommand.SwapGraphs("a","b",list.revision))) is PreviewResult.Rejected)
            }
            database(name) { db ->
                val api = RoomPlannerApi(db)
                val add = api.preview(listOf(PlannerCommand.GraphCreate("New"), PlannerCommand.GraphPatch("z",listOf(GraphEdit.Rename("Renamed"))))) as PreviewResult.Ready
                assertTrue(api.commit(add.proposalId) is CommitResult.Applied)
                assertEquals(listOf("New","Last","Renamed","Second"), (api.observe(PlannerQuery.Graphs).first() as GraphList).graphs.map { it.title })
                val graph = api.observe(PlannerQuery.Graph("z")).first() as GraphDetail
                assertEquals(listOf(GraphEdge("n1","n2")), graph.edges)
                assertEquals(listOf(2f to 3f,4f to 5f), graph.nodes.map { it.x to it.y })
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun version18CancellationStaysCancelledAndCompletionHasNoFabricatedEnergyLog() = runBlocking {
        val name = "workflow-v18-${UUID.randomUUID()}.db"
        val day = LocalDate.of(2026,9,7).toEpochDay()
        val key = OccurrenceKey.Schedule("daily",day+1)
        val instant = (day+3)*86_400_000L+1234
        try {
            oldDatabase(name,18) { old ->
                old.execSQL("INSERT INTO planner_settings(id,revision,restorePolicy,appearance) VALUES (1,12,'PREPEND','{}')")
                old.execSQL("INSERT INTO frames VALUES ('f','paused',1,'PUSH')")
                old.execSQL("INSERT INTO tasks(id,title,notes,minutes,owner,frameId) VALUES ('daily','Live','now',11,'FRAME','f')")
                old.execSQL("INSERT INTO frame_items(frameId,originalPosition,taskId,title,notes,minutes,ownedTaskId) VALUES ('f',0,'daily','Saved','then',10,'daily')")
                old.execSQL("INSERT INTO plan_graphs VALUES ('g','Plan')")
                old.execSQL("INSERT INTO graph_nodes(graphId,id,title,notes,minutes,creationOrder,x,y) VALUES ('g','n','Template','',5,0,0,0)")
                old.execSQL("INSERT INTO agenda_schedules(id,taskId,enabled,version) VALUES ('daily','daily',1,8)")
                old.execSQL("INSERT INTO agenda_schedule_segments(scheduleId,fromDay,minute,zone,minutes) VALUES ('daily',?,720,'UTC',11)", arrayOf(day))
                old.execSQL("INSERT INTO agenda_exceptions VALUES ('daily',?,NULL,NULL,9),('daily',?,?,?,10)", arrayOf(day,day+1,instant,instant+1234))
                old.execSQL("INSERT INTO agenda_completions VALUES (?)", arrayOf(key.storageKey()))
            }
            repeat(2) { database(name) { db ->
                val api = RoomPlannerApi(db)
                val frame = (api.observe(PlannerQuery.Workspace).first() as Workspace).frames.single()
                assertEquals("f",frame.id)
                val item = frame.items.single()
                assertEquals("Saved",item.title); assertEquals("Live",item.current?.title)
                assertEquals(emptyList<TaskStep>(),item.current?.steps); assertTrue(item.steps.isEmpty()); assertFalse(item.pendingOccurrence)
                assertTrue((api.observe(PlannerQuery.Graph("g")).first() as GraphDetail).nodes.single().steps.isEmpty())
                val cancelled = api.observe(PlannerQuery.Occurrence(OccurrenceKey.Schedule("daily",day),ZoneOffset.UTC)).first() as OccurrenceView
                assertEquals(12L,cancelled.revision); assertNull(cancelled.occurrence); assertNull(cancelled.pending)
                val actual = (api.observe(PlannerQuery.Occurrence(key,ZoneOffset.UTC)).first() as OccurrenceView).occurrence!!
                assertEquals(instant,actual.startMillis); assertEquals(instant+1234,actual.endMillis); assertTrue(actual.completed)
                val energy = api.observe(PlannerQuery.EventEnergy(key.energySubject())).first() as EventEnergyView
                assertEquals(EnergySettings(),energy.settings); assertNull(energy.manual); assertNull(energy.activeObservation)
            } }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun version17DailySegmentsMovedKeysAndHistoricalDefaultsSurviveMigrationAndReopen() = runBlocking {
        val name = "series-v17-${UUID.randomUUID()}.db"
        val day = LocalDate.of(2026, 9, 7).toEpochDay()
        val key = OccurrenceKey.Schedule("b", day + 1)
        val moved = (day + 7) * 86_400_000L + 36_000_000L
        val legacyKey = """{"type":"schedule","scheduleId":"b","originalDay":${day + 1}}"""
        val legacySubject = """{"type":"schedule","id":"b"}"""
        val before = """{"id":"b","pattern":{"type":"daily","segments":[{"fromDay":$day,"minute":420,"zone":"UTC","minutes":20}]}}"""
        val saved = """{"payloadVersion":1,"schedule":$before}"""
        val history = """{"status":"APPLIED","changes":[{"entityId":"appearance","before":{"type":"appearance","value":{}},"after":{"type":"appearance","value":{"showNowLine":false}}},{"entityId":"b","before":null,"after":{"type":"series","title":"Saved","schedule":$before,"explicitExceptions":0}}]}"""
        val historical = ScheduleSummary("b", SchedulePattern.Series(listOf(SeriesSegment(day, 420, "UTC", 20))))
        val current = ScheduleSummary("b", SchedulePattern.Series(listOf(
            SeriesSegment(day, 540, "UTC", 30, day + 2), SeriesSegment(day + 3, 600, "UTC", 45, day + 5))))
        try {
            // Build the actual exported v17 schema. Wire literals below intentionally do not use the v18 encoders.
            oldDatabase(name, 17) { old ->
                old.execSQL("INSERT INTO planner_settings(id,revision,restorePolicy,appearance) VALUES (1,42,'APPEND','{}')")
                old.execSQL("INSERT INTO frames VALUES ('f','pause',1,'PUSH')")
                old.execSQL("INSERT INTO tasks(id,title,notes,minutes,owner,queuePosition) VALUES ('q','Waiting','unscheduled',0,'QUEUE',0)")
                old.execSQL("INSERT INTO tasks(id,title,notes,minutes,owner,frameId,icon) VALUES ('b','Live','now',30,'FRAME','f','PERSON')")
                old.execSQL("INSERT INTO frame_items(frameId,originalPosition,taskId,title,notes,minutes,scheduleJson,ownedTaskId,icon) VALUES ('f',0,'b','Saved','then',20,?,'b','EVENT')", arrayOf(saved))
                old.execSQL("INSERT INTO agenda_schedules(id,taskId,enabled,version) VALUES ('b','b',1,39)")
                old.execSQL("INSERT INTO agenda_schedule_segments VALUES ('b',?,540,'UTC',30,?),('b',?,600,'UTC',45,?)",
                    arrayOf(day, day + 2, day + 3, day + 5))
                old.execSQL("INSERT INTO agenda_exceptions VALUES ('b',?,?,?,40)", arrayOf(day + 1, moved, moved + 120_000L))
                old.execSQL("INSERT INTO agenda_completions VALUES (?)", arrayOf(legacyKey))
                old.execSQL("INSERT INTO reminder_settings VALUES (?,0,'b')", arrayOf(legacySubject))
                old.execSQL("INSERT INTO reminder_rules VALUES (?,'early',300000,NULL)", arrayOf(legacySubject))
                old.execSQL("INSERT INTO reminder_receipts VALUES (?,'early',?,'DELIVERED')", arrayOf<Any>(legacyKey, moved - 300_000L))
                old.execSQL("INSERT INTO plan_graphs VALUES ('g','Plan')")
                old.execSQL("INSERT INTO graph_nodes(graphId,id,title,notes,minutes,creationOrder,x,y,linkKey,linkedTaskId) VALUES ('g','n','Saved','',0,0,0,0,?,'b')",
                    arrayOf("""{"type":"occurrence","scheduleId":"b","originalDate":${day + 1}}"""))
                old.execSQL("INSERT INTO conversations(id,scope,title,updatedAtMillis,lastMessageId) VALUES (1,'Queue','Old review',1,7)")
                old.execSQL("INSERT INTO conversation_messages(id,conversationId,role,text,payloadVersion,eventJson) VALUES (7,1,'NOTICE','',1,?)", arrayOf(history))
            }
            repeat(2) { database(name) { db ->
                val api = RoomPlannerApi(db)
                val ws = api.observe(PlannerQuery.Workspace).first() as Workspace
                assertEquals(42L, ws.revision)
                assertEquals(QueueTask("q", "Waiting", "unscheduled", 0), ws.queue.single())
                val entry = ws.frames.single().items.single()
                assertEquals(TaskScheduleDefaults(), entry.scheduleDefaults)
                assertEquals("Saved", entry.title); assertEquals(TaskIcon.EVENT, entry.icon)
                assertEquals(historical, entry.schedule)
                assertEquals(QueueTask("b", "Live", "now", 30, current, TaskIcon.PERSON), entry.current)
                val occurrences = ScheduleReader(db.scheduleDao())
                val changed = requireNotNull(occurrences.resolve(key, ZoneOffset.UTC))
                assertEquals(key, changed.key); assertEquals(moved, changed.startMillis)
                assertEquals(moved + 120_000L, changed.endMillis); assertTrue(changed.completed)
                val tail = requireNotNull(occurrences.resolve(OccurrenceKey.Schedule("b", day + 5), ZoneOffset.UTC))
                assertEquals((day + 5) * 86_400_000L + 36_000_000L, tail.startMillis)
                assertNull(occurrences.resolve(OccurrenceKey.Schedule("b", day + 6), ZoneOffset.UTC))
                assertEquals(ReminderPolicy(false, listOf(ReminderRule("early", ReminderWhen.BeforeStart(300_000L)))),
                    db.scheduleDao().policy(ReminderSubject.Schedule("b")))
                assertEquals(DeliveryStatus.DELIVERED, db.alarmDao().status(key.storageKey(), "early", moved - 300_000L))
                assertEquals(GraphLink.Occurrence("b", day + 1), db.graphDao().nodes("g").single().link)
                val event = requireNotNull(db.conversationHistory().observeMessages(1).first().single().event)
                assertEquals(ProposalStatus.APPLIED, event.status)
                assertTrue((event.changes.first().before as AppearanceSnapshot).value.showNowLine)
                assertFalse((event.changes.first().after as AppearanceSnapshot).value.showNowLine)
                assertEquals(historical, (event.changes.last().after as SeriesSnapshot).schedule)
                assertFalse((api.observe(PlannerQuery.Settings).first() as PolicyView).appearance.showNowLine)
            } }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun version14IconsDefaultWithoutChangingTaskSnapshotOrTemplateIdentities() {
        val name = "task-icon-${UUID.randomUUID()}.db"
        try {
            oldDatabase(name, 14) { old ->
                old.execSQL("INSERT INTO tasks(id,title,notes,minutes,owner,queuePosition) VALUES ('same','Review','keep',0,'QUEUE',0)")
                old.execSQL("INSERT INTO frames(id,reason,savedAtMillis,source) VALUES ('past','Archive',123,'PUSH')")
                old.execSQL("INSERT INTO frame_items(frameId,originalPosition,taskId,title,notes,minutes,ownedTaskId) VALUES ('past',0,'same','Earlier','snapshot',10,'same')")
                old.execSQL("INSERT INTO plan_graphs(id,title) VALUES ('g','Plan')")
                old.execSQL("INSERT INTO graph_nodes(graphId,id,title,notes,minutes,creationOrder,x,y) VALUES ('g','n','Template','',0,0,0,0)")
            }
            repeat(2) { database(name) { db -> runBlocking {
                val api = RoomPlannerApi(db)
                val ws = api.observe(PlannerQuery.Workspace).first() as Workspace
                assertEquals(QueueTask("same", "Review", "keep", 0, icon = TaskIcon.AUTO), ws.queue.single())
                val saved = ws.frames.single().items.single()
                assertEquals("Earlier", saved.title); assertEquals(TaskIcon.AUTO, saved.icon); assertNull(saved.current)
                val node = (api.observe(PlannerQuery.Graph("g")).first() as GraphDetail).nodes.single()
                assertEquals("n", node.id); assertEquals(TaskIcon.AUTO, node.icon)
            } } }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun version15PhotosRetainOrderAlongsideNewDocumentMessagesAfterReopen() {
        val name = "typed-history-${UUID.randomUUID()}.db"
        val images = listOf(ChatImage("one", "image/jpeg", 8, 7, 36), ChatImage("two", "image/jpeg", 5, 6, 32))
        val document = ChatDocument("three", "text/plain", "fixture.txt", 4)
        try {
            oldDatabase(name, 15) { old ->
                old.execSQL("INSERT INTO conversations(id,scope,title,updatedAtMillis,lastMessageId,scopeKey) VALUES (7,'Queue','Photos',1000,19,'queue')")
                old.execSQL("INSERT INTO conversation_messages(id,conversationId,role,text) VALUES (19,7,'USER','before')")
                images.forEachIndexed { ordinal, i -> old.execSQL(
                    "INSERT INTO conversation_images(id,messageId,ordinal,mime,width,height,bytes) VALUES (?,19,?,?,?,?,?)",
                    arrayOf<Any>(i.id, ordinal, i.mime, i.width, i.height, i.bytes)) }
            }
            database(name) { db -> runBlocking {
                val history = db.conversationHistory()
                assertEquals(images, history.observeMessages(7).first().single().attachments)
                history.sendUser(7, "Queue", "after", "queue", listOf(document))
            } }
            database(name) { db -> runBlocking {
                val messages = db.conversationHistory().observeMessages(7).first()
                assertEquals(listOf("before", "after"), messages.map { it.text })
                assertEquals(listOf(images, listOf(document)), messages.map { it.attachments })
            } }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun upgradeKeepsLiteralHistoryAndNeverRetriggersOnboarding() {
        val name = "upgrade-${UUID.randomUUID()}.db"
        try {
            oldDatabase(name) { db ->
                db.execSQL("INSERT INTO planner_settings(id,revision,restorePolicy,appearance) VALUES (1,17,'APPEND','{}')")
                db.execSQL("INSERT INTO conversations(id,scope,title,updatedAtMillis,lastMessageId,scopeKey) VALUES (7,'Queue','Original',1000,19,'queue')")
                db.execSQL("INSERT INTO conversation_messages(id,conversationId,role,text) VALUES (19,7,'NOTICE','**historical literal**')")
            }
            repeat(2) { database(name) { db ->
                val settings = requireNotNull(db.plannerDao().settings())
                assertEquals(1, settings.onboardingVersion); assertEquals(17L, settings.revision); assertEquals("APPEND", settings.restorePolicy.name)
                db.openHelper.readableDatabase.query("SELECT id,conversationId,role,text,payloadVersion,eventJson FROM conversation_messages").use { c ->
                    assertTrue(c.moveToFirst()); assertEquals(19L, c.getLong(0)); assertEquals(7L, c.getLong(1))
                    assertEquals("NOTICE", c.getString(2)); assertEquals("**historical literal**", c.getString(3))
                    assertEquals(0, c.getInt(4)); assertTrue(c.isNull(5)); assertFalse(c.moveToNext())
                }
            } }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun oldSchedulesFrameSnapshotsAndClosedRoutineTicksKeepTheirIdentitiesAcrossOpen() = runBlocking {
        val name = "agenda-upgrade-${UUID.randomUUID()}.db"
        val fixed = CourseOccurrenceId("term","hust",1,1,1,2,"Algebra","A")
        try {
            oldDatabase(name) { old ->
                val layout = """{"order":["GRAPHS","COURSES","WORKSPACE","TODAY"],"start":"WORKSPACE","compact":true}"""
                old.execSQL("INSERT INTO planner_settings(id,revision,restorePolicy,appearance,wakeMinute,sleepMinute) VALUES (1,25,'APPEND',?,420,NULL)", arrayOf(layout))
                old.execSQL("INSERT INTO conversations(id,scope,title,updatedAtMillis,lastMessageId) VALUES (7,'Queue','Old',1000,19)")
                old.execSQL("INSERT INTO conversation_messages(id,conversationId,role,text) VALUES (19,7,'USER','Historic **literal**')")
                old.execSQL("INSERT INTO frames VALUES ('f','unchanged',0,'PUSH')")
                old.execSQL("INSERT INTO tasks(id,title,notes,minutes,owner,queuePosition) VALUES ('a','One','kept',8,'QUEUE',0)")
                old.execSQL("INSERT INTO tasks(id,title,notes,minutes,owner,frameId) VALUES ('b','Two','current',9,'FRAME','f')")
                old.execSQL("INSERT INTO frame_items VALUES ('f',0,'b','Original','historic',25,1000,5000)")
                old.execSQL("INSERT INTO time_blocks VALUES ('a',60000,120000),('b',60000,180000)")
                old.execSQL("INSERT INTO course_terms VALUES ('term','hust',0,2,'WINTER',NULL)")
                old.execSQL("INSERT INTO course_meetings VALUES ('term','hust',1,1,'Algebra','A',1,2,90000,150000)")
                old.execSQL("INSERT INTO course_ticks VALUES ('term','hust',1,1,1,2,'Algebra','A')")
                old.execSQL("INSERT INTO routine_ticks VALUES (13,'SLEEP')")
                old.execSQL("INSERT INTO plan_graphs VALUES ('g','Templates')")
                old.execSQL("INSERT INTO graph_nodes VALUES ('g','a','First','original note',8,0,1.5,2.0),('g','b','Second','',10,1,2.5,5.0)")
                old.execSQL("INSERT INTO graph_edges VALUES ('g','a','b')")
            }
            repeat(2) { database(name) { db ->
                val api = RoomPlannerApi(db)
                val imported = db.importReceipts({ mapOf("60000" to setOf("task:a", "task:b")) }, { emptySet() })
                assertEquals(it == 0, imported)
                assertEquals(DeliveryStatus.DISMISSED, db.alarmDao().status(OccurrenceKey.Schedule("a").storageKey(), initialReminder.id, initialReminder.time.trigger(60000)))
                assertEquals("Historic **literal**", db.conversationHistory().recentDialogue(7, 1).single().text)
                val settings = api.observe(PlannerQuery.Settings).first() as PolicyView
                assertTrue(settings.appearance.compact); assertEquals(Destination.WORKSPACE,settings.appearance.start)
                assertEquals(listOf(Destination.GRAPHS,Destination.COURSES,Destination.WORKSPACE,Destination.TODAY,Destination.COUNTDOWN), settings.appearance.visibleOrder)
                assertEquals(1,settings.onboardingVersion); assertTrue((api.observe(PlannerQuery.Countdowns).first() as CountdownsView).items.isEmpty())
                val state = api.observe(PlannerQuery.Workspace).first() as Workspace
                assertEquals(25L,state.revision)
                val order = api.observe(PlannerQuery.Goal("g","b")).first() as GoalOrder
                assertEquals(listOf("a","b"), order.nodes.map { it.id }); assertTrue(order.nodes.all { it.link == null })
                assertEquals("original note", order.nodes.first().notes); assertEquals(1.5f, order.nodes.first().x, 0f)
                assertEquals(QueueTask("a","One","kept",8,ScheduleSummary("a",SchedulePattern.Once(ExactInterval(60000,120000)))),state.queue.single())
                val saved = state.frames.single().items.single()
                assertEquals("Original",saved.title); assertEquals("historic",saved.notes); assertEquals(25,saved.minutes)
                assertTrue(saved.restorable); assertFalse(saved.referenceOnly); assertNull(saved.link)
                assertEquals(ExactInterval(1000,5000),(saved.schedule!!.pattern as SchedulePattern.Once).interval)
                assertEquals(ExactInterval(60000,180000),(saved.current!!.schedule!!.pattern as SchedulePattern.Once).interval)
                val dao = db.scheduleDao()
                assertTrue(dao.completed(OccurrenceKey.Course(fixed).storageKey()))
                assertTrue(dao.completed(OccurrenceKey.Schedule(RoutineKind.SLEEP.scheduleId,13).storageKey()))
                assertFalse(dao.header(RoutineKind.SLEEP.scheduleId)!!.root.enabled)
                assertTrue(dao.header(RoutineKind.WAKE.scheduleId)!!.root.enabled)
                assertEquals(0,dao.segments(listOf(RoutineKind.WAKE.scheduleId)).single().segment.minutes)
                assertEquals(initialReminderPolicy,dao.policy(ReminderSubject.Schedule("b")))
                db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type='table' AND name IN ('time_blocks','routine_ticks','course_ticks')").use { assertFalse(it.moveToFirst()) }
            } }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun untouchedOlderInstallIsNotMistakenForAFreshInstall() {
        val old = "untouched-${UUID.randomUUID()}.db"; val fresh = "fresh-${UUID.randomUUID()}.db"
        try {
            oldDatabase(old) { }
            database(old) { assertEquals(1, it.plannerDao().settings()?.onboardingVersion) }
            database(fresh) { assertEquals(0, (it.plannerDao().settings() ?: SettingsRow()).onboardingVersion) }
        } finally { context.deleteDatabase(old); context.deleteDatabase(fresh) }
    }

    @Test fun version12WithNoSettingsOrAnUnfinishedGuideNeverReceivesPracticeData() = runBlocking {
        for (unfinished in listOf(false, true)) {
            val name = "starter-upgrade-${UUID.randomUUID()}.db"
            val original = if (unfinished) listOf(QueueTask("mine", "Keep my task", "My note", 9)) else emptyList()
            try {
                oldDatabase(name, version = 12) { old ->
                    if (unfinished) {
                        old.execSQL("INSERT INTO planner_settings(id,revision,restorePolicy,onboardingVersion) VALUES (1,4,'APPEND',0)")
                        old.execSQL("INSERT INTO tasks(id,title,notes,minutes,owner,queuePosition) VALUES ('mine','Keep my task','My note',9,'QUEUE',0)")
                    }
                }
                database(name) { db ->
                    val api = RoomPlannerApi(db)
                    val settings = api.observe(PlannerQuery.Settings).first() as PolicyView
                    assertEquals(1, settings.onboardingVersion)
                    assertFalse(settings.keepRestoredFrames)
                    assertEquals(if (unfinished) RestorePolicy.APPEND else RestorePolicy.PREPEND, settings.policy)
                    val offer = PlannerCommand.CompleteOnboarding(starterDay = java.time.LocalDate.of(2028, 2, 28))
                    val replay = api.preview(listOf(offer)) as PreviewResult.Ready
                    assertTrue(api.commit(replay.proposalId) is CommitResult.Applied)
                }
                database(name) { db ->
                    val api = RoomPlannerApi(db)
                    val state = api.observe(PlannerQuery.Workspace).first() as Workspace
                    assertEquals(original, state.queue); assertTrue(state.frames.isEmpty())
                    assertTrue((api.observe(PlannerQuery.Graphs).first() as GraphList).graphs.isEmpty())
                    assertTrue((api.observe(PlannerQuery.Countdowns).first() as CountdownsView).items.isEmpty())
                }
            } finally { context.deleteDatabase(name) }
        }
    }
}

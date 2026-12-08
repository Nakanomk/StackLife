package io.github.nakanomk.stacklife.acceptance

import android.graphics.Bitmap
import android.content.ContextWrapper
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.platform.ViewRootForTest
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.compose.setContent
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.StackLifeApp
import io.github.nakanomk.stacklife.WorkspaceViewModel
import io.github.nakanomk.stacklife.assistant.*
import io.github.nakanomk.stacklife.courses.displayLabel
import io.github.nakanomk.stacklife.planner.*
import java.io.File
import java.net.InetAddress
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssistantProposalTest {
    private val store = WorkspaceFixture()
    private val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(store).around(ui)
    private val server = MockWebServer()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val connectionName = "proposal-${UUID.randomUUID()}"
    private val connection = ConnectionStore(inst.targetContext, connectionName)
    private val preferenceName = "test-assistant-pref-${UUID.randomUUID()}"
    private val preferenceContext = object : ContextWrapper(inst.targetContext) {
        override fun getSharedPreferences(name: String, mode: Int) = baseContext.getSharedPreferences(preferenceName, mode)
    }
    private val preference = AssistantPreference(preferenceContext)
    private val requestCanceled = CompletableDeferred<Unit>()
    private val imageDirectory = "proposal-images-${UUID.randomUUID()}"
    private val images by lazy { AttachmentStore(inst.targetContext, { store.db.conversationHistory().attachmentIds().toSet() }, imageDirectory) }
    private lateinit var transport: ChatTransport
    private lateinit var assistant: AssistantModel
    private var call = 0

    @Before fun setup(): Unit = runBlocking {
        val local = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(local.certificate).build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(local).build().sslSocketFactory())
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        transport = OpenAiTransport(OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .eventListener(object : okhttp3.EventListener() {
                override fun canceled(call: okhttp3.Call) { requestCanceled.complete(Unit) }
            }).build())
        connection.save("https://127.0.0.1:${server.port}/acceptance/v1", "本地验收模型", "only-this-fixture")
        store.apply(PlannerCommand.TaskAdd(TaskInput("眼前的工作", notes = "不可外发的测试备注")))
        attach()
    }

    @After fun teardown() {
        server.close()
        runBlocking { connection.clear() }
        File(inst.targetContext.noBackupFilesDir, imageDirectory).deleteRecursively()
        inst.targetContext.deleteSharedPreferences(preferenceName)
    }
    private fun attach(file: File? = null, photos: (() -> List<android.net.Uri>)? = null,
        picker: ActivityResultRegistryOwner? = null) = ui.activityRule.scenario.onActivity { activity ->
        // Match MainActivity, not the generic instrumentation activity's default pan window.
        activity.enableEdgeToEdge()
        activity.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val owner = picker ?: photos?.let(::photoPickerReturning) ?: file?.let(::pickerReturning) ?: activity
        activity.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
            val controller = viewModel { AssistantModel(store.api, connection, transport, store.db.conversationHistory(), images) }
            assistant = controller
            StackLifeApp(viewModel { WorkspaceViewModel(store.api) }, controller, assistantPreference = preference)
        } }
    }
    private fun await(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        try {
            ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            val state = assistant.state.value
            throw AssertionError("Missing $matcher; page=${state.page?.javaClass?.simpleName}, work=${state.work}, " +
                "events=${state.lines.mapNotNull { it.event?.status }}, requests=${server.requestCount}", timeout)
        }
        return ui.onNode(matcher)
    }
    private fun tag(value: String) = await(hasTestTag(value))
    private fun pickPhotos() {
        tag("assistant-attach").performClick()
        tag("assistant-pick-photos").performClick()
    }
    private fun openScope(prefix: String = "assistant") {
        tag("$prefix-attach").performClick()
        tag("$prefix-edit-scope").performClick()
    }
    private fun checkReplyFootprint(prefix: String) {
        val field = tag("$prefix-input")
        val shell = tag("$prefix-composer")
        field.performClick()
        val one = shell.fetchSemanticsNode().size
        val id = field.fetchSemanticsNode().id
        field.performTextReplacement("文")
        ui.onNodeWithText(ui.activity.getString(R.string.assistant_scope_all), substring = true).assertDoesNotExist()
        assertEquals(one, shell.fetchSemanticsNode().size)
        field.performTextClearance()
        assertEquals(one, shell.fetchSemanticsNode().size)
        field.performTextReplacement("一\n二\n三\n四\n五")
        val five = shell.fetchSemanticsNode().size
        assertTrue(five.height > one.height)
        val long = List(20) { "一" }.joinToString("\n")
        field.performTextReplacement(long)
        field.assertTextContains(long)
        assertEquals(id, field.fetchSemanticsNode().id)
        assertEquals(five, shell.fetchSemanticsNode().size)
        field.performTextClearance()
    }
    private fun send(text: String) {
        tag("assistant-input").performTextReplacement(text)
        await(hasTestTag("assistant-send") and isEnabled()).performClick()
    }
    private fun approve(button: SemanticsNodeInteraction = tag("assistant-apply")) {
        button.performClick()
        tag("assistant-confirm-apply").performClick()
    }
    private fun narrowFirstSend(text: String, vararg fields: String) {
        tag("assistant-input").performTextReplacement(text)
        openScope()
        await(hasText("127.0.0.1", substring = true)).assertIsDisplayed()
        for (field in fields) await(hasText(field) and hasClickAction()).performScrollTo().performClick()
        await(hasText(ui.activity.getString(R.string.ui_ok)) and hasClickAction()).performClick()
        tag("assistant-send").performClick()
    }

    @Test fun inaccessibleRecipientDisablesTheSendAction() {
        File(inst.targetContext.noBackupFilesDir, connectionName).writeBytes(byteArrayOf(1, 2, 3))
        tag("assistant-input").performTextReplacement("Keep this message local")
        val error = ui.activity.getString(R.string.assistant_settings_unavailable)
        await(hasTestTag("assistant-send") and hasContentDescription(error, substring = true)).assertIsNotEnabled()
        ui.onNodeWithText(error, substring = true).assertDoesNotExist()
        openScope()
        await(hasText(error)).assertIsDisplayed()
        assertEquals(0, server.requestCount)
    }

    @Test fun visibleDraftCanBeRevisedAndConfirmedAboveTheIme(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("planMaterial") ?: "default"
        if (mode != "default") {
            val current = (store.api.observe(PlannerQuery.Settings).first() as PolicyView).appearance
            val glass = mode == "glass"
            store.apply(PlannerCommand.EditAppearance(AppearancePatch.Replace(current.copy(glass = glass, assistantGlass = glass))))
        }
        val before = store.state()
        toolCall("planner_propose", """{"commands":[{"kind":"task_add","title":"查资料","minutes":30},{"kind":"task_add","title":"写提纲","minutes":60}]}""")
        send("先查资料，再写提纲"); val first = tag("assistant-apply")
        expandTranscriptForCapture()
        first.performScrollTo().assertIsDisplayed()
        capture("plan45-$mode.png", first)
        val input = tag("assistant-input")
        input.performClick().performTextReplacement("只把写提纲改为 45 分钟")
        val view = (input.fetchSemanticsNode().root as ViewRootForTest).view
        ui.waitUntil(5_000) {
            val node = tag("assistant-input").fetchSemanticsNode()
            ui.runOnIdle {
                val visible = android.graphics.Rect().also(view::getWindowVisibleDisplayFrame)
                ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true &&
                    node.positionOnScreen.y + node.size.height <= visible.bottom + 1
            }
        }
        toolCall("planner_propose", """{"baseVersion":1,"edits":[{"index":1,"command":{"kind":"task_add","title":"写提纲","minutes":45}}]}""")
        tag("assistant-send").assertIsDisplayed().performClick()
        ui.waitUntil(8_000) { assistant.state.value.ticket?.planVersion == 2 }
        assertEquals(before, store.state())
        approve(tag("assistant-apply").performScrollTo())
        await(hasText("已应用这些更改。"))
        val saved = store.state()
        assertEquals(listOf("查资料" to 30, "写提纲" to 45), saved.queue.takeLast(2).map { it.title to it.minutes })
        assertEquals(before.revision + 1, saved.revision)
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        tag("assistant-input").assertIsDisplayed()
    }
    private fun reply(text: String) {
        server.enqueue(MockResponse(body = """{"choices":[{"message":{"role":"assistant","content":${JsonPrimitive(text)}},"finish_reason":"stop"}]}"""))
    }
    private fun toolCall(name: String, args: String) = toolCalls(name to args)
    private fun toolCalls(vararg calls: Pair<String, String>) {
        val batch = buildJsonArray { for ((name, args) in calls) addJsonObject {
            put("id", "call-${++call}"); put("type", "function"); putJsonObject("function") { put("name", name); put("arguments", args) }
        } }
        val reply = """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":$batch}}]}"""
        server.enqueue(MockResponse(body = reply))
    }
    private fun graphList() = runBlocking { (store.api.observe(PlannerQuery.Graphs).first() as GraphList).graphs }
    private fun capture(name: String, surface: SemanticsNodeInteraction? = null) {
        if (InstrumentationRegistry.getArguments().getString("captureM5") != "yes") return
        ui.waitForIdle()
        if (surface != null && android.os.Build.VERSION.SDK_INT >= 29) {
            val view = (surface.fetchSemanticsNode().root as ViewRootForTest).view
            val committed = java.util.concurrent.CountDownLatch(1)
            ui.runOnUiThread { view.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }; view.invalidate() }
            assertTrue("Dialog frame not submitted", committed.await(4, TimeUnit.SECONDS))
            inst.uiAutomation.waitForIdle(200, 5_000)
        }
        val bitmap = inst.uiAutomation.takeScreenshot() ?: throw AssertionError("device screenshot unavailable")
        try { File(inst.targetContext.getExternalFilesDir(null), name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }

    @Test fun fromTodayOneReviewedBatchMakesGraphFrameRestoredTaskAndSlot() = runBlocking {
        val before = store.state()
        val prompt = "查资料、写提纲、交报告，生成栈帧，只恢复查资料并安排 16:00。"
        val input = tag("assistant-input")
        tag("assistant-send").assertIsNotEnabled()
        input.performClick().performTextInput(prompt)
        ui.onNodeWithTag("assistant-sheet").assertDoesNotExist()
        assertEquals(0, server.requestCount)
        val scope = ui.activity.getString(R.string.assistant_scope_all)
        ui.onNodeWithText(scope, substring = true).assertDoesNotExist()
        tag("assistant-send").assertContentDescriptionContains(scope, substring = true)
        toolCalls("planner_query" to """{"kind":"graphs"}""", "planner_query" to """{"kind":"current"}""")
        toolCall("planner_propose", composite)
        tag("assistant-send").performClick()
        ui.runOnUiThread { assistant.send() }
        val apply = tag("assistant-apply"); val pending = requireNotNull(assistant.state.value.pending)
        val eventId = requireNotNull(assistant.state.value.eventId)
        val history = store.db.conversationHistory()
        val thread = history.observeConversations().first().single().id
        val proposed = history.observeMessages(thread).first().single { it.id == eventId }
        assertEquals(ProposalStatus.PROPOSED, proposed.event?.status)
        assertEquals(pending.changes, proposed.event?.changes)
        assertTrue(proposed.event?.reason.orEmpty().contains("方案 1"))
        assertEquals(listOf(HistoryRole.USER, HistoryRole.NOTICE), assistant.state.value.lines.map { it.role })
        tag("assistant-notice").assertContentDescriptionEquals("警告与说明")
        ui.onNodeWithTag("assistant-notice-details").assertDoesNotExist()
        assertEquals(before, store.state()); assertTrue(graphList().isEmpty())
        val first = server.takeRequest(3, TimeUnit.SECONDS)!!; val second = server.takeRequest(3, TimeUnit.SECONDS)!!
        assertEquals("/acceptance/v1/chat/completions", first.target)
        val firstMessages = Json.parseToJsonElement(first.body!!.utf8()).jsonObject.getValue("messages").jsonArray
        assertEquals(1, firstMessages.count { it.jsonObject["content"]?.jsonPrimitive?.content == prompt })
        val outgoing = Json.parseToJsonElement(second.body!!.utf8()).jsonObject["messages"]!!.jsonArray
        assertEquals(firstMessages, JsonArray(outgoing.dropLast(3)))
        val calls = outgoing[outgoing.size - 3].jsonObject.getValue("tool_calls").jsonArray
        val resultIds = outgoing.takeLast(2).map { it.jsonObject.getValue("tool_call_id").jsonPrimitive.content }
        assertEquals(listOf("call-1", "call-2"), resultIds)
        assertEquals(resultIds, calls.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        val graphs = outgoing[outgoing.size - 2].jsonObject
        assertEquals("tool", graphs.getValue("role").jsonPrimitive.content)
        assertTrue(Json.parseToJsonElement(graphs.getValue("content").jsonPrimitive.content).jsonObject.getValue("rows").jsonArray.isEmpty())
        val data = outgoing.last().jsonObject
        assertEquals("tool", data["role"]!!.jsonPrimitive.content); assertTrue(data.toString().contains("眼前的工作"))
        assertTrue(data.toString().contains("不可外发的测试备注")); assertFalse(outgoing.toString().contains("only-this-fixture"))
        val handle = tag("planner-sheet-handle")
        val expand = androidx.compose.ui.semantics.SemanticsActions.Expand
        if (handle.fetchSemanticsNode().config.contains(expand)) handle.performSemanticsAction(expand)
        apply.performScrollTo().assertIsDisplayed()
        capture("m5-proposal.png", apply)
        val ticket = requireNotNull(assistant.state.value.ticket)
        approve(apply); ui.runOnUiThread { assistant.confirm(ticket) }
        val receipt = await(hasText("已应用这些更改。")).performScrollTo().assertIsDisplayed()
        capture("m5-receipt.png", receipt)
        val applied = history.observeMessages(thread).first().single { it.event != null }
        assertEquals(eventId, applied.id)
        assertEquals(proposed.event!!.copy(status = ProposalStatus.APPLIED), applied.event)
        val eventJson = store.db.openHelper.readableDatabase.query("SELECT payloadVersion,eventJson FROM conversation_messages WHERE id = ?", arrayOf(eventId)).use {
            check(it.moveToFirst()); assertEquals(2, it.getInt(0)); it.getString(1)
        }
        val storedEvent = Json.parseToJsonElement(eventJson).jsonObject
        assertEquals(setOf("status", "changes", "reason"), storedEvent.keys)
        assertEquals(proposed.event.reason, storedEvent.getValue("reason").jsonPrimitive.content)
        assertFalse(pending.proposalId in eventJson || "only-this-fixture" in eventJson || "call-" in eventJson)
        assertEquals(2, server.requestCount)
        val state = store.state(); val frame = state.frames.single()
        assertEquals(before.revision + 1, state.revision)
        assertEquals(listOf("查资料", "眼前的工作"), state.queue.map { it.title })
        assertEquals(listOf("查资料", "写提纲", "交报告"), frame.items.map { it.title }); assertEquals(2, frame.remaining)
        assertEquals(frame.items.first().taskId, state.queue.first().id)
        assertEquals(localSlot.toInstant().toEpochMilli(), (state.queue.first().schedule!!.pattern as SchedulePattern.Once).interval.startMillis)
        val g = store.api.observe(PlannerQuery.Graph(graphList().single().id)).first() as GraphDetail
        assertEquals(3, g.nodes.size); assertEquals(2, g.edges.size)
        store.reopen(); assertEquals(state, store.state())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun resizingTheDockWhileWritingKeepsTheUnsentMessage() {
        tag("assistant-input")
        val height = mutableStateOf(840.dp)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(680.dp, 860.dp))) {
                    Box(Modifier.fillMaxWidth().height(height.value)) {
                        StackLifeApp(viewModel { WorkspaceViewModel(store.api) }, assistant, assistantPreference = preference)
                    }
                }
            }
        }
        val prompt = "先讨论，尚未发送"
        tag("assistant-input").performTextReplacement(prompt)
        for (window in listOf(410.dp, 840.dp)) {
            ui.runOnIdle { height.value = window }
            tag("assistant-input").assertTextContains(prompt)
        }
        reply("收到草稿")
        tag("assistant-send").performClick()
        await(hasText("收到草稿"))
        assertEquals(prompt, assistant.state.value.lines.first().text)
        assertEquals(1, server.requestCount)
    }

    @Test fun darkComposerUsesOnlyTheOpticalRimInGlassAndKeepsTheSolidInputOutline() {
        val dark = Appearance(theme = ThemeMode.DARK, palette = PaletteMode.SEED)
        val optical = tag("navigation-capsule").fetchSemanticsNode().config[SemanticsProperties.StateDescription] == "折射胶囊"
        for (scene in listOf("page", "chat")) {
            if (scene == "chat") {
                reply("收到")
                send("查看今天")
                await(hasText("收到"))
            }
            for (glass in listOf(false, true)) {
                runBlocking { store.apply(PlannerCommand.EditAppearance(AppearancePatch.Replace(dark.copy(assistantGlass = glass)))) }
                val material = if (glass && optical) "折射胶囊" else "实色胶囊"
                val shell = await(hasStateDescription(material) and hasAnyDescendant(hasTestTag("assistant-input")))
                fun checkRim() {
                    val pixels = shell.captureToImage().toPixelMap()
                    val contrast = buildList {
                        for (column in 1..3) for (top in listOf(true, false)) {
                            val x = pixels.width * column / 4
                            fun luminance(inset: Int) = pixels[x, if (top) inset else pixels.height - 1 - inset].luminance()
                            val fill = luminance(pixels.height / 8)
                            val edge = (0..pixels.height / 20).maxOf { luminance(it) }
                            add((edge + .05f) / (fill + .05f))
                        }
                    }
                    if (glass && optical) {
                        assertTrue("$scene: a hard outline covers the quiet side of the lens: $contrast", contrast.min() < 3f)
                    } else {
                        assertTrue("$scene: missing dark solid-field outline: $contrast", contrast.min() >= 3f)
                    }
                }
                checkRim()
                capture("assistant-dark-$scene-${if (glass) "glass" else "solid"}.png")
                tag("assistant-input").performClick().assertIsFocused()
                // Position and focus settle in Compose before Android has presented the IME.
                // Don't sample its pixels as if they were the composer border.
                ui.waitUntil(5_000) {
                    val node = shell.fetchSemanticsNode()
                    val view = (node.root as ViewRootForTest).view
                    ui.runOnIdle {
                        val frame = android.graphics.Rect().also(view::getWindowVisibleDisplayFrame)
                        ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true &&
                            node.positionOnScreen.y + node.size.height <= frame.bottom + 1
                    }
                }
                capture("assistant-dark-$scene-${if (glass) "glass" else "solid"}-focused.png")
                checkRim()
                val host = (shell.fetchSemanticsNode().root as ViewRootForTest).view
                ui.runOnIdle {
                    host.context.getSystemService(InputMethodManager::class.java)
                        .hideSoftInputFromWindow(host.windowToken, 0)
                }
            }
        }
    }

    @Test fun switchingPagesWithNoDraftUsesFreshAccessWithoutContactingTheService() {
        openScope()
        tag("assistant-scope-none").performScrollTo().performClick()
        await(hasText(ui.activity.getString(R.string.ui_ok)) and hasClickAction()).performClick()
        tag("nav:graphs").performClick()
        tag("assistant-send").assertContentDescriptionContains(ui.activity.getString(R.string.assistant_scope_all), substring = true)
        assertEquals(0, server.requestCount)
        toolCall("planner_query", """{"kind":"queue","limit":1}"""); reply("跨页读取")
        send("只读队首"); await(hasText("跨页读取"))
        assertFalse("不可外发的测试备注" in server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8())
        assertTrue("不可外发的测试备注" in server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8())
    }

    @Test fun changingRootTabsKeepsFocusAndSendsOnceForTheOriginalDate() {
        val prompt = "安排还是刚才那一天"
        openScope()
        await(hasText(ui.activity.getString(R.string.assistant_share_notes)) and hasClickAction()).performScrollTo().performClick()
        await(hasText(ui.activity.getString(R.string.ui_ok)) and hasClickAction()).performClick()
        val input = tag("assistant-input")
        input.performClick().performTextInput(prompt)
        val originLabel = input.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        // Hide the IME, not the field's focus; some compact docks omit navigation while the IME shows.
        ui.activityRule.scenario.onActivity { activity ->
            requireNotNull(activity.getSystemService(InputMethodManager::class.java))
                .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        }
        await(hasContentDescription("后一天")).performClick()
        input.assertIsFocused().assertTextContains(prompt)
        val before = input.fetchSemanticsNode()
        tag("nav:graphs").performClick()
        input.assertIsFocused().assertTextContains(prompt)
        val after = input.fetchSemanticsNode()
        assertEquals("Changing root pages must retain the focused editor", before.id, after.id)
        assertEquals("The persistent field must not jump", before.boundsInRoot, after.boundsInRoot)
        input.assertContentDescriptionEquals(originLabel)
        assertEquals(0, server.requestCount)
        capture("assistant-bound-draft.png")
        val scopeLabel = hasText("草稿范围：", substring = true)
        ui.onNode(scopeLabel).assertDoesNotExist()
        openScope()
        val shownScope = await(scopeLabel).fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        await(hasText(ui.activity.getString(R.string.ui_ok)) and hasClickAction()).performClick()
        input.assertTextContains(prompt)
        assertEquals(0, server.requestCount)
        reply("收到")
        tag("assistant-send").performClick()
        val origin = assistant.state.value.page as AssistantPage.Day
        assertFalse(assistant.state.value.grant.notes)
        assertEquals(ui.activity.getString(R.string.assistant_draft_scope, origin.scopeName()), shownScope)
        assertTrue(origin.date.toString() in originLabel && origin.zone.id in originLabel)
        val answer = await(hasText("收到"))
        val outbound = await(hasText(prompt))
        assertTrue(outbound.fetchSemanticsNode().boundsInRoot.left > answer.fetchSemanticsNode().boundsInRoot.left)
        assertEquals(1, server.requestCount)
        capture("assistant-chat.png")
        checkReplyFootprint("assistant")
        val body = server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8()
        assertTrue("selectedDate" in body && origin.date.toString() in body)
    }

    @Test fun noticeIsCollapsedByDefaultAndSeverityRemainsReadableWithoutColor() {
        reply("这是只读回复"); send("请读取队列"); await(hasText("这是只读回复"))
        val notice = tag("assistant-notice")
        notice.assertContentDescriptionEquals("提示与说明")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已收起"))
        ui.onNodeWithTag("assistant-notice-details").assertDoesNotExist()
        notice.performClick()
        tag("assistant-notice-details").assertIsDisplayed()
        notice.performClick()
        ui.onNodeWithTag("assistant-notice-details").assertDoesNotExist()
        assertEquals(1, server.requestCount)
        server.enqueue(MockResponse.Builder().code(401).body("private-server-body").build())
        send("再查一次")
        await(hasText("401", substring = true))
        notice.assertContentDescriptionEquals("错误与说明").performClick()
        tag("assistant-notice-details").assertIsDisplayed()
        capture("assistant-error-details.png")
        ui.onNodeWithText("private-server-body", substring = true).assertDoesNotExist()
        val stored = runBlocking {
            val history = store.db.conversationHistory()
            history.observeMessages(history.observeConversations().first().single().id).first()
        }
        assertEquals(HistoryRole.NOTICE, stored.last().role)
        assertEquals("请求未完成，本轮未更改日程。", stored.last().text)
        assertFalse(stored.any { "private-server-body" in it.text })
    }

    @Test fun configuringDoesNotSendOrArchiveTheDraftUntilTheNextExplicitSend() = runBlocking {
        connection.clear()
        val prompt = "先留在本机"
        val input = tag("assistant-input")
        input.performClick().performTextInput(prompt)
        input.performKeyInput { pressKey(Key.Enter) }
        input.assertTextContains("$prompt\n")
        assertEquals(0, server.requestCount)
        tag("assistant-send").performClick()
        await(hasText("配置模型服务")).assertIsDisplayed().performClick()
        val custom = await(hasText("自定义"))
        ui.waitUntil(5_000) { ui.onAllNodesWithTag("assistant-input").fetchSemanticsNodes().isEmpty() }
        custom.performScrollTo().performClick()
        tag("provider-url").performScrollTo().performTextReplacement("https://127.0.0.1:${server.port}/acceptance/v1")
        tag("provider-model").performScrollTo().performTextReplacement("本地验收模型")
        tag("provider-key").performScrollTo().performTextReplacement("only-this-fixture")
        tag("provider-save").performScrollTo().performClick()
        tag("assistant-input").assertTextContains("$prompt\n")
        assertNull(assistant.state.value.page)
        assertTrue(store.db.conversationHistory().observeConversations().first().isEmpty())
        assertEquals(0, server.requestCount)
        reply("已收到")
        tag("assistant-send").performClick()
        await(hasText("已收到")); assertEquals(1, server.requestCount)
        val request = Json.parseToJsonElement(requireNotNull(server.takeRequest(3, TimeUnit.SECONDS)).body!!.utf8()).jsonObject
        assertEquals("$prompt\n", request.getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonPrimitive.content)
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        assertEquals("", tag("assistant-input").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        assertEquals(1, server.requestCount)
        assertEquals(listOf("眼前的工作"), store.state().queue.map { it.title })
    }

    @Test fun replacingCredentialsAtTheSameAddressNeverForwardsPreviousMessagesToTheNewAccount() = runBlocking {
        reply("旧账户的内容"); send("只给旧账户"); await(hasText("旧账户的内容"))
        server.takeRequest(3, TimeUnit.SECONDS)!!
        connection.save("https://127.0.0.1:${server.port}/acceptance/v1", "本地验收模型", "replacement-fixture")
        send("不转发这句")
        await(hasText("服务配置已变更，本条消息未发送。请重新输入。"))
        tag("assistant-notice").assertContentDescriptionEquals("警告与说明")
        val state = assistant.state.value
        assertTrue(state.lines.isEmpty())
        assertTrue(assistant.draft(requireNotNull(state.composerId)).field.text.isEmpty())
        assertNull(state.pending); assertEquals(1, server.requestCount)
        reply("新答复"); send("给新账户"); await(hasText("新答复"))
        val sent = server.takeRequest(3, TimeUnit.SECONDS)!!
        assertEquals("Bearer replacement-fixture", sent.headers["Authorization"])
        val body = sent.body!!.utf8()
        assertTrue("给新账户" in body); assertFalse("不转发这句" in body || "旧账户" in body)
    }

    @Test fun cancelAndStaleConfirmationNeverApplyAnUnreviewedBatch() = runBlocking {
        val before = store.state()
        toolCall("planner_propose", composite); send("生成报告计划")
        await(hasText("放弃提案")).performClick(); assertEquals(before, store.state()); assertTrue(graphList().isEmpty())
        toolCall("planner_propose", composite); send("重新生成")
        tag("assistant-apply"); ui.activityRule.scenario.recreate(); attach(); tag("assistant-apply")
        store.apply(PlannerCommand.TaskAdd(TaskInput("用户手动添加"))); val changed = store.state()
        approve(); await(hasText("重新预览")); assertEquals(changed, store.state()); assertTrue(graphList().isEmpty())
        await(hasText("重新预览")).performClick(); tag("assistant-apply"); assertEquals(changed, store.state()); assertEquals(2, server.requestCount)
        await(hasText("放弃提案")).performClick(); assertTrue(graphList().isEmpty())
        val history = store.db.conversationHistory()
        val thread = history.observeConversations().first().single().id
        val statuses = kotlinx.coroutines.withTimeout(5_000) { history.observeMessages(thread)
            .first { lines -> lines.count { it.event?.status == ProposalStatus.DISCARDED } == 2 } }.mapNotNull { it.event }
        assertEquals(listOf(ProposalStatus.DISCARDED, ProposalStatus.STALE, ProposalStatus.DISCARDED), statuses.map { it.status })
        assertTrue(statuses[1].reason?.isNotBlank() == true)
        assertEquals(2, server.requestCount)
    }

    @Test fun expiredCapabilityWithoutAReceiptShowsFailedAndNeverClaimsApplied() = runBlocking {
        val before = store.state()
        toolCall("planner_propose", """{"commands":[{"kind":"task_add","title":"不应写入"}]}""")
        send("生成本地提案")
        val apply = tag("assistant-apply")
        val pending = requireNotNull(assistant.state.value.pending)
        store.api.discard(pending.proposalId)
        approve(apply)
        await(hasText("更改未获确认"))
        val history = store.db.conversationHistory()
        val event = history.observeMessages(history.observeConversations().first().single().id).first().single { it.event != null }.event!!
        assertEquals(ProposalStatus.FAILED, event.status)
        assertTrue(event.reason?.isNotEmpty() == true)
        assertEquals(before, store.state()); assertEquals(1, server.requestCount)
        ui.onNodeWithTag("assistant-apply").assertDoesNotExist()
    }

    @Test fun overLimitAndFailedPickerResultsRetainTheDraftUntilExplicitRemoval() {
        var selection = (1..6).map { android.net.Uri.parse("content://stacklife-fixture-missing/item/$it") }
        attach(photos = { selection })
        pickPhotos()
        await(hasText("本次选择未添加", substring = true))
        tag("assistant-send").assertIsNotEnabled()
        selection = selection.take(1)
        pickPhotos()
        val failed = await(hasText("图片 1 准备失败"))
        tag("assistant-input").performTextReplacement("还在编辑")
        tag("assistant-send").assertIsNotEnabled()
        failed.performClick(); await(hasText("重试")).performClick()
        await(hasText("图片 1 准备失败"))
        await(hasContentDescription("移除图片 1")).performClick()
        tag("assistant-send").assertIsEnabled()
        assertEquals(0, server.requestCount)
        assertTrue(runBlocking { store.db.conversationHistory().observeConversations().first().isEmpty() })
    }

    private fun expandTranscriptForCapture() {
        val handle = tag("planner-sheet-handle")
        val expand = androidx.compose.ui.semantics.SemanticsActions.Expand
        if (handle.fetchSemanticsNode().config.contains(expand)) handle.performSemanticsAction(expand)
        ui.waitForIdle()
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun undeclaredImageInputDoesNotTransferOwnershipOrSilentlySendOnlyText() {
        val history = store.db.conversationHistory()
        withChatPhoto(inst.targetContext, 180) { uri ->
            attach(photos = { listOf(uri) })
            pickPhotos()
            tag("assistant-input").performTextReplacement("不能省略这张图")
            await(hasTestTag("assistant-send") and isEnabled()).performClick()
        }
        await(hasText("未启用图片输入", substring = true))
        val draft = assistant.draft(requireNotNull(assistant.state.value.composerId))
        val image = (draft.items.single().status as AttachmentPreparation.Ready).attachment
        assertTrue(images.file(image.id).isFile)
        assertTrue(runBlocking { history.observeConversations().first().isEmpty() })
        await(hasContentDescription("移除图片 1")).performClick()
        ui.waitUntil(5_000) { !images.file(image.id).exists() }
        tag("assistant-input").assertTextContains("不能省略这张图")
        assertEquals(0, server.requestCount)
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun explicitImageOnlySendHistoryZoomAndReattachHaveIndependentFileOwnership() {
        val context = inst.targetContext
        val history = store.db.conversationHistory()
        runBlocking { connection.save("https://127.0.0.1:${server.port}/acceptance/v1", "本地验收模型", null, supportsImages = true) }
        withChatPhoto(context, 180) { first -> withChatPhoto(context, 240) { second ->
            var selection = listOf(first, second)
            attach(photos = { selection })
            pickPhotos()
            await(hasTestTag("assistant-send") and isEnabled())
            selection = (1..4).map { android.net.Uri.parse("content://unused/$it") }
            pickPhotos()
            await(hasText("本次选择未添加", substring = true))
            assertEquals(0, server.requestCount)
            assertTrue(runBlocking { history.attachmentIds().isEmpty() })
            reply("### 看到了两张图片\n\n第一张是**蓝色三角形**，第二张是**绿色圆形**。\n\n- 两张图片都在这条消息中\n- 未更改日程")
            tag("assistant-send").performClick(); await(hasText("看到了两张图片"))
        } }
        val sent = Json.parseToJsonElement(server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject["messages"]!!.jsonArray
        val parts = sent.last().jsonObject["content"]!!.jsonArray
        assertEquals(listOf("image_url", "image_url"), parts.map { it.jsonObject["type"]!!.jsonPrimitive.content })
        val thread = runBlocking { history.observeConversations().first().single() }
        assertTrue(thread.title.isNotBlank())
        val user = runBlocking { history.observeMessages(thread.id).first().first() }
        assertEquals("", user.text); assertEquals(listOf(180, 240), user.attachments.map { (it as ChatImage).width })
        assertTrue(user.attachments.all { images.file(it.id).isFile })
        expandTranscriptForCapture()
        tag("assistant-scroll").performScrollToIndex(0)
        await(hasContentDescription("图片 1，180 × 120")).assertIsDisplayed()
        await(hasContentDescription("图片 2，240 × 160")).assertIsDisplayed()
        await(hasText("蓝色三角形", substring = true)).assertIsDisplayed()
        capture("u3-chat-images-markdown.png")
        await(hasText("关闭")).performClick()
        tag("assistant-history").performClick(); tag("assistant-history-thread-${thread.id}").performClick()
        val image = user.attachments.first()
        val transcript = tag("assistant-history-messages")
        expandTranscriptForCapture()
        transcript.performScrollToIndex(0)
        await(hasContentDescription("图片 1，180 × 120")).assertIsDisplayed()
        await(hasContentDescription("图片 2，240 × 160")).assertIsDisplayed()
        await(hasText("蓝色三角形", substring = true)).assertIsDisplayed()
        capture("u3-history-images-markdown.png")
        transcript.performScrollToNode(hasTestTag("chat-image-${image.id}")); tag("chat-image-${image.id}").performClick()
        await(hasText("放大")).performClick(); await(hasText("200%"))
        tag("chat-reattach").performClick()
        await(hasTestTag("history-reply-send") and isEnabled())
        assertEquals(1, server.requestCount)
        val replyDraft = assistant.draft("history:${thread.id}")
        val duplicate = (replyDraft.items.single().status as AttachmentPreparation.Ready).attachment
        assertNotEquals(image.id, duplicate.id); assertTrue(images.file(duplicate.id).isFile)
        await(hasContentDescription("移除图片 1")).performClick()
        ui.waitUntil(5_000) { !images.file(duplicate.id).exists() }
        assertTrue(images.file(image.id).isFile)
        tag("history-reply-input").performTextReplacement("只发文字")
        reply("没有再次发图"); tag("history-reply-send").performClick(); await(hasText("没有再次发图"))
        val resumed = server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8()
        assertFalse("image_url" in resumed || "base64" in resumed)
        assertTrue("只发文字" in resumed && "看到了两张图片" in resumed)
        await(hasText("关闭")).performClick()
        tag("assistant-history").performClick(); tag("assistant-history-thread-${thread.id}").performClick()
        tag("assistant-history-messages").performScrollToNode(hasTestTag("chat-image-${image.id}"))
        tag("chat-image-${image.id}").performClick(); tag("chat-reattach").performClick()
        tag("history-reply-input").performTextReplacement("只重发第一张")
        reply("收到第一张"); await(hasTestTag("history-reply-send") and isEnabled()).performClick(); await(hasText("收到第一张"))
        val mixed = Json.parseToJsonElement(server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject["messages"]!!.jsonArray
        assertTrue(mixed.dropLast(1).all { it.jsonObject["content"] is JsonPrimitive })
        val attached = mixed.last().jsonObject["content"]!!.jsonArray
        assertEquals(listOf("text", "image_url"), attached.map { it.jsonObject["type"]!!.jsonPrimitive.content })
        assertEquals(parts.first(), attached.last())
        val orderedImages = runBlocking { history.observeMessages(thread.id).first().flatMap { line -> line.attachments.map { it as ChatImage } } }
        assertEquals(listOf(180, 240, 180), orderedImages.map { it.width })
        assertEquals(3, orderedImages.map { it.id }.distinct().size)
        await(hasText("关闭")).performClick()
        tag("assistant-history").performClick(); tag("assistant-history-thread-${thread.id}").performClick()
        tag("assistant-history-delete").performClick(); tag("assistant-history-confirm-delete").performClick()
        tag("assistant-history-empty")
        ui.waitUntil(5_000) { orderedImages.none { images.file(it.id).exists() } }
        assertTrue(runBlocking { history.attachmentIds().isEmpty() })
        assertEquals(3, server.requestCount)
    }

    @Test fun deniesUnauthorizedReadsMalformedWritesAndAuthenticationFailuresWithoutMutation() = runBlocking {
        val baseline = store.state()
        toolCall("planner_query", """{"kind":"frames"}"""); narrowFirstSend("读取未授权的栈", ReadArea.WORKSPACE.label)
        await(hasText("超出当前页面", substring = true)); assertEquals(1, server.requestCount)
        toolCall("planner_propose", """{"commands":[{"kind":"graph_create","title":"不能留下"},{"kind":"commit"}]}"""); send("错误工具参数")
        ui.waitUntil(8_000) { assistant.state.value.work == AssistantWork.IDLE && assistant.state.value.message != null }
        assertNull(assistant.state.value.pending)
        server.enqueue(MockResponse.Builder().code(401).body("private-server-body").build()); send("检查服务")
        await(hasText("401", substring = true)); assertFalse(assistant.state.value.message.orEmpty().contains("private-server-body"))
        assertEquals(baseline, store.state()); assertTrue(graphList().isEmpty()); assertEquals(3, server.requestCount)
    }

    @Test fun eightReadLimitStopsTheTurnAndImporterRequiresAPhoneAction() = runBlocking {
        repeat(9) { toolCall("planner_query", """{"kind":"current"}""") }; send("尝试反复读取")
        await(hasText("八次查询上限", substring = true)); assertEquals(9, server.requestCount)
        toolCall("planner_propose", """{"action":"open_course_import"}"""); send("请帮我导入课表")
        val button = await(hasText("打开本地课表导入器")); ui.onNodeWithTag("importMethodWeb").assertDoesNotExist()
        button.performClick(); tag("importMethodWeb"); tag("assistant-input").assertContentDescriptionContains("课表 · 助理消息")
        assertEquals(1, store.state().revision); assertEquals(10, server.requestCount)
    }

    @Test fun editingOnlyDurationPreservesUndisclosedNotesAndClosedRequestsCannotWrite() = runBlocking {
        val initial = store.state().queue.single()
        val steps = listOf(TaskStep("fixture-step", "仅本机步骤", true))
        val subject = EnergySubject.Task(initial.id)
        store.apply(PlannerCommand.TaskEdit(initial.id, steps = steps),
            PlannerCommand.SetEnergySettings(EnergySettings(enabled = true), store.state().revision),
            PlannerCommand.SetEventEffort(subject, EffortLevel.HEAVY, store.state().revision))
        val task = store.state().queue.single()
        toolCall("planner_query", """{"kind":"current"}""")
        toolCall("planner_propose", """{"commands":[{"kind":"task_edit","taskId":"${task.id}","minutes":45}]}""")
        narrowFirstSend("只把预计时长改成 45 分钟", ui.activity.getString(R.string.assistant_share_notes), "发送已授权事项的步骤"); approve()
        await(hasText("已应用这些更改。")); assertEquals(task.copy(minutes = 45), store.state().queue.single())
        assertEquals(EffortLevel.HEAVY, (store.api.observe(PlannerQuery.EventEnergy(subject)).first() as EventEnergyView).manual)
        repeat(2) {
            val sent = server.takeRequest(2, TimeUnit.SECONDS)!!.body!!.utf8()
            assertFalse("仅本机步骤" in sent || "不可外发的测试备注" in sent || "fixture-step" in sent)
        }
        val committed = store.state()
        server.enqueue(MockResponse.Builder().headersDelay(2, TimeUnit.SECONDS).body("""{"choices":[{"message":{"role":"assistant","content":"过时答复"},"finish_reason":"stop"}]}""").build())
        send("取消这一条"); ui.waitUntil(5_000) { server.requestCount == 3 }
        await(hasText("关闭")).performClick()
        reply("新对话"); send("重新开始"); await(hasText("新对话"))
        assertEquals(listOf("重新开始", "新对话"), assistant.state.value.lines.map { it.text })
        assertNull(assistant.state.value.pending); assertEquals(committed, store.state())
    }

    @Test fun energyExplanationQueriesOnSendAndKeepsChosenLimitsUntilTheConversationEnds() = runBlocking {
        val from = LocalDate.of(2026, 1, 2)
        val through = from.plusDays(6)
        val zone = ZoneId.of("Asia/Shanghai")
        ui.runOnUiThread { assistant.openEnergyExplanation(from, through, zone) }
        tag("assistant-input").assertTextContains(from.toString(), substring = true)
        assertEquals(Disclosure.All, assistant.state.value.grant); assertEquals(0, server.requestCount)
        val query = """{"kind":"energy_summary","fromDate":"$from","throughDate":"$through","zone":"${zone.id}"}"""
        toolCall("planner_query", query); reply("分析完成")
        tag("assistant-send").performClick(); await(hasText("分析完成"))
        assertEquals(2, server.requestCount)
        val initial = server.takeRequest(2, TimeUnit.SECONDS)!!.body!!.utf8()
        assertFalse("眼前的工作" in initial)
        val aggregates = server.takeRequest(2, TimeUnit.SECONDS)!!.body!!.utf8()
        assertTrue("recordedLoad" in aggregates); assertFalse("不可外发的测试备注" in aggregates)
        tag("assistant-attach").performClick()
        await(hasTestTag("assistant-energy-summary") and isEnabled()).performClick()
        val recipient = requireNotNull(connection.profile())
        val confirmation = isDialog() and hasAnyDescendant(hasTestTag("assistant-authorize-energy"))
        await(hasText("${recipient.baseUrl} · ${recipient.model}") and hasAnyAncestor(confirmation)).assertIsDisplayed()
        tag("assistant-authorize-energy").performClick()
        await(hasText(ui.activity.getString(R.string.ui_ok)) and hasClickAction()).performClick()
        assertEquals(2, server.requestCount)
        toolCall("planner_query", query); reply("只解释本地登记")
        send("只查我选的日期")
        await(hasText("只解释本地登记"))
        server.takeRequest(2, TimeUnit.SECONDS)
        val sent = Json.parseToJsonElement(server.takeRequest(2, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
            .getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonPrimitive.content
        assertTrue("plannedLoad" in sent && "recordedLoad" in sent)
        assertFalse("眼前的工作" in sent || "不可外发的测试备注" in sent)
        assertEquals(EnergyDisclosureRange(from.toEpochDay(), through.toEpochDay(), zone.id), assistant.state.value.grant.energy)
        toolCall("planner_query", query.replace(through.toString(), through.plusDays(1).toString()))
        send("改查另一段日期")
        await(hasText("精力摘要须使用所选日期范围和时区。", substring = true))
        assertEquals(5, server.requestCount)
    }

    @Test fun changedServiceRevokesUnsentEnergyRangeWithoutSendingTheDraft() = runBlocking {
        val date = LocalDate.of(2026, 1, 2)
        ui.runOnUiThread { assistant.openEnergyExplanation(date, date, ZoneId.of("Asia/Shanghai")) }
        tag("assistant-attach").performClick()
        await(hasTestTag("assistant-energy-summary") and isEnabled()).performClick()
        tag("assistant-authorize-energy").performClick()
        await(hasText(ui.activity.getString(R.string.ui_ok)) and hasClickAction()).performClick()
        assertTrue(assistant.state.value.grant.energy is EnergyDisclosureRange)
        connection.save("https://127.0.0.1:${server.port}/replacement/v1", "其他验收模型", "second-fixture-key")
        ui.waitUntil(5_000) { assistant.state.value.grant == Disclosure.All }
        tag("assistant-send").performClick()
        await(hasText("服务配置已变更", substring = true))
        assertEquals(0, server.requestCount)
        assertTrue(store.db.conversationHistory().observeConversations().first().isEmpty())
        val next = date.plusMonths(2)
        toolCall("planner_query", """{"kind":"energy_summary","fromDate":"$next","throughDate":"$next","zone":"UTC"}""")
        reply("新服务已读取")
        send("解释 $next 的摘要"); await(hasText("新服务已读取"))
        val first = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/replacement/v1/chat/completions", first.target)
        assertFalse(date.toString() in first.body!!.utf8())
        val result = server.takeRequest(2, TimeUnit.SECONDS)!!.body!!.utf8()
        assertTrue(next.toString() in result && "recordedLoad" in result); assertFalse("second-fixture-key" in result)
    }

    @Test fun reviewedCourseDraftOnlyExposesItsIdAndNeedsOneConfirmation() = runBlocking {
        val file = File.createTempFile("m5-course-", ".json", inst.targetContext.cacheDir)
        try {
            file.writeText("""[{"ZC":1,"KS":"2026-09-07","MONDAY":[{"KCMC":"本地课程","JSMC":"仅本机地点","JC":"5-6"}]}]""")
            attach(file)
            tag("nav:courses").performClick(); tag("course-import").performClick()
            tag("importMethodFile").performClick(); tag("importCourseFile").performClick()
            tag("importTerm:new").performClick(); tag("importTermName").performTextReplacement("秋季课表"); ui.chooseNumber("termWeeks", 2)
            ui.onNodeWithTag("assistant-input").assertDoesNotExist()
            tag("reviewCourseRows").performScrollTo().performClick()
            tag("previewCourseImportTop").performClick()
            tag("confirmCourseImportTop")
            toolCall("planner_query", """{"kind":"current"}"""); send("导入刚刚核对的课表")
            ui.waitUntil(10_000) { assistant.state.value.page is AssistantPage.CourseDraft }
            val draft = assistant.state.value.page as AssistantPage.CourseDraft
            toolCall("planner_propose", """{"commands":[{"kind":"course_import","draftId":"${draft.draftId}"}]}""")
            tag("assistant-apply")
            assertTrue((store.api.observe(PlannerQuery.Terms).first() as Terms).terms.isEmpty())
            repeat(2) {
                val sent = server.takeRequest(2, TimeUnit.SECONDS)!!.body!!.utf8()
                assertTrue(draft.draftId in sent); assertFalse("仅本机地点" in sent || "KCMC" in sent || "本地课程" in sent)
            }
            approve(); await(hasText("已应用这些更改。")); await(hasText("关闭")).performClick()
            val savedTerm = (store.api.observe(PlannerQuery.Terms).first() as Terms).terms.single()
            assertEquals(LocalDate.of(2026, 9, 7), savedTerm.firstMonday)
            await(hasTestTag("course-week") and hasText(savedTerm.displayLabel())).assertIsDisplayed()
            val week = store.api.observe(PlannerQuery.Week(savedTerm.id, 1)).first() as CourseWeek
            assertEquals("仅本机地点", week.classes.single().meeting.room); assertEquals(2, store.state().revision)
        } finally { file.delete() }
    }

    @Test fun historyOpensWithoutSendingAndCannotReplayAProposal() = runBlocking {
        val before = store.state()
        val prompt = "历史里的第一条消息"
        reply("这段答复保存在手机上"); send(prompt); await(hasText("这段答复保存在手机上"))
        toolCall("planner_propose", """{"commands":[{"kind":"task_add","title":"独立的历史任务"}]}""")
        send("加入一项任务")
        approve(); await(hasText("已应用这些更改。"))
        await(hasText("关闭")).performClick()
        val state = store.state()
        assertEquals(before.revision + 1, state.revision)
        val id = store.db.conversationHistory().observeConversations().first().single().id
        connection.clear()
        tag("assistant-input").performTextReplacement("未发送，不应进历史")
        tag("assistant-history").performClick(); tag("assistant-history-list").assertIsDisplayed()
        capture("assistant-history-list.png")
        tag("assistant-history-thread-$id").performClick()
        val transcript = tag("assistant-history-messages").assertIsDisplayed()
        transcript.performScrollToNode(hasText("已应用这些更改。"))
        await(hasText("已应用这些更改。")).assertIsDisplayed()
        transcript.performScrollToNode(hasText(prompt))
        await(hasText("这段答复保存在手机上")).assertIsDisplayed()
        ui.onNodeWithTag("assistant-apply").assertDoesNotExist()
        assertFalse(store.db.conversationHistory().observeMessages(id).first().any { it.text == "未发送，不应进历史" })
        capture("assistant-history-detail.png")
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        tag("assistant-history-thread-$id").assertIsDisplayed()
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        tag("assistant-input").assertTextContains("未发送，不应进历史")
        tag("assistant-history").performClick(); tag("assistant-history-thread-$id").performClick()
        tag("assistant-history-delete").performClick(); tag("assistant-history-confirm-delete").performClick()
        tag("assistant-history-empty").assertIsDisplayed()
        assertEquals(2, server.requestCount); assertEquals(state, store.state())
    }

    @Test fun threadTitleDisclosesTheCurrentRecipientWithoutSendingOrDiscardingTheDraft() = runBlocking {
        val history = store.db.conversationHistory()
        val id = history.sendUser(null, "Local", "Historical text", null, emptyList()).conversationId
        val profile = connection.save("https://localhost:${server.port}/other/v1", "New recipient", "fixture-only")
        val baseline = store.state()
        fun text(key: Int, vararg args: Any) = ui.activity.getString(key, *args)
        val title = text(io.github.nakanomk.stacklife.R.string.assistant_transcript)
        val info = hasContentDescription(text(io.github.nakanomk.stacklife.R.string.setting_info, title))
        val recipient = text(io.github.nakanomk.stacklife.R.string.assistant_history_recipient, profile.origin, profile.model)
        tag("assistant-history").performClick()
        await(hasText(text(io.github.nakanomk.stacklife.R.string.assistant_local_only))).assertIsDisplayed()
        tag("assistant-history-thread-$id").performClick()
        openScope("history-reply")
        await(hasText(profile.origin)).assertIsDisplayed()
        await(hasText(text(R.string.ui_ok)) and hasClickAction()).performClick()
        tag("history-reply-send").assertIsNotEnabled()
        tag("history-reply-input").performTextReplacement("Still local")
        ui.onNodeWithText(recipient).assertDoesNotExist()
        val anchor = await(info).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        val heading = await(hasText(title)).fetchSemanticsNode().boundsInRoot
        val button = anchor.fetchSemanticsNode().boundsInRoot
        assertTrue(button.left >= heading.right && button.top < heading.bottom && button.bottom > heading.top)
        anchor.performClick()
        await(hasText(recipient)).assertIsDisplayed()
        tag("assistant-history-back").performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText(recipient).fetchSemanticsNodes().isEmpty() }
        tag("history-reply-input").assertTextContains("Still local")
        assertEquals(0, server.requestCount)
        assertEquals(1, history.observeMessages(id).first().size)
        assertEquals(baseline, store.state())
    }

    @Test fun historicalFollowUpSendsOnlyRecentTextAndAppendsToTheOriginalThread() = runBlocking {
        val history = store.db.conversationHistory()
        val originalPage = AssistantPage.Day(LocalDate.of(2026, 10, 17), ZoneId.of("Asia/Shanghai"))
        val id = history.sendUser(null, originalPage.scopeName(), "最早的旧消息", originalPage.historyKey(), emptyList()).conversationId
        repeat(8) {
            history.append(id, HistoryRole.USER, "问题 $it")
            history.append(id, HistoryRole.ASSISTANT, "答复 $it")
        }
        history.append(id, HistoryRole.NOTICE, "不可执行的旧提案回执")
        val other = history.sendUser(null, "当前队列", "另一段不应发送的聊天", null, emptyList()).conversationId
        tag("nav:workspace").performClick()
        tag("assistant-history").performClick(); tag("assistant-history-thread-$id").performClick()
        checkReplyFootprint("history-reply")
        tag("history-reply-input").performTextReplacement("接着最后一条")
        val baseline = store.state()
        capture("history-continue.png")
        assertEquals(0, server.requestCount)
        assertEquals(18, history.observeMessages(id).first().size)
        reply("接上了")
        tag("history-reply-send").performClick(); await(hasText("接上了"))
        val body = Json.parseToJsonElement(server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
        val text = body.getValue("messages").jsonArray.map { it.jsonObject.getValue("content").jsonPrimitive.content }
        assertTrue("2026-10-17" in text[1] && "Asia/Shanghai" in text[1])
        assertEquals((2..7).flatMap { listOf("问题 $it", "答复 $it") } + "接着最后一条", text.drop(2))
        assertEquals(listOf(id, other), history.observeConversations().first().map { it.id })
        assertEquals(listOf("接着最后一条", "接上了"), history.observeMessages(id).first().takeLast(2).map { it.text })
        assertEquals(baseline, store.state())
    }

    @Test fun scopeSelectNoneBlocksCurrentReadsAndSelectAllRestoresOnDemandAccess() {
        openScope()
        tag("assistant-scope-none").performScrollTo().performClick()
        await(hasText(ui.activity.getString(R.string.ui_ok)) and hasClickAction()).performClick()
        toolCall("planner_query", """{"kind":"current"}""")
        send("不要读取本机数据")
        await(hasText("此对话未授权业务数据查询。", substring = true))
        val restricted = server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8()
        assertFalse("pageContext" in restricted || "眼前的工作" in restricted)
        openScope()
        tag("assistant-scope-all").performScrollTo().performClick()
        await(hasText(ui.activity.getString(R.string.ui_ok)) and hasClickAction()).performClick()
        toolCall("planner_query", """{"kind":"queue","limit":1}"""); reply("读取所选页")
        send("读取队首"); await(hasText("读取所选页"))
        assertFalse("不可外发的测试备注" in server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8())
        assertTrue("不可外发的测试备注" in server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8())
    }

    @Test fun changingDisclosureOnlyAffectsAnExplicitNewSendAndDoesNotForwardOldChat() {
        reply("先不读取"); send("上一段对话"); await(hasText("先不读取"))
        server.takeRequest(3, TimeUnit.SECONDS)!!
        tag("assistant-notice").performClick()
        await(hasText("调整数据范围")).performClick()
        val notes = hasText(ui.activity.getString(io.github.nakanomk.stacklife.R.string.assistant_share_notes))
        await(notes).performScrollTo().performClick()
        assertFalse(assistant.state.value.grant.notes); assertEquals(1, server.requestCount)
        tag("assistant-notice").performClick()
        toolCall("planner_query", """{"kind":"current"}"""); reply("读取完成")
        send("这次不读备注"); await(hasText("读取完成"))
        val request = server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8()
        assertFalse("上一段对话" in request || "先不读取" in request)
        assertFalse("不可外发的测试备注" in server.takeRequest(3, TimeUnit.SECONDS)!!.body!!.utf8())
    }

    @Test fun disablingFocusedComposerDismissesImeAndRestoresNavigationOnly() {
        val field = tag("assistant-input")
        field.performClick().performTextInput("只在本地")
        field.assertIsFocused()
        val view = (field.fetchSemanticsNode().root as ViewRootForTest).view
        fun keyboardVisible() = ui.runOnIdle {
            ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        ui.waitUntil(5_000) { keyboardVisible() }
        ui.runOnIdle { preference.setEnabled(false) }
        ui.waitUntil(5_000) { !keyboardVisible() }
        tag("navigation-capsule").assertIsDisplayed()
        ui.onNodeWithTag("assistant-input").assertDoesNotExist()
        ui.runOnIdle { preference.setEnabled(true) }
        tag("assistant-input").assertIsNotFocused()
        tag("assistant-send").assertIsNotEnabled()
        assertEquals(0, server.requestCount)
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun disablingAHistoryReplyClearsItsCloneButNotTheSavedPhoto() {
        val history = store.db.conversationHistory()
        runBlocking { connection.save("https://127.0.0.1:${server.port}/acceptance/v1", "本地验收模型", null, supportsImages = true) }
        withChatPhoto(inst.targetContext, 180) { uri ->
            attach(photos = { listOf(uri) })
            pickPhotos()
            reply("图片已收到")
            await(hasTestTag("assistant-send") and isEnabled()).performClick(); await(hasText("图片已收到"))
        }
        val thread = runBlocking { history.observeConversations().first().single().id }
        val saved = runBlocking { history.observeMessages(thread).first().first().attachments.single() }
        await(hasText("关闭")).performClick()
        tag("assistant-history").performClick(); tag("assistant-history-thread-$thread").performClick()
        tag("assistant-history-messages").performScrollToNode(hasTestTag("chat-image-${saved.id}"))
        tag("chat-image-${saved.id}").performClick(); tag("chat-reattach").performClick()
        await(hasTestTag("history-reply-send") and isEnabled())
        val clone = (assistant.draft("history:$thread").items.single().status as AttachmentPreparation.Ready).attachment
        tag("history-reply-input").performTextReplacement("不要保存草稿")
        ui.runOnIdle { preference.setEnabled(false) }
        ui.waitUntil(5_000) { !images.file(clone.id).exists() }
        assertTrue(images.file(saved.id).isFile)
        ui.onNodeWithTag("assistant-history-messages").assertDoesNotExist()
        ui.runOnIdle { preference.setEnabled(true) }
        tag("assistant-history").performClick(); tag("assistant-history-thread-$thread").performClick()
        tag("history-reply-send").assertIsNotEnabled()
        assertEquals(listOf(saved.id), runBlocking { history.attachmentIds() })
        assertEquals(1, server.requestCount)
        tag("assistant-history-messages").performScrollToNode(hasTestTag("chat-image-${saved.id}"))
        tag("chat-image-${saved.id}").performClick(); tag("chat-reattach").performClick()
        reply("已重新发送")
        await(hasTestTag("history-reply-send") and isEnabled()).performClick(); await(hasText("已重新发送"))
        ui.runOnIdle { preference.setEnabled(false) }
        ui.onNodeWithTag("assistant-sheet").assertDoesNotExist()
        val owned = runBlocking { history.attachmentIds() }
        assertEquals(2, owned.distinct().size)
        assertTrue(owned.all { images.file(it).isFile })
        assertEquals(2, server.requestCount)
    }

    @Test fun disablingCancelsTheLiveHttpCallAndReenablesWithoutSending() = runBlocking {
        val before = store.state()
        send("取消正在等待的答复")
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        val history = store.db.conversationHistory()
        val thread = history.observeConversations().first().single().id
        ui.runOnIdle { preference.setEnabled(false) }
        ui.waitUntil(5_000) { assistant.state.value.page == null }
        withTimeout(5_000) { requestCanceled.await() }
        reply("这个迟到答复不得回到界面")
        tag("navigation-capsule")
        ui.onNodeWithTag("assistant-sheet").assertDoesNotExist()
        ui.runOnIdle { preference.setEnabled(true) }
        tag("assistant-send").assertIsNotEnabled()
        assertNull(assistant.state.value.page)
        assertEquals(listOf(HistoryRole.USER), history.observeMessages(thread).first().map { it.role })
        assertEquals(before, store.state())
        assertEquals(1, server.requestCount)
        reply("新会话")
        send("重新开始"); await(hasText("新会话"))
        assertEquals(listOf("重新开始", "新会话"), assistant.state.value.lines.map { it.text })
    }

    @Test fun attachmentHelpInHistoryIsIndependentOfPickingAndTracksLocalCapabilities() = runBlocking {
        var launches = 0
        attach(picker = documentPickerReturning { accepted ->
            assertTrue(PDF_MIME in accepted)
            launches++
            null
        })
        connection.save("https://api.openai.com/v1", "gpt-5.4-mini", "fixture-only", supportsImages = true)
        val history = store.db.conversationHistory()
        val thread = history.sendUser(null, "Local", "Historical text", null, emptyList()).conversationId
        tag("assistant-history").performClick()
        tag("assistant-history-thread-$thread").performClick()
        tag("history-reply-input").performTextReplacement("保留草稿")
        fun text(id: Int) = ui.activity.getString(id)
        fun info(id: Int) = await(hasContentDescription(ui.activity.getString(R.string.setting_info, text(id))) and hasClickAction())
        val imageLimits = text(R.string.chat_image_limits)
        val pdfLimits = text(R.string.chat_document_pdf_limits)
        val locked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reader = launch(Dispatchers.IO) { connection.exclusive { locked.complete(Unit); release.await() } }
        try {
            withTimeout(5_000) { locked.await() }
            tag("history-reply-attach").performClick()
            tag("history-reply-pick-photos").assertTextEquals(text(R.string.chat_pick_images)).assertIsEnabled()
            tag("history-reply-pick-document").assertTextEquals(text(R.string.chat_pick_document)).assertIsNotEnabled()
            ui.onNodeWithText(imageLimits).assertDoesNotExist()
            ui.onNodeWithText(text(R.string.chat_reading_capabilities)).assertDoesNotExist()
            info(R.string.chat_pick_images).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
            await(hasText(imageLimits)).assertIsDisplayed()
            ui.onNodeWithText(text(R.string.chat_reading_capabilities)).assertDoesNotExist()
            inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            val documentInfo = info(R.string.chat_pick_document).assertIsEnabled()
            inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB)
            documentInfo.performSemanticsAction(SemanticsActions.RequestFocus)
            documentInfo.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
            await(hasText(text(R.string.chat_reading_capabilities))).assertIsDisplayed()
            ui.onNodeWithText(imageLimits).assertDoesNotExist()
        } finally { release.complete(Unit); reader.join() }
        await(hasText(pdfLimits)).assertIsDisplayed()
        await(hasText(text(R.string.ui_ok)) and hasClickAction()).performClick()
        tag("history-reply-pick-document").assertIsEnabled()
        ui.onNodeWithText(pdfLimits).assertDoesNotExist()
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        tag("history-reply-input").assertTextContains("保留草稿")
        assertEquals(0, launches)
        tag("history-reply-attach").performClick()
        await(hasTestTag("history-reply-pick-document") and isEnabled()).performClick()
        assertEquals(1, launches)
        assertEquals(0, server.requestCount)
        assertEquals(1, history.observeMessages(thread).first().size)
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun documentOnlySendSurvivesCancellationAndHistoryContinuationDoesNotReplayFile() = runBlocking {
        val note = "unique-file-content/只在本轮发送"
        withChatDocument(inst.targetContext, "txt", "text/plain", note.encodeToByteArray()) { uri ->
            attach(picker = documentPickerReturning { accepted ->
                check("text/plain" in accepted && PDF_MIME !in accepted)
                uri
            })
            tag("assistant-attach").performClick()
            ui.onNodeWithText("当前连接不支持 PDF", substring = true).assertDoesNotExist()
            await(hasContentDescription(ui.activity.getString(R.string.setting_info, ui.activity.getString(R.string.chat_pick_document)))).performClick()
            await(hasText("当前连接不支持 PDF", substring = true))
            await(hasText(ui.activity.getString(R.string.ui_ok)) and hasClickAction()).performClick()
            await(hasTestTag("assistant-pick-document") and isEnabled()).performClick()
            await(hasTestTag("assistant-send") and isEnabled())
        } // URI is no longer readable
        assertEquals(0, server.requestCount)
        tag("assistant-send").performClick()
        val request = requireNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        assertNotNull(request.handshake)
        val messages = Json.parseToJsonElement(request.body!!.utf8()).jsonObject.getValue("messages").jsonArray
        val part = messages.last().jsonObject.getValue("content").jsonArray.single().jsonObject
        assertEquals("text", part.getValue("type").jsonPrimitive.content)
        assertEquals(note, part.getValue("text").jsonPrimitive.content)
        assertTrue(messages.dropLast(1).none { note in it.toString() })
        val history = store.db.conversationHistory()
        val thread = history.observeConversations().first().single().id
        ui.runOnIdle { preference.setEnabled(false) }
        ui.waitUntil(5_000) { assistant.state.value.page == null }
        withTimeout(5_000) { requestCanceled.await() }
        reply("已取消的答复")
        val line = history.observeMessages(thread).first().single()
        assertEquals(HistoryRole.USER, line.role); assertEquals("", line.text)
        val document = line.attachments.single() as ChatDocument
        assertEquals(note, images.file(document.id).readText())
        ui.runOnIdle { preference.setEnabled(true) }
        tag("assistant-history").performClick(); tag("assistant-history-thread-$thread").performClick()
        await(hasText(document.displayName))
        tag("history-reply-input").performTextReplacement("只发送这条新消息")
        reply("收到新消息")
        tag("history-reply-send").performClick(); await(hasText("收到新消息"))
        val resumed = requireNotNull(server.takeRequest(3, TimeUnit.SECONDS)).body!!.utf8()
        assertTrue("只发送这条新消息" in resumed)
        assertFalse(note in resumed || document.displayName in resumed)
        assertEquals(2, server.requestCount)
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun canceledFilePickerKeepsTextAndChangedRecipientCannotClaimTheDraft(): Unit = runBlocking {
        withChatDocument(inst.targetContext, "txt", "text/plain", "私有正文".encodeToByteArray()) { uri ->
            var selection: android.net.Uri? = null
            attach(picker = documentPickerReturning { selection })
            tag("assistant-input").performTextReplacement("保留草稿")
            fun pick() {
                tag("assistant-attach").performClick()
                await(hasTestTag("assistant-pick-document") and isEnabled()).performClick()
            }
            pick()
            tag("assistant-input").assertTextContains("保留草稿")
            ui.onNodeWithContentDescription("移除文件 1").assertDoesNotExist()
            selection = uri
            pick()
            await(hasContentDescription("移除文件 1"))
            await(hasTestTag("assistant-send") and isEnabled())
        }
        connection.save("https://127.0.0.1:${server.port}/different/v1", "另一个模型", null)
        tag("assistant-send").performClick()
        await(hasText("文件接收方已更改", substring = true))
        assertEquals(0, server.requestCount)
        assertTrue(store.db.conversationHistory().observeConversations().first().isEmpty())
        await(hasContentDescription("移除文件 1")).performClick()
        tag("assistant-input").assertTextContains("保留草稿")
    }

    @Test fun disablingRevokesThePendingProposalButKeepsItsDiscardReceipt() = runBlocking {
        val before = store.state()
        toolCall("planner_propose", """{"commands":[{"kind":"task_add","title":"未确认任务"}]}""")
        send("提案"); tag("assistant-apply")
        val ticket = requireNotNull(assistant.state.value.ticket)
        val proposal = requireNotNull(assistant.state.value.pending)
        val history = store.db.conversationHistory()
        val thread = history.observeConversations().first().single().id
        ui.runOnIdle { preference.setEnabled(false) }
        ui.waitUntil(5_000) { assistant.state.value.page == null }
        withTimeout(5_000) { history.observeMessages(thread).first { lines -> lines.any { it.event?.status == ProposalStatus.DISCARDED } } }
        assertTrue(store.api.commit(proposal.proposalId) is CommitResult.Rejected)
        ui.runOnIdle { preference.setEnabled(true); assistant.confirm(ticket) }
        tag("assistant-send").assertIsNotEnabled()
        ui.onNodeWithTag("assistant-apply").assertDoesNotExist()
        assertEquals(before, store.state())
        assertEquals(1, server.requestCount)
    }

    @Test fun disablingAndReenablingDuringConfirmedSaveRecordsExactlyOneRealReceipt() = runBlocking {
        val before = store.state()
        toolCall("planner_propose", """{"commands":[{"kind":"task_add","title":"仅保存一次"}]}""")
        send("保存测试"); val apply = tag("assistant-apply")
        val proposal = requireNotNull(assistant.state.value.pending)
        val ticket = requireNotNull(assistant.state.value.ticket)
        val eventId = requireNotNull(assistant.state.value.eventId)
        val history = store.db.conversationHistory()
        val thread = history.observeConversations().first().single().id
        val locked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writer = launch(Dispatchers.IO) { store.db.withTransaction { locked.complete(Unit); release.await() } }
        try {
            withTimeout(5_000) { locked.await() }
            approve(apply)
            assertEquals(AssistantWork.COMMIT, assistant.state.value.work)
            ui.runOnIdle { preference.setEnabled(false) }
            ui.waitUntil(5_000) { assistant.state.value.page == null }
            ui.runOnIdle { preference.setEnabled(true) }
            ui.runOnIdle { assistant.confirm(ticket) }
        } finally { release.complete(Unit); writer.join() }
        val lines = withTimeout(5_000) { history.observeMessages(thread).first { lines -> lines.any { it.event?.status == ProposalStatus.APPLIED } } }
        val saved = lines.single { it.event != null }
        assertEquals(eventId, saved.id)
        assertEquals(proposal.changes, saved.event!!.changes)
        tag("assistant-send").assertIsNotEnabled()
        ui.onNodeWithTag("assistant-sheet").assertDoesNotExist()
        val after = store.state()
        assertEquals(before.revision + 1, after.revision)
        assertEquals(1, after.queue.count { it.title == "仅保存一次" })
        assertEquals(1, server.requestCount)
    }

    @Test fun resultFromDisabledPickerCannotAttachToTheReenabledComposer() {
        var pending: (() -> Unit)? = null
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.PickMultipleVisualMedia)
                    pending = { dispatchResult(requestCode, listOf(android.net.Uri.parse("content://missing.test/late"))); Unit }
                }
            }
        }
        attach(picker = picker)
        tag("assistant-input").performTextReplacement("不保留")
        pickPhotos()
        ui.runOnIdle { preference.setEnabled(false) }
        ui.onNodeWithTag("assistant-composer").assertDoesNotExist()
        ui.runOnIdle { preference.setEnabled(true) }
        tag("assistant-send").assertIsNotEnabled()
        ui.runOnIdle { requireNotNull(pending).invoke() }
        tag("assistant-input").performTextReplacement("新草稿")
        tag("assistant-send").assertIsEnabled()
        assertEquals(0, server.requestCount)
    }

    @Test fun switchPersistsAcrossFreshActivityWithoutDockGapAndConnectionRemainsEditable() {
        tag("assistant-input").performTextReplacement("不保留的草稿")
        await(hasContentDescription("设置") and hasClickAction()).performClick()
        val control = hasText(ui.activity.getString(io.github.nakanomk.stacklife.R.string.assistant_enabled_label)) and hasClickAction()
        await(hasScrollToIndexAction()).performScrollToNode(control)
        await(control).performScrollTo().performClick()
        ui.onNodeWithTag("assistant-input").assertDoesNotExist()
        val connectionRow = hasText(ui.activity.getString(io.github.nakanomk.stacklife.R.string.ui_model_connection)) and hasClickAction()
        await(hasScrollToIndexAction()).performScrollToNode(connectionRow)
        await(connectionRow).performScrollTo().performClick()
        tag("provider-model").assertTextContains("本地验收模型")
        tag("provider-key").assertIsEnabled()

        // A new Activity, ViewModelStore and preferences reader; no saved navigation or composition.
        val fresh = AssistantPreference(preferenceContext)
        assertFalse(fresh.enabled)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                StackLifeApp(viewModel { WorkspaceViewModel(store.api) },
                    viewModel { AssistantModel(store.api, connection, transport, store.db.conversationHistory(), images) },
                    assistantPreference = fresh)
            } }
            val nav = tag("navigation-capsule").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            ui.onNodeWithTag("assistant-input").assertDoesNotExist()
            val axis = tag("day-axis").fetchSemanticsNode().boundsInRoot
            assertTrue("Unexpected empty assistant slot: nav=$nav, axis=$axis",
                nav.top - axis.bottom in -1f..with(ui.density) { 8.dp.toPx() + 1f })
            tag("nav:courses").performClick()
            tag("course-import").performClick(); tag("importMethodFile").performClick()
            tag("importCourseFile").assertIsDisplayed()
            ui.onNodeWithTag("assistant-input").assertDoesNotExist()
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun disablingInsideReviewedImportRevokesOnlyAssistantAndManualConfirmationStillSaves() = runBlocking {
        val file = File.createTempFile("disable-course-", ".json", inst.targetContext.cacheDir)
        try {
            file.writeText("""[{"ZC":1,"KS":"2026-09-07","MONDAY":[{"KCMC":"手动保留","JC":"5-6"}]}]""")
            attach(file)
            tag("nav:courses").performClick(); tag("course-import").performClick()
            tag("importMethodFile").performClick(); tag("importCourseFile").performClick()
            tag("importTerm:new").performClick(); tag("importTermName").performTextReplacement("课表")
            ui.chooseNumber("termWeeks", 2)
            tag("reviewCourseRows").performScrollTo().performClick(); tag("previewCourseImportTop").performClick()
            reply("只核对，未保存"); send("核对"); await(hasText("只核对，未保存"))
            val id = (assistant.state.value.page as AssistantPage.CourseDraft).draftId
            ui.runOnIdle { preference.setEnabled(false) }
            tag("confirmCourseImportTop").assertIsEnabled()
            ui.onNodeWithTag("assistant-input").assertDoesNotExist()
            assertTrue(store.api.preview(listOf(PlannerCommand.CourseImport(id))) is PreviewResult.Rejected)
            tag("confirmCourseImportTop").performClick()
            tag("course-week")
            val term = (store.api.observe(PlannerQuery.Terms).first() as Terms).terms.single()
            val week = store.api.observe(PlannerQuery.Week(term.id, 1)).first() as CourseWeek
            assertEquals("手动保留", week.classes.single().meeting.title)
            assertEquals(1, server.requestCount)
        } finally { file.delete() }
    }

    private val localSlot = LocalDate.now().atTime(16, 0).atZone(ZoneId.systemDefault()).toOffsetDateTime()
    private val composite = """{"commands":[
        {"kind":"graph_create","title":"报告计划","ref":"g"},
        {"kind":"graph_patch","graphId":"@g","edits":[{"kind":"add_node","title":"查资料","ref":"a"},{"kind":"add_node","title":"写提纲","ref":"b"},{"kind":"add_node","title":"交报告","ref":"c"},{"kind":"add_edge","from":"@a","to":"@b"},{"kind":"add_edge","from":"@b","to":"@c"}]},
        {"kind":"graph_frame","graphId":"@g","goalId":"@c","ref":"f","taskRefs":{"@a":"ta"}},
        {"kind":"frame_restore","frameId":"@f","mode":"selected","taskIds":["@ta"]},
        {"kind":"set_schedule","scheduleId":"@ta","pattern":{"kind":"once","start":"$localSlot","durationMinutes":30}}]}"""
}

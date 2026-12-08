package io.github.nakanomk.stacklife.assistant

import kotlinx.serialization.json.*
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

/** CPU / serialization only. Synthetic data, no DNS, TLS, provider or device timing. */
class ChatTransportPerformanceTest {
    private val profile = serviceProfile("https://fixture.invalid/v1", "fixture-model")
    private val prompt = buildJsonArray { addJsonObject { put("role", "user"); put("content", "安排 30 个任务") } }
    private val names = setOf("planner_query", "planner_propose")
    private val response = Response.Builder().request(Request.Builder().url(profile.baseUrl).build())
        .protocol(Protocol.HTTP_1_1).code(200).message("OK")
    private val measuring = java.lang.Boolean.getBoolean("stacklife.measureUnitTests")
    private val rounds = if (measuring) -5 until 30 else 0..0

    private fun report(stage: String, bytes: Int, ns: LongArray) {
        ns.sort()
        println("protocol $stage warm=5 n=30 bytes=$bytes p50_ns=${ns[14]} p95_ns=${ns[28]}")
    }

    private fun measureRequest(label: String, messages: JsonArray) {
        val expected = """{"model":"fixture-model","messages":$messages,"tools":$plannerToolDefinitions,"stream":false,"parallel_tool_calls":true}""".encodeToByteArray()
        val ns = if (measuring) LongArray(30) else null
        for (i in rounds) {
            Buffer().use { sink ->
                val start = if (ns != null && i >= 0) System.nanoTime() else 0L
                prepareBody(profile, messages, plannerToolDefinitions, null).writeTo(sink)
                if (ns != null && i >= 0) ns[i] = System.nanoTime() - start
                if (i == rounds.last) assertArrayEquals(expected, sink.readByteArray())
            }
        }
        ns?.let { report("assemble_write/$label", expected.size, it) }
    }

    private fun measureReply(label: String, name: String, arguments: String) {
        val message = """{"role":"assistant","content":null,"tool_calls":[{"id":"q1","type":"function","function":{"name":"$name","arguments":${JsonPrimitive(arguments)}}}]}"""
        val bytes = """{"choices":[{"finish_reason":"tool_calls","message":$message}]}""".encodeToByteArray()
        val expected = ModelToolCall("q1", name, Json.parseToJsonElement(arguments).jsonObject)
        val replay = Json.parseToJsonElement(message)
        val ns = if (measuring) LongArray(30) else null
        for (i in rounds) {
            response.body(bytes.toResponseBody()).build().use {
                val start = if (ns != null && i >= 0) System.nanoTime() else 0L
                val reply = readReply(it, names, "fixture-only-bearer")
                val actual = reply.toolCalls.single()
                if (ns != null && i >= 0) ns[i] = System.nanoTime() - start
                if (i == rounds.last) {
                    assertEquals(expected, actual)
                    assertEquals(replay, reply.replay)
                }
            }
        }
        ns?.let { report("read_arguments/$label", bytes.size, it) }
    }

    @Test fun smallQueryTurn() {
        measureRequest("query", prompt)
        measureReply("query", "planner_query", """{ "kind": "current" }""")
    }

    @Test fun pagedWeekAndFullProposal() {
        val turns = buildJsonArray {
            add(prompt.single())
            for (offset in listOf(0, 24)) {
                val args = buildJsonObject {
                    put("kind", "planning_context"); put("fromDate", "2026-12-03"); put("throughDate", "2026-12-09")
                    put("zone", "Asia/Shanghai"); put("offset", offset); put("limit", 24)
                }
                val id = "page-$offset"
                addJsonObject { put("role", "assistant"); put("content", JsonNull); putJsonArray("tool_calls") {
                    addJsonObject { put("id", id); put("type", "function"); putJsonObject("function") {
                        put("name", "planner_query"); put("arguments", args.toString())
                    } }
                } }
                val facts = buildJsonObject {
                    putJsonArray("tasks") { for (i in offset until minOf(offset + 24, 30)) addJsonObject {
                        put("taskId", "task-$i"); put("title", "Synthetic $i"); put("minutes", 30)
                    } }
                    putJsonArray("busy") { for (day in 3..7) addJsonObject {
                        put("start", "2026-12-0${day}T09:00:00+08:00"); put("end", "2026-12-0${day}T10:00:00+08:00")
                    } }
                }
                addJsonObject { put("role", "tool"); put("tool_call_id", id); put("content", facts.toString()) }
            }
        }
        measureRequest("paged_week", turns)
        val args = buildJsonObject { putJsonArray("commands") { repeat(64) { i -> addJsonObject {
            put("kind", "task_add"); put("title", "Synthetic $i"); put("minutes", 30)
        } } } }
        measureReply("64_steps", "planner_propose", args.toString())
    }
}

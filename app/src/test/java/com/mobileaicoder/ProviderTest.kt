package com.mobileaicoder

import com.mobileaicoder.agent.*
import com.mobileaicoder.providers.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProviderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val tool = ToolDef("read_file", "d", buildJsonObject { put("type", "object") })

    @Test fun anthropicToolUseRoundTrip() = runBlocking {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody("""{"content":[{"type":"text","text":"ok"},{"type":"tool_use","id":"t1","name":"read_file","input":{"path":"a"}}]}"""))
        val p = AnthropicProvider(server.url("/").toString(), "KEY", "m")
        val reply = p.chat("sys", listOf(Msg.User("hi")), listOf(tool))
        assertEquals("ok", reply.text); assertEquals("read_file", reply.toolCalls.single().name)
        val req = server.takeRequest()
        assertEquals("/v1/messages", req.path); assertEquals("KEY", req.getHeader("x-api-key"))
        server.shutdown()
    }

    @Test fun anthropicMergesConsecutiveToolResults() {
        val p = AnthropicProvider("http://x", "k", "m")
        val calls = listOf(ToolCall("a", "read_file", JsonObject(emptyMap())), ToolCall("b", "read_file", JsonObject(emptyMap())))
        val body = p.buildBody("", listOf(Msg.User("q"), Msg.Assistant("", calls), Msg.ToolResult("a", "read_file", "1", false), Msg.ToolResult("b", "read_file", "2", true)), emptyList())
        val msgs = body["messages"]!!.jsonArray
        assertEquals(3, msgs.size)
        assertEquals(2, msgs[2].jsonObject["content"]!!.jsonArray.size)
    }

    @Test fun openAiToolCallParsing() = runBlocking {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"x\"}"}}]}}]}"""))
        val p = OpenAiCompatProvider(server.url("/v1").toString(), "KEY", "m")
        val reply = p.chat("sys", listOf(Msg.User("hi")), listOf(tool))
        assertEquals("x", reply.toolCalls.single().args["path"]!!.jsonPrimitive.content)
        assertEquals("Bearer KEY", server.takeRequest().getHeader("Authorization"))
        server.shutdown()
    }

    @Test fun localModelsGetLowTemperatureOthersDoNot() {
        val low = OpenAiCompatProvider("http://x", "", "local", 0.3).buildBody("", listOf(Msg.User("q")), emptyList())
        assertEquals(0.3, low["temperature"]!!.jsonPrimitive.double, 0.0001)
        assertNull(OpenAiCompatProvider("http://x", "k", "m").buildBody("", listOf(Msg.User("q")), emptyList())["temperature"])
    }

    @Test fun httpErrorSurfacesWithoutKey() = runBlocking {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setResponseCode(401).setBody("bad key"))
        val e = runCatching { OpenAiCompatProvider(server.url("/").toString(), "SECRET123", "m").chat("", listOf(Msg.User("x")), emptyList()) }.exceptionOrNull()
        assertTrue(e is ProviderException && e.httpStatus == 401 && "SECRET123" !in e.message!!)
        server.shutdown()
    }

    @Test fun agentLoopWritesFileOnlyWhenApproved() = runBlocking {
        val ws = Workspace(tmp.newFolder("p"))
        var step = 0
        val fake = object : AiProvider {
            override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply =
                if (step++ == 0) AiReply("", listOf(ToolCall("1", "write_file", buildJsonObject { put("path", "hello.txt"); put("content", "hi") })))
                else AiReply("done", emptyList())
        }
        val events = mutableListOf<AgentEvent>()
        AgentEngine(fake, ws).run(mutableListOf(), "go", Mode.AGENT, approve = { false }) { events += it }
        assertFalse(ws.resolve("hello.txt").exists())
        step = 0
        AgentEngine(fake, ws).run(mutableListOf(), "go", Mode.AGENT, approve = { true }) { events += it }
        assertEquals("hi", ws.read("hello.txt"))
        // plan mode must not expose write tools
        step = 0; ws.delete("hello.txt")
        AgentEngine(fake, ws).run(mutableListOf(), "go", Mode.PLAN, approve = { true }) { events += it }
        assertFalse(ws.resolve("hello.txt").exists())
    }
}

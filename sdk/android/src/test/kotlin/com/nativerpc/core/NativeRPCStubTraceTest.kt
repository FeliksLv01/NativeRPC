package com.nativerpc.core

import com.nativerpc.connection.NativeRPCJSRuntime
import kotlinx.serialization.json.*
import com.nativerpc.dsl.serviceDefinition
import com.nativerpc.dsl.replyBeforeAction
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NativeRPCStubTraceTest {
    private val mainDispatcher = UnconfinedTestDispatcher()
    private var stub: NativeRPCStub? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        NativeRPCServiceCenter.register(TRACE_SERVICE) { TraceRPCService() }
    }

    @After
    fun tearDown() {
        stub?.shutdown()
        stub = null
        NativeRPCServiceCenter.reset()
        Dispatchers.resetMain()
    }

    @Test
    fun `react functions run synchronously and scopes close independently`() {
        val runtime = NativeRPCJSRuntime()
        fun open() = runtime.open(NativeRPCConnectionType.REACT_NATIVE, listOf(TRACE_SERVICE)) { _, _ -> }
        fun call(scope: String, method: String): JsonObject {
            val frame = """{"id":"1","method":"trace.$method"}"""
            return Json.parseToJsonElement(runtime.dispatch(scope, frame, true)).jsonObject
        }
        val first = open()
        val second = open()
        try {
            assertEquals("1", call(first, "version")["result"]?.jsonPrimitive?.content)
            val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                worker.submit {
                    val id = Thread.currentThread().id.toString()
                    assertEquals(id, call(first, "callerThread")["result"]?.jsonPrimitive?.content)
                    val bytes = com.nativerpc.connection.NativeRPCFFIRuntime.callBinarySync(first, TRACE_SERVICE, "callerThread", byteArrayOf())
                    assertEquals(id, com.nativerpc.dsl.NativeRPCBinaryReader(bytes).readString())
                }.get(5, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                worker.shutdownNow()
            }
            assertTrue(call(first, "echo").containsKey("error"))
            fun invoke(name: String, params: String): JsonObject {
                val frame = """{"id":"2","method":"trace.$name","params":$params}"""
                return Json.parseToJsonElement(runtime.dispatch(first, frame, true)).jsonObject
            }
            assertEquals("HELLO", invoke("upper", """["hello"]""")["result"]?.jsonPrimitive?.content)
            assertEquals(5, invoke("sum", "[2,3]")["result"]?.jsonPrimitive?.int)
            assertEquals("v2", invoke("format", """["v",2,true]""")["result"]?.jsonPrimitive?.content)
            for (invalid in listOf("[2]", "[1,2,3]", "[true,2]")) {
                assertEquals(-32602, invoke("sum", invalid)["error"]?.jsonObject?.get("code")?.jsonPrimitive?.int)
            }
            runtime.close(first)
            assertTrue(call(first, "version").containsKey("error"))
            assertEquals("1", call(second, "version")["result"]?.jsonPrimitive?.content)
        } finally {
            runtime.closeAll()
        }
    }

    @Test
    fun `successful call emits received service start and success traces`() = runBlocking {
        val recorder = TraceRecorder()
        val currentStub = createStub(recorder)

        currentStub.handleIncomingMessage(
            """{"id":"request-success","method":"trace.echo","params":{"value":"hello"}}""",
        )
        withTimeout(2_000L) { recorder.response.await() }

        assertEquals(3, recorder.events.size)
        val received = recorder.events[0] as NativeRPCTraceEvent.CallReceived
        assertEquals("request-success", received.requestId)
        assertEquals("trace.echo", received.method)
        assertEquals("{\"value\":\"hello\"}", received.params.toString())

        val started = recorder.events[1] as NativeRPCTraceEvent.ServiceStarted
        assertEquals("trace", started.service)
        assertEquals("echo", started.rpcMethod)

        val succeeded = recorder.events[2] as NativeRPCTraceEvent.ServiceSucceeded
        assertEquals("{\"echo\":\"hello\"}", succeeded.result.toString())
        assertTrue(succeeded.durationMs >= 0L)
    }

    @Test
    fun `failed call emits error trace with service entry and rpc error`() = runBlocking {
        val recorder = TraceRecorder()
        val currentStub = createStub(recorder)

        currentStub.handleIncomingMessage(
            """{"id":"request-error","method":"trace.fail","params":{"value":"bad"}}""",
        )
        withTimeout(2_000L) { recorder.response.await() }

        val failed = recorder.events.last() as NativeRPCTraceEvent.CallFailed
        assertEquals("request-error", failed.requestId)
        assertEquals("trace.fail", failed.method)
        assertEquals(NativeRPCErrorCode.INVALID_PARAMS, failed.errorCode)
        assertEquals("trace params invalid", failed.errorMessage)
        assertTrue(failed.serviceEntered)
        assertTrue(failed.durationMs >= 0L)
    }

    @Test
    fun `reply before action call delegates accepted response before action`() = runBlocking {
        val recorder = TraceRecorder()
        val currentStub = createStub(recorder)

        currentStub.handleIncomingMessage(
            """{"id":"request-close","method":"trace.close","params":{}}""",
        )
        val response = withTimeout(2_000L) { recorder.response.await() }

        assertTrue(response.contains("\"id\":\"request-close\""))
        assertTrue(response.contains("\"result\":true"))
        assertEquals(false, recorder.actionExecuted)
        assertTrue(recorder.postResponseAction != null)

        recorder.postResponseAction?.executeOnce()
        assertEquals(true, recorder.actionExecuted)
    }

    @Test
    fun `shutdown cancellation does not emit internal error response`() = runBlocking {
        val recorder = TraceRecorder()
        val currentStub = createStub(recorder)

        currentStub.handleIncomingMessage(
            """{"id":"request-cancel","method":"trace.cancel","params":{}}""",
        )
        withTimeout(2_000L) { recorder.cancelServiceStarted.await() }

        currentStub.shutdown()
        val lookupFailure = runCatching { currentStub.getService(TRACE_SERVICE) }.exceptionOrNull()
        assertEquals(NativeRPCErrorCode.CONNECTION_ERROR, (lookupFailure as NativeRPCError).code)
        delay(100L)

        assertFalse(recorder.response.isCompleted)
        assertFalse(recorder.events.any { it is NativeRPCTraceEvent.CallFailed })
    }

    private fun createStub(recorder: TraceRecorder): NativeRPCStub {
        return NativeRPCStub(
            NativeRPCContext(connectionType = NativeRPCConnectionType.CUSTOM),
        ).also { currentStub ->
            currentStub.delegate = recorder
            stub = currentStub
        }
    }

    private class TraceRecorder : NativeRPCStubDelegate {
        val events = CopyOnWriteArrayList<NativeRPCTraceEvent>()
        val response = CompletableDeferred<String>()
        val cancelServiceStarted = CompletableDeferred<Unit>()

        var postResponseAction: NativeRPCPostResponseAction? = null
        var actionExecuted = false

        override fun sendMessage(
            data: String,
            postResponseAction: NativeRPCPostResponseAction?,
        ) {
            this.postResponseAction = postResponseAction
            response.complete(data)
        }

        override fun trace(event: NativeRPCTraceEvent) {
            events += event
            if (event is NativeRPCTraceEvent.ServiceStarted && event.rpcMethod == "cancel") {
                cancelServiceStarted.complete(Unit)
            }
        }
    }

    private class TraceRPCService : NativeRPCService() {
        override fun definition() = serviceDefinition {
            Function("version") { "1" }
            Function("callerThread") { Thread.currentThread().id.toString() }
            Function("sum") { a: Int, b: Int -> a + b }
            Function("upper") { message: String -> message.uppercase() }
            Function("format") { name: String, value: Int, enabled: Boolean -> if (enabled) "$name$value" else name }
            AsyncFunction<Map<String, Any?>, Map<String, Any?>>("echo") { params ->
                mapOf("echo" to params["value"])
            }
            AsyncFunction<Map<String, Any?>, Unit>("fail") {
                throw NativeRPCError.invalidParams("trace params invalid")
            }
            ReplyBeforeActionAsyncFunction<Boolean>(
                name = "close",
                reason = "该 action 会关闭当前 connection",
            ) {
                replyBeforeAction(true) {
                    val recorder = stub?.delegate as? TraceRecorder
                    recorder?.actionExecuted = true
                }
            }
            AsyncFunction<Unit>("cancel") {
                awaitCancellation()
            }
        }
    }

    private companion object {
        private const val TRACE_SERVICE = "trace"
    }
}

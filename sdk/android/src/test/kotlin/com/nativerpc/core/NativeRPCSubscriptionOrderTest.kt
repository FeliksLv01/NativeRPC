package com.nativerpc.core

import com.nativerpc.dsl.serviceDefinition
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NativeRPCSubscriptionOrderTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val replies = Channel<JsonObject>(Channel.UNLIMITED)
    private val hooks = CopyOnWriteArrayList<String>()
    private val started = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private lateinit var stub: NativeRPCStub

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        NativeRPCServiceCenter.register("ordered") { OrderedService() }
        stub = NativeRPCStub(NativeRPCContext(NativeRPCConnectionType.WEB_VIEW))
        stub.delegate = object : NativeRPCStubDelegate {
            override fun sendMessage(data: String, postResponseAction: NativeRPCPostResponseAction?) {
                replies.trySend(Json.parseToJsonElement(data).jsonObject)
            }
        }
    }

    @After
    fun tearDown() {
        stub.shutdown()
        NativeRPCServiceCenter.reset()
        Dispatchers.resetMain()
        main.close()
    }

    @Test
    fun `rapid changes acknowledge in order and only first and last listeners trigger hooks`() = runBlocking {
        repeat(20) { round ->
            val first = round * 5
            change(first, "subscribe")
            change(first + 1, "subscribe")
            change(first + 2, "unsubscribe")
            change(first + 3, "unsubscribe")
            change(first + 4, "unsubscribe")
        }
        repeat(100) { expectSuccess(it) }
        assertEquals(List(20) { listOf("start", "stop") }.flatten(), hooks)
        assertTrue(stub.getActiveSubscriptions().isEmpty())
    }

    @Test
    fun `failed start rolls back and next subscription can retry`() = runBlocking {
        change(0, "subscribe", "retry")
        val failure = nextReply()
        assertEquals("0", failure["id"]?.jsonPrimitive?.content)
        assertTrue(failure.containsKey("error"))
        assertTrue(stub.getActiveSubscriptions().isEmpty())
        change(1, "subscribe", "retry")
        expectSuccess(1)
        assertEquals(listOf("ordered.retry"), stub.getActiveSubscriptions())
        assertEquals(listOf("attempt", "attempt"), hooks)
    }

    @Test
    fun `suspended RPC does not block subscription or unsubscribe`() = runBlocking {
        stub.handleIncomingMessage("""{"id":"slow","method":"ordered.wait"}""")
        withTimeout(5000) { started.await() }
        change(1, "subscribe")
        expectSuccess(1)
        assertEquals(listOf("ordered.ping"), stub.getActiveSubscriptions())
        change(2, "unsubscribe")
        expectSuccess(2)
        assertTrue(stub.getActiveSubscriptions().isEmpty())
        release.complete(Unit)
        assertEquals("slow", nextReply()["id"]?.jsonPrimitive?.content)
    }

    @Test
    fun `invalid input does not stop the next valid subscription`() = runBlocking {
        stub.handleIncomingMessage("{")
        change(1, "subscribe", "unknown")
        change(2, "subscribe")
        assertTrue(nextReply().containsKey("error"))
        val invalid = nextReply()
        assertEquals("1", invalid["id"]?.jsonPrimitive?.content)
        assertTrue(invalid.containsKey("error"))
        expectSuccess(2)
        assertEquals(listOf("start"), hooks)
    }

    @Test
    fun `shutdown drops pending subscriptions before main resumes`() = runBlocking {
        val gate = CountDownLatch(1)
        main.executor.execute { gate.await(5, TimeUnit.SECONDS) }
        try {
            repeat(25) { change(it, "subscribe") }
            stub.shutdown()
        } finally {
            gate.countDown()
        }
        withContext(main) { }
        assertTrue(hooks.isEmpty())
        assertTrue(stub.getActiveSubscriptions().isEmpty())
        assertTrue(stub.getActiveServiceNames().isEmpty())
        assertTrue(replies.tryReceive().isFailure)
    }

    private fun change(id: Int, action: String, event: String = "ping") {
        val data = """{"id":"$id","method":"rpc.$action","params":{"event":"ordered.$event"}}"""
        when (id % 3) {
            0 -> stub.handleIncomingMessage(data)
            1 -> stub.handleIncomingJsonObject(Json.parseToJsonElement(data).jsonObject)
            else -> stub.handleParsedMessage(stub.parseMessage(data))
        }
    }

    private suspend fun nextReply() = withTimeout(5000) { replies.receive() }

    private suspend fun expectSuccess(id: Int) {
        val reply = nextReply()
        assertEquals(id.toString(), reply["id"]?.jsonPrimitive?.content)
        assertEquals("true", reply["result"]?.jsonPrimitive?.content)
    }

    private inner class OrderedService : NativeRPCService() {
        override fun definition() = serviceDefinition {
            Events("ping", "retry")
            OnStartObserving("ping") { hooks.add("start") }
            OnStopObserving("ping") { hooks.add("stop") }
            OnStartObserving("retry") {
                hooks.add("attempt")
                if (hooks.size == 1) error("first start failed")
            }
            AsyncFunction<String>("wait") {
                started.complete(Unit)
                release.await()
                "done"
            }
        }
    }
}

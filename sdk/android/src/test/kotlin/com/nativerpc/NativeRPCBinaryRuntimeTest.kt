package com.nativerpc

import com.nativerpc.connection.NativeRPCFFIRuntime
import com.nativerpc.core.*
import com.nativerpc.dsl.NativeRPCBinaryCodec.Companion.INT
import com.nativerpc.dsl.NativeRPCBinaryCodec.Companion.UNIT
import com.nativerpc.dsl.serviceDefinition
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class NativeRPCBinaryRuntimeTest {
    @Test fun callsShareTheStubAndFollowItsLifecycle() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        var created = 0
        var destroyed = 0
        val name = "binaryTest"
        NativeRPCServiceCenter.register(name, setOf(NativeRPCConnectionType.FLUTTER)) {
            object : NativeRPCService() {
                var count = 0
                override fun definition() = serviceDefinition {
                    OnCreate { created++ }
                    OnDestroy { destroyed++ }
                    CallerFunction<Int>("increment", Int.serializer(), UNIT, INT) { ++count }
                    AsyncFunction<Int>("current", binaryParamsCodec = UNIT, binaryResultCodec = INT) { count }
                }
            }
        }
        val runtime = NativeRPCFFIRuntime
        val scopes = mutableListOf<String>()
        try {
            val scope = runtime.open(" $name, $name ").also(scopes::add)
            val stub = runtime.stub(scope)
            val events = CopyOnWriteArrayList<NativeRPCTraceEvent>()
            val response = CompletableDeferred<String>()
            stub.delegate = object : NativeRPCStubDelegate {
                override fun sendMessage(data: String, postResponseAction: NativeRPCPostResponseAction?) { response.complete(data) }
                override fun trace(event: NativeRPCTraceEvent) { events.add(event) }
            }
            stub.handleIncomingMessage("""{"id":"json","method":"binaryTest.increment"}""")
            assertEquals(1, Json.parseToJsonElement(withTimeout(5000) { response.await() }).jsonObject["result"]!!.jsonPrimitive.int)
            val empty = byteArrayOf()
            assertArrayEquals(byteArrayOf(2, 0, 0, 0), runtime.callBinarySync(scope, name, "increment", empty))
            assertThrows(NativeRPCError::class.java) { runtime.callBinarySync(scope, name, "current", empty) }
            assertEquals(listOf("CallReceived", "ServiceStarted", "ServiceSucceeded", "CallReceived", "CallFailed"),
                events.filter { it.requestId == "ffi" }.map { it.javaClass.simpleName })

            val status = IntArray(1)
            val message = runtime.callSyncForJNI(scope, name, "missing", empty, status)
            assertEquals(NativeRPCErrorCode.METHOD_NOT_FOUND, status[0])
            assertTrue(message.decodeToString().contains("missing"))

            val lazy = runtime.open(null).also(scopes::add)
            assertEquals(1, created)
            assertThrows(NativeRPCError::class.java) { runtime.callBinarySync(lazy, name, "increment", empty) }
            assertArrayEquals(byteArrayOf(0, 0, 0, 0), runtime.stub(lazy).handleBinaryCallAsync(name, "current", empty))
            assertEquals(2, created)
            runtime.close(scope)
            assertEquals(1, destroyed)
            assertEquals(NativeRPCErrorCode.CONNECTION_ERROR, assertThrows(NativeRPCError::class.java) {
                runtime.callBinarySync(scope, name, "increment", empty)
            }.code)
        } finally {
            scopes.forEach(runtime::close)
            NativeRPCServiceCenter.unregister(name)
            Dispatchers.resetMain()
        }
        assertEquals(created, destroyed)
    }

    @Test fun flutterChannelAndColdSyncServiceUseTheSameScope() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        var destroyed = 0
        for (name in listOf("first", "second")) {
            NativeRPCServiceCenter.register(name) {
                object : NativeRPCService() {
                    private var count = 0
                    override fun definition() = serviceDefinition {
                        Events("changed")
                        OnDestroy { destroyed++ }
                        AsyncFunction<Int>("read", binaryParamsCodec = UNIT, binaryResultCodec = INT) { count }
                        CallerFunction<Int>("increment", Int.serializer(), UNIT, INT) {
                            emit("changed", ++count)
                            count
                        }
                    }
                }
            }
        }
        val runtime = NativeRPCFFIRuntime
        val scope = runtime.open(null)
        val frames = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val delegate = object : NativeRPCStubDelegate {
            override fun sendMessage(data: String, postResponseAction: NativeRPCPostResponseAction?) {
                frames.trySend(data)
            }
        }
        try {
            val connection = runtime.bindFlutter(scope, delegate)
            assertThrows(NativeRPCError::class.java) { runtime.bindFlutter(scope, delegate) }
            val empty = byteArrayOf()
            val status = IntArray(1)
            runtime.stub(scope).handleBinaryCallAsync("first", "read", empty)
            assertArrayEquals(byteArrayOf(1, 0, 0, 0), runtime.callSyncForJNI(scope, "second", "increment", empty, status))
            assertEquals(0, status[0])
            connection.handleReceivedData("""{"id":"s","method":"rpc.subscribe","params":{"event":"second.changed"}}""")
            assertTrue(withTimeout(3000) { frames.receive() }.contains("true"))
            assertArrayEquals(byteArrayOf(2, 0, 0, 0), runtime.callSyncForJNI(scope, "second", "increment", empty, status))
            assertTrue(withTimeout(3000) { frames.receive() }.contains("second.changed"))
            connection.handleReceivedData("""{"id":"r","method":"second.read"}""")
            val reply = Json.parseToJsonElement(withTimeout(3000) { frames.receive() }).jsonObject
            assertEquals(2, reply["result"]!!.jsonPrimitive.int)
            runtime.close(scope)
            assertFalse(connection.isActive)
            assertEquals(2, destroyed)
            assertThrows(NativeRPCError::class.java) { runtime.bindFlutter(scope, delegate) }
        } finally {
            runtime.close(scope)
            NativeRPCServiceCenter.unregister("first")
            NativeRPCServiceCenter.unregister("second")
            Dispatchers.resetMain()
        }
    }

    @Test fun jsRuntimeAndFFIRuntimeShareUnifiedScope() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val name = "sharedScopeTest"
        NativeRPCServiceCenter.register(name, setOf(NativeRPCConnectionType.REACT_NATIVE)) {
            object : NativeRPCService() {
                var count = 0
                override fun definition() = serviceDefinition {
                    CallerFunction<Int>("increment", Int.serializer(), UNIT, INT) { ++count }
                }
            }
        }
        val jsRuntime = com.nativerpc.connection.NativeRPCJSRuntime()
        try {
            val scope = jsRuntime.open(NativeRPCConnectionType.REACT_NATIVE, listOf(name)) { _, _ -> }
            val lazy = jsRuntime.open(NativeRPCConnectionType.REACT_NATIVE, emptyList()) { _, _ -> }
            try {
                NativeRPCFFIRuntime.stub(lazy).handleBinaryCallAsync(name, "increment", byteArrayOf())
                assertEquals(NativeRPCErrorCode.METHOD_NOT_FOUND, assertThrows(NativeRPCError::class.java) {
                    NativeRPCFFIRuntime.callBinarySync(lazy, name, "increment", byteArrayOf())
                }.code)
            } finally {
                jsRuntime.close(lazy)
            }
            // 1. Binary FFI increments to 1
            assertArrayEquals(byteArrayOf(1, 0, 0, 0), NativeRPCFFIRuntime.callBinarySync(scope, name, "increment", byteArrayOf()))
            // 2. JSON JSRuntime on same scope increments to 2
            val raw = jsRuntime.dispatch(scope, """{"id":"r1","method":"sharedScopeTest.increment"}""", true)
            assertEquals(2, Json.parseToJsonElement(raw).jsonObject["result"]!!.jsonPrimitive.int)
            // 3. Closing JSRuntime detaches FFI scope
            jsRuntime.close(scope)
            assertEquals(
                NativeRPCErrorCode.CONNECTION_ERROR,
                assertThrows(NativeRPCError::class.java) {
                    NativeRPCFFIRuntime.callBinarySync(scope, name, "increment", byteArrayOf())
                }.code,
            )
            // 4. Error on closed scope preserves request id
            val closedRaw = jsRuntime.dispatch(scope, """{"id":"r2","method":"sharedScopeTest.increment"}""", true)
            assertEquals("r2", Json.parseToJsonElement(closedRaw).jsonObject["id"]!!.jsonPrimitive.content)
        } finally {
            NativeRPCServiceCenter.unregister(name)
            Dispatchers.resetMain()
        }
    }
}

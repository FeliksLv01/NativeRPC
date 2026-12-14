package com.nativerpc.connection

import com.nativerpc.core.NativeRPCConnectionType
import com.nativerpc.core.NativeRPCError
import com.nativerpc.core.NativeRPCStub
import com.nativerpc.core.NativeRPCStubDelegate
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.EmptyCoroutineContext

object NativeRPCFFIRuntime {
    private data class Scope(val connection: NativeRPCConnection, val syncMethods: Set<String>? = null)
    private val connections = ConcurrentHashMap<String, Scope>()
    private val callbacks = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val libraryLoaded by lazy {
        try {
            System.loadLibrary("native_rpc_ffi")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    /** Called by the host before a native client opens its first scope. */
    fun ensureLoaded(): Boolean = libraryLoaded

    private fun <T> onMain(block: () -> T): T {
        val main = Dispatchers.Main.immediate
        return if (main.isDispatchNeeded(EmptyCoroutineContext)) runBlocking(main) { block() } else block()
    }

    @JvmStatic fun open(syncServicesCsv: String?): String = onMain {
        val connection = CallbackConnection(NativeRPCConnectionType.FLUTTER) {}
        try {
            syncServicesCsv.orEmpty().split(',').map(String::trim).filter(String::isNotEmpty).distinct()
                .forEach { connection.stub.getService(it) }
            UUID.randomUUID().toString().also { connections[it] = Scope(connection) }
        } catch (e: Throwable) {
            connection.close()
            throw e
        }
    }

    /** Claim an FFI-owned Flutter connection exactly once for the matching engine. */
    fun bindFlutter(scope: String, delegate: NativeRPCStubDelegate): NativeRPCConnection {
        val entry = connections[scope] ?: throw NativeRPCError.connectionError("Unknown Flutter scope")
        val connection = entry.connection
        synchronized(connection) {
            if (entry.syncMethods != null || !connection.isActive || connection.stub.delegate !== connection) {
                throw NativeRPCError.connectionError("Unavailable Flutter scope")
            }
            connection.stub.delegate = delegate
        }
        return connection
    }

    internal fun stub(scope: String): NativeRPCStub = connections[scope]?.connection?.takeIf { it.isActive }?.stub
        ?: throw NativeRPCError.connectionError("Connection closed")

    fun callBinarySync(scope: String, service: String, method: String, payload: ByteArray): ByteArray {
        val entry = connections[scope]?.takeIf { it.connection.isActive } ?: throw NativeRPCError.connectionError("Connection closed")
        if (entry.syncMethods != null && "$service.$method" !in entry.syncMethods) throw NativeRPCError.methodNotFound("$service.$method")
        return entry.connection.stub.handleBinaryCallSync(service, method, payload)
    }

    @JvmStatic fun callSyncForJNI(scope: String, service: String, method: String, payload: ByteArray, status: IntArray): ByteArray =
        try {
            val entry = connections[scope] ?: throw NativeRPCError.connectionError("Connection closed")
            if (entry.syncMethods == null && !entry.connection.stub.hasService(service)) {
                // A session may already be open for an unrelated async service.
                onMain { stub(scope).getService(service) }
            }
            status[0] = 0
            callBinarySync(scope, service, method, payload)
        } catch (e: NativeRPCError) {
            status[0] = e.code
            e.message.encodeToByteArray()
        }

    @JvmStatic fun callBinaryAsync(scope: String, service: String, method: String, payload: ByteArray, requestId: Long, callbackPtr: Long) {
        callbacks.launch {
            var status = 0
            val data = try {
                stub(scope).handleBinaryCallAsync(service, method, payload)
            } catch (e: Throwable) {
                val error = e as? NativeRPCError ?: NativeRPCError.internalError(e.message)
                status = error.code
                error.message.encodeToByteArray()
            }
            nativeInvokeAsyncCallback(callbackPtr, requestId, status, data)
        }
    }

    @JvmStatic private external fun nativeInvokeAsyncCallback(callbackPtr: Long, requestId: Long, status: Int, data: ByteArray)

    /** Attaches an externally owned connection (e.g. RN JSRuntime) so JSON/events/binary share one Stub. */
    internal fun attachConnection(scope: String, connection: NativeRPCConnection, syncMethods: Set<String>) {
        connections[scope] = Scope(connection, syncMethods)
    }

    /** Detaches an externally owned connection without closing it (owner handles teardown). */
    internal fun detachConnection(scope: String) {
        connections.remove(scope)
    }

    @JvmStatic fun close(scope: String) {
        connections.remove(scope)?.connection?.let { onMain(it::close) }
    }
}

package com.nativerpc.connection

import android.app.Activity
import android.view.View
import com.nativerpc.core.NativeRPCConnectionType
import com.nativerpc.core.NativeRPCContext
import com.nativerpc.core.NativeRPCPostResponseAction
import com.nativerpc.core.NativeRPCStub
import com.nativerpc.core.NativeRPCStubDelegate
import kotlinx.serialization.json.JsonObject
import java.util.UUID

/** Transport base class. Owns one context and one per-connection stub. */
abstract class NativeRPCConnection(
    val connectionType: NativeRPCConnectionType,
    rootView: View? = null,
    activity: Activity? = null,
    customTypeName: String? = null
) : NativeRPCStubDelegate {

    private val id: String = UUID.randomUUID().toString()

    val context: NativeRPCContext = NativeRPCContext(
        connectionType = connectionType,
        customConnectionTypeName = customTypeName,
        rootView = rootView,
        activity = activity
    )

    val stub: NativeRPCStub = NativeRPCStub(context)

    @Volatile
    var isActive: Boolean = true
        protected set

    init {
        stub.delegate = this
        println("[NativeRPC] Connection created: $id (${connectionType.value})")
    }

    /** Sends one serialized RPC message through the concrete transport. */
    abstract fun send(data: String)

    override fun sendMessage(
        data: String,
        postResponseAction: NativeRPCPostResponseAction?,
    ) {
        if (!isActive) {
            postResponseAction?.discard()
            return
        }
        try {
            send(data)
        } catch (error: Throwable) {
            postResponseAction?.discard()
            throw error
        }
        postResponseAction?.executeOnce()?.let { error ->
            println("[NativeRPC] Post-response action failed: ${error.message}")
        }
    }

    fun handleReceivedData(data: String) {
        if (!isActive) return
        stub.handleIncomingMessage(data)
    }

    /** Routes an already-parsed JSON object to the stub without re-parsing the frame. */
    fun handleReceivedJsonObject(jsonObject: JsonObject) {
        if (!isActive) return
        stub.handleIncomingJsonObject(jsonObject)
    }

    /** 更新 Flutter 等可重绑容器的当前宿主。 */
    fun updateHost(rootView: View?, activity: Activity?) {
        context.updateHost(rootView, activity)
    }

    open fun close() {
        if (!isActive) return

        isActive = false
        stub.shutdown()

        println("[NativeRPC] Connection closed: $id")
    }

    fun onAppForeground() {
        stub.onAppForeground()
    }

    fun onAppBackground() {
        stub.onAppBackground()
    }
}

/** Callback-backed connection used by tests and custom transports. */
class CallbackConnection(
    connectionType: NativeRPCConnectionType = NativeRPCConnectionType.CUSTOM,
    private val sendHandler: (String) -> Unit
) : NativeRPCConnection(connectionType) {

    override fun send(data: String) {
        if (!isActive) return
        sendHandler(data)
    }

    fun receive(data: String) {
        handleReceivedData(data)
    }
}

/** Two connected in-memory endpoints for tests. */
class InMemoryConnectionPair {
    val client: CallbackConnection
    val server: CallbackConnection

    init {
        var clientRef: CallbackConnection? = null
        var serverRef: CallbackConnection? = null

        client = CallbackConnection { data ->
            serverRef?.receive(data)
        }

        server = CallbackConnection { data ->
            clientRef?.receive(data)
        }

        clientRef = client
        serverRef = server
    }
}

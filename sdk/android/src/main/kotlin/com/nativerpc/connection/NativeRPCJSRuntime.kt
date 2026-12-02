package com.nativerpc.connection

import android.app.Activity
import android.view.View
import com.nativerpc.core.*
import kotlinx.serialization.json.*
import java.util.UUID

/** One instance per JS runtime; the native host owns the lifetime of each page scope. */
class NativeRPCJSRuntime {
    private class Session(val connection: CallbackConnection, val syncMethods: Set<String>, val emit: (String, String) -> Unit)
    private val sessions = mutableMapOf<String, Session>()

    /** Invoke on the host UI thread so service creation and lifecycle hooks run there. */
    fun open(type: NativeRPCConnectionType, syncServices: List<String>, view: View? = null,
             activity: Activity? = null, emit: (String, String) -> Unit): String {
        val id = UUID.randomUUID().toString()
        val connection = CallbackConnection(type) { frame -> emit(id, frame) }
        connection.updateHost(view, activity)
        val syncMethods = mutableSetOf<String>()
        try {
            for (name in syncServices.distinct()) {
                val definition = connection.stub.getService(name).definitionContainer
                definition.callerFunctions().keys.forEach { method -> syncMethods.add("$name.$method") }
            }
        } catch (error: Exception) {
            connection.close()
            throw error
        }
        synchronized(sessions) { sessions[id] = Session(connection, syncMethods, emit) }
        NativeRPCFFIRuntime.attachConnection(id, connection, syncMethods)
        return id
    }

    fun dispatch(scope: String, frame: String, synchronous: Boolean): String {
        var id = ""
        try {
            val parsed = NativeRPCStub.parseMessage(frame)
            id = when (parsed) {
                is NativeRPCIncomingMessage.Call -> parsed.request.id
                is NativeRPCIncomingMessage.Subscribe -> parsed.request.id
                is NativeRPCIncomingMessage.Unsubscribe -> parsed.request.id
            }
            val session = synchronized(sessions) { sessions[scope] }
                ?: throw NativeRPCError.connectionError("Connection closed")
            if (!session.connection.isActive) throw NativeRPCError.connectionError("Connection closed")
            if (!synchronous) {
                session.connection.stub.handleParsedMessage(parsed)
                return ""
            }
            val call = parsed as? NativeRPCIncomingMessage.Call
                ?: throw NativeRPCError.invalidRequest("Synchronous dispatch only supports method calls")
            val result = JsonElementConverter.toJsonElement(
                session.connection.stub.handleParsedCallSync(call.request, session.syncMethods)
            )
            return buildJsonObject { put("id", id); put("result", result) }.toString()
        } catch (error: Exception) {
            val rpc = error as? NativeRPCError ?: NativeRPCError.internalError(error.message)
            return Json.encodeToString(NativeRPCErrorResponse.serializer(), NativeRPCErrorResponse.from(id, rpc))
        }
    }

    /** Invoke on the host UI thread when removing the page. */
    fun close(scope: String) {
        val session = synchronized(sessions) { sessions.remove(scope) } ?: return
        NativeRPCFFIRuntime.detachConnection(scope)
        session.connection.close()
        session.emit(scope, """{"closed":true}""")
    }

    fun closeAll() = synchronized(sessions) { sessions.keys.toList() }.forEach(::close)
}

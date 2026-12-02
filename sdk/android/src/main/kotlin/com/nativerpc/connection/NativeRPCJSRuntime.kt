package com.nativerpc.connection

import android.app.Activity
import android.view.View
import com.nativerpc.core.*
import com.nativerpc.dsl.NativeRPCSerialization
import com.nativerpc.dsl.SyncFunction
import kotlinx.serialization.json.*
import java.util.UUID

/** One instance per JS runtime; the native host owns the lifetime of each page scope. */
class NativeRPCJSRuntime {
    private class Session(val connection: CallbackConnection, val functions: Map<String, SyncFunction>, val emit: (String, String) -> Unit)
    private val sessions = mutableMapOf<String, Session>()

    /** Invoke on the host UI thread so service creation and lifecycle hooks run there. */
    fun open(type: NativeRPCConnectionType, syncServices: List<String>, view: View? = null,
             activity: Activity? = null, emit: (String, String) -> Unit): String {
        val id = UUID.randomUUID().toString()
        val connection = CallbackConnection(type) { frame -> emit(id, frame) }
        connection.updateHost(view, activity)
        val functions = mutableMapOf<String, SyncFunction>()
        try {
            for (name in syncServices.distinct()) {
                val definition = connection.stub.getService(name).definitionContainer
                definition.callerFunctions().forEach { (method, function) -> functions["$name.$method"] = function }
            }
        } catch (error: Exception) {
            connection.close()
            throw error
        }
        synchronized(sessions) { sessions[id] = Session(connection, functions, emit) }
        return id
    }

    fun dispatch(scope: String, frame: String, synchronous: Boolean): String {
        var id = ""
        try {
            val request = Json.parseToJsonElement(frame).jsonObject
            id = request["id"]?.jsonPrimitive?.contentOrNull ?: throw NativeRPCError.invalidRequest("Missing id")
            val method = request["method"]?.jsonPrimitive?.contentOrNull ?: throw NativeRPCError.invalidRequest("Missing method")
            synchronized(sessions) {
                val session = sessions[scope] ?: throw NativeRPCError.connectionError("Connection closed")
                if (!synchronous) {
                    session.connection.handleReceivedData(frame)
                    return ""
                }
                val function = session.functions[method] ?: throw NativeRPCError.methodNotFound(method)
                val args = request["params"]?.let { listOf(NativeRPCSerialization.toValue(it)) } ?: emptyList()
                if (args.size != function.argumentsCount) throw NativeRPCError.invalidParams("Wrong argument count")
                val result = JsonElementConverter.toJsonElement(function.call(args))
                return buildJsonObject { put("id", id); put("result", result) }.toString()
            }
        } catch (error: Exception) {
            val rpc = error as? NativeRPCError ?: NativeRPCError.internalError(error.message)
            return Json.encodeToString(NativeRPCErrorResponse.serializer(), NativeRPCErrorResponse.from(id, rpc))
        }
    }

    /** Invoke on the host UI thread when removing the page. */
    fun close(scope: String) {
        val session = synchronized(sessions) { sessions.remove(scope) } ?: return
        session.connection.close()
        session.emit(scope, """{"closed":true}""")
    }

    fun closeAll() = synchronized(sessions) { sessions.keys.toList() }.forEach(::close)
}

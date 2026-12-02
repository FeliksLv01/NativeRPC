package com.nativerpc.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.util.UUID

@Serializable
data class NativeRPCRequest(
    val id: String = UUID.randomUUID().toString(),
    val method: String,
    val params: JsonElement? = null
) {
    val service: String
        get() {
            val parts = method.split(".")
            return if (parts.size >= 2) {
                parts.dropLast(1).joinToString(".")
            } else {
                method
            }
        }

    val methodName: String
        get() {
            val parts = method.split(".")
            return parts.lastOrNull() ?: method
        }

    companion object {
        fun create(
            id: String = UUID.randomUUID().toString(),
            service: String,
            methodName: String,
            params: JsonElement? = null
        ): NativeRPCRequest {
            return NativeRPCRequest(
                id = id,
                method = "$service.$methodName",
                params = params
            )
        }
    }
}

@Serializable
data class NativeRPCResponse(
    val id: String,
    val result: JsonElement? = null
) {
    companion object {
        fun success(id: String, result: JsonElement?): NativeRPCResponse {
            return NativeRPCResponse(id = id, result = result)
        }
    }
}

@Serializable
data class NativeRPCErrorResponse(
    val id: String,
    val error: NativeRPCErrorInfo
) {
    companion object {
        fun from(id: String, error: NativeRPCError): NativeRPCErrorResponse {
            return NativeRPCErrorResponse(
                id = id,
                error = NativeRPCErrorInfo.from(error)
            )
        }
    }
}

@Serializable
data class NativeRPCErrorInfo(
    val code: Int,
    val message: String,
    val data: JsonElement? = null
) {
    companion object {
        fun from(error: NativeRPCError): NativeRPCErrorInfo {
            return NativeRPCErrorInfo(
                code = error.code,
                message = error.message,
                data = error.data
            )
        }
    }
}

@Serializable
data class NativeRPCNotification(
    val method: String,
    val params: JsonElement? = null
) {
    companion object {
        fun create(service: String, event: String, params: JsonElement? = null): NativeRPCNotification {
            return NativeRPCNotification(
                method = "$service.$event",
                params = params
            )
        }
    }
}

data class NativeRPCSubscribeRequest(
    val id: String,
    val event: String
) {
    val service: String
        get() {
            val parts = event.split(".")
            return if (parts.size >= 2) {
                parts.dropLast(1).joinToString(".")
            } else {
                event
            }
        }

    val eventName: String
        get() {
            val parts = event.split(".")
            return parts.lastOrNull() ?: event
    }
}

data class NativeRPCUnsubscribeRequest(
    val id: String,
    val event: String
) {
    val service: String
        get() {
            val parts = event.split(".")
            return if (parts.size >= 2) {
                parts.dropLast(1).joinToString(".")
            } else {
                event
            }
        }

    val eventName: String
        get() {
            val parts = event.split(".")
            return parts.lastOrNull() ?: event
    }
}

sealed class NativeRPCIncomingMessage {
    data class Call(val request: NativeRPCRequest) : NativeRPCIncomingMessage()
    data class Subscribe(val request: NativeRPCSubscribeRequest) : NativeRPCIncomingMessage()
    data class Unsubscribe(val request: NativeRPCUnsubscribeRequest) : NativeRPCIncomingMessage()
}

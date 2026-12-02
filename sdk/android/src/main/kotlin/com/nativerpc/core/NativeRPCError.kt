package com.nativerpc.core

import kotlinx.serialization.json.JsonElement

object NativeRPCErrorCode {
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603

    const val SERVER_ERROR_START = -32000
    const val SERVER_ERROR_END = -32099

    const val SERVICE_NOT_FOUND = -32001
    const val EVENT_NOT_FOUND = -32002
    const val EVENT_NOT_DECLARED = -32003
    const val TIMEOUT = -32004
    const val CONNECTION_ERROR = -32005
    const val CONNECTION_TYPE_NOT_SUPPORTED = -32006
    const val PERMISSION_DENIED = -32007
    const val OPERATION_FAILED = -32008
}

open class NativeRPCError(
    val code: Int,
    override val message: String,
    val data: JsonElement? = null
) : Exception(message) {

    val isStandardError: Boolean
        get() = when (code) {
            NativeRPCErrorCode.PARSE_ERROR,
            NativeRPCErrorCode.INVALID_REQUEST,
            NativeRPCErrorCode.METHOD_NOT_FOUND,
            NativeRPCErrorCode.INVALID_PARAMS,
            NativeRPCErrorCode.INTERNAL_ERROR -> true
            else -> false
        }

    val isServerError: Boolean
        get() = code in -32099..-32000

    companion object {
        fun parseError(message: String? = null): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.PARSE_ERROR,
                message ?: "Parse error"
            )
        }

        fun invalidRequest(message: String? = null): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.INVALID_REQUEST,
                message ?: "Invalid request"
            )
        }

        fun methodNotFound(method: String, service: String): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.METHOD_NOT_FOUND,
                "Method '$method' not found in service '$service'"
            )
        }

        fun methodNotFound(message: String? = null): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.METHOD_NOT_FOUND,
                message ?: "Method not found"
            )
        }

        fun invalidParams(message: String? = null): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.INVALID_PARAMS,
                message ?: "Invalid params"
            )
        }

        fun invalidArguments(message: String? = null): NativeRPCError {
            return invalidParams(message)
        }

        fun internalError(message: String? = null, data: JsonElement? = null): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.INTERNAL_ERROR,
                message ?: "Internal error",
                data
            )
        }

        fun serviceNotFound(service: String): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.SERVICE_NOT_FOUND,
                "Service '$service' not found"
            )
        }

        fun eventNotFound(event: String, service: String): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.EVENT_NOT_FOUND,
                "Event '$event' not found in service '$service'"
            )
        }

        fun eventNotDeclared(event: String, service: String): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.EVENT_NOT_DECLARED,
                "Event '$event' not declared in service '$service'. Add it to Events() in your service definition."
            )
        }

        fun timeout(message: String? = null): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.TIMEOUT,
                message ?: "Request timed out"
            )
        }

        fun connectionError(message: String): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.CONNECTION_ERROR,
                message
            )
        }

        fun connectionTypeNotSupported(service: String, connectionType: String): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.CONNECTION_TYPE_NOT_SUPPORTED,
                "Service '$service' does not support connection type '$connectionType'"
            )
        }

        fun permissionDenied(message: String? = null, data: JsonElement? = null): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.PERMISSION_DENIED,
                message ?: "Permission denied",
                data
            )
        }

        fun operationFailed(message: String? = null, data: JsonElement? = null): NativeRPCError {
            return NativeRPCError(
                NativeRPCErrorCode.OPERATION_FAILED,
                message ?: "Operation failed",
                data
            )
        }

        fun custom(code: Int, message: String, data: JsonElement? = null): NativeRPCError {
            return NativeRPCError(code, message, data)
        }
    }
}

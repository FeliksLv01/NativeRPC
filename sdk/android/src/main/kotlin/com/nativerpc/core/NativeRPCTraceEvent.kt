package com.nativerpc.core

import kotlinx.serialization.json.JsonElement

/** NativeRPC 单次方法调用在 core 层产生的结构化轨迹。 */
sealed interface NativeRPCTraceEvent {
    val requestId: String
    val method: String

    /** 请求已完成协议解析并进入 NativeRPC core。 */
    data class CallReceived(
        override val requestId: String,
        override val method: String,
        val params: JsonElement?,
        val connectionType: String,
    ) : NativeRPCTraceEvent

    /** 已找到目标 Service 和方法，即将执行具体 NativeRPCService。 */
    data class ServiceStarted(
        override val requestId: String,
        override val method: String,
        val service: String,
        val rpcMethod: String,
        val params: JsonElement?,
    ) : NativeRPCTraceEvent

    /** NativeRPCService 已正常返回。 */
    data class ServiceSucceeded(
        override val requestId: String,
        override val method: String,
        val result: JsonElement?,
        val durationMs: Long,
    ) : NativeRPCTraceEvent

    /** NativeRPC 调用失败，serviceEntered 标识是否已进入具体 Service 方法。 */
    data class CallFailed(
        override val requestId: String,
        override val method: String,
        val params: JsonElement?,
        val errorCode: Int,
        val errorMessage: String,
        val errorData: JsonElement?,
        val serviceEntered: Boolean,
        val durationMs: Long,
    ) : NativeRPCTraceEvent
}

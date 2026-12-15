package com.nativerpc.dsl

import com.nativerpc.core.NativeRPCError
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

/** 生成 Binding 使用显式 serializer，存量 DSL 继续使用原有解码路径。 */
object NativeRPCSerialization {
    private val json = Json { ignoreUnknownKeys = true }

    /** 解码错误统一转换为 RPC 参数错误，不进入业务实现。 */
    fun <T> decode(params: Map<*, *>, serializer: KSerializer<T>): T = decodeValue(params, serializer)

    internal fun <T> decodeValue(params: Any?, serializer: KSerializer<T>): T {
        try {
            return json.decodeFromJsonElement(serializer, toJson(params))
        } catch (error: SerializationException) {
            throw NativeRPCError.invalidParams("Failed to decode params: ${error.message}")
        }
    }

    /** 将类型化返回值和事件转换成 transport 可消费的 JSON 值。 */
    @Suppress("UNCHECKED_CAST")
    fun encode(value: Any?, serializer: KSerializer<*>): Any? =
        toValue(json.encodeToJsonElement(serializer as KSerializer<Any?>, value))

    private fun toJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Map<*, *> -> JsonObject(value.entries.associate { (key, item) ->
            if (key !is String) throw NativeRPCError.invalidParams("Expected string JSON key")
            key to toJson(item)
        })
        is List<*> -> JsonArray(value.map(::toJson))
        else -> throw NativeRPCError.invalidParams("Unsupported JSON value: ${value.javaClass.simpleName}")
    }

    internal fun toValue(value: JsonElement): Any? = when (value) {
        JsonNull -> null
        is JsonObject -> value.mapValues { toValue(it.value) }
        is JsonArray -> value.map(::toValue)
        is JsonPrimitive -> when {
            value.isString -> value.content
            value.booleanOrNull != null -> value.boolean
            value.longOrNull != null -> value.long
            else -> value.double
        }
    }
}

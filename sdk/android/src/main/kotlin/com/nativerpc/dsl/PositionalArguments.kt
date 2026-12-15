package com.nativerpc.dsl

import com.nativerpc.core.NativeRPCError
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer

@PublishedApi
internal class Argument<T>(val serializer: KSerializer<T>, val codec: NativeRPCBinaryCodec<T>?)

@PublishedApi
internal inline fun <reified T> argument(codec: NativeRPCBinaryCodec<T>? = null) =
    Argument(serializer<T>(), codec ?: NativeRPCBinaryCodec.inferred<T>())

/** Decodes one value per declared parameter before entering user code. */
internal class PositionalArguments(private val types: List<Argument<*>>) {
    fun decode(args: List<Any?>): Array<Any?> {
        if (args.size != types.size) throw NativeRPCError.invalidParams("Wrong argument count")
        return Array(types.size) { NativeRPCSerialization.decodeValue(args[it], types[it].serializer) }
    }

    @Suppress("UNCHECKED_CAST")
    fun binaryCodec(): NativeRPCBinaryCodec<Array<Any?>>? {
        val codecs = types.map { it.codec as NativeRPCBinaryCodec<Any?>? ?: return null }
        return NativeRPCBinaryCodec.of(
            { Array(codecs.size) { index -> codecs[index].decode(this) } },
            { values -> codecs.forEachIndexed { index, codec -> codec.encode(values[index], this) } },
        )
    }
}

@PublishedApi
internal fun <R : Any> ServiceDefinitionBuilder.registerPositional(
    name: String, types: List<Argument<*>>, result: Argument<R>, body: (Array<Any?>) -> R,
) {
    val arguments = PositionalArguments(types)
    container.register(SyncFunctionDefinition(
        name, types.size, Array<Any?>::class.java, null, result.serializer, body
    ).also {
        it.allowsCallerSync = true
        it.positional = arguments
        it.binaryParamsCodec = arguments.binaryCodec()
        it.binaryResultCodec = result.codec
    })
}

@PublishedApi
internal fun <R : Any> ServiceDefinitionBuilder.registerPositionalAsync(
    name: String, types: List<Argument<*>>, result: Argument<R>, body: suspend (Array<Any?>) -> R,
) {
    val arguments = PositionalArguments(types)
    container.register(AsyncFunctionDefinition(
        name, types.size, AsyncResponsePolicy.AFTER_ACTION, Array<Any?>::class.java, null, result.serializer, body
    ).also {
        it.positional = arguments
        it.binaryParamsCodec = arguments.binaryCodec()
        it.binaryResultCodec = result.codec
    })
}

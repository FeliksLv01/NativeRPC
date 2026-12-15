package com.nativerpc.dsl

import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.nativerpc.core.NativeRPCError
import com.nativerpc.core.NativeRPCPostResponseAction
import kotlinx.serialization.KSerializer

interface ServiceDefinitionElement

enum class LifecycleType {
    CREATE,
    DESTROY,
    APP_ENTERS_FOREGROUND,
    APP_ENTERS_BACKGROUND
}

enum class EventObservingType {
    START_OBSERVING,
    STOP_OBSERVING
}

class VoidParams {
    companion object {
        val INSTANCE = VoidParams()
    }
}

class VoidResult {
    companion object {
        val INSTANCE = VoidResult()
    }
}

interface SyncFunction : ServiceDefinitionElement {
    val name: String
    val argumentsCount: Int
    fun callBinary(payload: ByteArray): ByteArray? = null
    fun call(args: List<Any?>): Any?
}

interface AsyncFunction : ServiceDefinitionElement {
    val name: String
    val argumentsCount: Int
    /** 声明该 handler 的响应与业务 action 时序。 */
    val responsePolicy: AsyncResponsePolicy
    suspend fun callBinary(payload: ByteArray): ByteArray? = null
    suspend fun call(args: List<Any?>): Any?
}

enum class AsyncResponseTiming {
    AFTER_ACTION,
    BEFORE_ACTION,
}

data class AsyncResponsePolicy(
    val timing: AsyncResponseTiming,
    /** 选择特殊回包时序的业务原因，便于评审时识别连接销毁风险。 */
    val reason: String?,
) {
    companion object {
        val AFTER_ACTION = AsyncResponsePolicy(
            timing = AsyncResponseTiming.AFTER_ACTION,
            reason = null,
        )
    }
}

/** `ReplyBeforeActionAsyncFunction` 返回的“已接受结果 + 回包后动作”。 */
class NativeRPCReplyBeforeActionResult<out R> internal constructor(
    /** SUCCESS 仅表示 Native 已完成校验并接受请求。 */
    val acceptedResult: R,
    /** 响应真正写入调用端后，由 connection 触发的一次性动作。 */
    val postResponseAction: NativeRPCPostResponseAction,
)

fun <R> replyBeforeAction(
    acceptedResult: R,
    action: () -> Unit,
): NativeRPCReplyBeforeActionResult<R> {
    return NativeRPCReplyBeforeActionResult(
        acceptedResult = acceptedResult,
        postResponseAction = NativeRPCPostResponseAction(action),
    )
}

class SyncFunctionDefinition<Params : Any, R : Any?>(
    override val name: String,
    override val argumentsCount: Int,
    private val paramsClass: Class<Params>,
    private val paramsSerializer: KSerializer<Params>?,
    private val resultSerializer: KSerializer<*>?,
    private val body: (Params) -> R
) : SyncFunction {
    @PublishedApi internal var allowsCallerSync = false

    constructor(name: String, argumentsCount: Int, paramsClass: Class<Params>, body: (Params) -> R) :
        this(name, argumentsCount, paramsClass, null, null, body)
    
    companion object {
        private val gson = Gson()
    }
    
    internal var positional: PositionalArguments? = null
    @PublishedApi internal var binaryParamsCodec: NativeRPCBinaryCodec<Params>? = null
    @PublishedApi internal var binaryResultCodec: NativeRPCBinaryCodec<R>? = null

    override fun callBinary(payload: ByteArray): ByteArray? {
        val params = binaryParamsCodec ?: return null
        val result = binaryResultCodec ?: return null
        val value = body(params.decode(NativeRPCBinaryReader(payload)))
        return NativeRPCBinaryWriter().also { result.encode(value, it) }.toByteArray()
    }

    override fun call(args: List<Any?>): Any? {
        val params = decodeParams(args)
        val result = body(params)
        return encodeResult(result)
    }
    
    @Suppress("UNCHECKED_CAST")
    private fun decodeParams(args: List<Any?>): Params {
        positional?.let { return it.decode(args) as Params }
        if (paramsClass == VoidParams::class.java) {
            return VoidParams.INSTANCE as Params
        }
        if (paramsClass == Unit::class.java) {
            return Unit as Params
        }

        val dict = args.firstOrNull()
        paramsSerializer?.let { return NativeRPCSerialization.decodeValue(dict, it) }
        if (dict !is Map<*, *>) {
            throw NativeRPCError.invalidParams(
                "Expected params dictionary, got: ${dict?.javaClass?.simpleName ?: "null"}"
            )
        }

        try {
            val json = gson.toJsonTree(dict)
            return gson.fromJson(json, paramsClass)
        } catch (e: JsonSyntaxException) {
            throw NativeRPCError.invalidParams("Failed to decode params: ${e.message}")
        }
    }
    
    private fun encodeResult(result: R): Any? {
        if (result == null || result is VoidResult || result is Unit) {
            return null
        }

        if (positional != null && result is Number) return result
        resultSerializer?.let { return NativeRPCSerialization.encode(result, it) }

        if (result is Number || result is String || result is Boolean) {
            return result
        }

        val json = gson.toJson(result)
        @Suppress("UNCHECKED_CAST")
        return gson.fromJson(json, Map::class.java)
    }
}

class AsyncFunctionDefinition<Params : Any, R : Any?>(
    override val name: String,
    override val argumentsCount: Int,
    override val responsePolicy: AsyncResponsePolicy,
    private val paramsClass: Class<Params>,
    private val paramsSerializer: KSerializer<Params>?,
    private val resultSerializer: KSerializer<*>?,
    private val body: suspend (Params) -> R
) : AsyncFunction {
    constructor(
        name: String,
        argumentsCount: Int,
        responsePolicy: AsyncResponsePolicy,
        paramsClass: Class<Params>,
        body: suspend (Params) -> R,
    ) : this(name, argumentsCount, responsePolicy, paramsClass, null, null, body)
    
    companion object {
        private val gson = Gson()
    }
    
    internal var positional: PositionalArguments? = null
    @PublishedApi internal var binaryParamsCodec: NativeRPCBinaryCodec<Params>? = null
    @PublishedApi internal var binaryResultCodec: NativeRPCBinaryCodec<R>? = null

    override suspend fun callBinary(payload: ByteArray): ByteArray? {
        val params = binaryParamsCodec ?: return null
        val result = binaryResultCodec ?: return null
        val value = body(params.decode(NativeRPCBinaryReader(payload)))
        return NativeRPCBinaryWriter().also { result.encode(value, it) }.toByteArray()
    }

    override suspend fun call(args: List<Any?>): Any? {
        val params = decodeParams(args)
        val result = body(params)
        if (result is NativeRPCReplyBeforeActionResult<*>) {
            check(responsePolicy.timing == AsyncResponseTiming.BEFORE_ACTION) {
                "replyBeforeAction can only be returned by ReplyBeforeActionAsyncFunction"
            }
            return NativeRPCReplyBeforeActionResult(
                acceptedResult = encodeResult(result.acceptedResult),
                postResponseAction = result.postResponseAction,
            )
        }
        return encodeResult(result)
    }
    
    @Suppress("UNCHECKED_CAST")
    private fun decodeParams(args: List<Any?>): Params {
        positional?.let { return it.decode(args) as Params }
        if (paramsClass == VoidParams::class.java) {
            return VoidParams.INSTANCE as Params
        }
        if (paramsClass == Unit::class.java) {
            return Unit as Params
        }

        val dict = args.firstOrNull()
        paramsSerializer?.let { return NativeRPCSerialization.decodeValue(dict, it) }
        if (dict !is Map<*, *>) {
            throw NativeRPCError.invalidParams(
                "Expected params dictionary, got: ${dict?.javaClass?.simpleName ?: "null"}"
            )
        }

        // JSON Map 已完成解码，避免 Gson round-trip 丢失显式 null。
        if (paramsClass == Map::class.java) return dict as Params

        try {
            val json = gson.toJsonTree(dict)
            return gson.fromJson(json, paramsClass)
        } catch (e: JsonSyntaxException) {
            throw NativeRPCError.invalidParams("Failed to decode params: ${e.message}")
        }
    }
    
    private fun encodeResult(result: Any?): Any? {
        if (result == null || result is VoidResult || result is Unit) {
            return null
        }

        if (positional != null && result is Number) return result
        resultSerializer?.let { return NativeRPCSerialization.encode(result, it) }

        if (result is Number || result is String || result is Boolean) {
            return result
        }

        val json = gson.toJson(result)
        @Suppress("UNCHECKED_CAST")
        return gson.fromJson(json, Map::class.java)
    }
}

data class ConstantDefinition(
    val name: String,
    val valueProvider: () -> Any?
) : ServiceDefinitionElement

data class EventsDefinition(
    val names: List<String>
) : ServiceDefinitionElement

data class EventObservingDefinition(
    val type: EventObservingType,
    val event: String?,  // null means all events
    val body: () -> Unit
) : ServiceDefinitionElement

data class LifecycleDefinition(
    val type: LifecycleType,
    val body: () -> Unit
) : ServiceDefinitionElement

@Deprecated("Use ServiceDefinition", ReplaceWith("ServiceDefinition", "com.nativerpc.dsl.ServiceDefinition"))
typealias ServiceDefinitionContainer = ServiceDefinition

class ServiceDefinition {
    
    var serviceName: String = ""
        private set

    fun setServiceName(name: String) {
        serviceName = name
    }
    
    private val syncFunctions = mutableMapOf<String, SyncFunction>()
    private val asyncFunctions = mutableMapOf<String, AsyncFunction>()
    private val constants = mutableMapOf<String, () -> Any?>()
    private val eventNames = mutableSetOf<String>()
    private val startObservingCallbacks = mutableMapOf<String?, MutableList<() -> Unit>>()
    private val stopObservingCallbacks = mutableMapOf<String?, MutableList<() -> Unit>>()
    private val lifecycleCallbacks = mutableMapOf<LifecycleType, MutableList<() -> Unit>>()

    fun register(element: ServiceDefinitionElement) {
        when (element) {
            is SyncFunction -> {
                syncFunctions[element.name] = element
            }
            is AsyncFunction -> {
                asyncFunctions[element.name] = element
            }
            is ConstantDefinition -> {
                constants[element.name] = element.valueProvider
            }
            is EventsDefinition -> {
                eventNames.addAll(element.names)
            }
            is EventObservingDefinition -> {
                val map = when (element.type) {
                    EventObservingType.START_OBSERVING -> startObservingCallbacks
                    EventObservingType.STOP_OBSERVING -> stopObservingCallbacks
                }
                map.getOrPut(element.event) { mutableListOf() }.add(element.body)
            }
            is LifecycleDefinition -> {
                lifecycleCallbacks.getOrPut(element.type) { mutableListOf() }.add(element.body)
            }
        }
    }

    fun canHandle(method: String): Boolean {
        return syncFunctions.containsKey(method) || asyncFunctions.containsKey(method)
    }
    
    internal fun callerFunctions() = syncFunctions.filterValues { it is SyncFunctionDefinition<*, *> && it.allowsCallerSync }

    internal fun callerFunction(method: String) = syncFunctions[method]?.takeIf {
        it is SyncFunctionDefinition<*, *> && it.allowsCallerSync
    }

    internal suspend fun callBinary(method: String, payload: ByteArray): ByteArray? {
        asyncFunctions[method]?.let { return it.callBinary(payload) }
        syncFunctions[method]?.let { return it.callBinary(payload) }
        throw NativeRPCError.methodNotFound(method, serviceName)
    }

    fun isAsync(method: String): Boolean {
        return asyncFunctions.containsKey(method)
    }

    fun getAsyncResponsePolicy(method: String): AsyncResponsePolicy? {
        return asyncFunctions[method]?.responsePolicy
    }
    
    suspend fun call(method: String, args: List<Any?>): Any? {
        asyncFunctions[method]?.let { return it.call(args) }
        syncFunctions[method]?.let { return it.call(args) }
        throw NativeRPCError.methodNotFound(method, serviceName)
    }

    fun getConstants(): Map<String, Any?> {
        return constants.mapValues { it.value() }
    }
    
    fun getConstant(name: String): Any? {
        return constants[name]?.invoke()
    }

    fun getEventNames(): Set<String> = eventNames.toSet()
    
    fun hasEvent(name: String): Boolean = eventNames.contains(name)
    
    fun startObserving(event: String? = null) {
        startObservingCallbacks[null]?.forEach { it() }
        if (event != null) {
            startObservingCallbacks[event]?.forEach { it() }
        }
    }
    
    fun stopObserving(event: String? = null) {
        stopObservingCallbacks[null]?.forEach { it() }
        if (event != null) {
            stopObservingCallbacks[event]?.forEach { it() }
        }
    }

    fun triggerLifecycle(type: LifecycleType) {
        lifecycleCallbacks[type]?.forEach { it() }
    }
    
    fun getMethodNames(): List<String> {
        return (syncFunctions.keys + asyncFunctions.keys).distinct()
    }
}

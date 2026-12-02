package com.nativerpc.core

import com.nativerpc.dsl.NativeRPCReplyBeforeActionResult
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

interface NativeRPCStubDelegate {
    fun sendMessage(
        data: String,
        postResponseAction: NativeRPCPostResponseAction? = null,
    )

    /** 将 core 层调用轨迹交给具体 connection 决定如何记录。 */
    fun trace(event: NativeRPCTraceEvent) = Unit
}

/** Per-connection dispatcher and service instance cache. */
class NativeRPCStub(
    val context: NativeRPCContext
) {
    var delegate: NativeRPCStubDelegate? = null

    private val services = ConcurrentHashMap<String, NativeRPCService>()
    private val subscriptions = ConcurrentHashMap<String, Int>()
    private val servicesLock = ReentrantReadWriteLock()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Throws(NativeRPCError::class)
    fun getService(name: String): NativeRPCService {
        servicesLock.read {
            if (!scope.isActive) throw NativeRPCError.connectionError("Connection closed")
            services[name]?.let { return it }
        }

        val factory = NativeRPCServiceCenter.getFactory(name)
            ?: throw NativeRPCError.serviceNotFound(name)

        if (!NativeRPCServiceCenter.supportsConnectionType(name, context.connectionType)) {
            throw NativeRPCError.connectionTypeNotSupported(name, context.connectionTypeDescription)
        }

        return servicesLock.write {
            if (!scope.isActive) throw NativeRPCError.connectionError("Connection closed")
            services[name]?.let { return@write it }

            val instance = factory.create(context)
            instance.stub = this
            instance.internalContext = context
            instance.prepareDefinitionContainer(name)

            services[name] = instance
            println("[NativeRPC] Created service instance: $name")
            instance
        }
    }

    fun handleBinaryCallSync(serviceName: String, methodName: String, payload: ByteArray): ByteArray =
        traceBinary("ffi", serviceName, methodName) { started ->
            val service = servicesLock.read {
                if (!scope.isActive) throw NativeRPCError.connectionError("Connection closed")
                services[serviceName] ?: throw NativeRPCError.serviceNotFound(serviceName)
            }
            val function = service.definitionContainer.callerFunction(methodName)
                ?: throw NativeRPCError.methodNotFound(methodName, serviceName)
            started()
            function.callBinary(payload)
        }

    suspend fun handleBinaryCallAsync(serviceName: String, methodName: String, payload: ByteArray): ByteArray =
        traceBinary("ffi-async", serviceName, methodName) { started ->
            if (!scope.isActive) throw NativeRPCError.connectionError("Connection closed")
            scope.async(Dispatchers.Main.immediate) {
                val service = getService(serviceName)
                if (!service.canHandle(methodName)) throw NativeRPCError.methodNotFound(methodName, serviceName)
                started()
                service.definitionContainer.callBinary(methodName, payload)
            }.await()
        }

    private inline fun traceBinary(
        id: String,
        service: String,
        method: String,
        call: (() -> Unit) -> ByteArray?,
    ): ByteArray {
        val request = NativeRPCRequest(id, "$service.$method", null)
        val start = System.nanoTime()
        var entered = false
        delegate?.trace(NativeRPCTraceEvent.CallReceived(id, request.method, null, context.connectionTypeDescription))
        try {
            val bytes = call {
                entered = true
                delegate?.trace(NativeRPCTraceEvent.ServiceStarted(id, request.method, service, method, null))
            } ?: throw NativeRPCError.internalError("Binary codec not supported for ${request.method}")
            delegate?.trace(NativeRPCTraceEvent.ServiceSucceeded(id, request.method, null, elapsedMs(start)))
            return bytes
        } catch (e: Exception) {
            val error = when (e) {
                is NativeRPCError -> e
                is CancellationException -> NativeRPCError.connectionError("Call cancelled")
                else -> NativeRPCError.internalError(e.message)
            }
            traceFailure(request, error, entered, start)
            throw error
        }
    }

    fun handleIncomingMessage(data: String) {
        scope.launch {
            try {
                val message = parseMessage(data)

                when (message) {
                    is NativeRPCIncomingMessage.Call -> {
                        delegate?.trace(
                            NativeRPCTraceEvent.CallReceived(
                                requestId = message.request.id,
                                method = message.request.method,
                                params = message.request.params,
                                connectionType = context.connectionTypeDescription,
                            ),
                        )
                        handleCallRequest(message.request)
                    }
                    is NativeRPCIncomingMessage.Subscribe -> {
                        handleSubscribe(message.request)
                    }
                    is NativeRPCIncomingMessage.Unsubscribe -> {
                        handleUnsubscribe(message.request)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NativeRPCError) {
                sendError("unknown", e)
            } catch (e: Exception) {
                val rpcError = NativeRPCError.parseError(e.message)
                sendError("unknown", rpcError)
            }
        }
    }

    /** Handles an already-parsed message without re-parsing the JSON frame. */
    internal fun handleParsedMessage(message: NativeRPCIncomingMessage) {
        scope.launch {
            try {
                when (message) {
                    is NativeRPCIncomingMessage.Call -> {
                        delegate?.trace(
                            NativeRPCTraceEvent.CallReceived(
                                requestId = message.request.id,
                                method = message.request.method,
                                params = message.request.params,
                                connectionType = context.connectionTypeDescription,
                            ),
                        )
                        handleCallRequest(message.request)
                    }
                    is NativeRPCIncomingMessage.Subscribe -> handleSubscribe(message.request)
                    is NativeRPCIncomingMessage.Unsubscribe -> handleUnsubscribe(message.request)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NativeRPCError) {
                val id = when (message) {
                    is NativeRPCIncomingMessage.Call -> message.request.id
                    is NativeRPCIncomingMessage.Subscribe -> message.request.id
                    is NativeRPCIncomingMessage.Unsubscribe -> message.request.id
                }
                sendError(id, e)
            } catch (e: Exception) {
                sendError("unknown", NativeRPCError.internalError(e.message))
            }
        }
    }

    /** Dispatches an already-parsed synchronous call through Stub with full trace events. */
    internal fun handleParsedCallSync(request: NativeRPCRequest, allowedMethods: Set<String>): Any? {
        val serviceName = request.service
        val methodName = request.methodName
        val startedAtNs = System.nanoTime()
        var serviceEntered = false
        delegate?.trace(
            NativeRPCTraceEvent.CallReceived(
                requestId = request.id,
                method = request.method,
                params = request.params,
                connectionType = context.connectionTypeDescription,
            ),
        )
        try {
            if (request.method !in allowedMethods) throw NativeRPCError.methodNotFound(request.method)
            val service = services[serviceName] ?: throw NativeRPCError.serviceNotFound(serviceName)
            val function = service.definitionContainer.callerFunctions()[methodName]
                ?: throw NativeRPCError.methodNotFound(request.method)
            val args = paramsToArgs(request.params)
            if (args.size != function.argumentsCount) throw NativeRPCError.invalidParams("Wrong argument count")
            delegate?.trace(
                NativeRPCTraceEvent.ServiceStarted(
                    requestId = request.id,
                    method = request.method,
                    service = serviceName,
                    rpcMethod = methodName,
                    params = request.params,
                ),
            )
            serviceEntered = true
            val result = function.call(args)
            delegate?.trace(
                NativeRPCTraceEvent.ServiceSucceeded(
                    requestId = request.id,
                    method = request.method,
                    durationMs = elapsedMs(startedAtNs),
                    result = JsonElementConverter.toJsonElement(result),
                ),
            )
            return result
        } catch (e: NativeRPCError) {
            traceFailure(request, e, serviceEntered, startedAtNs)
            throw e
        } catch (e: Exception) {
            val rpcError = NativeRPCError.internalError(e.message)
            traceFailure(request, rpcError, serviceEntered, startedAtNs)
            throw rpcError
        }
    }

    /** Handles an already-deserialized JSON object without re-parsing the raw string. */
    internal fun handleIncomingJsonObject(jsonObject: JsonObject) {
        try {
            val message = parseMessage(jsonObject)
            handleParsedMessage(message)
        } catch (e: NativeRPCError) {
            sendError("unknown", e)
        } catch (e: Exception) {
            sendError("unknown", NativeRPCError.parseError(e.message))
        }
    }

    internal fun parseMessage(data: String): NativeRPCIncomingMessage = Companion.parseMessage(data)

    private suspend fun handleCallRequest(request: NativeRPCRequest) {
        val serviceName = request.service
        val methodName = request.methodName
        val args = paramsToArgs(request.params)

        val startedAtNs = System.nanoTime()
        var serviceEntered = false

        try {
            val result = withContext(Dispatchers.Main.immediate) {
                val service = getService(serviceName)
                if (!service.canHandle(methodName)) {
                    throw NativeRPCError.methodNotFound(methodName, serviceName)
                }
                delegate?.trace(
                    NativeRPCTraceEvent.ServiceStarted(
                        requestId = request.id,
                        method = request.method,
                        service = serviceName,
                        rpcMethod = methodName,
                        params = request.params,
                    ),
                )
                serviceEntered = true
                service.handleCall(methodName, args)
            }

            val replyBeforeActionResult = result as? NativeRPCReplyBeforeActionResult<*>
            val acceptedResult = replyBeforeActionResult?.acceptedResult ?: result
            val resultJson = anyToJsonElement(acceptedResult)
            delegate?.trace(
                NativeRPCTraceEvent.ServiceSucceeded(
                    requestId = request.id,
                    method = request.method,
                    result = resultJson,
                    durationMs = elapsedMs(startedAtNs),
                ),
            )
            val response = NativeRPCResponse.success(request.id, resultJson)
            sendResponse(response, replyBeforeActionResult?.postResponseAction)
        } catch (e: CancellationException) {
            throw e
        } catch (e: NativeRPCError) {
            traceFailure(request, e, serviceEntered, startedAtNs)
            sendError(request.id, e)
        } catch (e: Exception) {
            val rpcError = NativeRPCError.internalError(e.message)
            traceFailure(request, rpcError, serviceEntered, startedAtNs)
            sendError(request.id, rpcError)
        }
    }

    private fun traceFailure(
        request: NativeRPCRequest,
        error: NativeRPCError,
        serviceEntered: Boolean,
        startedAtNs: Long,
    ) {
        delegate?.trace(
            NativeRPCTraceEvent.CallFailed(
                requestId = request.id,
                method = request.method,
                params = request.params,
                errorCode = error.code,
                errorMessage = error.message,
                errorData = error.data,
                serviceEntered = serviceEntered,
                durationMs = elapsedMs(startedAtNs),
            ),
        )
    }

    private fun elapsedMs(startedAtNs: Long): Long {
        return (System.nanoTime() - startedAtNs) / NANOS_PER_MILLISECOND
    }

    private fun paramsToArgs(params: JsonElement?): List<Any?> {
        return when (params) {
            null -> emptyList()
            is JsonArray -> params.map { jsonElementToAny(it) }
            is JsonObject -> listOf(jsonElementToAny(params))
            else -> listOf(jsonElementToAny(params))
        }
    }

    private suspend fun handleSubscribe(request: NativeRPCSubscribeRequest) {
        val serviceName = request.service
        val eventName = request.eventName
        val fullEventName = request.event

        val service: NativeRPCService
        try {
            service = withContext(Dispatchers.Main.immediate) {
                getService(serviceName).also { service ->
                    if (!service.definitionContainer.hasEvent(eventName)) {
                        throw NativeRPCError.eventNotDeclared(eventName, serviceName)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NativeRPCError) {
            sendError(request.id, e)
            return
        } catch (e: Exception) {
            sendError(request.id, NativeRPCError.internalError(e.message))
            return
        }

        val currentCount = subscriptions.getOrDefault(fullEventName, 0)
        val isFirstSubscriber = currentCount == 0
        subscriptions[fullEventName] = currentCount + 1

        if (isFirstSubscriber) {
            withContext(Dispatchers.Main.immediate) {
                service.onStartObserving(eventName)
            }
        }

        val response = NativeRPCResponse.success(request.id, JsonPrimitive(true))
        sendResponse(response)
    }

    private suspend fun handleUnsubscribe(request: NativeRPCUnsubscribeRequest) {
        val serviceName = request.service
        val eventName = request.eventName
        val fullEventName = request.event

        val currentCount = subscriptions.getOrDefault(fullEventName, 0)
        val newCount = maxOf(0, currentCount - 1)
        subscriptions[fullEventName] = newCount

        val noMoreSubscribers = newCount == 0

        if (noMoreSubscribers) {
            withContext(Dispatchers.Main.immediate) {
                services[serviceName]?.onStopObserving(eventName)
            }
        }

        val response = NativeRPCResponse.success(request.id, JsonPrimitive(true))
        sendResponse(response)
    }

    fun sendEvent(notification: NativeRPCNotification) {
        val eventFullName = notification.method

        val count = subscriptions.getOrDefault(eventFullName, 0)
        if (count <= 0) return

        val data = try {
            json.encodeToString(NativeRPCNotification.serializer(), notification)
        } catch (e: Exception) {
            println("[NativeRPC] Failed to encode notification: $eventFullName")
            return
        }

        delegate?.sendMessage(data)
    }

    fun sendEvent(service: String, event: String, params: JsonElement? = null) {
        val notification = NativeRPCNotification.create(service, event, params)
        sendEvent(notification)
    }

    private fun sendResponse(
        response: NativeRPCResponse,
        postResponseAction: NativeRPCPostResponseAction? = null,
    ) {
        val data = try {
            json.encodeToString(NativeRPCResponse.serializer(), response)
        } catch (e: Exception) {
            postResponseAction?.discard()
            println("[NativeRPC] Failed to encode response")
            return
        }
        val currentDelegate = delegate
        if (currentDelegate == null) {
            postResponseAction?.discard()
            return
        }
        currentDelegate.sendMessage(data, postResponseAction)
    }

    private fun sendError(id: String, error: NativeRPCError) {
        val response = NativeRPCErrorResponse.from(id, error)
        val data = try {
            json.encodeToString(NativeRPCErrorResponse.serializer(), response)
        } catch (e: Exception) {
            println("[NativeRPC] Failed to encode error response")
            return
        }
        delegate?.sendMessage(data)
    }

    fun onAppForeground() {
        for (service in services.values) {
            service.onForeground()
        }
    }

    fun onAppBackground() {
        for (service in services.values) {
            service.onBackground()
        }
    }

    fun shutdown() {
        scope.cancel()

        servicesLock.write {
            for ((name, service) in services) {
                service.destroy()
                println("[NativeRPC] Destroyed service: $name")
            }
            services.clear()
        }

        subscriptions.clear()
        context.clearStorage()

        println("[NativeRPC] Stub shutdown complete")
    }

    fun getActiveServiceNames(): List<String> {
        return services.keys.toList().sorted()
    }

    fun getActiveSubscriptions(): List<String> {
        return subscriptions.filter { it.value > 0 }.keys.toList().sorted()
    }

    private fun jsonElementToAny(element: JsonElement): Any? {
        return when (element) {
            is JsonNull -> null
            is JsonPrimitive -> {
                when {
                    element.isString -> element.content
                    element.content == "true" -> true
                    element.content == "false" -> false
                    element.content.contains('.') -> element.content.toDoubleOrNull()
                    else -> element.content.toLongOrNull() ?: element.content.toIntOrNull() ?: element.content
                }
            }
            is JsonArray -> element.map { jsonElementToAny(it) }
            is JsonObject -> element.mapValues { jsonElementToAny(it.value) }
        }
    }
    
    private fun anyToJsonElement(value: Any?): JsonElement? {
        return when (value) {
            null -> null
            is String -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is Map<*, *> -> {
                val map = value.entries.associate {
                    (it.key as String) to (anyToJsonElement(it.value) ?: JsonNull)
                }
                JsonObject(map)
            }
            is List<*> -> {
                val list = value.map { anyToJsonElement(it) ?: JsonNull }
                JsonArray(list)
            }
            else -> JsonPrimitive(value.toString())
        }
    }

    companion object {
        private const val NANOS_PER_MILLISECOND = 1_000_000L
        private val parserJson = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun parseMessage(data: String): NativeRPCIncomingMessage {
            val jsonObject = try {
                parserJson.parseToJsonElement(data).jsonObject
            } catch (e: Exception) {
                throw NativeRPCError.parseError("Invalid JSON")
            }
            return parseMessage(jsonObject)
        }

        internal fun parseMessage(jsonObject: JsonObject): NativeRPCIncomingMessage {
            val id = jsonObject["id"]?.jsonPrimitive?.contentOrNull
                ?: throw NativeRPCError.invalidRequest("Missing id in request")

            val method = jsonObject["method"]?.jsonPrimitive?.contentOrNull
                ?: throw NativeRPCError.invalidRequest("Missing method in request")

            val params = jsonObject["params"]

            return when (method) {
                "rpc.subscribe" -> {
                    val event = (params as? JsonObject)?.get("event")?.jsonPrimitive?.contentOrNull
                        ?: throw NativeRPCError.invalidParams("rpc.subscribe requires params.event")
                    NativeRPCIncomingMessage.Subscribe(NativeRPCSubscribeRequest(id, event))
                }
                "rpc.unsubscribe" -> {
                    val event = (params as? JsonObject)?.get("event")?.jsonPrimitive?.contentOrNull
                        ?: throw NativeRPCError.invalidParams("rpc.unsubscribe requires params.event")
                    NativeRPCIncomingMessage.Unsubscribe(NativeRPCUnsubscribeRequest(id, event))
                }
                else -> {
                    NativeRPCIncomingMessage.Call(NativeRPCRequest(id, method, params))
                }
            }
        }
    }
}

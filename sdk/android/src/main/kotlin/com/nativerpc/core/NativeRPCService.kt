package com.nativerpc.core

import com.nativerpc.dsl.LifecycleType
import com.nativerpc.dsl.ServiceDefinitionContainer
import com.nativerpc.dsl.serviceDefinition

/** Base class for per-connection RPC service instances. */
abstract class NativeRPCService {
    var internalContext: NativeRPCContext? = null
        internal set

    val context: NativeRPCContext?
        get() = internalContext

    var stub: NativeRPCStub? = null
        internal set

    private var _definitionContainer: ServiceDefinitionContainer? = null

    val definitionContainer: ServiceDefinitionContainer
        get() = ensureDefinitionContainer()

    val name: String
        get() = definitionContainer.serviceName

    abstract fun definition(): ServiceDefinitionContainer

    internal fun prepareDefinitionContainer(serviceName: String): ServiceDefinitionContainer {
        return ensureDefinitionContainer(serviceName)
    }

    private fun ensureDefinitionContainer(serviceName: String? = null): ServiceDefinitionContainer {
        if (_definitionContainer == null) {
            val container = definition()
            serviceName?.let(container::setServiceName)
            _definitionContainer = container
            container.triggerLifecycle(LifecycleType.CREATE)
        }
        return _definitionContainer!!
    }

    fun destroy() {
        definitionContainer.triggerLifecycle(LifecycleType.DESTROY)
        stub = null
    }

    fun onForeground() {
        definitionContainer.triggerLifecycle(LifecycleType.APP_ENTERS_FOREGROUND)
    }

    fun onBackground() {
        definitionContainer.triggerLifecycle(LifecycleType.APP_ENTERS_BACKGROUND)
    }

    @Throws(NativeRPCError::class)
    fun sendEvent(eventName: String, data: Any? = null) {
        if (!definitionContainer.hasEvent(eventName)) {
            throw NativeRPCError.eventNotDeclared(eventName, name)
        }
        
        val stubRef = stub
        if (stubRef == null) {
            println("[NativeRPC] Warning: Cannot send event '$eventName' - service not attached to stub")
            return
        }
        
        val notification = NativeRPCNotification.create(
            service = name,
            event = eventName,
            params = data?.let { JsonElementConverter.toJsonElement(it) }
        )
        stubRef.sendEvent(notification)
    }

    fun emit(eventName: String, data: Any? = null) {
        try {
            sendEvent(eventName, data)
        } catch (e: Exception) {
            println("[NativeRPC] Error sending event '$eventName': ${e.message}")
        }
    }

    suspend fun handleCall(method: String, args: List<Any?>): Any? {
        return definitionContainer.call(method, args)
    }

    fun canHandle(method: String): Boolean {
        return definitionContainer.canHandle(method)
    }

    fun getConstants(): Map<String, Any?> {
        return definitionContainer.getConstants()
    }

    fun onStartObserving(event: String? = null) {
        definitionContainer.startObserving(event)
    }

    fun onStopObserving(event: String? = null) {
        definitionContainer.stopObserving(event)
    }

    val connectionType: NativeRPCConnectionType?
        get() = context?.connectionType
}

internal object JsonElementConverter {
    fun toJsonElement(value: Any?): kotlinx.serialization.json.JsonElement {
        if (value == null) return kotlinx.serialization.json.JsonNull
        
        return when (value) {
            is String -> kotlinx.serialization.json.JsonPrimitive(value)
            is Number -> kotlinx.serialization.json.JsonPrimitive(value)
            is Boolean -> kotlinx.serialization.json.JsonPrimitive(value)
            is Map<*, *> -> {
                val map = value.entries.associate {
                    (it.key as String) to toJsonElement(it.value)
                }
                kotlinx.serialization.json.JsonObject(map)
            }
            is List<*> -> {
                val list = value.map { toJsonElement(it) }
                kotlinx.serialization.json.JsonArray(list)
            }
            else -> kotlinx.serialization.json.JsonPrimitive(value.toString())
        }
    }
}

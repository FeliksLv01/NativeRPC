package com.nativerpc.core

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

interface NativeRPCServiceFactory<T : NativeRPCService> {
    val serviceName: String

    val supportedConnectionTypes: Set<NativeRPCConnectionType>
        get() = setOf(
            NativeRPCConnectionType.FLUTTER,
            NativeRPCConnectionType.WEB_VIEW,
            NativeRPCConnectionType.WEB_SOCKET,
            NativeRPCConnectionType.REACT_NATIVE,
            NativeRPCConnectionType.CUSTOM
        )

    fun create(context: NativeRPCContext?): T
}

private data class ServiceRegistration(
    val factory: NativeRPCServiceFactory<*>,
    val supportedConnectionTypes: Set<NativeRPCConnectionType>
)

object NativeRPCServiceCenter {
    private val registrations = mutableMapOf<String, ServiceRegistration>()
    private val rwLock = ReentrantReadWriteLock()

    fun <T : NativeRPCService> register(factory: NativeRPCServiceFactory<T>) {
        rwLock.write {
            val name = factory.serviceName

            if (registrations.containsKey(name)) {
                println("[NativeRPC] Warning: Service '$name' is already registered, replacing...")
            }

            registrations[name] = ServiceRegistration(
                factory = factory,
                supportedConnectionTypes = factory.supportedConnectionTypes
            )

            println("[NativeRPC] Registered service type: $name")
        }
    }

    fun <T : NativeRPCService> register(
        serviceName: String,
        supportedConnectionTypes: Set<NativeRPCConnectionType> = setOf(
            NativeRPCConnectionType.FLUTTER,
            NativeRPCConnectionType.WEB_VIEW,
            NativeRPCConnectionType.WEB_SOCKET,
            NativeRPCConnectionType.REACT_NATIVE,
            NativeRPCConnectionType.CUSTOM
        ),
        factory: (NativeRPCContext?) -> T
    ) {
        register(object : NativeRPCServiceFactory<T> {
            override val serviceName: String = serviceName
            override val supportedConnectionTypes: Set<NativeRPCConnectionType> = supportedConnectionTypes
            override fun create(context: NativeRPCContext?): T = factory(context)
        })
    }

    fun register(vararg factories: NativeRPCServiceFactory<*>) {
        for (factory in factories) {
            register(factory)
        }
    }

    fun unregister(name: String) {
        rwLock.write {
            if (registrations.remove(name) != null) {
                println("[NativeRPC] Unregistered service type: $name")
            }
        }
    }

    internal fun getFactory(name: String): NativeRPCServiceFactory<*>? {
        return rwLock.read {
            registrations[name]?.factory
        }
    }

    internal fun supportsConnectionType(serviceName: String, connectionType: NativeRPCConnectionType): Boolean {
        return rwLock.read {
            registrations[serviceName]?.supportedConnectionTypes?.contains(connectionType) ?: false
        }
    }

    fun getRegisteredServiceNames(): List<String> {
        return rwLock.read {
            registrations.keys.toList().sorted()
        }
    }

    fun isRegistered(name: String): Boolean {
        return rwLock.read {
            registrations.containsKey(name)
        }
    }

    fun reset() {
        rwLock.write {
            registrations.clear()
            println("[NativeRPC] Service center reset")
        }
    }
}

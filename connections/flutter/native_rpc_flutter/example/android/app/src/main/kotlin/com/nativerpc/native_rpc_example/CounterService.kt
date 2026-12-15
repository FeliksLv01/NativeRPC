package com.nativerpc.native_rpc_example

import com.nativerpc.core.NativeRPCError
import com.nativerpc.core.NativeRPCService
import com.nativerpc.core.RPCServiceRegister
import com.nativerpc.dsl.serviceDefinition
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class AddParams(val value: Int)

@Serializable
data class SetValueParams(val value: Int)

@Serializable
data class GetValueDelayedParams(val delayMs: Long)

@Serializable
data class AddDelayedParams(val value: Int, val delayMs: Long)

@Serializable
data class DivideByParams(val divisor: Int)

@Serializable
data class MultiplyAsyncParams(val multiplier: Int)

@Serializable
data class RemoteValueResult(val remoteValue: Int, val timestamp: Long)

/**
 * Counter service automatically registered via KSP `@RPCServiceRegister`.
 */
@RPCServiceRegister("counter")
class CounterService : NativeRPCService() {
    private val count = AtomicInteger()

    private fun changed(value: Int): Int {
        emit("countChanged", mapOf("count" to value))
        return value
    }

    override fun definition() = serviceDefinition {
        Function("getVersion") { "1" }
        Function("sum") { a: Int, b: Int -> a.toLong() + b }
        Constant("initialValue") { 0 }
        Constant("maxValue") { 1000 }

        Function("getValue") { count.get() }
        Function("increment") { changed(count.incrementAndGet()).toLong() }
        Function("decrement") { changed(count.decrementAndGet()) }
        Function("add") { params: AddParams -> changed(count.addAndGet(params.value)) }
        Function("reset") {
            count.set(0)
            changed(0)
        }
        Function("setValue") { params: SetValueParams ->
            count.set(params.value)
            changed(params.value)
        }

        AsyncFunction("getValueDelayed") { params: GetValueDelayedParams ->
            delay(params.delayMs.coerceAtLeast(0))
            count.get()
        }

        AsyncFunction("getValueOnMain") {
            count.get()
        }

        AsyncFunction("addDelayed") { params: AddDelayedParams ->
            delay(params.delayMs.coerceAtLeast(0))
            changed(count.addAndGet(params.value))
        }

        AsyncFunction("divideBy") { params: DivideByParams ->
            if (params.divisor == 0) {
                throw NativeRPCError.invalidParams("Cannot divide by zero")
            }
            delay(100)
            count.get() / params.divisor
        }

        AsyncFunction("fetchRemoteValue") {
            delay(500)
            RemoteValueResult(
                remoteValue = count.get() * 2,
                timestamp = System.currentTimeMillis(),
            )
        }

        AsyncFunction("multiplyAsync") { params: MultiplyAsyncParams ->
            delay(300)
            count.get() * params.multiplier
        }

        Events("countChanged")

        OnCreate {
            println("[CounterService] Service created")
        }

        OnDestroy {
            println("[CounterService] Service destroyed")
        }
    }
}

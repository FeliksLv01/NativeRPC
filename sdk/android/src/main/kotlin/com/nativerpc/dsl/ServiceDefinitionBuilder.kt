package com.nativerpc.dsl

import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializerOrNull
import kotlin.reflect.typeOf

@Suppress("UNCHECKED_CAST")
@PublishedApi
internal inline fun <reified T : Any> inferredSerializer(): KSerializer<T>? =
    serializerOrNull(typeOf<T>()) as KSerializer<T>?

// Scalars already have their transport representation. In particular, preserve Int vs Long.
@PublishedApi
internal inline fun <reified R : Any> inferredResultSerializer(): KSerializer<R>? =
    if (R::class == String::class || R::class == Boolean::class || R::class == Unit::class ||
        Number::class.java.isAssignableFrom(R::class.javaObjectType)
    ) null else inferredSerializer<R>()

@DslMarker
annotation class NativeRPCDsl

// A SAM keeps a lambda without explicit parameters unambiguous with the zero-argument overload.
fun interface FunctionBody<P, R> {
    operator fun invoke(params: P): R
}

fun interface AsyncFunctionBody<P, R> {
    suspend operator fun invoke(params: P): R
}

@NativeRPCDsl
class ServiceDefinitionBuilder {
    
    @PublishedApi
    internal val container = ServiceDefinition()

    fun Constant(name: String, valueProvider: () -> Any?) {
        container.register(ConstantDefinition(name, valueProvider))
    }

    /** Executes inline for synchronous callers. Use AsyncFunction for UI or suspending work. */
    inline fun <reified R : Any> Function(name: String, noinline body: () -> R) {
        Function<R>(name, null, null, body)
    }

    inline fun <reified R : Any> Function(
        name: String,
        binaryParamsCodec: NativeRPCBinaryCodec<Unit>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: () -> R
    ) {
        registerSync<Unit, R>(name, 0, null, inferredResultSerializer<R>(), binaryParamsCodec, binaryResultCodec) { body() }
    }

    inline fun <reified Params : Any, reified R : Any> Function(
        name: String,
        body: FunctionBody<Params, R>
    ) {
        Function<Params, R>(name, null, null, body)
    }

    inline fun <reified Params : Any, reified R : Any> Function(
        name: String,
        binaryParamsCodec: NativeRPCBinaryCodec<Params>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        body: FunctionBody<Params, R>
    ) {
        registerSync(name, 1, inferredSerializer<Params>(), inferredResultSerializer<R>(), binaryParamsCodec, binaryResultCodec, body::invoke)
    }

    inline fun <reified R : Any> AsyncFunction(name: String, noinline body: suspend () -> R) {
        AsyncFunction<R>(name, null, null, body)
    }

    inline fun <reified R : Any> AsyncFunction(
        name: String,
        binaryParamsCodec: NativeRPCBinaryCodec<Unit>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: suspend () -> R
    ) {
        container.register(AsyncFunctionDefinition(
            name = name,
            argumentsCount = 0,
            responsePolicy = AsyncResponsePolicy.AFTER_ACTION,
            paramsClass = Unit::class.java,
            paramsSerializer = null,
            resultSerializer = inferredResultSerializer<R>(),
            body = { _ -> body() }
        ).also {
            it.binaryParamsCodec = binaryParamsCodec ?: NativeRPCBinaryCodec.inferred<Unit>()
            it.binaryResultCodec = binaryResultCodec ?: NativeRPCBinaryCodec.inferred<R>()
        })
    }

    inline fun <reified Params : Any, reified R : Any> AsyncFunction(
        name: String,
        body: AsyncFunctionBody<Params, R>
    ) {
        AsyncFunction<Params, R>(name, null, null, body)
    }

    inline fun <reified Params : Any, reified R : Any> AsyncFunction(
        name: String,
        binaryParamsCodec: NativeRPCBinaryCodec<Params>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        body: AsyncFunctionBody<Params, R>
    ) {
        container.register(AsyncFunctionDefinition(
            name = name,
            argumentsCount = 1,
            responsePolicy = AsyncResponsePolicy.AFTER_ACTION,
            paramsClass = Params::class.java,
            paramsSerializer = inferredSerializer<Params>(),
            resultSerializer = inferredResultSerializer<R>(),
            body = body::invoke
        ).also {
            it.binaryParamsCodec = binaryParamsCodec ?: NativeRPCBinaryCodec.inferred<Params>()
            it.binaryResultCodec = binaryResultCodec ?: NativeRPCBinaryCodec.inferred<R>()
        })
    }

    @PublishedApi
    internal inline fun <reified P : Any, reified R : Any> registerSync(
        name: String,
        count: Int,
        paramsSerializer: KSerializer<P>?,
        resultSerializer: KSerializer<R>?,
        binaryParamsCodec: NativeRPCBinaryCodec<P>?,
        binaryResultCodec: NativeRPCBinaryCodec<R>?,
        noinline body: (P) -> R,
    ) {
        container.register(SyncFunctionDefinition(
            name, count, P::class.java, paramsSerializer, resultSerializer, body
        ).also {
            it.allowsCallerSync = true
            it.binaryParamsCodec = binaryParamsCodec ?: NativeRPCBinaryCodec.inferred<P>()
            it.binaryResultCodec = binaryResultCodec ?: NativeRPCBinaryCodec.inferred<R>()
        })
    }

    inline fun <reified A, reified B, reified R : Any> Function(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: (A, B) -> R,
    ) {
        registerPositional(name, listOf(argument<A>(), argument<B>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B)
        }
    }

    inline fun <reified A, reified B, reified C, reified R : Any> Function(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: (A, B, C) -> R,
    ) {
        registerPositional(name, listOf(argument<A>(), argument<B>(), argument<C>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C)
        }
    }

    inline fun <reified A, reified B, reified C, reified D, reified R : Any> Function(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: (A, B, C, D) -> R,
    ) {
        registerPositional(name, listOf(argument<A>(), argument<B>(), argument<C>(), argument<D>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C, it[3] as D)
        }
    }

    inline fun <reified A, reified B, reified C, reified D, reified E, reified R : Any> Function(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: (A, B, C, D, E) -> R,
    ) {
        registerPositional(name, listOf(argument<A>(), argument<B>(), argument<C>(), argument<D>(), argument<E>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E)
        }
    }

    inline fun <reified A, reified B, reified C, reified D, reified E, reified F, reified R : Any> Function(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: (A, B, C, D, E, F) -> R,
    ) {
        registerPositional(name, listOf(argument<A>(), argument<B>(), argument<C>(), argument<D>(), argument<E>(), argument<F>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E, it[5] as F)
        }
    }

    inline fun <reified A, reified B, reified C, reified D, reified E, reified F, reified G, reified R : Any> Function(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: (A, B, C, D, E, F, G) -> R,
    ) {
        registerPositional(name, listOf(argument<A>(), argument<B>(), argument<C>(), argument<D>(), argument<E>(), argument<F>(), argument<G>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E, it[5] as F, it[6] as G)
        }
    }

    inline fun <reified A, reified B, reified C, reified D, reified E, reified F, reified G, reified H, reified R : Any> Function(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: (A, B, C, D, E, F, G, H) -> R,
    ) {
        registerPositional(name, listOf(argument<A>(), argument<B>(), argument<C>(), argument<D>(), argument<E>(), argument<F>(), argument<G>(), argument<H>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E, it[5] as F, it[6] as G, it[7] as H)
        }
    }

    inline fun <reified A, reified B, reified R : Any> AsyncFunction(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: suspend (A, B) -> R,
    ) {
        registerPositionalAsync(name, listOf(argument<A>(), argument<B>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B)
        }
    }

    inline fun <reified A, reified B, reified C, reified R : Any> AsyncFunction(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: suspend (A, B, C) -> R,
    ) {
        registerPositionalAsync(name, listOf(argument<A>(), argument<B>(), argument<C>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C)
        }
    }

    inline fun <reified A, reified B, reified C, reified D, reified R : Any> AsyncFunction(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: suspend (A, B, C, D) -> R,
    ) {
        registerPositionalAsync(name, listOf(argument<A>(), argument<B>(), argument<C>(), argument<D>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C, it[3] as D)
        }
    }

    inline fun <reified A, reified B, reified C, reified D, reified E, reified R : Any> AsyncFunction(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: suspend (A, B, C, D, E) -> R,
    ) {
        registerPositionalAsync(name, listOf(argument<A>(), argument<B>(), argument<C>(), argument<D>(), argument<E>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E)
        }
    }

    inline fun <reified A, reified B, reified C, reified D, reified E, reified F, reified R : Any> AsyncFunction(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: suspend (A, B, C, D, E, F) -> R,
    ) {
        registerPositionalAsync(name, listOf(argument<A>(), argument<B>(), argument<C>(), argument<D>(), argument<E>(), argument<F>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E, it[5] as F)
        }
    }

    inline fun <reified A, reified B, reified C, reified D, reified E, reified F, reified G, reified R : Any> AsyncFunction(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: suspend (A, B, C, D, E, F, G) -> R,
    ) {
        registerPositionalAsync(name, listOf(argument<A>(), argument<B>(), argument<C>(), argument<D>(), argument<E>(), argument<F>(), argument<G>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E, it[5] as F, it[6] as G)
        }
    }

    inline fun <reified A, reified B, reified C, reified D, reified E, reified F, reified G, reified H, reified R : Any> AsyncFunction(
        name: String, binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        crossinline body: suspend (A, B, C, D, E, F, G, H) -> R,
    ) {
        registerPositionalAsync(name, listOf(argument<A>(), argument<B>(), argument<C>(), argument<D>(), argument<E>(), argument<F>(), argument<G>(), argument<H>()), argument<R>(binaryResultCodec)) {
            body(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E, it[5] as F, it[6] as G, it[7] as H)
        }
    }

    // Explicit serializers take precedence over inferred codecs.
    inline fun <reified R : Any> Function(name: String, resultSerializer: KSerializer<R>, noinline body: () -> R) {
        Function<R>(name, resultSerializer, null, null, body)
    }

    inline fun <reified R : Any> Function(
        name: String,
        resultSerializer: KSerializer<R>,
        binaryParamsCodec: NativeRPCBinaryCodec<Unit>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: () -> R
    ) {
        registerSync<Unit, R>(name, 0, null, resultSerializer, binaryParamsCodec, binaryResultCodec) { body() }
    }

    inline fun <reified Params : Any, reified R : Any> Function(
        name: String,
        paramsSerializer: KSerializer<Params>,
        resultSerializer: KSerializer<R>,
        noinline body: (Params) -> R
    ) {
        Function<Params, R>(name, paramsSerializer, resultSerializer, null, null, body)
    }

    inline fun <reified Params : Any, reified R : Any> Function(
        name: String,
        paramsSerializer: KSerializer<Params>,
        resultSerializer: KSerializer<R>,
        binaryParamsCodec: NativeRPCBinaryCodec<Params>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: (Params) -> R
    ) {
        registerSync(name, 1, paramsSerializer, resultSerializer, binaryParamsCodec, binaryResultCodec, body)
    }

    @Deprecated("Use Function")
    inline fun <reified R : Any> CallerFunction(name: String, resultSerializer: KSerializer<R>, noinline body: () -> R) {
        Function<R>(name, resultSerializer, null, null, body)
    }

    @Deprecated("Use Function")
    inline fun <reified R : Any> CallerFunction(
        name: String,
        resultSerializer: KSerializer<R>,
        binaryParamsCodec: NativeRPCBinaryCodec<Unit>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: () -> R
    ) {
        Function<R>(name, resultSerializer, binaryParamsCodec, binaryResultCodec, body)
    }

    @Deprecated("Use Function")
    inline fun <reified Params : Any, reified R : Any> CallerFunction(
        name: String,
        paramsSerializer: KSerializer<Params>,
        resultSerializer: KSerializer<R>,
        noinline body: (Params) -> R
    ) {
        Function<Params, R>(name, paramsSerializer, resultSerializer, null, null, body)
    }

    @Deprecated("Use Function")
    inline fun <reified Params : Any, reified R : Any> CallerFunction(
        name: String,
        paramsSerializer: KSerializer<Params>,
        resultSerializer: KSerializer<R>,
        binaryParamsCodec: NativeRPCBinaryCodec<Params>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: (Params) -> R
    ) {
        Function<Params, R>(name, paramsSerializer, resultSerializer, binaryParamsCodec, binaryResultCodec, body)
    }

    inline fun <reified R : Any> AsyncFunction(name: String, resultSerializer: KSerializer<R>, noinline body: suspend () -> R) {
        AsyncFunction<R>(name, resultSerializer, null, null, body)
    }

    inline fun <reified R : Any> AsyncFunction(
        name: String,
        resultSerializer: KSerializer<R>,
        binaryParamsCodec: NativeRPCBinaryCodec<Unit>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: suspend () -> R
    ) {
        container.register(AsyncFunctionDefinition(
            name = name,
            argumentsCount = 0,
            responsePolicy = AsyncResponsePolicy.AFTER_ACTION,
            paramsClass = Unit::class.java,
            paramsSerializer = null,
            resultSerializer = resultSerializer,
            body = { _ -> body() }
        ).also {
            it.binaryParamsCodec = binaryParamsCodec ?: NativeRPCBinaryCodec.inferred<Unit>()
            it.binaryResultCodec = binaryResultCodec ?: NativeRPCBinaryCodec.inferred<R>()
        })
    }

    inline fun <reified Params : Any, reified R : Any> AsyncFunction(
        name: String,
        paramsSerializer: KSerializer<Params>,
        resultSerializer: KSerializer<R>,
        noinline body: suspend (Params) -> R
    ) {
        AsyncFunction<Params, R>(name, paramsSerializer, resultSerializer, null, null, body)
    }

    inline fun <reified Params : Any, reified R : Any> AsyncFunction(
        name: String,
        paramsSerializer: KSerializer<Params>,
        resultSerializer: KSerializer<R>,
        binaryParamsCodec: NativeRPCBinaryCodec<Params>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: suspend (Params) -> R
    ) {
        container.register(AsyncFunctionDefinition(
            name = name,
            argumentsCount = 1,
            responsePolicy = AsyncResponsePolicy.AFTER_ACTION,
            paramsClass = Params::class.java,
            paramsSerializer = paramsSerializer,
            resultSerializer = resultSerializer,
            body = body
        ).also {
            it.binaryParamsCodec = binaryParamsCodec ?: NativeRPCBinaryCodec.inferred<Params>()
            it.binaryResultCodec = binaryResultCodec ?: NativeRPCBinaryCodec.inferred<R>()
        })
    }

    /**
     * 特殊异步 RPC：先把“Native 已校验并接受请求”的结果完整回传 JS，再执行 [body] 返回的 action。
     *
     * 仅用于 action 会销毁当前 WebView、connection 或其他 RPC 容器的能力。普通异步 RPC 必须继续使用
     * [AsyncFunction]，不得为了调整执行顺序而使用此类型。调用方必须通过 [reason] 显式说明关闭链路。
     */
    inline fun <reified R : Any> ReplyBeforeActionAsyncFunction(
        name: String,
        reason: String,
        noinline body: suspend () -> NativeRPCReplyBeforeActionResult<R>,
    ) {
        require(reason.isNotBlank()) {
            "ReplyBeforeActionAsyncFunction requires a non-blank reason"
        }
        container.register(
            AsyncFunctionDefinition(
                name = name,
                argumentsCount = 0,
                responsePolicy = AsyncResponsePolicy(
                    timing = AsyncResponseTiming.BEFORE_ACTION,
                    reason = reason,
                ),
                paramsClass = VoidParams::class.java,
                body = { _ -> body() },
            ),
        )
    }

    /**
     * 带参数版本的特殊异步 RPC；适用边界与无参数版本相同，普通能力必须使用 [AsyncFunction]。
     */
    inline fun <reified Params : Any, reified R : Any> ReplyBeforeActionAsyncFunction(
        name: String,
        reason: String,
        noinline body: suspend (Params) -> NativeRPCReplyBeforeActionResult<R>,
    ) {
        require(reason.isNotBlank()) {
            "ReplyBeforeActionAsyncFunction requires a non-blank reason"
        }
        container.register(
            AsyncFunctionDefinition(
                name = name,
                argumentsCount = 1,
                responsePolicy = AsyncResponsePolicy(
                    timing = AsyncResponseTiming.BEFORE_ACTION,
                    reason = reason,
                ),
                paramsClass = Params::class.java,
                body = body,
            ),
        )
    }

    fun Events(vararg names: String) {
        container.register(EventsDefinition(names.toList()))
    }

    fun OnStartObserving(body: () -> Unit) {
        container.register(EventObservingDefinition(EventObservingType.START_OBSERVING, null, body))
    }

    fun OnStartObserving(event: String, body: () -> Unit) {
        container.register(EventObservingDefinition(EventObservingType.START_OBSERVING, event, body))
    }

    fun OnStopObserving(body: () -> Unit) {
        container.register(EventObservingDefinition(EventObservingType.STOP_OBSERVING, null, body))
    }

    fun OnStopObserving(event: String, body: () -> Unit) {
        container.register(EventObservingDefinition(EventObservingType.STOP_OBSERVING, event, body))
    }

    fun OnCreate(body: () -> Unit) {
        container.register(LifecycleDefinition(LifecycleType.CREATE, body))
    }

    fun OnDestroy(body: () -> Unit) {
        container.register(LifecycleDefinition(LifecycleType.DESTROY, body))
    }

    fun OnAppEntersForeground(body: () -> Unit) {
        container.register(LifecycleDefinition(LifecycleType.APP_ENTERS_FOREGROUND, body))
    }

    fun OnAppEntersBackground(body: () -> Unit) {
        container.register(LifecycleDefinition(LifecycleType.APP_ENTERS_BACKGROUND, body))
    }

    fun build(): ServiceDefinition = container
}

fun serviceDefinition(block: ServiceDefinitionBuilder.() -> Unit): ServiceDefinition {
    return ServiceDefinitionBuilder().apply(block).build()
}

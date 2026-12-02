package com.nativerpc.dsl

import kotlinx.serialization.KSerializer

@DslMarker
annotation class NativeRPCDsl

@NativeRPCDsl
class ServiceDefinitionBuilder {
    
    @PublishedApi
    internal val container = ServiceDefinitionContainer()

    fun Constant(name: String, valueProvider: () -> Any?) {
        container.register(ConstantDefinition(name, valueProvider))
    }

    inline fun <reified R : Any> Function(name: String, noinline body: () -> R) {
        Function<R>(name, null, null, body)
    }

    inline fun <reified R : Any> Function(
        name: String,
        binaryParamsCodec: NativeRPCBinaryCodec<Unit>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: () -> R
    ) {
        container.register(SyncFunctionDefinition(
            name = name,
            argumentsCount = 0,
            paramsClass = Unit::class.java,
            body = { _ -> body() }
        ).also {
            it.binaryParamsCodec = binaryParamsCodec
            it.binaryResultCodec = binaryResultCodec
        })
    }

    inline fun <reified Params : Any, reified R : Any> Function(
        name: String,
        noinline body: (Params) -> R
    ) {
        Function<Params, R>(name, null, null, body)
    }

    inline fun <reified Params : Any, reified R : Any> Function(
        name: String,
        binaryParamsCodec: NativeRPCBinaryCodec<Params>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: (Params) -> R
    ) {
        container.register(SyncFunctionDefinition(
            name = name,
            argumentsCount = 1,
            paramsClass = Params::class.java,
            body = body
        ).also {
            it.binaryParamsCodec = binaryParamsCodec
            it.binaryResultCodec = binaryResultCodec
        })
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
            body = { _ -> body() }
        ).also {
            it.binaryParamsCodec = binaryParamsCodec
            it.binaryResultCodec = binaryResultCodec
        })
    }

    inline fun <reified Params : Any, reified R : Any> AsyncFunction(
        name: String,
        noinline body: suspend (Params) -> R
    ) {
        AsyncFunction<Params, R>(name, null, null, body)
    }

    inline fun <reified Params : Any, reified R : Any> AsyncFunction(
        name: String,
        binaryParamsCodec: NativeRPCBinaryCodec<Params>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: suspend (Params) -> R
    ) {
        container.register(AsyncFunctionDefinition(
            name = name,
            argumentsCount = 1,
            responsePolicy = AsyncResponsePolicy.AFTER_ACTION,
            paramsClass = Params::class.java,
            body = body
        ).also {
            it.binaryParamsCodec = binaryParamsCodec
            it.binaryResultCodec = binaryResultCodec
        })
    }

    // 显式 serializer 的类型化路径；原有重载保留 Gson 兼容行为。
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
        container.register(SyncFunctionDefinition(
            name = name,
            argumentsCount = 0,
            paramsClass = Unit::class.java,
            paramsSerializer = null,
            resultSerializer = resultSerializer,
            body = { _ -> body() }
        ).also {
            it.binaryParamsCodec = binaryParamsCodec
            it.binaryResultCodec = binaryResultCodec
        })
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
        container.register(SyncFunctionDefinition(
            name = name,
            argumentsCount = 1,
            paramsClass = Params::class.java,
            paramsSerializer = paramsSerializer,
            resultSerializer = resultSerializer,
            body = body
        ).also {
            it.binaryParamsCodec = binaryParamsCodec
            it.binaryResultCodec = binaryResultCodec
        })
    }

    inline fun <reified R : Any> CallerFunction(name: String, resultSerializer: KSerializer<R>, noinline body: () -> R) {
        CallerFunction<R>(name, resultSerializer, null, null, body)
    }

    inline fun <reified R : Any> CallerFunction(
        name: String,
        resultSerializer: KSerializer<R>,
        binaryParamsCodec: NativeRPCBinaryCodec<Unit>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: () -> R
    ) {
        container.register(SyncFunctionDefinition(
            name = name,
            argumentsCount = 0,
            paramsClass = Unit::class.java,
            paramsSerializer = null,
            resultSerializer = resultSerializer,
            body = { _ -> body() }
        ).also {
            it.allowsCallerSync = true
            it.binaryParamsCodec = binaryParamsCodec
            it.binaryResultCodec = binaryResultCodec
        })
    }

    inline fun <reified Params : Any, reified R : Any> CallerFunction(
        name: String,
        paramsSerializer: KSerializer<Params>,
        resultSerializer: KSerializer<R>,
        noinline body: (Params) -> R
    ) {
        CallerFunction<Params, R>(name, paramsSerializer, resultSerializer, null, null, body)
    }

    inline fun <reified Params : Any, reified R : Any> CallerFunction(
        name: String,
        paramsSerializer: KSerializer<Params>,
        resultSerializer: KSerializer<R>,
        binaryParamsCodec: NativeRPCBinaryCodec<Params>? = null,
        binaryResultCodec: NativeRPCBinaryCodec<R>? = null,
        noinline body: (Params) -> R
    ) {
        container.register(SyncFunctionDefinition(
            name = name,
            argumentsCount = 1,
            paramsClass = Params::class.java,
            paramsSerializer = paramsSerializer,
            resultSerializer = resultSerializer,
            body = body
        ).also {
            it.allowsCallerSync = true
            it.binaryParamsCodec = binaryParamsCodec
            it.binaryResultCodec = binaryResultCodec
        })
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
            it.binaryParamsCodec = binaryParamsCodec
            it.binaryResultCodec = binaryResultCodec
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
            it.binaryParamsCodec = binaryParamsCodec
            it.binaryResultCodec = binaryResultCodec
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

    fun build(): ServiceDefinitionContainer = container
}

fun serviceDefinition(block: ServiceDefinitionBuilder.() -> Unit): ServiceDefinitionContainer {
    return ServiceDefinitionBuilder().apply(block).build()
}

package com.nativerpc.react

import com.facebook.react.bridge.*
import com.facebook.react.uimanager.UIManagerHelper
import com.nativerpc.connection.NativeRPCJSRuntime
import com.nativerpc.core.NativeRPCConnectionType

import com.facebook.proguard.annotations.DoNotStrip
import com.facebook.react.turbomodule.core.interfaces.BindingsInstallerHolder
import com.facebook.react.turbomodule.core.interfaces.TurboModuleWithJSIBindings
import com.nativerpc.connection.NativeRPCFFIRuntime

@DoNotStrip
internal class BinaryNativeRPCModule(context: ReactApplicationContext) :
    NativeRPCModule(context), TurboModuleWithJSIBindings {
    init {
        check(NativeRPCFFIRuntime.ensureLoaded()) { "NativeRPC FFI library unavailable" }
        System.loadLibrary("nativerpc_rn")
    }

    @DoNotStrip external override fun getBindingsInstaller(): BindingsInstallerHolder
}

open class NativeRPCModule(private val context: ReactApplicationContext) : NativeRPCSpec(context) {
    private val runtime = NativeRPCJSRuntime()
    @Volatile private var invalidated = false

    override fun open(viewTag: Double, syncServices: ReadableArray, promise: Promise) {
        UiThreadUtil.runOnUiThread {
            try {
                check(!invalidated) { "Runtime invalidated" }
                val tag = viewTag.toInt()
                val view = UIManagerHelper.getUIManagerForReactTag(context, tag)?.resolveView(tag)
                    ?: error("The owning React view is unavailable")
                val services = (0 until syncServices.size()).map { requireNotNull(syncServices.getString(it)) }
                val scope = runtime.open(NativeRPCConnectionType.REACT_NATIVE, services, view, context.currentActivity) { id, frame ->
                    if (!invalidated) emitOnFrame(Arguments.createMap().apply {
                        putString("scope", id)
                        putString("frame", frame)
                    })
                }
                promise.resolve(scope)
            } catch (error: Exception) {
                promise.reject("open_failed", error)
            }
        }
    }

    override fun dispatch(scope: String, frame: String, synchronous: Boolean): String =
        runtime.dispatch(scope, frame, synchronous)

    override fun close(scope: String, promise: Promise) {
        UiThreadUtil.runOnUiThread { runtime.close(scope); promise.resolve(null) }
    }

    override fun invalidate() {
        invalidated = true
        UiThreadUtil.runOnUiThread { runtime.closeAll() }
        super.invalidate()
    }
}

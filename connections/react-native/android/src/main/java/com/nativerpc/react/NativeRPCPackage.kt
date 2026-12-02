package com.nativerpc.react

import com.facebook.react.BaseReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider

class NativeRPCPackage : BaseReactPackage() {
    override fun getModule(name: String, reactContext: ReactApplicationContext): NativeModule? =
        when {
            name != NativeRPCSpec.NAME -> null
            BuildConfig.BINARY_SCHEMA -> BinaryNativeRPCModule(reactContext)
            else -> NativeRPCModule(reactContext)
        }

    override fun getReactModuleInfoProvider() = ReactModuleInfoProvider {
        mapOf(NativeRPCSpec.NAME to ReactModuleInfo(
            NativeRPCSpec.NAME, NativeRPCModule::class.java.name, false, false, false, true
        ))
    }
}

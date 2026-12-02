package com.nativerpc.react

import com.facebook.react.BaseReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider

class NativeRPCPackage : BaseReactPackage() {
    override fun getModule(name: String, context: ReactApplicationContext): NativeModule? =
        if (name == NativeRPCSpec.NAME) NativeRPCModule(context) else null

    override fun getReactModuleInfoProvider() = ReactModuleInfoProvider {
        mapOf(NativeRPCSpec.NAME to ReactModuleInfo(
            NativeRPCSpec.NAME, NativeRPCModule::class.java.name, false, false, false, true
        ))
    }
}

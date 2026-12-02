package com.nativerpc.core

import android.content.Context

/** 接入层提供连接宿主能力，业务 service 不感知 transport。 */
interface NativeRPCHost {
    val hostContext: Context?
    suspend fun requestPermissions(permissions: Array<String>): Map<String, Boolean>
    fun reportError(message: String) = Unit
}

object NativeRPCContextKeys {
    const val HOST = "nativeRpc.host"
    const val ACTIVITY_RESULT_REGISTRY = "nativeRpc.activityResultRegistry"
}

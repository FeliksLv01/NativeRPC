package com.nativerpc.flutter

import android.content.pm.PackageManager
import android.os.Build
import com.nativerpc.core.NativeRPCError
import com.nativerpc.core.NativeRPCHost
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.PluginRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Per-engine host and runtime permission adapter; cancels pending waits on Activity detach.
 */
internal class FlutterRPCHost : NativeRPCHost, PluginRegistry.RequestPermissionsResultListener {
    val activityResults = FlutterRPCActivityResults()
    private var binding: ActivityPluginBinding? = null
    private val mutex = Mutex()
    private var pending: Pending? = null
    override val hostContext get() = binding?.activity

    private data class Pending(
        val code: Int,
        val permissions: List<String>,
        val result: CompletableDeferred<Map<String, Boolean>>,
    )

    fun attach(binding: ActivityPluginBinding) {
        detach()
        this.binding = binding
        binding.addRequestPermissionsResultListener(this)
        activityResults.attach(binding)
    }

    fun detach() {
        activityResults.detach()
        binding?.removeRequestPermissionsResultListener(this)
        binding = null
        pending?.result?.completeExceptionally(NativeRPCError.internalError("Permission host is detached"))
        pending = null
    }

    override suspend fun requestPermissions(permissions: Array<String>): Map<String, Boolean> =
        withContext(Dispatchers.Main.immediate) {
            mutex.withLock {
                val activity = binding?.activity
                    ?: throw NativeRPCError.internalError("Permission host is detached")
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                    return@withLock permissions.associateWith { true }
                }
                val missing = permissions.filter {
                    activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
                }
                if (missing.isEmpty()) {
                    return@withLock permissions.associateWith { true }
                }
                val request = Pending(
                    requestCodes.incrementAndGet() and 0xffff,
                    missing,
                    CompletableDeferred(),
                )
                pending = request
                try {
                    activity.requestPermissions(missing.toTypedArray(), request.code)
                    val granted = request.result.await()
                    permissions.associateWith { if (it in missing) granted[it] == true else true }
                } finally {
                    if (pending === request) pending = null
                }
            }
        }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ): Boolean {
        val request = pending?.takeIf { it.code == requestCode } ?: return false
        val granted = permissions.mapIndexed { index, permission ->
            permission to (grantResults.getOrNull(index) == PackageManager.PERMISSION_GRANTED)
        }.toMap()
        request.result.complete(request.permissions.associateWith { granted[it] == true })
        return true
    }

    private companion object {
        val requestCodes = AtomicInteger(0x4e00)
    }
}

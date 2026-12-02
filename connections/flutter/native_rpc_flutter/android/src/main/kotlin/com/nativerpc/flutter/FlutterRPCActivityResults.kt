package com.nativerpc.flutter

import android.app.Activity
import android.content.Intent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import com.nativerpc.core.NativeRPCError
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.PluginRegistry

/**
 * Exposes an ActivityResultRegistry backed by Flutter's ActivityPluginBinding,
 * without requiring the host Activity to subclass ComponentActivity.
 */
internal class FlutterRPCActivityResults : PluginRegistry.ActivityResultListener {
    private var binding: ActivityPluginBinding? = null
    private val launchedCodes = mutableSetOf<Int>()

    val registry = object : ActivityResultRegistry() {
        @Suppress("DEPRECATION")
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            val activity = binding?.activity
                ?: throw NativeRPCError.operationFailed("activity result host unavailable")
            val intent = contract.createIntent(activity, input)
            require(contract is ActivityResultContracts.StartActivityForResult) {
                "Unsupported Flutter activity result contract"
            }
            launchedCodes.add(requestCode)
            try {
                activity.startActivityForResult(intent, requestCode, options?.toBundle())
            } catch (error: Exception) {
                launchedCodes.remove(requestCode)
                throw error
            }
        }
    }

    fun attach(binding: ActivityPluginBinding) {
        detach()
        this.binding = binding
        binding.addActivityResultListener(this)
    }

    fun detach() {
        binding?.removeActivityResultListener(this)
        binding = null
        val codes = launchedCodes.toList()
        launchedCodes.clear()
        codes.forEach { registry.dispatchResult(it, Activity.RESULT_CANCELED, null) }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (!launchedCodes.remove(requestCode)) return false
        return registry.dispatchResult(requestCode, resultCode, data)
    }
}

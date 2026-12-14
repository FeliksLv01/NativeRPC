package com.nativerpc.flutter

import android.app.Activity
import android.os.Handler
import android.os.Looper
import com.nativerpc.connection.NativeRPCFFIRuntime
import com.nativerpc.connection.CallbackConnection
import com.nativerpc.core.NativeRPCStubDelegate
import com.nativerpc.core.NativeRPCError
import com.nativerpc.core.NativeRPCConnectionType
import com.nativerpc.core.NativeRPCContextKeys
import com.nativerpc.core.NativeRPCHost
import com.nativerpc.core.NativeRPCPostResponseAction
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.BasicMessageChannel
import io.flutter.plugin.common.StringCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Installs an isolated NativeRPC connection per Flutter Engine and tracks the attached Activity.
 */
class NativeRPCFlutterPlugin : FlutterPlugin, ActivityAware {
    companion object {
        const val CHANNEL_NAME = "native_rpc"
    }

    private var channel: BasicMessageChannel<String>? = null
    private var connection: FlutterRPCConnection? = null
    private var activity: Activity? = null
    private val host = FlutterRPCHost()

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        NativeRPCFFIRuntime.ensureLoaded()
        val transport = BasicMessageChannel(binding.binaryMessenger, CHANNEL_NAME, StringCodec.INSTANCE)
        channel = transport
        transport.setMessageHandler { data, reply ->
            val jsonObject = data?.let {
                runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull()
            }
            val control = jsonObject?.get("control")?.jsonPrimitive?.contentOrNull.orEmpty()
            when (control) {
                "reset" -> {
                    val scope = jsonObject?.get("ffiScope")?.jsonPrimitive?.contentOrNull
                    if (scope != null && connection?.ffiScope == scope && connection?.isActive == true) {
                        reply.reply("ready")
                        return@setMessageHandler
                    }
                    connection?.close()
                    connection = try {
                        FlutterRPCConnection(transport, scope).also { it.updateActivity(activity, host) }
                    } catch (_: NativeRPCError) {
                        null
                    }
                    reply.reply(if (connection != null) "ready" else "invalid")
                }
                "close" -> {
                    connection?.close()
                    connection = null
                    reply.reply("closed")
                }
                else -> {
                    val active = connection
                    if (data == null || active == null || !active.isActive) {
                        reply.reply("closed")
                    } else if (jsonObject != null) {
                        active.native.handleReceivedJsonObject(jsonObject)
                        reply.reply("accepted")
                    } else {
                        active.native.handleReceivedData(data)
                        reply.reply("accepted")
                    }
                }
            }
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel?.send("{\"control\":\"closed\"}")
        channel?.setMessageHandler(null)
        connection?.close()
        connection = null
        channel = null
        activity = null
        host.detach()
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        host.attach(binding)
        updateActivity(binding.activity)
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        host.attach(binding)
        updateActivity(binding.activity)
    }

    override fun onDetachedFromActivityForConfigChanges() {
        host.detach()
        updateActivity(null)
    }

    override fun onDetachedFromActivity() {
        host.detach()
        updateActivity(null)
    }

    private fun updateActivity(hostActivity: Activity?) {
        activity = hostActivity
        connection?.updateActivity(hostActivity, this.host)
    }
}

/**
 * Transports JSON-RPC messages over the Flutter String BasicMessageChannel while
 * delegating routing and service lifecycle to NativeRPC core.
 */
internal class FlutterRPCConnection(
    private val channel: BasicMessageChannel<String>,
    val ffiScope: String? = null,
) : NativeRPCStubDelegate {
    private val mainHandler = Handler(Looper.getMainLooper())
    val native = if (ffiScope != null) {
        NativeRPCFFIRuntime.bindFlutter(ffiScope, this)
    } else {
        CallbackConnection(NativeRPCConnectionType.FLUTTER) {}.also { it.stub.delegate = this }
    }
    val isActive get() = native.isActive
    private val context get() = native.context

    fun close() {
        if (ffiScope != null) NativeRPCFFIRuntime.close(ffiScope) else native.close()
    }

    fun updateActivity(activity: Activity?, host: NativeRPCHost? = null) {
        context.set(NativeRPCContextKeys.HOST, host)
        context.set(
            NativeRPCContextKeys.ACTIVITY_RESULT_REGISTRY,
            (host as? FlutterRPCHost)?.activityResults?.registry,
        )
        native.updateHost(activity?.window?.decorView, activity)
    }

    override fun sendMessage(data: String, postResponseAction: NativeRPCPostResponseAction?) {
        if (!isActive) {
            postResponseAction?.discard()
            return
        }
        val task = Runnable {
            if (!isActive) {
                postResponseAction?.discard()
                return@Runnable
            }
            try {
                channel.send(data)
            } catch (error: Throwable) {
                postResponseAction?.discard()
                throw error
            }
            postResponseAction?.executeOnce()?.let { error ->
                io.flutter.Log.e("NativeRPCFlutter", "Post-response action failed", error)
            }
        }
        if (Looper.myLooper() == mainHandler.looper) {
            task.run()
        } else if (!mainHandler.post(task)) {
            postResponseAction?.discard()
        }
    }
}

// WebViewNativeRPCBridge.kt
// NativeRPC
//
// Android WebView bridge that connects JavaScript to NativeRPC
// Uses NativeRPCServiceCenter and NativeRPCConnection directly.

package com.nativerpc.webview

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import com.nativerpc.connection.NativeRPCConnection
import com.nativerpc.core.NativeRPCConnectionType
import com.nativerpc.core.NativeRPCContext
import com.nativerpc.core.NativeRPCPostResponseAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * A bridge that connects JavaScript in an Android WebView to NativeRPC.
 *
 * Uses the NativeRPCServiceCenter architecture:
 * - Services are registered at app startup (manually or via KSP `@RPCServiceRegister`)
 * - Each bridge creates its own connection with per-connection service instances
 * - When the bridge is detached, service instances are destroyed
 *
 * ## JavaScript Protocol
 *
 * - Web -> Native: `window.<interfaceName>.postMessage(jsonString)` (default `"NativeRPC"`)
 * - Native -> Web: `window.__nativeRPCCallbacks?.onMessage?.(jsonString)`
 * - Readiness event: `window.__nativeRPCBridgeReady = true` + `nativeRPCBridgeReady` DOM event
 * - Iframe routing: tracks `frameId` from requests and injects it into responses
 */
class WebViewNativeRPCBridge(
    webView: WebView,
    private val interfaceName: String = "NativeRPC",
    private val activity: Activity? = null,
    private val delegateWebViewClient: WebViewClient? = null,
    private val attachWebViewClient: Boolean = true
) {
    private val webViewRef: WeakReference<WebView> = WeakReference(webView)
    private var connection: WebViewConnection? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Debug logging enabled */
    var debugEnabled: Boolean = false

    /** The connection context, available while attached */
    val context: NativeRPCContext?
        get() = connection?.context

    private inner class NativeRPCInterface {
        @JavascriptInterface
        fun postMessage(message: String): String {
            log("Received from JS: $message")
            connection?.handleReceivedString(message)
            return ""
        }

        @JavascriptInterface
        fun ping(): String {
            return "pong"
        }
    }

    /**
     * Attach the bridge to the WebView.
     * Call this before loading content in the WebView.
     */
    fun attach() {
        val webView = webViewRef.get() ?: return
        if (connection?.isActive == true) return

        webView.addJavascriptInterface(NativeRPCInterface(), interfaceName)

        val conn = WebViewConnection(
            webView = webView,
            activity = activity,
            debugEnabled = debugEnabled
        )
        this.connection = conn

        if (attachWebViewClient) {
            setupWebViewClient(webView)
        }

        log("Bridge attached with interface '$interfaceName'")
    }

    /**
     * Update the host Activity associated with this WebView connection.
     */
    fun updateHost(activity: Activity?) {
        connection?.updateHost(rootView = webViewRef.get(), activity = activity)
    }

    private fun setupWebViewClient(webView: WebView) {
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                delegateWebViewClient?.onPageStarted(view, url, favicon)
                view?.let { dispatchBridgeReadyEvent(it) }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                delegateWebViewClient?.onPageFinished(view, url)
                view?.let { dispatchBridgeReadyEvent(it) }
            }
        }
    }

    /**
     * Dispatch the bridge ready event to JavaScript.
     */
    fun dispatchBridgeReadyEvent(webView: WebView? = null) {
        val view = webView ?: webViewRef.get() ?: return

        val script = """
            (function() {
                if (window.__nativeRPCBridgeReady) return;
                window.__nativeRPCBridgeReady = true;
                window.dispatchEvent(new Event('nativeRPCBridgeReady'));
            })();
        """.trimIndent()

        mainHandler.post {
            view.evaluateJavascript(script) { _ ->
                log("Bridge ready event dispatched")
            }
        }
    }

    /**
     * Detach the bridge from the WebView and destroy all per-connection service instances.
     */
    fun detach() {
        val webView = webViewRef.get()
        webView?.removeJavascriptInterface(interfaceName)
        connection?.close()
        connection = null
        log("Bridge detached")
    }

    private fun log(message: String) {
        if (debugEnabled) {
            println("[NativeRPC WebView] $message")
        }
    }
}

/**
 * Internal connection implementation for Android WebView.
 */
internal class WebViewConnection(
    webView: WebView,
    activity: Activity? = null,
    private val debugEnabled: Boolean = false
) : NativeRPCConnection(
    connectionType = NativeRPCConnectionType.WEB_VIEW,
    rootView = webView,
    activity = activity
) {
    private val webViewRef: WeakReference<WebView> = WeakReference(webView)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingFrameIds = ConcurrentHashMap<String, String>()

    override fun send(data: String) {
        sendMessage(data, postResponseAction = null)
    }

    override fun sendMessage(
        data: String,
        postResponseAction: NativeRPCPostResponseAction?
    ) {
        if (!isActive) {
            postResponseAction?.discard()
            return
        }

        val webView = webViewRef.get()
        if (webView == null) {
            postResponseAction?.discard()
            return
        }

        val dataWithFrameId = injectFrameIdIntoResponse(data)
        val escapedJson = escapeForJavaScript(dataWithFrameId)
        val script = "window.__nativeRPCCallbacks?.onMessage?.('$escapedJson');"

        log("Sending to JS: $dataWithFrameId")

        val posted = mainHandler.post {
            if (!isActive) {
                postResponseAction?.discard()
                return@post
            }
            val currentView = webViewRef.get()
            if (currentView == null) {
                postResponseAction?.discard()
                return@post
            }
            currentView.evaluateJavascript(script) { result ->
                if (result != null && result != "null") {
                    log("JS eval result: $result")
                }
                if (isActive) {
                    postResponseAction?.executeOnce()
                } else {
                    postResponseAction?.discard()
                }
            }
        }
        if (!posted) {
            postResponseAction?.discard()
        }
    }

    private fun injectFrameIdIntoResponse(data: String): String {
        if (pendingFrameIds.isEmpty()) return data
        return try {
            val json = JSONObject(data)
            if (json.has("id") && !json.has("method")) {
                val requestId = json.getString("id")
                val frameId = pendingFrameIds.remove(requestId)
                if (frameId != null) {
                    json.put("frameId", frameId)
                    json.toString()
                } else {
                    data
                }
            } else {
                data
            }
        } catch (_: Exception) {
            data
        }
    }

    fun handleReceivedString(string: String) {
        if (!isActive) return

        val jsonObject = runCatching { Json.parseToJsonElement(string).jsonObject }.getOrNull()
        if (jsonObject != null) {
            val requestId = jsonObject["id"]?.jsonPrimitive?.contentOrNull
            val frameId = jsonObject["frameId"]?.jsonPrimitive?.contentOrNull
            if (requestId != null && frameId != null) {
                pendingFrameIds[requestId] = frameId
                log("Stored frameId '$frameId' for request '$requestId'")
            }
            handleReceivedJsonObject(jsonObject)
        } else {
            // Fall back so stub returns standard parse error response
            handleReceivedData(string)
        }
    }

    override fun close() {
        pendingFrameIds.clear()
        super.close()
    }

    private fun escapeForJavaScript(string: String): String {
        return string
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
    }

    private fun log(message: String) {
        if (debugEnabled) {
            println("[NativeRPC WebView] $message")
        }
    }
}

/**
 * Convenience extension to create and attach a NativeRPC bridge for a WebView.
 */
fun WebView.createNativeRPCBridge(
    interfaceName: String = "NativeRPC",
    activity: Activity? = null,
    delegateWebViewClient: WebViewClient? = null,
    attachWebViewClient: Boolean = true
): WebViewNativeRPCBridge {
    val bridge = WebViewNativeRPCBridge(
        webView = this,
        interfaceName = interfaceName,
        activity = activity,
        delegateWebViewClient = delegateWebViewClient,
        attachWebViewClient = attachWebViewClient
    )
    bridge.attach()
    return bridge
}

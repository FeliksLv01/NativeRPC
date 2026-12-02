package com.nativerpc.core

import android.app.Activity
import android.view.View
import java.lang.ref.WeakReference
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

enum class NativeRPCConnectionType(val value: String) {
    FLUTTER("flutter"),
    WEB_VIEW("webView"),
    WEB_SOCKET("webSocket"),
    REACT_NATIVE("reactNative"),
    CUSTOM("custom")
}

/** Connection-scoped state shared by services on the same transport. */
class NativeRPCContext(
    val connectionType: NativeRPCConnectionType,
    val customConnectionTypeName: String? = null,
    rootView: View? = null,
    activity: Activity? = null
) {
    private var _rootView: WeakReference<View>? = rootView?.let { WeakReference(it) }
    private var _activity: WeakReference<Activity>? = activity?.let { WeakReference(it) }

    val rootView: View? get() = rwLock.read { _rootView?.get() }
    val activity: Activity? get() = rwLock.read { _activity?.get() }

    private val storage = mutableMapOf<String, Any?>()
    private val rwLock = ReentrantReadWriteLock()

    /** 宿主重绑时更新弱引用，保持 connection 与 service 实例。 */
    fun updateHost(rootView: View?, activity: Activity?) {
        rwLock.write {
            _rootView = rootView?.let { WeakReference(it) }
            _activity = activity?.let { WeakReference(it) }
        }
    }

    fun set(key: String, value: Any?) {
        rwLock.write {
            storage[key] = value
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> get(key: String): T? {
        return rwLock.read {
            storage[key] as? T
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> remove(key: String): T? {
        return rwLock.write {
            storage.remove(key) as? T
        }
    }

    fun contains(key: String): Boolean {
        return rwLock.read {
            storage.containsKey(key)
        }
    }

    fun clearStorage() {
        rwLock.write {
            storage.clear()
        }
    }

    val connectionTypeDescription: String
        get() = if (connectionType == NativeRPCConnectionType.CUSTOM && customConnectionTypeName != null) {
            customConnectionTypeName
        } else {
            connectionType.value
        }
}

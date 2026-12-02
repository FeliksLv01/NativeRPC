package com.nativerpc.flutter

import android.Manifest
import android.app.Activity
import android.content.Intent
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.pm.PackageManager
import com.nativerpc.core.NativeRPCError
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.PluginRegistry
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class FlutterRPCHostTest {
    private val dispatcher = StandardTestDispatcher()
    private val host = FlutterRPCHost()
    private val listeners = mutableListOf<PluginRegistry.RequestPermissionsResultListener>()
    private val activityListeners = mutableListOf<PluginRegistry.ActivityResultListener>()
    private lateinit var activity: Activity

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val binding = Proxy.newProxyInstance(ActivityPluginBinding::class.java.classLoader, arrayOf(ActivityPluginBinding::class.java)) { _, method, args ->
            when (method.name) {
                "getActivity" -> activity
                "addRequestPermissionsResultListener" -> { listeners.add(args!![0] as PluginRegistry.RequestPermissionsResultListener); null }
                "removeRequestPermissionsResultListener" -> { listeners.remove(args!![0] as PluginRegistry.RequestPermissionsResultListener); null }
                "addActivityResultListener" -> { activityListeners.add(args!![0] as PluginRegistry.ActivityResultListener); null }
                "removeActivityResultListener" -> { activityListeners.remove(args!![0] as PluginRegistry.ActivityResultListener); null }
                else -> null
            }
        } as ActivityPluginBinding
        host.attach(binding)
    }

    @After fun tearDown() {
        host.detach()
        Dispatchers.resetMain()
    }

    @Test fun permissionResultContainsGrantedAndDeniedValues() = runTest(dispatcher) {
        val permissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val result = async { host.requestPermissions(permissions) }
        runCurrent()
        val request = shadowOf(activity).lastRequestedPermission
        assertTrue(listeners.single().onRequestPermissionsResult(request.requestCode, permissions, intArrayOf(PackageManager.PERMISSION_DENIED, PackageManager.PERMISSION_GRANTED)))
        runCurrent()
        assertEquals(mapOf(permissions[0] to false, permissions[1] to true), result.await())
    }

    @Test fun detachStopsWaitingAndLateResultsAreIgnored() = runTest(dispatcher) {
        var failure: Throwable? = null
        val permissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val result = async { try { host.requestPermissions(permissions) } catch (error: NativeRPCError) { failure = error; emptyMap() } }
        runCurrent()
        val request = shadowOf(activity).lastRequestedPermission
        host.detach()
        runCurrent()
        result.await()
        assertTrue(failure is NativeRPCError)
        assertNull(host.hostContext)
        assertTrue(listeners.isEmpty())
        assertFalse(host.onRequestPermissionsResult(request.requestCode, permissions, intArrayOf(PackageManager.PERMISSION_GRANTED)))
    }

    @Test fun concurrentRequestsAreSerializedAndUseDifferentCodes() = runTest(dispatcher) {
        val permissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val first = async { host.requestPermissions(permissions) }
        val second = async { host.requestPermissions(permissions) }
        runCurrent()
        val firstCode = shadowOf(activity).lastRequestedPermission.requestCode
        host.onRequestPermissionsResult(firstCode, permissions, intArrayOf(PackageManager.PERMISSION_DENIED))
        runCurrent()
        val secondCode = shadowOf(activity).lastRequestedPermission.requestCode
        assertNotEquals(firstCode, secondCode)
        host.onRequestPermissionsResult(secondCode, permissions, intArrayOf(PackageManager.PERMISSION_GRANTED))
        runCurrent()
        assertEquals(false, first.await()[permissions[0]])
        assertEquals(true, second.await()[permissions[0]])
    }

    @Test fun plainActivityCanLaunchPickerAndReceiveResult() {
        var received: ActivityResult? = null
        val launcher = host.activityResults.registry.register("picker", ActivityResultContracts.StartActivityForResult()) { received = it }
        launcher.launch(Intent("test.media.pick"))
        val request = shadowOf(activity).nextStartedActivityForResult
        assertEquals("test.media.pick", request.intent.action)
        assertFalse(activityListeners.single().onActivityResult(request.requestCode + 1, Activity.RESULT_OK, null))
        val data = Intent().putExtra("selected", "image")
        assertTrue(activityListeners.single().onActivityResult(request.requestCode, Activity.RESULT_OK, data))
        assertEquals(Activity.RESULT_OK, received?.resultCode)
        assertEquals("image", received?.data?.getStringExtra("selected"))
        launcher.unregister()
    }

    @Test fun detachCancelsPickerAndIgnoresLateResult() {
        var received: ActivityResult? = null
        val launcher = host.activityResults.registry.register("picker", ActivityResultContracts.StartActivityForResult()) { received = it }
        launcher.launch(Intent("test.media.pick"))
        val request = shadowOf(activity).nextStartedActivityForResult
        host.detach()
        assertEquals(Activity.RESULT_CANCELED, received?.resultCode)
        assertTrue(activityListeners.isEmpty())
        assertFalse(host.activityResults.onActivityResult(request.requestCode, Activity.RESULT_OK, Intent()))
        assertEquals(Activity.RESULT_CANCELED, received?.resultCode)
        launcher.unregister()
    }
}

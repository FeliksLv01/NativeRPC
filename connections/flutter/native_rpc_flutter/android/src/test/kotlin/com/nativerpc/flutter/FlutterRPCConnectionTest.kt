package com.nativerpc.flutter

import android.os.Looper
import com.nativerpc.core.NativeRPCPostResponseAction
import io.flutter.plugin.common.BasicMessageChannel
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.StringCodec
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class FlutterRPCConnectionTest {
    @Test
    fun backgroundResponseIsSentBeforeActionClosesConnection() {
        val messages = mutableListOf<String>()
        val messenger = RecordingMessenger { messages += "sent" }
        val connection = connection(messenger)
        val action = NativeRPCPostResponseAction {
            messages += "action"
            connection.close()
        }
        runBlocking { withContext(Dispatchers.Default) { connection.sendMessage("ok", action) } }
        assertTrue(messages.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("sent", "action"), messages)
        assertFalse(connection.isActive)
    }

    @Test
    fun closingBeforeQueuedSendDiscardsResponseAndAction() {
        var sent = false
        var acted = false
        val connection = connection(RecordingMessenger { sent = true })
        val action = NativeRPCPostResponseAction { acted = true }
        runBlocking { withContext(Dispatchers.Default) { connection.sendMessage("ok", action) } }
        connection.close()
        shadowOf(Looper.getMainLooper()).idle()
        action.executeOnce()
        assertFalse(sent)
        assertFalse(acted)
    }

    @Test
    fun mainThreadResponsePrecedesActionAndActionRunsOnlyOnce() {
        val messages = mutableListOf<String>()
        val connection = connection(RecordingMessenger { messages += "sent" })
        val action = NativeRPCPostResponseAction { messages += "action" }
        connection.sendMessage("ok", action)
        action.executeOnce()
        assertEquals(listOf("sent", "action"), messages)
        connection.close()
    }

    @Test
    fun failedSendDiscardsAction() {
        var acted = false
        val connection = connection(RecordingMessenger { throw IllegalStateException("transport failed") })
        val action = NativeRPCPostResponseAction { acted = true }
        assertThrows(IllegalStateException::class.java) { connection.sendMessage("ok", action) }
        action.executeOnce()
        assertFalse(acted)
        connection.close()
    }

    private fun connection(messenger: BinaryMessenger) = FlutterRPCConnection(
        BasicMessageChannel(messenger, "native_rpc", StringCodec.INSTANCE),
    )

    private class RecordingMessenger(private val onSend: () -> Unit) : BinaryMessenger {
        override fun send(channel: String, message: ByteBuffer?) { onSend() }
        override fun send(channel: String, message: ByteBuffer?, callback: BinaryMessenger.BinaryReply?) { onSend() }
        override fun setMessageHandler(channel: String, handler: BinaryMessenger.BinaryMessageHandler?) = Unit
    }
}

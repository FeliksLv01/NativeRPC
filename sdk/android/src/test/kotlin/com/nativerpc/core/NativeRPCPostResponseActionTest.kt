package com.nativerpc.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NativeRPCPostResponseActionTest {
    @Test
    fun `action executes at most once`() {
        var executionCount = 0
        val action = NativeRPCPostResponseAction {
            executionCount += 1
        }

        assertNull(action.executeOnce())
        assertNull(action.executeOnce())

        assertEquals(1, executionCount)
    }

    @Test
    fun `discarded action never executes`() {
        var executionCount = 0
        val action = NativeRPCPostResponseAction {
            executionCount += 1
        }

        action.discard()
        assertNull(action.executeOnce())

        assertEquals(0, executionCount)
    }
}

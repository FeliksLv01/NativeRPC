package com.nativerpc

import com.nativerpc.core.NativeRPCError
import com.nativerpc.core.NativeRPCErrorCode
import com.nativerpc.dsl.NativeRPCBinaryCodec
import com.nativerpc.dsl.NativeRPCBinaryReader
import com.nativerpc.dsl.NativeRPCBinaryWriter
import org.junit.Assert.*
import org.junit.Test

class NativeRPCBinaryCodecTest {
    private fun <T> golden(codec: NativeRPCBinaryCodec<T>, value: T, hex: String) {
        val expected = hex.split(" ").filter(String::isNotEmpty).map { it.toInt(16).toByte() }.toByteArray()
        val writer = NativeRPCBinaryWriter(0)
        codec.encode(value, writer)
        assertArrayEquals(expected, writer.toByteArray())
        val decoded = codec.decode(NativeRPCBinaryReader(expected))
        if (value is ByteArray) assertArrayEquals(value, decoded as ByteArray) else assertEquals(value, decoded)

        for (length in expected.indices) {
            val error = assertThrows(NativeRPCError::class.java) {
                codec.decode(NativeRPCBinaryReader(expected.copyOf(length)))
            }
            assertEquals(NativeRPCErrorCode.INVALID_PARAMS, error.code)
        }
    }

    @Test fun positionalVectors() = with(NativeRPCBinaryCodec) {
        golden(UNIT, Unit, "")
        golden(BOOLEAN, true, "01")
        golden(BOOLEAN, false, "00")
        golden(INT, -2, "fe ff ff ff")
        golden(LONG, 0x0102030405060708L, "08 07 06 05 04 03 02 01")
        golden(DOUBLE, -1.0, "00 00 00 00 00 00 f0 bf")
        golden(STRING, "中文", "06 00 00 00 e4 b8 ad e6 96 87")
        golden(BYTES, byteArrayOf(0, -1), "02 00 00 00 00 ff")
        golden(DOUBLE_LIST, kotlin.collections.listOf(1.0, -0.0), "02 00 00 00 00 00 00 00 00 00 f0 3f 00 00 00 00 00 00 00 80")
        golden(listOf(nullable(INT)), kotlin.collections.listOf(null, 3), "02 00 00 00 00 01 03 00 00 00")
        golden(enumCodec<Boolean>({ if (it) "Y" else "N" }, { when (it) { "Y" -> true; "N" -> false; else -> null } }),
            true, "01 00 00 00 59")
    }

    @Test fun invalidLengthsFailWithoutAllocatingDeclaredSize() {
        for (bad in listOf(byteArrayOf(-1, -1, -1, -1), byteArrayOf(-1, -1, -1, 127))) {
            assertThrows(NativeRPCError::class.java) { NativeRPCBinaryCodec.DOUBLE_LIST.decode(NativeRPCBinaryReader(bad)) }
            assertThrows(NativeRPCError::class.java) { NativeRPCBinaryReader(bad).readBytes() }
        }
    }
}

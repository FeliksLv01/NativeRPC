package com.nativerpc.dsl

import com.nativerpc.core.NativeRPCError
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.reflect.KType
import kotlin.reflect.typeOf

class NativeRPCBinaryReader(bytes: ByteArray) {
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    private fun requireBytes(size: Int): ByteBuffer {
        if (size < 0 || size > buffer.remaining()) {
            throw NativeRPCError.invalidParams("Binary payload truncated at offset ${buffer.position()}")
        }
        return buffer
    }

    fun readBool() = requireBytes(1).get().toInt() != 0
    fun readInt32() = requireBytes(4).int
    fun readInt64() = requireBytes(8).long
    fun readDouble() = requireBytes(8).double
    fun readBytes(): ByteArray {
        val count = readCount()
        requireBytes(count)
        return ByteArray(count).also { buffer.get(it) }
    }

    fun readString() = readBytes().decodeToString()

    fun readDoubleList(): List<Double> {
        val count = readCount()
        if (count > buffer.remaining() / 8) throw NativeRPCError.invalidParams("Binary double list truncated")
        return List(count) { buffer.double }
    }

    internal fun readCount(): Int = readInt32().also {
        if (it < 0) throw NativeRPCError.invalidParams("Negative binary length: $it")
    }
}

class NativeRPCBinaryWriter(initialCapacity: Int = 128) {
    private val bytes = ByteArrayOutputStream(initialCapacity)
    private val scratch = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)

    fun toByteArray(): ByteArray = bytes.toByteArray()
    fun writeBool(value: Boolean) = bytes.write(if (value) 1 else 0)
    fun writeInt32(value: Int) {
        scratch.putInt(0, value)
        bytes.write(scratch.array(), 0, 4)
    }

    fun writeInt64(value: Long) {
        scratch.putLong(0, value)
        bytes.write(scratch.array(), 0, 8)
    }

    fun writeDouble(value: Double) = writeInt64(value.toRawBits())
    fun writeBytes(value: ByteArray) {
        writeInt32(value.size)
        bytes.write(value, 0, value.size)
    }

    fun writeString(value: String) = writeBytes(value.encodeToByteArray())

    fun writeDoubleList(values: List<Double>) {
        writeInt32(values.size)
        values.forEach(::writeDouble)
    }
}

interface NativeRPCBinaryCodec<T> {
    fun decode(reader: NativeRPCBinaryReader): T
    fun encode(value: T, writer: NativeRPCBinaryWriter)

    companion object {
        fun <T> of(read: NativeRPCBinaryReader.() -> T, write: NativeRPCBinaryWriter.(T) -> Unit): NativeRPCBinaryCodec<T> =
            object : NativeRPCBinaryCodec<T> {
                override fun decode(reader: NativeRPCBinaryReader) = reader.read()
                override fun encode(value: T, writer: NativeRPCBinaryWriter) = writer.write(value)
            }

        val UNIT = of({ Unit }, {})
        val BOOLEAN = of(NativeRPCBinaryReader::readBool, NativeRPCBinaryWriter::writeBool)
        val INT = of(NativeRPCBinaryReader::readInt32, NativeRPCBinaryWriter::writeInt32)
        val LONG = of(NativeRPCBinaryReader::readInt64, NativeRPCBinaryWriter::writeInt64)
        val DOUBLE = of(NativeRPCBinaryReader::readDouble, NativeRPCBinaryWriter::writeDouble)
        val STRING = of(NativeRPCBinaryReader::readString, NativeRPCBinaryWriter::writeString)
        val BYTES = of(NativeRPCBinaryReader::readBytes, NativeRPCBinaryWriter::writeBytes)
        val DOUBLE_LIST = of(NativeRPCBinaryReader::readDoubleList, NativeRPCBinaryWriter::writeDoubleList)

        // Match the complete type so List<Int> can never be treated as List<Double>.
        @PublishedApi
        internal val builtins: Map<KType, NativeRPCBinaryCodec<*>> = mapOf(
            typeOf<Unit>() to UNIT,
            typeOf<Boolean>() to BOOLEAN,
            typeOf<Int>() to INT,
            typeOf<Long>() to LONG,
            typeOf<Double>() to DOUBLE,
            typeOf<String>() to STRING,
            typeOf<ByteArray>() to BYTES,
            typeOf<List<Double>>() to DOUBLE_LIST,
        )

        @PublishedApi
        @Suppress("UNCHECKED_CAST")
        internal inline fun <reified T> inferred(): NativeRPCBinaryCodec<T>? =
            builtins[typeOf<T>()] as NativeRPCBinaryCodec<T>?

        fun <T> listOf(elementCodec: NativeRPCBinaryCodec<T>): NativeRPCBinaryCodec<List<T>> = of({
            val count = readCount()
            // Grow after decoding each element so a truncated count cannot trigger a huge allocation.
            buildList { repeat(count) { add(elementCodec.decode(this@of)) } }
        }, { values ->
            writeInt32(values.size)
            values.forEach { elementCodec.encode(it, this) }
        })

        fun <T : Any> nullable(wrappedCodec: NativeRPCBinaryCodec<T>): NativeRPCBinaryCodec<T?> = of({
            if (readBool()) wrappedCodec.decode(this) else null
        }, {
            writeBool(it != null)
            if (it != null) wrappedCodec.encode(it, this)
        })

        fun <T> enumCodec(toWire: (T) -> String, fromWire: (String) -> T?): NativeRPCBinaryCodec<T> = of({
            val raw = readString()
            fromWire(raw) ?: throw NativeRPCError.invalidParams("Unknown enum value: $raw")
        }, { writeString(toWire(it)) })
    }
}

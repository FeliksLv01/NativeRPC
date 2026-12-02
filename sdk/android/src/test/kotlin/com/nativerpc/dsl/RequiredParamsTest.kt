package com.nativerpc.dsl

import com.nativerpc.core.NativeRPCError
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import com.google.gson.annotations.SerializedName
import kotlinx.serialization.serializer
import org.junit.Assert.*
import org.junit.Test

class RequiredParamsTest {
    @Serializable
    data class Coordinates(
        val latitude: Double,
        val longitude: Double,
        val name: String? = null,
    )
    @Serializable
    data class Batch(val points: List<Coordinates>)
    @Serializable
    data class Flag(val enabled: Boolean)

    @Test
    fun missingAndNullCoordinatesFailBeforeBusinessCode() = runBlocking {
        var invoked = false
        val definition = serviceDefinition {
            AsyncFunction<Coordinates, Unit>("open", serializer<Coordinates>(), serializer<Unit>()) { invoked = true }
        }
        for (params in listOf(
            emptyMap(), mapOf("latitude" to 1), mapOf("longitude" to 1),
            mapOf("latitude" to null, "longitude" to 1),
            mapOf("latitude" to 1, "longitude" to null),
        )) {
            try {
                definition.call("open", listOf(params))
                fail("Missing coordinates must fail")
            } catch (error: NativeRPCError) {
                assertTrue(error.message.orEmpty().contains("Failed to decode params"))
            }
        }
        assertFalse(invoked)
        definition.call("open", listOf(mapOf("latitude" to 0, "longitude" to 0)))
        assertTrue(invoked)
    }

    @Test
    fun nestedArraysAndSyncFunctionsUseTheSameValidation() = runBlocking {
        var invoked = false
        val definition = serviceDefinition {
            Function<Batch, Unit>("batch", serializer<Batch>(), serializer<Unit>()) { invoked = true }
            Function<Flag, Boolean>("flag", serializer<Flag>(), serializer<Boolean>()) { it.enabled }
        }
        try {
            definition.call("batch", listOf(mapOf("points" to listOf(mapOf("latitude" to 0)))))
            fail("Nested longitude must be required")
        } catch (error: NativeRPCError) {
            assertTrue(error.message.orEmpty().contains("longitude"))
        }
        assertFalse(invoked)
        assertEquals(false, definition.call("flag", listOf(mapOf("enabled" to false))))
        definition.call("batch", listOf(mapOf("points" to listOf(mapOf("latitude" to 0, "longitude" to 0, "name" to null)))))
        assertTrue(invoked)
    }
    @Serializable
    enum class Status { @SerialName("ready_now") READY }

    @Serializable
    data class Result(val status: Status, val points: List<Coordinates>, val count: Long)

    data class LegacyParams(@SerializedName(value = "value", alternate = ["oldValue"]) val value: Int)
    data class LegacyResult(val text: String)

    @Test
    fun serializedResultsAndEventsPreserveWireNamesAndNestedCollections() = runBlocking {
        val result = Result(Status.READY, listOf(Coordinates(0.0, 1.0)), 9007199254740991L)
        val definition = serviceDefinition {
            AsyncFunction<Result>("async", serializer<Result>()) { result }
            Function<List<Result>>("sync", serializer<List<Result>>()) { listOf(result) }
        }
        val encoded = definition.call("async", emptyList()) as Map<*, *>
        assertEquals("ready_now", encoded["status"])
        assertEquals(result.count, encoded["count"])
        assertEquals(1.0, ((encoded["points"] as List<*>).single() as Map<*, *>)["longitude"])
        assertEquals(listOf(encoded), definition.call("sync", emptyList()))
        assertEquals(encoded, NativeRPCSerialization.encode(result, serializer<Result>()))
    }

    @Test
    fun optionalNullAndUnknownFieldsAreAcceptedButInvalidTypesDoNotFallBack() = runBlocking {
        val definition = serviceDefinition {
            AsyncFunction<Coordinates, Coordinates>("echo", serializer<Coordinates>(), serializer<Coordinates>()) { it }
        }
        val result = definition.call("echo", listOf(mapOf("latitude" to 0, "longitude" to 0, "name" to null, "future" to true))) as Map<*, *>
        assertNull(result["name"])
        for (invalid in listOf(mapOf("latitude" to "invalid", "longitude" to 0), mapOf("latitude" to 0, "longitude" to 0, "name" to false))) {
            try {
                definition.call("echo", listOf(invalid))
                fail("Invalid types must fail without a Gson fallback")
            } catch (error: NativeRPCError) {
                assertEquals(-32602, error.code)
            }
        }
    }

    @Test
    fun legacyAsyncMapPreservesExplicitNullAndNumericValues() = runBlocking {
        val params = mapOf("text" to null, "count" to 1)
        val definition = serviceDefinition {
            AsyncFunction<Map<String, Any?>, Boolean>("inspect") {
                it.containsKey("text") && it["text"] == null && it["count"] == 1
            }
        }
        assertEquals(true, definition.call("inspect", listOf(params)))
    }

    @Test
    fun legacyDslRetainsGsonAliasesMapsAndDtoResults() = runBlocking {
        val definition = serviceDefinition {
            Function<LegacyParams, LegacyResult>("sync") { LegacyResult(it.value.toString()) }
            AsyncFunction<LegacyParams, Int>("async") { it.value }
            AsyncFunction<Map<String, Any?>, String>("map") { it["text"].toString() }
        }
        assertEquals(mapOf("text" to "3"), definition.call("sync", listOf(mapOf("oldValue" to 3))))
        assertEquals(4, definition.call("async", listOf(mapOf("value" to 4))))
        assertEquals("hello", definition.call("map", listOf(mapOf("text" to "hello"))))
        // 未迁移 DTO 保留 Gson 的默认值语义，类型化路径不会影响旧接口。
        assertEquals(0, definition.call("async", listOf(emptyMap<String, Any?>())))
    }

}

package com.nativerpc.event

/** 跨端 connection 发布给 Native 业务的通用事件。 */
data class CrossPlatformEvent(
    val name: String,
    val eventId: String? = null,
    val data: Map<String, Any?>,
) {
    val params: Map<String, Any?>
        get() = data[DATA_PARAMS].asStringKeyedMap()

    companion object {
        const val DATA_PARAMS = "params"
    }
}

fun crossPlatformEventData(params: Map<String, Any?>): Map<String, Any?> = mapOf(
    CrossPlatformEvent.DATA_PARAMS to sanitizeJsonMap(params),
)

private object UnsupportedJsonValue

private fun sanitizeJsonMap(source: Map<String, Any?>): Map<String, Any?> = buildMap {
    source.forEach { (key, value) ->
        val sanitized = sanitizeJsonValue(value)
        if (sanitized !== UnsupportedJsonValue) {
            put(key, sanitized)
        }
    }
}

private fun sanitizeJsonValue(value: Any?): Any? = when (value) {
    null, is String, is Boolean, is Byte, is Short, is Int, is Long -> value
    is Float -> value.takeIf(Float::isFinite) ?: UnsupportedJsonValue
    is Double -> value.takeIf(Double::isFinite) ?: UnsupportedJsonValue
    is Map<*, *> -> sanitizeJsonMap(
        value.entries.mapNotNull { (key, nestedValue) ->
            (key as? String)?.let { it to nestedValue }
        }.toMap(),
    )
    is Iterable<*> -> buildList {
        value.forEach { nestedValue ->
            val sanitized = sanitizeJsonValue(nestedValue)
            if (sanitized !== UnsupportedJsonValue) {
                add(sanitized)
            }
        }
    }
    is Array<*> -> sanitizeJsonValue(value.asIterable())
    else -> UnsupportedJsonValue
}

private fun Any?.asStringKeyedMap(): Map<String, Any?> =
    (this as? Map<*, *>)
        ?.entries
        ?.mapNotNull { (key, value) -> (key as? String)?.let { it to value } }
        ?.toMap()
        .orEmpty()

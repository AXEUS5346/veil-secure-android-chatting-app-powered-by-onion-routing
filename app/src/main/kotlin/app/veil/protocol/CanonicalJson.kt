package app.veil.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.Json

object CanonicalJson {
    val json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
        explicitNulls = true
        isLenient = false
    }

    fun bytes(element: JsonElement): ByteArray = render(element).toByteArray(Charsets.UTF_8)

    fun <T> bytes(value: T, serializer: kotlinx.serialization.KSerializer<T>): ByteArray =
        bytes(json.encodeToJsonElement(serializer, value))

    private fun render(element: JsonElement): String = when (element) {
        is JsonObject -> element.entries.sortedBy { it.key }.joinToString(
            prefix = "{",
            postfix = "}",
            separator = ","
        ) { (key, value) -> "${JsonPrimitive(key)}:${render(value)}" }
        is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") { render(it) }
        is JsonPrimitive -> if (element.isString) JsonPrimitive(element.content).toString() else element.content
        JsonNull -> "null"
    }

    fun parse(value: String): JsonElement = json.parseToJsonElement(value)
}

package app.veil.protocol

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class CanonicalJsonTest {
    @Test
    fun `object keys are sorted recursively`() {
        val value = JsonObject(
            mapOf(
                "z" to JsonPrimitive("last"),
                "a" to JsonObject(mapOf("y" to JsonPrimitive(2), "b" to JsonPrimitive(1)))
            )
        )
        assertEquals("""{"a":{"b":1,"y":2},"z":"last"}""", String(CanonicalJson.bytes(value)))
    }

    @Test
    fun `punctuation inside strings is preserved`() {
        val value = JsonObject(mapOf("a=b" to JsonPrimitive("x:y,{\"z\"}=1")))
        assertEquals("""{"a=b":"x:y,{\"z\"}=1"}""", String(CanonicalJson.bytes(value)))
    }

    @Test
    fun `array order is significant`() {
        val first = JsonObject(mapOf("v" to kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2)))))
        val second = JsonObject(mapOf("v" to kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(2), JsonPrimitive(1)))))
        assertEquals(false, CanonicalJson.bytes(first).contentEquals(CanonicalJson.bytes(second)))
    }
}

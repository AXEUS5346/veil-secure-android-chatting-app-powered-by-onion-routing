package app.veil.protocol

import app.veil.data.MediaRepository
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    @Test
    fun `envelope rejects unsupported types and stale timestamps`() {
        val now = System.currentTimeMillis()
        val valid = envelope(now)
        assertTrue(valid.isValid(now))
        assertFalse(valid.copy(type = "future_unknown").isValid(now))
        assertFalse(valid.copy(timestamp = now - Limits.MAX_CLOCK_SKEW_MILLIS - 1).isValid(now))
        assertFalse(valid.copy(counter = 0).isValid(now))
        assertFalse(valid.copy(scope = "invalid scope").isValid(now))
    }

    @Test
    fun `emoji validation accepts emoji sequences and rejects text`() {
        listOf("😀", "❤️", "👍🏽", "👨‍👩‍👧‍👦").forEach { MediaRepository.validateEmoji(it) }
        listOf("hello", "\n", "").forEach {
            try {
                MediaRepository.validateEmoji(it)
                throw AssertionError("Expected rejection: $it")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    private fun envelope(now: Long) = Envelope(
        type = Envelope.TYPE_PING,
        senderId = Encoding.userId(ByteArray(33) { 5 }),
        messageId = "00000000-0000-0000-0000-000000000001",
        counter = 1,
        scope = "control:test",
        timestamp = now,
        payload = JsonObject(emptyMap())
    )
}

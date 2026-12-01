package app.veil.engine

import app.veil.protocol.Encoding
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupAssociatedDataTest {
    @Test
    fun `group key associated data binds every routing field`() {
        val group = "00000000-0000-0000-0000-000000000001"
        val sender = Encoding.userId(ByteArray(33) { 1 })
        val recipient = Encoding.userId(ByteArray(33) { 2 })
        val baseline = GroupHandler.associatedData(group, 1, sender, recipient)
        assertFalse(baseline.contentEquals(GroupHandler.associatedData(group, 2, sender, recipient)))
        assertFalse(baseline.contentEquals(GroupHandler.associatedData(group, 1, recipient, sender)))
        assertFalse(baseline.contentEquals(GroupHandler.associatedData("00000000-0000-0000-0000-000000000002", 1, sender, recipient)))
        assertTrue(baseline.contentEquals(GroupHandler.associatedData(group, 1, sender, recipient)))
    }
}

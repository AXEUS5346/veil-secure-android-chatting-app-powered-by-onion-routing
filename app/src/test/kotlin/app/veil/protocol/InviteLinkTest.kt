package app.veil.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InviteLinkTest {
    @Test
    fun `link round trips an invite payload`() {
        val invite = """{"version":1,"type":"contact_invite","card":{"displayName":"Ada"}}"""
        assertEquals(invite, InviteLink.fromLink(InviteLink.toLink(invite)))
    }

    @Test
    fun `token is url safe so no percent encoding is needed`() {
        // Multi-byte UTF-8 input forces the encoder through every 6-bit combination, so any
        // standard-base64-only character ('+', '/', '=') would show up here.
        val invite = ByteArray(512) { (it * 197).toByte() }.toString(Charsets.UTF_8)
        val link = InviteLink.toLink(invite)
        val token = link.substringAfter("${InviteLink.QUERY_PARAM}=")
        assertTrue(
            "token must stay inside the base64url alphabet",
            token.all { it.isLetterOrDigit() || it == '-' || it == '_' }
        )
        assertEquals(invite, InviteLink.fromLink(link))
    }

    @Test
    fun `unicode display names survive the round trip`() {
        listOf("Ada Lovelace", "Ünïcödé ✓", "مرحبا", "日本語のなまえ", "🎉 emoji").forEach { name ->
            val invite = """{"displayName":"$name"}"""
            assertEquals(name, InviteLink.fromLink(InviteLink.toLink(invite))?.let {
                Regex("\"displayName\":\"(.*)\"").find(it)!!.groupValues[1]
            })
        }
    }

    @Test
    fun `non veil links are rejected rather than throwing`() {
        listOf(
            "",
            "   ",
            "https://example.com",
            "veil://",
            "veil://invite",
            "veil://invite?data=",
            "veil://invite?other=abc",
            "not-veil://invite?data=abc",
            "veil://other?data=abc",
            "veil://invite?data=!!!not-base64!!!",
            "veil://invite?data=" + "a".repeat(70 * 1024)
        ).forEach { assertNull("expected null for: ${it.take(40)}", InviteLink.fromLink(it)) }
    }

    @Test
    fun `scheme and host matching is case insensitive but the token is not`() {
        val invite = "AbCdEf123"
        val token = InviteLink.toLink(invite).substringAfter("data=")
        // RFC 3986: scheme and host are case-insensitive, the query (and the token inside it) are not.
        assertEquals(invite, InviteLink.fromLink("VEIL://INVITE?data=$token"))
        assertEquals(invite, InviteLink.fromLink("Veil://Invite?data=$token"))
        // Uppercasing the token corrupts base64url, so it must no longer decode to the invite.
        val corrupted = token.uppercase(java.util.Locale.ROOT)
        if (token != corrupted) {
            val decoded = InviteLink.fromLink("veil://invite?data=$corrupted")
            assertTrue(decoded == null || decoded != invite)
        }
    }

    @Test
    fun `trailing fragment and extra parameters are tolerated`() {
        val invite = """{"inviteId":"abc"}"""
        val link = InviteLink.toLink(invite)
        assertEquals(invite, InviteLink.fromLink("$link#comments"))
        assertEquals(invite, InviteLink.fromLink("$link&src=share"))
    }

    @Test
    fun `duplicated data parameter keeps the first value`() {
        val first = InviteLink.toLink("""{"a":1}""").substringAfter("data=")
        val second = InviteLink.toLink("""{"a":2}""").substringAfter("data=")
        val link = "veil://invite?data=$first&data=$second"
        assertEquals("""{"a":1}""", InviteLink.fromLink(link))
    }

    @Test
    fun `surrounding whitespace from paste is stripped`() {
        val invite = """{"type":"contact_invite"}"""
        val link = InviteLink.toLink(invite)
        assertEquals(invite, InviteLink.fromLink("  $link\n"))
    }

    @Test
    fun `realistic invite sized payload stays within the decode limit`() {
        // A Kyber ML-KEM-768 key dominates invite size; approximate a full-size card.
        val kyberLike = "A".repeat(1580)
        val invite = """{"kyberPreKeyPublic":"$kyberLike","identityKey":"${"B".repeat(44)}","signature":"${"C".repeat(88)}"}"""
        val link = InviteLink.toLink(invite)
        assertEquals(invite, InviteLink.fromLink(link))
        assertTrue("token must stay under the 128 KiB decode cap", link.length < Limits.MAX_FRAME_BYTES)
    }

    @Test
    fun `blank invite is rejected`() {
        try {
            InviteLink.toLink("   ")
            throw AssertionError("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }
}

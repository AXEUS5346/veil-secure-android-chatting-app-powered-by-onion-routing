package app.veil.protocol

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Codec for expressing a signed invite as a shareable `veil://` link.
 *
 * A Veil invite carries a full contact card including a Kyber ML-KEM-768 encapsulation key, so the
 * encoded payload is several kilobytes — far beyond what a QR symbol can hold. Sharing a link is
 * therefore the primary pairing transport; the raw text remains available for pasting.
 *
 * The link is `veil://invite?d=<base64url of the deflated canonical JSON invite>`. The invite JSON
 * repeats field names and is mostly base64 text, which deflate shrinks by roughly a quarter; a
 * 24-hour single-use invite drops from ~4.5k to ~3.3k characters, which is what chat apps and
 * mail clients are willing to carry in one line. Base64url is used so the payload needs no
 * percent-encoding and survives copy, paste, and chat apps unmodified.
 *
 * Links produced before compression existed (`?data=<base64url JSON>`) still decode, so invites
 * already handed out keep working.
 *
 * This object performs no cryptographic validation; [app.veil.data.InviteManager.decode] remains
 * the only authority on whether an invite is well-formed, unexpired, and correctly signed.
 */
object InviteLink {
    const val SCHEME = "veil"
    const val HOST = "invite"

    /** Plain JSON payload: produced by older builds, still accepted. */
    const val QUERY_PARAM = "data"

    /** Deflated JSON payload: what new links use. */
    const val PACKED_PARAM = "d"

    /** Ceiling on the encoded token, generous relative to the 32 KiB invite limit. */
    private const val MAX_TOKEN_CHARS = 64 * 1024

    /** Ceiling on an inflated invite, so a crafted link cannot force a huge allocation. */
    private const val MAX_INFLATED_BYTES = 64 * 1024

    private val prefix = "$SCHEME://$HOST"

    /** Matches a link embedded in a longer message, so forwarded text can still be imported. */
    private val embedded = Regex("$SCHEME://$HOST[?][A-Za-z0-9_=&.-]+", RegexOption.IGNORE_CASE)

    fun toLink(encodedInvite: String): String {
        require(encodedInvite.isNotBlank()) { "Invite is empty" }
        val packed = Encoding.base64Url(deflate(encodedInvite.toByteArray(Charsets.UTF_8)))
        return "$prefix?$PACKED_PARAM=$packed"
    }

    /**
     * Returns the encoded invite carried by [link], or null when the string is not a Veil invite
     * link. Structural failures are reported as null rather than thrown so an arbitrary link
     * arriving from another app can never crash the receiver.
     */
    fun fromLink(link: String): String? {
        val value = link.trim()
        // Scheme and host are case-insensitive per RFC 3986, so the prefix is matched case-folded
        // while the token itself is sliced from the original: base64url is case-sensitive.
        if (!value.lowercase(java.util.Locale.ROOT).startsWith(prefix)) return null
        val rest = value.substring(prefix.length)
        if (!rest.startsWith("?")) return null
        val query = rest.substring(1).substringBefore('#')

        var packed: String? = null
        var plain: String? = null
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val key = pair.substringBefore('=', "")
            // Keep the first occurrence so a duplicated parameter cannot silently override it.
            when (key) {
                PACKED_PARAM -> if (packed == null) packed = pair.substringAfter('=', "")
                QUERY_PARAM -> if (plain == null) plain = pair.substringAfter('=', "")
            }
        }

        packed?.takeIf { it.isNotEmpty() }?.let { candidate ->
            if (candidate.length > MAX_TOKEN_CHARS) return null
            return runCatching {
                String(inflate(Encoding.decodeBase64Url(candidate)), Charsets.UTF_8)
            }.getOrNull()?.takeIf { it.isNotBlank() }
        }

        val candidate = plain?.takeIf { it.isNotEmpty() && it.length <= MAX_TOKEN_CHARS } ?: return null
        return runCatching {
            String(Encoding.decodeBase64Url(candidate), Charsets.UTF_8)
        }.getOrNull()
    }

    /**
     * Extracts the invite from [text], which may be the link itself, a link inside a forwarded
     * message, or the raw signed payload. Returns null when no invite can be read.
     */
    fun extract(text: String): String? {
        fromLink(text)?.let { return it }
        val match = embedded.find(text) ?: return null
        return fromLink(match.value)
    }

    private fun deflate(bytes: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream(bytes.size / 2 + 64)
            val buffer = ByteArray(8 * 1024)
            while (!deflater.finished()) {
                val read = deflater.deflate(buffer)
                if (read == 0 && deflater.needsInput()) break
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun inflate(bytes: ByteArray): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(bytes)
            val out = ByteArrayOutputStream(bytes.size * 4)
            val buffer = ByteArray(8 * 1024)
            while (!inflater.finished()) {
                val read = inflater.inflate(buffer)
                if (read == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        throw IllegalArgumentException("Truncated invite payload")
                    }
                }
                out.write(buffer, 0, read)
                if (out.size() > MAX_INFLATED_BYTES) throw IllegalArgumentException("Invite too large")
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }
}

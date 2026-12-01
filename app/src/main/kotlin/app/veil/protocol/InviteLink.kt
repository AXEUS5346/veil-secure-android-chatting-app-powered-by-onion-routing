package app.veil.protocol

/**
 * Codec for expressing a signed invite as a shareable `veil://` link.
 *
 * A Veil invite carries a full contact card including a Kyber ML-KEM-768 encapsulation key, so the
 * encoded payload is several kilobytes — far beyond what a QR symbol can hold. Sharing a link is
 * therefore the primary pairing transport; the raw text remains available for pasting.
 *
 * The link is `veil://invite?data=<base64url of the canonical JSON invite>`. Base64url is used so
 * the payload needs no percent-encoding and survives copy, paste, and chat apps unmodified.
 *
 * This object performs no cryptographic validation; [app.veil.data.InviteManager.decode] remains
 * the only authority on whether an invite is well-formed, unexpired, and correctly signed.
 */
object InviteLink {
    const val SCHEME = "veil"
    const val HOST = "invite"
    const val QUERY_PARAM = "data"

    /** Ceiling on the encoded token, generous relative to the 32 KiB invite limit. */
    private const val MAX_TOKEN_CHARS = 64 * 1024

    private val prefix = "$SCHEME://$HOST"

    fun toLink(encodedInvite: String): String {
        require(encodedInvite.isNotBlank()) { "Invite is empty" }
        val token = Encoding.base64Url(encodedInvite.toByteArray(Charsets.UTF_8))
        return "$prefix?$QUERY_PARAM=$token"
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

        var token: String? = null
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val key = pair.substringBefore('=', "")
            if (key != QUERY_PARAM) continue
            // Keep the first occurrence so a duplicated parameter cannot silently override it.
            if (token == null) token = pair.substringAfter('=', "")
        }

        val candidate = token?.takeIf { it.isNotEmpty() && it.length <= MAX_TOKEN_CHARS } ?: return null
        return runCatching {
            String(Encoding.decodeBase64Url(candidate), Charsets.UTF_8)
        }.getOrNull()
    }
}

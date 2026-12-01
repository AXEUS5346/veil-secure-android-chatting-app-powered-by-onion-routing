package app.veil.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement

object Signing {
    private const val CONTACT_CARD_DOMAIN = "veil-contact-card-v1\u0000"
    private const val ENVELOPE_DOMAIN = "veil-envelope-v1\u0000"
    private const val INVITE_DOMAIN = "veil-invite-v1\u0000"
    private const val GROUP_DOMAIN = "veil-group-v1\u0000"

    fun contactCardBytes(card: ContactCard): ByteArray =
        CONTACT_CARD_DOMAIN.toByteArray() + CanonicalJson.bytes(
            CanonicalJson.json.encodeToJsonElement(ContactCard.serializer(), card.copy(identitySignature = ""))
        )

    fun envelopeBytes(envelope: Envelope): ByteArray =
        ENVELOPE_DOMAIN.toByteArray() + CanonicalJson.bytes(
            CanonicalJson.json.encodeToJsonElement(Envelope.serializer(), envelope.copy(signature = ""))
        )

    fun inviteBytes(invite: SignedInvite): ByteArray =
        INVITE_DOMAIN.toByteArray() + CanonicalJson.bytes(
            CanonicalJson.json.encodeToJsonElement(SignedInvite.serializer(), invite.copy(signature = ""))
        )

    fun groupBytes(message: GroupPlaintext): ByteArray =
        GROUP_DOMAIN.toByteArray() + CanonicalJson.bytes(
            CanonicalJson.json.encodeToJsonElement(GroupPlaintext.serializer(), message.copy(signature = ""))
        )

    fun <T> payload(value: T, serializer: kotlinx.serialization.KSerializer<T>): JsonObject =
        CanonicalJson.json.encodeToJsonElement(serializer, value) as JsonObject

    fun decodePayload(value: JsonObject, serializer: kotlinx.serialization.KSerializer<*>): ByteArray =
        CanonicalJson.bytes(value)

    fun parseJson(value: String): JsonObject = Json.parseToJsonElement(value) as? JsonObject
        ?: throw IllegalArgumentException("Expected JSON object")
}

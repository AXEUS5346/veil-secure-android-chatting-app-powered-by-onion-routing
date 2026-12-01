package app.veil.crypto

import app.veil.protocol.Encoding
import app.veil.protocol.Limits
import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid
import com.goterl.lazysodium.interfaces.Sign
import java.security.SecureRandom

object VeilCrypto {
    private val random = SecureRandom()
    private val sodium = LazySodiumAndroid(SodiumAndroid())

    fun randomBytes(size: Int): ByteArray {
        require(size in 1..64 * 1024)
        return ByteArray(size).also(random::nextBytes)
    }

    fun signingKeyPair(): Pair<ByteArray, ByteArray> {
        val publicKey = ByteArray(Sign.PUBLICKEYBYTES)
        val secretKey = ByteArray(Sign.SECRETKEYBYTES)
        check(sodium.cryptoSignKeypair(publicKey, secretKey)) { "Signing key generation failed" }
        return publicKey to secretKey
    }

    fun sign(message: ByteArray, secretKey: ByteArray): ByteArray {
        require(secretKey.size == Sign.SECRETKEYBYTES)
        val signature = ByteArray(Sign.BYTES)
        check(sodium.cryptoSignDetached(signature, message, message.size.toLong(), secretKey)) {
            "Signing failed"
        }
        return signature
    }

    fun verify(message: ByteArray, signature: ByteArray, publicKey: ByteArray): Boolean =
        signature.size == Sign.BYTES &&
            publicKey.size == Sign.PUBLICKEYBYTES &&
            sodium.cryptoSignVerifyDetached(signature, message, message.size, publicKey)

    fun torClientAuthKeyPair(): Pair<ByteArray, ByteArray> {
        val publicKey = ByteArray(32)
        val secretKey = ByteArray(32)
        check(sodium.cryptoKxKeypair(publicKey, secretKey)) { "Tor key generation failed" }
        return publicKey to secretKey
    }

    fun torAuthFileContent(onionAddress: String, privateKey: ByteArray): String {
        require(Limits.validOnionAddress(onionAddress) && privateKey.size == 32)
        return "${onionAddress.removeSuffix(".onion")}:descriptor:x25519:${Encoding.base32(privateKey)}\n"
    }

    fun wipe(vararg values: ByteArray) {
        values.forEach { it.fill(0) }
    }
}

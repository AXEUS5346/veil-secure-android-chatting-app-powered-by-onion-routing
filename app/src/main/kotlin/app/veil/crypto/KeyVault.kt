package app.veil.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeyVault(context: Context) {
    private val preferences = context.getSharedPreferences("veil_key_vault", Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }

    @Synchronized
    fun databaseKey(): ByteArray {
        val stored = preferences.getString(KEY_DATABASE, null)
        if (stored != null) {
            val decoded = android.util.Base64.decode(stored, android.util.Base64.NO_WRAP)
            require(decoded.size > 12) { "Corrupt key vault" }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(TAG_BITS, decoded.copyOfRange(0, 12))
            )
            return cipher.doFinal(decoded.copyOfRange(12, decoded.size))
        }

        val plaintext = VeilCrypto.randomBytes(32)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        require(iv.size == 12)
        val encrypted = cipher.doFinal(plaintext)
        check(preferences.edit()
            .putString(KEY_DATABASE, android.util.Base64.encodeToString(iv + encrypted, android.util.Base64.NO_WRAP))
            .commit()) { "Could not persist database key" }
        val result = plaintext.copyOf()
        VeilCrypto.wipe(plaintext)
        return result
    }

    @Synchronized
    fun destroy() {
        preferences.edit().clear().commit()
        keyStore.deleteEntry(KEY_ALIAS)
    }

    private fun secretKey(): SecretKey {
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "veil_database_key_v1"
        private const val KEY_DATABASE = "database_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
    }
}

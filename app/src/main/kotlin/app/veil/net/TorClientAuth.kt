package app.veil.net

import android.content.Context
import app.veil.crypto.VeilCrypto
import app.veil.protocol.Encoding
import app.veil.protocol.Limits
import java.io.File
import java.io.FileOutputStream

class TorClientAuth(context: Context, private val reload: () -> Unit) {
    private val directory = File(context.filesDir, "onion_auth").apply {
        check(mkdirs() || isDirectory)
        setReadable(false, false)
        setWritable(false, false)
        setExecutable(false, false)
        setReadable(true, true)
        setWritable(true, true)
        setExecutable(true, true)
    }

    @Synchronized
    fun install(onionAddress: String, privateKey: ByteArray, stableKey: String) {
        require(Limits.validOnionAddress(onionAddress) && privateKey.size == 32)
        val file = fileFor(stableKey)
        val temporary = File(directory, "${file.name}.tmp")
        FileOutputStream(temporary).use { stream ->
            stream.write(VeilCrypto.torAuthFileContent(onionAddress, privateKey).toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        setPrivatePermissions(temporary)
        java.nio.file.Files.move(
            temporary.toPath(),
            file.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE
        )
        try {
            reload()
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    @Synchronized
    fun revoke(stableKey: String) {
        val file = fileFor(stableKey)
        if (file.exists()) check(file.delete()) { "Could not revoke Tor client authorization" }
        reload()
    }

    private fun fileFor(stableKey: String): File {
        require(stableKey.length in 1..128 && stableKey.all { it.isLetterOrDigit() || it in "-_:" })
        return File(directory, "${Encoding.sha256(stableKey.toByteArray()).joinToString("") { "%02x".format(it) }}.auth_private")
    }

    private fun setPrivatePermissions(file: File) {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
    }
}

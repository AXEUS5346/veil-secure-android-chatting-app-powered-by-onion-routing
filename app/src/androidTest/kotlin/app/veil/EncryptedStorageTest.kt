package app.veil

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.veil.crypto.KeyVault
import app.veil.data.IdentityRepository
import app.veil.data.VeilDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class EncryptedStorageTest {
    @Test
    fun databaseIsEncryptedAndIdentityPersists() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "veil-test-${UUID.randomUUID()}.db"
        context.deleteDatabase(databaseName)
        val vault = KeyVault(context)
        val database = VeilDatabase(context, vault, databaseName)
        try {
            val identities = IdentityRepository(database)
            val created = identities.create("Test User")
            assertNotNull(created)
            identities.refresh()
            assertEquals(created.userId, identities.requireIdentity().userId)
            val file = File(context.getDatabasePath(databaseName).absolutePath)
            assertTrue(file.isFile)
            val header = file.inputStream().use { input -> ByteArray(16).also(input::read) }
            assertFalse(String(header, Charsets.US_ASCII).startsWith("SQLite format 3"))
            assertTrue(header.any { it.toInt() != 0 })
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }
}

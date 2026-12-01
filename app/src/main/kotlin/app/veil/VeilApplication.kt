package app.veil

import android.app.Application
import app.veil.crypto.KeyVault
import app.veil.crypto.SignalSessionManager
import app.veil.data.ContactRepository
import app.veil.data.GroupRepository
import app.veil.data.IdentityRepository
import app.veil.data.InviteManager
import app.veil.data.MediaRepository
import app.veil.data.MediaSender
import app.veil.data.MessageRepository
import app.veil.data.PreKeyManager
import app.veil.data.SettingsStore
import app.veil.data.SignalStore
import app.veil.data.VeilDatabase
import app.veil.engine.MessengerEngine
import app.veil.log.VeilLog
import app.veil.net.TorClientAuth
import app.veil.net.TorController
import app.veil.net.TorTransport
import app.veil.notifications.ActiveConversation
import app.veil.notifications.AndroidNotifications
import java.io.File
import java.net.ServerSocket

class VeilApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Before anything else runs, so the first failure of a launch is on disk.
        VeilLog.installFileLog(File(filesDir, "log"))
        VeilLog.i(VeilLog.SERVICE, "Veil ${BuildConfig.VERSION_NAME} started")
    }

    val container: AppContainer by lazy { AppContainer(this) }
}

class AppContainer(private val application: Application) {
    private val keyVault = KeyVault(application)
    val database = VeilDatabase(application, keyVault)
    val settings = SettingsStore(application)
    val identity = IdentityRepository(database)
    val preKeys = PreKeyManager(database) { identity.requireIdentity() }
    val contacts = ContactRepository(database)
    val messages = MessageRepository(database)
    val groups = GroupRepository(database)
    val media = MediaRepository(database, File(application.filesDir, "media"))
    val signalStore = SignalStore(database) { identity.requireIdentity() }
    val invites = InviteManager(database, identity, preKeys)
    val sessions = SignalSessionManager(signalStore, invites)
    val activeConversation = ActiveConversation()
    val notifications = AndroidNotifications(
        application, settings, activeConversation,
        { identity.current.value?.displayName }
    )
    val mediaSender = MediaSender(application, media, File(application.filesDir, "media"))

    val localPort = ServerSocket(0).use { it.localPort }
    var torController: TorController? = null
    private val authDirectory = File(application.filesDir, "onion_auth")
    val clientAuth = TorClientAuth(application) { torController?.reloadClientAuth() }
    val transport = TorTransport(localPort) { torController?.states?.value?.socksPort ?: 0 }
    val engine = MessengerEngine(
        application, identity, contacts, messages, groups, media, invites, sessions,
        signalStore, transport, clientAuth, notifications, mediaSender, preKeys
    )

    fun createIdentity(displayName: String) {
        identity.create(displayName)
        preKeys.ensureSupply()
    }

    fun createTorController(): TorController =
        TorController(application, localPort, authDirectory).also { torController = it }
}

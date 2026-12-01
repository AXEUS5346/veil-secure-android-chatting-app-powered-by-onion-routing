package app.veil.data

import android.content.ContentValues
import app.veil.protocol.Encoding
import app.veil.protocol.GroupMember
import app.veil.protocol.Limits
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

class GroupRepository(private val database: VeilDatabase) {
    private val state = MutableStateFlow<List<GroupRecord>>(emptyList())
    val groups: StateFlow<List<GroupRecord>> = state.asStateFlow()

    init { refresh() }

    fun create(groupId: String, name: String, ownerId: String, epoch: Int, members: List<GroupMember>): GroupRecord {
        UUID.fromString(groupId)
        require(Limits.validDisplayName(name))
        require(members.size in 2..Limits.MAX_GROUP_MEMBERS)
        require(members.all { Limits.validUserId(it.userId) && Limits.validDisplayName(it.displayName) })
        require(members.all { it.userId == Encoding.userId(Encoding.decodeBase64Url(it.identityKey)) })
        require(members.map { it.userId }.toSet().size == members.size)
        database.transaction { db ->
            db.insertOrThrow("groups", null, ContentValues().apply {
                put("id", groupId); put("name", name); put("owner_id", ownerId)
                put("epoch", epoch); put("state", GroupRecord.PENDING); put("created_at", System.currentTimeMillis())
            })
            members.forEach { insertMemberLocked(db, groupId, it) }
        }
        refresh()
        return require(groupId)
    }

    fun get(groupId: String): GroupRecord? = state.value.firstOrNull { it.id == groupId }
    fun require(groupId: String): GroupRecord = get(groupId) ?: error("Unknown group")

    fun setDistributionId(groupId: String, userId: String, distributionId: String) {
        UUID.fromString(distributionId)
        database.write { db ->
            val values = ContentValues().apply { put("distribution_id", distributionId) }
            db.update("group_members", values, "group_id=? AND user_id=?", arrayOf(groupId, userId))
        }
        refresh()
    }

    fun storePackage(groupId: String, epoch: Int, senderId: String, recipientId: String, distributionId: String, sealed: ByteArray) {
        database.write { db ->
            db.replace("group_packages", null, ContentValues().apply {
                put("group_id", groupId); put("epoch", epoch); put("sender_id", senderId)
                put("recipient_id", recipientId); put("distribution_id", distributionId); put("sealed_key", sealed)
            })
        }
    }

    fun markReady(groupId: String, epoch: Int, userId: String) {
        database.write { db ->
            db.replace("group_ready", null, ContentValues().apply {
                put("group_id", groupId); put("epoch", epoch); put("user_id", userId)
            })
        }
    }

    fun hasAllKeys(groupId: String, epoch: Int, userId: String): Boolean = database.read { db ->
        val epochMatches = db.rawQuery("SELECT epoch FROM groups WHERE id=?", arrayOf(groupId)).use {
            it.moveToFirst() && it.getInt(0) == epoch
        }
        if (!epochMatches) return@read false
        val missing = db.rawQuery(
            "SELECT COUNT(*) FROM group_members WHERE group_id=? AND user_id<>? AND distribution_id=''",
            arrayOf(groupId, userId)
        ).use { it.moveToFirst(); it.getInt(0) }
        missing == 0
    }

    fun isReady(groupId: String, epoch: Int): Boolean = database.read { db ->
        val expected = db.rawQuery("SELECT COUNT(*) FROM group_members WHERE group_id=?", arrayOf(groupId)).use {
            it.moveToFirst(); it.getInt(0)
        }
        val ready = db.rawQuery("SELECT COUNT(*) FROM group_ready WHERE group_id=? AND epoch=?", arrayOf(groupId, epoch.toString())).use {
            it.moveToFirst(); it.getInt(0)
        }
        expected == ready
    }

    fun activate(groupId: String, epoch: Int) {
        database.write { db ->
            val values = ContentValues().apply { put("state", GroupRecord.ACTIVE); put("epoch", epoch) }
            db.update("groups", values, "id=?", arrayOf(groupId))
        }
        refresh()
    }

    fun replaceMembers(groupId: String, epoch: Int, members: List<GroupMember>) {
        require(members.size in 2..Limits.MAX_GROUP_MEMBERS)
        require(members.all { it.userId == Encoding.userId(Encoding.decodeBase64Url(it.identityKey)) })
        database.transaction { db ->
            db.delete("group_members", "group_id=?", arrayOf(groupId))
            db.delete("group_packages", "group_id=? AND epoch=?", arrayOf(groupId, epoch.toString()))
            db.delete("group_ready", "group_id=? AND epoch=?", arrayOf(groupId, epoch.toString()))
            members.forEach { insertMemberLocked(db, groupId, it) }
            val values = ContentValues().apply { put("state", GroupRecord.PENDING); put("epoch", epoch) }
            db.update("groups", values, "id=?", arrayOf(groupId))
        }
        refresh()
    }

    fun remove(groupId: String) {
        database.transaction { db ->
            db.delete("groups", "id=?", arrayOf(groupId))
            db.delete("conversations", "id=?", arrayOf(groupId))
        }
        refresh()
    }

    fun refresh() {
        state.value = database.read { db ->
            db.rawQuery("SELECT * FROM groups ORDER BY created_at DESC", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val id = cursor.string("id")
                        val members = db.rawQuery("SELECT * FROM group_members WHERE group_id=? ORDER BY user_id", arrayOf(id)).use { memberCursor ->
                            buildList {
                                while (memberCursor.moveToNext()) add(GroupMember(
                                    memberCursor.string("user_id"), memberCursor.string("display_name"),
                                    Encoding.base64Url(memberCursor.getBlob(memberCursor.getColumnIndexOrThrow("identity_key"))),
                                    Encoding.base64Url(memberCursor.getBlob(memberCursor.getColumnIndexOrThrow("signing_key"))),
                                    memberCursor.string("distribution_id")
                                ))
                            }
                        }
                        add(GroupRecord(id, cursor.string("name"), cursor.string("owner_id"), cursor.int("epoch"), cursor.string("state"), cursor.long("created_at"), members))
                    }
                }
            }
        }
    }

    private fun insertMemberLocked(db: net.sqlcipher.database.SQLiteDatabase, groupId: String, member: GroupMember) {
        db.insertOrThrow("group_members", null, ContentValues().apply {
            put("group_id", groupId); put("user_id", member.userId); put("display_name", member.displayName)
            put("identity_key", Encoding.decodeBase64Url(member.identityKey)); put("signing_key", Encoding.decodeBase64Url(member.signingKey))
            put("distribution_id", member.distributionId)
        })
    }
}

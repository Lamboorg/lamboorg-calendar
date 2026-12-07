package com.lamboorg.mail.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow

object AccountKind {
    const val PROTON = "proton"
    const val IMAP = "imap"
}

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val email: String,
    val name: String,
    /** ARGB accent for this account. */
    val color: Int,
    val position: Int,
    val notify: Boolean = true,
    /** Proton: last processed event. */
    val lastEventId: String? = null,
    // IMAP / SMTP (passwords live in the secure store)
    val imapHost: String? = null,
    val imapPort: Int = 993,
    val imapSecurity: String = "ssl",
    val smtpHost: String? = null,
    val smtpPort: Int = 465,
    val smtpSecurity: String = "ssl",
    val username: String? = null,
    /** Signature for accounts that don't have one on the server (IMAP). */
    val signature: String? = null,
    val needsLogin: Boolean = false,
)

object FolderKind {
    const val SYSTEM = 0
    const val FOLDER = 1
    const val LABEL = 2
}

/** Proton's fixed label IDs; IMAP accounts reuse them for the matching special folders. */
object SystemFolder {
    const val INBOX = "0"
    const val ALL_DRAFTS = "1"
    const val ALL_SENT = "2"
    const val TRASH = "3"
    const val SPAM = "4"
    const val ALL_MAIL = "5"
    const val ARCHIVE = "6"
    const val SENT = "7"
    const val DRAFTS = "8"
    const val OUTBOX = "9"
    const val STARRED = "10"
    const val SCHEDULED = "12"
    const val ALMOST_ALL = "15"
    const val SNOOZED = "16"
}

@Entity(tableName = "folders", primaryKeys = ["accountId", "id"])
data class FolderEntity(
    val accountId: String,
    val id: String,
    val name: String,
    val kind: Int,
    val color: String? = null,
    val position: Int = 0,
    val parentId: String? = null,
    val unread: Int = 0,
    val total: Int = 0,
    /** IMAP: the server-side folder name. */
    val remoteName: String? = null,
)

@Entity(
    tableName = "messages",
    primaryKeys = ["accountId", "id"],
    indices = [Index(value = ["accountId", "threadId"]), Index(value = ["accountId", "time"])],
)
data class MessageEntity(
    val accountId: String,
    val id: String,
    val threadId: String,
    val subject: String,
    val fromName: String,
    val fromAddress: String,
    /** JSON lists of {name, address}. */
    val toList: String,
    val ccList: String,
    val bccList: String,
    val replyTo: String,
    /** Unix seconds. */
    val time: Long,
    val size: Long,
    val unread: Boolean,
    val starred: Boolean,
    /** ",0,5,10," — every label/folder the message is in. */
    val labels: String,
    val flags: Long,
    val numAttachments: Int,
    val addressId: String?,
    val isDraft: Boolean,
    val snippet: String? = null,
    val expiresAt: Long = 0,
    val snoozeUntil: Long = 0,
    /** RFC Message-ID (threading, replies). */
    val externalId: String? = null,
    /** IMAP: folder + UID. */
    val imapFolder: String? = null,
    val imapUid: Long = 0,
)

/** Decrypted, cleaned body of a message, cached for fast and offline reading. */
@Entity(tableName = "bodies", primaryKeys = ["accountId", "messageId"])
data class BodyEntity(
    val accountId: String,
    val messageId: String,
    val html: String,
    val plain: String,
    /** JSON: LockInfo */
    val lock: String,
    /** JSON: list of AttachmentInfo */
    val attachments: String,
    /** JSON: map of interesting headers (List-Unsubscribe, …) */
    val headers: String,
    val hasRemoteContent: Boolean,
    val hasInlineImages: Boolean,
    val fetchedAt: Long,
)

@Entity(tableName = "contacts", indices = [Index(value = ["email"])])
data class ContactEntity(
    @PrimaryKey val key: String,
    val accountId: String,
    val contactId: String?,
    val name: String,
    val email: String,
    val lastUsed: Long = 0,
    val timesUsed: Int = 0,
)

data class ThreadRow(
    @Embedded val m: MessageEntity,
    val count: Int,
    val unreadCount: Int,
    val starCount: Int,
    val attachCount: Int,
    val senders: String?,
    val maxTime: Long,
)

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY position, email")
    fun observe(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY position, email")
    suspend fun all(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun get(id: String): AccountEntity?

    @Upsert
    suspend fun upsert(a: AccountEntity)

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE accounts SET lastEventId = :eventId WHERE id = :id")
    suspend fun setEventId(id: String, eventId: String?)
}

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders WHERE accountId = :accountId ORDER BY kind, position, name")
    fun observe(accountId: String): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders ORDER BY accountId, kind, position, name")
    fun observeAll(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE accountId = :accountId")
    suspend fun all(accountId: String): List<FolderEntity>

    @Upsert
    suspend fun upsertAll(list: List<FolderEntity>)

    @Query("DELETE FROM folders WHERE accountId = :accountId AND kind != 0 AND id NOT IN (:keep)")
    suspend fun deleteOthers(accountId: String, keep: List<String>)

    @Query("DELETE FROM folders WHERE accountId = :accountId AND id = :id")
    suspend fun delete(accountId: String, id: String)

    @Query("UPDATE folders SET unread = :unread, total = :total WHERE accountId = :accountId AND id = :id")
    suspend fun setCounts(accountId: String, id: String, unread: Int, total: Int)

    @Query("DELETE FROM folders WHERE accountId = :accountId")
    suspend fun deleteAccount(accountId: String)
}

@Dao
interface MessageDao {
    @Query(
        """SELECT *, COUNT(*) AS count, SUM(unread) AS unreadCount, SUM(starred) AS starCount,
           SUM(numAttachments) AS attachCount, GROUP_CONCAT(fromName, '|') AS senders, MAX(time) AS maxTime
           FROM messages WHERE accountId = :accountId AND labels LIKE :pattern
           GROUP BY threadId ORDER BY maxTime DESC LIMIT :limit""",
    )
    fun threads(accountId: String, pattern: String, limit: Int): Flow<List<ThreadRow>>

    @Query(
        """SELECT *, 1 AS count, unread AS unreadCount, starred AS starCount, numAttachments AS attachCount,
           fromName AS senders, time AS maxTime
           FROM messages WHERE accountId = :accountId AND labels LIKE :pattern
           ORDER BY time DESC LIMIT :limit""",
    )
    fun singles(accountId: String, pattern: String, limit: Int): Flow<List<ThreadRow>>

    @Query(
        """SELECT *, 1 AS count, unread AS unreadCount, starred AS starCount, numAttachments AS attachCount,
           fromName AS senders, time AS maxTime
           FROM messages WHERE accountId = :accountId AND (id IN (:ids) OR subject LIKE :q OR fromName LIKE :q
             OR fromAddress LIKE :q OR toList LIKE :q OR snippet LIKE :q)
           ORDER BY time DESC LIMIT 200""",
    )
    suspend fun search(accountId: String, q: String, ids: List<String>): List<ThreadRow>

    @Query("SELECT * FROM messages WHERE accountId = :accountId AND threadId = :threadId ORDER BY time")
    fun thread(accountId: String, threadId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE accountId = :accountId AND threadId = :threadId ORDER BY time")
    suspend fun threadNow(accountId: String, threadId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE accountId = :accountId AND id = :id")
    suspend fun get(accountId: String, id: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE accountId = :accountId AND id IN (:ids)")
    suspend fun getAll(accountId: String, ids: List<String>): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE accountId = :accountId AND threadId IN (:threadIds)")
    suspend fun inThreads(accountId: String, threadIds: List<String>): List<MessageEntity>

    @Upsert
    suspend fun upsertAll(list: List<MessageEntity>)

    @Query("DELETE FROM messages WHERE accountId = :accountId AND id IN (:ids)")
    suspend fun delete(accountId: String, ids: List<String>)

    @Query("DELETE FROM messages WHERE accountId = :accountId")
    suspend fun deleteAccount(accountId: String)

    @Query("UPDATE messages SET snippet = :snippet WHERE accountId = :accountId AND id = :id")
    suspend fun setSnippet(accountId: String, id: String, snippet: String)

    @Query(
        """SELECT m.* FROM messages m LEFT JOIN bodies b ON b.accountId = m.accountId AND b.messageId = m.id
           WHERE m.accountId = :accountId AND m.labels LIKE :pattern AND b.messageId IS NULL
           ORDER BY m.time DESC LIMIT :limit""",
    )
    suspend fun withoutBody(accountId: String, pattern: String, limit: Int): List<MessageEntity>

    @Query("SELECT id FROM messages WHERE accountId = :accountId AND labels LIKE :pattern")
    suspend fun idsIn(accountId: String, pattern: String): List<String>

    @Query("SELECT COUNT(*) FROM messages WHERE accountId = :accountId AND unread = 1 AND labels LIKE '%,0,%'")
    fun unreadInbox(accountId: String): Flow<Int>
}

@Dao
interface BodyDao {
    @Query("SELECT * FROM bodies WHERE accountId = :accountId AND messageId = :id")
    suspend fun get(accountId: String, id: String): BodyEntity?

    @Upsert
    suspend fun upsert(b: BodyEntity)

    @Query("DELETE FROM bodies WHERE accountId = :accountId AND messageId IN (:ids)")
    suspend fun delete(accountId: String, ids: List<String>)

    @Query("DELETE FROM bodies WHERE accountId = :accountId")
    suspend fun deleteAccount(accountId: String)

    @Query("DELETE FROM bodies WHERE fetchedAt < :before")
    suspend fun prune(before: Long)
}

@Dao
interface ContactDao {
    @Query(
        """SELECT * FROM contacts WHERE email LIKE :q OR name LIKE :q
           ORDER BY timesUsed DESC, lastUsed DESC, name LIMIT 12""",
    )
    suspend fun suggest(q: String): List<ContactEntity>

    @Query("SELECT * FROM contacts WHERE accountId = :accountId ORDER BY name COLLATE NOCASE")
    fun observe(accountId: String): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts WHERE email = :email COLLATE NOCASE LIMIT 1")
    suspend fun byEmail(email: String): ContactEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(list: List<ContactEntity>)

    @Query("DELETE FROM contacts WHERE accountId = :accountId AND contactId IS NOT NULL")
    suspend fun clearSynced(accountId: String)

    @Query("UPDATE contacts SET lastUsed = :now, timesUsed = timesUsed + 1 WHERE email = :email COLLATE NOCASE")
    suspend fun markUsed(email: String, now: Long): Int

    @Query("DELETE FROM contacts WHERE accountId = :accountId")
    suspend fun deleteAccount(accountId: String)
}

@Database(
    entities = [AccountEntity::class, FolderEntity::class, MessageEntity::class, BodyEntity::class, ContactEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class MailDb : RoomDatabase() {
    abstract fun accounts(): AccountDao
    abstract fun folders(): FolderDao
    abstract fun messages(): MessageDao
    abstract fun bodies(): BodyDao
    abstract fun contacts(): ContactDao

    suspend fun wipeAccount(id: String) = withTransaction {
        bodies().deleteAccount(id)
        messages().deleteAccount(id)
        folders().deleteAccount(id)
        contacts().deleteAccount(id)
        accounts().delete(id)
    }

    companion object {
        fun create(context: Context): MailDb =
            Room.databaseBuilder(context, MailDb::class.java, "mail.db")
                .fallbackToDestructiveMigration()
                .build()
    }
}

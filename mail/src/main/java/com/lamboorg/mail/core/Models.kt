package com.lamboorg.mail.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

val MailJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

@Serializable
data class MailAddress(val name: String = "", val address: String) {
    val display: String get() = name.trim().ifBlank { address }
    val firstName: String get() = display.substringBefore(' ').substringBefore('@')
}

@JvmName("addressesToJson")
fun List<MailAddress>.toJson(): String = MailJson.encodeToString(ListSerializer(MailAddress.serializer()), this)
fun parseAddresses(json: String?): List<MailAddress> =
    if (json.isNullOrBlank()) emptyList() else runCatching { MailJson.decodeFromString(ListSerializer(MailAddress.serializer()), json) }.getOrDefault(emptyList())

/** How the lock next to a message looks, following Proton's rules. */
@Serializable
data class LockInfo(
    /** proton (blue), pgp (green), zero (neutral, zero-access), open (not encrypted), none */
    val color: String,
    /** plain, check, warning, sign, open */
    val fill: String,
    val text: String,
    val detail: String = "",
) {
    companion object {
        val NONE = LockInfo("none", "plain", "")
    }
}

@Serializable
data class AttachmentInfo(
    val id: String,
    val name: String,
    val size: Long,
    val mimeType: String,
    val inline: Boolean = false,
    val contentId: String? = null,
    /** Proton: base64 key packets to decrypt the separately stored data. */
    val keyPackets: String? = null,
    /** Already decrypted to a cache file (PGP/MIME, IMAP). */
    val localPath: String? = null,
)

@JvmName("attachmentsToJson")
fun List<AttachmentInfo>.toJson(): String = MailJson.encodeToString(ListSerializer(AttachmentInfo.serializer()), this)
fun parseAttachments(json: String?): List<AttachmentInfo> =
    if (json.isNullOrBlank()) emptyList() else runCatching { MailJson.decodeFromString(ListSerializer(AttachmentInfo.serializer()), json) }.getOrDefault(emptyList())

private val headerMap = MapSerializer(String.serializer(), String.serializer())
fun Map<String, String>.toJson(): String = MailJson.encodeToString(headerMap, this)
fun parseHeaders(json: String?): Map<String, String> =
    if (json.isNullOrBlank()) emptyMap() else runCatching { MailJson.decodeFromString(headerMap, json) }.getOrDefault(emptyMap())

fun LockInfo.toJson(): String = MailJson.encodeToString(LockInfo.serializer(), this)
fun parseLock(json: String?): LockInfo =
    if (json.isNullOrBlank()) LockInfo.NONE else runCatching { MailJson.decodeFromString(LockInfo.serializer(), json) }.getOrDefault(LockInfo.NONE)

/** Proton message flags (go-proton-api MessageFlag). */
object MsgFlag {
    const val RECEIVED = 1L
    const val SENT = 2L
    const val INTERNAL = 4L
    const val E2E = 8L
    const val AUTO = 16L
    const val REPLIED = 32L
    const val REPLIED_ALL = 64L
    const val FORWARDED = 128L
    const val IMPORTED = 512L
    const val SCHEDULED = 1L shl 20
    const val DMARC_FAIL = 1L shl 26
    const val SPAM_AUTO = 1L shl 28
    const val PHISHING_AUTO = 1L shl 30
}

enum class ComposeMode { NEW, REPLY, REPLY_ALL, FORWARD, DRAFT }

/** Everything the reader needs for one message. */
data class OpenMessage(
    val accountId: String,
    val id: String,
    val html: String,
    val plain: String,
    val lock: LockInfo,
    val attachments: List<AttachmentInfo>,
    val headers: Map<String, String>,
    val hasRemoteContent: Boolean,
    val hasInlineImages: Boolean,
)

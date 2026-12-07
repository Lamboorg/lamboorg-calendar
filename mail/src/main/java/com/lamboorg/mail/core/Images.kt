package com.lamboorg.mail.core

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.lamboorg.mail.data.AccountKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Sender logos (the brand icons Proton shows next to mail from companies), cached in memory
 * and on disk. Fetched through any signed-in Proton account, so IMAP mail gets them too.
 */
class Images(private val ctx: Context, private val repo: MailRepository) {
    private val mem = LruCache<String, ImageBitmap>(300)
    private val missing = HashSet<String>()
    private val gate = Semaphore(4)
    private val dir = File(ctx.cacheDir, "logos").apply { mkdirs() }

    fun cached(address: String, dark: Boolean): ImageBitmap? = mem.get(key(address, dark))

    fun knownMissing(address: String, dark: Boolean): Boolean = key(address, dark) in missing

    suspend fun logo(address: String, dark: Boolean): ImageBitmap? {
        val k = key(address, dark)
        mem.get(k)?.let { return it }
        if (k in missing) return null
        val bytes = logoBytes(address, dark)
        val bmp = bytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
        if (bmp != null) mem.put(k, bmp) else synchronized(missing) { missing += k }
        return bmp
    }

    suspend fun logoBytes(address: String, dark: Boolean): ByteArray? = withContext(Dispatchers.IO) {
        if (!address.contains('@')) return@withContext null
        val k = key(address, dark)
        val file = File(dir, "$k.png")
        val none = File(dir, "$k.none")
        if (file.exists()) return@withContext file.readBytes()
        if (none.exists() && System.currentTimeMillis() - none.lastModified() < 3 * 86_400_000L) return@withContext null
        val acc = repo.db.accounts().all().firstOrNull { it.kind == AccountKind.PROTON && !it.needsLogin } ?: return@withContext null
        val bytes = gate.withPermit { repo.proton(acc.id).logo(address, dark) }
        if (bytes != null && bytes.size > 64) {
            file.writeBytes(bytes)
            bytes
        } else {
            none.writeText("")
            null
        }
    }

    private fun key(address: String, dark: Boolean): String {
        val d = MessageDigest.getInstance("SHA-1").digest((address.lowercase().trim() + if (dark) ":d" else ":l").toByteArray())
        return d.joinToString("") { "%02x".format(it) }.take(24)
    }
}

package com.lamboorg.calendar.tasks.sync

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.InetAddress

class Remote(val bytes: ByteArray, val version: String?)

/** Where the encrypted to-do file lives. */
interface SyncBackend {
    val label: String
    suspend fun read(): Remote?
    /** Writes the file; returns false if someone else wrote it since [expectedVersion] (then we merge again). */
    suspend fun write(bytes: ByteArray, expectedVersion: String?, isNew: Boolean): Boolean
}

class SyncConfigException(message: String) : IOException(message)

/** Plain http is only allowed inside your own network (home server, Tailscale); everything else needs https. */
fun checkUrlAllowed(url: String) {
    val u = runCatching { url.toHttpUrl() }.getOrNull() ?: throw SyncConfigException("That URL doesn't look right")
    if (u.isHttps) return
    val host = u.host
    val private = host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa") || host.endsWith(".ts.net") || runCatching {
        val a = InetAddress.getByName(host)
        a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress ||
            (a.address.size == 4 && (a.address[0].toInt() and 0xff) == 100 && (a.address[1].toInt() and 0xc0) == 64) // 100.64/10 (Tailscale)
    }.getOrDefault(false)
    if (!private) throw SyncConfigException("Use https:// for servers outside your home network")
}

/**
 * One file over HTTP with ETags: WebDAV (Nextcloud, ownCloud, any WebDAV server)
 * or the small Lamboorg sync server / Cloudflare Worker from the repo's server/ folder.
 */
class HttpFileBackend(
    private val http: OkHttpClient,
    private val url: String,
    private val authorization: String?,
    override val label: String,
    private val webDav: Boolean,
) : SyncBackend {
    private val octet = "application/octet-stream".toMediaType()

    private fun req(u: String = url) = Request.Builder().url(u).apply { if (authorization != null) header("Authorization", authorization) }

    override suspend fun read(): Remote? = withContext(Dispatchers.IO) {
        checkUrlAllowed(url)
        http.newCall(req().get().header("Cache-Control", "no-cache").build()).execute().use { r ->
            when {
                r.code == 404 -> null
                r.code == 401 || r.code == 403 -> throw SyncConfigException("$label refused the login (${r.code})")
                !r.isSuccessful -> throw IOException("$label answered ${r.code}")
                else -> {
                    val bytes = r.body?.bytes() ?: ByteArray(0)
                    if (bytes.isEmpty()) null else Remote(bytes, r.header("ETag"))
                }
            }
        }
    }

    override suspend fun write(bytes: ByteArray, expectedVersion: String?, isNew: Boolean): Boolean = withContext(Dispatchers.IO) {
        checkUrlAllowed(url)
        fun put(): Int {
            val b = req().put(bytes.toRequestBody(octet))
            if (expectedVersion != null) b.header("If-Match", expectedVersion) else if (isNew) b.header("If-None-Match", "*")
            return http.newCall(b.build()).execute().use { it.code }
        }
        var code = put()
        if (code == 409 && webDav) {
            // Parent folder missing: create it once and retry.
            val parent = url.substringBeforeLast('/') + "/"
            http.newCall(req(parent).method("MKCOL", null).build()).execute().close()
            code = put()
        }
        when {
            code in 200..299 -> true
            code == 412 -> false
            code == 401 || code == 403 -> throw SyncConfigException("$label refused the login ($code)")
            else -> throw IOException("$label answered $code when saving")
        }
    }

    companion object {
        fun webDav(http: OkHttpClient, url: String, user: String, password: String) =
            HttpFileBackend(http, url, if (user.isNotEmpty()) Credentials.basic(user, password) else null, "WebDAV", webDav = true)

        fun server(http: OkHttpClient, url: String, token: String) =
            HttpFileBackend(http, url, if (token.isNotEmpty()) "Bearer $token" else null, "Sync server", webDav = false)
    }
}

/**
 * A file picked with Android's file picker: a Syncthing folder, local storage, or any
 * cloud app that offers files to other apps. No version check, so we read, merge, write.
 */
class DocumentFileBackend(private val context: Context, private val uri: Uri) : SyncBackend {
    override val label = "Sync file"

    override suspend fun read(): Remote? = withContext(Dispatchers.IO) {
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: SecurityException) {
            throw SyncConfigException("Lost access to the sync file; choose it again in Settings")
        } ?: throw SyncConfigException("Can't open the sync file")
        if (bytes.isEmpty()) null else Remote(bytes, null)
    }

    override suspend fun write(bytes: ByteArray, expectedVersion: String?, isNew: Boolean): Boolean = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw SyncConfigException("Can't write the sync file")
        } catch (e: SecurityException) {
            throw SyncConfigException("Lost access to the sync file; choose it again in Settings")
        }
        true
    }
}

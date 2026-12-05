package com.lamboorg.calendar.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.BuildConfig
import com.lamboorg.calendar.LamboorgApp
import com.lamboorg.calendar.MainActivity
import com.lamboorg.calendar.R
import com.lamboorg.calendar.proton.ProtonJson
import com.lamboorg.calendar.proton.arr
import com.lamboorg.calendar.proton.str
import com.lamboorg.calendar.reminders.Notifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class Release(val version: String, val apkUrl: String, val notes: String, val size: Long)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val progress: Float) : UpdateState
    data class ReadyToInstall(val release: Release, val file: File) : UpdateState
    data object Installing : UpdateState
    data class Failed(val message: String) : UpdateState
}

/** Self-updates from this repo's GitHub releases. */
class Updater(private val g: AppGraph) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private val ctx get() = g.context
    private val http get() = g.api.http

    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        _state.value = UpdateState.Checking
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .build()
            val json = http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("GitHub answered ${r.code}")
                ProtonJson.parseToJsonElement(r.body!!.string()).jsonObject
            }
            g.prefs.lastUpdateCheck = System.currentTimeMillis()
            val tag = json.str("tag_name")?.removePrefix("v") ?: error("No release")
            val asset = json.arr("assets").firstOrNull { it.str("name")?.endsWith(".apk") == true } ?: error("Release has no APK")
            val release = Release(tag, asset.str("browser_download_url")!!, json.str("body").orEmpty(), asset.str("size")?.toLongOrNull() ?: 0)
            if (isNewer(tag, BuildConfig.VERSION_NAME)) release else null
        }.fold(
            onSuccess = { r -> _state.value = if (r != null) UpdateState.Available(r) else UpdateState.UpToDate; r },
            onFailure = { e -> _state.value = UpdateState.Failed(e.message ?: "Update check failed"); null },
        )
    }

    suspend fun download(release: Release): File? = withContext(Dispatchers.IO) {
        _state.value = UpdateState.Downloading(release, 0f)
        runCatching {
            val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, "Lamboorg-Calendar-${release.version}.apk")
            http.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { r ->
                if (!r.isSuccessful) error("Download failed (${r.code})")
                val body = r.body!!
                val total = body.contentLength().takeIf { it > 0 } ?: release.size
                body.byteStream().use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var read = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            read += n
                            if (total > 0) _state.value = UpdateState.Downloading(release, read.toFloat() / total)
                        }
                    }
                }
            }
            // Sanity check: right app, newer version. Android verifies the signature on install.
            @Suppress("DEPRECATION")
            val info = ctx.packageManager.getPackageArchiveInfo(file.path, 0) ?: error("Downloaded file is not an APK")
            if (info.packageName != ctx.packageName) error("APK is for ${info.packageName}")
            file
        }.fold(
            onSuccess = { f -> _state.value = UpdateState.ReadyToInstall(release, f); f },
            onFailure = { e -> _state.value = UpdateState.Failed(e.message ?: "Download failed"); null },
        )
    }

    fun canInstall(): Boolean = ctx.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(activity: Context) {
        activity.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Hands the APK to the system installer. Silent when Android allows it, otherwise it asks. */
    fun install(file: File) {
        _state.value = UpdateState.Installing
        runCatching {
            val installer = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(ctx.packageName)
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                if (Build.VERSION.SDK_INT >= 34) setRequestUpdateOwnership(true)
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val pi = PendingIntent.getBroadcast(
                    ctx, sessionId,
                    Intent(ctx, InstallReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pi.intentSender)
            }
        }.onFailure { _state.value = UpdateState.Failed(it.message ?: "Install failed") }
    }

    fun reportInstallResult(status: Int, message: String?) {
        _state.value = when (status) {
            PackageInstaller.STATUS_SUCCESS -> UpdateState.UpToDate
            PackageInstaller.STATUS_PENDING_USER_ACTION -> UpdateState.Installing
            else -> UpdateState.Failed(message ?: "Install failed ($status)")
        }
    }

    fun notifyReady(release: Release) {
        if (!Notifications.canPost(ctx)) return
        val n = NotificationCompat.Builder(ctx, Notifications.CH_UPDATES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Lamboorg Calendar ${release.version} is ready")
            .setContentText("Tap to install the update")
            .setAutoCancel(true)
            .setContentIntent(Notifications.openAppIntent(ctx, MainActivity.EXTRA_OPEN_UPDATE, release.version, 77))
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(77, n)
        } catch (_: SecurityException) {
        }
    }

    companion object {
        /** Semantic version comparison: "0.2.0" > "0.1.10" etc. Suffixes like "-debug" are ignored. */
        fun isNewer(candidate: String, current: String): Boolean {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val a = parts(candidate)
            val b = parts(current)
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }
}

/** Daily background check; downloads and installs when auto-update is on. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val g = (applicationContext as LamboorgApp).graph
        if (!g.prefs.current.autoUpdate || BuildConfig.DEBUG) return Result.success()
        val release = g.updater.check() ?: return Result.success()
        val file = g.updater.download(release) ?: return Result.retry()
        if (g.updater.canInstall()) g.updater.install(file) else g.updater.notifyReady(release)
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("app-update", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

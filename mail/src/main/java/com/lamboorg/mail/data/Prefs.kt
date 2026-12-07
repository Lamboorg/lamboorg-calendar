package com.lamboorg.mail.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

enum class SwipeAction(val label: String) {
    ARCHIVE("Archive"), TRASH("Trash"), READ("Read / unread"), STAR("Star"), SPAM("Spam"), SNOOZE("Later"), NONE("Nothing")
}

data class Settings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    /** How often to check for new mail, in minutes. 0 = only when the app is open. */
    val pollMinutes: Int = 1,
    val swipeRight: SwipeAction = SwipeAction.ARCHIVE,
    val swipeLeft: SwipeAction = SwipeAction.TRASH,
    /** Load remote images through Proton's anonymizing proxy without asking. */
    val remoteImages: Boolean = false,
    /** Show images that are attached to the message (inline images). */
    val embeddedImages: Boolean = true,
    /** Darken e-mail content when the app is dark. */
    val darkEmails: Boolean = true,
    /** Group messages into conversations. */
    val conversations: Boolean = true,
    /** Ask before opening links from e-mails. */
    val confirmLinks: Boolean = true,
    /** Show a preview line under each subject. */
    val previews: Boolean = true,
    /** Seconds to undo a sent message (0 = off). */
    val undoSendSeconds: Int = 5,
    val notificationPreview: Boolean = true,
    val lastAccount: String? = null,
)

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings.asStateFlow()
    val current: Settings get() = _settings.value

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        name?.let { n -> enumValues<T>().firstOrNull { it.name == n } } ?: fallback

    private fun load() = Settings(
        theme = enumOr(sp.getString("theme", null), ThemeMode.SYSTEM),
        pollMinutes = sp.getInt("pollMinutes", 1),
        swipeRight = enumOr(sp.getString("swipeRight", null), SwipeAction.ARCHIVE),
        swipeLeft = enumOr(sp.getString("swipeLeft", null), SwipeAction.TRASH),
        remoteImages = sp.getBoolean("remoteImages", false),
        embeddedImages = sp.getBoolean("embeddedImages", true),
        darkEmails = sp.getBoolean("darkEmails", true),
        conversations = sp.getBoolean("conversations", true),
        confirmLinks = sp.getBoolean("confirmLinks", true),
        previews = sp.getBoolean("previews", true),
        undoSendSeconds = sp.getInt("undoSendSeconds", 5),
        notificationPreview = sp.getBoolean("notificationPreview", true),
        lastAccount = sp.getString("lastAccount", null),
    )

    fun update(block: (Settings) -> Settings) {
        val s = block(_settings.value)
        sp.edit()
            .putString("theme", s.theme.name)
            .putInt("pollMinutes", s.pollMinutes)
            .putString("swipeRight", s.swipeRight.name)
            .putString("swipeLeft", s.swipeLeft.name)
            .putBoolean("remoteImages", s.remoteImages)
            .putBoolean("embeddedImages", s.embeddedImages)
            .putBoolean("darkEmails", s.darkEmails)
            .putBoolean("conversations", s.conversations)
            .putBoolean("confirmLinks", s.confirmLinks)
            .putBoolean("previews", s.previews)
            .putInt("undoSendSeconds", s.undoSendSeconds)
            .putBoolean("notificationPreview", s.notificationPreview)
            .putString("lastAccount", s.lastAccount)
            .apply()
        _settings.value = s
    }

    fun getString(key: String): String? = sp.getString(key, null)
    fun putString(key: String, value: String?) = sp.edit().putString(key, value).apply()
}

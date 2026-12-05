package com.lamboorg.calendar.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class VoiceLang(val tag: String, val label: String) { EN("en-US", "EN"), JA("ja-JP", "JA") }
enum class VoiceEngine { AUTO, SYSTEM, OFFLINE }

data class Settings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val weekStartsMonday: Boolean = true,
    val mirrorToPhone: Boolean = false,
    val defaultReminderMin: Int = 15,
    val taskReminderOnVoice: Boolean = true,
    val voiceLang: VoiceLang = VoiceLang.EN,
    val voiceEngine: VoiceEngine = VoiceEngine.AUTO,
    val autoUpdate: Boolean = true,
    val apiBase: String = DEFAULT_API_BASE,
) {
    companion object {
        const val DEFAULT_API_BASE = "https://drive-api.proton.me"
    }
}

/** Plain (non-secret) app settings, observable from the UI. */
class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<Settings> = _settings.asStateFlow()
    val current: Settings get() = _settings.value

    private fun read() = Settings(
        theme = enumOr(sp.getString("theme", null), ThemeMode.SYSTEM),
        weekStartsMonday = sp.getBoolean("weekStartsMonday", true),
        mirrorToPhone = sp.getBoolean("mirrorToPhone", false),
        defaultReminderMin = sp.getInt("defaultReminderMin", 15),
        taskReminderOnVoice = sp.getBoolean("taskReminderOnVoice", true),
        voiceLang = enumOr(sp.getString("voiceLang", null), VoiceLang.EN),
        voiceEngine = enumOr(sp.getString("voiceEngine", null), VoiceEngine.AUTO),
        autoUpdate = sp.getBoolean("autoUpdate", true),
        apiBase = sp.getString("apiBase", null) ?: Settings.DEFAULT_API_BASE,
    )

    fun update(block: (Settings) -> Settings) {
        val s = block(_settings.value)
        sp.edit()
            .putString("theme", s.theme.name)
            .putBoolean("weekStartsMonday", s.weekStartsMonday)
            .putBoolean("mirrorToPhone", s.mirrorToPhone)
            .putInt("defaultReminderMin", s.defaultReminderMin)
            .putBoolean("taskReminderOnVoice", s.taskReminderOnVoice)
            .putString("voiceLang", s.voiceLang.name)
            .putString("voiceEngine", s.voiceEngine.name)
            .putBoolean("autoUpdate", s.autoUpdate)
            .putString("apiBase", s.apiBase)
            .apply()
        _settings.value = s
    }

    // ---- bookkeeping values, not shown as settings ----
    var lastReminderScan: Long
        get() = sp.getLong("lastReminderScan", 0)
        set(v) { sp.edit().putLong("lastReminderScan", v).apply() }
    var lastSync: Long
        get() = sp.getLong("lastSync", 0)
        set(v) { sp.edit().putLong("lastSync", v).apply() }
    var lastSyncError: String?
        get() = sp.getString("lastSyncError", null)
        set(v) { sp.edit().putString("lastSyncError", v).apply() }
    var lastUpdateCheck: Long
        get() = sp.getLong("lastUpdateCheck", 0)
        set(v) { sp.edit().putLong("lastUpdateCheck", v).apply() }
    var deviceId: String
        get() = sp.getString("deviceId", null) ?: java.util.UUID.randomUUID().toString().also { sp.edit().putString("deviceId", it).apply() }
        set(v) { sp.edit().putString("deviceId", v).apply() }

    fun getInt(key: String, def: Int) = sp.getInt(key, def)
    fun putInt(key: String, v: Int) = sp.edit().putInt(key, v).apply()

    private inline fun <reified T : Enum<T>> enumOr(name: String?, def: T): T =
        name?.let { n -> enumValues<T>().firstOrNull { it.name == n } } ?: def
}

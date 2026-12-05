package com.lamboorg.calendar.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lamboorg.calendar.LamboorgApp
import com.lamboorg.calendar.calendar.EventEdit
import com.lamboorg.calendar.calendar.EventInstance
import com.lamboorg.calendar.calendar.Instances
import com.lamboorg.calendar.data.Settings
import com.lamboorg.calendar.data.VoiceLang
import com.lamboorg.calendar.data.db.CalendarEntity
import com.lamboorg.calendar.data.db.EventEntity
import com.lamboorg.calendar.data.db.TaskEntity
import com.lamboorg.calendar.proton.ProtonSession
import com.lamboorg.calendar.speech.Listening
import com.lamboorg.calendar.speech.ParsedTask
import com.lamboorg.calendar.speech.SpeechInput
import com.lamboorg.calendar.speech.TaskParser
import com.lamboorg.calendar.speech.VoskModels
import com.lamboorg.calendar.update.Release
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

sealed interface SignInState {
    data object Idle : SignInState
    data object Starting : SignInState
    data class Waiting(val url: String) : SignInState
    data class Failed(val message: String) : SignInState
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val g = (app as LamboorgApp).graph
    private val zone: ZoneId get() = ZoneId.systemDefault()

    val settings: StateFlow<Settings> = g.prefs.settings
    val calendars: StateFlow<List<CalendarEntity>> = g.db.calendars().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val events: StateFlow<List<EventEntity>> = g.db.events().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val tasks: StateFlow<List<TaskEntity>> = g.db.tasks().observeActive().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val sync = g.protonSync.state
    val update = g.updater.state

    private val _session = MutableStateFlow(g.sessions.get())
    val session: StateFlow<ProtonSession?> = _session.asStateFlow()

    private val _signIn = MutableStateFlow<SignInState>(SignInState.Idle)
    val signIn: StateFlow<SignInState> = _signIn.asStateFlow()
    private var signInJob: Job? = null

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    // ---- calendar view state -----------------------------------------------------
    val selectedDate = MutableStateFlow(LocalDate.now())
    val visibleMonth = MutableStateFlow(YearMonth.now())

    /** Occurrences for the 6-week grid around the visible month, keyed by date. */
    val monthInstances: StateFlow<Map<LocalDate, List<EventInstance>>> =
        combine(events, calendars, visibleMonth, settings) { ev, cals, month, s ->
            // Previous, visible and next month so swiping between months shows events right away.
            val first = gridStart(month.minusMonths(1), s.weekStartsMonday)
            val last = gridStart(month.plusMonths(1), s.weekStartsMonday).plusDays(41)
            val list = Instances.expand(ev, cals.associateBy { it.id }, first, last, zone)
            val map = HashMap<LocalDate, MutableList<EventInstance>>()
            for (inst in list) {
                var d = maxOf(inst.startDate(zone), first)
                val end = minOf(inst.endDateInclusive(zone), last)
                while (!d.isAfter(end)) { map.getOrPut(d) { ArrayList() } += inst; d = d.plusDays(1) }
            }
            map.mapValues { it.value.toList() }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Next 120 days for the agenda view. */
    val agenda: StateFlow<List<Pair<LocalDate, List<EventInstance>>>> =
        combine(events, calendars) { ev, cals ->
            val today = LocalDate.now(zone)
            val list = Instances.expand(ev, cals.associateBy { it.id }, today, today.plusDays(120), zone)
            val map = sortedMapOf<LocalDate, MutableList<EventInstance>>()
            for (inst in list) map.getOrPut(maxOf(inst.startDate(zone), today)) { ArrayList() } += inst
            map.map { (d, l) -> d to l.toList() }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun gridStart(month: YearMonth, monday: Boolean): LocalDate =
        month.atDay(1).with(TemporalAdjusters.previousOrSame(if (monday) java.time.DayOfWeek.MONDAY else java.time.DayOfWeek.SUNDAY))

    init {
        viewModelScope.launch {
            g.calendars.ensureLocalCalendar()
            if (g.sessions.get() != null) g.protonSync.syncNow()
        }
    }

    // ---- account -----------------------------------------------------------------

    fun startSignIn(open: (String) -> Unit) {
        signInJob?.cancel()
        signInJob = viewModelScope.launch {
            _signIn.value = SignInState.Starting
            try {
                val fork = g.auth.start()
                _signIn.value = SignInState.Waiting(fork.url)
                open(fork.url)
                val s = g.auth.await(fork)
                _session.value = s
                _signIn.value = SignInState.Idle
                g.protonCalendar.clear()
                _messages.tryEmit("Signed in${s.email?.let { " as $it" } ?: ""}. Syncing…")
                g.protonSync.syncNow().onFailure { _messages.tryEmit("Sync failed: ${it.message}") }
            } catch (e: kotlinx.coroutines.CancellationException) {
                _signIn.value = SignInState.Idle
            } catch (e: Exception) {
                _signIn.value = SignInState.Failed(e.message ?: "Sign-in failed")
            }
        }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        _signIn.value = SignInState.Idle
    }

    fun signOut() = viewModelScope.launch {
        g.api.signOut()
        g.protonCalendar.clear()
        for (c in g.db.calendars().all().filter { it.source == com.lamboorg.calendar.data.db.Source.PROTON }) {
            g.db.events().deleteByCalendar(c.id)
            g.db.calendars().delete(c.id)
        }
        _session.value = null
        g.onDataChanged()
    }

    fun syncNow() = viewModelScope.launch {
        if (g.sessions.get() == null) { _messages.tryEmit("Sign in to Proton in Settings to sync"); return@launch }
        g.protonSync.syncNow().onFailure { _messages.tryEmit("Sync failed: ${it.message}") }
        _session.value = g.sessions.get()
    }

    // ---- events ------------------------------------------------------------------

    fun saveEvent(edit: EventEdit) = viewModelScope.launch {
        runCatching { g.calendars.save(edit) }
            .onSuccess { _messages.tryEmit(if (edit.id == null) "Event added" else "Event saved") }
            .onFailure { _messages.tryEmit("Couldn't save: ${it.message}") }
    }

    fun deleteEvent(id: String) = viewModelScope.launch { g.calendars.delete(id); _messages.tryEmit("Event deleted") }
    fun deleteOccurrence(id: String, start: Long) = viewModelScope.launch { g.calendars.deleteOccurrence(id, start); _messages.tryEmit("Occurrence deleted") }
    fun setCalendarVisible(id: String, visible: Boolean) = viewModelScope.launch { g.calendars.setVisible(id, visible) }

    // ---- tasks -------------------------------------------------------------------

    fun addTask(title: String, due: Long?, hasTime: Boolean, remindAt: Long?, notes: String = "") = viewModelScope.launch {
        if (title.isBlank()) return@launch
        g.tasks.add(title, due, hasTime, remindAt, notes)
    }

    fun updateTask(t: TaskEntity) = viewModelScope.launch { g.tasks.update(t) }
    fun setDone(uuid: String, done: Boolean) = viewModelScope.launch { g.tasks.setDone(uuid, done) }
    fun deleteTask(uuid: String) = viewModelScope.launch { g.tasks.delete(uuid) }
    fun restoreTask(uuid: String) = viewModelScope.launch { g.tasks.restore(uuid) }

    /** Turns a parsed sentence into due / reminder times. */
    fun schedule(p: ParsedTask, remind: Boolean): Triple<Long?, Boolean, Long?> {
        val date = p.date ?: return Triple(null, false, null)
        val due = LocalDateTime.of(date, p.time ?: LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()
        val remindAt = if (!remind) null else if (p.time != null) due
        else LocalDateTime.of(date, LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli().takeIf { it > System.currentTimeMillis() }
        return Triple(due, p.time != null, remindAt)
    }

    // ---- voice -------------------------------------------------------------------

    val speech = SpeechInput(app)
    val listening: StateFlow<Listening> = speech.state

    private val _voiceModel = MutableStateFlow<Map<VoiceLang, Float?>>(emptyMap())
    /** Download progress per offline model (null = not downloading). */
    val voiceModel: StateFlow<Map<VoiceLang, Float?>> = _voiceModel.asStateFlow()

    fun voiceModelInstalled(lang: VoiceLang) = VoskModels.installed(getApplication<Application>(), lang)
    fun needsModel(): Boolean = speech.usesOffline(settings.value.voiceEngine) && !voiceModelInstalled(settings.value.voiceLang)

    fun startListening() = speech.start(settings.value.voiceLang, settings.value.voiceEngine)
    fun stopListening() = speech.stop()
    fun cancelListening() = speech.cancel()

    /** Called with the final transcript: creates the task right away. */
    fun addFromSpeech(text: String): ParsedTask {
        speech.reset()
        val parsed = TaskParser.parse(text)
        if (parsed.title.isBlank()) return parsed
        val (due, hasTime, remindAt) = schedule(parsed, settings.value.taskReminderOnVoice)
        viewModelScope.launch { g.tasks.add(parsed.title, due, hasTime, remindAt) }
        return parsed
    }

    /** Creates a task from a parsed sentence and returns it (for "Undo"). */
    suspend fun addParsedNow(p: ParsedTask): TaskEntity {
        val (due, hasTime, remindAt) = schedule(p, settings.value.taskReminderOnVoice)
        return g.tasks.add(p.title, due, hasTime, remindAt)
    }

    fun downloadModel(lang: VoiceLang) = viewModelScope.launch {
        _voiceModel.value = _voiceModel.value + (lang to 0f)
        runCatching {
            VoskModels.download(getApplication<Application>(), g.api.http, lang) { p -> _voiceModel.value = _voiceModel.value + (lang to p) }
        }.onFailure { _messages.tryEmit("Model download failed: ${it.message}") }
            .onSuccess { _messages.tryEmit("${lang.label} offline voice model ready") }
        _voiceModel.value = _voiceModel.value + (lang to null)
    }

    fun deleteModel(lang: VoiceLang) {
        speech.release()
        VoskModels.delete(getApplication<Application>(), lang)
        _voiceModel.value = _voiceModel.value + (lang to null)
    }

    // ---- settings / updates ----------------------------------------------------------

    fun updateSettings(block: (Settings) -> Settings) {
        val before = settings.value
        g.prefs.update(block)
        val after = settings.value
        if (before.mirrorToPhone != after.mirrorToPhone) viewModelScope.launch {
            if (after.mirrorToPhone) g.phone.sync() else g.phone.removeAll()
        }
        if (before.weekStartsMonday != after.weekStartsMonday) visibleMonth.value = visibleMonth.value
    }

    fun checkUpdate() = viewModelScope.launch {
        val r = g.updater.check()
        if (r == null && g.updater.state.value is com.lamboorg.calendar.update.UpdateState.UpToDate) _messages.tryEmit("You're on the latest version")
    }

    fun downloadAndInstall(release: Release, needPermission: () -> Unit) = viewModelScope.launch {
        val f = g.updater.download(release) ?: return@launch
        if (g.updater.canInstall()) g.updater.install(f) else needPermission()
    }

    fun installDownloaded(file: java.io.File, needPermission: () -> Unit) {
        if (g.updater.canInstall()) g.updater.install(file) else needPermission()
    }

    fun toast(msg: String) { _messages.tryEmit(msg) }

    fun refreshSession() { _session.value = g.sessions.get() }

    override fun onCleared() {
        speech.release()
        super.onCleared()
    }
}

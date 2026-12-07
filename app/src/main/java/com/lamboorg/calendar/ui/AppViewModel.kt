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
import kotlinx.coroutines.flow.map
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
    data object Working : SignInState
    data class HumanVerification(val url: String) : SignInState
    data object TwoFactor : SignInState
    data object MailboxPassword : SignInState
    data class Failed(val message: String, val previous: SignInState = Idle) : SignInState
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val g = (app as LamboorgApp).graph
    private val zone: ZoneId get() = ZoneId.systemDefault()

    val settings: StateFlow<Settings> = g.prefs.settings
    val calendars: StateFlow<List<CalendarEntity>> = g.db.calendars().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val events: StateFlow<List<EventEntity>> = g.db.events().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val tasks: StateFlow<List<TaskEntity>> = g.db.tasks().observeActive().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val projects: StateFlow<List<com.lamboorg.calendar.data.db.ProjectEntity>> =
        g.db.projects().observeActive().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val timeEntries: StateFlow<List<com.lamboorg.calendar.data.db.TimeEntryEntity>> =
        g.db.timeEntries().observeActive().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val eventMeta: StateFlow<Map<String, com.lamboorg.calendar.data.db.EventMetaEntity>> =
        g.db.eventMeta().observeAll().map { list -> list.associateBy { it.key } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val synced: StateFlow<com.lamboorg.calendar.data.SyncedSettings> = g.prefs.synced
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
            g.ics.refreshAll()
            g.onDataChanged()
            if (g.sessions.get() != null) g.protonSync.syncNow()
        }
    }

    // ---- account -----------------------------------------------------------------

    private var loginUser = ""
    private var loginPassword = ""

    private fun runLogin(previous: SignInState, block: suspend () -> com.lamboorg.calendar.proton.ProtonLogin.Step) {
        signInJob?.cancel()
        signInJob = viewModelScope.launch {
            _signIn.value = SignInState.Working
            try {
                when (val step = block()) {
                    is com.lamboorg.calendar.proton.ProtonLogin.Step.HumanVerification -> _signIn.value = SignInState.HumanVerification(step.url)
                    com.lamboorg.calendar.proton.ProtonLogin.Step.TwoFactor -> _signIn.value = SignInState.TwoFactor
                    com.lamboorg.calendar.proton.ProtonLogin.Step.MailboxPassword -> _signIn.value = SignInState.MailboxPassword
                    is com.lamboorg.calendar.proton.ProtonLogin.Step.Done -> {
                        loginPassword = ""
                        _session.value = step.session
                        _signIn.value = SignInState.Idle
                        g.protonCalendar.clear()
                        _messages.tryEmit("Signed in${step.session.email?.let { " as $it" } ?: ""}. Syncing…")
                        g.protonSync.syncNow().onFailure { _messages.tryEmit("Sync failed: ${it.message}") }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _signIn.value = SignInState.Failed(e.message ?: "Sign-in failed", previous)
            }
        }
    }

    fun signIn(user: String, password: String) {
        loginUser = user.trim()
        loginPassword = password
        g.login.reset()
        runLogin(SignInState.Idle) { g.login.start(loginUser, loginPassword) }
    }

    fun submitVerification(token: String, type: String) =
        runLogin(SignInState.Idle) { g.login.withVerification(token, type, loginUser, loginPassword) }

    fun submitTwoFactor(code: String) = runLogin(SignInState.TwoFactor) { g.login.submitTwoFactor(code) }
    fun submitMailboxPassword(pw: String) = runLogin(SignInState.MailboxPassword) { g.login.submitMailboxPassword(pw) }

    fun cancelSignIn() {
        signInJob?.cancel()
        g.login.reset()
        loginPassword = ""
        _signIn.value = SignInState.Idle
    }

    fun retryFromFailure() {
        val s = _signIn.value
        _signIn.value = if (s is SignInState.Failed) s.previous else SignInState.Idle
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

    fun addCalendarLink(name: String, url: String) = viewModelScope.launch {
        runCatching { g.ics.add(name, url) }
            .onSuccess { _messages.tryEmit("Added ${it.name}") }
            .onFailure { _messages.tryEmit("Couldn't add the link: ${it.message}") }
    }

    fun removeCalendarLink(id: String) = viewModelScope.launch { g.ics.remove(id) }

    fun syncNow() = viewModelScope.launch {
        g.ics.refreshAll().onFailure { _messages.tryEmit(it.message ?: "Couldn't refresh calendar links") }
        g.onDataChanged()
        if (g.taskSync.enabled()) g.taskSync.syncNow().onFailure { _messages.tryEmit("To-do sync: ${it.message}") }
        if (g.sessions.get() == null) return@launch
        g.protonSync.syncNow().onFailure { _messages.tryEmit("Sync failed: ${it.message}") }
        _session.value = g.sessions.get()
    }

    // ---- events ------------------------------------------------------------------

    fun saveEvent(edit: EventEdit, urgent: Boolean? = null) = viewModelScope.launch {
        runCatching { g.calendars.save(edit) }
            .onSuccess { saved ->
                if (urgent != null) {
                    val meta = g.db.eventMeta().get(saved.uid)
                    if (meta != null || urgent) g.tasks.setEventMeta(saved.uid, meta?.reminderList(), urgent)
                }
                _messages.tryEmit(if (edit.id == null) "Event added" else "Event saved")
            }
            .onFailure { _messages.tryEmit("Couldn't save: ${it.message}") }
    }

    fun deleteEvent(id: String) = viewModelScope.launch { g.calendars.delete(id); _messages.tryEmit("Event deleted") }
    fun deleteOccurrence(id: String, start: Long) = viewModelScope.launch { g.calendars.deleteOccurrence(id, start); _messages.tryEmit("Occurrence deleted") }
    fun setCalendarVisible(id: String, visible: Boolean) = viewModelScope.launch { g.calendars.setVisible(id, visible) }

    // ---- tasks -------------------------------------------------------------------

    fun addTask(title: String, due: Long?, hasTime: Boolean, remindAt: Long?, notes: String = "", projectId: String? = null, urgent: Boolean = false) = viewModelScope.launch {
        if (title.isBlank()) return@launch
        g.tasks.add(title, due, hasTime, remindAt, notes, projectId, urgent)
        _messages.tryEmit("Task added")
    }

    fun addProject(name: String, color: Int) = viewModelScope.launch {
        if (name.isBlank()) return@launch
        g.tasks.addProject(name, color)
    }
    fun updateProject(p: com.lamboorg.calendar.data.db.ProjectEntity) = viewModelScope.launch { g.tasks.updateProject(p) }
    fun deleteProject(uuid: String) = viewModelScope.launch { g.tasks.deleteProject(uuid); _messages.tryEmit("Project deleted; its tasks moved to Inbox") }
    fun moveTask(uuid: String, projectId: String?) = viewModelScope.launch { g.tasks.moveTask(uuid, projectId) }

    fun updateTask(t: TaskEntity) = viewModelScope.launch { g.tasks.update(t) }

    // ---- timer, urgent, synced settings ---------------------------------------------

    fun startTimer(uuid: String) = viewModelScope.launch { g.tasks.startTimer(uuid) }
    fun stopTimer() = viewModelScope.launch { g.tasks.stopTimer() }
    fun deleteTimeEntry(uuid: String) = viewModelScope.launch { g.tasks.deleteEntry(uuid) }

    /** Our own reminders / Urgent for an event (works on read-only calendars, syncs to the PC). */
    fun setEventMeta(uid: String, reminders: List<Int>?, urgent: Boolean) = viewModelScope.launch { g.tasks.setEventMeta(uid, reminders, urgent) }

    fun updateSynced(block: (com.lamboorg.calendar.data.SyncedSettings) -> com.lamboorg.calendar.data.SyncedSettings) = g.tasks.updateSynced(block)

    /** Shows the urgent alarm right away (Settings → Try it). */
    fun testUrgentAlarm() {
        com.lamboorg.calendar.reminders.Notifications.show(
            getApplication(),
            com.lamboorg.calendar.reminders.ReminderItem(
                key = "test:" + System.currentTimeMillis(), at = System.currentTimeMillis(), kind = com.lamboorg.calendar.reminders.ReminderItem.KIND_TASK,
                refId = "", title = "Urgent reminder test", text = "Swipe right to turn it off, left to snooze", urgent = true,
            ),
        )
    }
    fun setDone(uuid: String, done: Boolean) = viewModelScope.launch {
        if (done && settings.value.completionSound) com.lamboorg.calendar.util.Ding.play(getApplication())
        g.tasks.setDone(uuid, done)
    }
    fun deleteTask(uuid: String) = viewModelScope.launch { g.tasks.delete(uuid) }
    fun restoreTask(uuid: String) = viewModelScope.launch { g.tasks.restore(uuid) }

    /** Turns a parsed sentence into due / reminder times (reminder from the synced default). */
    fun schedule(p: ParsedTask): Triple<Long?, Boolean, Long?> {
        val date = p.date ?: return Triple(null, false, null)
        val due = LocalDateTime.of(date, p.time ?: LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()
        return Triple(due, p.time != null, g.tasks.defaultRemind(due))
    }

    // ---- voice -------------------------------------------------------------------

    val speech = SpeechInput(app, systemBroken = { g.prefs.systemSpeechBroken }, markSystemBroken = { g.prefs.systemSpeechBroken = true })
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
        val (due, hasTime, remindAt) = schedule(parsed)
        viewModelScope.launch { g.tasks.add(parsed.title, due, hasTime, remindAt) }
        return parsed
    }

    /** Creates a task from a parsed sentence and returns it (for "Undo"). */
    suspend fun addParsedNow(p: ParsedTask, projectId: String? = null): TaskEntity {
        val (due, hasTime, remindAt) = schedule(p)
        return g.tasks.add(p.title, due, hasTime, remindAt, projectId = projectId)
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

    // ---- to-do sync ----------------------------------------------------------------

    val taskSyncConfig = g.prefs.taskSync
    val taskSyncState = g.taskSync.state
    val lanPeers = g.lan.peers

    fun updateTaskSync(block: (com.lamboorg.calendar.tasks.sync.TaskSyncConfig) -> com.lamboorg.calendar.tasks.sync.TaskSyncConfig) {
        g.prefs.updateTaskSync(block)
        g.lan.restart()
    }

    fun setSyncPassphrase(p: String) {
        g.taskSync.setPassphrase(p)
        g.lan.restart()
        syncTasksNow()
    }

    fun setSyncSecret(secret: String) = g.taskSync.setSecret(secret)

    fun syncTasksNow() = viewModelScope.launch {
        if (!g.taskSync.hasPassphrase()) { _messages.tryEmit("Set a sync passphrase first"); return@launch }
        g.taskSync.syncNow()
            .onSuccess { _messages.tryEmit("To-dos synced") }
            .onFailure { _messages.tryEmit("To-do sync: ${it.message}") }
    }

    fun toast(msg: String) { _messages.tryEmit(msg) }

    fun refreshSession() { _session.value = g.sessions.get() }

    override fun onCleared() {
        speech.release()
        super.onCleared()
    }
}

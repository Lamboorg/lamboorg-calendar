package com.lamboorg.calendar

import android.app.Application
import android.content.Context
import com.lamboorg.calendar.calendar.CalendarRepository
import com.lamboorg.calendar.data.Prefs
import com.lamboorg.calendar.data.SecureStore
import com.lamboorg.calendar.data.db.AppDatabase
import com.lamboorg.calendar.phone.PhoneCalendarBridge
import com.lamboorg.calendar.proton.ProtonApi
import com.lamboorg.calendar.proton.ProtonAuth
import com.lamboorg.calendar.proton.ProtonCalendarService
import com.lamboorg.calendar.proton.ProtonKeyring
import com.lamboorg.calendar.proton.SessionStore
import com.lamboorg.calendar.reminders.Notifications
import com.lamboorg.calendar.reminders.ReminderScheduler
import com.lamboorg.calendar.sync.ProtonSync
import com.lamboorg.calendar.sync.SyncWorker
import com.lamboorg.calendar.tasks.TaskRepository
import com.lamboorg.calendar.update.UpdateWorker
import com.lamboorg.calendar.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Hand-wired dependencies; one instance per process. */
class AppGraph(val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs = Prefs(context)
    val secure = SecureStore(context)
    val db = AppDatabase.create(context)
    val sessions = SessionStore(secure)
    val api = ProtonApi({ prefs.current.apiBase }, sessions)
    val auth = ProtonAuth(api, sessions)
    val keyring = ProtonKeyring(api, sessions)
    val protonCalendar = ProtonCalendarService(api, keyring)
    val reminders = ReminderScheduler(this)
    val phone = PhoneCalendarBridge(this)
    val calendars = CalendarRepository(this)
    val tasks = TaskRepository(this)
    val protonSync = ProtonSync(this)
    val updater = Updater(this)

    /** Call after any change to events or tasks: alarms, phone calendar, server. */
    fun onDataChanged(pushToServer: Boolean = false) {
        scope.launch {
            runCatching { reminders.reschedule() }
            runCatching { if (prefs.current.mirrorToPhone) phone.sync() }
        }
        if (pushToServer && sessions.get() != null) SyncWorker.runNow(context)
    }
}

class LamboorgApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        instance = this
        Notifications.createChannels(this)
        graph.scope.launch {
            graph.calendars.ensureLocalCalendar()
            runCatching { graph.reminders.reschedule() }
        }
        SyncWorker.schedulePeriodic(this)
        UpdateWorker.schedule(this)
    }

    companion object {
        lateinit var instance: LamboorgApp
            private set
        val graph: AppGraph get() = instance.graph
    }
}

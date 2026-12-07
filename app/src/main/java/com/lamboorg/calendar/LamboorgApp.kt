package com.lamboorg.calendar

import android.app.Application
import android.content.Context
import com.lamboorg.calendar.calendar.CalendarRepository
import com.lamboorg.calendar.calendar.IcsCalendars
import com.lamboorg.calendar.data.Prefs
import com.lamboorg.calendar.data.SecureStore
import com.lamboorg.calendar.data.db.AppDatabase
import com.lamboorg.calendar.phone.PhoneCalendarBridge
import com.lamboorg.calendar.proton.ProtonApi
import com.lamboorg.calendar.proton.ProtonLogin
import com.lamboorg.calendar.proton.ProtonCalendarService
import com.lamboorg.calendar.proton.ProtonKeyring
import com.lamboorg.calendar.proton.SessionStore
import com.lamboorg.calendar.reminders.Notifications
import com.lamboorg.calendar.reminders.ReminderScheduler
import com.lamboorg.calendar.sync.ProtonSync
import com.lamboorg.calendar.sync.SyncWorker
import com.lamboorg.calendar.tasks.TaskRepository
import com.lamboorg.calendar.tasks.sync.LanSync
import com.lamboorg.calendar.tasks.sync.TaskSync
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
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
    val login = ProtonLogin(api, sessions)
    val keyring = ProtonKeyring(api, sessions)
    val protonCalendar = ProtonCalendarService(api, keyring)
    val reminders = ReminderScheduler(this)
    val phone = PhoneCalendarBridge(this)
    val calendars = CalendarRepository(this)
    val tasks = TaskRepository(this)
    val protonSync = ProtonSync(this)
    val updater = Updater(this)
    val taskSync = TaskSync(this)
    val ics = IcsCalendars(this)
    val lan = LanSync(this)

    /** Call after any change to events or tasks: alarms, phone calendar, server. */
    fun onDataChanged(pushToServer: Boolean = false, tasksChanged: Boolean = false) {
        scope.launch {
            runCatching { reminders.reschedule() }
            runCatching { if (prefs.current.mirrorToPhone) phone.sync() }
        }
        if (pushToServer && sessions.get() != null) SyncWorker.runNow(context)
        if (tasksChanged) taskSync.requestSync()
    }
}

class LamboorgApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        com.lamboorg.calendar.util.Ding.preload(this)
        graph = AppGraph(this)
        instance = this
        Notifications.createChannels(this)
        graph.scope.launch {
            graph.calendars.ensureLocalCalendar()
            runCatching { graph.reminders.reschedule() }
        }
        SyncWorker.schedulePeriodic(this)
        UpdateWorker.schedule(this)
        // Local-network to-do sync runs while the app is open.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                graph.lan.start()
                graph.taskSync.requestSync(1000)
            }
            override fun onStop(owner: LifecycleOwner) { graph.lan.stop() }
        })
    }

    companion object {
        lateinit var instance: LamboorgApp
            private set
        val graph: AppGraph get() = instance.graph
    }
}

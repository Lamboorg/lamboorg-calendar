package com.lamboorg.mail

import android.app.Application
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.lamboorg.mail.core.Images
import com.lamboorg.mail.core.MailRepository
import com.lamboorg.mail.data.MailDb
import com.lamboorg.mail.data.Prefs
import com.lamboorg.mail.data.SecureStore
import com.lamboorg.mail.notify.Notifier
import com.lamboorg.mail.notify.Poller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class Graph(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs = Prefs(app)
    val secure = SecureStore(app)
    val db = MailDb.create(app)
    val repo = MailRepository(app, db, prefs, secure)
    val images = Images(app, repo)
    val notifier = Notifier(app, repo)
    val assistant = com.lamboorg.mail.assistant.Assistant(app, scope)

    val inForeground: Boolean
        get() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
}

class MailApp : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
        graph.notifier.createChannels()
        graph.scope.launch { graph.db.accounts().all().forEach { graph.notifier.ensureChannel(it) } }
        Poller.schedule(this)
    }
}

val android.content.Context.graph: Graph get() = (applicationContext as MailApp).graph

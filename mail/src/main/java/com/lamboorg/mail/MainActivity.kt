package com.lamboorg.mail

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.lamboorg.mail.ui.MailViewModel
import com.lamboorg.mail.ui.Root

class MainActivity : ComponentActivity() {
    private val vm: MailViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { Root(vm) }
        handle(intent)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { vm.onForeground() }
            override fun onStop(owner: LifecycleOwner) { vm.onBackground() }
        })
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        val account = intent.getStringExtra(EXTRA_ACCOUNT)
        val thread = intent.getStringExtra(EXTRA_THREAD)
        if (account != null && thread != null) {
            vm.openFromNotification(account, thread, intent.getStringExtra(EXTRA_MESSAGE))
            intent.removeExtra(EXTRA_THREAD)
        } else if (account != null) {
            vm.selectAccount(account)
        }
        if (intent.action == Intent.ACTION_SENDTO || intent.action == Intent.ACTION_VIEW) {
            val to = intent.data?.schemeSpecificPart?.substringBefore('?')
            if (intent.data?.scheme == "mailto" && !to.isNullOrBlank()) {
                vm.compose(to = to.split(',').map { com.lamboorg.mail.core.MailAddress("", it.trim()) })
            }
        }
    }

    companion object {
        const val EXTRA_ACCOUNT = "account"
        const val EXTRA_THREAD = "thread"
        const val EXTRA_MESSAGE = "message"
    }
}

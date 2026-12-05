package com.lamboorg.calendar

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.calendar.data.ThemeMode
import com.lamboorg.calendar.ui.AppViewModel
import com.lamboorg.calendar.ui.OpenRequest
import com.lamboorg.calendar.ui.Root
import com.lamboorg.calendar.ui.theme.LamboorgTheme
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val openRequest = MutableStateFlow<OpenRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            val dark = when (settings.theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            LamboorgTheme(settings.theme) { Root(vm, openRequest) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.refreshSession()
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        when {
            intent.hasExtra(EXTRA_OPEN_DATE) ->
                openRequest.value = OpenRequest.Date(runCatching { LocalDate.parse(intent.getStringExtra(EXTRA_OPEN_DATE)) }.getOrDefault(LocalDate.now()))
            intent.hasExtra(EXTRA_OPEN_TASKS) -> openRequest.value = OpenRequest.Tasks
            intent.hasExtra(EXTRA_OPEN_UPDATE) -> openRequest.value = OpenRequest.Update
        }
        intent.removeExtra(EXTRA_OPEN_DATE)
        intent.removeExtra(EXTRA_OPEN_TASKS)
        intent.removeExtra(EXTRA_OPEN_UPDATE)
    }

    companion object {
        const val EXTRA_OPEN_DATE = "open_date"
        const val EXTRA_OPEN_TASKS = "open_tasks"
        const val EXTRA_OPEN_UPDATE = "open_update"
    }
}

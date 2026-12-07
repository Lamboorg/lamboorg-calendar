@file:OptIn(ExperimentalMaterial3Api::class)

package com.lamboorg.mail.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.mail.ui.components.TextAction
import com.lamboorg.mail.ui.screens.AddAccountScreen
import com.lamboorg.mail.ui.screens.ComposeScreen
import com.lamboorg.mail.ui.screens.ContactsScreen
import com.lamboorg.mail.ui.screens.MailboxScreen
import com.lamboorg.mail.ui.screens.ReaderScreen
import com.lamboorg.mail.ui.screens.SettingsScreen
import com.lamboorg.mail.ui.theme.L
import com.lamboorg.mail.ui.theme.LamboorgTheme
import kotlinx.coroutines.delay

@Composable
fun Root(vm: MailViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val stack by vm.stack.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    LamboorgTheme(settings.theme) {
        val c = L.colors
        BackHandler(enabled = stack.size > 1) { vm.back() }
        Box(Modifier.fillMaxSize().background(c.page)) {
            val top = stack.last()
            val noAccounts = accounts.isEmpty()
            AnimatedContent(
                targetState = if (noAccounts && top !is Screen.AddAccount) Screen.AddAccount else top,
                transitionSpec = {
                    val forward = stack.size > 1 && targetState != Screen.Mailbox
                    if (forward) {
                        (slideInHorizontally(tween(260)) { it / 5 } + fadeIn(tween(200))) togetherWith fadeOut(tween(160))
                    } else {
                        fadeIn(tween(200)) togetherWith (slideOutHorizontally(tween(240)) { it / 5 } + fadeOut(tween(180)))
                    }
                },
                label = "screen",
            ) { screen ->
                when (screen) {
                    Screen.Mailbox -> MailboxScreen(vm)
                    is Screen.Reader -> ReaderScreen(vm, screen)
                    Screen.Compose -> ComposeScreen(vm)
                    Screen.Settings -> SettingsScreen(vm)
                    Screen.AddAccount -> AddAccountScreen(vm, canGoBack = !noAccounts)
                    Screen.Contacts -> ContactsScreen(vm)
                }
            }
            ToastHost(vm)
        }
    }
}

/** Short messages at the top: about 2 s (longer with an action), swipe away to dismiss. */
@Composable
private fun ToastHost(vm: MailViewModel) {
    val c = L.colors
    var current by remember { mutableStateOf<Toast?>(null) }
    var serial by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        vm.toasts.collect { t ->
            current = t
            serial++
        }
    }
    LaunchedEffect(serial) {
        val t = current ?: return@LaunchedEffect
        delay(if (t.long) 6000 else if (t.actionLabel != null) 4000 else 2000)
        if (current === t) current = null
    }
    Box(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = current != null,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
        ) {
            val t = current
            if (t != null) {
                val state = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
                    if (v != SwipeToDismissBoxValue.Settled) { current = null; true } else false
                })
                SwipeToDismissBox(state, backgroundContent = {}, modifier = Modifier.padding(horizontal = 14.dp)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .shadow(10.dp, RoundedCornerShape(16.dp))
                            .clip(RoundedCornerShape(16.dp))
                            .background(c.tooltipBg)
                            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            t.text, color = c.tooltipFg, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                            maxLines = 3, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                        )
                        if (t.actionLabel != null) {
                            Spacer(Modifier.width(8.dp))
                            TextAction(t.actionLabel, { t.action?.invoke(); current = null }, color = c.tooltipFg)
                        }
                    }
                }
            }
        }
    }
}

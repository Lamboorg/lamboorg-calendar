package com.lamboorg.calendar.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AlarmOff
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowLeft
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowRight
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lamboorg.calendar.LamboorgApp
import com.lamboorg.calendar.reminders.AlarmReceiver
import com.lamboorg.calendar.reminders.Notifications
import com.lamboorg.calendar.reminders.ReminderItem
import com.lamboorg.calendar.ui.theme.LamboorgTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-screen alarm for Urgent reminders: shows over the lock screen, the notification keeps
 * ringing until you swipe the knob right (turn off) or left (snooze 5/10 min).
 */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        render(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        render(intent)
    }

    private fun render(i: Intent) {
        val g = (application as LamboorgApp).graph
        val key = i.getStringExtra(AlarmReceiver.EXTRA_KEY) ?: return finish()
        val snoozeDefault = g.prefs.synced.value.snoozeMinutes
        setContent {
            LamboorgTheme(g.prefs.current.theme) {
                AlarmScreen(
                    title = i.getStringExtra(AlarmReceiver.EXTRA_TITLE).orEmpty(),
                    text = i.getStringExtra(AlarmReceiver.EXTRA_TEXT).orEmpty(),
                    whenMs = i.getLongExtra(AlarmReceiver.EXTRA_WHEN, System.currentTimeMillis()),
                    isTask = i.getStringExtra(AlarmReceiver.EXTRA_KIND) == ReminderItem.KIND_TASK,
                    color = if (i.hasExtra(AlarmReceiver.EXTRA_COLOR)) Color(i.getIntExtra(AlarmReceiver.EXTRA_COLOR, 0)) else Color(0xFFE11D2E),
                    snoozeDefault = if (snoozeDefault <= 5) 5 else 10,
                    onAction = { action, minutes -> act(i, key, action, minutes) },
                )
            }
        }
    }

    private fun act(src: Intent, key: String, action: String, minutes: Int) {
        val b = Intent(this, AlarmReceiver::class.java).apply {
            this.action = action
            putExtras(src)
            putExtra(AlarmReceiver.EXTRA_KEY, key)
            putExtra(AlarmReceiver.EXTRA_MINUTES, minutes)
            putExtra(AlarmReceiver.EXTRA_URGENT, true)
        }
        Notifications.cancel(this, key)
        sendBroadcast(b)
        finish()
    }
}

@Composable
private fun AlarmScreen(
    title: String,
    text: String,
    whenMs: Long,
    isTask: Boolean,
    color: Color,
    snoozeDefault: Int,
    onAction: (String, Int) -> Unit,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var snooze by remember { mutableIntStateOf(snoozeDefault) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val zone = ZoneId.systemDefault()
    val clock = Instant.ofEpochMilli(now).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
    val whenText = Instant.ofEpochMilli(whenMs).atZone(zone).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.radialGradient(listOf(color.copy(alpha = 0.55f), Color.Black), radius = 1400f))
            .padding(horizontal = 24.dp, vertical = 40.dp),
    ) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.14f)).padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.NotificationsActive, null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (isTask) "URGENT TASK" else "URGENT EVENT", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            }
            Spacer(Modifier.height(24.dp))
            Text(clock, color = Color.White, fontSize = 84.sp, fontWeight = FontWeight.ExtraLight)
            Spacer(Modifier.height(12.dp))
            Text(title.ifBlank { "Reminder" }, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, lineHeight = 36.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                if (isTask) text else "${if (whenMs > now) "Starts" else "Started"} $whenText · $text",
                color = Color.White.copy(alpha = 0.72f), fontSize = 16.sp, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(36.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(5, 10).forEach { m ->
                    val on = snooze == m
                    Text(
                        "Snooze $m min",
                        color = if (on) Color.Black else Color.White,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) Color.White else Color.White.copy(alpha = 0.12f))
                            .clickable { snooze = m }.padding(horizontal = 16.dp, vertical = 9.dp),
                    )
                }
            }
            Spacer(Modifier.height(28.dp))
            SwipeSlider(snooze, onDismiss = { onAction(AlarmReceiver.ACTION_DISMISS, snooze) }, onSnooze = { onAction(AlarmReceiver.ACTION_SNOOZE, snooze) })
            if (isTask) {
                Spacer(Modifier.height(18.dp))
                Row(
                    Modifier.clip(RoundedCornerShape(50)).clickable { onAction(AlarmReceiver.ACTION_DONE, snooze) }.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Check, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Mark task as done", color = Color.White.copy(alpha = 0.8f), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun SwipeSlider(snooze: Int, onDismiss: () -> Unit, onSnooze: () -> Unit) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    var done by remember { mutableStateOf(false) }
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(78.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        val knob = 64.dp
        val limit = with(LocalDensity.current) { (maxWidth / 2 - knob / 2 - 7.dp).toPx() }
        val progress = (offset.value / limit).coerceIn(-1f, 1f)
        // Fill showing which way you're going.
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
                if (progress < 0) Box(Modifier.fillMaxHeight().fillMaxWidth(-progress).background(Color(0x59FFC850)))
            }
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                if (progress > 0) Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Color(0x5950DC96)))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.KeyboardDoubleArrowLeft, null, tint = Color.White.copy(alpha = 0.6f))
            Text("Snooze $snooze", color = Color.White.copy(alpha = 0.6f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            Text("Turn off", color = Color.White.copy(alpha = 0.6f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Icon(Icons.Rounded.KeyboardDoubleArrowRight, null, tint = Color.White.copy(alpha = 0.6f))
        }
        Box(
            Modifier
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .size(knob)
                .clip(CircleShape)
                .background(Color.White)
                .pointerInput(limit) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            val p = offset.value / limit
                            when {
                                done -> Unit
                                p >= 0.8f -> { done = true; onDismiss() }
                                p <= -0.8f -> { done = true; onSnooze() }
                                else -> scope.launch { offset.animateTo(0f, spring(dampingRatio = 0.6f)) }
                            }
                        },
                        onDragCancel = { scope.launch { offset.animateTo(0f) } },
                    ) { change, dx ->
                        change.consume()
                        scope.launch { offset.snapTo((offset.value + dx).coerceIn(-limit, limit)) }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (progress < -0.2f) Icons.Rounded.AlarmOff else Icons.Rounded.NotificationsActive, null, tint = Color.Black, modifier = Modifier.size(28.dp))
        }
    }
}

package com.lamboorg.calendar.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.calendar.tasks.sync.SyncMethod
import com.lamboorg.calendar.ui.AppViewModel
import com.lamboorg.calendar.ui.Fmt
import com.lamboorg.calendar.ui.SignInState
import com.lamboorg.calendar.ui.components.Divider
import com.lamboorg.calendar.ui.components.IconBtn
import com.lamboorg.calendar.ui.components.LSwitch
import com.lamboorg.calendar.ui.components.OledButton
import com.lamboorg.calendar.ui.components.PlainField
import com.lamboorg.calendar.ui.components.Segmented
import com.lamboorg.calendar.ui.components.SettingRow
import com.lamboorg.calendar.ui.components.SoftButton
import com.lamboorg.calendar.ui.components.TextAction
import com.lamboorg.calendar.ui.theme.Inter
import com.lamboorg.calendar.ui.theme.L

// =====================================================================================
// Proton sign-in
// =====================================================================================

@Composable
fun ProtonSignIn(vm: AppViewModel, state: SignInState) {
    val c = L.colors
    var user by rememberSaveable { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var mailbox by remember { mutableStateOf("") }
    val shown = if (state is SignInState.Failed) state.previous else state

    Column(Modifier.padding(16.dp)) {
        when (shown) {
            SignInState.TwoFactor -> {
                Text("Two-factor code", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text("Enter the 6-digit code from your authenticator app.", color = c.text3, fontSize = 13.sp)
                SecretField(code, { code = it.filter { ch -> ch.isDigit() }.take(8) }, "123456", numeric = true, reveal = true)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OledButton("Verify", { vm.submitTwoFactor(code); code = "" }, enabled = code.length >= 6, modifier = Modifier.weight(1f))
                    SoftButton("Cancel", { vm.cancelSignIn() })
                }
            }
            SignInState.MailboxPassword -> {
                Text("Mailbox password", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text("Your account uses a second password to unlock your data.", color = c.text3, fontSize = 13.sp)
                SecretField(mailbox, { mailbox = it }, "Mailbox password")
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OledButton("Unlock", { vm.submitMailboxPassword(mailbox); mailbox = "" }, enabled = mailbox.isNotEmpty(), modifier = Modifier.weight(1f))
                    SoftButton("Cancel", { vm.cancelSignIn() })
                }
            }
            SignInState.Working -> {
                Text("Signing in…", color = c.text2, fontSize = 15.sp)
                Spacer(Modifier.height(10.dp))
                SoftButton("Cancel", { vm.cancelSignIn() })
            }
            is SignInState.HumanVerification -> {
                Text("Proton wants to check you're human. Finish the check in the window that opened.", color = c.text2, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                SoftButton("Cancel", { vm.cancelSignIn() })
            }
            else -> {
                Text("Sign in to use your Proton Calendar here, end-to-end encrypted.", color = c.text2, fontSize = 14.sp)
                Text(
                    "Your password stays on this phone: Proton only receives a cryptographic proof (SRP), the same as on proton.me.",
                    color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp),
                )
                PlainField(user, { user = it }, "Proton email or username")
                SecretField(pass, { pass = it }, "Password")
                Spacer(Modifier.height(14.dp))
                OledButton(
                    "Sign in", { vm.signIn(user, pass); pass = "" },
                    icon = Icons.Rounded.Lock, enabled = user.isNotBlank() && pass.isNotEmpty(), modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (state is SignInState.Failed) {
            Text(state.message, color = c.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        }
    }

    if (state is SignInState.HumanVerification) {
        HumanVerificationDialog(state.url, onToken = { token, type -> vm.submitVerification(token, type) }, onDismiss = { vm.cancelSignIn() })
    }
}

@Composable
fun SecretField(value: String, onChange: (String) -> Unit, placeholder: String, numeric: Boolean = false, reveal: Boolean = false) {
    val c = L.colors
    var visible by remember { mutableStateOf(reveal) }
    TextField(
        value = value,
        onValueChange = onChange,
        placeholder = { Text(placeholder, color = c.text3) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.NumberPassword else KeyboardType.Password),
        trailingIcon = if (reveal) null else {
            {
                IconButton({ visible = !visible }) {
                    Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (visible) "Hide" else "Show", tint = c.text3)
                }
            }
        },
        textStyle = TextStyle(color = c.text, fontSize = 15.sp, fontFamily = Inter),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = c.borderStrong, unfocusedIndicatorColor = c.border, cursorColor = c.text,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

private const val HV_LISTENER = """
window.addEventListener('message', function (e) {
  if (!/^https:\/\/([a-z0-9-]+\.)*(proton\.me|protonmail\.com)$/.test(e.origin)) return;
  var d = e.data;
  if (typeof d === 'string') { try { d = JSON.parse(d); } catch (x) { return; } }
  if (!d) return;
  if (d.type === 'pm_captcha' && d.token) { LamboorgHV.onToken(String(d.token), 'captcha'); }
  else if (d.type === 'HUMAN_VERIFICATION_SUCCESS' && d.payload && d.payload.token) {
    LamboorgHV.onToken(String(d.payload.token), String(d.payload.type || 'captcha'));
  }
});
"""

private fun isProtonHost(host: String?): Boolean =
    host != null && (host == "proton.me" || host.endsWith(".proton.me") || host == "protonmail.com" || host.endsWith(".protonmail.com"))

/** Proton's own verification page (captcha, email or SMS code) in a locked-down WebView. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HumanVerificationDialog(url: String, onToken: (String, String) -> Unit, onDismiss: () -> Unit) {
    val c = L.colors
    val currentOnToken by rememberUpdatedState(onToken)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(c.page).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                IconBtn(Icons.Rounded.Close, "Close", onDismiss)
                Text("Proton verification", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        addJavascriptInterface(object {
                            @JavascriptInterface
                            fun onToken(token: String, type: String) {
                                post { currentOnToken(token, type) }
                            }
                        }, "LamboorgHV")
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                !(request.url.scheme == "https" && isProtonHost(request.url.host))

                            override fun onPageFinished(view: WebView, url: String?) {
                                view.evaluateJavascript(HV_LISTENER, null)
                            }
                        }
                        loadUrl(url)
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }
}

// =====================================================================================
// To-do sync
// =====================================================================================

@Composable
fun TaskSyncCard(vm: AppViewModel) {
    val c = L.colors
    val ctx = LocalContext.current
    val cfg by vm.taskSyncConfig.collectAsStateWithLifecycle()
    val st by vm.taskSyncState.collectAsStateWithLifecycle()
    val peers by vm.lanPeers.collectAsStateWithLifecycle()
    var tick by remember { mutableIntStateOf(0) }
    val hasPass = tick.let { vm.g.taskSync.hasPassphrase() }
    var editPass by remember { mutableStateOf(false) }
    var url by remember(cfg.method) { mutableStateOf(cfg.url) }
    var user by remember(cfg.method) { mutableStateOf(cfg.user) }
    var secret by remember(cfg.method) { mutableStateOf("") }

    fun useFile(uri: Uri?) {
        uri ?: return
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        val name = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur -> if (cur.moveToFirst()) cur.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        vm.updateTaskSync { it.copy(method = SyncMethod.FILE, fileUri = uri.toString(), fileName = name) }
        vm.syncTasksNow()
    }
    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { useFile(it) }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { useFile(it) }

    com.lamboorg.calendar.ui.components.Card {
        SettingRow(
            "Passphrase",
            if (hasPass) "Set. Use the same passphrase on every device." else "Set this first. It encrypts your to-dos on the phone; servers only ever see scrambled data.",
            trailing = { TextAction(if (hasPass) "Change" else "Set", { editPass = true }) },
        )
        Divider()
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("Sync through", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            Segmented(
                listOf(SyncMethod.OFF to "Off", SyncMethod.WEBDAV to "WebDAV", SyncMethod.SERVER to "Server", SyncMethod.FILE to "File"),
                cfg.method,
                { m -> vm.updateTaskSync { it.copy(method = m) } },
            )
            when (cfg.method) {
                SyncMethod.WEBDAV, SyncMethod.SERVER -> {
                    val dav = cfg.method == SyncMethod.WEBDAV
                    Text(
                        if (dav) "Nextcloud, ownCloud or any WebDAV server. Point it at a file, e.g. https://cloud.example.com/remote.php/dav/files/USER/lamboorg-tasks.lmb"
                        else "A Cloudflare Worker or your own server, both in the server/ folder of the GitHub repo. e.g. https://lamboorg-sync.you.workers.dev/tasks",
                        color = c.text3, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp),
                    )
                    PlainField(url, { url = it }, "https://…")
                    if (dav) PlainField(user, { user = it }, "Username")
                    SecretField(secret, { secret = it }, if (dav) (if (vm.g.taskSync.hasSecret()) "Password (saved)" else "Password") else (if (vm.g.taskSync.hasSecret()) "Token (saved)" else "Token"))
                    Spacer(Modifier.height(10.dp))
                    SoftButton("Save", {
                        vm.updateTaskSync { it.copy(url = url.trim(), user = user.trim()) }
                        if (secret.isNotEmpty()) { vm.setSyncSecret(secret); secret = "" }
                        vm.syncTasksNow()
                    })
                }
                SyncMethod.FILE -> {
                    Text(
                        "A file you pick with Android's file picker: a Syncthing folder, this phone's storage, or a cloud app that offers its files to other apps.",
                        color = c.text3, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp),
                    )
                    if (cfg.fileName.isNotEmpty()) Text("Using: ${cfg.fileName}", color = c.text, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SoftButton("New file", { createFile.launch("lamboorg-tasks.lmb") })
                        SoftButton("Existing file", { openFile.launch(arrayOf("*/*")) })
                    }
                }
                SyncMethod.OFF -> {}
            }
        }
        Divider()
        SettingRow(
            "Local network",
            "Sync directly with other Lamboorg devices on the same Wi-Fi while the app is open." +
                if (cfg.lan) (if (peers.isEmpty()) "\nNo other devices found yet." else "\nNearby: " + peers.joinToString(", ") { it.name }) else "",
            trailing = { LSwitch(cfg.lan, { on -> vm.updateTaskSync { it.copy(lan = on) } }) },
        )
        Divider()
        Row(Modifier.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            SoftButton(if (st.running) "Syncing…" else "Sync to-dos", { vm.syncTasksNow() }, icon = Icons.Rounded.Sync)
            Spacer(Modifier.padding(start = 10.dp))
            Text(
                st.error ?: ("Last sync: " + Fmt.ago(st.lastSync)),
                color = if (st.error != null) c.danger else c.text3, fontSize = 12.sp, modifier = Modifier.weight(1f),
            )
        }
    }

    if (editPass) PassphraseDialog(
        onSave = { vm.setSyncPassphrase(it); editPass = false; tick++ },
        onDismiss = { editPass = false },
    )
}

@Composable
private fun PassphraseDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val c = L.colors
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    val error = when {
        a.isNotEmpty() && a.length < 8 -> "At least 8 characters"
        b.isNotEmpty() && a != b -> "Doesn't match"
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.page,
        title = { Text("Sync passphrase") },
        text = {
            Column {
                Text(
                    "Use the same passphrase on every device. Nobody can recover it for you; if it's lost, set a new one (your to-dos on each device stay).",
                    color = c.text3, fontSize = 13.sp,
                )
                SecretField(a, { a = it }, "Passphrase")
                SecretField(b, { b = it }, "Repeat")
                error?.let { Text(it, color = c.danger, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
            }
        },
        confirmButton = { TextAction("Save", { if (a.length >= 8 && a == b) onSave(a) }) },
        dismissButton = { TextAction("Cancel", onDismiss) },
    )
}

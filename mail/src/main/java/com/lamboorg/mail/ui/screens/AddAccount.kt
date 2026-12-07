package com.lamboorg.mail.ui.screens

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.mail.ui.MailViewModel
import com.lamboorg.mail.ui.SignInState
import com.lamboorg.mail.ui.VerificationActivity
import com.lamboorg.mail.ui.components.IconBtn
import com.lamboorg.mail.ui.components.OledButton
import com.lamboorg.mail.ui.components.Segmented
import com.lamboorg.mail.ui.components.Chip
import com.lamboorg.mail.core.ImapPresets
import com.lamboorg.mail.data.AccountEntity
import com.lamboorg.mail.data.AccountKind
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import com.lamboorg.mail.ui.components.TextAction
import com.lamboorg.mail.ui.theme.BrandStyle
import com.lamboorg.mail.ui.theme.Inter
import com.lamboorg.mail.ui.theme.L

@Composable
fun AddAccountScreen(vm: MailViewModel, canGoBack: Boolean) {
    val c = L.colors
    val state by vm.signIn.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var mailbox by remember { mutableStateOf("") }
    var showPw by remember { mutableStateOf(false) }
    var imapMode by rememberSaveable { mutableStateOf(false) }

    val verify = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val token = res.data?.getStringExtra(VerificationActivity.EXTRA_TOKEN)
        if (res.resultCode == Activity.RESULT_OK && token != null) {
            vm.submitVerification(token, res.data?.getStringExtra(VerificationActivity.EXTRA_TYPE) ?: "captcha")
        } else vm.cancelSignIn()
    }
    LaunchedEffect(state) {
        val s = state
        if (s is SignInState.HumanVerification) verify.launch(VerificationActivity.intent(ctx, s.url))
    }

    Column(
        Modifier.fillMaxSize().background(c.page).statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()),
    ) {
        Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (canGoBack) IconBtn(Icons.Rounded.ArrowBack, "Back", { vm.cancelSignIn(); vm.back() }, tint = c.text)
        }
        Column(Modifier.padding(horizontal = 28.dp)) {
            Spacer(Modifier.height(if (canGoBack) 8.dp else 40.dp))
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(Brush.linearGradient(listOf(Color(0xFF2A2A2E), Color.Black))),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Lock, null, tint = Color.White, modifier = Modifier.size(30.dp)) }
            Spacer(Modifier.height(20.dp))
            Text("LAMBOORG MAIL", style = BrandStyle, color = c.text)
            Text(
                if (canGoBack) "Add a Proton account" else "Your mail, encrypted,\nwith notifications that work.",
                color = c.text, fontSize = 26.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp, modifier = Modifier.padding(top = 10.dp),
            )
            Text(
                "Sign in with Proton. Your password never leaves this phone: Proton only gets a cryptographic proof, same as on proton.me.",
                color = c.text3, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 10.dp),
            )
            Spacer(Modifier.height(22.dp))
            Segmented(listOf(false to "Proton", true to "Gmail & others"), imapMode, { imapMode = it; vm.cancelSignIn() })
            Spacer(Modifier.height(18.dp))

            if (imapMode) {
                ImapForm(vm)
            } else when (state) {
                SignInState.TwoFactor -> {
                    Text("Two-factor code", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text("Enter the 6-digit code from your authenticator app.", color = c.text3, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                    Field(code, { code = it.filter { ch -> ch.isDigit() }.take(8) }, "123456", keyboard = KeyboardType.NumberPassword, big = true)
                    Spacer(Modifier.height(16.dp))
                    OledButton("Verify", { vm.submitTwoFactor(code); code = "" }, enabled = code.length >= 6, modifier = Modifier.fillMaxWidth())
                }
                SignInState.MailboxPassword -> {
                    Text("Mailbox password", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text("Your account uses a second password to unlock your mail.", color = c.text3, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                    Field(mailbox, { mailbox = it }, "Mailbox password", password = !showPw, onTogglePw = { showPw = !showPw })
                    Spacer(Modifier.height(16.dp))
                    OledButton("Unlock", { vm.submitMailboxPassword(mailbox); mailbox = "" }, enabled = mailbox.isNotEmpty(), modifier = Modifier.fillMaxWidth())
                }
                else -> {
                    Field(user, { user = it.trim() }, "Email or username", keyboard = KeyboardType.Email)
                    Spacer(Modifier.height(10.dp))
                    Field(password, { password = it }, "Password", password = !showPw, onTogglePw = { showPw = !showPw })
                    Spacer(Modifier.height(18.dp))
                    OledButton(
                        "Sign in with Proton",
                        { vm.signIn(user, password) },
                        enabled = user.isNotBlank() && password.isNotEmpty() && state != SignInState.Working,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (!imapMode && state == SignInState.Working) {
                Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = c.text2, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Signing in and unlocking your keys…", color = c.text2, fontSize = 14.sp)
                }
            }
            (state as? SignInState.Error)?.takeIf { !imapMode }?.let { e ->
                Text(e.message, color = c.danger, fontSize = 14.sp, modifier = Modifier.padding(top = 16.dp))
            }
            if (!imapMode && (state == SignInState.TwoFactor || state == SignInState.MailboxPassword)) {
                TextAction("Start over", { vm.cancelSignIn() }, color = c.text2, modifier = Modifier.padding(top = 10.dp))
            }
            Spacer(Modifier.height(36.dp))
        }
    }
}

@Composable
private fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    keyboard: KeyboardType = KeyboardType.Text,
    password: Boolean = false,
    onTogglePw: (() -> Unit)? = null,
    big: Boolean = false,
) {
    val c = L.colors
    TextField(
        value = value,
        onValueChange = onChange,
        placeholder = { Text(placeholder, color = c.text3) },
        singleLine = true,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (onTogglePw != null) KeyboardType.Password else keyboard),
        textStyle = TextStyle(color = c.text, fontSize = if (big) 24.sp else 16.sp, fontFamily = Inter, letterSpacing = if (big) 6.sp else 0.sp),
        trailingIcon = onTogglePw?.let {
            {
                IconBtn(if (password) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, if (password) "Show" else "Hide", it)
            }
        },
        shape = RoundedCornerShape(14.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = c.sunken,
            unfocusedContainerColor = c.sunken,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            cursorColor = c.text,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ImapForm(vm: MailViewModel) {
    val c = L.colors
    val busy by vm.imapBusy.collectAsStateWithLifecycle()
    val error by vm.imapError.collectAsStateWithLifecycle()
    var email by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPw by remember { mutableStateOf(false) }
    var presetLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var imapHost by rememberSaveable { mutableStateOf("") }
    var imapPort by rememberSaveable { mutableStateOf("993") }
    var imapSec by rememberSaveable { mutableStateOf("ssl") }
    var smtpHost by rememberSaveable { mutableStateOf("") }
    var smtpPort by rememberSaveable { mutableStateOf("465") }
    var smtpSec by rememberSaveable { mutableStateOf("ssl") }
    var username by rememberSaveable { mutableStateOf("") }

    fun apply(p: com.lamboorg.mail.core.ImapPreset) {
        presetLabel = p.label
        imapHost = p.imapHost; imapPort = p.imapPort.toString(); imapSec = p.imapSecurity
        smtpHost = p.smtpHost; smtpPort = p.smtpPort.toString(); smtpSec = p.smtpSecurity
    }
    LaunchedEffect(email) {
        if (email.contains('@') && email.substringAfter('@').contains('.')) {
            val guess = ImapPresets.guess(email)
            if (presetLabel == null || presetLabel == "Other" || imapHost.isBlank()) apply(guess)
        }
    }
    val preset = ImapPresets.ALL.firstOrNull { it.label == presetLabel }

    Field(email, { email = it.trim() }, "Email address", keyboard = KeyboardType.Email)
    Spacer(Modifier.height(10.dp))
    Field(password, { password = it }, if (preset == ImapPresets.GOOGLE) "App password" else "Password", password = !showPw, onTogglePw = { showPw = !showPw })
    Spacer(Modifier.height(10.dp))
    Field(name, { name = it }, "Your name (shown to recipients)")
    Spacer(Modifier.height(14.dp))
    Text("Provider", color = c.text3, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    Row(Modifier.padding(top = 6.dp).horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (p in ImapPresets.ALL) Chip(p.label, p.label == presetLabel, { apply(if (p.label == "Other" && email.contains('@')) ImapPresets.guess(email).copy(label = "Other") else p) })
    }
    if (preset != null && preset.hint.isNotBlank()) {
        Text(preset.hint, color = c.text2, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 10.dp).clip(RoundedCornerShape(12.dp)).background(c.sunken).padding(12.dp))
    }
    Text(
        if (advanced) "Hide server settings" else "Server settings",
        color = c.text2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 12.dp).clip(RoundedCornerShape(8.dp)).clickable { advanced = !advanced }.padding(vertical = 6.dp),
    )
    if (advanced || presetLabel == "Other") {
        Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(imapHost, { imapHost = it.trim() }, "IMAP server")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(110.dp)) { Field(imapPort, { imapPort = it.filter { ch -> ch.isDigit() } }, "Port", keyboard = KeyboardType.Number) }
                Spacer(Modifier.width(10.dp))
                Segmented(listOf("ssl" to "SSL/TLS", "starttls" to "STARTTLS"), imapSec, { imapSec = it })
            }
            Field(smtpHost, { smtpHost = it.trim() }, "SMTP server")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(110.dp)) { Field(smtpPort, { smtpPort = it.filter { ch -> ch.isDigit() } }, "Port", keyboard = KeyboardType.Number) }
                Spacer(Modifier.width(10.dp))
                Segmented(listOf("ssl" to "SSL/TLS", "starttls" to "STARTTLS"), smtpSec, { smtpSec = it })
            }
            Field(username, { username = it.trim() }, "Username (if not the email)")
        }
    }
    Spacer(Modifier.height(18.dp))
    OledButton(
        if (busy) "Checking the login…" else "Add account",
        {
            vm.addImap(
                AccountEntity(
                    id = "", kind = AccountKind.IMAP, email = email, name = name.ifBlank { email.substringBefore('@') },
                    color = 0, position = 0,
                    imapHost = imapHost, imapPort = imapPort.toIntOrNull() ?: 993, imapSecurity = imapSec,
                    smtpHost = smtpHost, smtpPort = smtpPort.toIntOrNull() ?: 465, smtpSecurity = smtpSec,
                    username = username.ifBlank { null },
                ),
                password,
            )
        },
        enabled = !busy && email.contains('@') && password.isNotEmpty() && imapHost.isNotBlank() && smtpHost.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    )
    if (busy) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), color = c.text2, strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text("Testing IMAP and SMTP…", color = c.text2, fontSize = 14.sp)
        }
    }
    error?.let { Text(it, color = c.danger, fontSize = 14.sp, modifier = Modifier.padding(top = 14.dp)) }
    Text(
        "Your password is stored encrypted on this phone (Android Keystore) and only sent to your mail server.",
        color = c.text3, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp),
    )
}

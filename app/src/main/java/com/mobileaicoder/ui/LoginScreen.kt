package com.mobileaicoder.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Delete
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobileaicoder.providers.KeyCheck
import com.mobileaicoder.providers.ProviderKind
import com.mobileaicoder.providers.info
import com.mobileaicoder.providers.keyUrl

private class LoginOption(val id: String, val title: String, val hint: String, val kind: ProviderKind?)

private val LOGIN_OPTIONS = listOf(
    LoginOption("router", "Log in with Google, GitHub or e-mail", "One login for Claude, GPT, Gemini, DeepSeek and more (via OpenRouter). Pay per use, some models free.", null),
    LoginOption("GEMINI", "Google Gemini", "Free key with your Google account", ProviderKind.GEMINI),
    LoginOption("ANTHROPIC", "Claude (Anthropic)", "Your own API key", ProviderKind.ANTHROPIC),
    LoginOption("OPENAI", "OpenAI (ChatGPT models)", "Your own API key", ProviderKind.OPENAI),
    LoginOption("DEEPSEEK", "DeepSeek", "Cheap and good at code", ProviderKind.DEEPSEEK),
    LoginOption("GROQ", "Groq", "Very fast, free tier", ProviderKind.GROQ),
    LoginOption("MISTRAL", "Mistral", "Free tier available", ProviderKind.MISTRAL),
    LoginOption("LOCAL", "On this phone", "No login at all; works offline", ProviderKind.LOCAL_PHONE),
)

/** Lets the user choose how to log in / connect an AI. Used on the first screen and in the Log in tab. */
@Composable
fun LoginChooser(s: AppState) {
    var selected by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LOGIN_OPTIONS.forEach { o ->
            val open = selected == o.id
            Card(onClick = { selected = if (open) null else o.id }, colors = CardDefaults.cardColors(containerColor = if (open) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(o.title, style = MaterialTheme.typography.titleMedium)
                    Text(o.hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (open) when {
                        o.id == "router" -> RouterPanel(s)
                        o.kind == ProviderKind.LOCAL_PHONE -> { Text(o.kind.info, fontSize = 12.sp); LocalModelCard(s) }
                        o.kind != null -> KeyPanel(s, o.kind)
                    }
                }
            }
        }
    }
}

@Composable
private fun RouterPanel(s: AppState) {
    Text("You log in on openrouter.ai in your browser (Google, GitHub or e-mail). The app then gets its own key automatically: nothing to copy. This is not your Claude or ChatGPT subscription — those do not allow other apps to use them.", fontSize = 12.sp)
    Button(onClick = { s.loginWithOpenRouter() }, enabled = !s.loginBusy, modifier = Modifier.fillMaxWidth()) { Text(if (s.loginBusy) "Waiting for the browser…" else "Log in with the browser") }
    if (s.loginBusy) TextButton(onClick = { s.cancelLogin() }) { Text("Cancel") }
    if (s.loginStatus.isNotBlank()) Text(s.loginStatus, fontSize = 13.sp, color = if (s.loginStatus.startsWith("Login failed") || s.loginStatus.contains("not finished")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
}

@Composable
private fun KeyPanel(s: AppState, kind: ProviderKind) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    var key by remember(kind) { mutableStateOf("") }
    var msg by remember(kind) { mutableStateOf("") }
    var busy by remember(kind) { mutableStateOf(false) }
    Text(kind.info, fontSize = 12.sp)
    OutlinedButton(onClick = { openInBrowser(ctx, kind.keyUrl) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Spacer(Modifier.width(8.dp)); Text("Log in and create a key") }
    val copied = clip.getText()?.text.orEmpty().trim()
    if (KeyCheck.looksLike(kind, copied) && key != copied) Button(onClick = { key = copied }, modifier = Modifier.fillMaxWidth()) { Text("Use the key I just copied") }
    OutlinedTextField(key, { key = it }, label = { Text("Paste key here") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
    Button(onClick = { busy = true; msg = "Checking…"; s.quickConnect(kind, key) { m, _ -> msg = m; busy = false } }, enabled = key.length > 10 && !busy, modifier = Modifier.fillMaxWidth()) { Text("Connect") }
    if (msg.isNotBlank()) Text(msg, fontSize = 13.sp, color = if (msg.startsWith("Connected")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
}


/** The accounts that are connected, with test / make default / remove. */
@Composable
private fun ConnectedAccounts(s: AppState) {
    val results = remember { mutableStateMapOf<String, String>() }
    if (s.accounts.isEmpty()) { Text("Nothing connected yet. Pick a way to log in below.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant); return }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        s.accounts.forEach { a ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        RadioButton(selected = s.activeAccountId == a.id, onClick = { s.activate(a.id) })
                        Column(Modifier.weight(1f)) {
                            Text(a.label, style = MaterialTheme.typography.titleMedium)
                            Text("${a.kind.label} · ${a.model}" + if (s.activeAccountId == a.id) " · in use" else "", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { s.removeAccount(a.id) }) { Icon(Icons.Default.Delete, "Log out / remove") }
                    }
                    s.accountProblem(a)?.let { why ->
                        val ctx = LocalContext.current
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("⚠ Skipped in Auto: $why", fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                            if (a.kind == ProviderKind.OPENROUTER && why == "no credit") TextButton(onClick = { openInBrowser(ctx, "https://openrouter.ai/credits") }) { Text("Add credit") }
                            TextButton(onClick = { s.retryAccount(a) }) { Text("Try again") }
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        TextButton(onClick = { results[a.id] = "Testing…"; s.testAccount(a) { results[a.id] = it } }) { Text("Test") }
                        Text(results[a.id].orEmpty(), fontSize = 12.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** The Login tab: everything about logging in and keys, nothing else. */
@Composable
fun LoginScreen(s: AppState) {
    Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Login", style = MaterialTheme.typography.headlineSmall)
        Text("Connected", style = MaterialTheme.typography.titleMedium)
        ConnectedAccounts(s)
        HorizontalDivider()
        Text("Log in or add a key", style = MaterialTheme.typography.titleMedium)
        Text("Tap one. You can add more than one; the one with the dot is used.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LoginChooser(s)
        Text("Keys are stored encrypted on this phone. Custom servers and fine settings: More → Accounts (advanced).", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

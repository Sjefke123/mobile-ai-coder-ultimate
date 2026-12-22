package com.mobileaicoder.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val WEB_SITES = listOf(
    Triple("Claude", "https://claude.ai", "Chat with Claude (your Claude account)"),
    Triple("ChatGPT", "https://chatgpt.com", "Chat with ChatGPT (your OpenAI account)"),
    Triple("Gemini", "https://gemini.google.com", "Chat with Gemini (your Google account)"),
    Triple("DeepSeek", "https://chat.deepseek.com", "Chat with DeepSeek"),
    Triple("Google", "https://www.google.com", "Search the web"),
)

val ASK_QUESTIONS = listOf("Summarize this and list the key points.", "Explain this in simple words.", "List what I need to do, as a checklist.", "Translate the main text to English.")

/** Turns what the user typed into a loadable address: a URL, host[:port], or a web search. */
fun normalizeAddress(input: String): String {
    val a = input.trim()
    return when {
        a.startsWith("http://") || a.startsWith("https://") -> a
        Regex("^(localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d+)?(/.*)?$").matches(a) -> "http://$a"
        '.' in a && ' ' !in a -> "https://$a"
        else -> "https://www.google.com/search?q=" + java.net.URLEncoder.encode(a, "UTF-8")
    }
}

/** Opens the page in the user's real browser (Chrome Custom Tab): logins, Google sign-in, passkeys and subscriptions all just work there. */
fun openInBrowser(ctx: Context, url: String) {
    val uri = Uri.parse(url)
    try { CustomTabsIntent.Builder().setShowTitle(true).build().apply { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }.launchUrl(ctx, uri) }
    catch (e: Exception) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}

/** Lets the user pick a question and send a page (URL) or text to their own AI in a new chat. */
@Composable
fun AskDialog(subject: String, isUrl: Boolean, onAsk: (String) -> Unit, onCancel: () -> Unit) {
    var question by remember { mutableStateOf(ASK_QUESTIONS[0]) }
    AlertDialog(
        onDismissRequest = onCancel, title = { Text("Ask your AI") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(subject.take(160) + if (subject.length > 160) "…" else "", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ASK_QUESTIONS.forEach { q -> FilterChip(question == q, { question = q }, label = { Text(q, fontSize = 12.sp) }) }
                OutlinedTextField(question, { question = it }, label = { Text("Or ask your own question") }, modifier = Modifier.fillMaxWidth())
                Text(if (isUrl) "The app downloads this public page and sends its text to your own AI account. Pages you must be logged in for can't be read: share the text instead." else "Sends this text to your own AI account.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClick = { onAsk(question.ifBlank { ASK_QUESTIONS[0] }) }) { Text("Ask") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
fun WebScreen(s: AppState, goChat: () -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    var address by remember { mutableStateOf("") }
    var askText by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Log in", style = MaterialTheme.typography.headlineSmall)
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("One login → many AIs in this app", style = MaterialTheme.typography.titleMedium)
                Text("Log in once in your browser with Google, GitHub or e-mail (OpenRouter). Then Claude, GPT, Gemini, DeepSeek and more work right here in your chats, with no keys to copy. You pay per use from your own credit, and some models are free.", fontSize = 13.sp)
                Button(onClick = { s.loginWithOpenRouter() }, enabled = !s.loginBusy, modifier = Modifier.fillMaxWidth()) { Text(if (s.loginBusy) "Waiting for the browser…" else "Log in with the browser") }
                if (s.loginBusy) TextButton(onClick = { s.cancelLogin() }) { Text("Cancel") }
                if (s.loginStatus.isNotBlank()) Text(s.loginStatus, fontSize = 13.sp, color = if (s.loginStatus.startsWith("Login failed") || s.loginStatus.contains("not finished")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                Text("This does not use your Claude or ChatGPT subscription — those do not allow other apps to use them. It is a separate, official login for apps.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text("Chat websites", style = MaterialTheme.typography.titleMedium)
        Text("These open in your own browser, where you are already logged in (Google sign-in, passkeys and subscriptions work). They are the normal websites, separate from the chats in this app.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        WEB_SITES.forEach { (name, url, hint) ->
            Card(onClick = { openInBrowser(ctx, url) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) { Text(name, style = MaterialTheme.typography.titleMedium); Text(hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        OutlinedTextField(address, { address = it }, singleLine = true, label = { Text("Open any address or search") }, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { if (address.isNotBlank()) openInBrowser(ctx, normalizeAddress(address)) }))
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Text("Use your own AI on what you read", style = MaterialTheme.typography.titleMedium)
        Text("In any browser or app: tap Share → Mobile AI Coder to send a page link or text here. Or copy some text and tap the button.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { val t = clip.getText()?.text.orEmpty(); if (t.isBlank()) s.notice = "Copy some text or a link first" else askText = t }) { Text("Ask my AI about the copied text or link") }
    }
    askText?.let { t ->
        AskDialog(t, com.mobileaicoder.util.PageText.looksLikeUrl(t), onAsk = { q -> s.askAbout(t, q); askText = null; goChat() }, onCancel = { askText = null })
    }
}

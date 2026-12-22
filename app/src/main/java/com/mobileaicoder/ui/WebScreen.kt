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

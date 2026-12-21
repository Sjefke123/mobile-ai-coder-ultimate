package com.mobileaicoder.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobileaicoder.agent.Personas
import com.mobileaicoder.local.LocalModels
import com.mobileaicoder.local.LocalSettings
import com.mobileaicoder.providers.RoleDefaults
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RolesScreen(s: AppState) {
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Which AI for what", style = MaterialTheme.typography.titleMedium)
        Text("Use a different AI for code, for chats, for pictures and for voice. Add the accounts first (More → Accounts).", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (s.accounts.isEmpty()) Text("No accounts yet.", color = MaterialTheme.colorScheme.error)
        Role.entries.forEach { role ->
            var open by remember { mutableStateOf(false) }
            val chosen = s.accounts.firstOrNull { it.id == s.roleAccount[role] }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(role.label, style = MaterialTheme.typography.titleSmall); Text(role.hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ExposedDropdownMenuBox(open, { open = it }) {
                        OutlinedTextField(chosen?.let { "${it.label} · ${it.model}" } ?: if (role == Role.CODE || role == Role.CHAT) "Default account" else "Not set", {}, readOnly = true, modifier = Modifier.menuAnchor().fillMaxWidth(), trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) })
                        ExposedDropdownMenu(open, { open = false }) {
                            DropdownMenuItem(text = { Text(if (role == Role.CODE || role == Role.CHAT) "Default account" else "Not set") }, onClick = { s.assignRole(role, null); open = false })
                            s.accounts.forEach { a -> DropdownMenuItem(text = { Text("${a.label} · ${a.model}") }, onClick = { s.assignRole(role, a.id, s.roleModel[role]); open = false }) }
                        }
                    }
                    if ((role == Role.IMAGE || role == Role.VOICE) && chosen != null) {
                        var m by remember(chosen.id, role) { mutableStateOf(s.roleModel[role] ?: if (role == Role.IMAGE) RoleDefaults.imageModel(chosen.kind) else RoleDefaults.speechModel(chosen.kind)) }
                        OutlinedTextField(m, { m = it; s.assignRole(role, chosen.id, it) }, label = { Text(if (role == Role.IMAGE) "Image model" else "Speech model") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Text(if (role == Role.IMAGE) "Works with OpenAI (gpt-image-1) and Gemini (imagen-3.0-generate-002). Image APIs usually cost money." else "Works with OpenAI speech models. If not set, the phone's own voice is used.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        HorizontalDivider()
        Text("Chat team", style = MaterialTheme.typography.titleSmall)
        Text("Let several AIs work on one chat message. Tick two or more accounts, then pick how they cooperate. You can also switch it in the Chat tab (Team chip).", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { com.mobileaicoder.providers.TeamMode.entries.forEach { m -> FilterChip(s.teamMode == m, { s.changeTeamMode(m) }, label = { Text(m.label, fontSize = 12.sp) }) } }
        Text(when (s.teamMode) { com.mobileaicoder.providers.TeamMode.RELAY -> "The first ticked AI writes a draft, the second improves it. You see the final answer."; com.mobileaicoder.providers.TeamMode.ALL -> "All ticked AIs answer at the same time and you see every answer."; else -> "Off: one AI answers." }, fontSize = 12.sp)
        s.accounts.forEach { a -> Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(a.id in s.team, { s.toggleTeamMember(a.id) }); Text("${a.label} · ${a.model}", fontSize = 13.sp) } }
        HorizontalDivider()
        Text("Your on-phone model is also an OpenAI-compatible API at http://127.0.0.1:8080/v1 while it runs, so other apps on this phone can use it.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun LocalAiScreen(s: AppState) {
    val ctx = LocalContext.current
    var draft by remember(s.localSettings) { mutableStateOf(s.localSettings) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val fn = ctx.contentResolver.query(uri, null, null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow("_display_name")) else null } ?: "model.gguf"
            ctx.contentResolver.openInputStream(uri)?.let { s.importLocalModel(fn, it) }
        }
    }
    val ramGb = s.totalRamBytes / 1_000_000_000.0
    val activeSpec = LocalModels.all.firstOrNull { it.fileName == s.localActiveModel }
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Local AI (runs on this phone)", style = MaterialTheme.typography.titleMedium)
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Your phone: %.1f GB RAM · ${s.cores} cores".format(ramGb), fontSize = 13.sp)
                Text("Processor build: ${if (s.localSupported) s.cpuDescription() else "not supported (needs 64-bit ARM)"}", fontSize = 13.sp)
                Text("GPU: " + if (s.gpuBinaryPresent()) "available (experimental)" else "not included in this version — CPU only", fontSize = 13.sp)
                Text(if (s.localActiveModel != null) "Running: ${s.localActiveModel} on ${s.localBackendLabel}" else "Not running", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (s.localProgress >= 0) LinearProgressIndicator(progress = { s.localProgress / 100f }, modifier = Modifier.fillMaxWidth())
        if (s.localStatus.isNotBlank()) Text(s.localStatus, fontSize = 13.sp, color = if (s.localStatus.startsWith("Failed") || s.localStatus.contains("could not")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        if (s.localActiveModel != null) OutlinedButton(onClick = { s.stopLocal() }) { Text("Stop the model (free RAM)") }

        Text("Models", style = MaterialTheme.typography.titleSmall)
        Text("Recommended for your phone is marked ★. Downloads continue in the background.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val rec = s.localSpec().id
        LocalModels.all.forEach { m ->
            val f = s.fileOf(m); val have = s.localFiles.any { it.name == f.name }; val fits = ramGb >= m.minRamGb
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((if (m.id == rec) "★ " else "") + m.label, style = MaterialTheme.typography.titleSmall)
                        Text("${m.category} · ~${m.sizeMb} MB · needs ~${m.minRamGb} GB RAM" + if (!fits) " · may not fit" else "", fontSize = 12.sp, color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                    }
                    if (have) { TextButton(onClick = { s.startLocal(f) }, enabled = !s.localBusy) { Text(if (s.localActiveModel == f.name) "Restart" else "Use") }; IconButton(onClick = { s.deleteLocalModel(f) }) { Icon(Icons.Default.Delete, "Delete model") } }
                    else TextButton(onClick = { s.installLocalModel(m) }, enabled = !s.localBusy) { Text("Download") }
                }
            }
        }
        s.localFiles.filter { f -> LocalModels.all.none { s.fileOf(it).name == f.name } }.forEach { f ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${f.name} (imported, ${f.length() / 1_000_000} MB)", Modifier.weight(1f), fontSize = 13.sp)
                    TextButton(onClick = { s.startLocal(f) }, enabled = !s.localBusy) { Text("Use") }
                    IconButton(onClick = { s.deleteLocalModel(f) }) { Icon(Icons.Default.Delete, "Delete model") }
                }
            }
        }
        OutlinedButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) { Text("Import a .gguf model from my phone") }

        HorizontalDivider()
        Text("Speed & memory", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(onClick = { draft = LocalSettings.low(s.cores) }, label = { Text("Low memory") })
            AssistChip(onClick = { draft = LocalSettings.balanced(s.cores) }, label = { Text("Balanced") })
            AssistChip(onClick = { draft = LocalSettings.fast(s.cores) }, label = { Text("Fast") })
        }
        val ctxSteps = listOf(2048, 4096, 8192, 16384)
        Text("Context per chat: ${draft.ctx} tokens"); Slider(ctxSteps.indexOf(draft.ctx).coerceAtLeast(0).toFloat(), { draft = draft.copy(ctx = ctxSteps[it.toInt()]) }, valueRange = 0f..3f, steps = 2)
        Text("CPU threads: ${draft.threads}"); Slider(draft.threads.toFloat(), { draft = draft.copy(threads = it.toInt()) }, valueRange = 1f..s.cores.toFloat().coerceAtLeast(2f), steps = (s.cores - 2).coerceAtLeast(0))
        Text("Chats at the same time: ${draft.parallel}"); Slider(draft.parallel.toFloat(), { draft = draft.copy(parallel = it.toInt()) }, valueRange = 1f..4f, steps = 2)
        val batchSteps = listOf(128, 256, 512, 1024, 2048)
        Text("Batch size: ${draft.batch} (bigger = faster reading of long prompts, more RAM)"); Slider(batchSteps.indexOf(draft.batch).coerceAtLeast(0).toFloat(), { draft = draft.copy(batch = batchSteps[it.toInt()]) }, valueRange = 0f..4f, steps = 3)
        @Composable fun toggle(label: String, hint: String, v: Boolean, on: (Boolean) -> Unit, enabled: Boolean = true) = Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(label); Text(hint, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }; Switch(v, on, enabled = enabled)
        }
        toggle("Keep model in RAM (mlock)", "Faster, but uses RAM permanently and Android may close the app", draft.mlock, { draft = draft.copy(mlock = it) })
        toggle("Flash attention", "Less memory for long context on many phones", draft.flashAttn, { draft = draft.copy(flashAttn = it) })
        toggle("Compact memory (8-bit cache)", "About half the context memory, tiny quality loss", draft.kvQuant, { draft = draft.copy(kvQuant = it) })
        toggle("Use GPU", if (s.gpuBinaryPresent()) "Experimental; falls back to CPU if it fails" else "Not included in this version", draft.gpu, { draft = draft.copy(gpu = it) }, s.gpuBinaryPresent())
        toggle("Keep running in background", "Shows a notification and uses battery", draft.keepRunning, { draft = draft.copy(keepRunning = it) })
        val est = draft.estimateRamMb(activeSpec?.sizeMb ?: s.localSpec().sizeMb)
        Text("Estimated RAM use: ~${est / 1000.0} GB of %.1f GB".format(ramGb), color = if (est / 1000.0 > ramGb * 0.7) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        Button(onClick = { s.changeLocalSettings(draft) }, enabled = draft != s.localSettings) { Text(if (s.localActiveModel != null) "Apply and restart the model" else "Save settings") }
    }
}

@Composable
fun ImagesScreen(s: AppState) {
    var prompt by remember { mutableStateOf("") }
    val bmp = remember(s.imageBytes) { s.imageBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Pictures", style = MaterialTheme.typography.titleMedium)
        if (!s.imageConfigured) Text("Choose a Photo AI first: More → AI roles → Photo AI (OpenAI or Gemini account).", color = MaterialTheme.colorScheme.error)
        OutlinedTextField(prompt, { prompt = it }, label = { Text("Describe the picture") }, minLines = 2, modifier = Modifier.fillMaxWidth())
        Button(onClick = { s.makeImage(prompt) }, enabled = s.imageConfigured && prompt.isNotBlank() && !s.imageBusy) { Text("Make picture") }
        if (s.imageBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (s.imageStatus.isNotBlank()) Text(s.imageStatus, fontSize = 13.sp)
        bmp?.let {
            Image(it, "Generated picture", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { s.shareLastImage() }) { Text("Share") }
                OutlinedButton(onClick = { s.saveImageToProject() }) { Text("Add to project") }
            }
        }
    }
}

@Composable
fun PersonasScreen(s: AppState) {
    var name by remember { mutableStateOf("") }; var prompt by remember { mutableStateOf("") }
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Personas", style = MaterialTheme.typography.titleMedium)
        Text("Pick one in the Chat tab (Persona chip). In code projects the agent can also ask any of them for advice.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Create your own", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(name, { name = it }, label = { Text("Name (e.g. Dutch teacher)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(prompt, { prompt = it }, label = { Text("How should it behave?") }, minLines = 2, modifier = Modifier.fillMaxWidth())
        Button(onClick = { s.addPersona(name, prompt); name = ""; prompt = "" }, enabled = name.isNotBlank() && prompt.isNotBlank()) { Text("Add") }
        s.customPersonas.forEach { p -> Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(p.label, style = MaterialTheme.typography.titleSmall); Text(p.prompt, fontSize = 12.sp, maxLines = 2) }; IconButton(onClick = { s.removePersona(p.id) }) { Icon(Icons.Default.Delete, "Remove") } } }
        HorizontalDivider()
        Personas.builtin.groupBy { it.group }.forEach { (g, ps) ->
            Text(g, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            ps.forEach { p -> Text("• ${p.label}", fontSize = 13.sp) }
        }
    }
}


@android.annotation.SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebScreen(s: AppState, goChat: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val sites = listOf("Claude" to "https://claude.ai", "ChatGPT" to "https://chatgpt.com", "Gemini" to "https://gemini.google.com", "DeepSeek" to "https://chat.deepseek.com", "Google" to "https://www.google.com")
    var site by remember { mutableIntStateOf(0) }
    var progress by remember { mutableIntStateOf(100) }
    var address by remember { mutableStateOf("") }
    val views = remember { mutableMapOf<Int, android.webkit.WebView>() }
    Column(Modifier.fillMaxSize()) {
        androidx.compose.foundation.lazy.LazyRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(sites.size) { i -> FilterChip(site == i, { site = i }, label = { Text(sites[i].first, fontSize = 12.sp) }) }
        }
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(address, { address = it }, singleLine = true, placeholder = { Text("Type an address or search", fontSize = 13.sp) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Go, keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = {
                    val a = address.trim(); val url = if (a.startsWith("http")) a else if ('.' in a && ' ' !in a) "https://$a" else "https://www.google.com/search?q=" + android.net.Uri.encode(a)
                    views[site]?.loadUrl(url)
                }))
        }
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { views[site]?.takeIf { it.canGoBack() }?.goBack() }) { Text("Back") }
            TextButton(onClick = { views[site]?.takeIf { it.canGoForward() }?.goForward() }) { Text("Forward") }
            TextButton(onClick = { views[site]?.reload() }) { Text("Reload") }
            TextButton(onClick = { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(views[site]?.url ?: sites[site].second))) }) { Text("Browser") }
            TextButton(onClick = {
                val v = views[site] ?: return@TextButton
                v.evaluateJavascript("(function(){return document.body ? document.body.innerText : ''})()") { raw ->
                    val text = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(raw).let { (it as kotlinx.serialization.json.JsonPrimitive).content } }.getOrDefault("")
                    if (text.isBlank()) s.notice = "This page has no readable text yet" else { s.askAboutPage(v.url ?: "", text); goChat() }
                }
            }) { Text("Ask AI") }
        }
        if (progress < 100) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        key(site) {
            androidx.compose.ui.viewinterop.AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = { c ->
                views.getOrPut(site) {
                    android.webkit.WebView(c).apply {
                        settings.javaScriptEnabled = true; settings.domStorageEnabled = true
                        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : android.webkit.WebViewClient() { override fun onPageFinished(view: android.webkit.WebView, url: String?) { if (site == sites.indexOfFirst { it.second == views.entries.firstOrNull { e -> e.value == view }?.let { sites[it.key].second } }) address = url ?: "" } }
                        webChromeClient = object : android.webkit.WebChromeClient() { override fun onProgressChanged(view: android.webkit.WebView, p: Int) { progress = p } }
                        loadUrl(sites[site].second)
                    }
                }.also { (it.parent as? android.view.ViewGroup)?.removeView(it) }
            })
        }
        Text("Normal websites, signed in by you, with their own limits. \"Ask AI\" sends the text of the open page to your own AI in a new chat. Google may refuse \"Sign in with Google\" in an embedded browser; use e-mail login or Browser.", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
    }
}

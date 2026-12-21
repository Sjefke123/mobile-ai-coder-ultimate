package com.mobileaicoder.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobileaicoder.agent.Mode
import com.mobileaicoder.providers.ProviderKind
import com.mobileaicoder.providers.info

private enum class Tab(val label: String) { CHAT("Chat"), FILES("Files"), MORE("More") }

@Composable
fun AppRoot(s: AppState) {
    var tab by remember { mutableStateOf(Tab.CHAT) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(s.notice) { s.notice?.let { snack.showSnackbar(it); s.notice = null } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t, onClick = { tab = t },
                        icon = { Icon(when (t) { Tab.CHAT -> Icons.Default.AutoAwesome; Tab.FILES -> Icons.Default.Code; Tab.MORE -> Icons.Default.MoreHoriz }, t.label) },
                        label = { Text(t.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.secondaryContainer, selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().statusBarsPadding()) {
            when (tab) {
                Tab.CHAT -> AgentScreen(s)
                Tab.FILES -> FilesScreen(s)
                Tab.MORE -> MoreScreen(s) { tab = Tab.CHAT }
            }
        }
    }

    s.update?.let { u ->
        if (!s.updateDismissed) AlertDialog(
            onDismissRequest = { s.updateDismissed = true },
            title = { Text("Update available") },
            text = { Text("Version ${u.versionName}" + if (u.notes.isNotBlank()) "\n${u.notes}" else "") },
            confirmButton = { Button(onClick = { s.updateDismissed = true; s.downloadAndInstall(); tab = Tab.MORE }) { Text("Update now") } },
            dismissButton = { TextButton(onClick = { s.updateDismissed = true }) { Text("Later") } },
        )
    }
    s.approval?.let { a ->
        AlertDialog(
            onDismissRequest = { s.answer(false) },
            title = { Text("Allow this action?") },
            text = { Text(a.description, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { Button(onClick = { s.answer(true) }) { Text("Allow") } },
            dismissButton = { OutlinedButton(onClick = { s.answer(false) }) { Text("Deny") } },
        )
    }
}

@Composable
fun ProjectsScreen(s: AppState, openAgent: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var cloneUrl by remember { mutableStateOf("") }
    var exporting by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val n = exporting; exporting = null
        if (uri != null && n != null) ctx.contentResolver.openOutputStream(uri)?.let { s.exportZip(n, it) }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val fn = ctx.contentResolver.query(uri, null, null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow("_display_name")) else null } ?: "imported.zip"
            ctx.contentResolver.openInputStream(uri)?.let { s.importZip(fn, it) }
        }
    }
    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("Projects", style = MaterialTheme.typography.headlineSmall) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { name = it }, label = { Text("New project name") }, singleLine = true, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Button(onClick = { if (s.createProject(name)) { name = ""; openAgent() } }) { Text("Create") }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(cloneUrl, { cloneUrl = it }, label = { Text("Clone from GitHub URL") }, singleLine = true, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { s.cloneRepo(cloneUrl); cloneUrl = "" }, enabled = cloneUrl.startsWith("http")) { Text("Clone") }
            }
        }
        item { OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(6.dp)); Text("Import ZIP as project") } }
        if (s.projects.isEmpty()) item { Text("No projects yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(s.projects) { p ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(p, style = MaterialTheme.typography.titleMedium, color = if (s.currentProject == p) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    TextButton(onClick = { s.openProject(p); openAgent() }) { Text("Open") }
                    IconButton(onClick = { exporting = p; exportLauncher.launch("$p.zip") }) { Icon(Icons.Default.IosShare, "Export ZIP") }
                    IconButton(onClick = { s.deleteProject(p) }) { Icon(Icons.Default.Delete, "Delete project") }
                }
            }
        }
    }
}

@Composable
fun LocalModelCard(s: AppState) {
    val spec = remember { s.localSpec() }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!s.localSupported) Text("This phone's processor type is not supported for on-device AI. Use a cloud key instead.", color = MaterialTheme.colorScheme.error)
        else {
            if (!s.localInstalled || s.localBusy) Text("Recommended for your phone: ${spec.label} (~${spec.sizeMb} MB)", style = MaterialTheme.typography.titleSmall)
            if (s.localProgress >= 0) LinearProgressIndicator(progress = { s.localProgress / 100f }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { s.installLocalModel() }, enabled = !s.localBusy, modifier = Modifier.fillMaxWidth()) {
                Text(if (s.localInstalled) "Start on-phone AI" else "Install on-phone AI (1 tap)")
            }
            if (s.localInstalled && !s.localBusy) OutlinedButton(onClick = { s.removeLocalModel() }) { Text("Remove model from this phone") }
        }
        if (s.localStatus.isNotBlank()) Text(s.localStatus, fontSize = 13.sp, color = if (s.localStatus.startsWith("Failed") || s.localStatus.contains("could not")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun SetupCard(s: AppState) {
    val ctx = LocalContext.current
    var kind by remember { mutableStateOf(ProviderKind.GEMINI) }
    var key by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val (label, url) = when (kind) {
        ProviderKind.ANTHROPIC -> "Claude" to "https://console.anthropic.com/settings/keys"
        ProviderKind.OPENAI -> "OpenAI" to "https://platform.openai.com/api-keys"
        else -> "Google Gemini (free)" to "https://aistudio.google.com/apikey"
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Welcome", style = MaterialTheme.typography.headlineSmall)
        Text("Connect an AI in one minute. Pick one:", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(ProviderKind.GEMINI to "Google", ProviderKind.ANTHROPIC to "Claude", ProviderKind.OPENAI to "OpenAI", ProviderKind.LOCAL_PHONE to "On phone").forEach { (k, n) -> FilterChip(kind == k, { kind = k; msg = "" }, label = { Text(n) }) }
        }
        Text(kind.info, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (kind == ProviderKind.LOCAL_PHONE) LocalModelCard(s)
        else {
            OutlinedButton(onClick = { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Spacer(Modifier.width(8.dp)); Text("Get a key — $label") }
            OutlinedTextField(key, { key = it }, label = { Text("Paste key here") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = { busy = true; msg = "Checking…"; s.quickConnect(kind, key) { m, _ -> msg = m; busy = false } }, enabled = key.length > 10 && !busy, modifier = Modifier.fillMaxWidth()) { Text("Connect") }
        }
        if (msg.isNotBlank()) Text(msg, color = if (msg.startsWith("Connected")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        Text("More providers (OpenRouter, DeepSeek, Mistral, Groq, …): More → Accounts. Keys are stored encrypted on this phone.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AgentScreen(s: AppState) {
    if (s.accounts.isEmpty()) { SetupCard(s); return }
    var input by remember { mutableStateOf("") }
    var projMenu by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    LaunchedEffect(s.chat.size) { if (s.chat.isNotEmpty()) list.animateScrollToItem(s.chat.size - 1) }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { projMenu = true }) { Text(s.currentProject ?: "Project", style = MaterialTheme.typography.titleMedium); Icon(Icons.Default.ArrowDropDown, null) }
                DropdownMenu(projMenu, { projMenu = false }) {
                    s.projects.forEach { p -> DropdownMenuItem(text = { Text(p) }, onClick = { s.openProject(p); projMenu = false }) }
                    DropdownMenuItem(text = { Text("+ New project") }, onClick = { projMenu = false; s.createProject("project-${s.projects.size + 1}") })
                }
            }
            FilterChip(selected = s.mode == Mode.PLAN, onClick = { s.mode = if (s.mode == Mode.PLAN) Mode.AGENT else Mode.PLAN }, label = { Text(if (s.mode == Mode.PLAN) "Plan only" else "Build") })
            IconButton(onClick = { s.undo() }) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo last file change") }
            IconButton(onClick = { s.newSession() }) { Icon(Icons.Default.AddComment, "New chat") }
        }
        if (s.chat.isEmpty()) {
            Column(Modifier.weight(1f).padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("What do you want to make?", style = MaterialTheme.typography.headlineSmall)
                listOf("Make me a simple website about my hobby", "Make a to-do list app I can open in the browser", "Explain what is in this project").forEach { sug ->
                    OutlinedButton(onClick = { s.send(sug) }, modifier = Modifier.fillMaxWidth()) { Text(sug) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(s.autoEdit, { s.changeAutoEdit(it) }); Spacer(Modifier.width(8.dp))
                    Text("Let the AI edit files without asking (you can always Undo)", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        else LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.chat) { l ->
                val cs = MaterialTheme.colorScheme
                val (bg, fg) = when (l.kind) {
                    ChatLine.Kind.USER -> cs.secondaryContainer to cs.onSurface
                    ChatLine.Kind.AI -> cs.surfaceVariant to cs.onSurface
                    ChatLine.Kind.TOOL -> cs.surfaceContainer to cs.onSurfaceVariant
                    ChatLine.Kind.ERROR -> cs.surfaceContainer to cs.error
                }
                SelectionContainer {
                    Text(l.text, color = fg, fontSize = if (l.kind == ChatLine.Kind.TOOL) 12.sp else 15.sp,
                        fontFamily = if (l.kind == ChatLine.Kind.TOOL) FontFamily.Monospace else FontFamily.Default,
                        modifier = Modifier.fillMaxWidth().background(bg, RoundedCornerShape(14.dp)).padding(12.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it }, placeholder = { Text("Describe what to build or fix…") }, modifier = Modifier.weight(1f), maxLines = 5, shape = RoundedCornerShape(20.dp))
            Spacer(Modifier.width(8.dp))
            if (s.running) FilledIconButton(onClick = { s.stop() }) { Icon(Icons.Default.Stop, "Stop") }
            else FilledIconButton(onClick = { s.send(input); input = "" }, enabled = input.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
    }
}

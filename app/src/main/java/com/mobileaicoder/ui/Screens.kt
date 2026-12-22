package com.mobileaicoder.ui

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobileaicoder.agent.Mode
import com.mobileaicoder.agent.Personas
import com.mobileaicoder.providers.ProviderKind
import com.mobileaicoder.providers.TeamMode
import com.mobileaicoder.providers.info

private enum class Tab(val label: String) { CHATS("Chats"), CODE("Code"), WEB("Web"), MORE("More") }

@Composable
fun AppRoot(s: AppState) {
    var tab by remember { mutableStateOf(Tab.CHATS) }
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
                        icon = { Icon(when (t) { Tab.CHATS -> Icons.Default.AutoAwesome; Tab.CODE -> Icons.Default.Code; Tab.WEB -> Icons.Default.Language; Tab.MORE -> Icons.Default.MoreHoriz }, t.label) },
                        label = { Text(t.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.secondaryContainer, selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().statusBarsPadding()) {
            when (tab) {
                Tab.CHATS -> AgentScreen(s, Session.Kind.CHAT)
                Tab.CODE -> CodeScreen(s)
                Tab.WEB -> WebScreen(s) { tab = Tab.CHATS }
                Tab.MORE -> MoreScreen(s) { tab = Tab.CODE }
            }
        }
    }

    s.incomingShare?.let { shared ->
        AskDialog(shared, com.mobileaicoder.util.PageText.looksLikeUrl(shared), onAsk = { q -> s.askAbout(shared, q); s.incomingShare = null; tab = Tab.CHATS }, onCancel = { s.incomingShare = null })
    }
    s.crashReport?.let { report ->
        val clip = LocalClipboardManager.current
        val ctx = LocalContext.current
        AlertDialog(
            onDismissRequest = { s.dismissCrash() }, title = { Text("The app closed unexpectedly last time") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Sorry about that. This is what went wrong; sending it to the developer helps to fix it.", fontSize = 13.sp)
                Spacer(Modifier.height(8.dp)); SelectionContainer { Text(report.take(3000), fontFamily = FontFamily.Monospace, fontSize = 11.sp) } } },
            confirmButton = { Button(onClick = { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), "Share report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); s.dismissCrash() }) { Text("Share report") } },
            dismissButton = { Row { TextButton(onClick = { clip.setText(AnnotatedString(report)); s.notice = "Copied" }) { Text("Copy") }; TextButton(onClick = { s.dismissCrash() }) { Text("Dismiss") } } },
        )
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
    s.pendingApproval()?.let { (sess, a) ->
        AlertDialog(
            onDismissRequest = { s.answer(sess, false) },
            title = { Text("Allow this action?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(sess.title, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Text(a.description, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                }
            },
            confirmButton = { Button(onClick = { s.answer(sess, true) }) { Text("Allow") } },
            dismissButton = { OutlinedButton(onClick = { s.answer(sess, false) }) { Text("Deny") } },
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
        item { Text("Everything the AI makes is also copied automatically to Documents/MobileAICoder on your phone (pictures: Pictures/MobileAICoder).", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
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
        items(s.projects) { p ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(p, style = MaterialTheme.typography.titleMedium, color = if (s.currentProject == p) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    TextButton(onClick = { s.openProject(p); openAgent() }) { Text("Open") }
                    IconButton(onClick = { s.zipAndShare(p) }) { Icon(Icons.Default.Share, "Share ZIP") }
                    IconButton(onClick = { exporting = p; exportLauncher.launch("$p.zip") }) { Icon(Icons.Default.IosShare, "Export ZIP to a folder you choose") }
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
            Button(onClick = { if (s.localInstalled) s.startLocal(s.localFiles.first()) else s.installLocalModel() }, enabled = !s.localBusy, modifier = Modifier.fillMaxWidth()) {
                Text(if (s.localInstalled) "Start on-phone AI" else "Install on-phone AI (1 tap)")
            }
            Text("More models, speed and memory options: More → Local AI.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (s.localStatus.isNotBlank()) Text(s.localStatus, fontSize = 13.sp, color = if (s.localStatus.startsWith("Failed") || s.localStatus.contains("could not")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun SetupCard(s: AppState) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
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
            Button(onClick = { s.loginWithOpenRouter() }, enabled = !s.loginBusy, modifier = Modifier.fillMaxWidth()) { Text(if (s.loginBusy) "Waiting for the browser…" else "Easiest: log in with Google/GitHub (no key needed)") }
            if (s.loginStatus.isNotBlank()) Text(s.loginStatus, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
            Text("or use a key from one provider:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { openInBrowser(ctx, url) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Spacer(Modifier.width(8.dp)); Text("Get a key — $label") }
            val clipText = clip.getText()?.text.orEmpty()
            if (com.mobileaicoder.providers.KeyCheck.looksLike(kind, clipText) && key != clipText.trim()) Button(onClick = { key = clipText.trim() }, modifier = Modifier.fillMaxWidth()) { Text("Use the key I just copied") }
            OutlinedTextField(key, { key = it }, label = { Text("Paste key here") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = { busy = true; msg = "Checking…"; s.quickConnect(kind, key) { m, _ -> msg = m; busy = false } }, enabled = key.length > 10 && !busy, modifier = Modifier.fillMaxWidth()) { Text("Connect") }
        }
        if (msg.isNotBlank()) Text(msg, color = if (msg.startsWith("Connected")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        Text("More providers (OpenRouter, DeepSeek, Mistral, Groq, …): More → Accounts. Keys are stored encrypted on this phone.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FileCard(s: AppState, sess: Session, rel: String, onLink: (String) -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Description, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(8.dp)); Text(rel, fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
            Row {
                TextButton(onClick = { s.share(sess, rel) }) { Text("Share") }
                TextButton(onClick = { s.saveToPhone(sess, rel) }) { Text("Save") }
                TextButton(onClick = { onLink(rel) }) { Text("Link") }
            }
        }
    }
}

@Composable
private fun CodeScreen(s: AppState) {
    var view by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(view == 0, { view = 0 }, label = { Text("Chat with AI") })
            FilterChip(view == 1, { view = 1 }, label = { Text("Files") })
        }
        Box(Modifier.weight(1f)) { if (view == 0) AgentScreen(s, Session.Kind.CODE) else FilesScreen(s) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AgentScreen(s: AppState, kind: Session.Kind) {
    if (s.accounts.isEmpty()) { SetupCard(s); return }
    val sess = if (kind == Session.Kind.CHAT) s.currentChat else s.currentCode
    var input by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var personaMenu by remember { mutableStateOf(false) }
    var teamMenu by remember { mutableStateOf(false) }
    var teamDialog by remember { mutableStateOf(false) }
    var showActivity by remember { mutableStateOf(false) }
    var linkFor by remember { mutableStateOf<String?>(null) }
    var linkResult by remember { mutableStateOf<String?>(null) }
    val clip = LocalClipboardManager.current
    val list = rememberLazyListState()
    val lineCount = sess?.lines?.size ?: 0
    LaunchedEffect(lineCount, sess?.key) { if (lineCount > 0) list.animateScrollToItem(lineCount - 1) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { input = (input + " " + it).trim() }
    }
    val others = s.sessionList.count { it.running && it != sess }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { menu = true }) { Text(sess?.let { if (it.kind == Session.Kind.CODE) it.name else it.title } ?: "Select", maxLines = 1, style = MaterialTheme.typography.titleSmall); Icon(Icons.Default.ArrowDropDown, null) }
                DropdownMenu(menu, { menu = false }) {
                    if (sess?.kind == Session.Kind.CHAT) {
                        DropdownMenuItem(text = { Text("+ New chat") }, onClick = { menu = false; s.createChat() })
                        s.chats.forEach { c -> DropdownMenuItem(text = { Text(s.chatTitle(c)) }, onClick = { menu = false; s.openChat(c) }, trailingIcon = { IconButton(onClick = { menu = false; s.deleteChat(c) }) { Icon(Icons.Default.Delete, "Delete chat") } }) }
                    } else {
                        s.projects.forEach { p -> DropdownMenuItem(text = { Text(p) }, onClick = { menu = false; s.openProject(p) }) }
                        DropdownMenuItem(text = { Text("+ New project") }, onClick = { menu = false; s.createProject("project-${s.projects.size + 1}") })
                    }
                }
            }
            if (sess != null) IconButton(onClick = { if (sess.kind == Session.Kind.CHAT) s.createChat() else s.newSession(sess) }) { Icon(Icons.Default.AddComment, "New chat") }
            if (sess?.kind == Session.Kind.CODE) IconButton(onClick = { s.undo() }) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo last file change") }
        }
        if (sess != null) Box(Modifier.padding(horizontal = 8.dp)) {
            var aiMenu by remember { mutableStateOf(false) }
            TextButton(onClick = { aiMenu = true }) { Text("AI: ${s.aiLabel(kind, sess)}", fontSize = 12.sp, maxLines = 1); Icon(Icons.Default.ArrowDropDown, null) }
            DropdownMenu(aiMenu, { aiMenu = false }) {
                DropdownMenuItem(text = { Text("Automatic (recommended)") }, onClick = { s.chooseAi(sess, null); aiMenu = false })
                s.aiChoices().forEach { c -> DropdownMenuItem(text = { Text(c.label) }, onClick = { s.chooseAi(sess, c); aiMenu = false }) }
                if (s.aiChoices().isEmpty()) DropdownMenuItem(text = { Text("Add an AI in More → Accounts") }, onClick = { aiMenu = false })
            }
        }
        if (sess != null) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box {
                AssistChip(onClick = { personaMenu = true }, label = { Text(Personas.find(sess.persona, s.customPersonas.toList())?.label ?: "Persona: default", maxLines = 1) }, leadingIcon = { Icon(Icons.Default.Person, null, Modifier.size(18.dp)) })
                DropdownMenu(personaMenu, { personaMenu = false }) {
                    DropdownMenuItem(text = { Text("Default") }, onClick = { sess.persona = null; personaMenu = false })
                    Personas.all(s.customPersonas.toList()).groupBy { it.group }.forEach { (g, ps) ->
                        Text(g, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 12.dp, top = 6.dp))
                        ps.forEach { p -> DropdownMenuItem(text = { Text(p.label) }, onClick = { sess.persona = p.id; personaMenu = false }) }
                    }
                }
            }
            if (sess.kind == Session.Kind.CHAT) Box {
                FilterChip(selected = s.teamMode != TeamMode.OFF, onClick = { teamMenu = true }, label = { Text("Team: ${s.teamMode.label}", maxLines = 1) })
                DropdownMenu(teamMenu, { teamMenu = false }) {
                    TeamMode.entries.forEach { m -> DropdownMenuItem(text = { Column { Text(m.label); Text(m.hint, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } }, onClick = { s.changeTeamMode(m); teamMenu = false }) }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Choose writer & checker…") }, onClick = { teamMenu = false; teamDialog = true })
                }
            }
            if (sess.kind == Session.Kind.CODE) FilterChip(selected = sess.mode == Mode.PLAN, onClick = { sess.mode = if (sess.mode == Mode.PLAN) Mode.AGENT else Mode.PLAN }, label = { Text(if (sess.mode == Mode.PLAN) "Plan only" else "Build") })
            IconToggleButton(checked = s.speakAnswers, onCheckedChange = { s.changeSpeak(it) }) { Icon(if (s.speakAnswers) Icons.Default.VolumeUp else Icons.Default.VolumeOff, "Read answers aloud") }
            Spacer(Modifier.weight(1f))
            if (others > 0) Text("$others more working", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
        }
        if (s.activeAccount?.kind == ProviderKind.LOCAL_PHONE && s.localActiveSmall() && sess?.kind == Session.Kind.CHAT)
            Text("This small on-phone model can be wrong. For facts, use a bigger model (More → Local AI) or a cloud AI.", fontSize = 11.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
        if (sess?.running == true) Row(Modifier.fillMaxWidth().clickable { showActivity = true }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
            Text(sess.action.ifBlank { "Working…" }, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f), maxLines = 1)
            Text("details", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (sess != null && sess.activity.isNotEmpty()) TextButton(onClick = { showActivity = true }, modifier = Modifier.padding(horizontal = 4.dp)) { Text("Activity log", fontSize = 12.sp) }

        if (sess == null || sess.lines.isEmpty()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (sess?.kind == Session.Kind.CHAT) "What do you want to talk about?" else "What do you want to make?", style = MaterialTheme.typography.headlineSmall)
                val ideas = if (sess?.kind == Session.Kind.CHAT) listOf("Explain how the internet works in simple words", "Help me write a friendly message", "Give me 5 ideas for a weekend project")
                    else listOf("Make me a simple website about my hobby", "Make a to-do list app I can open in the browser", "Explain what is in this project")
                ideas.forEach { sug -> OutlinedButton(onClick = { sess?.let { s.send(it, sug) } }, modifier = Modifier.fillMaxWidth()) { Text(sug) } }
                if (sess?.kind == Session.Kind.CODE) Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(s.autoEdit, { s.changeAutoEdit(it) }); Spacer(Modifier.width(8.dp))
                    Text("Let the AI edit files without asking (you can always Undo)", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(sess.lines.toList()) { l ->
                if (l.kind == ChatLine.Kind.FILE) { FileCard(s, sess, l.text) { linkFor = it }; return@items }
                val cs = MaterialTheme.colorScheme
                val (bg, fg) = when (l.kind) {
                    ChatLine.Kind.USER -> cs.secondaryContainer to cs.onSurface
                    ChatLine.Kind.AI -> cs.surfaceVariant to cs.onSurface
                    ChatLine.Kind.TOOL -> cs.surfaceContainer to cs.onSurfaceVariant
                    else -> cs.surfaceContainer to cs.error
                }
                SelectionContainer {
                    Text(l.text, color = fg, fontSize = if (l.kind == ChatLine.Kind.TOOL) 12.sp else 15.sp,
                        fontFamily = if (l.kind == ChatLine.Kind.TOOL) FontFamily.Monospace else FontFamily.Default,
                        modifier = Modifier.fillMaxWidth().background(bg, RoundedCornerShape(14.dp)).padding(12.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { mic.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)) }) { Icon(Icons.Default.Mic, "Speak") }
            OutlinedTextField(input, { input = it }, placeholder = { Text(if (sess?.kind == Session.Kind.CHAT) "Message…" else "Describe what to build or fix…") }, modifier = Modifier.weight(1f), maxLines = 5, shape = RoundedCornerShape(20.dp))
            Spacer(Modifier.width(8.dp))
            if (sess?.running == true) FilledIconButton(onClick = { s.stop(sess) }) { Icon(Icons.Default.Stop, "Stop") }
            else FilledIconButton(onClick = { sess?.let { s.send(it, input); input = "" } }, enabled = input.isNotBlank() && sess != null) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
    }

    if (teamDialog) TeamDialog(s) { teamDialog = false }
    if (showActivity && sess != null) AlertDialog(
        onDismissRequest = { showActivity = false }, title = { Text("What the AI is doing") },
        text = { LazyColumn(Modifier.heightIn(max = 380.dp)) { items(sess.activity.toList().asReversed()) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(vertical = 2.dp)) } } },
        confirmButton = { TextButton(onClick = { showActivity = false }) { Text("Close") } },
    )
    linkFor?.let { rel ->
        AlertDialog(
            onDismissRequest = { linkFor = null; linkResult = null }, title = { Text("Get a direct link") },
            text = {
                Column {
                    if (linkResult == null) Text("This uploads $rel as a secret GitHub gist. Anyone who has the link can open it. Continue?")
                    else SelectionContainer { Text(linkResult!!, fontSize = 13.sp) }
                }
            },
            confirmButton = {
                if (linkResult == null) Button(onClick = { sess?.let { se -> s.publishLink(se, rel) { url, err -> linkResult = url ?: err ?: "Failed" ; if (url != null) clip.setText(AnnotatedString(url)) } }; linkResult = "Uploading…" }) { Text("Upload") }
                else if (linkResult!!.startsWith("http")) TextButton(onClick = { linkFor = null; linkResult = null }) { Text("Link copied — done") } else TextButton(onClick = { linkFor = null; linkResult = null }) { Text("Close") }
            },
            dismissButton = { if (linkResult == null) TextButton(onClick = { linkFor = null }) { Text("Cancel") } },
        )
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TeamDialog(s: AppState, onClose: () -> Unit) {
    val members = s.teamMembers()
    var writer by remember { mutableStateOf(members.lastOrNull()?.first?.id) }
    var checker by remember { mutableStateOf(members.firstOrNull()?.first?.id) }
    @Composable fun picker(title: String, value: String?, set: (String) -> Unit) {
        var open by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(open, { open = it }) {
            OutlinedTextField(s.accounts.firstOrNull { it.id == value }?.let { "${it.label} · ${it.model}" } ?: "Choose", {}, readOnly = true, label = { Text(title) }, modifier = Modifier.menuAnchor().fillMaxWidth(), trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) })
            ExposedDropdownMenu(open, { open = false }) { s.accounts.forEach { a -> DropdownMenuItem(text = { Text("${a.label} · ${a.model}") }, onClick = { set(a.id); open = false }) } }
        }
    }
    AlertDialog(
        onDismissRequest = onClose, title = { Text("Team") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (s.teamAuto) "The app picked this team for you. Change it only if you want." else "You chose this team.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            picker("Writer (best answer)", writer) { writer = it }
            picker("Checker (small, fast)", checker) { checker = it }
        } },
        confirmButton = { Button(onClick = { val w = writer; val c = checker; if (w != null && c != null) s.setTeam(w, c); onClose() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { s.changeTeamAuto(true); onClose() }) { Text("Automatic") } },
    )
}

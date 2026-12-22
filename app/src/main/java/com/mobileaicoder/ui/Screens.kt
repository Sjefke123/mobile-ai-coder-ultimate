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

private enum class Tab(val label: String) { CHATS("Chats"), CODE("Code"), LOGIN("Login"), MORE("More") }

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
                        icon = { Icon(when (t) { Tab.CHATS -> Icons.Default.AutoAwesome; Tab.CODE -> Icons.Default.Code; Tab.LOGIN -> Icons.Default.Key; Tab.MORE -> Icons.Default.MoreHoriz }, t.label) },
                        label = { Text(t.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.secondaryContainer, selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().statusBarsPadding()) {
            when (tab) {
                Tab.CHATS -> AgentScreen(s, Session.Kind.CHAT) { tab = Tab.LOGIN }
                Tab.CODE -> CodeScreen(s) { tab = Tab.LOGIN }
                Tab.LOGIN -> LoginScreen(s)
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
                Text("Sorry about that. This is saved in More → Problems & reports, so you can look at it or send it later when you continue with the developer.", fontSize = 13.sp)
                Spacer(Modifier.height(8.dp)); SelectionContainer { Text(report.take(3000), fontFamily = FontFamily.Monospace, fontSize = 11.sp) } } },
            confirmButton = { Button(onClick = { com.mobileaicoder.util.safeStart(ctx, Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, s.problemReport()), "Share report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); s.dismissCrash() }) { Text("Share report") } },
            dismissButton = { Row { TextButton(onClick = { clip.setText(AnnotatedString(s.problemReport())); s.notice = "Copied" }) { Text("Copy") }; TextButton(onClick = { s.dismissCrash() }) { Text("Later") } } },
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Welcome", style = MaterialTheme.typography.headlineSmall)
        Text("Choose how you want to log in. Tap one:", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LoginChooser(s)
        Text("Keys are stored encrypted on this phone. More choices later: More → Accounts.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PickRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null); Spacer(Modifier.width(12.dp)); Text(label, fontSize = 14.sp)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f)); Switch(checked, null)
    }
}

@Composable
private fun SummaryCard(s: AppState, sess: Session, text: String) {
    val entry = text.substringBefore('\n'); val files = text.substringAfter('\n').split(',').filter { it.isNotBlank() }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("✓ Done — ${files.size} file${if (files.size == 1) "" else "s"} in your project", style = MaterialTheme.typography.titleSmall)
            Text(files.take(6).joinToString("\n") + if (files.size > 6) "\n… and ${files.size - 6} more" else "", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            if (entry.isNotBlank()) Button(onClick = { s.openWebsite(sess, entry) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Spacer(Modifier.width(8.dp)); Text("Open website") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { s.openFolder(sess) }) { Text("Open folder") }
                OutlinedButton(onClick = { s.zipAndShare(sess.name) }) { Text("Share ZIP") }
            }
            Text("All files are in the folder Documents/MobileAICoder/${sess.name}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
private fun CodeScreen(s: AppState, goLogin: () -> Unit) {
    var view by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(view == 0, { view = 0 }, label = { Text("Chat with AI") })
            FilterChip(view == 1, { view = 1 }, label = { Text("Files") })
        }
        Box(Modifier.weight(1f)) { if (view == 0) AgentScreen(s, Session.Kind.CODE, goLogin) else FilesScreen(s) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AgentScreen(s: AppState, kind: Session.Kind, goLogin: () -> Unit) {
    if (s.accounts.isEmpty()) { SetupCard(s); return }
    val sess = if (kind == Session.Kind.CHAT) s.currentChat else s.currentCode
    var input by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var teamDialog by remember { mutableStateOf(false) }
    var showActivity by remember { mutableStateOf(false) }
    var linkFor by remember { mutableStateOf<String?>(null) }
    var linkResult by remember { mutableStateOf<String?>(null) }
    val clip = LocalClipboardManager.current
    val list = rememberLazyListState()
    val lineCount = sess?.lines?.size ?: 0
    LaunchedEffect(lineCount, sess?.key) { if (lineCount > 0) list.animateScrollToItem(lineCount - 1) }
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible) { if (lineCount > 0) list.scrollToItem(lineCount - 1) }   // keep the latest message in view when the keyboard opens
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { input = (input + " " + it).trim() }
    }
    val others = s.sessionList.count { it.running && it != sess }
    val micCtx = LocalContext.current

    var aiSheet by remember { mutableStateOf(false) }
    var optionsSheet by remember { mutableStateOf(false) }
    var personaOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().imePadding()) {
        // 1) one calm header row: what you are in, new, options
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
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
            if (sess != null) IconButton(onClick = { optionsSheet = true }) { Icon(Icons.Default.MoreVert, "Options") }
        }
        // 2) which AI answers (tap to change)
        if (sess != null) AssistChip(onClick = { aiSheet = true }, label = { Text("AI: ${s.aiLabel(kind, sess)}", fontSize = 12.sp, maxLines = 1) }, trailingIcon = { Icon(Icons.Default.ArrowDropDown, null) }, modifier = Modifier.padding(horizontal = 12.dp))
        // 3) at most ONE line of status or hint, never a pile of them
        when {
            sess?.running == true -> Row(Modifier.fillMaxWidth().clickable { showActivity = true }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                Text(sess.action.ifBlank { "Working…" }, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f), maxLines = 1)
                Text("details", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            sess != null && !s.hasCloudAccount() && !s.loginHintDismissed -> Card(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Want stronger AIs?", style = MaterialTheme.typography.titleSmall); Text("Log in to use Claude, GPT, Gemini and more.", fontSize = 12.sp) }
                    Button(onClick = goLogin, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Log in") }
                    IconButton(onClick = { s.dismissLoginHint() }) { Icon(Icons.Default.Close, "Hide") }
                }
            }
            sess != null && s.activeAccount?.kind == ProviderKind.LOCAL_PHONE && s.localKindMismatch(kind, sess) -> Text(
                if (kind == Session.Kind.CHAT) "This is a coder model. For normal chat, install a chat model: More → Setup & components." else "This is a chat model. For code, install a coder model: More → Setup & components.",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            s.activeAccount?.kind == ProviderKind.LOCAL_PHONE && s.localActiveSmall() && sess?.kind == Session.Kind.CHAT ->
                Text("This small on-phone model can be wrong. For facts, use a bigger model or a cloud AI.", fontSize = 11.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            others > 0 -> Text("$others other chat${if (others == 1) " is" else "s are"} working in the background", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }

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
            items(sess.lines.filter { !(sess.kind == Session.Kind.CHAT && it.kind == ChatLine.Kind.TOOL) }) { l ->
                if (l.kind == ChatLine.Kind.FILE) { FileCard(s, sess, l.text) { linkFor = it }; return@items }
                if (l.kind == ChatLine.Kind.SUMMARY) { SummaryCard(s, sess, l.text); return@items }
                val cs = MaterialTheme.colorScheme
                val (bg, fg) = when (l.kind) {
                    ChatLine.Kind.USER -> cs.secondaryContainer to cs.onSurface
                    ChatLine.Kind.AI -> cs.surfaceVariant to cs.onSurface
                    ChatLine.Kind.TOOL -> cs.surfaceContainer to cs.onSurfaceVariant
                    else -> androidx.compose.ui.graphics.Color(0x33E5806F) to cs.onSurface
                }
                var expanded by remember(l) { mutableStateOf(false) }
                val long = l.kind == ChatLine.Kind.AI && (l.text.length > 600 || l.text.count { it == '\n' } > 14)
                val shown = if (long && !expanded) l.text.take(450).substringBeforeLast('\n', l.text.take(450)).trimEnd() + " …" else l.text
                SelectionContainer {
                  Column(Modifier.fillMaxWidth().background(bg, RoundedCornerShape(14.dp)).padding(12.dp)) {
                    Text(shown, color = fg, fontSize = if (l.kind == ChatLine.Kind.TOOL) 12.sp else 15.sp,
                        fontFamily = if (l.kind == ChatLine.Kind.TOOL) FontFamily.Monospace else FontFamily.Default,
                        modifier = Modifier.fillMaxWidth())
                    if (long) TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp)) { Text(if (expanded) "Show less" else "Show more (${l.text.length / 100 * 100}+ characters)", fontSize = 12.sp) }
                  }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                if (i.resolveActivity(micCtx.packageManager) == null) s.notice = "No speech recognition on this phone. Install or enable Google's voice typing, or use the microphone key on your keyboard."
                else try { mic.launch(i) } catch (e: Exception) { s.notice = "Speech input is not available: ${e.message?.take(80)}" }
            }) { Icon(Icons.Default.Mic, "Speak") }
            OutlinedTextField(input, { input = it }, placeholder = { Text(if (sess?.kind == Session.Kind.CHAT) "Message…" else "Describe what to build or fix…") }, modifier = Modifier.weight(1f), maxLines = 5, shape = RoundedCornerShape(20.dp))
            Spacer(Modifier.width(8.dp))
            if (sess?.running == true) FilledIconButton(onClick = { s.stop(sess) }) { Icon(Icons.Default.Stop, "Stop") }
            else FilledIconButton(onClick = { sess?.let { s.send(it, input); input = "" } }, enabled = input.isNotBlank() && sess != null) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
    }

    if (teamDialog) TeamDialog(s) { teamDialog = false }

    if (aiSheet && sess != null) ModalBottomSheet(onDismissRequest = { aiSheet = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp)) {
            Text("Which AI should answer?", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
            PickRow("Automatic (recommended)", sess.accountOverride == null) { s.chooseAi(sess, null); aiSheet = false }
            s.aiChoices().forEach { c -> PickRow(c.label, sess.accountOverride == c.accountId && sess.modelOverride == c.model && sess.localOverride == c.localFile) { s.chooseAi(sess, c); aiSheet = false } }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            PickRow("Log in / add another AI…", false) { aiSheet = false; goLogin() }
        }
    }

    if (optionsSheet && sess != null) ModalBottomSheet(onDismissRequest = { optionsSheet = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp)) {
            Text("Options", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 4.dp))
            PickRow("Persona: " + (Personas.find(sess.persona, s.customPersonas.toList())?.label ?: "default") + if (personaOpen) "  ▴" else "  ▾", false) { personaOpen = !personaOpen }
            if (personaOpen) {
                PickRow("Default", sess.persona == null) { sess.persona = null; personaOpen = false }
                Personas.all(s.customPersonas.toList()).groupBy { it.group }.forEach { (g, ps) ->
                    Text(g, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp, top = 6.dp))
                    ps.forEach { p -> PickRow(p.label, sess.persona == p.id) { sess.persona = p.id; personaOpen = false } }
                }
            }
            if (sess.kind == Session.Kind.CHAT) {
                Text("Team", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 10.dp))
                TeamMode.entries.forEach { m -> PickRow(m.label + if (m != TeamMode.OFF) " — ${m.hint}" else "", s.teamMode == m) { s.changeTeamMode(m) } }
                if (!s.teamPossible()) PickRow("Team needs two different AIs: log in to a second one…", false) { optionsSheet = false; goLogin() }
                else PickRow("Choose writer & checker…", false) { optionsSheet = false; teamDialog = true }
            }
            if (sess.kind == Session.Kind.CODE) {
                SwitchRow("Plan only (the AI changes nothing)", sess.mode == Mode.PLAN) { sess.mode = if (it) Mode.PLAN else Mode.AGENT }
                SwitchRow("Let the AI edit files without asking", s.autoEdit) { s.changeAutoEdit(it) }
                PickRow("Undo the last file change", false) { s.undo(); optionsSheet = false }
            }
            SwitchRow("Read answers aloud", s.speakAnswers) { s.changeSpeak(it) }
            if (sess.activity.isNotEmpty()) PickRow("What did the AI do? (activity log)", false) { optionsSheet = false; showActivity = true }
        }
    }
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

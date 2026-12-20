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

private enum class Tab(val label: String) { PROJECTS("Projects"), AGENT("Agent"), FILES("Files"), TOOLS("Tools"), SETTINGS("Settings") }

@Composable
fun AppRoot(s: AppState) {
    var tab by remember { mutableStateOf(Tab.PROJECTS) }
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
                        icon = { Icon(when (t) { Tab.PROJECTS -> Icons.Default.Folder; Tab.AGENT -> Icons.Default.AutoAwesome; Tab.FILES -> Icons.Default.Code; Tab.TOOLS -> Icons.Default.Build; Tab.SETTINGS -> Icons.Default.Settings }, t.label) },
                        label = { Text(t.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.secondaryContainer, selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().statusBarsPadding()) {
            when (tab) {
                Tab.PROJECTS -> ProjectsScreen(s) { tab = Tab.AGENT }
                Tab.AGENT -> AgentScreen(s)
                Tab.FILES -> FilesScreen(s)
                Tab.TOOLS -> ToolsScreen(s)
                Tab.SETTINGS -> SettingsScreen(s)
            }
        }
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
private fun ProjectsScreen(s: AppState, openAgent: () -> Unit) {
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
private fun AgentScreen(s: AppState) {
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(s.chat.size) { if (s.chat.isNotEmpty()) list.animateScrollToItem(s.chat.size - 1) }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.currentProject ?: "No project open", style = MaterialTheme.typography.titleMedium)
                Text(s.activeAccount?.let { "${it.label} · ${it.model}" + if (s.routing.auto) " · auto-routing" else "" } ?: "No account", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FilterChip(selected = s.mode == Mode.PLAN, onClick = { s.mode = if (s.mode == Mode.PLAN) Mode.AGENT else Mode.PLAN }, label = { Text(s.mode.label) })
            IconButton(onClick = { s.undo() }) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo last file change") }
            IconButton(onClick = { s.newSession() }) { Icon(Icons.Default.AddComment, "New session") }
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

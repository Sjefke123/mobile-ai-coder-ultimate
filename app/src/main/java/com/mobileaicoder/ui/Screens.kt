package com.mobileaicoder.ui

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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobileaicoder.agent.Mode
import com.mobileaicoder.providers.Account
import com.mobileaicoder.providers.ProviderKind

private enum class Tab(val label: String) { PROJECTS("Projects"), AGENT("Agent"), TERMINAL("Terminal"), ACCOUNTS("Accounts"), ABOUT("About") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(s: AppState) {
    var tab by remember { mutableStateOf(Tab.PROJECTS) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(s.notice) { s.notice?.let { snack.showSnackbar(it); s.notice = null } }

    Scaffold(
        containerColor = Color.Black,
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF0B0B0B)) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t, onClick = { tab = t },
                        icon = { Icon(when (t) { Tab.PROJECTS -> Icons.Default.Folder; Tab.AGENT -> Icons.Default.SmartToy; Tab.TERMINAL -> Icons.Default.Terminal; Tab.ACCOUNTS -> Icons.Default.Key; Tab.ABOUT -> Icons.Default.Info }, t.label) },
                        label = { Text(t.label, fontSize = 11.sp) },
                    )
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().statusBarsPadding()) {
            when (tab) {
                Tab.PROJECTS -> ProjectsScreen(s) { tab = Tab.AGENT }
                Tab.AGENT -> AgentScreen(s)
                Tab.TERMINAL -> TerminalScreen(s)
                Tab.ACCOUNTS -> AccountsScreen(s)
                Tab.ABOUT -> AboutScreen()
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
    Column(Modifier.padding(16.dp)) {
        Text("Projects", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(name, { name = it }, label = { Text("New project name") }, singleLine = true, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Button(onClick = { if (s.createProject(name)) { name = ""; openAgent() } }) { Text("Create") }
        }
        Spacer(Modifier.height(12.dp))
        if (s.projects.isEmpty()) Text("No projects yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.projects) { p ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p, style = MaterialTheme.typography.titleMedium, color = if (s.currentProject == p) Emerald else Color.White)
                            val files = remember(p, s.chat.size) { s.workspace?.takeIf { s.currentProject == p }?.list(".") }
                            if (files != null) Text(files.lines().take(6).joinToString("\n"), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { s.openProject(p); openAgent() }) { Text("Open") }
                        IconButton(onClick = { s.deleteProject(p) }) { Icon(Icons.Default.Delete, "Delete project") }
                    }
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
                Text(s.activeAccount?.let { "${it.label} · ${it.model}" } ?: "No account", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FilterChip(selected = s.mode == Mode.PLAN, onClick = { s.mode = if (s.mode == Mode.PLAN) Mode.AGENT else Mode.PLAN }, label = { Text(s.mode.label) })
            IconButton(onClick = { s.undo() }) { Icon(Icons.Default.Undo, "Undo last file change") }
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.chat) { l ->
                val (bg, fg) = when (l.kind) {
                    ChatLine.Kind.USER -> Color(0xFF0E2A1D) to Color.White
                    ChatLine.Kind.AI -> Color(0xFF161616) to Color.White
                    ChatLine.Kind.TOOL -> Color(0xFF0B0B0B) to Color(0xFF9AA0A6)
                    ChatLine.Kind.ERROR -> Color(0xFF2A0E0E) to MaterialTheme.colorScheme.error
                }
                SelectionContainer {
                    Text(l.text, color = fg, fontSize = if (l.kind == ChatLine.Kind.TOOL) 12.sp else 15.sp,
                        fontFamily = if (l.kind == ChatLine.Kind.TOOL) FontFamily.Monospace else FontFamily.Default,
                        modifier = Modifier.fillMaxWidth().background(bg, RoundedCornerShape(12.dp)).padding(10.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it }, placeholder = { Text("Describe what to build or fix…") }, modifier = Modifier.weight(1f), maxLines = 5)
            Spacer(Modifier.width(8.dp))
            if (s.running) FilledIconButton(onClick = { s.stop() }) { Icon(Icons.Default.Stop, "Stop") }
            else FilledIconButton(onClick = { s.send(input); input = "" }, enabled = input.isNotBlank()) { Icon(Icons.Default.Send, "Send") }
        }
    }
}

@Composable
private fun TerminalScreen(s: AppState) {
    var cmd by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(s.terminal.size) { if (s.terminal.isNotEmpty()) list.animateScrollToItem(s.terminal.size - 1) }
    Column(Modifier.fillMaxSize().imePadding().padding(12.dp)) {
        Text("Terminal · ${s.currentProject ?: "no project"}", style = MaterialTheme.typography.titleMedium)
        Text("Runs Android's own shell inside the project folder (120 s timeout per command).", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer(Modifier.weight(1f).padding(vertical = 8.dp)) {
            LazyColumn(state = list) { items(s.terminal) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = if (it.startsWith("$ ")) Emerald else Color.White) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(cmd, { cmd = it }, singleLine = true, placeholder = { Text("command") }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = { s.runTerminal(cmd); cmd = "" }, enabled = cmd.isNotBlank()) { Icon(Icons.Default.PlayArrow, "Run") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountsScreen(s: AppState) {
    var kind by remember { mutableStateOf(ProviderKind.ANTHROPIC) }
    var menu by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var url by remember(kind) { mutableStateOf(kind.defaultBaseUrl) }
    var model by remember(kind) { mutableStateOf(kind.defaultModel) }
    val results = remember { mutableStateMapOf<String, String>() }

    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("AI accounts", style = MaterialTheme.typography.headlineSmall) }
        items(s.accounts, key = { it.id }) { a ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = s.activeAccountId == a.id, onClick = { s.activate(a.id) })
                        Column(Modifier.weight(1f)) {
                            Text(a.label, style = MaterialTheme.typography.titleMedium)
                            Text("${a.kind.label} · ${a.model}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { s.removeAccount(a.id) }) { Icon(Icons.Default.Delete, "Remove account") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { results[a.id] = "Testing…"; s.testAccount(a) { results[a.id] = it } }) { Text("Test connection") }
                        Text(results[a.id].orEmpty(), fontSize = 12.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        item { HorizontalDivider(Modifier.padding(vertical = 8.dp)); Text("Add account", style = MaterialTheme.typography.titleMedium) }
        item {
            ExposedDropdownMenuBox(menu, { menu = it }) {
                OutlinedTextField(kind.label, {}, readOnly = true, label = { Text("Provider") }, modifier = Modifier.menuAnchor().fillMaxWidth(), trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(menu) })
                ExposedDropdownMenu(menu, { menu = false }) { ProviderKind.entries.forEach { k -> DropdownMenuItem(text = { Text(k.label) }, onClick = { kind = k; menu = false }) } }
            }
        }
        item { OutlinedTextField(label, { label = it }, label = { Text("Name (e.g. Work Claude)") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(url, { url = it }, label = { Text("Base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(model, { model = it }, label = { Text("Model") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        if (kind.needsKey) item { OutlinedTextField(key, { key = it }, label = { Text("API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()) }
        item {
            Button(onClick = {
                s.addAccount(Account("", label.ifBlank { kind.label }, kind, url.trim(), model.trim(), key.trim())); label = ""; key = ""
            }, enabled = url.isNotBlank() && model.isNotBlank() && (!kind.needsKey || key.isNotBlank())) { Text("Save account") }
            Text("Keys are encrypted with the Android Keystore and never leave your phone except in requests to the provider you chose.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun AboutScreen() {
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Mobile AI Coder", style = MaterialTheme.typography.headlineSmall, color = Emerald)
        Text("v0.1.0 — foundation release", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Working today: API-key accounts for Claude, OpenAI, Gemini, OpenRouter, DeepSeek, Mistral, Groq, Together, xAI, Ollama, LM Studio and custom servers; a tool-using coding agent (list/read/search/write/edit/delete/run) with per-action approval, plan mode, backups and undo; sandboxed projects; a real shell terminal.")
        Text("Not built yet (see README roadmap): on-device llama.cpp models, OAuth logins, MCP client, skills, plugins, Git, multi-agent mode, code editor, live preview, Linux/Termux-style runtime.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

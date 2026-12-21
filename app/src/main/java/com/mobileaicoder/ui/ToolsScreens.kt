package com.mobileaicoder.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun MoreScreen(s: AppState, goChat: () -> Unit) {
    val names = listOf("Projects", "Accounts", "Git", "Terminal", "ADB", "Skills", "MCP", "Routing", "About")
    var t by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(t, edgePadding = 8.dp, containerColor = MaterialTheme.colorScheme.background, divider = {}) {
            names.forEachIndexed { i, n -> Tab(t == i, { t = i }, text = { Text(n) }) }
        }
        Box(Modifier.fillMaxSize()) {
            when (t) { 0 -> ProjectsScreen(s, goChat); 1 -> AccountsScreen(s); 2 -> GitScreen(s); 3 -> TerminalScreen(s); 4 -> AdbScreen(s); 5 -> SkillsScreen(s); 6 -> McpScreen(s); 7 -> RoutingScreen(s); else -> AboutScreen(s) }
        }
    }
}

@Composable
private fun Mono(text: String, modifier: Modifier = Modifier) =
    SelectionContainer { Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = modifier) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GitScreen(s: AppState) {
    if (s.currentProject == null) { Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Open a project first") }; return }
    var out by remember(s.currentProject) { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var remote by remember { mutableStateOf("") }
    var confirmPush by remember { mutableStateOf<String?>(null) }
    val g = s.git()
    var repo by remember(s.currentProject, s.fsVersion) { mutableStateOf(g?.isRepo == true) }
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Git · ${s.currentProject}", style = MaterialTheme.typography.titleMedium)
        if (!repo) {
            Text("This project is not a git repository yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { s.gitOp({ it.init(); "Initialised" }) { out = it; repo = true } }) { Text("git init") }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { s.gitOp({ "branch: ${it.branch()}\n" + it.status().joinToString("\n").ifBlank { "(clean)" } + "\n\n" + it.log(8).joinToString("\n") }) { out = it } }) { Text("Status") }
                OutlinedButton(onClick = { s.gitOp({ it.diff() }) { out = it } }) { Text("Diff") }
                OutlinedButton(onClick = { s.gitOp({ it.pull(s.gitToken) }) { out = it } }) { Text("Pull") }
                Button(onClick = { s.gitOp({ g2 -> g2.unpushed().joinToString("\n").ifBlank { "(no new commits)" } }) { confirmPush = it } }) { Text("Push…") }
            }
            OutlinedTextField(msg, { msg = it }, label = { Text("Commit message") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { s.gitOp({ it.commitAll(msg, "Mobile AI Coder", "user@mobile-ai-coder.local") }) { out = it; msg = "" } }, enabled = msg.isNotBlank()) { Text("Commit all changes") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(remote, { remote = it }, label = { Text("Remote URL (origin)") }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton(onClick = { s.gitOp({ it.setRemote(remote.trim()); "origin → ${remote.trim()}" }) { out = it } }, enabled = remote.startsWith("http")) { Text("Set") }
            }
        }
        HorizontalDivider()
        Text("GitHub access token (for clone/pull/push of private repos)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        var tok by remember { mutableStateOf(s.gitToken) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(tok, { tok = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(), label = { Text("Personal access token") }, modifier = Modifier.weight(1f))
            TextButton(onClick = { s.saveGitToken(tok); s.notice = "Token saved (encrypted)" }) { Text("Save") }
        }
        if (out.isNotBlank()) Mono(out)
    }
    confirmPush?.let { commits ->
        AlertDialog(onDismissRequest = { confirmPush = null }, title = { Text("Push to origin?") },
            text = { Mono("Commits that will be sent:\n$commits") },
            confirmButton = { Button(onClick = { confirmPush = null; s.gitOp({ it.push(s.gitToken) }) { out = it } }) { Text("Push") } },
            dismissButton = { TextButton(onClick = { confirmPush = null }) { Text("Cancel") } })
    }
}

@Composable
private fun TerminalScreen(s: AppState) {
    var cmd by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(s.terminal.size) { if (s.terminal.isNotEmpty()) list.animateScrollToItem(s.terminal.size - 1) }
    Column(Modifier.fillMaxSize().imePadding().padding(12.dp)) {
        Text("Runs Android's own shell in ${s.currentProject ?: "(open a project)"} · 120 s timeout · also understands `adb connect/shell`.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer(Modifier.weight(1f).padding(vertical = 8.dp)) {
            LazyColumn(state = list) { items(s.terminal) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = if (it.startsWith("$ ")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(cmd, { cmd = it }, singleLine = true, placeholder = { Text("command") }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = { s.runTerminal(cmd); cmd = "" }, enabled = cmd.isNotBlank()) { Icon(Icons.Default.PlayArrow, "Run") }
        }
    }
}

@Composable
private fun AdbScreen(s: AppState) {
    var target by remember { mutableStateOf(s.adbTarget ?: "") }
    var cmd by remember { mutableStateOf("getprop ro.product.model") }
    var out by remember { mutableStateOf("") }
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("ADB over TCP", style = MaterialTheme.typography.titleMedium)
        Text("Talks the real ADB protocol to a device that listens on a TCP port (emulator, TV box, Raspberry Pi, a phone where `adb tcpip 5555` was enabled). " +
            "On first connect the target shows an \"Allow debugging?\" prompt — tick Always allow. Android 11+ Wireless-debugging pairing, USB, install/push/pull are not supported.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(target, { target = it }, label = { Text("host:port (e.g. 192.168.1.20:5555)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { s.updateAdbTarget(target.let { if (':' in it) it else "$it:5555" }); s.runTerminal("adb shell getprop ro.product.model"); out = "Connecting… see Terminal tab for the result, or run a command below." }, enabled = target.isNotBlank()) { Text("Connect") }
            OutlinedButton(onClick = { s.updateAdbTarget(null); out = "Disconnected" }) { Text("Disconnect") }
        }
        Text(if (s.adbTarget != null) "Target: ${s.adbTarget} — the agent can now use adb_shell (with your approval)." else "No target set.", fontSize = 12.sp)
        OutlinedTextField(cmd, { cmd = it }, label = { Text("adb shell …") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(onClick = { out = "Running…"; s.runTerminal("adb shell $cmd"); }, enabled = s.adbTarget != null && cmd.isNotBlank()) { Text("Run in terminal") }
        if (out.isNotBlank()) Text(out, fontSize = 12.sp)
    }
}

@Composable
private fun SkillsScreen(s: AppState) {
    var tick by remember { mutableIntStateOf(0) }
    val sm = remember(s.currentProject, tick) { s.skills() }
    val all = remember(s.currentProject, tick) { sm.all() }
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }; var desc by remember { mutableStateOf("") }; var body by remember { mutableStateOf("") }
    var global by remember { mutableStateOf(true) }
    var q by remember { mutableStateOf("") }
    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("Skills", style = MaterialTheme.typography.titleMedium); Text("SKILL.md files the agent can load automatically when relevant.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { OutlinedTextField(q, { q = it }, label = { Text("Search skills") }, singleLine = true, leadingIcon = { Icon(Icons.Default.Search, null) }, modifier = Modifier.fillMaxWidth()) }
        items(all.filter { q.isBlank() || it.name.contains(q, true) || it.description.contains(q, true) }, key = { it.dir.path }) { k ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(k.name + if (k.global) "  · global" else "  · project", style = MaterialTheme.typography.titleSmall)
                        Text(k.description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(k.enabled, { sm.setEnabled(k, it); tick++ })
                    IconButton(onClick = { sm.remove(k); tick++ }) { Icon(Icons.Default.Delete, "Remove skill") }
                }
            }
        }
        item { HorizontalDivider(); Text("Install from GitHub / URL", style = MaterialTheme.typography.titleSmall) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(url, { url = it }, label = { Text("https://github.com/…/SKILL.md") }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton(onClick = { Thread { runCatching { sm.installFromUrl(url) }.onSuccess { s.notice = "Installed ${it.name}"; url = "" }.onFailure { e -> s.notice = "Install failed: ${e.message?.take(120)}" }; tick++ }.start() }, enabled = url.startsWith("https://")) { Text("Install") }
            }
        }
        item { Text("Create skill", style = MaterialTheme.typography.titleSmall) }
        item { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(desc, { desc = it }, label = { Text("When should the agent use it?") }, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(body, { body = it }, label = { Text("Instructions (markdown)") }, minLines = 3, modifier = Modifier.fillMaxWidth()) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(global, { global = it }); Text(if (global) " Global" else " This project only")
                Spacer(Modifier.weight(1f))
                Button(onClick = { runCatching { sm.create(name, desc, body, global) }.onSuccess { name = ""; desc = ""; body = ""; tick++ }.onFailure { s.notice = it.message } }, enabled = name.isNotBlank() && desc.isNotBlank()) { Text("Save") }
            }
        }
    }
}

@Composable
private fun McpScreen(s: AppState) {
    var name by remember { mutableStateOf("") }; var url by remember { mutableStateOf("https://") }; var token by remember { mutableStateOf("") }
    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("MCP servers", style = MaterialTheme.typography.titleMedium); Text("Remote MCP servers (Streamable HTTP). Their tools appear to the agent as mcp_<server>_<tool> and every call asks for your approval. Local stdio servers are not supported on Android.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(s.mcpServers, key = { it.id }) { m ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(m.name, style = MaterialTheme.typography.titleSmall); Text(m.url, fontSize = 12.sp) }
                        TextButton(onClick = { s.testMcp(m) }) { Text("Test") }
                        IconButton(onClick = { s.removeMcp(m.id) }) { Icon(Icons.Default.Delete, "Remove") }
                    }
                    s.mcpStatus[m.id]?.let { Text(it, fontSize = 12.sp) }
                }
            }
        }
        item { HorizontalDivider(); Text("Add server", style = MaterialTheme.typography.titleSmall) }
        item { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(url, { url = it }, label = { Text("URL") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(token, { token = it }, label = { Text("Bearer token (optional)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()) }
        item { Button(onClick = { s.addMcp(name, url, token); name = ""; token = "" }, enabled = url.startsWith("http") && url.length > 8) { Text("Add") } }
    }
}

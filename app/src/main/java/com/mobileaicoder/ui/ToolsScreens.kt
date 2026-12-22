package com.mobileaicoder.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class MoreItem(val id: String, val title: String, val hint: String)

@Composable
fun MoreScreen(s: AppState, goCode: () -> Unit) {
    var page by remember { mutableStateOf<String?>(null) }
    val groups = listOf(
        "AI" to listOf(MoreItem("accounts", "Accounts (advanced)", "Custom servers, fine settings"), MoreItem("roles", "Which AI for what", "Code, chat, pictures, voice, team"), MoreItem("local", "Local AI", "Models on this phone, speed, memory, GPU"),
            MoreItem("personas", "Personas", "30+ roles and your own"), MoreItem("routing", "Routing", "Automatic model choice and fallback")),
        "Create" to listOf(MoreItem("images", "Pictures", "Make images with AI"), MoreItem("skills", "Skills", "Reusable instructions")),
        "Developer" to listOf(MoreItem("projects", "Projects", "Create, import, export, share"), MoreItem("git", "Git", "Commit, pull, push"), MoreItem("terminal", "Terminal", "Phone shell"),
            MoreItem("adb", "ADB terminal", "Shizuku, root, network, USB"), MoreItem("mcp", "MCP servers", "Extra tools for the agent")),
        "App" to listOf(MoreItem("setup", "Setup & components", "Download what is missing, in one go"), MoreItem("problems", "Problems & reports", "See and send errors later"), MoreItem("about", "About & updates", "Version, update, limits")),
    )
    val current = groups.flatMap { it.second }.firstOrNull { it.id == page }
    if (current == null) {
        LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Text("More", style = MaterialTheme.typography.headlineSmall) }
            groups.forEach { (g, items) ->
                item { Text(g, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp)) }
                items(items.size) { i ->
                    val it = items[i]
                    Card(onClick = { page = it.id }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp)) { Text(it.title, style = MaterialTheme.typography.titleMedium); Text(it.hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    } else Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { page = null }) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(current.title, style = MaterialTheme.typography.titleMedium)
        }
        Box(Modifier.fillMaxSize()) {
            when (current.id) {
                "accounts" -> AccountsScreen(s); "roles" -> RolesScreen(s); "local" -> LocalAiScreen(s); "personas" -> PersonasScreen(s); "routing" -> RoutingScreen(s)
                "images" -> ImagesScreen(s); "skills" -> SkillsScreen(s)
                "projects" -> ProjectsScreen(s) { page = null; goCode() }; "git" -> GitScreen(s); "terminal" -> TerminalScreen(s); "adb" -> AdbScreen(s); "mcp" -> McpScreen(s)
                "setup" -> SetupScreen(s); "problems" -> ProblemsScreen(s)
                else -> AboutScreen(s)
            }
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

private val ADB_SUGGESTIONS = listOf(
    "ls", "ls -la", "pwd", "cd /sdcard", "cd /data/local/tmp", "cat /proc/cpuinfo", "cat /proc/meminfo", "df -h", "free -m", "ps -A", "top -n 1 -b | head -20", "id", "whoami", "uname -a",
    "getprop ro.product.model", "getprop ro.build.version.release", "getprop ro.product.manufacturer", "getprop | grep ro.build",
    "pm list packages", "pm list packages -3", "pm list packages -s", "pm path ", "pm grant ", "pm revoke ", "pm clear ", "pm uninstall --user 0 ", "pm disable-user --user 0 ",
    "am start -n ", "am start -a android.intent.action.VIEW -d https://", "am force-stop ", "am broadcast -a ", "monkey -p  1",
    "dumpsys battery", "dumpsys meminfo", "dumpsys activity activities | grep mResumedActivity", "dumpsys package ", "dumpsys wifi | head -40", "dumpsys window displays | head -30", "dumpsys notification | head -40",
    "settings get global ", "settings put global ", "settings get secure ", "settings put system screen_brightness 100", "settings list global",
    "input tap 500 1000", "input swipe 500 1500 500 500", "input text hello", "input keyevent KEYCODE_HOME", "input keyevent KEYCODE_BACK", "input keyevent 26",
    "screencap -p /sdcard/screen.png", "screenrecord --time-limit 10 /sdcard/rec.mp4", "wm size", "wm density", "svc wifi enable", "svc wifi disable", "svc data enable", "cmd wifi status",
    "logcat -d -t 50", "logcat -d | grep -i error | tail -30", "ip addr", "ip route", "netstat -tuln", "ping -c 3 8.8.8.8", "cat /sdcard/", "cp ", "mv ", "mkdir ", "rm ", "touch ", "chmod ", "find /sdcard -name ", "grep -r ", "reboot",
)
private val DANGEROUS = Regex("(^|[;&| ])(rm\\s+-\\S*[rf]|reboot|shutdown|pm\\s+(uninstall|clear|disable)|dd\\s|mkfs|wipe|format|settings\\s+put|am\\s+force-stop|su\\b)")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdbScreen(s: AppState) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var input by remember { mutableStateOf("") }
    var danger by remember { mutableStateOf<String?>(null) }
    var histIdx by remember { mutableIntStateOf(s.adbHistory.size) }
    var showConn by remember { mutableStateOf(!s.adbReady()) }
    var target by remember { mutableStateOf(s.adbTarget ?: "") }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { s.refreshAdbStatus() }
    LaunchedEffect(s.adbLines.size) { if (s.adbLines.isNotEmpty()) list.animateScrollToItem(s.adbLines.size - 1) }
    fun run(cmd: String) { if (!s.adbReady()) { s.notice = "Not connected yet: pick a connection above"; showConn = true; return }; if (DANGEROUS.containsMatchIn(cmd)) danger = cmd else { s.runAdbLine(cmd); input = ""; histIdx = s.adbHistory.size } }

    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            com.mobileaicoder.adb.AdbMode.entries.forEach { m -> FilterChip(s.adbMode == m, { s.changeAdbMode(m); showConn = true }, label = { Text(m.label, fontSize = 12.sp) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (s.adbReady()) "● ${s.adbLabel()}" else "○ not connected", fontSize = 12.sp, color = if (s.adbReady()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
            TextButton(onClick = { showConn = !showConn }) { Text(if (showConn) "Hide" else "Connection", fontSize = 12.sp) }
            TextButton(onClick = { s.clearAdbScreen() }) { Text("Clear", fontSize = 12.sp) }
        }
        if (showConn) Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (s.adbMode) {
                com.mobileaicoder.adb.AdbMode.SHIZUKU -> {
                    Text("Shizuku gives this app adb rights on this phone, no computer needed. Start Shizuku (it can start itself with Wireless debugging), then allow it here.", fontSize = 12.sp)
                    Text(s.shizukuStatus, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { s.requestShizuku() }) { Text("Allow Shizuku") }
                        OutlinedButton(onClick = { com.mobileaicoder.util.safeStart(ctx, ctx.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api") ?: android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://shizuku.rikka.app/download/"))) { s.notice = it } }) { Text(if (s.shizukuInstalled()) "Open Shizuku" else "Get Shizuku") }
                        TextButton(onClick = { s.refreshAdbStatus() }) { Text("Refresh") }
                    }
                }
                com.mobileaicoder.adb.AdbMode.ROOT -> Text(when (s.rootAvailable) { true -> "Root is available."; false -> "Root is not available on this phone."; null -> "Checking…" }, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                com.mobileaicoder.adb.AdbMode.TCP -> {
                    Text("Another device that listens on a TCP port (emulator, TV box, Raspberry Pi, a phone after `adb tcpip 5555`). Accept the debugging prompt on it the first time.", fontSize = 12.sp)
                    OutlinedTextField(target, { target = it }, label = { Text("host:port (e.g. 192.168.1.20:5555)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = { s.updateAdbTarget(if (':' in target) target else "$target:5555"); showConn = false }, enabled = target.isNotBlank()) { Text("Use this device") }
                }
                com.mobileaicoder.adb.AdbMode.USB -> {
                    Text("Connect another Android device with a USB cable (OTG adapter), turn on USB debugging there, then pick it. Allow USB access here and accept the prompt on the other device.", fontSize = 12.sp)
                    if (s.usbDevices.isEmpty()) Text("No USB devices found.", fontSize = 12.sp)
                    s.usbDevices.forEach { d ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${d.productName ?: d.deviceName}${if (s.hasAdbInterface(d)) " (ADB)" else " (no ADB interface)"}", fontSize = 13.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { s.selectUsb(d); showConn = false }, enabled = s.hasAdbInterface(d)) { Text(if (s.usbSelected == d.deviceName) "Selected" else "Use") }
                        }
                    }
                    TextButton(onClick = { s.refreshAdbStatus() }) { Text("Refresh") }
                }
            }
        }
        SelectionContainer(Modifier.weight(1f)) {
            LazyColumn(state = list) { items(s.adbLines.toList()) { l -> Text(l, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = if (l.endsWith(" $") || " $ " in l.take(80) && l.contains(":")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) } }
        }
        val hints = remember(input) {
            if (input.isBlank()) ADB_SUGGESTIONS.take(12) else ADB_SUGGESTIONS.filter { it.startsWith(input, true) }.ifEmpty { ADB_SUGGESTIONS.filter { it.contains(input, true) } }.take(14)
        }
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) { items(hints) { h -> AssistChip(onClick = { input = h }, label = { Text(h, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1) }) } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (s.adbHistory.isNotEmpty()) { histIdx = (histIdx - 1).coerceAtLeast(0); input = s.adbHistory[histIdx] } }) { Icon(Icons.Default.KeyboardArrowUp, "Previous command") }
            IconButton(onClick = { if (s.adbHistory.isNotEmpty()) { histIdx = (histIdx + 1).coerceAtMost(s.adbHistory.size); input = s.adbHistory.getOrElse(histIdx) { "" } } }) { Icon(Icons.Default.KeyboardArrowDown, "Next command") }
            OutlinedTextField(input, { input = it }, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp), placeholder = { Text("adb shell …") },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send, autoCorrectEnabled = false),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { run(input) }), modifier = Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            FilledIconButton(onClick = { run(input) }, enabled = input.isNotBlank() && !s.adbBusy) { Icon(Icons.Default.PlayArrow, "Run") }
        }
    }
    danger?.let { c ->
        AlertDialog(onDismissRequest = { danger = null }, title = { Text("Run this command?") }, text = { Text("$c\n\nThis can delete data, restart the device or change important settings.", fontFamily = FontFamily.Monospace, fontSize = 13.sp) },
            confirmButton = { Button(onClick = { s.runAdbLine(c); danger = null; input = ""; histIdx = s.adbHistory.size }) { Text("Run") } }, dismissButton = { TextButton(onClick = { danger = null }) { Text("Cancel") } })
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
                TextButton(onClick = { com.mobileaicoder.util.daemon("skill") { runCatching { sm.installFromUrl(url) }.onSuccess { s.notice = "Installed ${it.name}"; url = "" }.onFailure { e -> s.notice = "Install failed: ${e.message?.take(120)}" }; tick++ } }, enabled = url.startsWith("https://")) { Text("Install") }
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

package com.mobileaicoder.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobileaicoder.providers.Account
import com.mobileaicoder.providers.ProviderKind
import com.mobileaicoder.providers.info
import com.mobileaicoder.providers.RoutingConfig
import com.mobileaicoder.providers.Tier

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountsScreen(s: AppState) {
    var kind by remember { mutableStateOf(ProviderKind.ANTHROPIC) }
    var menu by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var tier by remember { mutableStateOf(Tier.STRONG) }
    var url by remember(kind) { mutableStateOf(kind.defaultBaseUrl) }
    var model by remember(kind) { mutableStateOf(kind.defaultModel) }
    val results = remember { mutableStateMapOf<String, String>() }

    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(s.accounts, key = { it.id }) { a ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = s.activeAccountId == a.id, onClick = { s.activate(a.id) })
                        Column(Modifier.weight(1f)) {
                            Text(a.label, style = MaterialTheme.typography.titleMedium)
                            Text("${a.kind.label} · ${a.model} · ${a.tier.label}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        item { Text(kind.info, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (kind == ProviderKind.LOCAL_PHONE) { item { LocalModelCard(s) }; return@LazyColumn }
        item { OutlinedTextField(label, { label = it }, label = { Text("Name (e.g. Work Claude)") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(url, { url = it }, label = { Text("Base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(model, { model = it }, label = { Text("Model") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        if (kind.needsKey) item { OutlinedTextField(key, { key = it }, label = { Text("API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Tier.entries.forEach { FilterChip(tier == it, { tier = it }, label = { Text(it.label) }) } }
        }
        item {
            Button(onClick = { s.addAccount(Account("", label.ifBlank { kind.label }, kind, url.trim(), model.trim(), key.trim(), tier)); label = ""; key = "" },
                enabled = url.isNotBlank() && model.isNotBlank() && (!kind.needsKey || key.isNotBlank())) { Text("Save account") }
            Text("Keys are encrypted with the Android Keystore and only sent to the provider you chose.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
fun RoutingScreen(s: AppState) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Model routing", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Automatic model selection"); Text("Short, simple requests use an account marked Fast; architecture, debugging and big tasks use Strong. Plan mode always uses Strong.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Switch(s.routing.auto, { s.updateRouting(s.routing.copy(auto = it)) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Fallback accounts"); Text("If the chosen account errors (rate limit, outage, bad key), try the next account automatically.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Switch(s.routing.fallback, { s.updateRouting(s.routing.copy(fallback = it)) })
        }
        Text("Set each account's tier when adding it (Settings → Accounts).", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun AboutScreen(s: AppState) {
    val (_, name) = remember { s.currentVersion() }
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Mobile AI Coder", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
        Text("Version $name", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Updates", style = MaterialTheme.typography.titleMedium)
                s.update?.let { Text("New: ${it.versionName}" + if (it.notes.isNotBlank()) " — ${it.notes}" else "") }
                if (s.updateProgress >= 0) LinearProgressIndicator(progress = { s.updateProgress / 100f }, modifier = Modifier.fillMaxWidth())
                if (s.updateStatus.isNotBlank()) Text(s.updateStatus, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { s.checkUpdate(silent = false) }) { Text("Check for updates") }
                    if (s.update != null) Button(onClick = { s.downloadAndInstall() }, enabled = s.updateProgress < 0) { Text("Update now") }
                }
                Text("Updates come from this project's GitHub page; the download is checked with a checksum before installing.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text("Works: Chats and Code as separate tabs; several chats and projects at the same time, also in the background; separate AIs for code, chat, pictures and voice; 30+ personas plus your own; on-device AI with model library and speed/RAM settings; live activity view; files saved automatically to Documents/MobileAICoder; share, save or get a link for anything the AI makes; an ADB terminal with suggestions (Shizuku, root, network or USB cable); a Web tab with “Ask AI about this page”; Git; editor with preview; skills; remote MCP; terminal; ZIP import/export.")
        Text("Not available: Google/OpenAI/Claude OAuth logins, Linux userland (Python/Node/Gradle on the phone), LSP, ADB Wi-Fi pairing without Shizuku, local stdio MCP servers. GPU for the on-device AI is experimental and untested on real phones (falls back to CPU).", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

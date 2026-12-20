package com.mobileaicoder.ui

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.encodeToString
import java.io.File

private val prettyJson = Json { prettyPrint = true }

@Composable
fun FilesScreen(s: AppState) {
    val ws = s.workspace
    if (ws == null) { Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Open a project first", color = MaterialTheme.colorScheme.onSurfaceVariant) }; return }
    var dir by remember(s.currentProject) { mutableStateOf(".") }
    var open by remember(s.currentProject) { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf<Boolean?>(null) } // true = file, false = folder
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    if (open != null) { EditorScreen(s, ws.root, open!!) { open = null }; return }

    val entries = remember(s.fsVersion, dir, s.currentProject) {
        File(ws.resolve(dir).path).listFiles().orEmpty().filter { it.name != ".mobileaicoder" && it.name != ".git" }.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
            if (dir != ".") IconButton(onClick = { dir = if ('/' in dir) dir.substringBeforeLast('/') else "." }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up") }
            Text("${s.currentProject}/${if (dir == ".") "" else dir}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { creating = true }) { Icon(Icons.Default.NoteAdd, "New file") }
            IconButton(onClick = { creating = false }) { Icon(Icons.Default.CreateNewFolder, "New folder") }
        }
        if (entries.isEmpty()) Text("Empty. Create a file or ask the agent to build something.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn {
            items(entries, key = { it.path }) { f ->
                val rel = ws.relative(f)
                ListItem(
                    headlineContent = { Text(f.name) },
                    supportingContent = { if (f.isFile) Text("${f.length()} bytes", fontSize = 12.sp) },
                    leadingContent = { Icon(if (f.isDirectory) Icons.Default.Folder else Icons.Default.Description, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = { IconButton(onClick = { confirmDelete = rel }) { Icon(Icons.Default.Delete, "Delete") } },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { if (f.isDirectory) dir = rel else open = rel },
                )
            }
        }
    }
    creating?.let { isFile ->
        var n by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { creating = null }, title = { Text(if (isFile) "New file" else "New folder") },
            text = { OutlinedTextField(n, { n = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { Button(onClick = {
                runCatching { val rel = if (dir == ".") n.trim() else "$dir/${n.trim()}"; if (isFile) ws.write(rel, "") else ws.resolve(rel).mkdirs(); s.fsVersion++ }.onFailure { s.notice = it.message }
                creating = null
            }, enabled = n.isNotBlank()) { Text("Create") } },
            dismissButton = { TextButton(onClick = { creating = null }) { Text("Cancel") } })
    }
    confirmDelete?.let { rel ->
        AlertDialog(onDismissRequest = { confirmDelete = null }, title = { Text("Delete $rel?") }, text = { Text("A backup is kept; you can restore it with Undo in the Agent tab.") },
            confirmButton = { Button(onClick = { runCatching { ws.delete(rel); s.fsVersion++ }.onFailure { s.notice = it.message }; confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } })
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun EditorScreen(s: AppState, root: File, rel: String, close: () -> Unit) {
    val ws = s.workspace!!
    val file = remember(rel) { ws.resolve(rel) }
    val tooBig = file.length() > 500_000
    val original = remember(rel) { if (tooBig) "" else runCatching { file.readText() }.getOrElse { "" } }
    var text by remember(rel) { mutableStateOf(original) }
    var saved by remember(rel) { mutableStateOf(original) }
    var find by remember { mutableStateOf("") }
    var repl by remember { mutableStateOf("") }
    var showFind by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    val ext = file.extension
    val cs = MaterialTheme.colorScheme
    val hl = remember(cs) { HlColors(keyword = Color(0xFFD97757), string = Color(0xFF8DB580), comment = Color(0xFF8A887E), number = Color(0xFFC9A66B)) }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(rel + if (text != saved) " •" else "", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            if (ext.lowercase() in setOf("html", "htm")) IconButton(onClick = { if (text != saved) { ws.write(rel, text); saved = text }; preview = !preview }) { Icon(if (preview) Icons.Default.Edit else Icons.Default.PlayArrow, "Preview") }
            if (ext.equals("json", true)) IconButton(onClick = { runCatching { text = prettyJson.encodeToString(Json.parseToJsonElement(text)) }.onFailure { s.notice = "Invalid JSON" } }) { Icon(Icons.Default.FormatAlignLeft, "Format JSON") }
            IconButton(onClick = { showFind = !showFind }) { Icon(Icons.Default.Search, "Find") }
            IconButton(onClick = { runCatching { ws.write(rel, text); saved = text; s.fsVersion++; s.notice = "Saved" }.onFailure { s.notice = it.message } }, enabled = text != saved && !tooBig) { Icon(Icons.Default.Save, "Save") }
        }
        if (tooBig) { Text("File is larger than 500 KB — open it with the agent or terminal instead.", Modifier.padding(16.dp)); return@Column }
        if (showFind) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(find, { find = it }, label = { Text("Find") }, singleLine = true, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                OutlinedTextField(repl, { repl = it }, label = { Text("Replace") }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton(onClick = { if (find.isNotEmpty()) { val n = text.split(find).size - 1; text = text.replace(find, repl); s.notice = "$n replaced" } }) { Text("All") }
            }
            if (find.isNotEmpty()) Text("${text.split(find).size - 1} matches", fontSize = 12.sp, modifier = Modifier.padding(start = 16.dp), color = cs.onSurfaceVariant)
        }
        if (preview) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true; settings.allowFileAccess = true; settings.domStorageEnabled = true
                    webViewClient = WebViewClient(); loadUrl("file://${file.path}")
                }
            })
        } else {
            val lines = remember(text) { text.count { it == '\n' } + 1 }
            val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = cs.onSurface, lineHeight = 18.sp)
            Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                Text((1..lines).joinToString("\n"), style = style.copy(color = cs.onSurfaceVariant), modifier = Modifier.padding(end = 8.dp))
                // no soft wrap (keeps line numbers aligned): make the field as wide as its longest line and scroll horizontally
                val widest = remember(text) { text.lineSequence().maxOfOrNull { it.length } ?: 0 }
                Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    BasicTextField(text, { text = it }, textStyle = style, cursorBrush = SolidColor(cs.primary),
                        visualTransformation = remember(ext, hl) { HighlightTransformation(ext, hl) },
                        modifier = Modifier.width(((widest + 4) * 8.2f).dp.coerceAtLeast(320.dp)).heightIn(min = 300.dp))
                }
            }
        }
    }
}

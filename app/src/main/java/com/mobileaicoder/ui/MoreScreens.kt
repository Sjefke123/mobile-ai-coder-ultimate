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
                        OutlinedTextField(if (role == Role.IMAGE && s.imageIsLocal) "On this phone (local picture AI)" else chosen?.let { "${it.label} · ${it.model}" } ?: if (role == Role.CODE || role == Role.CHAT) "Default account" else "Not set", {}, readOnly = true, modifier = Modifier.menuAnchor().fillMaxWidth(), trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) })
                        ExposedDropdownMenu(open, { open = false }) {
                            DropdownMenuItem(text = { Text(if (role == Role.CODE || role == Role.CHAT) "Default account" else "Not set") }, onClick = { s.assignRole(role, null); open = false })
                            if (role == Role.IMAGE) DropdownMenuItem(text = { Text("On this phone (local picture AI)") }, onClick = { s.useLocalImageAi(null); open = false })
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
        Text("Let several AIs work on one chat message. The app sets the team up by itself; switch it off only if you want to choose the members yourself. You can also switch Team on or off in the Chats tab.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { com.mobileaicoder.providers.TeamMode.entries.forEach { m -> FilterChip(s.teamMode == m, { s.changeTeamMode(m) }, label = { Text(m.label, fontSize = 12.sp) }) } }
        Text(s.teamMode.hint, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Set up the team automatically"); Text(if (s.teamAuto) "Team now: " + (s.teamMembers().joinToString { it.second }.ifBlank { "connect an AI first" }) else "You choose the members below.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Switch(s.teamAuto, { s.changeTeamAuto(it) })
        }
        if (!s.teamAuto) s.accounts.forEach { a -> Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(a.id in s.team, { s.toggleTeamMember(a.id) }); Text("${a.label} · ${a.model}", fontSize = 13.sp) } }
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
                Text(if (s.localActiveModel != null) "Running: ${LocalModels.all.firstOrNull { m -> s.fileOf(m).name == s.localActiveModel }?.label ?: s.localActiveModel} on ${s.localBackendLabel}" else "Not running", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (s.localProgress >= 0) LinearProgressIndicator(progress = { s.localProgress / 100f }, modifier = Modifier.fillMaxWidth())
        if (s.localStatus.isNotBlank()) Text(s.localStatus, fontSize = 13.sp, color = if (s.localStatus.startsWith("Failed") || s.localStatus.contains("could not")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        if (s.localActiveModel != null) OutlinedButton(onClick = { s.stopLocal() }) { Text("Stop the model (free RAM)") }

        Text("Models", style = MaterialTheme.typography.titleSmall)
        Text("Recommended for your phone is marked ★. Downloads continue in the background.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val rec = setOf(s.localSpec("Chat").id, s.localSpec("Code").id)
        LocalModels.all.forEach { m ->
            val f = s.fileOf(m); val have = s.localFiles.any { it.name == f.name }; val fits = ramGb >= m.minRamGb
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((if (m.id in rec) "★ " else "") + m.label, style = MaterialTheme.typography.titleSmall)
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
        Text("Picture AI (makes images on this phone)", style = MaterialTheme.typography.titleSmall)
        Text("These models draw pictures without internet or an account. Active picture AI: " + (if (s.imageIsLocal) s.localImageActiveSpec()?.label ?: "none installed" else "not selected (currently: ${s.imageLabel()})"), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        if (!s.localImageSupported) Text("Needs a recent 64-bit ARM phone with the dot-product extension.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        if (s.localImageProgress >= 0) LinearProgressIndicator(progress = { s.localImageProgress / 100f }, modifier = Modifier.fillMaxWidth())
        if (s.localImageStatus.isNotBlank()) Text(s.localImageStatus, fontSize = 13.sp, color = if (s.localImageStatus.startsWith("Failed") || s.localImageStatus.contains("could not")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        com.mobileaicoder.local.LocalImageModels.all.forEach { m ->
            val have = s.imageInstalled(m)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((if (s.imageIsLocal && s.localImageActiveSpec()?.id == m.id) "● " else "") + m.label, style = MaterialTheme.typography.titleSmall)
                        Text("~${m.sizeMb} MB · needs ~${m.minRamGb} GB RAM · ${m.hint}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (have) { TextButton(onClick = { s.useLocalImageAi(m) }) { Text("Use") }; IconButton(onClick = { s.deleteImageModel(m) }) { Icon(Icons.Default.Delete, "Delete picture model") } }
                    else TextButton(onClick = { s.downloadImageModel(m) }, enabled = !s.localImageBusy && s.localImageSupported) { Text("Download") }
                }
            }
        }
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
        val est = draft.estimateRamMb(activeSpec?.sizeMb ?: s.localSpec("Chat").sizeMb)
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
        Text("Photo AI: ${s.imageLabel()}", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
        if (!s.imageConfigured) Text("Choose a Photo AI first: More → AI roles → Photo AI, or install one on this phone: More → Local AI → Picture AI.", color = MaterialTheme.colorScheme.error)
        OutlinedTextField(prompt, { prompt = it }, label = { Text("Describe the picture") }, minLines = 2, modifier = Modifier.fillMaxWidth())
        if (s.imageIsLocal) Text("On this phone a picture takes from 10 seconds to a few minutes; keep the app open or let it run in the background.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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


@Composable
fun SetupScreen(s: AppState) {
    val items = s.setupItems()
    val chosen = items.filter { s.isSetupSelected(it) }
    val totalMb = chosen.sumOf { it.sizeMb }
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Setup & components", style = MaterialTheme.typography.titleMedium)
        Text("The app itself stays small. The big AI files are downloaded here, once. Tick what you want and tap Install: it finds what is missing and sets everything up. You can leave the app while it downloads.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!s.localSupported) Text("This phone can't run on-device AI (needs 64-bit ARM). Use a cloud AI instead.", color = MaterialTheme.colorScheme.error)
        items.forEach { i ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(s.isSetupSelected(i) || i.installed, { s.setupSelected[i.id] = it }, enabled = !i.installed && !s.setupBusy)
                    Column(Modifier.weight(1f)) {
                        Text(i.label, style = MaterialTheme.typography.titleSmall)
                        Text("~${i.sizeMb} MB · ${i.note}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(if (i.installed) "Installed ✓" else "Missing", fontSize = 12.sp, color = if (i.installed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
            }
        }
        if (chosen.isNotEmpty()) Text("Download size: %.1f GB".format(totalMb / 1000.0) + if (!s.onWifi()) " — you are not on Wi-Fi, this may use a lot of mobile data" else "", fontSize = 13.sp, color = if (s.onWifi()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        val p = maxOf(s.localProgress, s.localImageProgress)
        if (s.setupBusy) { if (p >= 0) LinearProgressIndicator(progress = { p / 100f }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth()) }
        Button(onClick = { s.installSetup() }, enabled = !s.setupBusy && chosen.isNotEmpty() && s.localSupported) { Text(if (chosen.isEmpty()) "Everything is installed" else "Install selected") }
        if (s.setupStatus.isNotBlank()) Text(s.setupStatus, fontSize = 13.sp, color = if (s.setupStatus.contains("problems")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        Text("Other add-ons (GPU for the chat model, more models) are in More → Local AI.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}


@Composable
fun ProblemsScreen(s: AppState) {
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { s.refreshProblemLog() }
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Problems & reports", style = MaterialTheme.typography.titleMedium)
        Text("Every crash and error is saved here, so you can look at it later and send it when you continue with the developer. It contains the app and phone version and the error text, never your keys or chats.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(com.mobileaicoder.CrashReporter.deviceInfo(ctx), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { com.mobileaicoder.util.safeStart(ctx, android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, s.problemReport()), "Send report")) { s.notice = it } }, enabled = s.problemLog.isNotBlank()) { Text("Share report") }
            OutlinedButton(onClick = { clip.setText(androidx.compose.ui.text.AnnotatedString(s.problemReport())); s.notice = "Copied: paste it in your chat with the developer" }) { Text("Copy") }
            TextButton(onClick = { s.clearProblemLog() }, enabled = s.problemLog.isNotBlank()) { Text("Clear") }
        }
        if (s.problemLog.isBlank()) Text("No problems recorded. 🎉", fontSize = 13.sp)
        else androidx.compose.foundation.text.selection.SelectionContainer { Text(s.problemLog.take(12_000), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 11.sp) }
    }
}

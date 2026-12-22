package com.mobileaicoder.ui

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.view.ViewGroup
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

val WEB_SITES = listOf("Claude" to "https://claude.ai", "ChatGPT" to "https://chatgpt.com", "Gemini" to "https://gemini.google.com", "DeepSeek" to "https://chat.deepseek.com", "Google" to "https://www.google.com")

/** Turns what the user typed into a loadable address: a URL, host[:port], or a web search. */
fun normalizeAddress(input: String): String {
    val a = input.trim()
    return when {
        a.startsWith("http://") || a.startsWith("https://") -> a
        Regex("^(localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d+)?(/.*)?$").matches(a) -> "http://$a"
        '.' in a && ' ' !in a -> "https://$a"
        else -> "https://www.google.com/search?q=" + java.net.URLEncoder.encode(a, "UTF-8")
    }
}

/** The single WebView lives here so the page (and login) stays when the user switches tabs. */
class WebHolder {
    var view: WebView? = null
    var site by mutableIntStateOf(0)
    var url by mutableStateOf("")
    var progress by mutableIntStateOf(100)
    var error by mutableStateOf<String?>(null)
    var generation by mutableIntStateOf(0)            // bumped when the WebView had to be rebuilt
    val lastUrl = mutableMapOf<String, String>()      // last page per site, so switching sites feels like separate tabs
    var chooser: ((Intent) -> Unit)? = null
    var fileCallback: ValueCallback<Array<Uri>>? = null
    var requestPerm: ((Array<String>, (Boolean) -> Unit) -> Unit)? = null

    fun openSite(i: Int) {
        lastUrl[WEB_SITES[site].first] = url.ifBlank { WEB_SITES[site].second }
        site = i; error = null; progress = 0
        view?.loadUrl(lastUrl[WEB_SITES[i].first] ?: WEB_SITES[i].second)
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createWebView(ctx: Context, h: WebHolder, s: AppState): WebView = WebView(ctx).apply {
    val wv = this
    val st = settings
    st.javaScriptEnabled = true; st.domStorageEnabled = true; st.databaseEnabled = true
    st.useWideViewPort = true; st.loadWithOverviewMode = true
    st.setSupportMultipleWindows(true); st.javaScriptCanOpenWindowsAutomatically = true
    st.mediaPlaybackRequiresUserGesture = false; st.allowFileAccess = false
    st.builtInZoomControls = true; st.displayZoomControls = false
    // plain mobile-Chrome style identity: many sites (bot checks) break on the "; wv" WebView marker
    st.userAgentString = st.userAgentString.replace("; wv", "").replace(Regex("Version/\\d+\\.\\d+ "), "")
    CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(wv, true) }

    setDownloadListener { url, ua, cd, mime, _ ->
        if (url.startsWith("blob:") || url.startsWith("data:")) { s.notice = "This download needs the real browser: tap Browser"; return@setDownloadListener }
        runCatching {
            val req = DownloadManager.Request(Uri.parse(url)).setMimeType(mime).addRequestHeader("User-Agent", ua)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, URLUtil.guessFileName(url, cd, mime))
            CookieManager.getInstance().getCookie(url)?.let { req.addRequestHeader("Cookie", it) }
            (ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            s.notice = "Downloading ${URLUtil.guessFileName(url, cd, mime)} (Downloads folder)"
        }.onFailure { s.notice = "Download failed: ${it.message}" }
    }

    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
            val u = req.url
            if (u.host == "accounts.google.com") {   // Google refuses sign-in inside embedded browsers: hand over to the real browser
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                s.notice = "Google sign-in must happen in your real browser. In this app, log in with e-mail instead."
                return true
            }
            if (u.scheme !in setOf("http", "https", "about", "blob", "data", "javascript")) {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                return true
            }
            return false
        }
        override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) { h.error = null; url?.let { h.url = it } }
        override fun doUpdateVisitedHistory(v: WebView, url: String?, isReload: Boolean) { url?.let { h.url = it; h.lastUrl[WEB_SITES[h.site].first] = it } }
        // if the page's renderer process dies Android would otherwise close the whole app (or show a black screen): rebuild the WebView
        override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
            (v.parent as? ViewGroup)?.removeView(v); v.destroy(); h.view = null; h.generation++
            s.notice = "The page ran out of memory and was reloaded"; return true
        }
        override fun onPageFinished(v: WebView, url: String?) { CookieManager.getInstance().flush() }
        override fun onReceivedError(v: WebView, req: WebResourceRequest, err: WebResourceError) { if (req.isForMainFrame) h.error = err.description.toString() }
    }

    webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(v: WebView, p: Int) { h.progress = p }

        override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            h.fileCallback?.onReceiveValue(null); h.fileCallback = cb
            return try { h.chooser?.invoke(params.createIntent()) ?: throw IllegalStateException(); true }
            catch (e: Exception) { cb.onReceiveValue(null); h.fileCallback = null; false }
        }

        override fun onPermissionRequest(req: PermissionRequest) {   // microphone / camera for voice and photo features of the sites
            val needed = req.resources.mapNotNull { when (it) { PermissionRequest.RESOURCE_AUDIO_CAPTURE -> android.Manifest.permission.RECORD_AUDIO; PermissionRequest.RESOURCE_VIDEO_CAPTURE -> android.Manifest.permission.CAMERA; else -> null } }
            val missing = needed.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isEmpty()) req.grant(req.resources)
            else h.requestPerm?.invoke(missing.toTypedArray()) { ok -> if (ok) req.grant(req.resources) else req.deny() } ?: req.deny()
        }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message): Boolean {
            // links/logins that open a new window: load them in the same page instead of losing them
            val temp = WebView(ctx)
            temp.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean { view.loadUrl(r.url.toString()); return true }
                override fun onPageStarted(v: WebView, url: String?, f: Bitmap?) { if (url?.startsWith("http") == true) { view.loadUrl(url); v.stopLoading() } }
            }
            (resultMsg.obj as WebView.WebViewTransport).webView = temp; resultMsg.sendToTarget(); return true
        }
    }
    setBackgroundColor(android.graphics.Color.TRANSPARENT)
}

@Composable
fun WebScreen(s: AppState, h: WebHolder, goChat: () -> Unit) {
    val ctx = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val gen = h.generation          // re-read when the WebView was rebuilt
    val view = h.view ?: createWebView(ctx, h, s).also { v -> h.view = v; v.loadUrl(h.lastUrl[WEB_SITES[h.site].first] ?: WEB_SITES[h.site].second) }
    var address by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<Pair<String, String>?>(null) }
    var question by remember { mutableStateOf("") }
    var permCallback by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        h.fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data)); h.fileCallback = null
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res -> permCallback?.invoke(res.values.all { it }); permCallback = null }
    DisposableEffect(Unit) {
        h.chooser = { fileLauncher.launch(it) }
        h.requestPerm = { perms, cb -> permCallback = cb; permLauncher.launch(perms) }
        onDispose { CookieManager.getInstance().flush() }
    }

    LaunchedEffect(h.url, h.site) { if (!focused) address = h.url }
    val canBack = remember(h.url) { view.canGoBack() }
    BackHandler(enabled = canBack) { view.goBack() }
    val browse = { Intent(Intent.ACTION_VIEW, Uri.parse(view.url ?: WEB_SITES[h.site].second)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    Column(Modifier.fillMaxSize()) {
        LazyRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(WEB_SITES.size) { i -> FilterChip(h.site == i, { h.openSite(i) }, label = { Text(WEB_SITES[i].first, fontSize = 12.sp) }) }
        }
        OutlinedTextField(address, { address = it }, singleLine = true, placeholder = { Text("Type an address or search", fontSize = 13.sp) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).onFocusChanged { focused = it.isFocused },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { view.loadUrl(normalizeAddress(address)) }))
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (view.canGoBack()) view.goBack() }) { Text("Back") }
            TextButton(onClick = { if (view.canGoForward()) view.goForward() }) { Text("Forward") }
            TextButton(onClick = { if (h.progress < 100) view.stopLoading() else view.reload() }) { Text(if (h.progress < 100) "Stop" else "Reload") }
            TextButton(onClick = { ctx.startActivity(browse()) }) { Text("Browser") }
            TextButton(onClick = {
                view.evaluateJavascript("(function(){var s=window.getSelection().toString();return s&&s.length>20?s:(document.body?document.body.innerText:'')})()") { raw ->
                    val text = runCatching { (Json.parseToJsonElement(raw) as JsonPrimitive).content }.getOrDefault("")
                    if (text.isBlank()) s.notice = "This page has no readable text yet" else { question = "Summarize this web page and list the key points."; ask = (view.url ?: "") to text }
                }
            }) { Text("Ask AI") }
        }
        if (h.progress < 100) LinearProgressIndicator(progress = { h.progress / 100f }, modifier = Modifier.fillMaxWidth())
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { (view.parent as? ViewGroup)?.removeView(view); view }, update = { it.onResume(); it.requestLayout() })
            h.error?.let { err ->
                Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("This page could not be loaded", style = MaterialTheme.typography.titleMedium)
                    Text(err, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                        Button(onClick = { h.error = null; view.reload() }) { Text("Try again") }
                        OutlinedButton(onClick = { ctx.startActivity(browse()) }) { Text("Open in browser") }
                    }
                }
            }
        }
    }

    ask?.let { (pageUrl, text) ->
        AlertDialog(
            onDismissRequest = { ask = null }, title = { Text("Ask your AI about this page") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Summarize this web page and list the key points.", "Explain this page in simple words.", "List what I need to do, as a checklist.", "Translate the main text to English.").forEach { q ->
                        FilterChip(question == q, { question = q }, label = { Text(q, fontSize = 12.sp) })
                    }
                    OutlinedTextField(question, { question = it }, label = { Text("Or ask your own question") }, modifier = Modifier.fillMaxWidth())
                    Text("Sends the page text (${minOf(text.length, 10_000)} characters) to your own AI account.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { Button(onClick = { s.askAboutPage(pageUrl, text, question.ifBlank { "Summarize this web page." }); ask = null; goChat() }) { Text("Ask") } },
            dismissButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
        )
    }
}

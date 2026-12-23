<p align="center"><img src="docs/icon.png" width="120" alt="Mobile AI Coder icon"></p>

# Mobile AI Coder

An Android app that runs a tool-using AI coding agent directly on your phone — no computer needed.
Kotlin + Jetpack Compose, warm Claude-style design (terracotta accent, light and dark).

**Install on a computer — paste one line, everything else goes by itself:**

Linux or Mac (in *Terminal*):

```
curl -fsSL https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/main/install.sh | bash
```

Windows (press Windows+R, paste, Enter):

```
powershell -c "irm https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/main/install.ps1 | iex"
```

Later the app updates itself with one button (More → Check for updates). More about the computer version: [Desktop](#desktop).

**Download (Android):** [mobile-ai-coder-v0.9.12.apk](https://github.com/Sjefke123/mobile-ai-coder-ultimate/raw/main/releases/mobile-ai-coder-v0.9.12.apk) — open it on your phone and allow "install unknown apps". (Debug-signed build.)

> **v0.9.12:** fixes the browser login: empty “just in case” requests from the browser no longer end it before you are logged in.
>
> **v0.9.11:** Chats show only your messages and the answers; the dark technical lines (which AI, fallbacks, team notes) are gone from Chats and live in the activity log (Options → “What did the AI do?”); errors have a calm red tint instead of black.
>
> **v0.9.10:** the choice of which AI answers is now computed in one tested place (`Router.chain`) used for sending; every error names the AI that failed and what was tried (“local: No credit … (tried or → local)”); the activity log starts each message with “Will try: …”; a stale chosen AI is forgotten instead of blocking fallback.
>
> **v0.9.9:** Automatic mode remembers an AI that has no credit / a refused key and skips it for a while (it is still tried last), the Login tab shows “Skipped in Auto: no credit” with Add credit / Try again; an AI you pick yourself in the chat stays — the app only switches by itself on Automatic; failed team members show one short line instead of an error box; the chat scrolls to the latest message when the keyboard opens.
>
> **v0.9.8:** calmer chat screen — one header row (title, new chat, Options), one AI chip, at most one hint line; AI choice and all options (persona, team, plan-only, auto-edit, undo, read aloud, activity log) are in two bottom sheets with big tappable rows instead of stacked chips and drop-down menus that lay over the chat.
>
> **v0.9.7:** in Code the AI now builds the files itself instead of pasting code (it is sent back once if it pastes code), ends with one card: **Open website** (served from a tiny server on the phone, opens in your browser), **Open folder** (Documents/MobileAICoder/<project>) and Share ZIP; long answers fold with “Show more”. If the AI you use fails (no credit, bad key, no internet) the app moves on by itself: a free OpenRouter model, then the on-phone model (started automatically). Team does the same.
>
> **v0.9.6:** Chats shows a “Log in” banner while only the on-phone AI is connected (and “Log in / add another AI…” in the AI menu); Team does nothing (and says so) when only one AI is connected; the header and the chat now always agree on which on-phone model is used; a hint appears when a coder model is used for normal chat.
>
> **v0.9.5:** the Web tab is now **Login**: only logging in and keys (connected accounts with test/remove, and the login chooser). The website list and address field are gone.
>
> **v0.9.4:** fixes the crash when tapping the microphone on a phone without speech recognition (and every other “open another app” call is now crash-proof); every crash/error is kept in More → Problems & reports so it can be viewed and sent later; network calls fall back to encrypted DNS when the phone cannot resolve a host (fixes “Unable to resolve host openrouter.ai”); a login chooser (OpenRouter browser login, Gemini, Claude, OpenAI, DeepSeek, Groq, Mistral, on-phone) on the first screen and in the Log in tab.
>
> **v0.9.2:** **Log in with the browser** (Web tab or first-run screen): official OpenRouter login (Google/GitHub/e-mail) gives the app a key automatically, then Claude/GPT/Gemini/DeepSeek/free models work in the app; pick the model per chat in the chat header. Team is faster: the best AI answers at once and a small AI only checks it (Quick check); choose team and model right in the chat. Not tested against the live OpenRouter service yet.
>
> **v0.9.1:** More → Setup & components finds what is missing (chat AI, code AI, picture AI for this phone) and installs the selected parts in one go, with size and Wi-Fi hint. The build now fails if the APK nears GitHub's 100 MB file limit (currently ~59 MB).
>
> **v0.9.0:** picture AI on the phone (stable-diffusion.cpp, GGUF: SD-Turbo fast / SD 1.5 detailed; More → Local AI → Picture AI) with a clear “Photo AI: …” label, and Team now sets itself up automatically (edit it only if you want).
>
> **v0.8.0:** chat websites (Claude, ChatGPT, Gemini, DeepSeek, Google) now open in your real browser (Custom Tab) — logins, Google sign-in and subscriptions just work; the embedded web view is gone (sites blocked it). Share any page/text to Mobile AI Coder from any app to ask your AI about it (public pages are read by the app); copied API keys are recognised when you come back from the key page.
>
> **v0.7.2:** fixed the crash when the on-phone model stops/switches (a helper thread died with “read interrupted by close()”; every helper thread is now crash-proof), Web tab rebuilt around one WebView (no more blank pages; recovers if the page process dies), model downloads retry, check free storage and explain HTTP errors, the chat header names the AI/model in use.
>
> **v0.7.1:** rebuilt Web tab (pages stay loaded, phone Back button, uploads, downloads, camera/mic for sites, login pop-ups), crash/exit report shown at next start, safer background service, local AI picks a chat model for Chats and a coder model for Code (7B on 12 GB+ phones), lower temperature, stricter “do not guess” prompt, warning for small models.
>
> **v0.7.0:** new layout (Chats default · Code with Files inside · Web · More as a grouped menu), real ADB terminal with suggestions (Shizuku / root / network / USB), GPU build of the local model (experimental, falls back to CPU), fix for the `--mlock` start error, “Ask AI” on any web page.
>
> **v0.6.0 — big update:** several chats at once (also in the background), Code and Chats, separate AI for code/chat/pictures/voice, pictures, voice, 30+ personas, team chats, live activity view, local-AI model library and speed/RAM settings, ADB via Shizuku/root/network, share/save/link for anything the AI makes, automatic folder `Documents/MobileAICoder`, Web chats tab. See [docs/SPEC.md](docs/SPEC.md) for what is done and what is not.
>
> **v0.5.0 — AI on your phone in one tap:** the app bundles llama.cpp (`libllamaserver.so`, arm64, CPU). Chat → *On phone* → *Install on-phone AI* downloads a Qwen2.5-Coder model sized to your RAM (0.5B / 1.5B / 3B), starts it and connects it — no Termux needed. **Not yet tested on a real phone** (the sandbox has no ARM device and no access to Hugging Face): the build, packaging, download/resume logic and process handling are unit-tested, but expect to report first-run issues. Needs a phone with ARMv8.2 dot-product (most phones since ~2018); CPU only.
>
> **v0.4.0 — in-app updates:** More → About → *Check for updates* (also checks at start). Updating needs v0.4.0 installed once by hand; later versions install over it. Signed with the fixed public debug key in `app/debug.keystore` (replace it with your own before any public release).
>
> **v0.3.0 — simplified.** First launch: pick Google / Claude / OpenAI / On-phone, paste one key, start chatting. Three tabs (Chat, Files, More); a project is created automatically; file edits are auto-approved by default (Undo available), while deletes, commands, git, ADB and MCP still ask. Every provider shows plain-language setup help.
>
> **v0.2 features below.** Everything listed under "Works" is implemented and covered by unit tests on the JVM.
> The UI has **not yet been run on a physical device or emulator** — please report crashes.

## Works

| Area | Details |
|---|---|
| AI providers | API-key accounts: Anthropic Claude, OpenAI, Google Gemini, OpenRouter, DeepSeek, Mistral, Groq, Together, xAI, Ollama, LM Studio, custom OpenAI- and Anthropic-compatible servers. Multiple accounts, switching, per-account model, connection test. Keys sit in the Android Keystore (AES-256-GCM). |
| Model routing | Optional automatic Fast/Strong selection per request, ordered fallback to other accounts when one fails. |
| Agent | Real tool loop: list/read/search/write/edit/delete files, run shell commands, load skills, git status/diff/commit, ADB shell, MCP tools. **Every change or command needs your approval.** Plan mode is read-only. Stop button, undo, resumable sessions per project, `AGENTS.md`/`CLAUDE.md` are read as project instructions. |
| Specialist agents | `delegate` tool: architect, debugger, tester, security, reviewer, performance, docs and UI agents analyse read-only and report back (so they cannot overwrite each other's files); the main agent applies changes. Not parallel. |
| Files & editor | File browser, create/delete, editor with syntax highlighting, line numbers, find/replace, JSON formatting, live HTML preview in a WebView. |
| Git | init, clone (token for private repos), status, diff, commit, pull, push — push shows the commits to be sent and asks first. Pure-Java JGit. |
| Skills | `SKILL.md` skills: create, global or per-project, enable/disable, search, install from a GitHub/https URL (validated). The agent sees the skill list and loads what's relevant. |
| MCP | Remote MCP servers over Streamable HTTP (JSON or SSE), bearer token, connection test, tools exposed to the agent. |
| ADB | Real ADB protocol client over TCP with RSA auth: `adb connect host:port`, `adb shell …` in the terminal and as an agent tool. See limits below. |
| Terminal | Android's shell in the project folder (timeout, output cap). |
| Projects | Sandboxed storage; ZIP import/export through the system file picker (zip-slip protected). |

## Limits (not built / not possible without more)

* **On-device models:** built in (see v0.5.0 above) but CPU-only, one model family (Qwen2.5-Coder), small models are much weaker at using tools than cloud models, and generation is slow and warm. No GPU/Vulkan, no model browser/import yet. Rebuild the native binary with `native/build-llama-server.sh`.
* **"Sign in with Google":** not possible without a Google Cloud OAuth client owned by the app publisher. The simplest real route is a free Gemini key from aistudio.google.com/apikey (sign in with your Google account there).
* **Google / OpenAI / Claude OAuth logins:** not built — they need client IDs registered to the app owner. Claude/ChatGPT *subscription* logins are intentionally not used; official API keys only.
* **Linux userland (Python, Node, Gradle, Rust… on the phone):** not built. The terminal only has what Android's own shell offers, so the app cannot build Android projects on the phone itself.
* **ADB:** plain TCP only (emulators, TV boxes, Raspberry Pi, devices with `adb tcpip 5555`). Android 11+ *Wireless debugging* pairing (TLS), USB, `install`/`push`/`pull` are not supported. The first connection shows an "Allow debugging?" prompt on the target.
* **MCP:** no local stdio servers (Android cannot spawn them); remote only.
* No LSP / autocomplete; one terminal tab; the multi-agent mode is advisory, not parallel.

## Build

```
./gradlew :app:testDebugUnitTest :app:assembleDebug     # APK: app/build/outputs/apk/debug/app-debug.apk
```

`.github/workflows/build.yml` builds the debug APK on every push (download from the run's *Artifacts*).
The release build is unminified and signed with the debug key; create your own keystore before publishing.

## Tests

17 JVM tests: sandbox/undo/search/run, Anthropic + OpenAI request/response mapping, agent loop approve/deny and plan mode,
specialist delegation, Git commit/diff/push/clone against a local remote, skills, MCP (JSON + SSE), routing + fallback,
session persistence, ZIP (incl. zip-slip), and the ADB handshake against a fake adbd (RSA signature + public key blob verified).

## Desktop

The computer version (Windows 10/11, macOS 11+, Linux x64) uses the same AI core as the Android app. Nothing else has to be installed; Java is included. The one-line install at the top is the easiest; by hand it works like this:

- **Windows:** [download](https://github.com/Sjefke123/mobile-ai-coder-ultimate/raw/main/releases/desktop/mobile-ai-coder-win-x64.zip), right-click the ZIP → *Extract all*, then double-click **Mobile AI Coder**. The app is not signed, so Windows may show “Windows protected your PC”.
- **Mac:** download for [Apple chip](https://github.com/Sjefke123/mobile-ai-coder-ultimate/raw/main/releases/desktop/mobile-ai-coder-mac-arm64.zip) or [Intel chip](https://github.com/Sjefke123/mobile-ai-coder-ultimate/raw/main/releases/desktop/mobile-ai-coder-mac-x64.zip), open the ZIP, then open the app. It is not signed by Apple, so macOS blocks it the first time; you decide in *System Settings → Privacy & Security* whether to open it.
- **Linux:** [download](https://github.com/Sjefke123/mobile-ai-coder-ultimate/raw/main/releases/desktop/mobile-ai-coder-linux-x64.tar.gz), unpack, run `./mobile-ai-coder`. `./add-to-menu.sh` adds it to the start menu.

New in 1.4.2: the window shows at once on a Mac where Chrome was never opened before; links that lead out of a project are refused on every system.

New in 1.4.1: a chat that you put on the AI of your computer always stays there, also after a restart; *Automatic* shows which AI it uses, and Settings has a switch to let it use only the AI on your computer; teams no longer run in circles.

New in 1.4.0: **Team** (several AIs work together), pictures and PDFs in chats, encrypted keys and an open terminal. Going back to a version before 1.4.0 means logging in with your keys again.

New in 1.3.0: Dashboard, Local AI, Model Library, Projects (editor, undo, terminal, Git), Downloads, Update Center and Diagnostics. Repair or go back without opening the app: add `MAC_MODE=repair` or `MAC_MODE=rollback` to the install line (Linux/Mac: `curl … | MAC_MODE=rollback bash`; PowerShell: `$env:MAC_MODE='rollback'; irm … | iex`). What is and is not done: [docs/DESKTOP_PLAN.md](docs/DESKTOP_PLAN.md).

Update: the **⟳ Update the app** button, or the **Update Mobile AI Coder** shortcut outside the app (made by the install line).

What it does: **Chats** (with a free AI on the computer, your Claude Code login, or an API key); **Code** projects with the built-in agent, or with the official **Claude Code** or **Gemini CLI** (Login → Code engines → **Install everything**; it also gets Node.js if needed, all in `~/.mobileaicoder`; you log in with the tool’s own login page; Gemini CLI uses your Google Gemini key); **Create** for photos (OpenAI or Gemini key) and films (Google Veo, Gemini key with billing), with download. Files are in `MobileAICoder` in your home folder.

Status: the Linux package was tested from start to finish with a stand-in AI. The Linux installer was tested for real; the Windows installer ran in PowerShell on Linux (without the shortcuts). The Windows and Mac apps were not started on a real Windows PC or Mac yet. Claude Code/Gemini runs, photos and films were tested against stand-ins, not the real paid services.

The app has its own window: through Edge/Chrome/Brave when present, otherwise with OpenJFX, which is fetched once (about 40 MB) from Maven Central.

Known limits: Claude Code and Gemini CLI cannot ask for approval inside this app, so they may edit files, but commands that would need approval are refused; with auto-edit off they only plan. API keys are stored in `~/.mobileaicoder/config.json` (not encrypted). No ADB, personas or Team yet. The free AI on the computer (Login → *Free AI on this computer*) uses the official [llama.cpp](https://github.com/ggml-org/llama.cpp) build, fetched once with a pinned checksum, and models from Hugging Face; it was tested with the real program and a tiny test model, not with the full models.

Build: `./gradlew :desktop:shadowJar`, then `desktop/package/build-packages.sh`.

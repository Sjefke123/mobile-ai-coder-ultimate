# Mobile AI Coder — specification and status

Original master prompt (condensed): a complete AI development environment for Android — universal AI providers (API key, official auth only),
local models, an autonomous coding agent with tool execution and per-action approval, multi-agent specialists, modes (chat/code/agent/plan/debug/research/review),
terminal, project builder, skills, MCP, plugins, editor, file manager, live preview, Git/GitHub, smart model router, project memory, account dashboard,
security (Keystore, approvals, undo, backups), premium UI, Android optimisation, organised storage, in-app install/update, modular architecture.
No mock-ups, no dead buttons; limitations are documented instead of hidden.

## Additions requested later (all in this version unless marked)

| Request | Status |
|---|---|
| Simple: one-minute setup, few steps, 3 tabs | Done (Chat / Files / More, paste one key) |
| Log in outside the app, then use everything inside | Done as OpenRouter browser login (PKCE; Google/GitHub/e-mail on openrouter.ai) → API key stored encrypted → many models in the app (pay per use, some free). Not possible for Claude/ChatGPT subscriptions (no official API for them) |
| Errors can be seen later and sent to the developer | Done: More → Problems & reports (permanent log with app/phone version; share/copy/clear) |
| Login tab only for logins and keys (no website list) | Done in 0.9.5 |
| AI should build things itself; one tap to open the website; one folder with everything | Done in 0.9.7 (nudge against pasted code, “Open website” card via local server, “Open folder”) |
| Automatic fallback to the on-phone model when the cloud AI errors | Done in 0.9.7 (free model → on-phone model; also for Team) |
| Choose what to log in with | Done: login chooser (browser login via OpenRouter, Gemini, Claude, OpenAI, DeepSeek, Groq, Mistral, on-phone) |
| Sign in with a Google account | Not possible as OAuth (needs a Google Cloud client owned by the publisher). Done as: free Gemini key from the user's Google account in one flow; **Web chats** tab for logging into the chat websites yourself |
| Use Claude/ChatGPT *subscriptions* as the AI inside the app | **Declined**: no official API for consumer subscriptions; automating the websites would break their terms. Use API keys; use the Web chats tab to chat there directly |
| In-app updates | Done |
| Help text per provider | Done |
| AI on the phone in one tap, no Termux | Done (bundled llama.cpp) |
| Choose models, import own .gguf, model library with RAM fit | Done |
| Local AI speed/RAM settings (context, threads, batch, mlock, flash-attn, 8-bit cache, parallel chats), CPU build chosen per phone | Done; GPU (Vulkan) build included since 0.7.0 — experimental, automatic CPU fallback |
| Download and chats keep working in the background | Done (foreground service, process-wide state) |
| Several chats/projects at the same time | Done (per-chat state, approvals and activity; local model serves N chats) |
| Separate AI per task: code, chat, pictures, voice | Done (More → AI roles) |
| Make pictures | Done (OpenAI / Gemini image APIs; agent tool `generate_image`); **on-phone picture AI** since 0.9.0 (stable-diffusion.cpp, CPU; models downloaded from Hugging Face; shown as “Photo AI: …”) — not yet tested on a real phone |
| Teams set up by the app itself | Done in 0.9.0 (auto team from connected AIs; with one AI it works as writer + reviewer; editable) |
| Voice in/out | Done (system speech recognizer, system voice or OpenAI speech API) |
| See what the AI is doing | Done (live status line + activity log per chat) |
| Code and Chats as separate categories | Done |
| Several AIs cooperating in one chat | Done (Team: draft → review, or ask everyone) |
| Many more personas, own personas | Done (30+ built-in, custom ones, usable in chat and as agent advisers) |
| ADB via Shizuku or something else; real terminal with suggestions; USB | Done: interactive ADB terminal (cwd, history, command suggestions, confirmation for risky commands) over Shizuku, root, network TCP or USB cable (OTG host) |
| Organised UI: Chats as default tab, Code separate, grouped More menu, Web tab | Done in 0.7.0 (tabs: Chats / Code / Web / More; Files live inside Code) |
| Local AI must not make mistakes / crashes | Improved in 0.7.1 (bigger recommended models, role-matched model, low temperature, no-guessing prompt, crash report). A small model can still be wrong — the app warns; use 7B or a cloud AI for facts |
| Fix error "invalid argument: --mlock" | Fixed: newer llama.cpp uses `--load-mode`; a test now checks every server flag against the list generated from the bundled llama.cpp source |
| Give a direct download link / save / share whatever the AI makes | Done: Share sheet, Save, and a secret-gist link for text files |
| Folder on the phone (not Downloads) where everything goes automatically | Done: `Documents/MobileAICoder/<project>/…`, pictures in `Pictures/MobileAICoder` (no permission needed). Working copies stay in private storage |

## Size policy
The APK must stay under GitHub's 100 MB file limit (build fails above 95 MB; now ~59 MB). Big AI models are never inside the APK: they are downloaded in the app (More → Setup & components / Local AI).
Native programs (llama.cpp, stable-diffusion.cpp) must be inside the APK: modern Android does not allow running programs downloaded into the app's own folder. If the APK ever gets too big, the plan is to move the large native binaries (picture engine, GPU build) into small add-on APKs signed with the same key and installed from inside the app.

## Known gaps
OAuth logins; Linux userland on the phone (Python/Node/Gradle); LSP; ADB Wi-Fi pairing without Shizuku; stdio MCP;
parallel multi-agent execution (specialists are read-only advisers); 32-bit ARM and x86 phones for the local model.
Everything above was built and unit-tested on a PC; the app UI and the native model server have only been exercised by the owner's phone so far.

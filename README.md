# Mobile AI Coder Ultimate

An Android app that runs a tool-using AI coding agent directly on your phone, no computer needed.
Kotlin + Jetpack Compose, AMOLED black with an emerald (#00FF88) accent.

> **Status: v0.1.0 foundation.** The master spec is large; this release implements a real, tested core and
> is explicit about what is not built yet. Nothing in the UI is a mock-up: every button does what it says.

**Download (Android):** [mobile-ai-coder-v0.1.0.apk](https://github.com/Sjefke123/mobile-ai-coder-ultimate/raw/main/releases/mobile-ai-coder-v0.1.0.apk) — open it on your phone and allow "install unknown apps".

## What works today

| Area | Details |
|---|---|
| AI providers | API-key accounts for Anthropic Claude, OpenAI, Google Gemini (OpenAI endpoint), OpenRouter, DeepSeek, Mistral, Groq, Together, xAI, Ollama, LM Studio, custom OpenAI-compatible and custom Anthropic-compatible servers. Multiple accounts, switch active account, per-account model, connection test, delete. |
| Key storage | AES-256-GCM key in the Android Keystore; secrets are never logged and never put in error messages. |
| Coding agent | Real tool loop: `list_dir`, `read_file`, `search`, `write_file`, `edit_file`, `delete_path`, `run_command`. Loads `AGENTS.md` / `CLAUDE.md` from the project as instructions. Stop button. |
| Safety | Every write/edit/delete/command needs your explicit approval (shown first). Plan mode exposes read-only tools only. Paths are sandboxed to the project (`../` and symlink escapes rejected). Every overwrite/delete is backed up and undoable. |
| Projects | Create / open / delete sandboxed projects in the app's private storage. |
| Terminal | Runs Android's own shell inside the project folder with a timeout. |

## Not built yet (roadmap)

On-device llama.cpp models, OAuth / Google sign-in, MCP client, skills, plugins, Git (clone/commit/push),
multi-agent orchestration, syntax-highlighting editor, live preview, Linux userland (Termux-style) for
Python/Node/Gradle on the phone, model router, persistent sessions, SAF import/export.
Claude/ChatGPT *subscription* logins are intentionally not implemented: only official API keys are used.

## Build

```
./gradlew :app:testDebugUnitTest :app:assembleDebug     # APK: app/build/outputs/apk/debug/app-debug.apk
```

GitHub Actions (`.github/workflows/build.yml`) builds the debug APK on every push; download it from the run's
*Artifacts* — you can do this on the phone itself.

## Verified

* 10 JVM unit tests pass (sandbox escape, backup/undo, unique-edit rule, search/run/timeout, Anthropic + OpenAI request/response mapping incl. tool calls, error handling without leaking keys, agent loop honouring approve/deny and plan mode).
* Debug and release APKs compile. **Not yet run on a physical device or emulator** — please report any crash.
* The release APK is signed with the debug key; create your own keystore before publishing.

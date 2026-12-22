# Desktop app: audit, plan and status (version 1.3.1)

Backup made before this round: branch `backup/voor-1.3.0`.

## Audit (before)
Kotlin/JVM app with a local web interface; shared AI core with the Android app. Working: chats, code projects, Claude Code and
Gemini CLI, local models (llama.cpp), photos and films, one-line installer. Missing or weak: no project backup or undo, no editor,
terminal or Git screen, no diagnostics, no rollback or repair, plain text only in chats, and the GitHub build had been failing.

## Status
| Part | Done | Not done |
|---|---|---|
| Speed | Start times in Diagnostics; nothing is downloaded or asked from the network before the window opens (without Chrome/Edge/Brave the own window is fetched in the background) | No measurement on Windows or Mac hardware |
| Updater | Works without the app; resume, checksum, new copy tested before install, previous version kept, rollback, repair, history, shortcuts | No code signing (needs paid certificates); no delta updates |
| Local AI | Hardware overview, settings, import, own models, pause/resume, stop; Ollama as a normal login | Model list is small; VRAM only as reported by llama.cpp |
| Chats | Markdown, code blocks with colours and copy, export, text files attached, word-by-word answers (Claude Code, OpenAI-style services and the AI on the computer) | No streaming for API-key Claude or Gemini CLI; no images or PDFs as attachments |
| Code | Editor, compare, undo, backups, terminal (one command at a time), Git status/commit/history | No interactive terminal; no automatic test or dependency analysis beyond what the AI does |
| Self repair | Checks and safe repairs in Diagnostics, error log with keys blanked, damaged settings restored | No repair of the operating system or drivers |
| Security | Local server with token, keys readable only by your user, path checks | Keys on the computer are not encrypted |

## Tests
Automated: `./gradlew :desktop:test` and the *Desktop* workflow, which installs, updates, rolls back and repairs the real packages
on Windows, Linux and both Mac types. Not tested with automation: a real Claude or Gemini account, real photos or films,
the full-size local models, and how the window looks on real Windows and Mac screens.

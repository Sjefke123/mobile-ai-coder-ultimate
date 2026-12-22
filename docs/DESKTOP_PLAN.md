# Desktop app: audit, plan and status (version 1.4.0)

Backup made before the 1.3.0 round: branch `backup/voor-1.3.0`.

## Audit (before)
Kotlin/JVM app with a local web interface; shared AI core with the Android app. Working: chats, code projects, Claude Code and
Gemini CLI, local models (llama.cpp), photos and films, one-line installer. Missing or weak: no project backup or undo, no editor,
terminal or Git screen, no diagnostics, no rollback or repair, plain text only in chats, and the GitHub build had been failing.

## Status
| Part | Done | Not done |
|---|---|---|
| Speed and looks | Start times in Diagnostics; GitHub starts the real app on Windows and Mac, measures it and keeps screenshots on branch `ci-screenshots` | Old or slow hardware is not measured |
| Updater | Works without the app; resume, checksum, new copy tested before install, previous version kept, rollback, repair, history, shortcuts | Not signed: Windows and Apple code signing need paid certificates in the owner's name |
| Keys | Encrypted (AES-GCM); main key in Windows DPAPI, Mac Keychain or Linux keyring | Linux without a keyring falls back to a private file (basic protection) |
| Chats | Markdown, code blocks, pictures, PDF and code files, word-by-word answers, export | Scanned PDFs have no text to read (Claude Code can still look at them); small local models cannot see pictures |
| Team | A lead divides the job, 2 to 4 helpers work at the same time, the lead checks and joins | Helpers cannot talk to each other while working |
| Code | Editor, compare, undo, backups, open terminal, Git | The terminal is not a full one: programs that draw on the whole screen do not work |
| Local AI | Hardware overview, settings, import, own models, pause and resume | Model list is small |

## Tests
Automated: `./gradlew :desktop:test` on Windows, Linux and Mac; install, rollback and repair of the real packages; a real small
local model on all three. By hand: a real Claude Code account (chat, picture, PDF, writing files, a team of two) and a real
2 GB model on Linux. Not tested: a real Gemini account, API keys of paid services, real photos or films.

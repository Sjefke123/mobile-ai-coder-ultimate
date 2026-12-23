package com.mobileaicoder.agent

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * The true place of a file, with every linked folder followed. A link to something that does not exist is refused: writing to it would
 * make the file at the other end. On Windows Java's canonicalFile leaves links as they are, so there they are followed here.
 */
fun realPlace(f: File, windows: Boolean = File.separatorChar == '\\'): File {
    val c = f.canonicalFile
    var there: File? = c; val rest = ArrayDeque<String>()
    while (there != null && !there.exists()) {
        if (Files.isSymbolicLink(there.toPath())) throw java.io.IOException("This link leads nowhere: ${there.name}")
        rest.addFirst(there.name); there = there.parentFile
    }
    if (!windows || there == null) return c
    return rest.fold(there.toPath().toRealPath().toFile()) { a, n -> File(a, n) }
}

/**
 * A sandboxed view of one project directory. Every path is resolved against the project root;
 * anything that escapes it (../, symlinks) is rejected. Overwrites and deletions are backed up so they can be undone.
 */
class Workspace(root: File) {
    val root: File = realPlace(root)
    private val internalDir = File(this.root, ".mobileaicoder")
    private val backups = File(internalDir, "backups")

    fun resolve(rel: String): File {
        val f = realPlace(File(root, rel))
        require(f.path == root.path || f.path.startsWith(root.path + File.separator)) { "Path escapes the project: $rel" }
        return f
    }

    fun relative(f: File): String = f.relativeTo(root).path.ifEmpty { "." }

    fun list(rel: String = "."): String {
        val d = resolve(rel)
        require(d.isDirectory) { "Not a directory: $rel" }
        val entries = d.listFiles().orEmpty().filter { it.name != ".mobileaicoder" && it.name != ".git" }.sortedWith(compareBy({ !it.isDirectory }, { it.name }))
        return if (entries.isEmpty()) "(empty)" else entries.joinToString("\n") { if (it.isDirectory) it.name + "/" else "${it.name} (${it.length()} bytes)" }
    }

    fun read(rel: String, maxChars: Int = 60_000): String {
        val f = resolve(rel)
        require(f.isFile) { "Not a file: $rel" }
        val t = f.readText()
        return if (t.length > maxChars) t.take(maxChars) + "\n…[truncated, ${t.length} chars total]" else t
    }

    fun write(rel: String, content: String) {
        val f = resolve(rel)
        require(!f.isDirectory) { "$rel is a directory" }
        backup(f)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    fun writeBytes(rel: String, bytes: ByteArray) {
        val f = resolve(rel); require(!f.isDirectory) { "$rel is a directory" }
        backup(f); f.parentFile?.mkdirs(); f.writeBytes(bytes)
    }

    fun edit(rel: String, old: String, new: String) {
        val f = resolve(rel)
        require(f.isFile) { "Not a file: $rel" }
        val t = f.readText()
        var n = 0
        if (old.isNotEmpty()) { var i = t.indexOf(old); while (i >= 0) { n++; i = t.indexOf(old, i + old.length) } }
        require(n == 1) { if (n == 0) "old_text not found in $rel" else "old_text occurs $n times in $rel; include more context" }
        backup(f)
        f.writeText(t.replace(old, new))
    }

    fun delete(rel: String) {
        val f = resolve(rel)
        require(f != root) { "Refusing to delete the project root" }
        require(f.exists()) { "Does not exist: $rel" }
        if (f.isDirectory) {
            f.walkTopDown().filter { it.isFile }.forEach { backup(it) }
            f.deleteRecursively()
        } else { backup(f); f.delete() }
    }

    fun search(query: String, maxHits: Int = 100): String {
        val hits = mutableListOf<String>()
        root.walkTopDown().onEnter { it.name !in SKIP_DIRS }.filter { it.isFile && it.length() < 1_000_000 }.forEach { f ->
            if (hits.size >= maxHits) return@forEach
            runCatching {
                f.useLines { lines ->
                    lines.forEachIndexed { i, l ->
                        if (hits.size < maxHits && l.contains(query, ignoreCase = true) && '\u0000' !in l) hits += "${relative(f)}:${i + 1}: ${l.trim().take(200)}"
                    }
                }
            }
        }
        return if (hits.isEmpty()) "No matches" else hits.joinToString("\n")
    }

    /** Runs a shell command in the project directory. Output is capped; the process is killed on timeout. */
    fun run(command: String, timeoutSec: Long = 60): String {
        val p = ProcessBuilder(if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) listOf("cmd", "/c", command) else listOf("sh", "-c", command)).directory(root).redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = com.mobileaicoder.util.daemon("cmd-reader") { p.inputStream.bufferedReader().useLines { ls -> ls.forEach { if (out.length < 20_000) out.appendLine(it) } } }
        val done = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!done) { p.destroyForcibly(); out.appendLine("[killed: timeout after ${timeoutSec}s]") }
        reader.join(2000)
        return out.toString().trimEnd() + (if (done) "\n[exit ${p.exitValue()}]" else "")
    }

    // ---- backups / undo ----
    private fun backup(f: File) {
        val seq = (backups.list()?.mapNotNull { it.toLongOrNull() }?.maxOrNull() ?: 0L) + 1
        val dir = File(backups, seq.toString().padStart(8, '0')).also { it.mkdirs() }
        File(dir, "path").writeText(relative(f))
        if (f.isFile) f.copyTo(File(dir, "content"), overwrite = true)
    }

    /** Reverts the most recent file change. Returns a description, or null if there is nothing to undo. */
    fun undoLast(): String? {
        val dir = backups.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name } ?: return null
        val target = resolve(File(dir, "path").readText())
        val saved = File(dir, "content")
        val msg = if (saved.exists()) { target.parentFile?.mkdirs(); saved.copyTo(target, overwrite = true); "Restored ${relative(target)}" }
        else { target.delete(); "Removed newly created ${relative(target)}" }
        dir.deleteRecursively()
        return msg
    }

    /** Short overview (file tree + a few small key files) so small models do not have to discover everything with tool calls. */
    fun contextSnapshot(maxChars: Int = 3500): String {
        val files = root.walkTopDown().onEnter { it.name !in SKIP_DIRS }.filter { it.isFile }.take(80).toList()
        if (files.isEmpty()) return "(the project is empty)"
        val sb = StringBuilder("Files:\n"); files.forEach { sb.appendLine("- ${relative(it)} (${it.length()} bytes)") }
        val keys = files.filter { it.length() < 4000 && it.name.lowercase() in setOf("readme.md", "index.html", "package.json", "main.py", "agents.md", "claude.md") }.take(3)
        keys.forEach { sb.appendLine("\n--- ${relative(it)} ---"); sb.appendLine(runCatching { it.readText() }.getOrDefault("")) }
        return sb.toString().take(maxChars)
    }

    fun instructions(): String =
        listOf("AGENTS.md", "CLAUDE.md").map { File(root, it) }.filter { it.isFile }.joinToString("\n\n") { "# ${it.name}\n" + it.readText().take(8000) }

    private companion object { val SKIP_DIRS = setOf(".git", ".mobileaicoder", "node_modules", "build", ".gradle") }
}

package com.mobileaicoder.desktop

import com.mobileaicoder.agent.Workspace
import com.mobileaicoder.git.GitManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Copies of a project made before the AI works on it, so every change can be looked at and taken back. */
class Backups(private val root: File, private val keep: Int = 10, private val maxFiles: Int = 3000, private val maxBytes: Long = 150_000_000) {
    private val skip = setOf(".git", ".mobileaicoder", "node_modules", ".gemini", ".claude", "build", "target", ".venv", "__pycache__")
    private fun files(dir: File) = dir.walkTopDown().onEnter { it == dir || (it.name !in skip && !java.nio.file.Files.isSymbolicLink(it.toPath())) }.filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
    private fun rel(f: File, dir: File) = f.relativeTo(dir).path.replace(File.separatorChar, '/')
    private fun home(project: String) = File(root, project.replace(Regex("[^A-Za-z0-9._-]"), "-"))
    fun list(project: String): List<File> = home(project).listFiles()?.filter { it.isDirectory && !it.name.endsWith(".part") }?.sortedByDescending { it.name }.orEmpty()

    /** Null when the project is too big to copy (then nothing is kept, rather than half a copy). */
    @Synchronized fun make(project: String, dir: File): File? {
        val all = files(dir).take(maxFiles + 1).toList()
        if (all.size > maxFiles || all.sumOf { it.length() } > maxBytes) return null
        val name = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val part = File(home(project), "$name.part")
        part.mkdirs()
        all.forEach { f -> val to = File(part, rel(f, dir)); to.parentFile.mkdirs(); f.copyTo(to, true) }
        val done = File(home(project), name); check(part.renameTo(done)) { "Could not save the backup" }
        list(project).drop(keep).forEach { it.deleteRecursively() }
        return done
    }

    /** Files that differ between a backup and the project now: path to "changed", "new" or "deleted". */
    fun changes(backup: File, dir: File): List<Pair<String, String>> {
        val old = files(backup).associateBy { rel(it, backup) }; val now = files(dir).take(maxFiles).associateBy { rel(it, dir) }
        return (old.keys + now.keys).sorted().mapNotNull { p ->
            val a = old[p]; val b = now[p]
            when { a == null -> p to "new"; b == null -> p to "deleted"; a.length() != b.length() || !a.readBytes().contentEquals(b.readBytes()) -> p to "changed"; else -> null }
        }
    }

    /** Puts the project back. The current state is copied first, so this can be undone too. */
    @Synchronized fun restore(project: String, dir: File, name: String? = null): Int {
        val from = list(project).let { l -> if (name == null) l.firstOrNull() else l.firstOrNull { it.name == name } } ?: throw IllegalStateException("There is no backup of this project yet")
        val source = from.copyRecursivelyTo(File(root, ".restore-${System.nanoTime()}"))
        try {
            checkNotNull(make(project, dir)) { "The project is too big to back up, so nothing was changed" }
            val diff = changes(source, dir)
            diff.forEach { (p, what) -> val target = Workspace(dir).resolve(p); if (what == "new") target.delete() else { target.parentFile.mkdirs(); File(source, p).copyTo(target, true) } }
            return diff.size
        } finally { source.deleteRecursively() }
    }
    private fun File.copyRecursivelyTo(to: File): File { to.mkdirs(); copyRecursively(to, true); return to }

    /** A small line-by-line comparison: lines start with "+ ", "- " or "  ". */
    fun diff(backup: File, dir: File, path: String): String {
        fun read(root: File): List<String> { val f = Workspace(root).resolve(path); if (!f.isFile) return emptyList(); require(f.length() < 400_000) { "This file is too big to compare" }; return f.readText().lines() }
        val a = read(backup); val b = read(dir); require(a.size <= 2500 && b.size <= 2500) { "This file is too long to compare" }
        val n = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) n[i][j] = if (a[i] == b[j]) n[i + 1][j + 1] + 1 else maxOf(n[i + 1][j], n[i][j + 1])
        val out = StringBuilder(); var i = 0; var j = 0
        while (i < a.size || j < b.size) when {
            i < a.size && j < b.size && a[i] == b[j] -> { out.appendLine("  " + a[i]); i++; j++ }
            i < a.size && (j >= b.size || n[i + 1][j] >= n[i][j + 1]) -> out.appendLine("- " + a[i++])
            else -> out.appendLine("+ " + b[j++])
        }
        return out.toString()
    }
}

/** Git for a project on this computer, using the same library as the Android app. */
object ProjectGit {
    fun info(dir: File): Pair<String, List<String>>? {
        if (!File(dir, ".git").isDirectory) return null
        val g = GitManager(dir)
        return g.branch() to (g.status() + "" + "History:" + runCatching { g.log(10) }.getOrDefault(emptyList()))
    }
    fun commit(dir: File, message: String): String {
        val g = GitManager(dir); if (!File(dir, ".git").isDirectory) g.init()
        return g.commitAll(message.ifBlank { "Save my work" }, "Mobile AI Coder", "app@localhost")
    }
}

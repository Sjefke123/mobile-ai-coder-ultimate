package com.mobileaicoder.git

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.TextProgressMonitor
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.FileTreeIterator
import java.io.ByteArrayOutputStream
import java.io.File

/** Thin wrapper over JGit (pure Java, runs on Android). The token is only used for the remote call that needs it. */
class GitManager(private val dir: File) {

    private fun creds(token: String?) = token?.takeIf { it.isNotBlank() }?.let { UsernamePasswordCredentialsProvider("x-access-token", it) }
    private inline fun <T> git(block: (Git) -> T): T = Git.open(dir).use(block)
    val isRepo: Boolean get() = File(dir, ".git").exists()

    fun init() { Git.init().setDirectory(dir).setInitialBranch("main").call().close(); ensureIgnore() }

    private fun ensureIgnore() {
        val f = File(dir, ".gitignore")
        if (!f.exists() || !f.readText().contains(".mobileaicoder")) f.appendText(".mobileaicoder/\n")
    }

    fun branch(): String = git { it.repository.branch ?: "(detached)" }

    fun status(): List<String> = git { g ->
        val s = g.status().call()
        buildList {
            s.added.forEach { add("A  $it") }; s.changed.forEach { add("M  $it") }; s.modified.forEach { add(" M $it") }
            s.removed.forEach { add("D  $it") }; s.missing.forEach { add(" D $it") }; s.untracked.forEach { add("?? $it") }
            s.conflicting.forEach { add("UU $it") }
        }
    }

    /** Unified diff of working tree (staged + unstaged) against HEAD. */
    fun diff(): String = git { g ->
        val repo = g.repository
        val out = ByteArrayOutputStream()
        DiffFormatter(out).use { f ->
            f.setRepository(repo)
            val head = repo.resolve("HEAD^{tree}")
            val oldTree = CanonicalTreeParser().also { p -> if (head != null) repo.newObjectReader().use { r -> p.reset(r, head) } }
            val entries = f.scan(oldTree, FileTreeIterator(repo)).filter { !it.newPath.startsWith(".mobileaicoder/") && !it.oldPath.startsWith(".mobileaicoder/") }
            entries.forEach { f.format(it) }
        }
        out.toString(Charsets.UTF_8).ifBlank { "(no changes)" }.take(30_000)
    }

    fun commitAll(message: String, name: String, email: String): String = git { g ->
        require(message.isNotBlank()) { "Commit message is empty" }
        ensureIgnore()
        g.add().addFilepattern(".").call()
        g.add().addFilepattern(".").setUpdate(true).call()
        val c = g.commit().setSign(false).setMessage(message).setAuthor(name, email).setCommitter(name, email).call()
        c.id.abbreviate(8).name() + " " + c.shortMessage
    }

    fun log(n: Int = 10): List<String> = git { g ->
        if (g.repository.resolve("HEAD") == null) emptyList()
        else g.log().setMaxCount(n).call().map { it.id.abbreviate(7).name() + " " + it.shortMessage }
    }

    /** Commits that exist locally but not on the remote-tracking branch — shown to the user before pushing. */
    fun unpushed(): List<String> = git { g ->
        val repo = g.repository
        val head = repo.resolve("HEAD") ?: return@git emptyList()
        val remote = repo.resolve("refs/remotes/origin/${repo.branch}")
        RevWalk(repo).use { w ->
            w.markStart(w.parseCommit(head))
            if (remote != null) w.markUninteresting(w.parseCommit(remote))
            w.map { it.id.abbreviate(7).name() + " " + it.shortMessage }
        }
    }

    fun setRemote(url: String) = git { g ->
        val c = g.repository.config
        c.setString("remote", "origin", "url", url)
        c.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*")
        c.save()
    }

    fun push(token: String?): String = git { g ->
        val res = g.push().setRemote("origin").setCredentialsProvider(creds(token)).call()
        res.flatMap { it.remoteUpdates }.joinToString("\n") { "${it.remoteName}: ${it.status}" }.ifBlank { "Nothing pushed" }
    }

    fun pull(token: String?): String = git { g ->
        val r = g.pull().setCredentialsProvider(creds(token)).call()
        if (r.isSuccessful) "Pull ok: ${r.mergeResult?.mergeStatus ?: "up to date"}" else "Pull failed: ${r.mergeResult?.mergeStatus}"
    }

    fun branches(): List<String> = git { g -> g.branchList().call().map { Repository_shortName(it.name) } }
    private fun Repository_shortName(n: String) = n.removePrefix("refs/heads/")

    fun checkout(name: String, create: Boolean) = git { g -> g.checkout().setName(name).setCreateBranch(create).call(); Unit }

    companion object {
        fun clone(url: String, into: File, token: String?) {
            Git.cloneRepository().setURI(url).setDirectory(into)
                .setCredentialsProvider(token?.takeIf { it.isNotBlank() }?.let { UsernamePasswordCredentialsProvider("x-access-token", it) })
                .call().close()
        }
    }
}

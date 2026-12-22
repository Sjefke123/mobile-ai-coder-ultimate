package com.mobileaicoder.skills

import okhttp3.Request
import java.io.File

data class Skill(val name: String, val description: String, val body: String, val dir: File, val global: Boolean, val enabled: Boolean)

/** Claude-Code-style skills: a folder containing SKILL.md with `name` and `description` frontmatter. */
class SkillManager(private val globalDir: File, private val projectDir: File?, private val fetch: (String) -> String = ::httpGet) {

    fun all(): List<Skill> {
        val out = mutableListOf<Skill>()
        fun scan(root: File?, global: Boolean) {
            root?.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { d ->
                val md = File(d, "SKILL.md")
                if (md.isFile) parse(md.readText())?.let { (n, desc, body) -> out += Skill(n, desc, body, d, global, !File(d, ".disabled").exists()) }
            }
        }
        scan(globalDir, true); scan(projectDir?.let { File(it, ".mobileaicoder/skills") }, false)
        return out
    }

    fun enabled() = all().filter { it.enabled }
    fun find(name: String) = enabled().firstOrNull { it.name.equals(name, true) }

    /** One line per enabled skill for the system prompt so the agent can pick the relevant one itself. */
    fun promptIndex(): String = enabled().joinToString("\n") { "- ${it.name}: ${it.description}" }

    fun setEnabled(s: Skill, on: Boolean) { val m = File(s.dir, ".disabled"); if (on) m.delete() else m.writeText("") }
    fun remove(s: Skill) { s.dir.deleteRecursively() }

    fun create(name: String, description: String, body: String, global: Boolean): Skill {
        val clean = safeName(name)
        val root = if (global) globalDir else File(requireNotNull(projectDir) { "No project open" }, ".mobileaicoder/skills")
        val d = File(root, clean).also { it.mkdirs() }
        File(d, "SKILL.md").writeText("---\nname: $clean\ndescription: ${description.replace("\n", " ")}\n---\n\n$body\n")
        return all().first { it.dir == d }
    }

    /** Installs a SKILL.md from a URL (GitHub blob/raw URLs supported). Validates it before saving. */
    fun installFromUrl(url: String, global: Boolean = true): Skill {
        val raw = toRaw(url.trim())
        val text = fetch(raw)
        val (n, desc, body) = parse(text) ?: throw IllegalArgumentException("Not a valid SKILL.md (needs frontmatter with name and description)")
        return create(n, desc, body, global)
    }

    companion object {
        fun safeName(n: String) = n.trim().lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-').ifBlank { throw IllegalArgumentException("Invalid skill name") }

        fun toRaw(url: String): String {
            require(url.startsWith("https://")) { "Only https URLs are allowed" }
            return Regex("^https://github\\.com/([^/]+)/([^/]+)/blob/(.+)$").replace(url) { "https://raw.githubusercontent.com/${it.groupValues[1]}/${it.groupValues[2]}/${it.groupValues[3]}" }
        }

        fun parse(text: String): Triple<String, String, String>? {
            val m = Regex("^---\\s*\\n(.*?)\\n---\\s*\\n?(.*)$", RegexOption.DOT_MATCHES_ALL).find(text.trim()) ?: return null
            val fm = m.groupValues[1].lines().mapNotNull { l -> l.split(":", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim().trim('"', '\'') } }.toMap()
            val name = fm["name"]?.takeIf { it.isNotBlank() } ?: return null
            val desc = fm["description"]?.takeIf { it.isNotBlank() } ?: return null
            return Triple(safeName(name), desc, m.groupValues[2].trim())
        }

        fun httpGet(url: String): String {
            val c = com.mobileaicoder.util.Net.client()
            c.newCall(Request.Builder().url(url).build()).execute().use { r ->
                require(r.isSuccessful) { "HTTP ${r.code} fetching skill" }
                return r.body!!.string().take(200_000)
            }
        }
    }
}

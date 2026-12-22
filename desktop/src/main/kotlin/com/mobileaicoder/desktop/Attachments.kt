package com.mobileaicoder.desktop

import com.mobileaicoder.providers.Image
import java.io.File
import java.util.Base64

/** Files added to a message. They are saved inside the chat or project, so the AI tools can open them and nothing else. */
class Attachments(private val names: List<String>, private val texts: List<String>, val images: List<Image>) {
    val isEmpty get() = names.isEmpty()
    /** What the chat shows. */
    fun shown(text: String) = if (isEmpty) text else (text + "\n\n📎 " + names.joinToString(", ")).trim()
    /** For services called with a key and for the AI on this computer: the words of the files go inside the message. */
    fun forModel(text: String) = text + texts.joinToString("")
    /** For Claude Code and Gemini CLI: they read the files themselves. */
    fun forTool(text: String) = if (isEmpty) text else text + "\n\nThe user attached these files; read them first: " + names.joinToString(", ") { "attachments/$it" } + texts.joinToString("")

    companion object {
        val NONE = Attachments(emptyList(), emptyList(), emptyList())
        private val pictures = mapOf("png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp")

        /** [files] are name to base64 content, as the page sends them. */
        fun save(dir: File, files: List<Pair<String, String>>): Attachments {
            if (files.isEmpty()) return NONE
            require(files.size <= 6) { "Add at most 6 files at once" }
            val folder = File(dir, "attachments").also { it.mkdirs() }
            val names = mutableListOf<String>(); val texts = mutableListOf<String>(); val images = mutableListOf<Image>()
            for ((raw, data) in files) {
                val clean = raw.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trimStart('.').takeLast(80).ifBlank { "file" }
                var name = clean; var n = 1
                while (File(folder, name).exists()) name = "${clean.substringBeforeLast('.')}-${n++}" + clean.substringAfterLast('.', "").let { if (it.isEmpty() || it == clean) "" else ".$it" }
                val bytes = Base64.getDecoder().decode(data); require(bytes.size <= 8_000_000) { "$clean is too big (8 MB at most)" }
                val type = clean.substringAfterLast('.', "").lowercase()
                val content: String? = when {
                    type in pictures -> null
                    type == "pdf" -> pdfText(bytes, clean)
                    else -> String(bytes, Charsets.UTF_8).also { require(bytes.size <= 400_000 && '\u0000' !in it) { "$clean is not a text file, picture or PDF" } }
                }
                val file = File(folder, name); file.writeBytes(bytes); names += name
                pictures[type]?.let { images += Image(file.absolutePath, it) }
                content?.let { texts += "\n\nFile $name:\n```\n" + it.replace("```", "'''").take(120_000) + "\n```" }
            }
            return Attachments(names, texts, images)
        }

        fun pdfText(bytes: ByteArray, name: String): String = try {
            org.apache.pdfbox.Loader.loadPDF(bytes).use { doc -> org.apache.pdfbox.text.PDFTextStripper().apply { endPage = 60 }.getText(doc) }
                .ifBlank { "(This PDF has no text in it; it is probably scanned pictures.)" }
        } catch (e: Exception) { throw IllegalArgumentException("$name could not be read as a PDF (is it protected with a password?)") }
    }
}

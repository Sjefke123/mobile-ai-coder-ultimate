package com.mobileaicoder.providers

/** Recognises an API key that was copied from a provider's website, so the app can offer to use it. */
object KeyCheck {
    fun looksLike(kind: ProviderKind, text: String): Boolean {
        val t = text.trim()
        if (t.length < 20 || t.any { it.isWhitespace() }) return false
        return when (kind) {
            ProviderKind.GEMINI -> t.startsWith("AIza") && t.length in 30..60
            ProviderKind.ANTHROPIC -> t.startsWith("sk-ant-")
            ProviderKind.OPENAI -> t.startsWith("sk-") && !t.startsWith("sk-ant-")
            else -> true
        }
    }
}

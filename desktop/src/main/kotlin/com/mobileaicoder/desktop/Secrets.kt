package com.mobileaicoder.desktop

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Keys are encrypted (AES-GCM) with a random main key that the operating system guards: Windows DPAPI, the Mac Keychain or the
 * Linux keyring. Without a keyring (some Linux systems) the main key is a file only this user can read, which protects less.
 */
class Secrets(private val dir: File, private val useSystem: Boolean = true) {
    private val info = File(dir, "key.info")          // which store holds the main key; it never changes once chosen
    private val account = "main-" + MessageDigest.getInstance("SHA-256").digest(dir.absolutePath.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
    private var cached: ByteArray? = null

    val store: String get() = info.takeIf { it.isFile }?.readText()?.trim() ?: "not used yet"
    val storeName get() = when (store) { "dpapi" -> "Windows (DPAPI)"; "keychain" -> "the Mac Keychain"; "keyring" -> "the Linux keyring"; "file" -> "a private file (no keyring found: basic protection)"; else -> "nothing saved yet" }

    fun isSealed(v: String) = v.startsWith(PREFIX)
    fun seal(value: String): String {
        if (value.isEmpty() || isSealed(value)) return value
        val k = key(true) ?: return value
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv)) }
        return PREFIX + Base64.getEncoder().encodeToString(iv + c.doFinal(value.toByteArray()))
    }
    /** When the main key cannot be read, the sealed text comes back unchanged so nothing is lost. */
    fun open(value: String): String {
        if (!isSealed(value)) return value
        val k = key(false) ?: return value
        return runCatching {
            val raw = Base64.getDecoder().decode(value.removePrefix(PREFIX))
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, raw, 0, 12)) }
            String(c.doFinal(raw, 12, raw.size - 12))
        }.getOrDefault(value)
    }

    @Synchronized private fun key(create: Boolean): ByteArray? {
        cached?.let { return it }
        val chosen = info.takeIf { it.isFile }?.readText()?.trim()
        if (chosen != null) return read(chosen)?.also { cached = it }
        if (!create) return null
        dir.mkdirs()
        val k = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val system = if (!useSystem) null else when { Os.windows -> "dpapi"; Os.mac -> "keychain"; else -> "keyring" }
        val where = listOfNotNull(system, "file").first { write(it, k) && read(it)?.contentEquals(k) == true }
        info.writeText(where); cached = k; return k
    }

    private fun run(cmd: List<String>, input: String?): String? = runCatching {
        val out = File.createTempFile("mac", ".out")
        try {
            val p = ProcessBuilder(cmd).redirectOutput(out).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            p.outputStream.use { if (input != null) it.write(input.toByteArray()) }
            if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else if (p.exitValue() != 0) null else out.readText().trim()
        } finally { out.delete() }
    }.getOrNull()
    private fun powershell(script: String, input: String) = run(listOf("powershell", "-NoProfile", "-NonInteractive", "-Command", "Add-Type -AssemblyName System.Security; $script"), input)
    private val file get() = File(dir, "master.key")

    private fun write(where: String, k: ByteArray): Boolean {
        val b = Base64.getEncoder().encodeToString(k)   // always passed on standard input, never on a command line
        return when (where) {
            "dpapi" -> powershell("[Convert]::ToBase64String([Security.Cryptography.ProtectedData]::Protect([Convert]::FromBase64String([Console]::In.ReadLine()), \$null, 'CurrentUser'))", b + "\n")
                ?.takeIf { it.isNotBlank() }?.let { File(dir, "key.dpapi").writeText(it); true } ?: false
            "keychain" -> run(listOf("security", "-i"), "add-generic-password -U -s MobileAICoder -a $account -w $b\n") != null
            "keyring" -> run(listOf("secret-tool", "store", "--label=Mobile AI Coder", "app", "mobileaicoder", "account", account), b) != null
            else -> runCatching { file.writeText(b); file.setReadable(false, false); file.setReadable(true, true); file.setWritable(false, false); file.setWritable(true, true); true }.getOrDefault(false)
        }
    }
    private fun read(where: String): ByteArray? {
        val b = when (where) {
            "dpapi" -> File(dir, "key.dpapi").takeIf { it.isFile }?.let { powershell("[Convert]::ToBase64String([Security.Cryptography.ProtectedData]::Unprotect([Convert]::FromBase64String([Console]::In.ReadLine()), \$null, 'CurrentUser'))", it.readText().trim() + "\n") }
            "keychain" -> run(listOf("security", "find-generic-password", "-s", "MobileAICoder", "-a", account, "-w"), null)
            "keyring" -> run(listOf("secret-tool", "lookup", "app", "mobileaicoder", "account", account), null)
            else -> file.takeIf { it.isFile }?.readText()?.trim()
        }
        return b?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }?.takeIf { it.size == 32 }
    }
    companion object { const val PREFIX = "enc1:" }
}

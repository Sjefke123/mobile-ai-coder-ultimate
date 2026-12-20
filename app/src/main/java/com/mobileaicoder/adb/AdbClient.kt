package com.mobileaicoder.adb

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

class AdbException(msg: String) : Exception(msg)

/**
 * Pure-Kotlin ADB client (wire protocol over TCP with RSA auth). Runs `shell:` commands on any adbd that listens on a TCP port
 * (`adb tcpip 5555`, emulators, TV boxes, Raspberry Pi, older Android wireless debugging).
 * NOT supported: Android 11+ "Wireless debugging" (needs TLS pairing), USB, file sync/install.
 */
class AdbClient(private val host: String, private val port: Int, private val key: KeyPair, private val deviceName: String = "mobile-ai-coder") {

    private class Pkt(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun send(o: OutputStream, cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) {
        val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xff }).putInt(cmd xor -1).put(data)
        o.write(b.array()); o.flush()
    }

    private fun read(i: DataInputStream): Pkt {
        val h = ByteArray(24).also { i.readFully(it) }
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int; val a0 = b.int; val a1 = b.int; val len = b.int; b.int; val magic = b.int
        if (magic != cmd xor -1) throw AdbException("Corrupt ADB packet")
        if (len < 0 || len > 1 shl 20) throw AdbException("Bad ADB packet length")
        return Pkt(cmd, a0, a1, ByteArray(len).also { i.readFully(it) })
    }

    /** Connects (authenticating with our key), runs the shell command, returns its combined output. */
    fun shell(command: String, timeoutMs: Int = 30_000): String {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), 8000); s.soTimeout = timeoutMs
            val out = s.getOutputStream(); val inp = DataInputStream(s.getInputStream())
            handshake(out, inp)
            send(out, A_OPEN, 1, 0, "shell:$command\u0000".toByteArray())
            val buf = ByteArrayOutputStream()
            var remote = 0
            while (true) {
                val p = try { read(inp) } catch (e: java.net.SocketTimeoutException) { buf.write("\n[timeout]".toByteArray()); break }
                when (p.cmd) {
                    A_OKAY -> remote = p.arg0
                    A_WRTE -> { buf.write(p.data); remote = p.arg0; send(out, A_OKAY, 1, remote); if (buf.size() > 200_000) break }
                    A_CLSE -> { send(out, A_CLSE, 1, p.arg0); break }
                    else -> {}
                }
            }
            return buf.toString(Charsets.UTF_8).trimEnd()
        }
    }

    private fun handshake(out: OutputStream, inp: DataInputStream) {
        send(out, A_CNXN, 0x01000001, 256 * 1024, "host::$deviceName\u0000".toByteArray())
        var sentKey = false
        repeat(6) {
            val p = read(inp)
            when (p.cmd) {
                A_CNXN -> return
                A_AUTH -> {
                    if (p.arg0 != 1) throw AdbException("Unexpected AUTH type ${p.arg0}")
                    if (!sentKey) { sentKey = true; send(out, A_AUTH, 2, 0, sign(p.data)) }
                    else send(out, A_AUTH, 3, 0, publicKeyBlob(key))  // device shows "Allow USB/ADB debugging?" — user must accept
                }
                else -> throw AdbException("Unexpected reply to connect")
            }
        }
        throw AdbException("Not authorized. Accept the debugging prompt on the target device (tick \"Always allow\") and try again.")
    }

    private fun sign(token: ByteArray): ByteArray {
        val sig = Signature.getInstance("NONEwithRSA"); sig.initSign(key.private)
        sig.update(SHA1_PREFIX + token); return sig.sign()
    }

    companion object {
        const val A_CNXN = 0x4e584e43; const val A_AUTH = 0x48545541; const val A_OPEN = 0x4e45504f
        const val A_OKAY = 0x59414b4f; const val A_WRTE = 0x45545257; const val A_CLSE = 0x45534c43
        val SHA1_PREFIX = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

        fun generateKey(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        fun encodeKey(k: KeyPair): String = Base64.getEncoder().encodeToString(k.private.encoded)
        fun decodeKey(b64: String): KeyPair {
            val kf = KeyFactory.getInstance("RSA")
            val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(b64))) as RSAPrivateCrtKey
            return KeyPair(kf.generatePublic(RSAPublicKeySpec(priv.modulus, priv.publicExponent)), priv)
        }

        /** Public key in Android's `adb_auth` struct format, base64, NUL-terminated. */
        fun publicKeyBlob(k: KeyPair, name: String = "mobile-ai-coder"): ByteArray {
            val pub = k.public as RSAPublicKey
            val words = 64
            val n = pub.modulus
            val two32 = BigInteger.ONE.shiftLeft(32)
            val n0inv = n.mod(two32).modInverse(two32).negate().mod(two32).toInt()
            val rr = BigInteger.ONE.shiftLeft(2048 * 2).mod(n)
            val b = ByteBuffer.allocate(4 + 4 + 4 * words * 2 + 4).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(words).putInt(n0inv)
            fun put(x: BigInteger) { for (i in 0 until words) b.putInt(x.shiftRight(32 * i).and(two32 - BigInteger.ONE).toInt()) }
            put(n); put(rr); b.putInt(pub.publicExponent.toInt())
            return Base64.getEncoder().encode(b.array()) + " $name\u0000".toByteArray()
        }
    }
}

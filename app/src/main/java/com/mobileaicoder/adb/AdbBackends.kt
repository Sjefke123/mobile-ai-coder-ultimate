package com.mobileaicoder.adb

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

enum class AdbMode(val label: String) { SHIZUKU("Shizuku"), ROOT("Root"), TCP("Network"), USB("USB cable") }

/** Runs a shell command with elevated (adb/root) rights. Every backend returns the combined output. */
interface ShellBackend {
    fun shell(cmd: String): String
}

/** Runs inside the process Shizuku starts (shell uid 2000): this is what gives "adb shell" rights on this phone. */
class ShellService : IShellService.Stub() {
    override fun destroy() { System.exit(0) }
    override fun exec(command: String): String = runCommand(listOf("sh", "-c", command), 30)
}

internal fun runCommand(argv: List<String>, timeoutSec: Long): String {
    val p = ProcessBuilder(argv).redirectErrorStream(true).start()
    val out = StringBuilder()
    val t = com.mobileaicoder.util.daemon("adb-reader") { p.inputStream.bufferedReader().useLines { ls -> ls.forEach { if (out.length < 50_000) out.appendLine(it) } } }
    if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) { p.destroyForcibly(); out.appendLine("[killed: timeout after ${timeoutSec}s]") }
    t.join(2000)
    return out.toString().trimEnd()
}

/** Root via `su -c`. */
class RootBackend : ShellBackend {
    override fun shell(cmd: String): String = runCommand(listOf("su", "-c", cmd), 30)
    fun available(): Boolean = try { runCommand(listOf("su", "-c", "id"), 5).contains("uid=0") } catch (e: Exception) { false }
}

/** Uses the Shizuku app's binder to run commands as the adb shell user, on this same phone, without any PC. */
class ShizukuBackend(private val context: Context) : ShellBackend {
    @Volatile private var service: IShellService? = null

    fun installed(): Boolean = try { context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0); true } catch (e: Exception) { false }
    fun running(): Boolean = try { Shizuku.pingBinder() } catch (e: Throwable) { false }
    fun permitted(): Boolean = try { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED } catch (e: Throwable) { false }
    fun requestPermission() { try { Shizuku.requestPermission(4242) } catch (e: Throwable) {} }

    fun status(): String = when {
        !installed() -> "Shizuku is not installed. Install the Shizuku app, start it (it can start itself with Wireless debugging), then come back."
        !running() -> "Shizuku is installed but not running. Open Shizuku and tap Start."
        !permitted() -> "Shizuku is running. Tap \"Allow Shizuku\" to give this app access."
        else -> "Shizuku is ready."
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { service = IShellService.Stub.asInterface(binder); latch?.countDown() }
        override fun onServiceDisconnected(name: ComponentName) { service = null }
    }
    @Volatile private var latch: CountDownLatch? = null

    @Synchronized private fun ensureBound(): IShellService {
        service?.let { if (it.asBinder().pingBinder()) return it }
        check(running()) { status() }
        check(permitted()) { status() }
        latch = CountDownLatch(1)
        val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellService::class.java.name)).daemon(false).processNameSuffix("shell").version(1)
        Shizuku.bindUserService(args, connection)
        check(latch!!.await(8, TimeUnit.SECONDS)) { "Shizuku did not start the shell service in time" }
        return service!!
    }

    override fun shell(cmd: String): String = ensureBound().exec(cmd)
}


/** ADB over a USB cable (this phone acts as USB host, e.g. with an OTG adapter) to another Android device. */
class UsbTransport(private val conn: android.hardware.usb.UsbDeviceConnection, private val iface: android.hardware.usb.UsbInterface,
                   private val epIn: android.hardware.usb.UsbEndpoint, private val epOut: android.hardware.usb.UsbEndpoint, private val timeoutMs: Int) : AdbTransport {
    override fun write(data: ByteArray) {
        var off = 0
        while (off < data.size) {
            val n = conn.bulkTransfer(epOut, data, off, minOf(16384, data.size - off), timeoutMs)
            if (n < 0) throw java.io.IOException("USB write failed")
            off += n
        }
    }
    override fun readFully(n: Int): ByteArray {
        val out = ByteArray(n); var got = 0
        while (got < n) {
            val r = conn.bulkTransfer(epIn, out, got, minOf(16384, n - got), timeoutMs)
            if (r < 0) throw java.net.SocketTimeoutException("USB read timeout")
            got += r
        }
        return out
    }
    override fun close() { runCatching { conn.releaseInterface(iface) }; runCatching { conn.close() } }

    companion object {
        /** Finds the ADB interface (class 0xff, subclass 0x42, protocol 1) of a USB device. */
        fun findAdbInterface(dev: android.hardware.usb.UsbDevice): android.hardware.usb.UsbInterface? =
            (0 until dev.interfaceCount).map { dev.getInterface(it) }.firstOrNull { it.interfaceClass == 0xff && it.interfaceSubclass == 0x42 && it.interfaceProtocol == 1 }

        fun open(mgr: android.hardware.usb.UsbManager, dev: android.hardware.usb.UsbDevice, timeoutMs: Int): UsbTransport {
            val iface = findAdbInterface(dev) ?: throw IllegalStateException("This USB device has no ADB interface (enable USB debugging on it)")
            val eps = (0 until iface.endpointCount).map { iface.getEndpoint(it) }
            val epIn = eps.firstOrNull { it.type == android.hardware.usb.UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == android.hardware.usb.UsbConstants.USB_DIR_IN }
            val epOut = eps.firstOrNull { it.type == android.hardware.usb.UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == android.hardware.usb.UsbConstants.USB_DIR_OUT }
            check(epIn != null && epOut != null) { "USB ADB endpoints not found" }
            val conn = mgr.openDevice(dev) ?: throw IllegalStateException("Could not open the USB device (permission?)")
            check(conn.claimInterface(iface, true)) { "Could not claim the USB ADB interface" }
            return UsbTransport(conn, iface, epIn, epOut, timeoutMs)
        }
    }
}

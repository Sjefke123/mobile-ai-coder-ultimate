package com.mobileaicoder.agent

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object ZipUtil {
    /** Zips a project (without the app's private .mobileaicoder folder). */
    fun zip(dir: File, out: OutputStream) {
        ZipOutputStream(out).use { z ->
            dir.walkTopDown().onEnter { it.name != ".mobileaicoder" }.filter { it.isFile }.forEach { f ->
                z.putNextEntry(ZipEntry(f.relativeTo(dir).path.replace(File.separatorChar, '/'))); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
            }
        }
    }

    /** Extracts a zip, rejecting entries that would escape [dest] (zip-slip) and capping total size. */
    fun unzip(input: InputStream, dest: File, maxBytes: Long = 500L * 1024 * 1024): Int {
        val root = dest.canonicalFile.also { it.mkdirs() }
        var total = 0L; var n = 0
        ZipInputStream(input).use { z ->
            generateSequence { z.nextEntry }.forEach { e ->
                val target = File(root, e.name).canonicalFile
                require(target.path == root.path || target.path.startsWith(root.path + File.separator)) { "Unsafe path in zip: ${e.name}" }
                if (e.isDirectory) target.mkdirs() else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { o -> val buf = ByteArray(8192); while (true) { val r = z.read(buf); if (r < 0) break; total += r; require(total <= maxBytes) { "Zip too large" }; o.write(buf, 0, r) } }
                    n++
                }
            }
        }
        return n
    }
}

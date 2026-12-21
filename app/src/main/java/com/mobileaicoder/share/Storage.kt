package com.mobileaicoder.share

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

/**
 * Everything the AI creates is copied automatically into the public folder  Documents/MobileAICoder/<project>/…  (pictures: Pictures/MobileAICoder; no permission,
 * no setup, visible in any file manager). Working copies stay in the app's private storage so builds and git stay fast and safe.
 */
object Storage {
    const val FOLDER = "MobileAICoder"

    /** Pictures go to Pictures/MobileAICoder (they show up in the Gallery); everything else to Documents/MobileAICoder. Same name = replaced. */
    fun saveToPhone(ctx: Context, src: File, relDir: String = "", name: String = src.name, mime: String = mimeOf(name)): String {
        val image = mime.startsWith("image/")
        val top = if (image) "Pictures" else "Documents"
        val rel = listOf(top, FOLDER, relDir.trim('/')).filter { it.isNotEmpty() }.joinToString("/")
        if (Build.VERSION.SDK_INT >= 29) {
            val coll = if (image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Files.getContentUri("external")
            val existing = ctx.contentResolver.query(coll, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?", arrayOf(name, "$rel/"), null)?.use { c ->
                if (c.moveToFirst()) ContentUris.withAppendedId(coll, c.getLong(0)) else null
            }
            val uri = existing ?: ctx.contentResolver.insert(coll, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime); put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
            }) ?: error("Could not create $rel/$name")
            ctx.contentResolver.openOutputStream(uri, "wt")!!.use { o -> src.inputStream().use { it.copyTo(o) } }
        } else {
            // Android 8–9 would need a permission prompt for public folders; use the app's own folder instead
            val dir = File(ctx.getExternalFilesDir(if (image) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOCUMENTS), "$FOLDER/${relDir.trim('/')}").also { it.mkdirs() }
            src.copyTo(File(dir, name), overwrite = true)
        }
        return "$rel/$name"
    }

    /** Android share sheet for a file (copied to the cache so the target app can read it). */
    fun shareIntent(ctx: Context, src: File, displayName: String = src.name): Intent {
        val copy = File(ctx.cacheDir, "share/$displayName").also { it.parentFile?.mkdirs() }
        src.copyTo(copy, overwrite = true)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", copy)
        return Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mimeOf(displayName)).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "html", "htm" -> "text/html"; "json" -> "application/json"; "zip" -> "application/zip"
        "apk" -> "application/vnd.android.package-archive"; "txt", "md", "kt", "py", "js", "ts", "css", "java", "sh" -> "text/plain"; else -> "application/octet-stream"
    }
}

package com.rahul.downloaderlib.io

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.rahul.downloaderlib.Destination
import com.rahul.downloaderlib.core.Mappers
import com.rahul.downloaderlib.store.DownloadEntity
import java.io.File
import java.io.IOException

/**
 * Atomic publish: rename(.part → final) on the same filesystem, so a reader never sees a half file.
 * For MediaStore: insert with IS_PENDING=1, copy, then IS_PENDING=0.
 */
internal class FilePublisher(private val context: Context) {

    private val authority: String get() = "${context.packageName}.downloader.fileprovider"

    /** Returns the final content Uri as a string. Idempotent for file destinations. */
    fun publish(entity: DownloadEntity, source: File): String = when (val dest = Mappers.destinationOf(entity)) {
        is Destination.AppFiles -> publishToFile(source, safeChild(context.filesDir, dest.relativePath))
        is Destination.AppCache -> publishToFile(source, safeChild(context.cacheDir, dest.relativePath))
        is Destination.PublicDownloads -> publishPublic(source, dest)
    }

    /** Crash after rename but before COMPLETED: the final file is already there and the .part is gone. */
    fun existingPublished(entity: DownloadEntity): Pair<String, Long>? {
        val file = finalFileOrNull(entity) ?: return null
        if (!file.exists()) return null
        val total = entity.totalBytes
        if (total != null && file.length() != total) return null
        return uriFor(file) to file.length()
    }

    fun deletePublished(entity: DownloadEntity) {
        finalFileOrNull(entity)?.delete()
        val uri = entity.finalUri
        if (Mappers.destinationOf(entity) is Destination.PublicDownloads && uri != null) {
            runCatching { context.contentResolver.delete(Uri.parse(uri), null, null) }
        }
    }

    fun isPublishedPresent(entity: DownloadEntity): Boolean {
        finalFileOrNull(entity)?.let { return it.exists() }
        val uri = entity.finalUri ?: return false
        return runCatching {
            context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    private fun finalFileOrNull(entity: DownloadEntity): File? = when (val dest = Mappers.destinationOf(entity)) {
        is Destination.AppFiles -> safeChild(context.filesDir, dest.relativePath)
        is Destination.AppCache -> safeChild(context.cacheDir, dest.relativePath)
        is Destination.PublicDownloads ->
            if (Build.VERSION.SDK_INT >= 29) null else File(legacyPublicDir(), dest.displayName)
    }

    private fun publishToFile(source: File, target: File): String {
        if (source.absolutePath != target.absolutePath) {
            target.parentFile?.mkdirs()
            if (target.exists()) target.delete()
            if (!source.renameTo(target)) {
                // Different filesystem: copy, then delete the source.
                source.copyTo(target, overwrite = true)
                source.delete()
            }
        }
        return uriFor(target)
    }

    private fun publishPublic(source: File, dest: Destination.PublicDownloads): String {
        if (Build.VERSION.SDK_INT < 29) {
            return publishToFile(source, File(legacyPublicDir(), dest.displayName))
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, dest.displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, dest.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out) } }
                ?: throw IOException("Cannot open $uri")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        source.delete()
        return uri.toString()
    }

    private fun legacyPublicDir(): File =
        (context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, "Download"))
            .apply { mkdirs() }

    private fun uriFor(file: File): String = FileProvider.getUriForFile(context, authority, file).toString()

    /** Rejects "../" escapes from the destination's base directory. */
    private fun safeChild(base: File, relativePath: String): File {
        val child = File(base, relativePath).canonicalFile
        require(child.path.startsWith(base.canonicalPath + File.separator)) { "Path escapes destination: $relativePath" }
        return child
    }
}

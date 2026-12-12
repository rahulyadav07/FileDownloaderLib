package com.rahul.downloaderlib.io

import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

internal class InsufficientStorageException(message: String) : IOException(message)

/**
 * Temp-file I/O. In-flight bytes live in noBackupFilesDir (excluded from Auto Backup and never
 * wiped by "Clear cache"). Invariant: db.downloaded_bytes ≤ bytes durably on disk —
 * always fsync, THEN write the checkpoint.
 */
internal class FileSink(private val context: Context) {

    private val dir: File by lazy { File(context.noBackupFilesDir, "downloader").apply { mkdirs() } }

    fun tempFile(id: String): File = File(dir, "$id.part")

    /** Truncates to [size] (bytes after the last checkpoint may never have been synced). Returns the new length. */
    fun truncateTo(file: File, size: Long): Long {
        file.parentFile?.mkdirs()
        RandomAccessFile(file, "rw").use { raf ->
            if (raf.length() != size) raf.setLength(size)
        }
        return size
    }

    fun openForAppend(file: File): SyncedOutput = SyncedOutput(FileOutputStream(file, true))

    /** Fail fast before transferring rather than discovering ENOSPC at 75 %. */
    fun ensureSpace(file: File, remaining: Long) {
        if (remaining <= 0) return
        val needed = (remaining * 1.05).toLong() + RESERVE_BYTES
        val target = file.parentFile ?: dir
        if (Build.VERSION.SDK_INT >= 26) {
            val sm = context.getSystemService(StorageManager::class.java)
            if (sm != null) {
                try {
                    val uuid = sm.getUuidForPath(target)
                    val allocatable = sm.getAllocatableBytes(uuid)
                    if (allocatable < needed) throw InsufficientStorageException("Need $needed bytes, $allocatable allocatable")
                    // Asks the system to clear other apps' caches if that is what it takes.
                    sm.allocateBytes(uuid, needed)
                    return
                } catch (e: InsufficientStorageException) {
                    throw e
                } catch (e: IOException) {
                    throw InsufficientStorageException(e.message ?: "Not enough storage")
                } catch (e: RuntimeException) {
                    // Fall through to StatFs.
                }
            }
        }
        val available = StatFs(target.path).availableBytes
        if (available < needed) throw InsufficientStorageException("Need $needed bytes, $available available")
    }

    fun delete(id: String) {
        tempFile(id).delete()
    }

    /** Ids that have a .part file (for orphan cleanup). */
    fun partIds(): List<String> =
        dir.listFiles()?.filter { it.name.endsWith(".part") }?.map { it.name.removeSuffix(".part") }.orEmpty()

    class SyncedOutput(private val out: FileOutputStream) : AutoCloseable {
        fun write(buffer: ByteArray, offset: Int, length: Int) = out.write(buffer, offset, length)

        /** fsync: costs milliseconds on flash, so only at checkpoints. */
        fun sync() {
            out.flush()
            out.fd.sync()
        }

        override fun close() = out.close()
    }

    private companion object {
        const val RESERVE_BYTES = 20L * 1024 * 1024
    }
}

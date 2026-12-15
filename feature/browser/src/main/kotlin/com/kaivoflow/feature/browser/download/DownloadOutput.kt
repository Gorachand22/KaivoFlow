package com.kaivoflow.feature.browser.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Where a download's bytes go: a pending MediaStore entry in Download/<folder> on Android 10+, a plain file
 * before that. Writes are positional, so many connections can fill different parts of the same file at once.
 */
internal class DownloadOutput private constructor(
    private val channel: FileChannel,
    private val closeable: Closeable,
    private val fd: FileDescriptor,
) : Closeable {

    /**
     * Reserves the whole file on storage before any byte arrives, so parts writing far apart never wait for the
     * file system to grow the file, and a full disk is found now instead of at 90%. Uses fallocate (one call,
     * real blocks); a file system without it still gets the final length.
     */
    fun preallocate(size: Long) {
        if (size <= 0 || channel.size() >= size) return
        val reserved = runCatching { Os.posix_fallocate(fd, 0, size) }.isSuccess
        if (!reserved) runCatching { Os.ftruncate(fd, size) }.onFailure {
            // Last resort: writing the final byte gives the file its length.
            write(size - 1, ByteArray(1), 1)
        }
    }

    /** Thread-safe positional write (FileChannel.write(buffer, position) does not move a shared cursor). */
    fun write(position: Long, data: ByteArray, length: Int) {
        val buffer = ByteBuffer.wrap(data, 0, length)
        var pos = position
        while (buffer.hasRemaining()) pos += channel.write(buffer, pos)
    }

    fun append(data: ByteArray, length: Int, position: Long) = write(position, data, length)

    fun truncate(size: Long) { runCatching { channel.truncate(size) } }

    override fun close() {
        runCatching { channel.force(false) }
        runCatching { channel.close() }
        runCatching { closeable.close() }
    }

    companion object {
        /** Creates the destination. Returns its content URI (10+) or path, and the final display name. */
        fun create(context: Context, folder: String, fileName: String, mime: String?): Triple<String?, String?, String> {
            val relative = Environment.DIRECTORY_DOWNLOADS + "/" + folder.trim('/')
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    // MediaStore adds the extension of the type it is given ("x.m4a" + audio/mp4 → "x.m4a.mp4",
                    // "x.srt" + text/plain → "x.srt.txt"), so the name's own extension decides the type when Android knows it.
                    val byName = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(fileName.substringAfterLast('.', "").lowercase())
                    put(MediaStore.Downloads.MIME_TYPE, byName ?: mime?.takeIf { it.contains('/') && !it.endsWith("*") } ?: "application/octet-stream")
                    put(MediaStore.Downloads.RELATIVE_PATH, relative)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create the file")
                // MediaStore renames on clashes ("video (1).mp4"); read back the real name.
                val actual = context.contentResolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: fileName
                Triple(uri.toString(), null, actual)
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), folder.trim('/')).apply { mkdirs() }
                var file = File(dir, fileName)
                var n = 1
                while (file.exists()) {
                    val stem = fileName.substringBeforeLast('.')
                    val ext = fileName.substringAfterLast('.', "")
                    file = File(dir, if (ext.isEmpty()) "$stem ($n)" else "$stem ($n).$ext")
                    n++
                }
                file.createNewFile()
                Triple(null, file.absolutePath, file.name)
            }
        }

        fun open(context: Context, contentUri: String?, path: String?): DownloadOutput {
            if (contentUri != null) {
                val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(Uri.parse(contentUri), "rw") ?: error("File is gone")
                val stream = FileOutputStream(pfd.fileDescriptor)
                return DownloadOutput(stream.channel, Closeable { runCatching { stream.close() }; pfd.close() }, pfd.fileDescriptor)
            }
            val raf = RandomAccessFile(File(path ?: error("No destination")), "rw")
            return DownloadOutput(raf.channel, raf, raf.fd)
        }

        fun exists(context: Context, contentUri: String?, path: String?): Boolean = when {
            contentUri != null -> runCatching { context.contentResolver.openFileDescriptor(Uri.parse(contentUri), "r")?.use { true } ?: false }.getOrDefault(false)
            path != null -> File(path).exists()
            else -> false
        }

        fun publish(context: Context, contentUri: String?) {
            if (contentUri == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
            val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            runCatching { context.contentResolver.update(Uri.parse(contentUri), values, null, null) }
        }

        /** Free bytes on the shared storage downloads go to. */
        fun freeBytes(): Long = runCatching { android.os.StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(Long.MAX_VALUE)

        fun delete(context: Context, contentUri: String?, path: String?) {
            contentUri?.let { runCatching { context.contentResolver.delete(Uri.parse(it), null, null) } }
            path?.let { runCatching { File(it).delete() } }
        }
    }
}

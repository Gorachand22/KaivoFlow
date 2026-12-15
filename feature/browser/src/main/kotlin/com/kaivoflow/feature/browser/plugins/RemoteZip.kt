package com.kaivoflow.feature.browser.plugins

import android.system.Os
import com.kaivoflow.feature.browser.download.Http
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

/**
 * Reads single files out of a zip on a server with HTTP range requests. The official yt-dlp/FFmpeg Android builds
 * ship as one archive holding every phone type; this fetches only this phone's part (15 MB instead of 59 MB).
 */
internal class RemoteZip(private val url: String) {

    class Entry(val name: String, val method: Int, val compressed: Long, val size: Long, val localOffset: Long)

    private fun range(from: Long, to: Long): ByteArray {
        val c = Http.get(url, null, null, null, "bytes=$from-$to")
        try {
            if (c.responseCode != 206) throw IOException("The server does not allow partial downloads (HTTP ${c.responseCode})")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    private fun size(): Long {
        val c = Http.get(url, null, null, null, null, method = "HEAD")
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.getHeaderField("Content-Length")?.toLongOrNull() ?: throw IOException("Unknown size")
        } finally {
            c.disconnect()
        }
    }

    fun entries(): List<Entry> {
        val total = size()
        val tailStart = maxOf(0, total - 65_557)
        val tail = range(tailStart, total - 1)
        val eocd = (tail.size - 22 downTo 0).firstOrNull { le32(tail, it) == 0x06054b50L } ?: throw IOException("Not a zip")
        val cdSize = le32(tail, eocd + 12)
        val cdOffset = le32(tail, eocd + 16)
        val cd = range(cdOffset, cdOffset + cdSize - 1)
        return parseCentral(cd).map { Entry(it.name, it.method, it.compressed, it.size, it.offset) }
    }

    /** Downloads and unpacks [entry] into [out]. [onBytes] gets compressed bytes as they arrive. */
    fun extract(entry: Entry, out: File, onBytes: (Long) -> Unit) {
        val header = range(entry.localOffset, entry.localOffset + 29)
        val start = entry.localOffset + 30 + le16(header, 26) + le16(header, 28)
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".part")
        val c = Http.get(url, null, null, null, "bytes=$start-${start + entry.compressed - 1}")
        try {
            if (c.responseCode != 206) throw IOException("HTTP ${c.responseCode}")
            c.inputStream.use { input ->
                tmp.outputStream().buffered(1 shl 20).use { output ->
                    val inflater = if (entry.method == 8) Inflater(true) else null
                    val buf = ByteArray(256 * 1024)
                    val outBuf = ByteArray(512 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        onBytes(n.toLong())
                        if (inflater == null) { output.write(buf, 0, n); continue }
                        inflater.setInput(buf, 0, n)
                        while (!inflater.needsInput() && !inflater.finished()) {
                            val m = inflater.inflate(outBuf)
                            if (m == 0 && inflater.needsDictionary()) throw IOException("Bad archive")
                            output.write(outBuf, 0, m)
                        }
                    }
                    inflater?.let { while (!it.finished()) { val m = it.inflate(outBuf); if (m == 0) break; output.write(outBuf, 0, m) }; it.end() }
                }
            }
        } finally {
            c.disconnect()
        }
        if (tmp.length() != entry.size) { tmp.delete(); throw IOException("${entry.name} arrived incomplete") }
        out.delete()
        if (!tmp.renameTo(out)) throw IOException("Could not save ${out.name}")
    }

    companion object {
        internal class Central(val name: String, val method: Int, val compressed: Long, val size: Long, val offset: Long, val unixMode: Int)

        internal fun parseCentral(cd: ByteArray): List<Central> {
            val out = ArrayList<Central>()
            var p = 0
            while (p + 46 <= cd.size && le32(cd, p) == 0x02014b50L) {
                val method = le16(cd, p + 10)
                val comp = le32(cd, p + 20)
                val size = le32(cd, p + 24)
                val nl = le16(cd, p + 28)
                val el = le16(cd, p + 30)
                val cl = le16(cd, p + 32)
                val ext = le32(cd, p + 38)
                val off = le32(cd, p + 42)
                out += Central(String(cd, p + 46, nl, Charsets.UTF_8), method, comp, size, off, (ext ushr 16).toInt())
                p += 46 + nl + el + cl
            }
            return out
        }

        /**
         * Unpacks a local zip into [dir], recreating symbolic links (the Python build links libz.so.1 to libz.so.1.3.1;
         * a plain unzip would leave 13-byte text files and Python would not start).
         */
        fun unpack(zip: File, dir: File) {
            val root = dir.canonicalFile
            RandomAccessFile(zip, "r").use { raf ->
                val len = raf.length()
                val tailStart = maxOf(0, len - 65_557)
                val tail = ByteArray((len - tailStart).toInt()).also { raf.seek(tailStart); raf.readFully(it) }
                val eocd = (tail.size - 22 downTo 0).firstOrNull { le32(tail, it) == 0x06054b50L } ?: throw IOException("Not a zip")
                val cd = ByteArray(le32(tail, eocd + 12).toInt()).also { raf.seek(le32(tail, eocd + 16)); raf.readFully(it) }
                val links = ArrayList<Pair<File, String>>()
                for (e in parseCentral(cd)) {
                    val target = File(root, e.name).canonicalFile
                    if (!target.path.startsWith(root.path)) throw IOException("Unsafe path in archive: ${e.name}")
                    if (e.name.endsWith("/")) { target.mkdirs(); continue }
                    val header = ByteArray(30).also { raf.seek(e.offset); raf.readFully(it) }
                    val start = e.offset + 30 + le16(header, 26) + le16(header, 28)
                    val raw = ByteArray(e.compressed.toInt()).also { raf.seek(start); raf.readFully(it) }
                    val data = if (e.method == 8) Inflater(true).run { setInput(raw); val o = ByteArray(e.size.toInt()); var n = 0; while (n < o.size && !finished()) { val m = inflate(o, n, o.size - n); if (m == 0 && needsInput()) break; n += m }; end(); o } else raw
                    target.parentFile?.mkdirs()
                    if (e.unixMode and 0xF000 == 0xA000) links += target to String(data, Charsets.UTF_8)
                    else target.writeBytes(data)
                }
                links.forEach { (file, to) -> file.delete(); runCatching { Os.symlink(to, file.path) }.onFailure { File(file.parentFile, to).takeIf(File::exists)?.copyTo(file, true) } }
            }
        }

        private fun le16(b: ByteArray, i: Int): Int = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        private fun le32(b: ByteArray, i: Int): Long = ByteBuffer.wrap(b, i, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
    }
}

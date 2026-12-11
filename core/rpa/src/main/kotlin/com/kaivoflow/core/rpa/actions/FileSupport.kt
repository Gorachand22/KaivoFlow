package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.model.FILE_KIND
import com.kaivoflow.core.rpa.model.FOLDER_KIND
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asText
import java.io.File
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the File, Folder and Compression groups share: turning what a person typed (a path, a File value, a list of
 * them) into files on the phone, the File / Folder values actions produce, and the errors they raise.
 *
 * Paths: a full path (/storage/emulated/0/Download/a.txt) is used as it is; anything else is inside KaivoFlow's own
 * folder, so "notes/today.txt" works without any permission. Folders outside KaivoFlow's own need All files access.
 */
object FileErrors {
    val FILE_NOT_FOUND = ErrorSpec("FileNotFoundError", "File not found", "There is no file at that path.")
    val FOLDER_NOT_FOUND = ErrorSpec("FolderNotFoundError", "Folder not found", "There is no folder at that path.")
    val ALREADY_EXISTS = ErrorSpec("AlreadyExistsError", "Already exists", "Something with that name is already there.")
    val ACCESS = ErrorSpec("FileAccessError", "No access to the folder", "KaivoFlow isn't allowed to use that folder yet.")
    val FAILED = ErrorSpec("FileError", "Couldn't change the file", "The phone refused, or the storage is full.")
    val INVALID_PATH = ErrorSpec("InvalidPathError", "Invalid path", "The path or name can't be used.")
    val TIMEOUT = ErrorSpec("TimeoutError", "Timed out", "The file didn't appear or go away in time.")

    fun fileNotFound(f: File) = RpaError(FILE_NOT_FOUND.code, "There is no file '${f.path}'.")
    fun folderNotFound(f: File) = RpaError(FOLDER_NOT_FOUND.code, "There is no folder '${f.path}'.")
    fun failed(what: String, f: File, why: String? = null) = RpaError(FAILED.code, "Couldn't $what '${f.name}'" + (why?.let { ": $it" } ?: "."))
}

/** What to do when the target already has a file or folder of that name. */
enum class IfExists(val label: String) {
    Skip("Leave it and skip this one"), Overwrite("Replace it"), KeepBoth("Keep both (add a number to the new one)");

    companion object {
        val options = entries.map { Option(it.name, it.label) }
        fun of(v: String) = entries.firstOrNull { it.name == v } ?: Skip
    }
}

/** Text encodings files can be read and written in. */
object Encodings {
    val options = listOf(
        Option("UTF-8", "UTF-8 (most common)"), Option("UTF-8-BOM", "UTF-8 with BOM"), Option("UTF-16LE", "Unicode (UTF-16)"),
        Option("UTF-16BE", "Unicode big-endian (UTF-16 BE)"), Option("ISO-8859-1", "Western (Latin-1)"), Option("US-ASCII", "ASCII"),
    )

    fun charset(v: String): Charset = when (v) {
        "UTF-8-BOM", "" -> Charsets.UTF_8
        else -> runCatching { Charset.forName(v) }.getOrDefault(Charsets.UTF_8)
    }

    /** Bytes put at the start of a new file (a byte order mark) for encodings that use one. */
    fun bom(v: String): ByteArray = when (v) {
        "UTF-8-BOM" -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        "UTF-16LE" -> byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        "UTF-16BE" -> byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        else -> ByteArray(0)
    }

    /** Text from bytes; a byte order mark at the start is dropped (and wins over the chosen encoding). */
    fun decode(bytes: ByteArray, v: String): String {
        fun starts(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
        return when {
            starts(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            starts(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            starts(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> String(bytes, charset(v))
        }
    }
}

/** Builds and reads File / Folder values, and resolves what a step names into real files. */
object Files {
    private val DATE = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /**
     * A file as a value: its path parts, size and dates. Text fields read it as its full path.
     * Parts: FullName, Name, NameWithoutExtension, Extension, Folder, Size (bytes), SizeText, LastModified, Exists.
     */
    fun fileValue(f: File): RpaValue.Obj {
        val name = f.name
        val dot = name.lastIndexOf('.').takeIf { it > 0 }
        return RpaValue.Obj(linkedMapOf(
            "FullName" to RpaValue.Text(f.path),
            "Name" to RpaValue.Text(name),
            "NameWithoutExtension" to RpaValue.Text(if (dot != null) name.substring(0, dot) else name),
            "Extension" to RpaValue.Text(if (dot != null) name.substring(dot) else ""),
            "Folder" to RpaValue.Text(f.parent.orEmpty()),
            "Size" to RpaValue.Num(if (f.isFile) f.length().toDouble() else 0.0),
            "SizeText" to RpaValue.Text(sizeText(if (f.isFile) f.length() else 0)),
            "LastModified" to RpaValue.Text(if (f.exists()) synchronized(DATE) { DATE.format(Date(f.lastModified())) } else ""),
            "Exists" to RpaValue.Bool(f.isFile),
        ), FILE_KIND)
    }

    /** A folder as a value. Parts: FullName, Name, Parent, FileCount, FolderCount, IsEmpty, LastModified, Exists. */
    fun folderValue(f: File): RpaValue.Obj {
        val kids = f.listFiles().orEmpty()
        return RpaValue.Obj(linkedMapOf(
            "FullName" to RpaValue.Text(f.path),
            "Name" to RpaValue.Text(f.name),
            "Parent" to RpaValue.Text(f.parent.orEmpty()),
            "FileCount" to RpaValue.Num(kids.count { it.isFile }.toDouble()),
            "FolderCount" to RpaValue.Num(kids.count { it.isDirectory }.toDouble()),
            "IsEmpty" to RpaValue.Bool(kids.isEmpty()),
            "LastModified" to RpaValue.Text(if (f.exists()) synchronized(DATE) { DATE.format(Date(f.lastModified())) } else ""),
            "Exists" to RpaValue.Bool(f.isDirectory),
        ), FOLDER_KIND)
    }

    fun sizeText(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(Locale.US, bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(Locale.US, bytes / 1024.0 / 1024)
        else -> "%.2f GB".format(Locale.US, bytes / 1024.0 / 1024 / 1024)
    }

    /** A path as the phone sees it: full paths as they are, others inside KaivoFlow's own folder. */
    fun resolve(ctx: ActionContext, path: String, label: String): File {
        val p = path.trim().removeSurrounding("\"")
        if (p.isEmpty()) throw RpaError.invalidInput("$label: choose a file or folder.")
        if (p.any { it == '\u0000' }) throw RpaError(FileErrors.INVALID_PATH.code, "$label: '$p' isn't a valid path.")
        val device = ctx.device()
        val f = File(p).let { if (it.isAbsolute) it else File(device.appFolder(), p) }
        val clean = runCatching { f.canonicalFile }.getOrDefault(f.absoluteFile)
        if (!device.canUseFile(clean.path)) throw RpaError(FileErrors.ACCESS.code,
            "KaivoFlow isn't allowed to use '${clean.parent ?: clean.path}' yet. Allow All files access (the step shows an Allow button).")
        return clean
    }

    /** The single path a parameter holds (a File/Folder value or text). */
    fun one(ctx: ActionContext, key: String, label: String): File = resolve(ctx, ctx.value(key).asText(), label)

    /**
     * The files a parameter names: one path, a File value, a list of either, or several paths on separate lines /
     * separated by ';'. Duplicates are dropped; order is kept.
     */
    fun many(ctx: ActionContext, key: String, label: String): List<File> {
        val v = ctx.value(key)
        val texts: List<String> = when (v) {
            is RpaValue.ListV -> v.items.map { it.asText() }
            is RpaValue.Obj -> listOf(v.asText())
            else -> v.asText().split('\n', ';').map { it.trim() }.filter { it.isNotEmpty() }
        }
        if (texts.isEmpty()) throw RpaError.invalidInput("$label: choose at least one file.")
        return texts.map { resolve(ctx, it, label) }.distinct()
    }

    /** "report (2).pdf" — the first free name next to [f]. */
    fun freeName(f: File): File {
        if (!f.exists()) return f
        val dot = if (f.isDirectory) null else f.name.lastIndexOf('.').takeIf { it > 0 }
        val base = if (dot != null) f.name.substring(0, dot) else f.name
        val ext = if (dot != null) f.name.substring(dot) else ""
        var i = 2
        while (true) { val c = File(f.parentFile, "$base ($i)$ext"); if (!c.exists()) return c; i++ }
    }

    /** Checks a file or folder name a person typed (no slashes, not empty, not "." or ".."). */
    fun checkName(name: String, label: String): String {
        val n = name.trim()
        if (n.isEmpty()) throw RpaError.invalidInput("$label: type a name.")
        if (n == "." || n == ".." || n.any { it in "/\\\u0000" }) throw RpaError(FileErrors.INVALID_PATH.code, "$label: '$n' can't be used as a name (no / or \\).")
        return n
    }

    /** Wildcards like "*.jpg; *.png" or "report?.txt" as one matcher (empty or * matches everything). */
    fun matcher(patterns: String, ignoreCase: Boolean = true): (String) -> Boolean {
        val list = patterns.split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }
        if (list.isEmpty() || list.any { it == "*" || it == "*.*" }) return { true }
        val regexes = list.map { p ->
            val r = buildString { p.forEach { c -> when (c) { '*' -> append(".*"); '?' -> append('.'); else -> append(Regex.escape(c.toString())) } } }
            if (ignoreCase) Regex(r, RegexOption.IGNORE_CASE) else Regex(r)
        }
        return { name -> regexes.any { it.matches(name) } }
    }
}

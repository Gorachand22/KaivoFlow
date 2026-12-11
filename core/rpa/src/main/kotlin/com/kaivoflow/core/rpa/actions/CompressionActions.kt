package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.File

/**
 * Phase 8: the **Compression** group: make a ZIP from files and folders (optionally with a password, AES-256), and
 * unpack one (all of it, or only matching files). ZIPs open in any file manager or computer.
 */
object CompressionActions {
    const val GROUP = "Compression"

    val ZIP_FAILED = ErrorSpec("ZipError", "Couldn't make the ZIP", "A file couldn't be added, or the ZIP couldn't be written.")
    val UNZIP_FAILED = ErrorSpec("UnzipError", "Couldn't unpack the ZIP", "The file isn't a ZIP, it's damaged, or the storage is full.")
    val WRONG_PASSWORD = ErrorSpec("ZipPasswordError", "Wrong or missing password", "The ZIP is locked and the password doesn't match.")

    private val LEVELS = listOf(
        Option("None", "No compression (fastest, biggest)"), Option("Fast", "Fast"), Option("Normal", "Normal"), Option("Best", "Smallest file (slowest)"),
    )

    val zipFiles = action(ActionSpec(
        id = "Compression.Zip", name = "Zip files", group = GROUP, icon = "archive",
        description = "Packs files and folders into one ZIP file, smaller and easy to share. Adds to the ZIP if it's already there.",
        params = listOf(
            ParamSpec("Archive", "ZIP file", ParamType.FilePath, "Where to save it, with its name, like Download/photos.zip"),
            ParamSpec("Files", "Files and folders to pack", ParamType.FilePath, "One path, a list of files (from Get files in folder), or several paths on separate lines"),
            ParamSpec("Level", "Compression", ParamType.Choice, "Smaller files take a little longer", default = "Normal", options = LEVELS),
            ParamSpec("Password", "Password", ParamType.Text, "Leave empty for no password. With one, the ZIP is locked with AES-256.", optional = true),
            ParamSpec("Comment", "ZIP comment", ParamType.Text, "A note stored inside the ZIP", optional = true, advanced = true),
        ),
        outputs = listOf(OutputSpec("ZipFile", "ZipFile", "File", "The ZIP file")),
        errors = listOf(FileErrors.FILE_NOT_FOUND, ZIP_FAILED, FileErrors.ACCESS),
        summary = { s -> "Zip ${s.p("Files")} into ${s.p("Archive")}" + (if (s["Password"].isNotBlank()) " with a password" else "") },
    )) {
        val archive = Files.one(this, "Archive", "ZIP file")
        val sources = Files.many(this, "Files", "Files and folders to pack")
        sources.forEach { if (!it.exists()) throw RpaError(FileErrors.FILE_NOT_FOUND.code, "There is no file or folder '${it.path}'.") }
        if (sources.any { archive == it }) throw RpaError(ZIP_FAILED.code, "The ZIP can't contain itself.")
        if (archive.isDirectory) throw RpaError(ZIP_FAILED.code, "'${archive.name}' is a folder; give the ZIP a file name like photos.zip.")
        archive.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw FileErrors.failed("create the folder for", archive) }
        if (archive.isFile && !ZipFile(archive).isValidZipFile) throw RpaError(ZIP_FAILED.code, "'${archive.name}' is already there but isn't a ZIP file.")
        val password = text("Password")
        val params = ZipParameters().apply {
            when (raw("Level")) {
                "None" -> compressionMethod = CompressionMethod.STORE
                "Fast" -> compressionLevel = CompressionLevel.FASTEST
                "Best" -> compressionLevel = CompressionLevel.ULTRA
                else -> compressionLevel = CompressionLevel.NORMAL
            }
            if (password.isNotEmpty()) { isEncryptFiles = true; encryptionMethod = EncryptionMethod.AES; aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256 }
        }
        try {
            ZipFile(archive, password.takeIf { it.isNotEmpty() }?.toCharArray()).use { zip ->
                sources.forEach { if (it.isDirectory) zip.addFolder(it, params) else zip.addFile(it, params) }
                text("Comment").takeIf { it.isNotBlank() }?.let { zip.comment = it }
            }
        } catch (e: ZipException) {
            throw RpaError(ZIP_FAILED.code, "Couldn't make the ZIP: ${e.message}")
        }
        device().fileChanged(archive.path)
        output("ZipFile", Files.fileValue(archive))
    }

    val unzipFiles = action(ActionSpec(
        id = "Compression.Unzip", name = "Unzip files", group = GROUP, icon = "unarchive",
        description = "Unpacks a ZIP file into a folder: everything, or only the files you name.",
        params = listOf(
            ParamSpec("Archive", "ZIP file", ParamType.FilePath, "The ZIP to unpack"),
            ParamSpec("Destination", "Into folder", ParamType.FolderPath, "Where to put the files; it's created if it isn't there"),
            ParamSpec("Password", "Password", ParamType.Text, "Only for a locked ZIP", optional = true),
            ParamSpec("Include", "Only files like", ParamType.Text, "Like *.jpg; *.png (empty = everything)", optional = true, advanced = true),
            ParamSpec("Exclude", "Leave out files like", ParamType.Text, "Like *.tmp (empty = leave nothing out)", optional = true, advanced = true),
            ParamSpec("Overwrite", "Replace files that are already there", ParamType.Bool, "Off: keep the existing files", default = "True", advanced = true),
        ),
        outputs = listOf(OutputSpec("UnzippedFiles", "UnzippedFiles", "List of Files", "The files that were unpacked")),
        errors = listOf(FileErrors.FILE_NOT_FOUND, UNZIP_FAILED, WRONG_PASSWORD, FileErrors.ACCESS),
        summary = { s -> "Unzip ${s.p("Archive")} into ${s.p("Destination")}" },
    )) {
        val archive = Files.one(this, "Archive", "ZIP file")
        if (!archive.isFile) throw FileErrors.fileNotFound(archive)
        val dest = Files.one(this, "Destination", "Into folder")
        if (!dest.isDirectory && !dest.mkdirs()) throw FileErrors.failed("create the folder", dest)
        val include = text("Include").takeIf { it.isNotBlank() }?.let { Files.matcher(it) }
        val exclude = text("Exclude").takeIf { it.isNotBlank() }?.let { Files.matcher(it) }
        val overwrite = bool("Overwrite")
        val password = text("Password")
        val done = ArrayList<File>()
        try {
            ZipFile(archive, password.takeIf { it.isNotEmpty() }?.toCharArray()).use { zip ->
                if (!zip.isValidZipFile) throw RpaError(UNZIP_FAILED.code, "'${archive.name}' isn't a ZIP file, or it's damaged.")
                if (zip.isEncrypted && password.isEmpty()) throw RpaError(WRONG_PASSWORD.code, "'${archive.name}' is locked; type its password.")
                val root = dest.canonicalFile
                for (h in zip.fileHeaders) {
                    val name = h.fileName.substringAfterLast('/')
                    if (h.isDirectory) continue
                    if (include != null && !include(name)) continue
                    if (exclude != null && exclude(name)) continue
                    val out = File(root, h.fileName).canonicalFile
                    // Never write outside the chosen folder ("../" names in a crafted ZIP).
                    if (!out.path.startsWith(root.path + File.separator)) throw RpaError(UNZIP_FAILED.code, "The ZIP has an unsafe file name '${h.fileName}'.")
                    if (out.exists() && !overwrite) continue
                    zip.extractFile(h, root.path)
                    device().fileChanged(out.path)
                    done += out
                }
            }
        } catch (e: ZipException) {
            val wrong = e.type == ZipException.Type.WRONG_PASSWORD || e.message.orEmpty().contains("password", ignoreCase = true)
            throw if (wrong) RpaError(WRONG_PASSWORD.code, "The password for '${archive.name}' is wrong.") else RpaError(UNZIP_FAILED.code, "Couldn't unpack '${archive.name}': ${e.message}")
        }
        output("UnzippedFiles", RpaValue.ListV(done.map(Files::fileValue)))
    }

    val all: List<RpaAction> = listOf(zipFiles, unzipFiles)
}

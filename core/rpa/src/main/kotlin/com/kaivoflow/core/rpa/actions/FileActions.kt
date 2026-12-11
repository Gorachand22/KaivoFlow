package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.data.CsvCodec
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asText
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

/**
 * Phase 8: the **File** group, for files on the phone: check, wait for, copy, move, delete and rename files, read and
 * write text and CSV, take a path apart, make a temporary file, and turn a file into Base64 text and back.
 * Paths work as [Files.resolve] describes; every file the flow adds or changes is reported to the phone so the gallery
 * and file apps see it.
 */
object FileActions {
    const val GROUP = "File"

    private fun fileParam(key: String = "File", label: String = "File", help: String = "A file path, or a variable holding a file") =
        ParamSpec(key, label, ParamType.FilePath, help)
    private fun filesParam(label: String) =
        ParamSpec("Files", label, ParamType.FilePath, "One file, a list of files (from Get files in folder), or several paths on separate lines")
    private fun folderParam(key: String, label: String, help: String) = ParamSpec(key, label, ParamType.FolderPath, help)
    private val ifExistsParam = ParamSpec("IfExists", "If a file with that name is already there", ParamType.Choice, "What to do with a name that's taken",
        default = IfExists.Skip.name, options = IfExists.options)

    // region Check and wait

    val ifFile = action(ActionSpec(
        id = "Control.IfFile", name = "If file", group = GROUP, icon = "file", block = BlockRole.If,
        description = "Runs the actions inside it only when a file is there (or isn't).",
        params = listOf(
            ParamSpec("Condition", "If the file", ParamType.Choice, "What to check", default = "Exists", options = listOf(Option("Exists", "exists"), Option("NotExists", "doesn't exist"))),
            fileParam(help = "The file to look for"),
        ),
        errors = listOf(FileErrors.ACCESS),
        summary = { s -> "If file ${s.p("File")} ${s.label("Condition")} then" },
    )) { note(if (fileCondition(this)) "True: the actions inside run." else "False: the actions inside are skipped.") }

    fun fileCondition(ctx: ActionContext): Boolean = Files.one(ctx, "File", "File").isFile != (ctx.raw("Condition") == "NotExists")

    val waitForFile = action(ActionSpec(
        id = "File.WaitForFile", name = "Wait for file", group = GROUP, icon = "timer",
        description = "Waits until a file appears (for example a download finishing) or goes away.",
        params = listOf(
            ParamSpec("WaitFor", "Wait until the file is", ParamType.Choice, "Created or deleted", default = "Created", options = listOf(Option("Created", "created"), Option("Deleted", "deleted"))),
            fileParam(help = "The file to watch"),
            ParamSpec("FailAfter", "Give up after a while", ParamType.Bool, "Stop waiting and fail if it takes too long", default = "False"),
            ParamSpec("Timeout", "Seconds to wait", ParamType.Number, "How long to wait before giving up", default = "30", visibleWhen = mapOf("FailAfter" to setOf("True"))),
        ),
        errors = listOf(FileErrors.TIMEOUT, FileErrors.ACCESS),
        summary = { s -> "Wait until ${s.p("File")} is ${s.label("WaitFor")}" + if (s.bool("FailAfter")) " (at most ${s.p("Timeout")} seconds)" else "" },
    )) {
        val file = Files.one(this, "File", "File")
        val deleted = raw("WaitFor") == "Deleted"
        val timeout = if (bool("FailAfter")) number("Timeout").also { if (it < 0) throw RpaError.invalidInput("Seconds to wait can't be negative.") } else null
        pollUntil(timeout, { RpaError(FileErrors.TIMEOUT.code, "'${file.name}' wasn't ${if (deleted) "deleted" else "created"} in time.") }) { file.isFile != deleted }
    }

    // endregion

    // region Copy, move, delete, rename

    /** Copies or moves [sources] into [folder]; returns the new files (skipped ones are left out). */
    private fun transfer(ctx: ActionContext, move: Boolean): List<File> {
        val sources = Files.many(ctx, "Files", if (move) "Files to move" else "Files to copy")
        val folder = Files.one(ctx, "Destination", "Destination folder")
        if (!folder.isDirectory) throw FileErrors.folderNotFound(folder)
        val mode = IfExists.of(ctx.raw("IfExists"))
        val device = ctx.device()
        return sources.mapNotNull { src ->
            if (!src.isFile) throw FileErrors.fileNotFound(src)
            var target = File(folder, src.name)
            if (target == src) { if (mode != IfExists.KeepBoth) return@mapNotNull src; target = Files.freeName(target) }
            if (target.exists()) when (mode) {
                IfExists.Skip -> return@mapNotNull null
                IfExists.KeepBoth -> target = Files.freeName(target)
                IfExists.Overwrite -> if (target.isDirectory) throw RpaError(FileErrors.ALREADY_EXISTS.code, "There is a folder named '${target.name}' there.")
            }
            try {
                if (move && src.renameTo(target).also { if (it) target.setLastModified(target.lastModified()) }) Unit
                else { src.copyTo(target, overwrite = true); target.setLastModified(src.lastModified()); if (move && !src.delete()) throw IOException("the original couldn't be removed") }
            } catch (e: Exception) {
                throw FileErrors.failed(if (move) "move" else "copy", src, e.message)
            }
            device.fileChanged(target.path); if (move) device.fileChanged(src.path)
            target
        }
    }

    val copyFiles = action(ActionSpec(
        id = "File.Copy", name = "Copy files", group = GROUP, icon = "copy",
        description = "Copies one or more files into a folder.",
        params = listOf(filesParam("Files to copy"), folderParam("Destination", "Into folder", "The folder to copy them into"), ifExistsParam),
        outputs = listOf(OutputSpec("CopiedFiles", "CopiedFiles", "List of Files", "The new copies")),
        errors = listOf(FileErrors.FILE_NOT_FOUND, FileErrors.FOLDER_NOT_FOUND, FileErrors.ALREADY_EXISTS, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Copy ${s.p("Files")} into ${s.p("Destination")}" + s.store("CopiedFiles", " and save the copies as ") },
    )) { output("CopiedFiles", RpaValue.ListV(transfer(this, move = false).map(Files::fileValue))) }

    val moveFiles = action(ActionSpec(
        id = "File.Move", name = "Move files", group = GROUP, icon = "move",
        description = "Moves one or more files into another folder.",
        params = listOf(filesParam("Files to move"), folderParam("Destination", "Into folder", "The folder to move them into"), ifExistsParam),
        outputs = listOf(OutputSpec("MovedFiles", "MovedFiles", "List of Files", "The files in their new place")),
        errors = listOf(FileErrors.FILE_NOT_FOUND, FileErrors.FOLDER_NOT_FOUND, FileErrors.ALREADY_EXISTS, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Move ${s.p("Files")} into ${s.p("Destination")}" + s.store("MovedFiles", " and save them as ") },
    )) { output("MovedFiles", RpaValue.ListV(transfer(this, move = true).map(Files::fileValue))) }

    val deleteFiles = action(ActionSpec(
        id = "File.Delete", name = "Delete files", group = GROUP, icon = "delete",
        description = "Deletes one or more files. They don't go to a recycle bin, so they can't be brought back.",
        params = listOf(filesParam("Files to delete")),
        errors = listOf(FileErrors.FILE_NOT_FOUND, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Delete ${s.p("Files")}" },
    )) {
        val files = Files.many(this, "Files", "Files to delete")
        files.forEach { if (!it.exists()) throw FileErrors.fileNotFound(it); if (it.isDirectory) throw RpaError(FileErrors.FAILED.code, "'${it.name}' is a folder; use Delete folder.") }
        files.forEach { if (!it.delete()) throw FileErrors.failed("delete", it); device().fileChanged(it.path) }
    }

    private val RENAME_SCHEMES = listOf(
        Option("SetName", "Give a new name"), Option("AddText", "Add text"), Option("RemoveText", "Remove text"), Option("ReplaceText", "Replace text"),
        Option("ChangeExtension", "Change the extension"), Option("AddDate", "Add the date and time"), Option("Number", "Number them in order"),
    )
    private fun scheme(vararg v: String) = mapOf("Scheme" to v.toSet())

    val renameFiles = action(ActionSpec(
        id = "File.Rename", name = "Rename files", group = GROUP, icon = "rename",
        description = "Renames one or more files: a new name, added or replaced text, a new extension, the date, or numbers in order.",
        params = listOf(
            filesParam("Files to rename"),
            ParamSpec("Scheme", "How to rename", ParamType.Choice, "The kind of change", default = "SetName", options = RENAME_SCHEMES),
            ParamSpec("NewName", "New name", ParamType.Text, "The new name, without the extension when \"Keep extension\" is on", visibleWhen = scheme("SetName", "Number")),
            ParamSpec("KeepExtension", "Keep extension", ParamType.Bool, "Keep .jpg, .pdf… at the end", default = "True", visibleWhen = scheme("SetName", "Number")),
            ParamSpec("Text", "Text to add", ParamType.Text, "What to add to the name", visibleWhen = scheme("AddText")),
            ParamSpec("Position", "Where", ParamType.Choice, "Before or after the name", default = "After", options = listOf(Option("Before", "Before the name"), Option("After", "After the name")),
                visibleWhen = scheme("AddText", "AddDate", "Number")),
            ParamSpec("Find", "Text to find", ParamType.Text, "The text in the name to remove or replace", visibleWhen = scheme("RemoveText", "ReplaceText")),
            ParamSpec("ReplaceWith", "Replace with", ParamType.Text, "The new text", optional = true, visibleWhen = scheme("ReplaceText")),
            ParamSpec("Extension", "New extension", ParamType.Text, "Like txt or .txt (empty removes it)", optional = true, visibleWhen = scheme("ChangeExtension")),
            ParamSpec("DateFormat", "Date format", ParamType.Choice, "How the date looks", default = "yyyy-MM-dd", options = listOf(
                Option("yyyy-MM-dd", "2026-11-30"), Option("yyyy-MM-dd_HH-mm-ss", "2026-11-30_14-05-09"), Option("yyyyMMdd", "20261130"), Option("dd-MM-yyyy", "30-11-2026"),
            ), visibleWhen = scheme("AddDate")),
            ParamSpec("Separator", "Separator", ParamType.Text, "Put between the name and the added part", default = "_", optional = true, visibleWhen = scheme("AddDate", "Number")),
            ParamSpec("StartAt", "Start at", ParamType.Number, "The first number", default = "1", visibleWhen = scheme("Number")),
            ParamSpec("Digits", "Digits", ParamType.Number, "Pad with zeros, e.g. 3 gives 001", default = "1", visibleWhen = scheme("Number")),
            ifExistsParam,
        ),
        outputs = listOf(OutputSpec("RenamedFiles", "RenamedFiles", "List of Files", "The files with their new names")),
        errors = listOf(FileErrors.FILE_NOT_FOUND, FileErrors.ALREADY_EXISTS, FileErrors.INVALID_PATH, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Rename ${s.p("Files")}: " + when (s["Scheme"]) {
            "AddText" -> "add ${s.p("Text")} ${if (s["Position"] == "Before") "before" else "after"} the name"
            "RemoveText" -> "remove ${s.p("Find")}"
            "ReplaceText" -> "replace ${s.p("Find")} with ${s.p("ReplaceWith")}"
            "ChangeExtension" -> "change the extension to ${s.p("Extension")}"
            "AddDate" -> "add the date ${if (s["Position"] == "Before") "before" else "after"} the name"
            "Number" -> "number them from ${s.p("StartAt")}"
            else -> "call it ${s.p("NewName")}"
        } },
    )) {
        val files = Files.many(this, "Files", "Files to rename")
        val mode = IfExists.of(raw("IfExists"))
        val start = if (raw("Scheme") == "Number") int("StartAt") else 0
        val digits = if (raw("Scheme") == "Number") int("Digits").coerceIn(1, 12) else 1
        val now = Date(device().now().takeIf { it > 1_000_000_000_000 } ?: System.currentTimeMillis())
        val renamed = files.mapIndexedNotNull { i, f ->
            if (!f.isFile) throw FileErrors.fileNotFound(f)
            val dot = f.name.lastIndexOf('.').takeIf { it > 0 }
            val base = if (dot != null) f.name.substring(0, dot) else f.name
            val ext = if (dot != null) f.name.substring(dot) else ""
            fun place(part: String, sep: String = "") = if (raw("Position") == "Before") part + sep + base + ext else base + sep + part + ext
            val newName = Files.checkName(when (raw("Scheme")) {
                "AddText" -> place(text("Text"))
                "RemoveText" -> base.replace(text("Find"), "") + ext
                "ReplaceText" -> base.replace(text("Find"), text("ReplaceWith")) + ext
                "ChangeExtension" -> base + text("Extension").trim().let { if (it.isEmpty()) "" else if (it.startsWith(".")) it else ".$it" }
                "AddDate" -> place(SimpleDateFormat(raw("DateFormat").ifBlank { "yyyy-MM-dd" }, Locale.US).format(now), text("Separator"))
                "Number" -> {
                    val n = (start + i).toString().padStart(digits, '0')
                    val name = text("NewName")
                    val core = if (name.isBlank()) base else name
                    val e = if (bool("KeepExtension")) ext else ""
                    if (raw("Position") == "Before") n + text("Separator") + core + e else core + text("Separator") + n + e
                }
                else -> text("NewName") + if (bool("KeepExtension")) ext else ""
            }, "New name")
            var target = File(f.parentFile, newName)
            if (target == f) return@mapIndexedNotNull f
            if (target.exists() && !target.path.equals(f.path, ignoreCase = true)) when (mode) {
                IfExists.Skip -> return@mapIndexedNotNull null
                IfExists.KeepBoth -> target = Files.freeName(target)
                IfExists.Overwrite -> if (!target.delete()) throw FileErrors.failed("replace", target)
            }
            if (!f.renameTo(target)) throw FileErrors.failed("rename", f)
            device().fileChanged(f.path); device().fileChanged(target.path)
            target
        }
        output("RenamedFiles", RpaValue.ListV(renamed.map(Files::fileValue)))
    }

    // endregion

    // region Text and CSV

    private val encodingParam = ParamSpec("Encoding", "Encoding", ParamType.Choice, "How the letters are stored; UTF-8 fits almost every file", default = "UTF-8", options = Encodings.options, advanced = true)

    val readText = action(ActionSpec(
        id = "File.ReadText", name = "Read text from file", group = GROUP, icon = "text",
        description = "Reads a text file, as one text or as a list of its lines.",
        params = listOf(
            fileParam(help = "The text file to read"),
            ParamSpec("StoreAs", "Save the text as", ParamType.Choice, "One text, or a list with one item per line", default = "Text", options = listOf(Option("Text", "One text"), Option("Lines", "A list of lines"))),
            encodingParam,
        ),
        outputs = listOf(OutputSpec("FileContents", "FileContents", "Text value", "What the file says")),
        errors = listOf(FileErrors.FILE_NOT_FOUND, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Read ${s.p("File")}" + (if (s["StoreAs"] == "Lines") " line by line" else "") + s.store("FileContents", " and save it as ") },
    )) {
        val f = Files.one(this, "File", "File")
        if (!f.isFile) throw FileErrors.fileNotFound(f)
        val text = try { Encodings.decode(f.readBytes(), raw("Encoding")) } catch (e: Exception) { throw FileErrors.failed("read", f, e.message) }
        output("FileContents", if (raw("StoreAs") == "Lines") RpaValue.ListV(text.lines().let { if (it.lastOrNull() == "") it.dropLast(1) else it }.map(RpaValue::Text)) else RpaValue.Text(text))
    }

    /** Writes [bytes] to [f], creating its folder when asked; appends when [append]. Reports the change. */
    private fun write(ctx: ActionContext, f: File, bytes: ByteArray, append: Boolean, newFileBom: ByteArray = ByteArray(0)) {
        val parent = f.parentFile
        if (parent != null && !parent.isDirectory) {
            if (ctx.raw("CreateFolders").equals("False", true)) throw RpaError(FileErrors.FOLDER_NOT_FOUND.code, "The folder '${parent.path}' doesn't exist.")
            if (!parent.mkdirs() && !parent.isDirectory) throw FileErrors.failed("create the folder for", f)
        }
        if (f.isDirectory) throw RpaError(FileErrors.ALREADY_EXISTS.code, "'${f.name}' is a folder.")
        try {
            if (append && f.isFile) f.appendBytes(bytes) else f.writeBytes(newFileBom + bytes)
        } catch (e: Exception) {
            throw FileErrors.failed("write", f, e.message)
        }
        ctx.device().fileChanged(f.path)
    }

    private val createFoldersParam = ParamSpec("CreateFolders", "Create missing folders", ParamType.Bool, "Make the file's folder if it isn't there yet", default = "True", advanced = true)

    val writeText = action(ActionSpec(
        id = "File.WriteText", name = "Write text to file", group = GROUP, icon = "edit",
        description = "Writes text into a file, replacing what's there or adding to the end. A missing file is created.",
        params = listOf(
            fileParam(help = "The file to write; it's created if it isn't there"),
            ParamSpec("Text", "Text to write", ParamType.Text, "The text (with %variables% if you like)"),
            ParamSpec("NewLine", "Add a line break at the end", ParamType.Bool, "Handy for adding one line at a time", default = "True"),
            ParamSpec("Mode", "If the file has text already", ParamType.Choice, "Replace it or add to it", default = "Overwrite", options = listOf(Option("Overwrite", "Replace it"), Option("Append", "Add to the end"))),
            encodingParam, createFoldersParam,
        ),
        errors = listOf(FileErrors.FOLDER_NOT_FOUND, FileErrors.ALREADY_EXISTS, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> (if (s["Mode"] == "Append") "Add ${s.p("Text")} to the end of " else "Write ${s.p("Text")} to ") + s.p("File") },
    )) {
        val f = Files.one(this, "File", "File")
        val enc = raw("Encoding")
        val body = text("Text") + if (bool("NewLine")) "\n" else ""
        write(this, f, body.toByteArray(Encodings.charset(enc)), append = raw("Mode") == "Append", newFileBom = Encodings.bom(enc))
    }

    private val SEPARATORS = listOf(Option("Comma", "Comma (,)"), Option("Semicolon", "Semicolon (;)"), Option("Tab", "Tab"), Option("Custom", "Something else"))
    private fun separator(ctx: ActionContext): String = when (ctx.raw("Separator")) {
        "Semicolon" -> ";"; "Tab" -> "\t"
        "Custom" -> ctx.text("CustomSeparator").ifEmpty { throw RpaError.invalidInput("Custom separator: type the separator.") }
        else -> ","
    }

    val readCsv = action(ActionSpec(
        id = "File.ReadCsv", name = "Read from CSV file", group = GROUP, icon = "table",
        description = "Reads a CSV file (a spreadsheet saved as text) into a data table.",
        params = listOf(
            fileParam(help = "The .csv file to read"),
            ParamSpec("FirstLineIsHeader", "First line has the column names", ParamType.Bool, "Use the first line as column names", default = "True"),
            ParamSpec("Separator", "Values are separated by", ParamType.Choice, "The character between values", default = "Comma", options = SEPARATORS, advanced = true),
            ParamSpec("CustomSeparator", "Custom separator", ParamType.Text, "The character between values", visibleWhen = mapOf("Separator" to setOf("Custom")), advanced = true),
            ParamSpec("TrimFields", "Trim spaces", ParamType.Bool, "Remove spaces around each value", default = "True", advanced = true),
            ParamSpec("AsText", "Keep every value as text", ParamType.Bool, "Don't turn numbers into numbers (keeps leading zeros like 007)", default = "False", advanced = true),
            encodingParam,
        ),
        outputs = listOf(OutputSpec("CSVTable", "CSVTable", "Data table", "The rows of the file")),
        errors = listOf(FileErrors.FILE_NOT_FOUND, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Read the CSV file ${s.p("File")}" + s.store("CSVTable", " into ") },
    )) {
        val f = Files.one(this, "File", "File")
        if (!f.isFile) throw FileErrors.fileNotFound(f)
        val text = try { Encodings.decode(f.readBytes(), raw("Encoding")) } catch (e: Exception) { throw FileErrors.failed("read", f, e.message) }
        output("CSVTable", CsvCodec.read(text, separator(this), firstLineHeaders = bool("FirstLineIsHeader"), trim = bool("TrimFields"), asText = bool("AsText")))
    }

    val writeCsv = action(ActionSpec(
        id = "File.WriteCsv", name = "Write to CSV file", group = GROUP, icon = "table",
        description = "Saves a data table (or a list) as a CSV file that spreadsheet apps can open.",
        params = listOf(
            ParamSpec("Data", "What to write", ParamType.General, "A data table, a data row, or a list"),
            fileParam(help = "The .csv file to write; it's created if it isn't there"),
            ParamSpec("IncludeHeader", "Put column names on the first line", ParamType.Bool, "Write the column names first", default = "True"),
            ParamSpec("Mode", "If the file has text already", ParamType.Choice, "Replace it or add rows to the end", default = "Overwrite", options = listOf(Option("Overwrite", "Replace it"), Option("Append", "Add to the end")), advanced = true),
            ParamSpec("Separator", "Separate values with", ParamType.Choice, "The character between values", default = "Comma", options = SEPARATORS, advanced = true),
            ParamSpec("CustomSeparator", "Custom separator", ParamType.Text, "The character between values", visibleWhen = mapOf("Separator" to setOf("Custom")), advanced = true),
            encodingParam, createFoldersParam,
        ),
        errors = listOf(FileErrors.FOLDER_NOT_FOUND, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Write ${s.p("Data")} to the CSV file ${s.p("File")}" },
    )) {
        val f = Files.one(this, "File", "File")
        val table = when (val v = value("Data")) {
            is RpaValue.Table -> v
            is RpaValue.Row -> RpaValue.Table(v.columns, listOf(v.cells))
            is RpaValue.ListV -> RpaValue.Table(listOf("Value"), v.items.map { listOf(it) })
            else -> throw RpaError.incompatibleType("What to write: expected a data table, row or list but got ${v.typeName}.")
        }
        val append = raw("Mode") == "Append" && f.isFile && f.length() > 0
        var csv = CsvCodec.write(table, separator(this), includeHeaders = bool("IncludeHeader") && !append)
        if (csv.isNotEmpty() && !csv.endsWith("\n")) csv += "\n"
        if (append) f.readBytes().let { if (it.isNotEmpty() && it.last() != '\n'.code.toByte()) csv = "\n" + csv }
        val enc = raw("Encoding")
        write(this, f, csv.toByteArray(Encodings.charset(enc)), append = append, newFileBom = Encodings.bom(enc))
    }

    // endregion

    // region Paths, temporary files, Base64

    val getPathPart = action(ActionSpec(
        id = "File.GetPathPart", name = "Get file path part", group = GROUP, icon = "extract",
        description = "Takes a file path apart: its folder, name, name without extension, and extension.",
        params = listOf(ParamSpec("File", "File path", ParamType.FilePath, "A path, or a variable holding a file (the file needn't exist)")),
        outputs = listOf(
            OutputSpec("Folder", "Directory", "Text value", "The folder it's in"),
            OutputSpec("FileName", "FileName", "Text value", "The name with the extension, like photo.jpg"),
            OutputSpec("FileNameNoExtension", "FileNameNoExtension", "Text value", "The name without the extension, like photo"),
            OutputSpec("FileExtension", "FileExtension", "Text value", "The extension, like .jpg"),
            OutputSpec("RootPath", "RootPath", "Text value", "The storage it's on, like /storage/emulated/0"),
        ),
        errors = listOf(FileErrors.INVALID_PATH),
        summary = { s -> "Take ${s.p("File")} apart into its folder, name and extension" },
    )) {
        val raw = value("File").asText().trim()
        if (raw.isEmpty()) throw RpaError.invalidInput("File path: type a path.")
        val f = File(raw)
        val name = f.name
        val dot = name.lastIndexOf('.').takeIf { it > 0 }
        output("Folder", RpaValue.Text(f.parent.orEmpty()))
        output("FileName", RpaValue.Text(name))
        output("FileNameNoExtension", RpaValue.Text(if (dot != null) name.substring(0, dot) else name))
        output("FileExtension", RpaValue.Text(if (dot != null) name.substring(dot) else ""))
        val root = Regex("^(/storage/[^/]+(/\\d+)?|/sdcard|/data/user/\\d+/[^/]+|/)").find(f.path)?.value.orEmpty()
        output("RootPath", RpaValue.Text(root))
    }

    val getTempFile = action(ActionSpec(
        id = "File.GetTempFile", name = "Get temporary file", group = GROUP, icon = "file",
        description = "Makes a new empty file in KaivoFlow's temporary folder, for in-between results. The phone may clear it later.",
        params = listOf(ParamSpec("Extension", "Extension", ParamType.Text, "Like txt or csv", default = "tmp", optional = true)),
        outputs = listOf(OutputSpec("TempFile", "TempFile", "File", "The new empty file")),
        errors = listOf(FileErrors.FAILED),
        summary = { s -> "Make a temporary .${s["Extension"].removePrefix(".").ifBlank { "tmp" }} file" + s.store("TempFile", " and save it as ") },
    )) {
        val dir = File(device().phoneFolder(PhoneFolder.Temporary)).apply { mkdirs() }
        val ext = text("Extension").trim().removePrefix(".").ifBlank { "tmp" }
        val f = try { File.createTempFile("kaivo_", ".$ext", dir) } catch (e: Exception) { throw RpaError(FileErrors.FAILED.code, "Couldn't make a temporary file: ${e.message}") }
        output("TempFile", Files.fileValue(f))
    }

    val toBase64 = action(ActionSpec(
        id = "File.ToBase64", name = "Convert file to Base64", group = GROUP, icon = "code",
        description = "Turns any file (a photo, a PDF…) into Base64 text, the form websites and APIs often ask for.",
        params = listOf(fileParam(help = "The file to convert")),
        outputs = listOf(OutputSpec("Base64Text", "Base64Text", "Text value", "The file as Base64 text")),
        errors = listOf(FileErrors.FILE_NOT_FOUND, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Turn ${s.p("File")} into Base64 text" + s.store("Base64Text") },
    )) {
        val f = Files.one(this, "File", "File")
        if (!f.isFile) throw FileErrors.fileNotFound(f)
        if (f.length() > MAX_BASE64_BYTES) throw RpaError(FileErrors.FAILED.code, "'${f.name}' is ${Files.sizeText(f.length())}; Base64 works with files up to ${Files.sizeText(MAX_BASE64_BYTES)}.")
        output("Base64Text", RpaValue.Text(Base64.getEncoder().encodeToString(f.readBytes())))
    }

    val fromBase64 = action(ActionSpec(
        id = "File.FromBase64", name = "Convert Base64 to file", group = GROUP, icon = "file",
        description = "Turns Base64 text back into a file (for example a photo an API sent).",
        params = listOf(
            ParamSpec("Base64Text", "Base64 text", ParamType.Text, "The Base64 text (a data:… address works too)"),
            fileParam(help = "Where to save the file, with its name, like Download/photo.jpg"),
            ParamSpec("IfExists", "If the file is already there", ParamType.Choice, "Replace it or leave it", default = "Overwrite", options = listOf(
                Option("Overwrite", "Replace it"), Option("Skip", "Leave it and do nothing"), Option("KeepBoth", "Keep both (add a number to the new one)"),
            )),
            createFoldersParam,
        ),
        outputs = listOf(OutputSpec("SavedFile", "SavedFile", "File", "The file that was written")),
        errors = listOf(FileErrors.INVALID_PATH, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Save Base64 text ${s.p("Base64Text")} as ${s.p("File")}" },
    )) {
        var f = Files.one(this, "File", "File")
        val text = text("Base64Text").trim().substringAfter("base64,").filterNot { it.isWhitespace() }
        val bytes = try { Base64.getDecoder().decode(text) } catch (e: IllegalArgumentException) {
            try { Base64.getUrlDecoder().decode(text) } catch (e2: IllegalArgumentException) { throw RpaError.invalidInput("Base64 text: it isn't valid Base64.") }
        }
        if (f.exists()) when (IfExists.of(raw("IfExists"))) {
            IfExists.Skip -> { output("SavedFile", Files.fileValue(f)); return@action }
            IfExists.KeepBoth -> f = Files.freeName(f)
            IfExists.Overwrite -> Unit
        }
        write(this, f, bytes, append = false)
        output("SavedFile", Files.fileValue(f))
    }

    private const val MAX_BASE64_BYTES = 20L * 1024 * 1024

    // endregion

    val all: List<RpaAction> = listOf(ifFile, waitForFile, copyFiles, moveFiles, deleteFiles, renameFiles, readText, writeText, readCsv, writeCsv, getPathPart, getTempFile, toBase64, fromBase64)
}

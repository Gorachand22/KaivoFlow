package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import java.io.File

/**
 * Phase 8: the **Folder** group: check folders, list their files and subfolders (filtered and sorted), create,
 * delete, empty, copy, move and rename them, and find the phone's usual folders (Download, Pictures, Camera…).
 */
object FolderActions {
    const val GROUP = "Folder"

    private fun folderParam(key: String = "Folder", label: String = "Folder", help: String = "A folder path, or a variable holding a folder") =
        ParamSpec(key, label, ParamType.FolderPath, help)

    private fun folder(ctx: ActionContext, key: String = "Folder", label: String = "Folder", mustExist: Boolean = true): File =
        Files.one(ctx, key, label).also { if (mustExist && !it.isDirectory) throw FileErrors.folderNotFound(it) }

    /** Folders a flow must never delete or empty: the storage roots and KaivoFlow's own folder itself. */
    private fun guard(ctx: ActionContext, f: File, what: String) {
        val device = ctx.device()
        val protected = buildList {
            add(File("/")); add(File("/storage")); add(File("/sdcard")); add(File("/storage/emulated")); add(File("/storage/emulated/0"))
            runCatching { add(File(device.phoneFolder(PhoneFolder.PhoneStorage))) }
            runCatching { add(File(device.appFolder())) }
        }.map { runCatching { it.canonicalFile }.getOrDefault(it) }
        if (f in protected) throw RpaError(FileErrors.FAILED.code, "For safety, a flow can't $what '${f.path}' itself. Pick a folder inside it.")
    }

    // region Check and list

    val ifFolder = action(ActionSpec(
        id = "Control.IfFolder", name = "If folder", group = GROUP, icon = "folder", block = BlockRole.If,
        description = "Runs the actions inside it only when a folder is there (or isn't), or is empty (or isn't).",
        params = listOf(
            ParamSpec("Condition", "If the folder", ParamType.Choice, "What to check", default = "Exists", options = listOf(
                Option("Exists", "exists"), Option("NotExists", "doesn't exist"), Option("Empty", "is empty"), Option("NotEmpty", "isn't empty"),
            )),
            folderParam(help = "The folder to check"),
        ),
        errors = listOf(FileErrors.ACCESS, FileErrors.FOLDER_NOT_FOUND),
        summary = { s -> "If folder ${s.p("Folder")} ${s.label("Condition")} then" },
    )) { note(if (folderCondition(this)) "True: the actions inside run." else "False: the actions inside are skipped.") }

    fun folderCondition(ctx: ActionContext): Boolean {
        val f = Files.one(ctx, "Folder", "Folder")
        return when (ctx.raw("Condition")) {
            "NotExists" -> !f.isDirectory
            "Empty", "NotEmpty" -> {
                if (!f.isDirectory) throw FileErrors.folderNotFound(f)
                f.listFiles().isNullOrEmpty() == (ctx.raw("Condition") == "Empty")
            }
            else -> f.isDirectory
        }
    }

    private val SORT_KEYS = listOf(
        Option("None", "Don't sort"), Option("Name", "Name"), Option("Extension", "Extension"), Option("Size", "Size"),
        Option("LastModified", "Last changed"), Option("FullName", "Full path"),
    )

    /** The options both list actions share after their folder and filter. */
    private fun listParams(what: String) = listOf(
        ParamSpec("IncludeSubfolders", "Look inside subfolders too", ParamType.Bool, "Also search every folder inside it", default = "False"),
        ParamSpec("SortBy", "Sort by", ParamType.Choice, "The order of the $what", default = "Name", options = SORT_KEYS, advanced = true),
        ParamSpec("Descending", "Largest / newest / Z first", ParamType.Bool, "Reverse the order", default = "False", advanced = true, visibleWhen = mapOf("SortBy" to SORT_KEYS.map { it.value }.toSet() - "None")),
        ParamSpec("SkipUnreadable", "Skip folders it can't open", ParamType.Bool, "Off: fail when a subfolder can't be opened", default = "True", advanced = true),
        ParamSpec("IncludeHidden", "Include hidden ones", ParamType.Bool, "Names starting with a dot", default = "False", advanced = true),
    )

    private fun collect(ctx: ActionContext, files: Boolean): List<File> {
        val root = folder(ctx)
        val match = Files.matcher(ctx.text("Filter"))
        val deep = ctx.bool("IncludeSubfolders")
        val skip = ctx.bool("SkipUnreadable")
        val hidden = ctx.bool("IncludeHidden")
        val out = ArrayList<File>()
        fun walk(dir: File, depth: Int) {
            val kids = dir.listFiles() ?: if (skip || depth == 0 && dir.canRead()) return else throw RpaError(FileErrors.ACCESS.code, "Couldn't open the folder '${dir.path}'.")
            for (k in kids) {
                if (!hidden && k.name.startsWith(".")) continue
                if (k.isDirectory) {
                    if (!files && match(k.name)) out += k
                    if (deep) walk(k, depth + 1)
                } else if (files && match(k.name)) out += k
                if (out.size > MAX_ITEMS) throw RpaError(FileErrors.FAILED.code, "More than $MAX_ITEMS items; narrow the folder or the filter.")
            }
        }
        walk(root, 0)
        val cmp: Comparator<File>? = when (ctx.raw("SortBy")) {
            "None" -> null
            "Extension" -> compareBy<File, String>(String.CASE_INSENSITIVE_ORDER) { it.extension }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            "Size" -> compareBy<File> { if (it.isFile) it.length() else 0L }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            "LastModified" -> compareBy<File> { it.lastModified() }
            "FullName" -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.path }
            else -> compareBy<File, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.path }
        }
        val sorted = if (cmp == null) out else out.sortedWith(cmp)
        return if (cmp != null && ctx.bool("Descending")) sorted.reversed() else sorted
    }

    private const val MAX_ITEMS = 50_000

    val getFiles = action(ActionSpec(
        id = "Folder.GetFiles", name = "Get files in folder", group = GROUP, icon = "file",
        description = "Lists the files in a folder, optionally only some (like *.jpg) and in an order you choose.",
        params = listOf(
            folderParam(help = "The folder to look in"),
            ParamSpec("Filter", "Only names like", ParamType.Text, "Use * for any letters: *.jpg for photos, report*.pdf, or *.jpg; *.png for both", default = "*", optional = true),
        ) + listParams("files"),
        outputs = listOf(OutputSpec("Files", "Files", "List of Files", "The files found; use For each to go through them")),
        errors = listOf(FileErrors.FOLDER_NOT_FOUND, FileErrors.ACCESS, FileErrors.FAILED),
        summary = { s -> "Get the files ${filterWords(s["Filter"])}in ${s.p("Folder")}" + (if (s.bool("IncludeSubfolders")) " and its subfolders" else "") + s.store("Files", " and save them as ") },
    )) { output("Files", RpaValue.ListV(collect(this, files = true).map(Files::fileValue))) }

    val getSubfolders = action(ActionSpec(
        id = "Folder.GetSubfolders", name = "Get subfolders in folder", group = GROUP, icon = "folder",
        description = "Lists the folders inside a folder, optionally only some and in an order you choose.",
        params = listOf(
            folderParam(help = "The folder to look in"),
            ParamSpec("Filter", "Only names like", ParamType.Text, "Use * for any letters: 2026* or *backup*", default = "*", optional = true),
        ) + listParams("folders"),
        outputs = listOf(OutputSpec("Folders", "Folders", "List of Folders", "The folders found")),
        errors = listOf(FileErrors.FOLDER_NOT_FOUND, FileErrors.ACCESS, FileErrors.FAILED),
        summary = { s -> "Get the folders ${filterWords(s["Filter"])}in ${s.p("Folder")}" + s.store("Folders", " and save them as ") },
    )) { output("Folders", RpaValue.ListV(collect(this, files = false).map(Files::folderValue))) }

    private fun filterWords(filter: String) = if (filter.isBlank() || filter.trim() == "*" || filter.trim() == "*.*") "" else "named like '${filter.trim()}' "

    // endregion

    // region Change folders

    val createFolder = action(ActionSpec(
        id = "Folder.Create", name = "Create folder", group = GROUP, icon = "add",
        description = "Makes a new folder. Nothing changes if it's already there.",
        params = listOf(
            folderParam("Parent", "Inside folder", "Where to make it"),
            ParamSpec("Name", "New folder name", ParamType.Text, "The name; a/b makes both folders at once"),
        ),
        outputs = listOf(OutputSpec("NewFolder", "NewFolder", "Folder", "The folder")),
        errors = listOf(FileErrors.FOLDER_NOT_FOUND, FileErrors.ALREADY_EXISTS, FileErrors.INVALID_PATH, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Create the folder ${s.p("Name")} in ${s.p("Parent")}" + s.store("NewFolder", " and save it as ") },
    )) {
        val parent = folder(this, "Parent", "Inside folder")
        val name = text("Name").trim().trim('/')
        if (name.isEmpty()) throw RpaError.invalidInput("New folder name: type a name.")
        name.split('/').forEach { Files.checkName(it, "New folder name") }
        val f = Files.resolve(this, File(parent, name).path, "New folder name")
        if (f.isFile) throw RpaError(FileErrors.ALREADY_EXISTS.code, "There is a file named '${f.name}' there.")
        if (!f.isDirectory && !f.mkdirs()) throw FileErrors.failed("create the folder", f)
        device().fileChanged(f.path)
        output("NewFolder", Files.folderValue(f))
    }

    val deleteFolder = action(ActionSpec(
        id = "Folder.Delete", name = "Delete folder", group = GROUP, icon = "delete",
        description = "Deletes a folder with everything inside it. It can't be brought back.",
        params = listOf(folderParam(help = "The folder to delete")),
        errors = listOf(FileErrors.FOLDER_NOT_FOUND, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Delete the folder ${s.p("Folder")} and everything in it" },
    )) {
        val f = folder(this)
        guard(this, f, "delete")
        if (!f.deleteRecursively()) throw FileErrors.failed("delete everything in", f)
        device().fileChanged(f.path)
    }

    val emptyFolder = action(ActionSpec(
        id = "Folder.Empty", name = "Empty folder", group = GROUP, icon = "clear",
        description = "Deletes everything inside a folder but keeps the folder.",
        params = listOf(
            folderParam(help = "The folder to empty"),
            ParamSpec("Filter", "Only names like", ParamType.Text, "Delete only matching files, like *.tmp (* = everything)", default = "*", optional = true, advanced = true),
        ),
        errors = listOf(FileErrors.FOLDER_NOT_FOUND, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Empty the folder ${s.p("Folder")}" + filterWords(s["Filter"]).let { if (it.isEmpty()) "" else " (only files $it)".replace("' )", "')") } },
    )) {
        val f = folder(this)
        guard(this, f, "empty")
        val match = Files.matcher(text("Filter"))
        val everything = text("Filter").isBlank() || text("Filter").trim() in setOf("*", "*.*")
        f.listFiles().orEmpty().forEach { k ->
            if (!everything && (k.isDirectory || !match(k.name))) return@forEach
            if (!k.deleteRecursively()) throw FileErrors.failed("delete", k)
            device().fileChanged(k.path)
        }
    }

    val copyFolder = action(ActionSpec(
        id = "Folder.Copy", name = "Copy folder", group = GROUP, icon = "copy",
        description = "Copies a folder with everything inside it into another folder.",
        params = listOf(
            folderParam(help = "The folder to copy"),
            folderParam("Destination", "Into folder", "Where the copy goes"),
            ParamSpec("IfExists", "If a folder with that name is already there", ParamType.Choice, "What to do", default = "Merge", options = listOf(
                Option("Merge", "Add to it, replacing files with the same name"), Option("Skip", "Leave it and do nothing"), Option("KeepBoth", "Keep both (add a number to the copy)"),
            )),
        ),
        outputs = listOf(OutputSpec("CopiedFolder", "CopiedFolder", "Folder", "The copy")),
        errors = listOf(FileErrors.FOLDER_NOT_FOUND, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Copy the folder ${s.p("Folder")} into ${s.p("Destination")}" + s.store("CopiedFolder", " and save the copy as ") },
    )) {
        val src = folder(this)
        val dest = folder(this, "Destination", "Into folder")
        var target = File(dest, src.name)
        if (target.path.startsWith(src.path + File.separator) || target == src && raw("IfExists") != "KeepBoth") throw RpaError(FileErrors.FAILED.code, "A folder can't be copied into itself.")
        if (target.exists()) when (raw("IfExists")) {
            "Skip" -> { output("CopiedFolder", Files.folderValue(target)); return@action }
            "KeepBoth" -> target = Files.freeName(target)
        }
        try { src.copyRecursively(target, overwrite = true) } catch (e: Exception) { throw FileErrors.failed("copy", src, e.message) }
        device().fileChanged(target.path)
        output("CopiedFolder", Files.folderValue(target))
    }

    val moveFolder = action(ActionSpec(
        id = "Folder.Move", name = "Move folder", group = GROUP, icon = "move",
        description = "Moves a folder with everything inside it into another folder.",
        params = listOf(folderParam(help = "The folder to move"), folderParam("Destination", "Into folder", "Where it goes")),
        outputs = listOf(OutputSpec("MovedFolder", "MovedFolder", "Folder", "The folder in its new place")),
        errors = listOf(FileErrors.FOLDER_NOT_FOUND, FileErrors.ALREADY_EXISTS, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Move the folder ${s.p("Folder")} into ${s.p("Destination")}" + s.store("MovedFolder", " and save it as ") },
    )) {
        val src = folder(this)
        guard(this, src, "move")
        val dest = folder(this, "Destination", "Into folder")
        val target = File(dest, src.name)
        if (target == src) { output("MovedFolder", Files.folderValue(src)); return@action }
        if (dest.path.startsWith(src.path + File.separator) || dest == src) throw RpaError(FileErrors.FAILED.code, "A folder can't be moved into itself.")
        if (target.exists()) throw RpaError(FileErrors.ALREADY_EXISTS.code, "There is already a '${target.name}' in '${dest.path}'.")
        if (!src.renameTo(target)) {
            try { src.copyRecursively(target); if (!src.deleteRecursively()) throw IllegalStateException("the original couldn't be removed") }
            catch (e: Exception) { throw FileErrors.failed("move", src, e.message) }
        }
        device().fileChanged(src.path); device().fileChanged(target.path)
        output("MovedFolder", Files.folderValue(target))
    }

    val renameFolder = action(ActionSpec(
        id = "Folder.Rename", name = "Rename folder", group = GROUP, icon = "rename",
        description = "Gives a folder a new name.",
        params = listOf(folderParam(help = "The folder to rename"), ParamSpec("NewName", "New name", ParamType.Text, "The folder's new name")),
        outputs = listOf(OutputSpec("RenamedFolder", "RenamedFolder", "Folder", "The folder with its new name")),
        errors = listOf(FileErrors.FOLDER_NOT_FOUND, FileErrors.ALREADY_EXISTS, FileErrors.INVALID_PATH, FileErrors.FAILED, FileErrors.ACCESS),
        summary = { s -> "Rename the folder ${s.p("Folder")} to ${s.p("NewName")}" },
    )) {
        val f = folder(this)
        guard(this, f, "rename")
        val target = File(f.parentFile, Files.checkName(text("NewName"), "New name"))
        if (target.exists() && !target.path.equals(f.path, ignoreCase = true)) throw RpaError(FileErrors.ALREADY_EXISTS.code, "There is already a '${target.name}' there.")
        if (target != f && !f.renameTo(target)) throw FileErrors.failed("rename", f)
        device().fileChanged(f.path); device().fileChanged(target.path)
        output("RenamedFolder", Files.folderValue(target))
    }

    // endregion

    val getPhoneFolder = action(ActionSpec(
        id = "Folder.GetPhoneFolder", name = "Get phone folder", group = GROUP, icon = "phone",
        description = "Finds one of the phone's usual folders (Download, Pictures, Camera photos, Screenshots…), so the flow works on any phone.",
        params = listOf(ParamSpec("Which", "Folder", ParamType.Choice, "The folder you need", default = PhoneFolder.Download.name, options = PhoneFolder.entries.map { Option(it.name, it.label) })),
        outputs = listOf(OutputSpec("PhoneFolder", "PhoneFolder", "Folder", "The folder; use it in paths like %PhoneFolder%/report.txt")),
        errors = listOf(DeviceActions.FEATURE),
        summary = { s -> "Get the ${s.label("Which")} folder" + s.store("PhoneFolder", " and save it as ") },
    )) {
        val which = PhoneFolder.entries.firstOrNull { it.name == raw("Which") } ?: PhoneFolder.Download
        output("PhoneFolder", Files.folderValue(File(device().phoneFolder(which))))
    }

    val all: List<RpaAction> = listOf(ifFolder, getFiles, getSubfolders, createFolder, deleteFolder, emptyFolder, copyFolder, moveFolder, renameFolder, getPhoneFolder)
}

package com.kaivoflow.core.rpa

import com.kaivoflow.core.rpa.actions.AppInfo
import com.kaivoflow.core.rpa.actions.DeviceNeed
import com.kaivoflow.core.rpa.actions.DeviceNeeds
import com.kaivoflow.core.rpa.actions.DevicePort
import com.kaivoflow.core.rpa.actions.MemorySavedValues
import com.kaivoflow.core.rpa.actions.PhoneFolder
import com.kaivoflow.core.rpa.actions.PingReply
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaSubflow
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.RpaValue.Num
import com.kaivoflow.core.rpa.model.RpaValue.Text
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.run.RpaRun
import com.kaivoflow.core.rpa.run.RunState
import com.kaivoflow.core.rpa.run.StepSummary
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files as NioFiles

/** Phase 8: File, Folder and Compression, on a real temporary folder standing in for the phone's storage. */
class Phase8FilesTest {

    private val storage: File = NioFiles.createTempDirectory("rpa-phone").toFile().canonicalFile
    private val app = File(storage, "app").apply { mkdirs() }
    private val download = File(storage, "Download").apply { mkdirs() }
    private val locked = NioFiles.createTempDirectory("rpa-locked").toFile().canonicalFile

    /** A phone whose storage is [storage]; [locked] stands for a folder KaivoFlow isn't allowed to use. */
    private inner class Phone : DevicePort {
        val changed = mutableListOf<String>()
        override fun installedApps() = emptyList<AppInfo>()
        override fun isInstalled(packageName: String) = false
        override fun appOnScreen(): String? = null
        override fun openApp(packageName: String, link: String?) = Unit
        override fun closeApp(packageName: String) = true
        override fun ping(host: String, timeoutMs: Int) = PingReply(true, 1)
        override val savedValues = MemorySavedValues()
        override fun now() = 0L
        override fun appFolder() = app.path
        override fun phoneFolder(folder: PhoneFolder) = when (folder) {
            PhoneFolder.Download -> download.path
            PhoneFolder.Temporary -> File(app, "tmp").path
            PhoneFolder.AppFolder -> app.path
            else -> File(storage, folder.name).path
        }
        override fun canUseFile(path: String) = !path.startsWith(locked.path)
        override fun fileChanged(path: String) { changed += path }
    }

    @After fun cleanUp() { storage.deleteRecursively(); locked.deleteRecursively() }

    private var n = 0
    private fun step(action: String, vararg params: Pair<String, String>, outputs: Map<String, String> = emptyMap()) = RpaStep("s${n++}", action, params.toMap(), outputs)

    private fun run(vararg steps: RpaStep, vars: Map<String, RpaValue> = emptyMap(), phone: Phone = Phone()): RpaRun {
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, steps.toList()))), initialVariables = vars, device = phone)
        r.start(); var guard = 0
        while (!r.isDone && guard++ < 10_000) r.executeNext()
        return r
    }

    private fun ok(r: RpaRun) = assertEquals("run failed: ${r.lastError?.code} ${r.lastError?.message}", RunState.Finished, r.state)

    @Test fun writeAppendReadTextInTheAppFolderWithoutAnyPermission() {
        val r = run(
            step("File.WriteText", "File" to "notes/log.txt", "Text" to "first"),
            step("File.WriteText", "File" to "notes/log.txt", "Text" to "second %Who%", "Mode" to "Append"),
            step("File.ReadText", "File" to "notes/log.txt", "StoreAs" to "Lines"),
            step("File.ReadText", "File" to "notes/log.txt", outputs = mapOf("FileContents" to "All")),
            vars = mapOf("Who" to Text("Ana")),
        )
        ok(r)
        assertTrue(File(app, "notes/log.txt").isFile)
        assertEquals(RpaValue.ListV(listOf(Text("first"), Text("second Ana"))), r.variables["FileContents"])
        assertEquals(Text("first\nsecond Ana\n"), r.variables["All"])
    }

    @Test fun encodingsRoundTripAndByteOrderMarksAreRead() {
        val r = run(
            step("File.WriteText", "File" to "${download.path}/u16.txt", "Text" to "नमस्ते ✓", "Encoding" to "UTF-16LE", "NewLine" to "False"),
            step("File.ReadText", "File" to "${download.path}/u16.txt"),
        )
        ok(r)
        assertEquals(Text("नमस्ते ✓"), r.variables["FileContents"])
        assertEquals(0xFF.toByte(), File(download, "u16.txt").readBytes()[0])
    }

    @Test fun csvFilesRoundTripIntoTablesAndAppendRows() {
        val table = RpaValue.Table(listOf("Name", "Amount"), listOf(listOf(Text("Ana, Jr."), Num(10.5)), listOf(Text("Raj"), Num(3.0))))
        val more = RpaValue.Table(listOf("Name", "Amount"), listOf(listOf(Text("Li"), Num(7.0))))
        val r = run(
            step("File.WriteCsv", "Data" to "%T%", "File" to "out/pay.csv"),
            step("File.WriteCsv", "Data" to "%More%", "File" to "out/pay.csv", "Mode" to "Append"),
            step("File.ReadCsv", "File" to "out/pay.csv"),
            vars = mapOf("T" to table, "More" to more),
        )
        ok(r)
        val read = r.variables["CSVTable"] as RpaValue.Table
        assertEquals(listOf("Name", "Amount"), read.columns)
        assertEquals(3, read.rows.size)
        assertEquals(Text("Ana, Jr."), read.rows[0][0])
        assertEquals(Num(7.0), read.rows[2][1])
    }

    @Test fun listCopyMoveRenameAndDeleteFiles() {
        listOf("b.jpg", "a.jpg", "c.png", "note.txt").forEachIndexed { i, name -> File(download, name).writeText("x".repeat(i + 1)) }
        val backup = File(storage, "Backup").apply { mkdirs() }
        val phone = Phone()
        val r = run(
            step("Folder.GetFiles", "Folder" to download.path, "Filter" to "*.jpg; *.png"),
            step("File.Copy", "Files" to "%Files%", "Destination" to backup.path),
            step("File.Copy", "Files" to "%Files%", "Destination" to backup.path, "IfExists" to "KeepBoth", outputs = mapOf("CopiedFiles" to "Again")),
            step("File.Rename", "Files" to "%CopiedFiles%", "Scheme" to "Number", "NewName" to "Trip", "Digits" to "3"),
            step("File.Move", "Files" to "${download.path}/note.txt", "Destination" to backup.path),
            step("Folder.GetFiles", "Folder" to backup.path, "SortBy" to "Name", outputs = mapOf("Files" to "InBackup")),
            step("File.Delete", "Files" to "%Again%"),
            step("Folder.GetFiles", "Folder" to backup.path, outputs = mapOf("Files" to "Left")),
            phone = phone,
        )
        ok(r)
        assertEquals(listOf("a.jpg", "b.jpg", "c.png"), (r.variables["Files"] as RpaValue.ListV).items.map { (it as RpaValue.Obj).fields["Name"]!!.asText() })
        assertEquals(listOf("a (2).jpg", "b (2).jpg", "c (2).png", "note.txt", "Trip_001.jpg", "Trip_002.jpg", "Trip_003.png"),
            (r.variables["InBackup"] as RpaValue.ListV).items.map { (it as RpaValue.Obj).fields["Name"]!!.asText() })
        assertEquals(listOf("note.txt", "Trip_001.jpg", "Trip_002.jpg", "Trip_003.png"), (r.variables["Left"] as RpaValue.ListV).items.map { (it as RpaValue.Obj).fields["Name"]!!.asText() })
        assertFalse(File(download, "note.txt").exists())
        assertTrue("the gallery is told about new files", phone.changed.any { it.endsWith("Trip_001.jpg") })
    }

    @Test fun fileValuesReadAsPathsAndHaveParts() {
        File(download, "bill.pdf").writeText("12345")
        val r = run(
            step("Folder.GetFiles", "Folder" to download.path),
            step("Variables.SetVariable", "Value" to "%Files[0].NameWithoutExtension% is %Files[0].Size% bytes", outputs = mapOf("Variable" to "Info")),
            step("File.GetPathPart", "File" to "%Files[0]%"),
            step("Control.IfFile", "File" to "%Files[0]%"),
            step("Variables.SetVariable", "Value" to "yes", outputs = mapOf("Variable" to "Seen")),
            step("Control.End"),
        )
        ok(r)
        assertEquals(Text("bill is 5 bytes"), r.variables["Info"])
        assertEquals(Text(".pdf"), r.variables["FileExtension"])
        assertEquals(Text(download.path), r.variables["Directory"])
        assertEquals(Text("yes"), r.variables["Seen"])
    }

    @Test fun renameSchemes() {
        fun renamed(vararg p: Pair<String, String>): String {
            val dir = NioFiles.createTempDirectory(storage.toPath(), "r").toFile()
            File(dir, "report draft.txt").writeText("x")
            val r = run(step("File.Rename", "Files" to "${dir.path}/report draft.txt", *p))
            ok(r)
            return ((r.variables["RenamedFiles"] as RpaValue.ListV).items.single() as RpaValue.Obj).fields["Name"]!!.asText()
        }
        assertEquals("final.txt", renamed("Scheme" to "SetName", "NewName" to "final"))
        assertEquals("final", renamed("Scheme" to "SetName", "NewName" to "final", "KeepExtension" to "False"))
        assertEquals("old_report draft.txt", renamed("Scheme" to "AddText", "Text" to "old_", "Position" to "Before"))
        assertEquals("report.txt", renamed("Scheme" to "RemoveText", "Find" to " draft"))
        assertEquals("report final.txt", renamed("Scheme" to "ReplaceText", "Find" to "draft", "ReplaceWith" to "final"))
        assertEquals("report draft.md", renamed("Scheme" to "ChangeExtension", "Extension" to "md"))
        assertTrue(renamed("Scheme" to "AddDate").matches(Regex("report draft_\\d{4}-\\d{2}-\\d{2}\\.txt")))
        File(storage, "x.txt").writeText("x")
        assertEquals("InvalidPathError", run(step("File.Rename", "Files" to "${storage.path}/x.txt", "NewName" to "a/b")).lastError!!.code)
    }

    @Test fun foldersCreateCopyMoveRenameEmptyAndDelete() {
        val r = run(
            step("Folder.Create", "Parent" to storage.path, "Name" to "Work/2026"),
            step("File.WriteText", "File" to "${storage.path}/Work/2026/a.txt", "Text" to "a"),
            step("File.WriteText", "File" to "${storage.path}/Work/2026/b.tmp", "Text" to "b"),
            step("Folder.Copy", "Folder" to "${storage.path}/Work", "Destination" to download.path),
            step("Folder.Rename", "Folder" to "${download.path}/Work", "NewName" to "WorkCopy"),
            step("Folder.Move", "Folder" to "${download.path}/WorkCopy", "Destination" to app.path),
            step("Folder.Empty", "Folder" to "${storage.path}/Work/2026", "Filter" to "*.tmp"),
            step("Folder.GetSubfolders", "Folder" to storage.path, "IncludeSubfolders" to "True"),
            step("Control.IfFolder", "Folder" to "${storage.path}/Work/2026", "Condition" to "NotEmpty"),
            step("Variables.SetVariable", "Value" to "has files", outputs = mapOf("Variable" to "State")),
            step("Control.End"),
            step("Folder.Delete", "Folder" to "${storage.path}/Work"),
        )
        ok(r)
        assertTrue(File(app, "WorkCopy/2026/b.tmp").isFile)
        assertFalse(File(storage, "Work").exists())
        assertEquals(Text("has files"), r.variables["State"])
        val names = (r.variables["Folders"] as RpaValue.ListV).items.map { (it as RpaValue.Obj).fields["Name"]!!.asText() }
        assertTrue(names.containsAll(listOf("Work", "2026", "Download")))
    }

    @Test fun zipAndUnzipWithAndWithoutPassword() {
        File(download, "photos").mkdirs()
        File(download, "photos/1.jpg").writeText("one"); File(download, "photos/2.jpg").writeText("two"); File(download, "photos/skip.tmp").writeText("t")
        File(download, "readme.txt").writeText("hello")
        val r = run(
            step("Compression.Zip", "Archive" to "${download.path}/all.zip", "Files" to "${download.path}/photos\n${download.path}/readme.txt"),
            step("Compression.Unzip", "Archive" to "${download.path}/all.zip", "Destination" to "${storage.path}/out", "Exclude" to "*.tmp"),
            step("Compression.Zip", "Archive" to "${download.path}/locked.zip", "Files" to "${download.path}/readme.txt", "Password" to "s3cret"),
            step("Compression.Unzip", "Archive" to "${download.path}/locked.zip", "Destination" to "${storage.path}/out2", "Password" to "s3cret", outputs = mapOf("UnzippedFiles" to "Opened")),
        )
        ok(r)
        assertEquals("one", File(storage, "out/photos/1.jpg").readText())
        assertFalse(File(storage, "out/photos/skip.tmp").exists())
        assertEquals("hello", File(storage, "out2/readme.txt").readText())
        assertEquals(1, (r.variables["Opened"] as RpaValue.ListV).items.size)
        val wrong = run(step("Compression.Unzip", "Archive" to "${download.path}/locked.zip", "Destination" to "${storage.path}/out3", "Password" to "nope"))
        assertEquals("ZipPasswordError", wrong.lastError!!.code)
        val missing = run(step("Compression.Unzip", "Archive" to "${download.path}/locked.zip", "Destination" to "${storage.path}/out3"))
        assertEquals("ZipPasswordError", missing.lastError!!.code)
    }

    @Test fun base64RoundTripAndTemporaryFiles() {
        val bytes = ByteArray(300) { (it * 7).toByte() }
        File(download, "pic.bin").writeBytes(bytes)
        val r = run(
            step("File.ToBase64", "File" to "${download.path}/pic.bin"),
            step("File.GetTempFile", "Extension" to "bin"),
            step("File.FromBase64", "Base64Text" to "%Base64Text%", "File" to "%TempFile%"),
        )
        ok(r)
        val temp = File((r.variables["TempFile"] as RpaValue.Obj).fields["FullName"]!!.asText())
        assertTrue(temp.path.startsWith(app.path))
        assertTrue(bytes.contentEquals(temp.readBytes()))
    }

    @Test fun clearErrorsForMissingThingsLockedFoldersAndUnsafeSteps() {
        assertEquals("FileNotFoundError", run(step("File.ReadText", "File" to "nope.txt")).lastError!!.code)
        assertEquals("FolderNotFoundError", run(step("Folder.GetFiles", "Folder" to "nowhere")).lastError!!.code)
        val noAccess = run(step("File.WriteText", "File" to "${locked.path}/x.txt", "Text" to "hi"))
        assertEquals("FileAccessError", noAccess.lastError!!.code)
        assertTrue(noAccess.lastError!!.message.contains("All files access"))
        assertEquals("FileError", run(step("Folder.Delete", "Folder" to app.path)).lastError!!.code)
        assertEquals("FileError", run(step("Folder.Copy", "Folder" to storage.path, "Destination" to download.path)).lastError!!.code)
        // A file that never appears: the wait gives up.
        val phone = object : DevicePort by Phone() { var t = 0L; override fun now() = t.also { t += 400 } }
        val r = RpaRun(RpaFlow("f", subflows = listOf(RpaSubflow(RpaFlow.MAIN, listOf(step("File.WaitForFile", "File" to "never.txt", "FailAfter" to "True", "Timeout" to "1"))))), device = phone)
        r.start(); repeat(20) { if (!r.isDone) r.executeNext() }
        assertEquals("TimeoutError", r.lastError!!.code)
    }

    @Test fun phoneFoldersAndAccessBanners() {
        val r = run(step("Folder.GetPhoneFolder", "Which" to "Download"), step("File.WriteText", "File" to "%PhoneFolder%/hi.txt", "Text" to "hi"))
        ok(r)
        assertTrue(File(download, "hi.txt").isFile)
        assertTrue(DeviceNeed.AllFiles in DeviceNeeds.of(step("File.Copy")))
        assertFalse(DeviceNeed.AllFiles in DeviceNeeds.of(step("File.GetPathPart")))
    }

    @Test fun summariesReadWell() {
        assertEquals("Copy 'a.jpg' into 'Backup' and save the copies as CopiedFiles", StepSummary.plain(step("File.Copy", "Files" to "a.jpg", "Destination" to "Backup")))
        assertEquals("Get the files named like '*.jpg' in 'DCIM' and save them as Files", StepSummary.plain(step("Folder.GetFiles", "Folder" to "DCIM", "Filter" to "*.jpg")))
        assertEquals("Zip 'photos' into 'a.zip' with a password", StepSummary.plain(step("Compression.Zip", "Files" to "photos", "Archive" to "a.zip", "Password" to "x")))
    }
}

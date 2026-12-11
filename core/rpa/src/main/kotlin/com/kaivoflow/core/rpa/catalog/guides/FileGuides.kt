package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the File actions. */
internal object FileGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "Control.IfFile" to g(
        "Choose \"exists\" or \"doesn't exist\".",
        "Tap Browse to pick the file, or type its path.",
        "Put the steps for that case between If file and End.",
        example = "If file Download/report.pdf exists → Open app Drive. Nothing happens when there is no report.",
    ),
    "File.WaitForFile" to g(
        "Choose: wait until the file is created, or until it's deleted.",
        "Pick or type the file.",
        "Switch on \"Give up after a while\" so it doesn't wait forever.",
        example = "Start a download, then Wait for file Download/bill.pdf to be created (at most 60 seconds), then share it.",
    ),
    "File.Copy" to g(
        "Pick the file(s) to copy. A list from \"Get files in folder\" works too.",
        "Pick the folder to copy them into.",
        "Choose what happens if a file with the same name is already there.",
        example = "Copy %Files% (all photos from Get files in folder) into Pictures/Backup.",
    ),
    "File.Move" to g(
        "Pick the file(s) to move.",
        "Pick the folder they should go to.",
        "Choose what happens if the name is taken.",
        example = "Move the PDFs found by Get files in folder (*.pdf in Download) into Documents/Bills, to tidy up Download.",
    ),
    "File.Delete" to g(
        "Pick the file(s) to delete.",
        example = "Delete %TempFile% at the end of the flow.",
        tip = "Deleted files don't go to a recycle bin. Test on a copy first.",
    ),
    "File.Rename" to g(
        "Pick the file(s).",
        "Choose how to rename: new name, add text, replace text, new extension, add the date, or number them.",
        "Fill in the boxes that appear for that choice.",
        example = "Number them in order, name \"Trip\", start at 1, digits 3: photos become Trip_001.jpg, Trip_002.jpg…",
    ),
    "File.ReadText" to g(
        "Pick the text file.",
        "Choose one text, or a list with one item per line.",
        example = "Read notes.txt line by line, then For each line → do something with %CurrentItem%.",
    ),
    "File.WriteText" to g(
        "Pick or type the file (it's created if it isn't there).",
        "Type the text. Use {x} to put variables in it.",
        "Choose: replace what's there, or add to the end.",
        example = "Add \"%Name% paid %Amount%\" to the end of log.txt, one line each time the flow runs.",
    ),
    "File.ReadCsv" to g(
        "Pick the .csv file.",
        "Keep \"First line has the column names\" on when the first line is a header.",
        "The rows come back as a data table, CSVTable.",
        example = "Read customers.csv, then For each row → use %CurrentItem['Phone']%.",
    ),
    "File.WriteCsv" to g(
        "Pick the data table (or list) to save.",
        "Pick or type the .csv file.",
        example = "Write %FilteredDataTable% to Documents/paid.csv, then open it in a spreadsheet app.",
    ),
    "File.GetPathPart" to g(
        "Give a path or a file variable.",
        "Its parts come back separately: folder, name, name without extension, extension.",
        example = "/storage/emulated/0/Download/bill.pdf gives FileName bill.pdf, FileNameNoExtension bill, FileExtension .pdf.",
    ),
    "File.GetTempFile" to g(
        "Optionally type an extension, like txt.",
        "A new empty file is made; its path is in TempFile.",
        example = "Get temporary file (csv) → Write to CSV file %TempFile% → Zip it.",
    ),
    "File.ToBase64" to g(
        "Pick the file.",
        "The Base64 text goes into Base64Text.",
        example = "Turn photo.jpg into Base64 to send it inside a web request.",
    ),
    "File.FromBase64" to g(
        "Paste or pick the Base64 text.",
        "Pick where to save the file, with its name.",
        example = "Save %Base64Text% as Download/copy.jpg to get the photo back.",
    ),
    )
}

package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the Folder actions. */
internal object FolderGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "Control.IfFolder" to g(
        "Choose what to check: exists, doesn't exist, is empty, isn't empty.",
        "Pick the folder.",
        "Put the steps for that case between If folder and End.",
        example = "If folder Pictures/Backup doesn't exist → Create folder Backup in Pictures.",
    ),
    "Folder.GetFiles" to g(
        "Pick the folder.",
        "Optionally type which names you want: *.jpg for photos, *.pdf; *.docx for documents.",
        "The files come back as a list, Files. Use For each to go through them.",
        example = "Get files *.jpg in Camera photos, newest first → For each → Copy %CurrentItem% into Pictures/Backup.",
        tip = "Each file has parts: %CurrentItem.Name%, %CurrentItem.Size%, %CurrentItem.LastModified%.",
    ),
    "Folder.GetSubfolders" to g(
        "Pick the folder.",
        "Optionally type which names you want, like 2026*.",
        example = "Get subfolders of Documents → For each → read %CurrentItem.Name% and %CurrentItem.FileCount%.",
    ),
    "Folder.Create" to g(
        "Pick the folder to make it in.",
        "Type the new folder's name.",
        example = "Create folder \"Bills 2026\" inside Documents. If it's already there, nothing changes.",
    ),
    "Folder.Delete" to g(
        "Pick the folder.",
        example = "Delete the folder Download/old-exports with everything in it.",
        tip = "This can't be undone. For safety, the phone's top folders can't be deleted.",
    ),
    "Folder.Empty" to g(
        "Pick the folder.",
        "Optionally (under Advanced) delete only some files, like *.tmp.",
        example = "Empty Download/temp every evening, but keep the folder.",
    ),
    "Folder.Copy" to g(
        "Pick the folder to copy.",
        "Pick where the copy goes.",
        example = "Copy Documents/Bills into Download, to keep a backup before tidying.",
    ),
    "Folder.Move" to g(
        "Pick the folder to move.",
        "Pick where it goes.",
        example = "Move Download/Holiday into Pictures.",
    ),
    "Folder.Rename" to g(
        "Pick the folder.",
        "Type its new name.",
        example = "Rename Pictures/New to Pictures/Holiday 2026.",
    ),
    "Folder.GetPhoneFolder" to g(
        "Choose the folder you need: Download, Pictures, Camera photos, Screenshots…",
        "Use the result in paths, like %PhoneFolder%/report.txt.",
        example = "Get phone folder Screenshots → Get files in %PhoneFolder%, newest first → the latest screenshot comes first.",
        tip = "This works on every phone, even where folders are in a different place.",
    ),
    )
}

package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the Excel actions. */
internal object ExcelGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "Excel.Open" to g(
        "Choose \"This file\" and pick the spreadsheet (.xlsx, .xlsm or .csv), or choose a new empty workbook.",
        "The step makes %Workbook%. Every other Excel step uses it.",
        "Finish with Save Excel file or Close Excel file, or your changes stay only in memory.",
        example = "Open Download/sales.xlsx → Read from worksheet, cell B2 → %ExcelData% holds what B2 says.",
        tip = "Old .xls files and password-locked files can't be opened. Save them as .xlsx in a spreadsheet app first.",
    ),
    "Excel.Attach" to g(
        "Type the file name of a workbook a flow already opened.",
        "Use it in a flow started by another flow, so both work on the same open workbook.",
        example = "The main flow opens report.xlsx and runs the \"Add row\" flow. That flow starts with Use open Excel file \"report.xlsx\".",
    ),
    "Excel.Read" to g(
        "Choose what to read: one cell, a range, the whole worksheet, named cells or the selection.",
        "For one cell, type its column (a letter like B) and its row (like 2).",
        "One cell gives a value. Anything bigger gives a data table you can loop through with For each.",
        example = "Read everything with \"First row has column names\" on → For each row in %ExcelData% → use %CurrentItem['Name']%.",
        tip = "Under Advanced, \"Text as shown\" gives exactly what the cell displays, like ₹1,250.00 or 01-12-2026.",
    ),
    "Excel.Write" to g(
        "Type the value, or pick a variable.",
        "Choose the cell: its column letter and row number.",
        "Text starting with = becomes a formula, like =SUM(B2:B10).",
        example = "Write %Trigger.Amount% into column B, row %FirstFreeRow% to add each new payment to a list.",
        tip = "A data table fills cells to the right and down from that cell. A list fills down. Start text with ' to keep 007 as text.",
    ),
    "Excel.Save" to g(
        "Choose Save to keep the same file, or Save as to write a new one.",
        "For Save as, type the new path, like Download/report.xlsx, and choose the file type.",
        example = "Write today's totals, then Save as Download/Report %CurrentDate%.xlsx.",
    ),
    "Excel.Close" to g(
        "Choose whether to save before closing.",
        "After closing, %Workbook% can't be used until you open the file again.",
        example = "Close Excel file with \"Save\" at the end of the flow so the file on the phone has all the changes.",
    ),
    "Excel.SetActiveSheet" to g(
        "Find the worksheet by its name (like Sheet2) or by its position (1 = first).",
        "Every Excel step after this works on that worksheet.",
        example = "Set active worksheet \"March\" → Read from worksheet, all → %ExcelData% holds March's data.",
    ),
    "Excel.AddSheet" to g(
        "Type a name, or leave it empty for Sheet2, Sheet3…",
        "Choose whether it goes first or last. It becomes the active worksheet.",
        example = "Add new worksheet \"%CurrentDate%\" each day, then write that day's orders into it.",
    ),
    "Excel.GetFirstFree" to g(
        "Add this step after opening the file.",
        "%FirstFreeRow% is the first empty row under the data; %FirstFreeColumn% is the first empty column beside it.",
        example = "Data fills rows 1–41 → %FirstFreeRow% is 42 → Write the new entry into column A, row %FirstFreeRow%.",
    ),
    "Excel.GetColumnName" to g(
        "Type a column number.",
        example = "3 gives C, 28 gives AB. Handy with %FirstFreeColumn%.",
    ),
    "Excel.GetActiveSheet" to g(
        "Add the step; it gives the active worksheet's name and number.",
        example = "%SheetName% is \"Sheet1\" and %SheetIndex% is 1 right after opening most files.",
    ),
    "Excel.GetAllSheets" to g(
        "Add the step; %SheetNames% lists every worksheet in order.",
        "Loop through the list with For each.",
        example = "For each sheet in %SheetNames% → Set active worksheet %CurrentItem% → Read it.",
    ),
    "Excel.RenameSheet" to g(
        "Find the worksheet by name or position.",
        "Type its new name (up to 31 characters, without : \\ / ? * [ ]).",
        example = "Rename \"Sheet1\" to \"December\".",
    ),
    "Excel.DeleteSheet" to g(
        "Find the worksheet by name or position.",
        "The file only changes when you save.",
        example = "Delete worksheet \"Old data\", then Save Excel file.",
        tip = "The last visible worksheet can't be deleted.",
    ),
    "Excel.CopySheet" to g(
        "Find the worksheet to copy.",
        "Pick the workbook to copy it into. It can be the same one or another open file.",
        "Give the copy a name, or leave it empty for \"Name (2)\".",
        example = "Copy worksheet \"Template\" as \"%CurrentDate%\", then fill in today's numbers.",
    ),
    "Excel.InsertRow" to g(
        "Type the row number. The new empty row goes above it.",
        example = "Insert a row above row 2 to put the newest entry at the top, under the headers.",
    ),
    "Excel.DeleteRow" to g(
        "Type the row number to remove. The rows below move up.",
        example = "Delete row 5 after Find and replace found a cancelled order there.",
    ),
    "Excel.InsertColumn" to g(
        "Type the column (a letter like C). The new empty column goes to its left.",
        example = "Insert column B to add a \"Status\" column next to the names.",
    ),
    "Excel.DeleteColumn" to g(
        "Type the column to remove (a letter or a number). The columns on its right move left.",
        example = "Delete column D, which holds notes you don't need in the report.",
    ),
    "Excel.GetFirstFreeRowOnColumn" to g(
        "Type the column to check.",
        "You get the row under its last filled cell, even if other columns are longer.",
        example = "Column C is filled to row 9 → %FirstFreeRowOnColumn% is 10.",
    ),
    "Excel.Resize" to g(
        "Choose columns or rows, and which ones.",
        "Choose \"Fit to the content\", or type a size.",
        example = "Fit all columns to their content before sharing the file, so nothing shows as ####.",
    ),
    "Excel.ActivateCell" to g(
        "Choose a cell, a number of cells away from the active one, or named cells.",
        "Write to worksheet and Paste cells can then use \"the active cell\".",
        example = "Activate cell A2, then repeat: Write %CurrentItem% into the active cell → Activate cell 1 below.",
    ),
    "Excel.GetActiveCell" to g(
        "Add the step to learn where the cursor is.",
        example = "After moving down 3 times from A1, %ActiveCellRowIndex% is 4 and %ActiveCellColumnIndex% is 1.",
    ),
    "Excel.SelectCells" to g(
        "Choose the cells by their corners, from the active cell, or by name.",
        "Read from worksheet and Copy cells can then use \"the selected cells\".",
        example = "Select cells A1 to D20 → Copy cells (the selected cells) → Paste them into another workbook.",
    ),
    "Excel.GetSelectedRange" to g(
        "Add the step after selecting cells.",
        example = "Selection B2:D9 gives first column 2, first row 2, last column 4, last row 9.",
    ),
    "Excel.CopyCells" to g(
        "Choose the cells to copy.",
        "Then use Paste cells or Append cells, in this workbook or another one.",
        example = "Copy cells A2:E2 of today's sheet → Append cells to the \"All orders\" workbook.",
        tip = "Rows a filter hides aren't copied, so you can filter first and copy only what shows.",
    ),
    "Excel.PasteCells" to g(
        "Copy cells first.",
        "Choose where the top-left copied cell goes.",
        example = "Paste the copied block at cell A1 of a new worksheet.",
    ),
    "Excel.AppendCells" to g(
        "Copy cells first.",
        "Add this step. The copied cells go right under the last filled row.",
        "Optionally say which column to start in, by header or letter.",
        example = "Copy today's summary row → Append cells to the history worksheet. It grows by one row each day.",
    ),
    "Excel.ClearCells" to g(
        "Choose the cells to empty.",
        "Colours and formats stay; only the values and formulas go.",
        example = "Clear cells B2 to B50 before writing this week's numbers.",
    ),
    "Excel.DeleteCells" to g(
        "Choose one cell or a range.",
        "Choose whether the cells below move up or the cells on the right move left.",
        example = "Delete cell C4 and move the cells below up to close the gap in a list.",
    ),
    "Excel.ReadFormula" to g(
        "Choose the cell.",
        "You get its formula, like =SUM(B2:B9). A cell without one gives its value.",
        example = "Read formula of D10 → %CellFormula% is \"=SUM(D2:D9)\".",
    ),
    "Excel.SetColor" to g(
        "Choose the cells.",
        "Pick a colour from the list, or type a hex code like #34A853.",
        example = "If %Status% = \"Paid\" → colour the row's cells Light green; else Light red.",
    ),
    "Excel.AutoFill" to g(
        "Point at the cells that show the pattern (one or two cells is enough).",
        "Say how far to fill. The cells to fill start where the pattern starts.",
        example = "A1 = 1, A2 = 2 → fill up to A10 → 1 to 10. \"Jan\" → Feb, Mar, Apr… A formula =B2*2 becomes =B3*2, =B4*2…",
    ),
    "Excel.GetTableRange" to g(
        "Type the table's name (a formatted table in the file, like Table1).",
        example = "Table1 covers A1:D25 → first row 1, last row 25. Read rows 2 to %LastRowIndex%.",
    ),
    "Excel.GetEmptyCell" to g(
        "Choose where to look: a range or named cells.",
        "Choose what to find: the first empty cell, the first in a column or row, or all of them.",
        example = "Find the first empty cell in column B of A1:B100 → write today's value there.",
    ),
    "Excel.FindReplace" to g(
        "Type the text to find.",
        "Choose Find, or Find and replace and type the new text.",
        "Switch on \"All matches\" to handle every cell, not just the first.",
        example = "Find \"Pending\" (all matches) → %Cells% lists each cell's RowIndex and ColumnIndex.",
    ),
    "Excel.Sort" to g(
        "Choose the worksheet's data, a table or a range.",
        "Type the columns to sort by, with asc (small to large) or desc (large to small).",
        example = "Sort by: Amount desc, Name asc → the biggest amounts come first; equal amounts go A to Z.",
    ),
    "Excel.Filter" to g(
        "Choose the worksheet's data, a table or a range.",
        "Type the column (its header, like City).",
        "List the values to keep, one per line, or switch on conditions.",
        example = "Filter column City to Pune → only Pune's rows show. Then Copy cells copies just those.",
        tip = "Hidden rows aren't deleted. Clear filters shows them again.",
    ),
    "Excel.ClearFilters" to g(
        "Choose the worksheet or a table.",
        "Clear every filter, or only one column's.",
        example = "Clear filters after copying the filtered rows, so the file opens showing everything.",
    ),
    "Excel.Lookup" to g(
        "Type the value to look up.",
        "Point at the cells to search, sorted from small to large, and the cells holding the answers.",
        "You get the answer next to the largest entry that isn't bigger than your value.",
        example = "Rates: A2:A5 = 0, 500, 1000, 5000 and B2:B5 = 0%, 5%, 10%, 15%. Look up 1200 → 10%.",
    ),
    )
}

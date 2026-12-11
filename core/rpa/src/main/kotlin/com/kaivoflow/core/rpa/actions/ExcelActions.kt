package com.kaivoflow.core.rpa.actions

/**
 * Phase 14: the **Excel** group. Works on spreadsheet files right on the phone (no spreadsheet app needed): open
 * or create a workbook, read cells and ranges into tables, write values, lists, tables and formulas, manage
 * worksheets, rows and columns, copy and paste, find and replace, sort, filter, look values up, colour cells, and
 * save as .xlsx, .xlsm or .csv. Formulas are worked out for the common functions; the saved file also asks the
 * spreadsheet app to recalculate when it opens it. A step names its workbook as %Workbook% (from Open Excel file).
 */
object ExcelActions {
    const val GROUP = "Excel"

    /** Every Excel action, in the order the Actions pane lists them (the parts are in ExcelKit's subclasses). */
    val all: List<RpaAction> = listOf(
        ExcelFileActions.open,
        ExcelFileActions.attach,
        ExcelFileActions.read,
        ExcelFileActions.write,
        ExcelFileActions.save,
        ExcelFileActions.close,
        ExcelSheetActions.setActiveSheet,
        ExcelSheetActions.addSheet,
        ExcelSheetActions.firstFree,
        ExcelSheetActions.columnName,
        ExcelSheetActions.activeSheet,
        ExcelSheetActions.allSheets,
        ExcelSheetActions.renameSheet,
        ExcelSheetActions.deleteSheet,
        ExcelSheetActions.copySheet,
        ExcelRowColumnActions.insertRow,
        ExcelRowColumnActions.deleteRow,
        ExcelRowColumnActions.insertColumn,
        ExcelRowColumnActions.deleteColumn,
        ExcelRowColumnActions.firstFreeRowOnColumn,
        ExcelRowColumnActions.resize,
        ExcelCellActions.activateCell,
        ExcelCellActions.getActiveCell,
        ExcelCellActions.selectCells,
        ExcelCellActions.getSelection,
        ExcelCellActions.copyCells,
        ExcelCellActions.pasteCells,
        ExcelCellActions.appendCells,
        ExcelCellActions.clearCells,
        ExcelCellActions.deleteCells,
        ExcelCellActions.readFormula,
        ExcelCellActions.setColor,
        ExcelCellActions.autoFill,
        ExcelCellActions.tableRange,
        ExcelCellActions.emptyCells,
        ExcelFindActions.findReplace,
        ExcelFindActions.sortCells,
        ExcelFindActions.filterCells,
        ExcelFindActions.clearFilters,
        ExcelFindActions.lookup,
    )
}

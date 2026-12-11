package com.kaivoflow.core.rpa.excel

import java.util.UUID

/**
 * The workbooks flows have open, by id, so later steps (and other flows run from this one) can use them, plus the
 * cells last copied with "Copy cells". Workbooks stay open until a flow closes them; the oldest are let go when
 * too many pile up.
 */
object ExcelSessions {
    private const val MAX_OPEN = 20
    private val open = LinkedHashMap<String, Workbook>()

    /** Copied cells: rows of cells (null = empty), and where they were copied from (for moving formulas). */
    class Clip(val rows: List<List<Cell?>>, val fromRow: Int, val fromCol: Int)

    @Volatile var clipboard: Clip? = null

    fun add(wb: Workbook): String = synchronized(open) {
        val id = UUID.randomUUID().toString().substring(0, 8)
        open[id] = wb
        while (open.size > MAX_OPEN) open.remove(open.keys.first())
        id
    }

    fun get(id: String): Workbook? = synchronized(open) { open[id] }

    fun close(id: String) { synchronized(open) { open.remove(id) } }

    /** An open workbook whose file name or path is [name] (with or without the extension); the newest wins. */
    fun find(name: String): Pair<String, Workbook>? = synchronized(open) {
        val n = name.trim().removeSurrounding("\"")
        open.entries.reversed().firstOrNull { (_, wb) ->
            val f = wb.file ?: return@firstOrNull false
            f.path.equals(n, true) || f.name.equals(n, true) || f.nameWithoutExtension.equals(n, true) || f.path.endsWith("/$n", true)
        }?.toPair()
    }

    fun clearForTests() { synchronized(open) { open.clear() }; clipboard = null }
}

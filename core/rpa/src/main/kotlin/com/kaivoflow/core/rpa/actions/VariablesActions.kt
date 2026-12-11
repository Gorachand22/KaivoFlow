package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.Option
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.data.CsvCodec
import com.kaivoflow.core.rpa.data.JsonCodec
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaOrdering
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asNumberOrNull
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.model.sameAs
import kotlinx.serialization.builtins.ListSerializer
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Phase 1: the **Variables** group (with its **Data table** subgroup): setting and changing variables, numbers,
 * lists, data tables, JSON and CSV. Indexes start at 0.
 */
object VariablesActions {
    const val GROUP = "Variables"
    const val DATA_TABLE = "Data table"

    // region small builders

    private fun p(key: String, label: String, type: ParamType, desc: String = "", default: String? = null, optional: Boolean = false,
                  options: List<Pair<String, String>> = emptyList(), visibleWhen: Map<String, Set<String>> = emptyMap(), advanced: Boolean = false) =
        ParamSpec(key, label, type, desc, default, optional, options.map { Option(it.first, it.second) }, visibleWhen, advanced)

    private fun o(key: String, name: String, type: String, desc: String = "", visibleWhen: Map<String, Set<String>> = emptyMap()) = OutputSpec(key, name, type, desc, visibleWhen)
    private fun e(code: String, name: String, desc: String) = ErrorSpec(code, name, desc)

    private val INDEX_RANGE = e("IndexOutOfRangeError", "Index out of range", "There is no item at that index.")
    private val COL_NAME = e("ColumnNameNotFoundError", "Column not found", "No column has that name.")
    private val COL_INDEX = e("ColumnIndexOutOfRangeError", "Column index out of range", "There is no column at that index.")
    private val INCOMPATIBLE = e("IncompatibleTypeError", "Wrong kind of value", "A value isn't the kind this action needs.")
    private val INCOMPATIBLE_LISTS = e("IncompatibleTypesListsError", "Lists don't match", "The lists hold different kinds of items.")
    private val TYPE_MISMATCH = e("ColumnTypeMismatchError", "Mixed values in a column", "A column holds values of different kinds.")

    private val SEPARATORS = listOf("SystemDefault" to "System default", "Comma" to "Comma", "Semicolon" to "Semicolon", "Tab" to "Tab")
    private fun separatorOf(choice: String) = when (choice) { "Semicolon" -> ";"; "Tab" -> "\t"; else -> "," }

    private const val DT_DESC = "The data table to change. An earlier action must create it."

    // endregion

    val setVariable = action(ActionSpec(
        id = "Variables.SetVariable", name = "Set variable", group = GROUP, icon = "variable",
        description = "Creates a variable or changes the value of one that already exists.",
        params = listOf(p("Value", "Value", ParamType.General, "The new value. Text, a number, or a %variable% or expression.")),
        outputs = listOf(o("Variable", "NewVar", "*", "The variable to create or change")),
        summary = { s -> "Set ${s.o("Variable")} to ${s.p("Value")}" },
    )) {
        val raw = raw("Value")
        val v = if (!raw.contains('%')) raw.trim().takeIf { it.isNotEmpty() }?.let { t -> t.toDoubleOrNull()?.takeIf { NUMBER_LITERAL.matches(t) }?.let { RpaValue.Num(it) } } ?: RpaValue.Text(raw)
        else value("Value")
        output("Variable", v)
    }

    private val NUMBER_LITERAL = Regex("-?[0-9]+(\\.[0-9]+)?")

    val increaseVariable = action(ActionSpec(
        id = "Variables.IncreaseVariable", name = "Increase variable", group = GROUP, icon = "add",
        description = "Adds an amount to a numeric variable.",
        params = listOf(
            p("Value", "Variable name", ParamType.VariableRef, "The number variable to add to"),
            p("IncrementValue", "Increase by", ParamType.Number, "How much to add (a number or a %variable%)"),
        ),
        summary = { s -> "Add ${s.p("IncrementValue")} to ${s.p("Value")}" },
    )) {
        val n = varName("Value")
        val cur = read(n).asNumberOrNull() ?: throw RpaError.incompatibleType("%$n% is not a number.")
        write(n, RpaValue.Num(cur + number("IncrementValue")))
    }

    val decreaseVariable = action(ActionSpec(
        id = "Variables.DecreaseVariable", name = "Decrease variable", group = GROUP, icon = "remove",
        description = "Subtracts an amount from a numeric variable.",
        params = listOf(
            p("Value", "Variable name", ParamType.VariableRef, "The number variable to subtract from"),
            p("DecrementValue", "Decrease by", ParamType.Number, "How much to subtract (a number or a %variable%)"),
        ),
        summary = { s -> "Subtract ${s.p("DecrementValue")} from ${s.p("Value")}" },
    )) {
        val n = varName("Value")
        val cur = read(n).asNumberOrNull() ?: throw RpaError.incompatibleType("%$n% is not a number.")
        write(n, RpaValue.Num(cur - number("DecrementValue")))
    }

    val truncateNumber = action(ActionSpec(
        id = "Variables.TruncateNumber", name = "Truncate number", group = GROUP, icon = "numbers",
        description = "Keeps the whole-number or decimal part of a number, or rounds it to a number of decimal places.",
        params = listOf(
            p("Number", "Number to truncate", ParamType.Number, "The number to work on"),
            p("Operation", "Operation", ParamType.Choice, "What to do with the number", default = "GetIntegerPart",
                options = listOf("GetIntegerPart" to "Get integer part", "GetDecimalPart" to "Get decimal part", "RoundAtNthDecimalDigits" to "Round number")),
            p("DecimalPlaces", "Decimal places", ParamType.Number, "How many decimal places to keep (0 gives a whole number)", default = "3", visibleWhen = mapOf("Operation" to setOf("RoundAtNthDecimalDigits"))),
        ),
        outputs = listOf(o("Result", "TruncatedValue", "Numeric value", "The result")),
        summary = { s -> when (s["Operation"]) { "GetDecimalPart" -> "Keep the decimal part of ${s.p("Number")}" + s.store("Result"); "RoundAtNthDecimalDigits" -> "Round ${s.p("Number")} to ${s.p("DecimalPlaces")} decimal places" + s.store("Result"); else -> "Keep the whole-number part of ${s.p("Number")}" + s.store("Result") } },
    )) {
        val x = BigDecimal(number("Number").toString())
        val r = when (choice("Operation")) {
            "GetDecimalPart" -> x.subtract(x.setScale(0, RoundingMode.DOWN))
            "RoundAtNthDecimalDigits" -> {
                val places = int("DecimalPlaces")
                if (places < 0) throw RpaError.invalidInput("Decimal places can't be negative.")
                // Halves round to the even neighbour (banker's rounding), the usual rule in RPA tools.
                x.setScale(places, RoundingMode.HALF_EVEN)
            }
            else -> x.setScale(0, RoundingMode.DOWN)
        }
        output("Result", RpaValue.Num(r.toDouble()))
    }

    val generateRandomNumber = action(ActionSpec(
        id = "Variables.GenerateRandomNumber", name = "Generate random number", group = GROUP, icon = "calculate",
        description = "Picks a random whole number, or a list of them, between two limits.",
        params = listOf(
            p("MinimumValue", "Minimum value", ParamType.Number, "The smallest number that can be picked", default = "0"),
            p("MaximumValue", "Maximum value", ParamType.Number, "The largest number that can be picked", default = "100"),
            p("GenerateMultipleNumbers", "Generate multiple numbers", ParamType.Bool, "Pick a list of numbers instead of one", default = "False"),
            p("NumbersCount", "How many numbers", ParamType.Number, "How many numbers to pick", default = "10", visibleWhen = mapOf("GenerateMultipleNumbers" to setOf("True"))),
            p("AllowDuplicates", "Allow duplicates", ParamType.Bool, "Let a number be picked more than once", default = "False", visibleWhen = mapOf("GenerateMultipleNumbers" to setOf("True"))),
        ),
        outputs = listOf(
            o("RandomNumber", "RandomNumber", "Numeric value", "The picked number", mapOf("GenerateMultipleNumbers" to setOf("False"))),
            o("RandomNumbers", "RandomNumbers", "List of Numeric values", "The picked numbers", mapOf("GenerateMultipleNumbers" to setOf("True"))),
        ),
        errors = listOf(e("GenerateRandomNumberError", "Can't pick random numbers", "The range or the count doesn't allow it.")),
        summary = { s -> if (s.bool("GenerateMultipleNumbers")) "Pick random numbers from ${s.p("MinimumValue")} to ${s.p("MaximumValue")}" + s.store("RandomNumbers") else "Pick a random number from ${s.p("MinimumValue")} to ${s.p("MaximumValue")}" + s.store("RandomNumber") },
    )) {
        val min = int("MinimumValue"); val max = int("MaximumValue")
        if (min > max) throw RpaError("GenerateRandomNumberError", "The minimum value must not be greater than the maximum value.")
        if (!bool("GenerateMultipleNumbers")) { output("RandomNumber", RpaValue.Num(random.nextInt(min, max + 1).toDouble())); return@action }
        val count = int("NumbersCount")
        if (count < 1) throw RpaError("GenerateRandomNumberError", "How many numbers must be at least 1.")
        val dupes = bool("AllowDuplicates")
        if (!dupes && count.toLong() > max.toLong() - min + 1) throw RpaError("GenerateRandomNumberError", "Can't pick $count different numbers between $min and $max.")
        val out = if (dupes) List(count) { random.nextInt(min, max + 1) } else (min..max).shuffled(random).take(count)
        output("RandomNumbers", RpaValue.ListV(out.map { RpaValue.Num(it.toDouble()) }))
    }

    // region Lists

    val createNewList = action(ActionSpec(
        id = "Variables.CreateNewList", name = "Create new list", group = GROUP, icon = "note",
        description = "Creates an empty list.",
        outputs = listOf(o("List", "List", "List of General values", "The empty list")),
        summary = { s -> "Create an empty list ${s.o("List")}" },
    )) { output("List", RpaValue.ListV(emptyList())) }

    val addItemToList = action(ActionSpec(
        id = "Variables.AddItemToList", name = "Add item to list", group = GROUP, icon = "add",
        description = "Adds an item (or every item of another list) to the end of a list.",
        params = listOf(
            p("Item", "Add item", ParamType.General, "What to add. A list adds all of its items."),
            p("List", "Into list", ParamType.VariableRef, "The list to add to"),
        ),
        summary = { s -> "Add ${s.p("Item")} to ${s.p("List")}" },
    )) {
        val (n, items) = listVar("List")
        write(n, RpaValue.ListV(items + value("Item").itemsForAdd()))
    }

    val removeItemFromList = action(ActionSpec(
        id = "Variables.RemoveItemFromList", name = "Remove item from list", group = GROUP, icon = "remove",
        description = "Removes an item by its position, or the items equal to a value.",
        params = listOf(
            p("Mode", "Remove item by", ParamType.Choice, "Remove by position or by value", default = "Index", options = listOf("Index" to "Index", "Value" to "Value")),
            p("ItemIndex", "At index", ParamType.Number, "The position of the item (0 is the first)", visibleWhen = mapOf("Mode" to setOf("Index"))),
            p("Item", "With value", ParamType.General, "The value to remove", visibleWhen = mapOf("Mode" to setOf("Value"))),
            p("AllOccurrences", "Remove all item occurrences", ParamType.Bool, "Remove every matching item, not only the first", default = "False", visibleWhen = mapOf("Mode" to setOf("Value"))),
            p("List", "From list", ParamType.VariableRef, "The list to remove from"),
        ),
        errors = listOf(INDEX_RANGE, e("ItemNotFoundError", "Item not found", "The list doesn't contain that item.")),
        summary = { s -> if (s["Mode"] == "Value") (if (s.bool("AllOccurrences")) "Remove every ${s.p("Item")} from ${s.p("List")}" else "Remove the first ${s.p("Item")} from ${s.p("List")}") else "Remove the item at ${s.p("ItemIndex")} from ${s.p("List")}" },
    )) {
        val (n, items) = listVar("List")
        if (choice("Mode") == "Value") {
            val v = value("Item")
            val idx = items.indexOfFirst { it.sameAs(v) || it.asText() == v.asText() }
            if (idx < 0) throw RpaError.itemNotFound("'${v.asText()}' is not in %$n%.")
            write(n, RpaValue.ListV(if (bool("AllOccurrences")) items.filterNot { it.sameAs(v) || it.asText() == v.asText() } else items.filterIndexed { i, _ -> i != idx }))
        } else {
            val i = int("ItemIndex")
            if (i !in items.indices) throw RpaError.indexOutOfRange("Index $i is out of range (%$n% has ${items.size} items).")
            write(n, RpaValue.ListV(items.filterIndexed { k, _ -> k != i }))
        }
    }

    val clearList = action(ActionSpec(
        id = "Variables.ClearList", name = "Clear list", group = GROUP, icon = "delete",
        description = "Empties a list.",
        params = listOf(p("List", "List to clear", ParamType.VariableRef, "A list variable to remove its elements")),
        summary = { s -> "Empty ${s.p("List")}" },
    )) { val (n, _) = listVar("List"); write(n, RpaValue.ListV(emptyList())) }

    val sortList = action(ActionSpec(
        id = "Variables.SortList", name = "Sort list", group = GROUP, icon = "sort",
        description = "Puts the items of a list in order (all items should be the same kind).",
        params = listOf(
            p("List", "List to sort", ParamType.VariableRef, "The list to sort"),
            p("SortByProperty", "Sort by list item's properties", ParamType.Bool, "For lists of objects or rows: sort by named properties instead of the items themselves", default = "False"),
            p("Property1", "First property to sort by", ParamType.Text, "The property to sort by first", visibleWhen = mapOf("SortByProperty" to setOf("True"))),
            p("SortDirection1", "Sort", ParamType.Choice, default = "Ascending", options = listOf("Ascending" to "Ascending", "Descending" to "Descending"), visibleWhen = mapOf("SortByProperty" to setOf("True"))),
            p("Property2", "Second property to sort by", ParamType.Text, optional = true, visibleWhen = mapOf("SortByProperty" to setOf("True"))),
            p("SortDirection2", "Sort", ParamType.Choice, default = "Ascending", options = listOf("Ascending" to "Ascending", "Descending" to "Descending"), visibleWhen = mapOf("SortByProperty" to setOf("True"))),
            p("Property3", "Third property to sort by", ParamType.Text, optional = true, visibleWhen = mapOf("SortByProperty" to setOf("True"))),
            p("SortDirection3", "Sort", ParamType.Choice, default = "Ascending", options = listOf("Ascending" to "Ascending", "Descending" to "Descending"), visibleWhen = mapOf("SortByProperty" to setOf("True"))),
        ),
        errors = listOf(e("NoPropertySpecifiedError", "No property to sort by", "Sorting by properties needs at least one property name.")),
        summary = { s -> "Sort ${s.p("List")}" },
    )) {
        val (n, items) = listVar("List")
        if (!bool("SortByProperty")) { write(n, RpaValue.ListV(items.sortedWith(RpaOrdering))); return@action }
        val keys = (1..3).mapNotNull { i -> text("Property$i").takeIf { it.isNotBlank() }?.let { it to (choice("SortDirection$i") == "Descending") } }
        if (keys.isEmpty()) throw RpaError("NoPropertySpecifiedError", "Enter at least the first property to sort by.")
        fun prop(v: RpaValue, name: String): RpaValue = when (v) {
            is RpaValue.Obj -> v.fields[name] ?: v.fields.entries.firstOrNull { it.key.equals(name, true) }?.value ?: throw RpaError.invalidInput("An item has no property '$name'.")
            is RpaValue.Row -> v[name] ?: throw RpaError.columnNotFound(name)
            is RpaValue.Text -> when (name.lowercase()) { "length" -> RpaValue.Num(v.value.length.toDouble()); else -> throw RpaError.invalidInput("Text items have no property '$name'.") }
            else -> throw RpaError.invalidInput("${v.typeName} items have no property '$name'.")
        }
        var cmp: Comparator<RpaValue> = Comparator { _, _ -> 0 }
        keys.forEach { (k, desc) -> val c = Comparator<RpaValue> { a, b -> RpaOrdering.compare(prop(a, k), prop(b, k)) }; cmp = cmp.then(if (desc) c.reversed() else c) }
        write(n, RpaValue.ListV(items.sortedWith(cmp)))
    }

    val shuffleList = action(ActionSpec(
        id = "Variables.ShuffleList", name = "Shuffle list", group = GROUP, icon = "refresh",
        description = "Puts the items of a list in random order.",
        params = listOf(p("List", "List to shuffle", ParamType.VariableRef, "The variable that contains the list to shuffle")),
        summary = { s -> "Shuffle ${s.p("List")}" },
    )) { val (n, items) = listVar("List"); write(n, RpaValue.ListV(items.shuffled(random))) }

    val mergeLists = action(ActionSpec(
        id = "Variables.MergeLists", name = "Merge lists", group = GROUP, icon = "merge",
        description = "Makes a new list with the items of two lists, one after the other.",
        params = listOf(p("FirstList", "First list", ParamType.General, "The first list of items to merge"), p("SecondList", "Second list", ParamType.General, "The second list of items to merge")),
        outputs = listOf(o("OutputList", "OutputList", "List of General values", "The combined list (the two lists stay as they are)")),
        errors = listOf(INCOMPATIBLE_LISTS),
        summary = { s -> "Combine ${s.p("FirstList")} and ${s.p("SecondList")} into ${s.o("OutputList")}" },
    )) { output("OutputList", RpaValue.ListV(list("FirstList") + list("SecondList"))) }

    val reverseList = action(ActionSpec(
        id = "Variables.ReverseList", name = "Reverse list", group = GROUP, icon = "undo",
        description = "Turns a list around so the last item comes first.",
        params = listOf(p("List", "List to reverse", ParamType.VariableRef, "The list whose items order to reverse")),
        summary = { s -> "Reverse the order of ${s.p("List")}" },
    )) { val (n, items) = listVar("List"); write(n, RpaValue.ListV(items.reversed())) }

    val removeDuplicateItemsFromList = action(ActionSpec(
        id = "Variables.RemoveDuplicateItemsFromList", name = "Remove duplicate items from list", group = GROUP, icon = "unique",
        description = "Keeps only the first copy of each item in a list.",
        params = listOf(
            p("List", "List to remove duplicate items from", ParamType.VariableRef, "The list to clean up"),
            p("IgnoreCase", "Ignore text case while searching for duplicate items", ParamType.Bool, "Treat text that differs only in capital letters as the same", default = "False"),
        ),
        summary = { s -> "Remove duplicates from ${s.p("List")}" },
    )) {
        val (n, items) = listVar("List")
        val ic = bool("IgnoreCase")
        val out = ArrayList<RpaValue>()
        items.forEach { v -> if (out.none { it.sameAs(v, ic) }) out += v }
        write(n, RpaValue.ListV(out))
    }

    val findCommonListItems = action(ActionSpec(
        id = "Variables.FindCommonListItems", name = "Find common list items", group = GROUP, icon = "filter",
        description = "Makes a new list with the items found in both lists.",
        params = listOf(p("FirstList", "First list", ParamType.General, "The variable that contains the first list to compare"), p("SecondList", "Second list", ParamType.General, "The variable that contains the second list to compare")),
        outputs = listOf(o("OutputList", "IntersectionList", "List of General values", "The items in both lists")),
        summary = { s -> "Find the items in both ${s.p("FirstList")} and ${s.p("SecondList")}" + s.store("OutputList", " and save them as ") },
    )) {
        val a = list("FirstList"); val b = list("SecondList")
        val out = ArrayList<RpaValue>()
        a.forEach { v -> if (b.any { it.sameAs(v) } && out.none { it.sameAs(v) }) out += v }
        output("OutputList", RpaValue.ListV(out))
    }

    val subtractLists = action(ActionSpec(
        id = "Variables.SubtractLists", name = "Subtract lists", group = GROUP, icon = "remove",
        description = "Makes a new list with the items of the first list that aren't in the second.",
        params = listOf(p("FirstList", "First list", ParamType.General, "The variable that holds the first list to compare"), p("SecondList", "Second list", ParamType.General, "The variable that holds the second list to compare")),
        outputs = listOf(o("OutputList", "ListDifference", "List of General values", "The items only in the first list")),
        summary = { s -> "Find the items in ${s.p("FirstList")} that aren't in ${s.p("SecondList")}" + s.store("OutputList", " and save them as ") },
    )) {
        val a = list("FirstList"); val b = list("SecondList")
        val out = ArrayList<RpaValue>()
        a.forEach { v -> if (b.none { it.sameAs(v) } && out.none { it.sameAs(v) }) out += v }
        output("OutputList", RpaValue.ListV(out))
    }

    val filterList = action(ActionSpec(
        id = "Variables.FilterList", name = "Filter list", group = GROUP, icon = "filter",
        description = "Makes a new list with only the items that match your rules.",
        params = listOf(
            p("ListToFilter", "List to filter", ParamType.General, "The list to filter"),
            p("Filters", "Filters to apply", ParamType.FilterRules, "The rules an item must match to stay"),
            p("IgnoreCase", "Ignore text case while filtering", ParamType.Bool, "Treat text that differs only in capital letters as the same (for the text rules)", default = "False"),
        ),
        outputs = listOf(o("FilteredList", "FilteredList", "List of General values", "The matching items")),
        errors = listOf(INCOMPATIBLE_LISTS),
        summary = { s -> "Keep the items of ${s.p("ListToFilter")} that match, as ${s.o("FilteredList")}" },
    )) {
        val items = list("ListToFilter")
        val rules = rules("Filters", ListSerializer(FilterRule.serializer()))
        val ic = bool("IgnoreCase")
        val values = rules.associateWith { eval(it.value) }
        output("FilteredList", RpaValue.ListV(items.filter { item ->
            FilterOperators.matches(rules) { r ->
                val subject = if (r.column.isBlank()) item else when (item) {
                    is RpaValue.Obj -> item.fields[r.column] ?: RpaValue.Blank
                    is RpaValue.Row -> item[r.column] ?: throw RpaError.columnNotFound(r.column)
                    else -> item
                }
                FilterOperators.test(subject, r.operator, values.getValue(r), matchCase = !ic)
            }
        }))
    }

    val retrieveDataTableColumnIntoList = action(ActionSpec(
        id = "Variables.RetrieveDataTableColumnIntoList", name = "Retrieve data table column into list", group = GROUP, icon = "extract",
        description = "Makes a list from the values of one data table column.",
        params = listOf(
            p("DataTable", "Data table", ParamType.General, "The data table to read"),
            p("ColumnNameOrIndex", "Column name or index", ParamType.Text, "The column's name, or its position (0 is the first)"),
        ),
        outputs = listOf(o("ColumnAsList", "ColumnAsList", "List of General values", "The column's values")),
        errors = listOf(COL_NAME, COL_INDEX),
        summary = { s -> "Take column ${s.p("ColumnNameOrIndex")} of ${s.p("DataTable")} as a list" + s.store("ColumnAsList", " and save it as ") },
    )) {
        val t = table("DataTable")
        val c = column(t, text("ColumnNameOrIndex"))
        output("ColumnAsList", RpaValue.ListV(t.rows.map { it[c] }))
    }

    val convertJsonToCustomObject = action(ActionSpec(
        id = "Variables.ConvertJsonToCustomObject", name = "Convert JSON to custom object", group = GROUP, icon = "braces",
        description = "Reads JSON text into an object you can use in later actions.",
        params = listOf(p("Json", "JSON", ParamType.Text, "The JSON text to read")),
        outputs = listOf(o("CustomObject", "JsonAsCustomObject", "Custom object", "The object read from the JSON")),
        errors = listOf(e("ParseJsonError", "Invalid JSON", "The text isn't valid JSON.")),
        summary = { s -> "Read JSON ${s.p("Json")} into ${s.o("CustomObject")}" },
    )) { output("CustomObject", JsonCodec.parse(text("Json"))) }

    val convertCustomObjectToJson = action(ActionSpec(
        id = "Variables.ConvertCustomObjectToJson", name = "Convert custom object to JSON", group = GROUP, icon = "code",
        description = "Writes an object as JSON text.",
        params = listOf(p("CustomObject", "Custom object", ParamType.General, "The object to write")),
        outputs = listOf(o("Json", "CustomObjectAsJson", "Text value", "The JSON text")),
        errors = listOf(e("ParseCustomObjectError", "Can't write JSON", "The object can't be written as JSON.")),
        summary = { s -> "Write ${s.p("CustomObject")} as JSON into ${s.o("Json")}" },
    )) { output("Json", RpaValue.Text(JsonCodec.toJson(value("CustomObject")))) }

    // endregion

    // region Data tables

    private fun column(t: RpaValue.Table, nameOrIndex: String): Int {
        val key = nameOrIndex.trim()
        key.toIntOrNull()?.let { i -> if (i !in t.columns.indices) throw RpaError.columnIndexOutOfRange(i); return i }
        return t.columnIndex(key) ?: throw RpaError.columnNotFound(key)
    }

    private fun ActionContext.columnBy(t: RpaValue.Table, specifierKey: String, nameKey: String, indexKey: String): Int =
        if (choice(specifierKey) == "Index") int(indexKey).also { if (it !in t.columns.indices) throw RpaError.columnIndexOutOfRange(it) }
        else text(nameKey).let { n -> t.columns.indexOf(n).takeIf { it >= 0 } ?: throw RpaError.columnNotFound(n) }

    /** Values of a column must share a type for sorting / de-duplicating (ColumnTypeMismatchError). */
    private fun checkColumnType(t: RpaValue.Table, c: Int) {
        val kinds = t.rows.map { it[c] }.filter { it !is RpaValue.Blank }.map { it::class }.distinct()
        if (kinds.size > 1) throw RpaError("ColumnTypeMismatchError", "Column '${t.columns[c]}' has values of different types.")
    }

    val createNewDatatable = action(ActionSpec(
        id = "Variables.CreateNewDatatable", name = "Create new data table", group = GROUP, subgroup = DATA_TABLE, icon = "grid",
        description = "Creates a data table from the columns and rows you type.",
        params = listOf(p("InputTable", "New table", ParamType.TableEditor, "The columns and rows of the table", default = "{\"columns\":[],\"rows\":[]}")),
        outputs = listOf(o("DataTable", "DataTable", "Datatable", "The data table")),
        summary = { s -> "Create the data table ${s.o("DataTable")}" },
    )) {
        val d = runCatching { ActionContext.RULES_JSON.decodeFromString(TableDefinition.serializer(), raw("InputTable").ifBlank { "{}" }) }.getOrElse { throw RpaError.invalidInput("The table could not be read.") }
        val cols = CsvCodec.uniqueNames(d.columns.mapIndexed { i, c -> c.ifBlank { "Column${i + 1}" } })
        output("DataTable", RpaValue.Table(cols, d.rows.map { r -> cols.indices.map { i -> cellValue(eval(r.getOrNull(i) ?: "")) } }))
    }

    /** Cells typed into the grid: numbers become numbers, the rest stays text. */
    private fun cellValue(v: RpaValue): RpaValue = if (v is RpaValue.Text && v.value.matches(Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?"))) RpaValue.Num(v.value.toDouble()) else v

    val addRowToDataTable = action(ActionSpec(
        id = "Variables.AddRowToDataTable", name = "Insert row into data table", group = GROUP, subgroup = DATA_TABLE, icon = "add",
        description = "Adds a row at the end of a data table or before another row.",
        params = listOf(
            p("DataTable", "Data table", ParamType.VariableRef, DT_DESC),
            p("PositionToAddRow", "Into location", ParamType.Choice, "Where the new row goes", default = "EndOfDataTable",
                options = listOf("EndOfDataTable" to "End of data table", "BeforeRowIndex" to "Before row index")),
            p("RowIndex", "Row index", ParamType.Number, "The row to insert before (0 is the first)", visibleWhen = mapOf("PositionToAddRow" to setOf("BeforeRowIndex"))),
            p("RowToAdd", "New value(s)", ParamType.General, "A list or data row with one value for each column"),
        ),
        errors = listOf(INDEX_RANGE, e("InvalidInputError", "Invalid value", "A value isn't valid for this action."), INCOMPATIBLE),
        summary = { s -> if (s["PositionToAddRow"] == "BeforeRowIndex") "Insert ${s.p("RowToAdd")} before row ${s.p("RowIndex")} of ${s.p("DataTable")}" else "Add ${s.p("RowToAdd")} to the end of ${s.p("DataTable")}" },
    )) {
        val (n, t) = tableVar("DataTable")
        val values = when (val v = value("RowToAdd")) {
            is RpaValue.ListV -> v.items
            is RpaValue.Row -> v.cells
            else -> throw RpaError.incompatibleType("New value(s) must be a list or a data row.")
        }
        if (t.columns.isNotEmpty() && values.size != t.columns.size) throw RpaError.invalidInput("The table has ${t.columns.size} columns but ${values.size} values were given.")
        val cols = if (t.columns.isEmpty()) values.indices.map { "Column${it + 1}" } else t.columns
        val rows = t.rows.toMutableList()
        if (choice("PositionToAddRow") == "BeforeRowIndex") {
            val i = int("RowIndex")
            if (i !in 0..rows.size) throw RpaError.indexOutOfRange("Row index $i is out of range (the table has ${rows.size} rows).")
            rows.add(i, values)
        } else rows += values
        write(n, RpaValue.Table(cols, rows))
    }

    val deleteRowFromDataTable = action(ActionSpec(
        id = "Variables.DeleteRowFromDataTable", name = "Delete row from data table", group = GROUP, subgroup = DATA_TABLE, icon = "delete",
        description = "Deletes one row of a data table.",
        params = listOf(p("DataTable", "Data table", ParamType.VariableRef, DT_DESC), p("RowIndex", "Row index", ParamType.Number, "The row to delete (0 is the first)")),
        errors = listOf(INDEX_RANGE),
        summary = { s -> "Delete row ${s.p("RowIndex")} of ${s.p("DataTable")}" },
    )) {
        val (n, t) = tableVar("DataTable")
        val i = int("RowIndex")
        if (i !in t.rows.indices) throw RpaError.indexOutOfRange("Row index $i is out of range (the table has ${t.rows.size} rows).")
        write(n, t.copy(rows = t.rows.filterIndexed { k, _ -> k != i }))
    }

    val modifyDataTableItem = action(ActionSpec(
        id = "Variables.ModifyDataTableItem", name = "Update data table item", group = GROUP, subgroup = DATA_TABLE, icon = "edit",
        description = "Changes one cell of a data table.",
        params = listOf(
            p("DataTable", "Data table", ParamType.VariableRef, DT_DESC),
            p("ColumnNameOrIndex", "Column", ParamType.Text, "The column's name or position"),
            p("RowIndex", "Row", ParamType.Number, "The row (0 is the first)"),
            p("Value", "New value", ParamType.General, "The new value for the cell"),
        ),
        errors = listOf(INDEX_RANGE, COL_NAME, COL_INDEX, INCOMPATIBLE),
        summary = { s -> "Set row ${s.p("RowIndex")}, column ${s.p("ColumnNameOrIndex")} of ${s.p("DataTable")} to ${s.p("Value")}" },
    )) {
        val (n, t) = tableVar("DataTable")
        val c = column(t, text("ColumnNameOrIndex"))
        val r = int("RowIndex")
        if (r !in t.rows.indices) throw RpaError.indexOutOfRange("Row $r is out of range (the table has ${t.rows.size} rows).")
        val v = value("Value")
        write(n, t.copy(rows = t.rows.mapIndexed { i, row -> if (i == r) row.mapIndexed { k, cell -> if (k == c) v else cell } else row }))
    }

    val findOrReplaceInDataTable = action(ActionSpec(
        id = "Variables.FindOrReplaceInDataTable", name = "Find or replace in data table", group = GROUP, subgroup = DATA_TABLE, icon = "search",
        description = "Finds text in a data table, and can replace it.",
        params = listOf(
            p("DataTable", "Data table", ParamType.VariableRef, DT_DESC),
            p("SearchMode", "Search mode", ParamType.Choice, "Only find, or find and replace", default = "Find", options = listOf("Find" to "Find", "FindAndReplace" to "Find and replace")),
            p("AllMatches", "All matches", ParamType.Bool, "Every matching cell, or only the first", default = "True"),
            p("ValueToFind", "Text to find", ParamType.Text, "The text to look for"),
            p("TextToReplaceWith", "Text to replace with", ParamType.Text, "The new text (empty removes what was found)", optional = true, visibleWhen = mapOf("SearchMode" to setOf("FindAndReplace"))),
            p("UseRegex", "Find using a regular expression", ParamType.Bool, "Treat the text to find as a regular expression", default = "False"),
            p("MatchCase", "Match case", ParamType.Bool, "Capital letters must match too", default = "False"),
            p("MatchEntireCellContents", "Match entire cell contents", ParamType.Bool, "Only cells whose whole content is the text", default = "False"),
            p("SearchBy", "Search by", ParamType.Choice, "Search every column, or only one", default = "Everywhere", options = listOf("Everywhere" to "Everywhere", "OnColumn" to "On column")),
            p("ColumnNameOrIndex", "Column index or name", ParamType.Text, "The column's name or position", visibleWhen = mapOf("SearchBy" to setOf("OnColumn"))),
        ),
        outputs = listOf(o("DataTableMatches", "DataTableMatches", "Datatable", "The row and column of each match")),
        errors = listOf(e("InvalidRegexError", "Invalid pattern", "The regular expression isn't valid."), COL_NAME, COL_INDEX, INCOMPATIBLE),
        summary = { s -> run {
            val which = if (s.bool("AllMatches")) "every match" else "the first match"
            val what = if (s.bool("UseRegex")) "of the pattern ${s.p("ValueToFind")}" else "of ${s.p("ValueToFind")}"
            val col = if (s["SearchBy"] == "OnColumn") " in column ${s.p("ColumnNameOrIndex")}" else ""
            val replace = s["SearchMode"] == "FindAndReplace"
            val verb = if (replace) "Replace" else "Find"
            val with = if (replace) " with ${s.p("TextToReplaceWith")}" else ""
            "$verb $which $what in ${s.p("DataTable")}$col$with and save the matches as ${s.o("DataTableMatches")}"
        } },
    )) {
        val (n, t) = tableVar("DataTable")
        val find = text("ValueToFind")
        val replace = choice("SearchMode") == "FindAndReplace"
        val with = if (replace) text("TextToReplaceWith") else ""
        val all = bool("AllMatches")
        val matchCase = bool("MatchCase"); val entire = bool("MatchEntireCellContents")
        val regex = if (bool("UseRegex")) runCatching {
            val opts = if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
            Regex(if (entire) "^(?:$find)$" else find, opts)
        }.getOrElse { throw RpaError("InvalidRegexError", "'$find' is not a valid regular expression.") } else null
        val onlyColumn = if (choice("SearchBy") == "OnColumn") column(t, text("ColumnNameOrIndex")) else null
        val matches = ArrayList<List<RpaValue>>()
        val rows = t.rows.map { it.toMutableList() }
        loop@ for (r in rows.indices) for (c in t.columns.indices) {
            if (onlyColumn != null && c != onlyColumn) continue
            val cell = rows[r][c].asText()
            val hit = when {
                regex != null -> regex.containsMatchIn(cell)
                entire -> cell.equals(find, !matchCase)
                else -> cell.contains(find, !matchCase)
            }
            if (!hit) continue
            matches += listOf(RpaValue.Num(r.toDouble()), RpaValue.Num(c.toDouble()))
            if (replace) rows[r][c] = RpaValue.Text(when {
                regex != null -> regex.replace(cell, with)
                entire -> with
                else -> cell.replace(find, with, !matchCase)
            })
            if (!all) break@loop
        }
        if (replace) write(n, t.copy(rows = rows))
        output("DataTableMatches", RpaValue.Table(listOf("Row", "Column"), matches))
    }

    val addColumnToDataTable = action(ActionSpec(
        id = "Variables.AddColumnToDataTable", name = "Insert column into data table", group = GROUP, subgroup = DATA_TABLE, icon = "add",
        description = "Adds a column at the end of a data table or before another column.",
        params = listOf(
            p("DataTable", "Data table", ParamType.VariableRef, DT_DESC),
            p("PositionToAddColumn", "Into location", ParamType.Choice, "Where the new column goes", default = "LastColumn",
                options = listOf("LastColumn" to "End of data table", "BeforeColumnIndex" to "Before column index")),
            p("ColumnName", "Column name", ParamType.Text, "The new column's name"),
            p("ColumnIndex", "Column index", ParamType.Number, "The column to insert before (0 is the first)", visibleWhen = mapOf("PositionToAddColumn" to setOf("BeforeColumnIndex"))),
        ),
        errors = listOf(COL_INDEX, e("DuplicateColumnNameError", "Column already exists", "A column with that name already exists.")),
        summary = { s -> if (s["PositionToAddColumn"] == "BeforeColumnIndex") "Insert column ${s.p("ColumnName")} before column ${s.p("ColumnIndex")} of ${s.p("DataTable")}" else "Add column ${s.p("ColumnName")} to the end of ${s.p("DataTable")}" },
    )) {
        val (n, t) = tableVar("DataTable")
        val name = text("ColumnName")
        if (name.isBlank()) throw RpaError.invalidInput("Enter a column name.")
        if (t.columns.any { it.equals(name, true) }) throw RpaError("DuplicateColumnNameError", "A column named '$name' already exists.")
        val at = if (choice("PositionToAddColumn") == "BeforeColumnIndex") int("ColumnIndex").also { if (it !in 0..t.columns.size) throw RpaError.columnIndexOutOfRange(it) } else t.columns.size
        write(n, RpaValue.Table(t.columns.toMutableList().apply { add(at, name) }, t.rows.map { r -> r.toMutableList().apply { add(at, RpaValue.Blank) } }))
    }

    val deleteColumnFromDataTable = action(ActionSpec(
        id = "Variables.DeleteColumnFromDataTable", name = "Delete column from data table", group = GROUP, subgroup = DATA_TABLE, icon = "delete",
        description = "Deletes one column of a data table.",
        params = listOf(
            p("DataTable", "Data table", ParamType.VariableRef, DT_DESC),
            p("ColumnSpecifier", "Specify column with", ParamType.Choice, "Choose the column by name or by position", default = "Name", options = listOf("Name" to "Name", "Index" to "Index")),
            p("ColumnName", "Column name", ParamType.Text, "The column's name", visibleWhen = mapOf("ColumnSpecifier" to setOf("Name"))),
            p("ColumnIndex", "Column index", ParamType.Number, "The column's position (0 is the first)", visibleWhen = mapOf("ColumnSpecifier" to setOf("Index"))),
        ),
        errors = listOf(COL_NAME, COL_INDEX),
        summary = { s -> if (s["ColumnSpecifier"] == "Index") "Delete column ${s.p("ColumnIndex")} of ${s.p("DataTable")}" else "Delete column ${s.p("ColumnName")} of ${s.p("DataTable")}" },
    )) {
        val (n, t) = tableVar("DataTable")
        val c = columnBy(t, "ColumnSpecifier", "ColumnName", "ColumnIndex")
        write(n, RpaValue.Table(t.columns.filterIndexed { i, _ -> i != c }, t.rows.map { r -> r.filterIndexed { i, _ -> i != c } }))
    }

    val deleteEmptyRowsFromDataTable = action(ActionSpec(
        id = "Variables.DeleteEmptyRowsFromDataTable", name = "Delete empty rows from data table", group = GROUP, subgroup = DATA_TABLE, icon = "delete",
        description = "Deletes the rows whose cells are all empty.",
        params = listOf(p("DataTable", "Data table", ParamType.VariableRef, DT_DESC)),
        summary = { s -> "Delete the empty rows of ${s.p("DataTable")}" },
    )) {
        val (n, t) = tableVar("DataTable")
        write(n, t.copy(rows = t.rows.filterNot { r -> r.all { it is RpaValue.Blank || it.asText().isEmpty() } }))
    }

    val deleteDuplicateRowsFromDataTable = action(ActionSpec(
        id = "Variables.DeleteDuplicateRowsFromDataTable", name = "Delete duplicate rows from data table", group = GROUP, subgroup = DATA_TABLE, icon = "unique",
        description = "Keeps only the first copy of rows that repeat.",
        params = listOf(p("DataTable", "Data table", ParamType.VariableRef, DT_DESC)),
        errors = listOf(TYPE_MISMATCH),
        summary = { s -> "Delete the repeated rows of ${s.p("DataTable")}" },
    )) {
        val (n, t) = tableVar("DataTable")
        t.columns.indices.forEach { checkColumnType(t, it) }
        val out = ArrayList<List<RpaValue>>()
        t.rows.forEach { r -> if (out.none { o -> o.indices.all { o[it].sameAs(r[it]) } }) out += r }
        write(n, t.copy(rows = out))
    }

    val clearDataTable = action(ActionSpec(
        id = "Variables.ClearDataTable", name = "Clear data table", group = GROUP, subgroup = DATA_TABLE, icon = "delete",
        description = "Deletes every row but keeps the columns.",
        params = listOf(p("DataTable", "Data table", ParamType.VariableRef, DT_DESC)),
        summary = { s -> "Delete every row of ${s.p("DataTable")}" },
    )) { val (n, t) = tableVar("DataTable"); write(n, t.copy(rows = emptyList())) }

    val sortDataTable = action(ActionSpec(
        id = "Variables.SortDataTable", name = "Sort data table", group = GROUP, subgroup = DATA_TABLE, icon = "sort",
        description = "Puts the rows in order by one column (its values should be the same kind).",
        params = listOf(
            p("DataTable", "Data table", ParamType.VariableRef, DT_DESC),
            p("ColumnSpecifier", "Specify column with", ParamType.Choice, "Choose the column by name or by position", default = "Name", options = listOf("Name" to "Name", "Index" to "Index")),
            p("ColumnName", "Column name", ParamType.Text, "The column's name", visibleWhen = mapOf("ColumnSpecifier" to setOf("Name"))),
            p("ColumnIndex", "Column index", ParamType.Number, "The column's position (0 is the first)", visibleWhen = mapOf("ColumnSpecifier" to setOf("Index"))),
            p("Order", "Order", ParamType.Choice, "Smallest first or largest first", default = "Ascending", options = listOf("Ascending" to "Ascending", "Descending" to "Descending")),
        ),
        errors = listOf(COL_NAME, COL_INDEX, TYPE_MISMATCH),
        summary = { s -> if (s["ColumnSpecifier"] == "Index") "Sort the ${s.p("DataTable")} by the column with index ${s.p("ColumnIndex")} in ${s.label("Order").lowercase()} order" else "Sort the ${s.p("DataTable")} by the column with name ${s.p("ColumnName")} in ${s.label("Order").lowercase()} order" },
    )) {
        val (n, t) = tableVar("DataTable")
        val c = columnBy(t, "ColumnSpecifier", "ColumnName", "ColumnIndex")
        checkColumnType(t, c)
        val cmp = Comparator<List<RpaValue>> { a, b -> RpaOrdering.compare(a[c], b[c]) }
        write(n, t.copy(rows = t.rows.sortedWith(if (choice("Order") == "Descending") cmp.reversed() else cmp)))
    }

    val filterDataTable = action(ActionSpec(
        id = "Variables.FilterDataTable", name = "Filter data table", group = GROUP, subgroup = DATA_TABLE, icon = "filter",
        description = "Makes a new data table with only the rows that match your rules.",
        params = listOf(
            p("DataTable", "Data table", ParamType.General, DT_DESC),
            p("Filters", "Filters to apply", ParamType.FilterRules, "The rules a row must match to stay"),
            p("MatchCase", "Match case", ParamType.Bool, "Capital letters must match too (for the text rules)", default = "True"),
        ),
        outputs = listOf(o("FilteredDataTable", "FilteredDataTable", "Datatable", "The matching rows")),
        errors = listOf(COL_NAME, COL_INDEX, TYPE_MISMATCH),
        summary = { s -> "Keep the rows of ${s.p("DataTable")} that match, as ${s.o("FilteredDataTable")}" },
    )) {
        val t = table("DataTable")
        val rules = rules("Filters", ListSerializer(FilterRule.serializer()))
        val cols = rules.associateWith { column(t, it.column) }
        val values = rules.associateWith { eval(it.value) }
        val mc = bool("MatchCase")
        output("FilteredDataTable", t.copy(rows = t.rows.filter { row -> FilterOperators.matches(rules) { r -> FilterOperators.test(row[cols.getValue(r)], r.operator, values.getValue(r), mc) } }))
    }

    val mergeDataTables = action(ActionSpec(
        id = "Variables.MergeDataTables", name = "Merge data tables", group = GROUP, subgroup = DATA_TABLE, icon = "merge",
        description = "Adds the rows of one data table to another, matching columns by name.",
        params = listOf(
            p("FirstDataTable", "First data table", ParamType.VariableRef, "The table that receives the rows"),
            p("SecondDataTable", "Second data table", ParamType.General, "The table whose rows are added"),
            p("MergeMode", "Merge mode", ParamType.Choice, "What to do with columns only the second table has", default = "AddExtraColumns",
                options = listOf("AddExtraColumns" to "Add extra columns", "IgnoreExtraColumns" to "Ignore extra columns", "ErrorOnExtraColumns" to "Error on extra columns")),
        ),
        errors = listOf(e("MissingSchemaError", "Columns don't match", "The tables don't have the same columns.")),
        summary = { s -> "Add the rows of ${s.p("SecondDataTable")} to ${s.p("FirstDataTable")}" },
    )) {
        val (n, a) = tableVar("FirstDataTable")
        val b = table("SecondDataTable")
        val extra = b.columns.filter { c -> a.columns.none { it.equals(c, true) } }
        val mode = choice("MergeMode")
        if (extra.isNotEmpty() && mode == "ErrorOnExtraColumns") throw RpaError("MissingSchemaError", "The second table has columns the first doesn't: ${extra.joinToString()}.")
        val cols = if (mode == "AddExtraColumns") a.columns + extra else a.columns
        // Columns are matched by name, like .NET's DataTable.Merge.
        val rowsA = a.rows.map { r -> r + List(cols.size - a.columns.size) { RpaValue.Blank } }
        val rowsB = b.rows.map { r -> cols.map { c -> b.columns.indexOfFirst { it.equals(c, true) }.takeIf { it >= 0 }?.let { r[it] } ?: RpaValue.Blank } }
        write(n, RpaValue.Table(cols, rowsA + rowsB))
    }

    val joinDataTable = action(ActionSpec(
        id = "Variables.JoinDataTable", name = "Join data tables", group = GROUP, subgroup = DATA_TABLE, icon = "merge",
        description = "Makes a new data table by pairing the rows of two tables that match your rules.",
        params = listOf(
            p("FirstDataTable", "First data table", ParamType.General, "The left table"),
            p("SecondDataTable", "Second data table", ParamType.General, "The right table"),
            p("JoinOperation", "Join operation", ParamType.Choice, "Inner keeps only pairs; Left also keeps unpaired left rows; Full keeps every row", default = "Inner",
                options = listOf("Inner" to "Inner", "Left" to "Left", "Full" to "Full")),
            p("JoinRules", "Join rules", ParamType.JoinRules, "Which columns must match, and how"),
        ),
        outputs = listOf(o("JoinedDataTable", "JoinedDataTable", "Datatable", "The joined table")),
        errors = listOf(COL_NAME, COL_INDEX),
        summary = { s -> "Join ${s.p("FirstDataTable")} with ${s.p("SecondDataTable")} into ${s.o("JoinedDataTable")}" },
    )) {
        val a = table("FirstDataTable"); val b = table("SecondDataTable")
        val rules = rules("JoinRules", ListSerializer(JoinRule.serializer()))
        if (rules.isEmpty()) throw RpaError.invalidInput("Add at least one join rule.")
        val pairs = rules.map { Triple(column(a, it.first), it.operator, column(b, it.second)) }
        fun ok(ra: List<RpaValue>, rb: List<RpaValue>) = pairs.all { (ca, op, cb) -> FilterOperators.test(ra[ca], op, rb[cb], matchCase = true) }
        val cols = a.columns + b.columns.map { c -> if (a.columns.any { it == c }) "$c (2)" else c }
        val blankA = List(a.columns.size) { RpaValue.Blank }; val blankB = List(b.columns.size) { RpaValue.Blank }
        val out = ArrayList<List<RpaValue>>()
        val usedB = HashSet<Int>()
        for (ra in a.rows) {
            var any = false
            b.rows.forEachIndexed { j, rb -> if (ok(ra, rb)) { out += ra + rb; usedB += j; any = true } }
            if (!any && choice("JoinOperation") != "Inner") out += ra + blankB
        }
        if (choice("JoinOperation") == "Full") b.rows.forEachIndexed { j, rb -> if (j !in usedB) out += blankA + rb }
        output("JoinedDataTable", RpaValue.Table(cols, out))
    }

    val generateDataTableFromCSV = action(ActionSpec(
        id = "Variables.GenerateDataTableFromCSV", name = "Read from CSV text variable", group = GROUP, subgroup = DATA_TABLE, icon = "file",
        description = "Reads CSV text into a data table.",
        params = listOf(
            p("CSVText", "CSV text", ParamType.Text, "The CSV text written from the table"),
            p("TrimFields", "Trim fields", ParamType.Bool, "Remove spaces at the start and end of each cell", default = "True", advanced = true),
            p("FirstLineContainsColumnNames", "First line contains column names", ParamType.Bool, "Specifies whether to use the first row of the CSV text to set the column names of the resulting data table. Enable this option to avoid reading the names as data into the table. Subsequent actions may access the data held by the data table using column names (instead of column numbers)", default = "False", advanced = true),
            p("ReadFieldsAsText", "Get CSV fields as text", ParamType.Bool, "Keep every cell as text instead of turning numbers into numbers", default = "False", advanced = true),
            p("ColumnsSeparatorType", "Columns separator", ParamType.Choice, "How columns are separated", default = "Predefined",
                options = listOf("Predefined" to "Predefined", "Custom" to "Custom", "FixedColumnWidths" to "Fixed Column Widths"), advanced = true),
            p("ColumnsSeparator", "Separator", ParamType.Choice, "The character between columns (System default follows the phone's language)", default = "SystemDefault", options = SEPARATORS, visibleWhen = mapOf("ColumnsSeparatorType" to setOf("Predefined")), advanced = true),
            p("CustomColumnsSeparator", "Custom separator", ParamType.Text, "The separator text", visibleWhen = mapOf("ColumnsSeparatorType" to setOf("Custom")), advanced = true),
            p("FixedColumnWidths", "Fixed column widths", ParamType.Text, "The width of each column, separated by commas, for example 10, 5, 8", visibleWhen = mapOf("ColumnsSeparatorType" to setOf("FixedColumnWidths")), advanced = true),
        ),
        outputs = listOf(o("CSVTable", "CSVTable", "Datatable", "The table read from the CSV")),
        errors = listOf(e("ReadFromCSVError", "Invalid CSV", "The CSV text can't be read.")),
        summary = { s -> "Read CSV ${s.p("CSVText")} into ${s.o("CSVTable")}" },
    )) {
        val type = choice("ColumnsSeparatorType")
        val widths = if (type == "FixedColumnWidths") text("FixedColumnWidths").split(Regex("[,\\s]+")).filter { it.isNotBlank() }.map { it.toIntOrNull() ?: throw RpaError("ReadFromCSVError", "'$it' is not a column width.") } else null
        val sep = when (type) { "Custom" -> text("CustomColumnsSeparator"); else -> separatorOf(choice("ColumnsSeparator")) }
        output("CSVTable", CsvCodec.read(text("CSVText"), sep, bool("FirstLineContainsColumnNames"), bool("TrimFields"), bool("ReadFieldsAsText"), widths))
    }

    val convertDataTableToCSV = action(ActionSpec(
        id = "Variables.ConvertDataTableToCSV", name = "Convert data table to text", group = GROUP, subgroup = DATA_TABLE, icon = "text",
        description = "Writes a data table as CSV text.",
        params = listOf(
            p("DataTable", "Data table", ParamType.General, DT_DESC),
            p("IncludeColumnNames", "Include column names", ParamType.Bool, "Write the column names as the first line", default = "False", advanced = true),
            p("UseCustomColumnsSeparator", "Use custom columns separator", ParamType.Bool, "Use your own separator", default = "False", advanced = true),
            p("ColumnsSeparator", "Separator", ParamType.Choice, "The character between columns (System default follows the phone's language)", default = "SystemDefault", options = SEPARATORS, visibleWhen = mapOf("UseCustomColumnsSeparator" to setOf("False")), advanced = true),
            p("CustomColumnsSeparator", "Custom columns separator", ParamType.Text, "The separator text", visibleWhen = mapOf("UseCustomColumnsSeparator" to setOf("True")), advanced = true),
        ),
        outputs = listOf(o("CSVText", "CSVText", "Text value", "The CSV text")),
        errors = listOf(e("ConvertToCSVError", "Can't write CSV", "The data table can't be written as CSV.")),
        summary = { s -> "Write ${s.p("DataTable")} as CSV into ${s.o("CSVText")}" },
    )) {
        val sep = if (bool("UseCustomColumnsSeparator")) text("CustomColumnsSeparator") else separatorOf(choice("ColumnsSeparator"))
        output("CSVText", RpaValue.Text(CsvCodec.write(table("DataTable"), sep, bool("IncludeColumnNames"))))
    }

    // endregion

    /** In the Actions pane's order. */
    val all: List<RpaAction> = listOf(
        setVariable, increaseVariable, decreaseVariable, truncateNumber, generateRandomNumber,
        createNewList, addItemToList, removeItemFromList, clearList, sortList, shuffleList, mergeLists, reverseList,
        removeDuplicateItemsFromList, findCommonListItems, subtractLists, filterList, retrieveDataTableColumnIntoList,
        convertJsonToCustomObject, convertCustomObjectToJson,
        createNewDatatable, addRowToDataTable, deleteRowFromDataTable, modifyDataTableItem, findOrReplaceInDataTable,
        addColumnToDataTable, deleteColumnFromDataTable, deleteEmptyRowsFromDataTable, deleteDuplicateRowsFromDataTable,
        clearDataTable, sortDataTable, filterDataTable, mergeDataTables, joinDataTable, generateDataTableFromCSV, convertDataTableToCSV,
    )
}

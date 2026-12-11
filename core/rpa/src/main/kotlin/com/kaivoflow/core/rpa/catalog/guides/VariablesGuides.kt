package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the Variables actions. */
internal object VariablesGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "Variables.SetVariable" to g(
        "Give the variable a name (or keep NewVar).",
        "Type its value. Tap {x} to use another variable inside it.",
        "Later steps can use it by writing its name between % signs.",
        example = "Set Name to Ana. A later step can say \"Hello %Name%\", which becomes \"Hello Ana\".",
        tip = "Write %5 + 3% to calculate: the variable becomes the number 8.",
    ),
    "Variables.IncreaseVariable" to g(
        "Pick the number variable to change.",
        "Type how much to add.",
        example = "Count is 4. Increase Count by 1, and Count becomes 5. Handy inside a loop to count rounds.",
    ),
    "Variables.DecreaseVariable" to g(
        "Pick the number variable to change.",
        "Type how much to take away.",
        example = "Stock is 10. Decrease Stock by 3, and Stock becomes 7.",
    ),
    "Variables.TruncateNumber" to g(
        "Give the number (or a variable holding it).",
        "Choose: keep the whole part, keep the decimal part, or round.",
        "When rounding, say how many decimal places to keep.",
        example = "12.756 rounded to 2 places gives 12.76. Whole part of 12.756 gives 12.",
    ),
    "Variables.GenerateRandomNumber" to g(
        "Type the smallest and the largest number allowed.",
        "Switch on \"Generate multiple numbers\" to get a list instead of one.",
        example = "Minimum 1, maximum 6 works like rolling a dice: RandomNumber might be 4.",
    ),
    "Variables.CreateNewList" to g(
        "Add this step; it makes an empty list called List.",
        "Fill it with \"Add item to list\".",
        example = "Create new list, then add Milk and Bread: List holds Milk, Bread.",
    ),
    "Variables.AddItemToList" to g(
        "Type the item to add (or pick a variable).",
        "Pick the list to add it to.",
        example = "Add \"Eggs\" into %List%: the list becomes Milk, Bread, Eggs.",
        tip = "Adding a whole list adds each of its items.",
    ),
    "Variables.RemoveItemFromList" to g(
        "Pick the list.",
        "Choose to remove by position or by value.",
        "Positions start at 0: the first item is 0, the second is 1.",
        example = "List is Milk, Bread, Eggs. Remove at index 1, and the list becomes Milk, Eggs.",
    ),
    "Variables.ClearList" to g(
        "Pick the list to empty.",
        example = "After Clear list, %List% has 0 items but still exists, ready to be filled again.",
    ),
    "Variables.SortList" to g(
        "Pick the list.",
        "For lists of objects, switch on \"Sort by properties\" and name the property.",
        example = "3, 1, 2 becomes 1, 2, 3. Names Zoe, Ana become Ana, Zoe.",
    ),
    "Variables.ShuffleList" to g(
        "Pick the list to mix up.",
        example = "1, 2, 3, 4 might become 3, 1, 4, 2. Good for picking a random winner.",
    ),
    "Variables.MergeLists" to g(
        "Pick the first list and the second list.",
        "The result is a new list, OutputList.",
        example = "Apple, Pear + Plum gives Apple, Pear, Plum.",
    ),
    "Variables.ReverseList" to g(
        "Pick the list to turn around.",
        example = "1, 2, 3 becomes 3, 2, 1.",
    ),
    "Variables.RemoveDuplicateItemsFromList" to g(
        "Pick the list.",
        "Switch on \"Ignore text case\" so that \"ana\" and \"Ana\" count as the same.",
        example = "Red, Blue, Red becomes Red, Blue.",
    ),
    "Variables.FindCommonListItems" to g(
        "Pick the two lists.",
        "The items that are in both go into IntersectionList.",
        example = "1, 2, 3 and 2, 3, 4 give 2, 3.",
    ),
    "Variables.SubtractLists" to g(
        "Pick the first list and the list to take away.",
        example = "Everyone (Ana, Raj, Li) minus Paid (Raj) gives ListDifference = Ana, Li: who still has to pay.",
    ),
    "Variables.FilterList" to g(
        "Pick the list.",
        "Tap Edit and add rules, like \"Greater than 100\".",
        "Matching items go into FilteredList.",
        example = "Prices 50, 120, 300 with rule \"Greater than 100\" give 120, 300.",
    ),
    "Variables.RetrieveDataTableColumnIntoList" to g(
        "Pick the data table.",
        "Type the column's name, or its position (0 is the first column).",
        example = "From a table with columns Name and Phone, column Phone gives a list of all phone numbers.",
    ),
    "Variables.ConvertJsonToCustomObject" to g(
        "Paste or pick JSON text.",
        "Read its parts later with dots, like %JsonAsCustomObject.name%.",
        example = "{\"name\":\"Ana\",\"age\":30} lets later steps use %JsonAsCustomObject.age% (30).",
    ),
    "Variables.ConvertCustomObjectToJson" to g(
        "Pick the object (or list, or table).",
        "The JSON text goes into CustomObjectAsJson, ready to save or send.",
        example = "An object with name Ana becomes {\"name\": \"Ana\"}.",
    ),
    "Variables.CreateNewDatatable" to g(
        "Tap Edit and type column names, then the rows.",
        "The table is saved as DataTable.",
        example = "Columns Item and Price, rows Tea 20 and Cake 50: a small price list.",
    ),
    "Variables.AddRowToDataTable" to g(
        "Pick the table.",
        "Choose the end, or a row position to insert before.",
        "Type the values, separated by commas, like [Tea, 20].",
        example = "Add [Coffee, 30] to the end of the price list.",
    ),
    "Variables.DeleteRowFromDataTable" to g(
        "Pick the table and type the row position (0 is the first row).",
        example = "Row 0 deletes the first row.",
    ),
    "Variables.ModifyDataTableItem" to g(
        "Pick the table, the column and the row.",
        "Type the new value.",
        example = "Column Price, row 1, new value 55: the second item now costs 55.",
    ),
    "Variables.FindOrReplaceInDataTable" to g(
        "Pick the table and type the text to find.",
        "Choose \"Find and replace\" and type the new text to change it.",
        "Where it was found goes into DataTableMatches.",
        example = "Replace \"pending\" with \"done\" in every cell.",
    ),
    "Variables.AddColumnToDataTable" to g(
        "Pick the table and type the new column's name.",
        "Choose the end, or a column position to insert before.",
        example = "Add a Total column to the end; its cells start empty.",
    ),
    "Variables.DeleteColumnFromDataTable" to g(
        "Pick the table, then the column by name or position.",
        example = "Delete the column Notes.",
    ),
    "Variables.DeleteEmptyRowsFromDataTable" to g(
        "Pick the table.",
        example = "Rows where every cell is empty are removed, others stay.",
    ),
    "Variables.DeleteDuplicateRowsFromDataTable" to g(
        "Pick the table.",
        example = "If Tea 20 appears twice, only the first one is kept.",
    ),
    "Variables.ClearDataTable" to g(
        "Pick the table.",
        example = "All rows go away; the columns stay, so you can add new rows.",
    ),
    "Variables.SortDataTable" to g(
        "Pick the table and the column to sort by.",
        "Choose smallest-first or largest-first.",
        example = "Sort by Price, largest first, to see the most expensive item on top.",
    ),
    "Variables.FilterDataTable" to g(
        "Pick the table.",
        "Tap Edit and add rules, like \"Price greater than 30\".",
        "Matching rows go into FilteredDataTable.",
        example = "Keep only orders where Status equals Paid.",
    ),
    "Variables.MergeDataTables" to g(
        "Pick the table to add into, then the table to add.",
        "Choose what to do with columns that don't match.",
        example = "January orders + February orders become one table.",
    ),
    "Variables.JoinDataTable" to g(
        "Pick the two tables.",
        "Tap Edit and say which columns match (like CustomerId = Id).",
        "Choose the kind of join; the result is JoinedDataTable.",
        example = "Orders and Customers joined on customer id: each order row gets the customer's name.",
    ),
    "Variables.GenerateDataTableFromCSV" to g(
        "Pick or paste the CSV text (values separated by commas).",
        "Say whether the first line has the column names.",
        example = "\"Name,Age\\nAna,30\" becomes a table with columns Name, Age and one row.",
    ),
    "Variables.ConvertDataTableToCSV" to g(
        "Pick the table.",
        "Switch on \"Include column names\" to put them on the first line.",
        example = "The price list becomes \"Item,Price\\nTea,20\", ready to save as a file.",
    ),
    )
}

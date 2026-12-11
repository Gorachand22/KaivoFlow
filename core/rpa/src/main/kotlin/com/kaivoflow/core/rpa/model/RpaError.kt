package com.kaivoflow.core.rpa.model

/**
 * An error an action raises. [code] is error name (IndexOutOfRangeError, ItemNotFoundError…) so
 * On-error rules can target one kind; [message] is what the person reads.
 */
class RpaError(val code: String, override val message: String) : Exception(message) {
    companion object {
        fun invalidInput(msg: String) = RpaError("InvalidInputError", msg)
        fun indexOutOfRange(msg: String = "The provided item index is out of range.") = RpaError("IndexOutOfRangeError", msg)
        fun itemNotFound(msg: String = "The item doesn't exist in the list.") = RpaError("ItemNotFoundError", msg)
        fun incompatibleType(msg: String) = RpaError("IncompatibleTypeError", msg)
        fun columnNotFound(name: String) = RpaError("ColumnNameNotFoundError", "Column '$name' doesn't exist.")
        fun columnIndexOutOfRange(i: Int) = RpaError("ColumnIndexOutOfRangeError", "Column index $i is out of range.")
        fun variableNotFound(name: String) = RpaError("VariableNotFoundError", "Variable '$name' doesn't exist yet. Set it in an earlier step.")
        fun expression(msg: String) = RpaError("ExpressionError", msg)
    }
}

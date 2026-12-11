package com.kaivoflow.core.rpa.model

import com.kaivoflow.core.rpa.data.JsonCodec
import kotlinx.serialization.Serializable

/**
 * A flow's input or output variable (Variables pane, Input / Output sections). Inputs receive
 * values from Run RPA flow (or their default value when the flow runs on its own); outputs hand values back to
 * the flow that ran it.
 */
@Serializable
data class FlowVariable(
    val name: String,
    val direction: Direction = Direction.Input,
    val type: DataType = DataType.Text,
    /** Inputs only: the value used when no caller supplies one (text in the data type's form). */
    val defaultValue: String = "",
    /** The name callers see ("External name"); the variable name when blank. */
    val externalName: String = "",
    val description: String = "",
    /** Hides the value in logs and the Variables pane. */
    val sensitive: Boolean = false,
    /** Inputs only: callers may leave it empty. */
    val optional: Boolean = false,
) {
    @Serializable
    enum class Direction { Input, Output }

    /** data types for input and output variables. */
    @Serializable
    enum class DataType(val label: String) {
        Text("Text"), Number("Number"), Boolean("Boolean"), CustomObject("Custom object"), List("List"), Datatable("Datatable")
    }

    val shownName: String get() = externalName.ifBlank { name }
}

/** Converts values to an input or output variable's data type, when a flow is called. */
object FlowVariables {

    /** [value] as [type]; text is read in the type's form (numbers, True/False, JSON for objects, lists and tables). */
    fun convert(value: RpaValue, type: FlowVariable.DataType, name: String): RpaValue = when (type) {
        FlowVariable.DataType.Text -> RpaValue.Text(value.asText())
        FlowVariable.DataType.Number -> value.asNumberOrNull()?.let { RpaValue.Num(it) } ?: mismatch(value, type, name)
        FlowVariable.DataType.Boolean -> value.asBoolOrNull()?.let { RpaValue.Bool(it) } ?: mismatch(value, type, name)
        FlowVariable.DataType.CustomObject -> when (value) {
            is RpaValue.Obj -> value
            is RpaValue.Text -> parse(value.value, type, name).takeIf { it is RpaValue.Obj } ?: mismatch(value, type, name)
            else -> mismatch(value, type, name)
        }
        FlowVariable.DataType.List -> when (value) {
            is RpaValue.ListV -> value
            is RpaValue.Text -> if (value.value.isBlank()) RpaValue.ListV(emptyList()) else parse(value.value, type, name).takeIf { it is RpaValue.ListV } ?: mismatch(value, type, name)
            else -> mismatch(value, type, name)
        }
        FlowVariable.DataType.Datatable -> value as? RpaValue.Table ?: if (value is RpaValue.Text && value.value.isBlank()) RpaValue.Table(emptyList(), emptyList()) else mismatch(value, type, name)
    }

    /** The starting value of a variable: its default for inputs (converted), empty for outputs. */
    fun initialValue(v: FlowVariable): RpaValue = when {
        v.direction == FlowVariable.Direction.Output -> empty(v.type)
        v.defaultValue.isEmpty() -> empty(v.type)
        else -> convert(RpaValue.Text(v.defaultValue), v.type, v.name)
    }

    fun empty(type: FlowVariable.DataType): RpaValue = when (type) {
        FlowVariable.DataType.Text -> RpaValue.Text("")
        FlowVariable.DataType.Number -> RpaValue.Num(0.0)
        FlowVariable.DataType.Boolean -> RpaValue.Bool(false)
        FlowVariable.DataType.CustomObject -> RpaValue.Obj(emptyMap())
        FlowVariable.DataType.List -> RpaValue.ListV(emptyList())
        FlowVariable.DataType.Datatable -> RpaValue.Table(emptyList(), emptyList())
    }

    private fun parse(json: String, type: FlowVariable.DataType, name: String): RpaValue =
        runCatching { JsonCodec.parse(json) }.getOrElse { throw RpaError("InvalidInputValueError", "Variable '$name': '$json' isn't valid ${type.label}.") }

    private fun mismatch(value: RpaValue, type: FlowVariable.DataType, name: String): Nothing =
        throw RpaError("InvalidInputValueError", "Variable '$name': a ${value.typeName} can't be used as ${type.label}.")
}

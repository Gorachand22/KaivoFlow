package com.kaivoflow.feature.rpa.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.model.ErrorHandler
import com.kaivoflow.core.rpa.model.ErrorRule
import com.kaivoflow.core.rpa.model.OnErrorPolicy
import com.kaivoflow.core.rpa.model.RetryPolicy
import com.kaivoflow.feature.rpa.ui.RpaButton
import com.kaivoflow.feature.rpa.ui.RpaDropdown
import com.kaivoflow.feature.rpa.ui.RpaType

/**
 * "On error" page: a retry policy (None, Fixed, Exponential with its interval preview), then
 * error handling per error kind plus "All errors (default)". Each row holds rules (Set variable, Run subflow) and
 * either "Throw error" or "Continue flow run" (go to next action, repeat action, go to label; for On block error
 * also go to the beginning or end of the block). A specific error row follows "All errors" until it is changed.
 * With [forBlock] (On block error) the rows are the custom errors the person adds, and "Handle flow terminating
 * errors" widens what the block catches.
 */
@Composable
internal fun OnErrorPage(spec: ActionSpec, policy: OnErrorPolicy, subflows: List<String>, labels: List<String>, forBlock: Boolean = false, onChange: (OnErrorPolicy) -> Unit) {
    val c = KaivoTheme.colors
    val ctx = HandlerContext(subflows, labels, forBlock)
    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RetrySection(policy.retry) { onChange(policy.copy(retry = it)) }

        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("When it fails", style = RpaType.heading, color = c.inkPrimary, modifier = Modifier.weight(1f))
            if (forBlock) RpaButton("+ Custom error", {
                val name = generateSequence(1) { it + 1 }.map { "CustomError$it" }.first { it !in policy.customErrors }
                onChange(policy.copy(customErrors = policy.customErrors + name))
            })
        }
        val all = policy.handlerFor(ErrorHandler.ALL) ?: ErrorHandler()
        if (forBlock) policy.customErrors.forEachIndexed { i, name ->
            HandlerRow(
                title = name, description = "Caught when Throw custom error raises an error with this name.",
                handler = policy.handlers.firstOrNull { it.errorCode == name }, inherited = all, ctx = ctx,
                onRename = { renamed -> onChange(policy.renameCustomError(i, renamed)) },
                onRemove = { onChange(policy.copy(customErrors = policy.customErrors.filterIndexed { k, _ -> k != i }, handlers = policy.handlers.filterNot { it.errorCode == name })) },
                onChange = { h -> onChange(policy.withHandler(name, h)) },
            )
        } else spec.errors.forEach { e ->
            HandlerRow(
                title = e.name, description = e.description,
                handler = policy.handlers.firstOrNull { it.errorCode == e.code }, inherited = all, ctx = ctx,
                onChange = { h -> onChange(policy.withHandler(e.code, h)) },
            )
        }
        HandlerRow(
            title = "Any other error", description = "Used for every error without a row of its own.",
            handler = all, inherited = null, ctx = ctx, startOpen = true,
            onChange = { h -> onChange(policy.withHandler(ErrorHandler.ALL, h ?: ErrorHandler())) },
        )
        if (forBlock) Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Also catch flow-ending mistakes", style = RpaType.body, color = c.inkPrimary)
                Text("Also catch mistakes that normally end the flow, such as a broken expression or a variable that was never set.",
                    style = RpaType.caption, color = c.inkMuted)
            }
            Spacer(Modifier.width(10.dp))
            Switch(policy.handleTerminatingErrors, { onChange(policy.copy(handleTerminatingErrors = it)) },
                colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = c.royalGold, uncheckedTrackColor = c.surfaceCard, uncheckedBorderColor = c.hairline))
        }
    }
}

/** What handler rows can pick from, and whether they belong to an On block error. */
private data class HandlerContext(val subflows: List<String>, val labels: List<String>, val forBlock: Boolean)

/** Renames a custom error row (and its handler) when the new name is free. */
private fun OnErrorPolicy.renameCustomError(index: Int, name: String): OnErrorPolicy {
    val old = customErrors[index]
    val clean = name.trim()
    if (clean.isEmpty() || clean == old || clean in customErrors) return this
    return copy(
        customErrors = customErrors.toMutableList().also { it[index] = clean },
        handlers = handlers.map { if (it.errorCode == old) it.copy(errorCode = clean) else it },
    )
}

/** Replaces (or, with null, removes) the handler for [code]. */
private fun OnErrorPolicy.withHandler(code: String, handler: ErrorHandler?): OnErrorPolicy {
    val others = handlers.filterNot { it.errorCode == code }
    return copy(handlers = if (handler == null || (code == ErrorHandler.ALL && handler.isDefault)) others else others + handler.copy(errorCode = code))
}

@Composable
private fun RetrySection(retry: RetryPolicy, onChange: (RetryPolicy) -> Unit) {
    val c = KaivoTheme.colors
    FieldBlock("Retry", "Try the action again before handling the error. Waits are in seconds.") {
        RpaDropdown(RetryPolicy.Kind.entries, retry.kind, ::retryLabel, { onChange(retry.copy(kind = it)) })
    }
    if (retry.kind == RetryPolicy.Kind.None) return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceCard).padding(horizontal = 14.dp, vertical = 6.dp)) {
        Stepper("Times", retry.times, RetryPolicy.TIMES, "The number of times to retry the action in case of an error.") { onChange(retry.copy(times = it)) }
        if (retry.kind == RetryPolicy.Kind.Fixed) {
            Stepper("Interval", retry.interval, RetryPolicy.SECONDS, "Seconds to wait before each retry.", unit = "s") { onChange(retry.copy(interval = it)) }
        } else {
            Stepper("Multiplier", retry.interval, RetryPolicy.SECONDS, "How much each wait grows over the one before.") { onChange(retry.copy(interval = it)) }
            Stepper("Minimum", retry.minimum, RetryPolicy.SECONDS, "Lower limit in seconds for the wait between retries.", unit = "s") { onChange(retry.copy(minimum = it.coerceAtMost(retry.maximum))) }
            Stepper("Maximum", retry.maximum, RetryPolicy.SECONDS, "Upper limit in seconds for the wait between retries.", unit = "s") { onChange(retry.copy(maximum = it.coerceAtLeast(retry.minimum))) }
            val delays = retry.delays()
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text("Intervals", style = RpaType.label, color = c.inkSecondary, modifier = Modifier.width(96.dp))
                Text(delays.joinToString(", ") + " s", style = RpaType.body, color = c.inkPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Text("Total delay", style = RpaType.label, color = c.inkSecondary, modifier = Modifier.width(96.dp))
                Text("${delays.sum()} s", style = RpaType.bodyStrong, color = c.inkPrimary)
            }
        }
    }
}

/** How each retry policy is named in the dropdown. */
private fun retryLabel(kind: RetryPolicy.Kind): String = when (kind) {
    RetryPolicy.Kind.None -> "Don't retry"
    RetryPolicy.Kind.Fixed -> "Same wait each time"
    RetryPolicy.Kind.Exponential -> "Longer wait each time"
}

/** A number in a fixed range with − and + buttons (spinner). */
@Composable
private fun Stepper(label: String, value: Int, range: IntRange, help: String, unit: String = "", onChange: (Int) -> Unit) {
    val c = KaivoTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = RpaType.label, color = c.inkPrimary)
            Text(help, style = RpaType.caption, color = c.inkMuted, maxLines = 3)
        }
        Spacer(Modifier.width(10.dp))
        StepButton(Icons.Rounded.Remove, "Decrease $label", value > range.first) { onChange((value - 1).coerceIn(range)) }
        Text(if (unit.isEmpty()) "$value" else "$value $unit", style = RpaType.bodyStrong, color = c.inkPrimary, modifier = Modifier.width(64.dp).padding(horizontal = 6.dp), maxLines = 1, textAlign = TextAlign.Center)
        StepButton(Icons.Rounded.Add, "Increase $label", value < range.last) { onChange((value + 1).coerceIn(range)) }
    }
}

@Composable
private fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Box(
        Modifier.size(36.dp).clip(CircleShape).border(1.dp, c.hairline, CircleShape).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = if (enabled) c.inkPrimary else c.inkMuted, modifier = Modifier.size(18.dp)) }
}

/**
 * One error kind's handling. [handler] is null for a specific error that follows "All errors" ([inherited]);
 * changing anything gives it its own handler, and Clear all hands it back to "All errors".
 */
@Composable
private fun HandlerRow(
    title: String,
    description: String,
    handler: ErrorHandler?,
    inherited: ErrorHandler?,
    ctx: HandlerContext,
    startOpen: Boolean = false,
    onRename: ((String) -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    onChange: (ErrorHandler?) -> Unit,
) {
    val subflows = ctx.subflows
    val c = KaivoTheme.colors
    var open by remember { mutableStateOf(startOpen) }
    val shown = handler ?: inherited ?: ErrorHandler()
    val follows = handler == null && inherited != null
    val arrow by animateFloatAsState(if (open) 90f else 0f, label = "row")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceCard).border(1.dp, if (!follows && !shown.isDefault) c.statusWarning.copy(alpha = 0.6f) else c.hairline, RoundedCornerShape(14.dp))) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ChevronRight, null, tint = c.inkSecondary, modifier = Modifier.size(20.dp).rotate(arrow))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = RpaType.bodyStrong, color = c.inkPrimary)
                Text(if (follows) "Same as any other error" else outcomeText(shown), style = RpaType.caption, color = c.inkMuted)
            }
        }
        AnimatedVisibility(open) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(description, style = RpaType.caption, color = c.inkMuted)
                if (onRename != null) FieldBlock("Error name", "The name Throw custom error uses for this error.") {
                    var name by remember(title) { mutableStateOf(title) }
                    SmallField(name, "Error name") { name = it.filter { ch -> ch.isLetterOrDigit() || ch == '_' }; onRename(name) }
                }
                shown.rules.forEachIndexed { i, rule ->
                    RuleRow(rule, subflows,
                        onChange = { r -> onChange(shown.copy(rules = shown.rules.toMutableList().also { it[i] = r })) },
                        onRemove = { onChange(shown.copy(rules = shown.rules.filterIndexed { k, _ -> k != i })) })
                }
                if (shown.rules.isEmpty()) Text("Nothing to do first", style = RpaType.secondary, color = c.inkSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NewRuleButton(subflows) { r -> onChange(shown.copy(rules = shown.rules + r)) }
                    if (!follows && (!shown.isDefault || inherited != null)) RpaButton("Clear all", { onChange(if (inherited != null) null else ErrorHandler()) })
                    if (onRemove != null) RpaButton("Remove", onRemove)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Choice("Handle it", shown.outcome.continues, Modifier.weight(1f)) {
                        // A block starts on "Go to end of block", an action on "Go to next action".
                        if (!shown.outcome.continues) onChange(shown.copy(outcome = if (ctx.forBlock) ErrorHandler.Outcome.GoToEndOfBlock else ErrorHandler.Outcome.GoToNextAction))
                    }
                    Choice("Pass it on", !shown.outcome.continues, Modifier.weight(1f)) { onChange(shown.copy(outcome = ErrorHandler.Outcome.ThrowError)) }
                }
                if (shown.outcome.continues) {
                    FieldBlock("Then") {
                        val modes = ErrorHandler.Outcome.entries.filter { it.continues && (ctx.forBlock || !it.blockOnly) }
                        RpaDropdown(modes, shown.outcome, { it.label }, { mode ->
                            val label = if (mode == ErrorHandler.Outcome.GoToLabel && shown.label.isBlank()) ctx.labels.firstOrNull().orEmpty() else shown.label
                            onChange(shown.copy(outcome = mode, label = label))
                        })
                    }
                    if (shown.outcome == ErrorHandler.Outcome.GoToLabel) FieldBlock("Label", "The label to continue the flow from.") {
                        if (ctx.labels.isEmpty()) Text("This subflow has no labels yet. Add a Label action first.", style = RpaType.secondary, color = c.inkSecondary)
                        else RpaDropdown(ctx.labels, shown.label.takeIf { it in ctx.labels } ?: ctx.labels.first(), { it }, { onChange(shown.copy(label = it)) })
                    }
                }
            }
        }
    }
}

private fun outcomeText(h: ErrorHandler): String {
    val rules = if (h.rules.isEmpty()) "" else "${h.rules.size} step${if (h.rules.size == 1) "" else "s"} first · "
    return rules + if (h.outcome.continues) "Handle it · ${h.outcome.label}" else "Pass the error on"
}

@Composable
private fun Choice(label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = KaivoTheme.colors
    Box(
        modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
            .background(if (on) c.royalGold.copy(alpha = 0.14f) else c.surfaceElevated)
            .border(1.dp, if (on) c.royalGold.copy(alpha = 0.7f) else c.hairline, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = RpaType.label, color = if (on) c.royalGold else c.inkPrimary, maxLines = 1) }
}

@Composable
private fun NewRuleButton(subflows: List<String>, onAdd: (ErrorRule) -> Unit) {
    val c = KaivoTheme.colors
    var menu by remember { mutableStateOf(false) }
    Box {
        RpaButton("+ Do first", { menu = true })
        DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(14.dp), containerColor = c.surfaceElevated) {
            DropdownMenuItem(text = { Text(ErrorRule.Kind.SetVariable.label, style = RpaType.body) }, onClick = { menu = false; onAdd(ErrorRule(ErrorRule.Kind.SetVariable, "NewVar")) })
            DropdownMenuItem(
                text = { Text(ErrorRule.Kind.RunSubflow.label, style = RpaType.body, color = if (subflows.isEmpty()) c.inkMuted else c.inkPrimary) },
                enabled = subflows.isNotEmpty(),
                onClick = { menu = false; onAdd(ErrorRule(ErrorRule.Kind.RunSubflow, subflows.first())) },
            )
        }
    }
}

@Composable
private fun RuleRow(rule: ErrorRule, subflows: List<String>, onChange: (ErrorRule) -> Unit, onRemove: () -> Unit) {
    val c = KaivoTheme.colors
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceElevated).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(rule.kind.label, style = RpaType.label, color = c.inkSecondary, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.Close, "Remove rule", tint = c.inkMuted, modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onRemove).padding(7.dp))
        }
        when (rule.kind) {
            ErrorRule.Kind.SetVariable -> {
                SmallField(rule.target, "Variable") { onChange(rule.copy(target = it.filter { ch -> ch.isLetterOrDigit() || ch == '_' })) }
                SmallField(rule.value, "Value") { onChange(rule.copy(value = it)) }
            }
            ErrorRule.Kind.RunSubflow -> RpaDropdown(subflows.ifEmpty { listOf(rule.target) }, rule.target, { it }, { onChange(rule.copy(target = it)) })
        }
    }
}

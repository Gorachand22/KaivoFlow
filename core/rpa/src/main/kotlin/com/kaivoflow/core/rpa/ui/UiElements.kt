package com.kaivoflow.core.rpa.ui

import kotlinx.serialization.Serializable

/**
 * One element on another app's screen, as the phone's accessibility service sees it at a moment: what kind it is,
 * what it says, where it is, and what can be done with it. The run reads a fresh snapshot of the screen, finds
 * the element with a [UiSelector], then asks the phone to act on it by its [handle].
 */
data class UiNode(
    /** Short kind, like Button, TextField, CheckBox, Switch, Image, List, Text (from the Android class name). */
    val role: String,
    /** The full Android class name (android.widget.Button). */
    val className: String = "",
    val text: String = "",
    /** What a screen reader says for it (content description); icons usually only have this. */
    val label: String = "",
    /** The developer's id for it (com.whatsapp:id/send → "send"), stable across runs when present. */
    val id: String = "",
    /** A text field's grey hint, like "Search". */
    val hint: String = "",
    val packageName: String = "",
    val bounds: Bounds = Bounds(0, 0, 0, 0),
    val enabled: Boolean = true,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val focused: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val visible: Boolean = true,
    val password: Boolean = false,
    val children: List<UiNode> = emptyList(),
    /** Position among its parent's children (0 = first). */
    val index: Int = 0,
    /** The phone's reference to the live element (an index into its snapshot); not saved. */
    val handle: Int = -1,
) {
    /** What a person would call it: its text, else its label, else its hint, else its id. */
    val displayName: String get() = text.ifBlank { label }.ifBlank { hint }.ifBlank { id }.trim()

    /** This node and all below it, depth first. */
    fun walk(): Sequence<UiNode> = sequence {
        yield(this@UiNode)
        children.forEach { yieldAll(it.walk()) }
    }

    /** Every text shown in this part of the screen, top to bottom (texts and labels, no duplicates in a row). */
    fun allText(): List<String> {
        val out = ArrayList<String>()
        walk().filter { it.visible }.forEach { n ->
            val t = n.text.ifBlank { if (n.children.isEmpty()) n.label else "" }.trim()
            if (t.isNotEmpty() && out.lastOrNull() != t) out += t
        }
        return out
    }
}

@Serializable
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

/** The screen a snapshot was taken of: the app on it, its screen title, and the root of its elements. */
data class UiScreen(val packageName: String, val title: String, val root: UiNode, val width: Int = 0, val height: Int = 0)

/**
 * A UI element saved in a flow (the UI elements pane): a name people recognise, the app it belongs to, and the
 * ways to find it again. The first selector that finds exactly one element wins; the others are fallbacks for when
 * the app changes a little.
 */
@Serializable
data class UiElement(
    val id: String,
    val name: String,
    val app: String = "",
    val appName: String = "",
    val selectors: List<UiSelector> = emptyList(),
    /** A small picture of the element when it was picked (a file in the flow's folder), shown in the pane. */
    val image: String = "",
    /** Where it was when picked (shown in the editor as a hint; never used to find it). */
    val pickedBounds: Bounds? = null,
    /** "app" for an element in a phone app, "web" for one on a web page in the built-in browser. */
    val kind: String = APP,
    /** For a web element: the page it was captured on (a hint for people; never used to find it). */
    val url: String = "",
) {
    val isWeb: Boolean get() = kind == WEB

    companion object {
        const val APP = "app"
        const val WEB = "web"
    }
}

/**
 * How to find an element: a path of [levels] from an ancestor down to it. Each level describes one element by
 * conditions on its attributes. With [anywhere], the first level may be found at any depth (not only at the top).
 * Written as text it reads like a CSS selector: `List[Id="chats"] > View:eq(2) Button[Text="Send"]` (see
 * [SelectorText]).
 */
@Serializable
data class UiSelector(
    val name: String = "Default",
    val levels: List<UiLevel> = emptyList(),
    val anywhere: Boolean = true,
    val enabled: Boolean = true,
)

/**
 * One element in a selector's path: its kind (a role like Button for apps, a tag like a or input for web pages) and
 * the conditions it must meet. [child]: it must be a direct child of the level before (`>`); otherwise it may be
 * anywhere inside it. [ordinal]: among the elements matching this level inside the same parent, take this one
 * (0 = first, `:eq(0)`); −1 = any.
 */
@Serializable
data class UiLevel(
    val role: String = "",
    val conditions: List<UiCondition> = emptyList(),
    val enabled: Boolean = true,
    val child: Boolean = false,
    val ordinal: Int = -1,
)

/**
 * One attribute test, like text Equals "Send". Unticked conditions are kept but ignored. [name] is the attribute's
 * own name for [UiAttribute.Custom] (any attribute of a web element, like data-testid).
 */
@Serializable
data class UiCondition(
    val attribute: UiAttribute,
    val operator: UiOperator = UiOperator.Equals,
    val value: String = "",
    val enabled: Boolean = true,
    val name: String = "",
)

/**
 * What a condition can look at. [key] is how the attribute is written in a selector's text. Some only make sense
 * for apps ([forApps]) or for web pages ([forWeb]).
 */
@Serializable
enum class UiAttribute(val label: String, val key: String, val forApps: Boolean = true, val forWeb: Boolean = false) {
    Text("Text", "Text", forWeb = true), Label("Label", "Label"), Id("Id", "Id", forWeb = true), Hint("Hint", "Hint"),
    Index("Position (0 = first)", "Index", forWeb = true), ClassName("Class", "Class", forWeb = true),
    Enabled("Enabled", "Enabled", forWeb = true), Checked("Checked", "Checked", forWeb = true), Selected("Selected", "Selected"),
    Clickable("Can be tapped", "Clickable"),
    Href("Link address", "Href", forApps = false, forWeb = true), Name("Name", "Name", forApps = false, forWeb = true),
    Title("Title", "Title", forApps = false, forWeb = true), Value("Value", "Value", forApps = false, forWeb = true),
    Placeholder("Placeholder", "Placeholder", forApps = false, forWeb = true), AriaLabel("Spoken label", "AriaLabel", forApps = false, forWeb = true),
    Type("Type", "Type", forApps = false, forWeb = true), Src("Source", "Src", forApps = false, forWeb = true),
    Alt("Alternative text", "Alt", forApps = false, forWeb = true), Role("Role", "Role", forApps = false, forWeb = true),
    Custom("Other attribute", "", forApps = false, forWeb = true);

    val isFlag: Boolean get() = this in setOf(Enabled, Checked, Selected, Clickable)

    companion object {
        fun forKey(key: String): UiAttribute? = entries.firstOrNull { it.key.isNotEmpty() && it.key.equals(key, ignoreCase = true) }
    }
}

/** How a condition compares; [symbol] is how it's written in a selector's text (`[Text*="Send"]`). */
@Serializable
enum class UiOperator(val label: String, val symbol: String) {
    Equals("is", "="), NotEquals("is not", "!="), Contains("contains", "*="), StartsWith("starts with", "^="), EndsWith("ends with", "$="), Regex("matches pattern", "@=");
}

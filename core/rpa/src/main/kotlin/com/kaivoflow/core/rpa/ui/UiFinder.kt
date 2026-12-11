package com.kaivoflow.core.rpa.ui

/**
 * Finds saved UI elements on a screen snapshot, and writes selectors for an element a person picked.
 * Pure: works on [UiNode] trees, so it is unit-tested without a phone.
 */
object UiFinder {

    /** Every element [selector] matches under [root], top to bottom. [resolve] fills in %variables% in values. */
    fun findAll(root: UiNode, selector: UiSelector, resolve: (String) -> String = { it }): List<UiNode> {
        if (selector.levels.none { it.enabled }) return emptyList()
        var current: List<UiNode>? = null
        // A level after an unticked one can't require a direct parent it no longer has.
        var afterSkipped = false
        for (level in selector.levels) {
            if (!level.enabled) { if (current != null) afterSkipped = true; continue }
            val prev = current
            current = if (prev == null) {
                if (!selector.anywhere) listOf(root).filter { matches(it, level, resolve) }.let { if (level.ordinal > 0) emptyList() else it }
                else {
                    // :eq(n) counts the matches inside each parent, as in the rest of the path.
                    val cands = withParents(root).filter { matches(it.first, level, resolve) }
                    if (level.ordinal < 0) cands.map { it.first }
                    else cands.groupBy { System.identityHashCode(it.second) }.values.mapNotNull { it.getOrNull(level.ordinal)?.first }
                        .sortedBy { n -> cands.indexOfFirst { it.first === n } }
                }
            } else prev.flatMap { parent ->
                // Without ">" the next level may be anywhere inside the previous one, so small layout changes between
                // app versions don't break the path.
                val inside = if (level.child && !afterSkipped) parent.children else parent.children.flatMap { it.walk().toList() }
                val cands = inside.filter { matches(it, level, resolve) }
                if (level.ordinal >= 0) listOfNotNull(cands.getOrNull(level.ordinal)) else cands
            }.distinctByIdentity()
            afterSkipped = false
        }
        return current.orEmpty()
    }

    /** Drops repeats of the same node (two equal-looking elements stay two). */
    private fun List<UiNode>.distinctByIdentity(): List<UiNode> {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<UiNode, Boolean>())
        return filter { seen.add(it) }
    }

    /** Every node with its parent (null for the root), depth first. */
    private fun withParents(root: UiNode): List<Pair<UiNode, UiNode?>> {
        val out = ArrayList<Pair<UiNode, UiNode?>>()
        fun go(n: UiNode, p: UiNode?) { out += n to p; n.children.forEach { go(it, n) } }
        go(root, null)
        return out
    }

    /**
     * The element a saved [element] points at: the first selector (in order) that finds exactly one element, else
     * the first selector that finds several (the first of them, by screen order). Null when none finds anything.
     */
    fun find(root: UiNode, element: UiElement, resolve: (String) -> String = { it }): UiNode? {
        val enabled = element.selectors.filter { it.enabled }
        // Apps keep hidden copies of views (other layouts, pages off screen): what's visible wins.
        // Recorded with a number in its words (a price, a count) and found only by its place: what's found must hold a
        // number too, or a run on another page reads "Tesla Inc" where the price was.
        val recorded = enabled.firstNotNullOfOrNull { s -> s.levels.lastOrNull()?.conditions?.firstOrNull { it.enabled && it.attribute == UiAttribute.Text }?.value }
            ?.let(resolve)
        val needsNumber = recorded != null && recorded.any(Char::isDigit)
        fun byWords(s: UiSelector) = s.levels.lastOrNull()?.conditions?.any { it.enabled && it.attribute == UiAttribute.Text } == true
        fun shown(s: UiSelector) = findAll(root, s, resolve)
            .let { all -> if (needsNumber && !byWords(s)) all.filter { n -> n.text.any(Char::isDigit) } else all }
            .let { all -> all.filter { it.visible && !it.bounds.isEmpty }.ifEmpty { all } }
        enabled.forEach { s -> shown(s).singleOrNull()?.let { return it } }
        enabled.forEach { s -> shown(s).firstOrNull()?.let { return it } }
        return null
    }

    fun matches(node: UiNode, level: UiLevel, resolve: (String) -> String = { it }): Boolean {
        if (level.role.isNotBlank() && !level.role.equals(node.role, ignoreCase = true)) return false
        return level.conditions.filter { it.enabled }.all { test(node, it, resolve) }
    }

    private fun test(node: UiNode, c: UiCondition, resolve: (String) -> String): Boolean {
        val actual = when (c.attribute) {
            UiAttribute.Text -> node.text
            UiAttribute.Label -> node.label
            UiAttribute.Id -> node.id
            UiAttribute.Hint -> node.hint
            UiAttribute.Index -> node.index.toString()
            UiAttribute.ClassName -> node.className
            UiAttribute.Enabled -> node.enabled.toString()
            UiAttribute.Checked -> node.checked.toString()
            UiAttribute.Selected -> node.selected.toString()
            UiAttribute.Clickable -> node.clickable.toString()
            // Web page attributes: app elements don't have them.
            else -> ""
        }
        val expected = resolve(c.value)
        val ic = c.attribute != UiAttribute.Id && c.attribute != UiAttribute.ClassName
        return when (c.operator) {
            UiOperator.Equals -> actual.trim().equals(expected.trim(), ignoreCase = ic)
            UiOperator.NotEquals -> !actual.trim().equals(expected.trim(), ignoreCase = ic)
            UiOperator.Contains -> actual.contains(expected, ignoreCase = ic)
            UiOperator.StartsWith -> actual.startsWith(expected, ignoreCase = ic)
            UiOperator.EndsWith -> actual.endsWith(expected, ignoreCase = ic)
            UiOperator.Regex -> runCatching { Regex(expected).containsMatchIn(actual) }.getOrDefault(false)
        }
    }

    /** The element under a point (the smallest visible one that contains it), as the picker uses it. */
    fun at(root: UiNode, x: Int, y: Int): UiNode? =
        root.walk().filter { it.visible && !it.bounds.isEmpty && it.bounds.contains(x, y) }
            .minByOrNull { it.bounds.width.toLong() * it.bounds.height }

    /**
     * What a finger at a point means to touch, as the recorder shows it: the smallest element there that a person
     * would name or use (it has words, or can be tapped, ticked or typed into), so an empty wrapper never wins over
     * the button around it. Falls back to [at].
     */
    fun target(root: UiNode, x: Int, y: Int): UiNode? {
        val under = root.walk().filter { it.visible && !it.bounds.isEmpty && it.bounds.contains(x, y) }.toList()
        fun area(n: UiNode) = n.bounds.width.toLong() * n.bounds.height
        val meaningful = under.filter { it.displayName.isNotBlank() || it.clickable || it.checkable || it.editable || it.longClickable }
        return (meaningful.minByOrNull(::area) ?: under.minByOrNull(::area))
    }

    /** A short kind word for the element under the finger ("Button", "Text field"), shown on the red box's tag. */
    fun kindName(node: UiNode): String = ROLE_NAMES[node.role] ?: node.role.ifBlank { "Element" }

    /** The chain of ancestors of [target] in [root], from the root down to the target's parent. */
    fun ancestors(root: UiNode, target: UiNode): List<UiNode> {
        fun search(n: UiNode, path: List<UiNode>): List<UiNode>? {
            if (n === target || (n.handle >= 0 && n.handle == target.handle)) return path
            n.children.forEach { c -> search(c, path + n)?.let { return it } }
            return null
        }
        return search(root, emptyList()).orEmpty()
    }

    /**
     * Selectors for a picked element, best first:
     *  1. its own id (when the app gives one) — the most stable;
     *  2. its text or label — what a person sees;
     *  3. a short path from the nearest ancestor with an id, plus its position — for icons with nothing else.
     * Each is checked against [root] so the default one finds exactly this element.
     */
    fun selectorsFor(root: UiNode, target: UiNode): List<UiSelector> {
        val out = ArrayList<UiSelector>()
        fun own(vararg conditions: UiCondition) = UiLevel(role = target.role, conditions = conditions.toList())
        fun unique(s: UiSelector) = findAll(root, s).let { it.size == 1 && it[0].sameAs(target) }

        // An id a web page or framework makes up on each load ("fc_ONYXa8npLJ…", ":r3:") finds nothing next time.
        val stableId = target.id.takeUnless(::looksGenerated).orEmpty()
        if (stableId.isNotBlank()) {
            out += UiSelector("By id", listOf(own(UiCondition(UiAttribute.Id, UiOperator.Equals, stableId))))
            if (target.text.isNotBlank() && !target.editable) {
                out += UiSelector("By id and text", listOf(own(UiCondition(UiAttribute.Id, UiOperator.Equals, stableId), UiCondition(UiAttribute.Text, UiOperator.Equals, target.text))))
            }
        }
        // A text field's text changes as people type, so it is found by its hint or label instead.
        if (target.text.isNotBlank() && !target.editable) out += UiSelector("By text", listOf(own(UiCondition(UiAttribute.Text, UiOperator.Equals, target.text))))
        if (target.label.isNotBlank()) out += UiSelector("By label", listOf(own(UiCondition(UiAttribute.Label, UiOperator.Equals, target.label))))
        if (target.hint.isNotBlank()) out += UiSelector("By hint", listOf(own(UiCondition(UiAttribute.Hint, UiOperator.Equals, target.hint))))

        // Path from the nearest ancestor that can be named, down to the element by position.
        val chain = ancestors(root, target)
        fun nameable(n: UiNode) = (n.id.isNotBlank() && !looksGenerated(n.id)) || n.label.isNotBlank()
        val anchor = chain.lastOrNull(::nameable)
        val tail = if (anchor != null) chain.drop(chain.indexOf(anchor) + 1) else chain.takeLast(2)
        val levels = buildList {
            if (anchor != null) add(UiLevel(anchor.role, listOf(if (anchor.id.isNotBlank() && !looksGenerated(anchor.id)) UiCondition(UiAttribute.Id, UiOperator.Equals, anchor.id) else UiCondition(UiAttribute.Label, UiOperator.Equals, anchor.label))))
            // The rest of the path is parent to child, each by its position among its brothers.
            tail.forEachIndexed { i, n -> add(UiLevel(n.role, listOf(UiCondition(UiAttribute.Index, UiOperator.Equals, n.index.toString())), child = anchor != null || i > 0)) }
            add(own(UiCondition(UiAttribute.Index, UiOperator.Equals, target.index.toString())).copy(child = true))
        }
        // Its words under the same parents (List[Id="results"] > … > Text[Text="410.65"]): tried before bare
        // positions, which shift as soon as the screen adds a block. A value that changes (a price being read) is
        // found by position instead: see [forReading].
        if (target.text.isNotBlank() && !target.editable) {
            out += UiSelector("By text in its place", levels.dropLast(1) + own(UiCondition(UiAttribute.Text, UiOperator.Equals, target.text)).copy(child = levels.size > 1), anywhere = true)
        }
        out += UiSelector("By position", levels, anywhere = true)

        // The unique ones first, keeping the order above among equals.
        val (good, rest) = out.distinctBy { it.levels }.partition(::unique)
        return (good + rest).ifEmpty { listOf(UiSelector("By kind", listOf(UiLevel(target.role)))) }
    }

    /**
     * The order for a step that reads the element's value, like the desktop product: its words under its parents
     * first, then the ways that don't use its words (its place), then its words anywhere. A run tries them in turn,
     * so when the value changes (today's price) the element is still found by its place.
     */
    fun forReading(selectors: List<UiSelector>): List<UiSelector> {
        fun ownText(s: UiSelector) = s.levels.lastOrNull()?.conditions?.any { it.attribute == UiAttribute.Text } == true
        val (text, place) = selectors.partition(::ownText)
        val (inPlace, anywhere) = text.partition { it.levels.size > 1 }
        return inPlace + place + anywhere
    }

    /**
     * A name for the UI elements pane: "Button 'Send'", "Text field 'Search'". [screenWidth] (pixels) sizes what
     * counts as button-sized on this phone; unknown (0) means a typical phone.
     */
    fun nameFor(node: UiNode, screenWidth: Int = 0): String {
        val sw = if (screenWidth > 0) screenWidth else TYPICAL_WIDTH
        // Something plain that can be tapped and is button-sized reads as a button.
        val kind = if (node.clickable && node.role in setOf("", "View") && node.isSmall(sw)) "Button" else ROLE_NAMES[node.role] ?: node.role.ifBlank { "Element" }
        // A field is named by its label or hint, never by what's typed in it (that changes).
        val shown = if (node.editable || node.role == "TextField") node.label.ifBlank { node.hint }.ifBlank { idWords(node.id) }.ifBlank { node.text }
            else node.text.ifBlank { node.label }.ifBlank { node.hint }
                // A small button that is only an icon and a word under it is named by that word ("Search");
                // a big area isn't named after whatever text happens to be first inside it.
                .ifBlank { if (!node.isSmall(sw)) "" else node.walk().drop(1).firstOrNull { it.text.isNotBlank() || it.label.isNotBlank() }?.let { it.text.ifBlank { it.label } }.orEmpty() }
                .ifBlank { idWords(node.id) }
        val what = shown.replace('\n', ' ').trim().let { if (it.length > 28) it.take(27).trimEnd() + "…" else it }
        return if (what.isBlank()) kind else "$kind '$what'"
    }

    /**
     * Button-sized: under about 45 % of the screen's width wide and 30 % of it tall (a big area is a panel or a list,
     * not a button). Relative to the screen, so it means the same on every phone and density.
     */
    private fun UiNode.isSmall(screenWidth: Int) = bounds.width in 1..(screenWidth * 45 / 100) && bounds.height in 1..(screenWidth * 30 / 100)

    /** The width (pixels) of a common phone screen, for callers that don't know the screen. */
    private const val TYPICAL_WIDTH = 1080

    /**
     * An id that a page or framework generates on each load, so it can't find the element next time: long runs of
     * mixed-case letters and digits ("fc_ONYXa8npLJSMseMP293niAo_1"), React-style ":r3:", or long hex/number runs.
     * Ids people write ("search_box", "btnSend", "com.app:id/title") are kept.
     */
    fun looksGenerated(id: String): Boolean {
        val bare = id.substringAfter(":id/")
        if (Regex("^:[a-z0-9]+:$").matches(bare)) return true
        return bare.split('_', '-', '.', ':').any { part ->
            part.length >= 10 && (
                (part.count { it.isDigit() } >= 2 && part.any { it.isUpperCase() } && part.any { it.isLowerCase() }) ||
                    Regex("^[0-9a-f]{12,}$").matches(part) || Regex("^[0-9]{6,}$").matches(part) ||
                    // camelCase words have at most one capital per few letters; random ids have capitals in runs.
                    Regex("[A-Z]{3,}[a-z]+[A-Z]").containsMatchIn(part))
        }
    }

    /** An app's id as words people can read: "img_op_add" → "add", "btnSendMessage" → "Send Message". */
    fun idWords(id: String): String {
        if (id.isBlank()) return ""
        val words = id.replace(Regex("([a-z])([A-Z])"), "$1 $2").split('_', '-', ' ').filter { it.isNotBlank() }
        val kept = words.dropWhile { it.lowercase() in ID_PREFIXES }.ifEmpty { words }
        return kept.joinToString(" ")
    }

    private val ID_PREFIXES = setOf("img", "image", "iv", "ic", "icon", "btn", "button", "bt", "tv", "txt", "text", "op", "et", "edit", "ll", "rl", "fl", "cl", "view", "id")

    private fun UiNode.sameAs(o: UiNode) = this === o || (handle >= 0 && handle == o.handle) ||
        (bounds == o.bounds && role == o.role && text == o.text && label == o.label && id == o.id)

    /** Short role from an Android class name (android.widget.ImageButton → Button). */
    fun roleOf(className: String, editable: Boolean = false, checkable: Boolean = false, scrollable: Boolean = false): String {
        val simple = className.substringAfterLast('.')
        return when {
            editable || simple.contains("EditText") || simple.contains("TextField") || simple.contains("AutoComplete") || simple.contains("SearchSrc") -> "TextField"
            simple.contains("Switch") -> "Switch"
            simple.contains("CheckBox") || simple.contains("CheckedTextView") -> "CheckBox"
            simple.contains("RadioButton") -> "RadioButton"
            simple.contains("Spinner") -> "DropDown"
            simple.contains("Button") -> "Button"
            simple.contains("SeekBar") || simple.contains("Slider") -> "Slider"
            simple.contains("ProgressBar") -> "Progress"
            simple.contains("Image") -> "Image"
            simple.contains("TabWidget") || simple.contains("TabLayout") -> "Tabs"
            simple.contains("RecyclerView") || simple.contains("ListView") || simple.contains("GridView") -> "List"
            simple.contains("ScrollView") || simple.contains("ViewPager") -> "Scroll"
            simple.contains("WebView") -> "Web"
            simple.contains("TextView") || simple == "Text" -> "Text"
            checkable -> "CheckBox"
            scrollable -> "Scroll"
            else -> "View"
        }
    }

    private val ROLE_NAMES = mapOf(
        "TextField" to "Text field", "Button" to "Button", "CheckBox" to "Checkbox", "Switch" to "Switch", "RadioButton" to "Radio button",
        "DropDown" to "Drop-down", "Image" to "Image", "Text" to "Text", "List" to "List", "Scroll" to "Scroll area", "Tabs" to "Tabs",
        "Slider" to "Slider", "Progress" to "Progress", "Web" to "Web page", "View" to "Element",
    )
}

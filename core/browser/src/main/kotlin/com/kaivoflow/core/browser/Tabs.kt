package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

/** One browser tab as data. The WebView that shows it lives on the Android side, keyed by [id]. */
@Serializable
data class BrowserTab(
    val id: String,
    val url: String = BrowserSettings.HOMEPAGE_START,
    val title: String = "",
    val incognito: Boolean = false,
    val desktopMode: Boolean = false,
    val openedAt: Long = 0L,
    val lastActiveAt: Long = 0L,
    val groupId: String? = null,
)

/**
 * The whole tab strip: the ordered tabs, which one is showing, and the last closed tab for Undo.
 * Every operation is a pure function returning the next state, so the rules are tested without a WebView.
 */
@Serializable
data class TabsState(
    val tabs: List<BrowserTab> = emptyList(),
    val selectedId: String? = null,
    val recentlyClosed: List<Pair<Int, BrowserTab>> = emptyList(),
    val groups: List<TabGroup> = emptyList(),
    /** The tab the RPA studio last recorded in, kept so the next recording of that site reuses it (even after a restart). */
    val recordingTabId: String? = null,
) {
    val selected: BrowserTab? get() = tabs.firstOrNull { it.id == selectedId }
    val selectedIndex: Int get() = tabs.indexOfFirst { it.id == selectedId }
    val normalCount: Int get() = tabs.count { !it.incognito }
    val incognitoCount: Int get() = tabs.count { it.incognito }

    fun open(tab: BrowserTab, select: Boolean = true, afterCurrent: Boolean = false): TabsState {
        val index = if (afterCurrent && selectedIndex >= 0) selectedIndex + 1 else tabs.size
        val next = tabs.toMutableList().apply { add(index.coerceIn(0, size), tab) }
        return copy(tabs = next, selectedId = if (select || selectedId == null) tab.id else selectedId)
    }

    /**
     * Closes [id]. When it was showing, the neighbour to its right takes over (or left at the end): first within
     * its group (closing a group's last tab goes to the one before it, not out of the group), then within the same
     * mode (normal or incognito), the way people expect a tab strip to behave.
     */
    fun close(id: String): TabsState {
        val index = tabs.indexOfFirst { it.id == id }
        if (index < 0) return this
        val closed = tabs[index]
        val remaining = tabs.filterNot { it.id == id }
        val nextSelected = if (selectedId != id) selectedId else {
            val sameGroup = if (closed.groupId == null) emptyList() else remaining.withIndex().filter { it.value.groupId == closed.groupId }
            val sameMode = sameGroup.ifEmpty { remaining.withIndex().filter { it.value.incognito == closed.incognito } }
            (sameMode.firstOrNull { it.index >= index } ?: sameMode.lastOrNull())?.value?.id
                ?: remaining.getOrNull(index.coerceAtMost(remaining.lastIndex))?.id
        }
        val history = if (closed.incognito) recentlyClosed else (listOf(index to closed) + recentlyClosed).take(MAX_CLOSED)
        return copy(tabs = remaining, selectedId = nextSelected, recentlyClosed = history).pruneGroups()
    }

    fun undoClose(): TabsState {
        val (index, closed) = recentlyClosed.firstOrNull() ?: return this
        val tab = if (closed.groupId != null && group(closed.groupId) == null) closed.copy(groupId = null) else closed
        val next = tabs.toMutableList().apply { add(index.coerceIn(0, size), tab) }
        return copy(tabs = next, selectedId = tab.id, recentlyClosed = recentlyClosed.drop(1))
    }

    fun closeAll(incognito: Boolean? = null): TabsState {
        val remaining = if (incognito == null) emptyList() else tabs.filterNot { it.incognito == incognito }
        val keepSelected = remaining.any { it.id == selectedId }
        return copy(tabs = remaining, selectedId = if (keepSelected) selectedId else remaining.lastOrNull()?.id).pruneGroups()
    }

    /**
     * Closes tabs nobody has opened for [days] days (Firefox/Chrome "inactive tabs"). The showing tab is kept.
     * Returns the new state and the ids that were closed.
     */
    fun closeInactive(now: Long, days: Int): Pair<TabsState, List<String>> {
        if (days <= 0) return this to emptyList()
        val cutoff = now - days * 24L * 3600 * 1000
        val stale = tabs.filter { it.id != selectedId && maxOf(it.lastActiveAt, it.openedAt) in 1 until cutoff }.map { it.id }
        if (stale.isEmpty()) return this to emptyList()
        return copy(tabs = tabs.filterNot { it.id in stale }).pruneGroups() to stale
    }

    /** Tabs whose title or address contains [query], for the tab switcher's search box. */
    fun search(query: String, incognito: Boolean): List<BrowserTab> {
        val q = query.trim()
        return tabs.filter { it.incognito == incognito && (q.isEmpty() || it.title.contains(q, true) || it.url.contains(q, true)) }
    }

    fun closeOthers(id: String): TabsState = copy(tabs = tabs.filter { it.id == id }, selectedId = id).pruneGroups()

    // region Groups

    fun group(id: String?): TabGroup? = groups.firstOrNull { it.id == id }
    fun tabsIn(groupId: String): List<BrowserTab> = tabs.filter { it.groupId == groupId }

    /**
     * Puts [tabIds] into a new group (they must share a mode; private tabs never mix with normal ones).
     * The tabs are moved next to each other, at the position of the first one, like Chrome does.
     */
    fun createGroup(groupId: String, tabIds: List<String>, name: String = "", color: TabGroupColor = TabGroupColor.next(groups.size)): TabsState {
        val members = tabs.filter { it.id in tabIds }
        if (members.isEmpty() || members.map { it.incognito }.distinct().size > 1) return this
        val grouped = copy(groups = groups + TabGroup(groupId, name, color, incognito = members.first().incognito))
            .copy(tabs = tabs.map { if (it.id in tabIds) it.copy(groupId = groupId) else it })
        return grouped.gather(groupId).pruneGroups()
    }

    /** Moves [tabId] into [groupId], placing it after the group's last tab. Refused across modes. */
    fun addToGroup(tabId: String, groupId: String): TabsState {
        val g = group(groupId) ?: return this
        val tab = tabs.firstOrNull { it.id == tabId } ?: return this
        if (tab.incognito != g.incognito || tab.groupId == groupId) return this
        val without = tabs.filterNot { it.id == tabId }.toMutableList()
        val lastIndex = without.indexOfLast { it.groupId == groupId }
        without.add(if (lastIndex >= 0) lastIndex + 1 else without.size, tab.copy(groupId = groupId))
        return copy(tabs = without).pruneGroups()
    }

    fun removeFromGroup(tabId: String): TabsState {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return this
        val gid = tab.groupId ?: return this
        // Leaving a group drops the tab just after the group so the group stays together.
        val without = tabs.filterNot { it.id == tabId }.toMutableList()
        val lastIndex = without.indexOfLast { it.groupId == gid }
        without.add(if (lastIndex >= 0) lastIndex + 1 else without.size, tab.copy(groupId = null))
        return copy(tabs = without).pruneGroups()
    }

    fun renameGroup(groupId: String, name: String): TabsState = copy(groups = groups.map { if (it.id == groupId) it.copy(name = name.take(40)) else it })
    fun recolorGroup(groupId: String, color: TabGroupColor): TabsState = copy(groups = groups.map { if (it.id == groupId) it.copy(color = color) else it })
    fun toggleCollapsed(groupId: String): TabsState = copy(groups = groups.map { if (it.id == groupId) it.copy(collapsed = !it.collapsed) else it })

    /** Dissolves the group; its tabs stay open. */
    fun ungroup(groupId: String): TabsState = copy(tabs = tabs.map { if (it.groupId == groupId) it.copy(groupId = null) else it }, groups = groups.filterNot { it.id == groupId })

    /** Closes every tab in the group; returns the new state and the closed tab ids. */
    fun closeGroup(groupId: String): Pair<TabsState, List<String>> {
        val ids = tabs.filter { it.groupId == groupId }.map { it.id }
        var s = this
        ids.forEach { s = s.close(it) }
        return s.copy(groups = s.groups.filterNot { it.id == groupId }) to ids
    }

    /** Orders a group's tabs by site, then title; they keep the places the group's tabs had in the strip. */
    fun sortGroup(groupId: String): TabsState {
        val slots = tabs.withIndex().filter { it.value.groupId == groupId }
        val sorted = slots.map { it.value }.sortedWith(compareBy({ UrlResolver.hostOf(it.url)?.removePrefix("www.").orEmpty() }, { it.title.lowercase() }))
        val next = tabs.toMutableList()
        slots.forEachIndexed { i, slot -> next[slot.index] = sorted[i] }
        return copy(tabs = next)
    }

    /**
     * What the tab switcher shows, in order: single tabs and groups (a group appears where its first tab is).
     */
    fun switcherItems(incognito: Boolean): List<SwitcherItem> {
        val out = ArrayList<SwitcherItem>()
        val seen = HashSet<String>()
        tabs.filter { it.incognito == incognito }.forEach { t ->
            val g = t.groupId?.let(::group)
            if (g == null) out += SwitcherItem.Single(t)
            else if (seen.add(g.id)) out += SwitcherItem.Group(g, tabsIn(g.id))
        }
        return out
    }

    private fun gather(groupId: String): TabsState {
        val first = tabs.indexOfFirst { it.groupId == groupId }
        if (first < 0) return this
        val members = tabs.filter { it.groupId == groupId }
        val others = tabs.filterNot { it.groupId == groupId }.toMutableList()
        val insertAt = tabs.take(first).count { it.groupId != groupId }
        others.addAll(insertAt, members)
        return copy(tabs = others)
    }

    /** Groups with no tabs left disappear. */
    private fun pruneGroups(): TabsState {
        val used = tabs.mapNotNull { it.groupId }.toSet()
        return if (groups.all { it.id in used }) this else copy(groups = groups.filter { it.id in used })
    }

    // endregion

    fun select(id: String, now: Long = 0L): TabsState =
        if (tabs.none { it.id == id }) this
        else copy(selectedId = id, tabs = tabs.map { if (it.id == id) it.copy(lastActiveAt = now) else it })

    fun update(id: String, change: (BrowserTab) -> BrowserTab): TabsState = copy(tabs = tabs.map { if (it.id == id) change(it) else it })

    fun move(from: Int, to: Int): TabsState {
        if (from !in tabs.indices || to !in tabs.indices || from == to) return this
        val list = tabs.toMutableList()
        list.add(to, list.removeAt(from))
        return copy(tabs = list)
    }

    /**
     * Drag-to-reorder: puts [tabId] just before (or [after]) [targetId]. When the target is a group card
     * ([targetId] = a group id), the tab lands before the group's first tab or after its last, so a group always
     * stays together. Inside a group the tab keeps its group.
     */
    fun reorder(tabId: String, targetId: String, after: Boolean): TabsState {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return this
        if (tabId == targetId) return this
        val members = group(targetId)?.let { g -> tabs.filter { it.groupId == g.id && it.id != tabId } }
        val anchor = when {
            members != null -> (if (after) members.lastOrNull() else members.firstOrNull()) ?: return this
            else -> tabs.firstOrNull { it.id == targetId } ?: return this
        }
        val without = tabs.filterNot { it.id == tabId }.toMutableList()
        val at = without.indexOfFirst { it.id == anchor.id }
        if (at < 0) return this
        // Next to a group card the tab stays outside the group; next to a tab it joins that tab's group (or none).
        val moved = tab.copy(groupId = if (members != null) tab.groupId?.takeIf { it != targetId } else anchor.groupId)
        without.add(if (after) at + 1 else at, moved)
        return copy(tabs = without).pruneGroups()
    }

    /** Moves to the tab next to the selected one, within the same mode. Used by the address-bar swipe. */
    fun neighbour(step: Int): TabsState {
        val current = selected ?: return this
        val sameMode = tabs.filter { it.incognito == current.incognito }
        val i = sameMode.indexOfFirst { it.id == current.id }
        val target = sameMode.getOrNull(i + step) ?: return this
        return copy(selectedId = target.id)
    }

    /** What survives an app restart: normal tabs only. Incognito never touches storage. */
    fun forPersistence(): TabsState {
        val kept = tabs.filterNot { it.incognito }
        return TabsState(kept, selectedId.takeIf { id -> kept.any { it.id == id } } ?: kept.lastOrNull()?.id, groups = groups.filterNot { it.incognito }, recordingTabId = recordingTabId?.takeIf { id -> kept.any { it.id == id } }).pruneGroups()
    }

    companion object {
        const val MAX_CLOSED = 10
    }
}

@Serializable
data class TabGroup(
    val id: String,
    val name: String = "",
    val color: TabGroupColor = TabGroupColor.Gold,
    val collapsed: Boolean = false,
    val incognito: Boolean = false,
) {
    fun displayName(tabs: List<BrowserTab>): String = name.ifBlank {
        tabs.firstOrNull()?.let { UrlResolver.hostOf(it.url) ?: it.title }?.takeIf { it.isNotBlank() }?.let { "$it +${tabs.size - 1}".removeSuffix(" +0") } ?: "Group"
    }
}

/** Group colours. The UI maps each to a theme colour. */
@Serializable
enum class TabGroupColor {
    Gold, Rose, Violet, Blue, Teal, Green, Orange, Grey;

    companion object {
        fun next(existing: Int): TabGroupColor = entries[existing % entries.size]
    }
}

sealed interface SwitcherItem {
    val key: String
    data class Single(val tab: BrowserTab) : SwitcherItem { override val key get() = "t:" + tab.id }
    data class Group(val group: TabGroup, val tabs: List<BrowserTab>) : SwitcherItem { override val key get() = "g:" + group.id }
}

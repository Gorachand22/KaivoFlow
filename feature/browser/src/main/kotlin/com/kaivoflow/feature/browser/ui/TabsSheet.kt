package com.kaivoflow.feature.browser.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.LayersClear
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kaivoflow.core.browser.BrowserTab
import com.kaivoflow.core.browser.SwitcherItem
import com.kaivoflow.core.browser.TabGroup
import com.kaivoflow.core.browser.TabGroupColor
import com.kaivoflow.core.browser.TabsState
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.PageState

/** Which tabs have their page in memory (null: not known), for the "Sleeping" mark. */
private val LocalLiveTabs = androidx.compose.runtime.compositionLocalOf<Set<String>?> { null }

/** Everything the tab switcher can do. */
internal class TabActions(
    val select: (String) -> Unit,
    val close: (String) -> Unit,
    val newTab: (incognito: Boolean) -> Unit,
    val closeAll: (incognito: Boolean) -> Unit,
    val group: (List<String>) -> Unit,
    val addToGroup: (tabId: String, groupId: String) -> Unit,
    val removeFromGroup: (String) -> Unit,
    val renameGroup: (String, String) -> Unit,
    val recolorGroup: (String, TabGroupColor) -> Unit,
    val ungroup: (String) -> Unit,
    val closeGroup: (String) -> Unit,
    val newTabInGroup: (String) -> Unit,
    val duplicate: (String) -> Unit,
    val closeOthers: (String) -> Unit,
    /** Drag-to-reorder: put a tab before/after a tab or a group card. */
    val reorder: (tabId: String, targetId: String, after: Boolean) -> Unit = { _, _, _ -> },
    val bookmarkGroup: (String) -> Unit = {},
    val copyGroupLinks: (String) -> Unit = {},
    val shareGroup: (String) -> Unit = {},
    val sortGroup: (String) -> Unit = {},
    val reloadGroup: (String) -> Unit = {},
    val duplicateGroup: (String) -> Unit = {},
    val closeTabs: (Collection<String>) -> Unit = {},
    val bookmarkTabs: (Collection<String>) -> Unit = {},
    val browserMcpEnabled: (String) -> Boolean = { false },
    val browserMcp: (String, Boolean) -> Boolean = { _, _ -> false },
)

@Composable
internal fun TabGroupColor.color(): Color {
    val c = KaivoTheme.colors
    return when (this) {
        TabGroupColor.Gold -> c.royalGold
        TabGroupColor.Rose -> c.velvetRose
        TabGroupColor.Violet -> c.imperialAmethyst
        TabGroupColor.Blue -> c.stepSaas
        TabGroupColor.Teal -> c.stepTransform
        TabGroupColor.Green -> c.statusSuccess
        TabGroupColor.Orange -> c.stepDevice
        TabGroupColor.Grey -> c.inkSecondary
    }
}

/**
 * The tab switcher with Chrome-style groups.
 *
 * Long-press a tab and drag it onto another tab to make a group, onto a group to join it, or (inside a group)
 * onto "Remove from group" to take it out. A long-press without moving opens the tab's menu.
 */
@Composable
internal fun TabsSheetContent(
    tabs: TabsState,
    pages: Map<String, PageState>,
    startIncognito: Boolean,
    actions: TabActions,
    thumbs: Map<String, androidx.compose.ui.graphics.ImageBitmap> = emptyMap(),
    startGroupId: String? = null,
    /** Tabs whose page is in memory; the others are asleep and load again when opened. */
    live: Set<String>? = null,
    /** Show tabs as a compact list (one row each) instead of a grid of previews. */
    asList: Boolean = false,
    onAsList: ((Boolean) -> Unit)? = null,
) {
    val colors = KaivoTheme.colors
    var incognito by remember { mutableStateOf(startIncognito) }
    var openGroupId by remember { mutableStateOf(startGroupId) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val accent = if (incognito) colors.imperialAmethyst else colors.royalGold
    val openGroup = tabs.group(openGroupId)?.takeIf { g -> tabs.tabsIn(g.id).isNotEmpty() }

    // The last group shown, so the popup can animate out after the group is closed.
    var shownGroupId by remember { mutableStateOf(openGroup?.id) }
    if (openGroup != null) shownGroupId = openGroup.id

    androidx.compose.runtime.CompositionLocalProvider(LocalLiveTabs provides live, LocalTabsAsList provides asList) {
    Box(Modifier.fillMaxWidth().fillMaxHeight(0.92f).navigationBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill("Tabs  ${tabs.normalCount}", !incognito, { incognito = false }, icon = Icons.Rounded.Public)
                    Spacer(Modifier.width(8.dp))
                    Pill("Private  ${tabs.incognitoCount}", incognito, { incognito = true }, icon = Icons.Rounded.VisibilityOff, accent = colors.imperialAmethyst)
                    Spacer(Modifier.weight(1f))
                    onAsList?.let { set ->
                        BrowserIconButton(if (asList) Icons.Rounded.GridView else Icons.AutoMirrored.Rounded.ViewList, if (asList) "Show as grid" else "Show as list", { set(!asList) }, size = 38, tint = colors.inkSecondary)
                    }
                    BrowserIconButton(Icons.Rounded.Search, "Search tabs", { searching = !searching; if (!searching) query = "" }, size = 38, tint = if (searching) accent else colors.inkSecondary)
                    // An icon, like its neighbours, so a large system font can't break the label over lines.
                    BrowserIconButton(Icons.Rounded.DeleteSweep, if (incognito) "Close all private tabs" else "Close all tabs", { actions.closeAll(incognito) }, size = 38, tint = colors.velvetRose)
                }
                if (searching) {
                    BasicTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        textStyle = TextStyle(color = colors.inkPrimary, fontSize = 15.sp),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(50)).background(colors.surfaceCard).padding(horizontal = 16.dp, vertical = 10.dp),
                        decorationBox = { inner -> Box { if (query.isEmpty()) Text("Search open tabs by title or address", color = colors.inkMuted, fontSize = 15.sp); inner() } },
                    )
                    val found = tabs.search(query, incognito)
                    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(found.size) { i ->
                            val t = found[i]
                            val p = pages[t.id]
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (t.id == tabs.selectedId) accent.copy(alpha = 0.14f) else colors.surfaceCard).clickable { actions.select(t.id) }.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LetterTile(p?.title?.ifBlank { null } ?: t.title.ifBlank { t.url }, size = 34)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text((p?.title ?: t.title).ifBlank { "New tab" }, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                    Text(t.url, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                }
                                BrowserIconButton(Icons.Rounded.Close, "Close tab", { actions.close(t.id) }, size = 34, tint = colors.inkMuted)
                            }
                        }
                    }
                } else {
                    Text(
                        "Hold a tab and drag: drop on a tab to group, beside it to move",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkMuted,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                    TabGrid(tabs.switcherItems(incognito), tabs, pages, thumbs, accent, actions, insideGroup = null, onOpenGroup = { openGroupId = it })
                }
            }

            val interaction = remember { MutableInteractionSource() }
            Row(
                Modifier
                    .padding(16.dp)
                    .fillMaxWidth()
                    .height(52.dp)
                    .pressScale(interaction)
                    .clip(RoundedCornerShape(26.dp))
                    .background(Brush.horizontalGradient(listOf(accent, accent.copy(alpha = 0.75f))))
                    .clickable(interaction, androidx.compose.foundation.LocalIndication.current) { actions.newTab(incognito) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Rounded.Add, null, tint = Color.Black)
                Spacer(Modifier.width(8.dp))
                Text(if (incognito) "New private tab" else "New tab", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }

        // A group opens as a card over the grid (like Chrome): tap a tab to go to it, tap outside to come back.
        AnimatedVisibility(
            visible = openGroup != null,
            enter = fadeIn(androidx.compose.animation.core.tween(160)) + androidx.compose.animation.scaleIn(androidx.compose.animation.core.tween(220), initialScale = 0.9f),
            exit = fadeOut(androidx.compose.animation.core.tween(140)) + androidx.compose.animation.scaleOut(androidx.compose.animation.core.tween(160), targetScale = 0.92f),
        ) {
            val group = tabs.group(shownGroupId)
            Box(
                Modifier.fillMaxSize().background(colors.canvasVoid.copy(alpha = 0.6f))
                    .clickable(remember { MutableInteractionSource() }, null) { openGroupId = null },
                contentAlignment = Alignment.Center,
            ) {
                if (group != null) {
                    Column(
                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp).fillMaxSize()
                            .clip(RoundedCornerShape(26.dp)).background(colors.surfaceElevated)
                            .border(1.dp, group.color.color().copy(alpha = 0.5f), RoundedCornerShape(26.dp))
                            .clickable(remember { MutableInteractionSource() }, null) {},
                    ) {
                        GroupView(group, tabs.tabsIn(group.id), tabs, pages, thumbs, actions, onBack = { openGroupId = null })
                    }
                }
            }
        }
    }
}
}

@Composable
private fun GroupView(group: TabGroup, members: List<BrowserTab>, tabs: TabsState, pages: Map<String, PageState>, thumbs: Map<String, androidx.compose.ui.graphics.ImageBitmap>, actions: TabActions, onBack: () -> Unit) {
    val colors = KaivoTheme.colors
    val tint = group.color.color()
    var name by remember(group.id) { mutableStateOf(group.name) }
    var menu by remember { mutableStateOf(false) }
    var showColors by remember { mutableStateOf(false) }
    val mcpEnabled = actions.browserMcpEnabled(group.id)
    // "Select tabs": tick tabs, then act on all of them from the bar at the bottom.
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    val nameFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    Box(Modifier.fillMaxSize()) {
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BrowserIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "All tabs", { if (selecting) { selecting = false; picked = emptySet() } else onBack() })
            Box(Modifier.size(18.dp).clip(CircleShape).background(tint).clickable { showColors = !showColors })
            Spacer(Modifier.width(10.dp))
            if (selecting) {
                Text(if (picked.isEmpty()) "Select tabs" else "${picked.size} selected", color = colors.inkPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(
                    if (picked.size == members.size) "None" else "All", color = tint, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { picked = if (picked.size == members.size) emptySet() else members.map { it.id }.toSet() }.padding(10.dp),
                )
            } else {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it; actions.renameGroup(group.id, it) },
                    singleLine = true,
                    textStyle = TextStyle(color = colors.inkPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold),
                    cursorBrush = SolidColor(tint),
                    modifier = Modifier.weight(1f).focusRequester(nameFocus),
                    decorationBox = { inner -> Box { if (name.isEmpty()) Text("${members.size} tabs", color = colors.inkPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis); inner() } },
                )
                BrowserIconButton(Icons.Rounded.Add, "New tab in this group", { actions.newTabInGroup(group.id) }, tint = tint)
                Box {
                    BrowserIconButton(Icons.Rounded.MoreVert, "Group options", { menu = true })
                    DropdownMenu(menu, { menu = false }, modifier = Modifier.background(colors.surfaceElevated)) {
                        MenuItem("Select tabs", Icons.Rounded.CheckCircle) { menu = false; selecting = true; picked = emptySet() }
                        MenuItem("Edit group name", Icons.Rounded.Edit) { menu = false; runCatching { nameFocus.requestFocus() } }
                        MenuItem("Edit group colour", Icons.Rounded.Palette) { menu = false; showColors = true }
                        MenuItem("New tab in group", Icons.Rounded.Add) { menu = false; actions.newTabInGroup(group.id) }
                        if (!group.incognito) {
                            if (mcpEnabled) {
                                MenuItem("Disable Browser MCP", Icons.Rounded.VisibilityOff) {
                                    menu = false
                                    actions.browserMcp(group.id, false)
                                }
                            } else {
                                MenuItem("Enable Browser MCP", Icons.Rounded.Public) {
                                    menu = false
                                    actions.browserMcp(group.id, true)
                                }
                            }
                        }
                        MenuItem("Sort tabs by site", Icons.AutoMirrored.Rounded.Sort) { menu = false; actions.sortGroup(group.id) }
                        MenuItem("Reload all", Icons.Rounded.Refresh) { menu = false; actions.reloadGroup(group.id) }
                        MenuItem("Bookmark all tabs", Icons.Rounded.BookmarkAdd) { menu = false; actions.bookmarkGroup(group.id) }
                        MenuItem("Copy all links", Icons.Rounded.Link) { menu = false; actions.copyGroupLinks(group.id) }
                        MenuItem("Share all links", Icons.Rounded.Share) { menu = false; actions.shareGroup(group.id) }
                        MenuItem("Duplicate group", Icons.Rounded.ContentCopy) { menu = false; actions.duplicateGroup(group.id) }
                        MenuItem("Ungroup", Icons.Rounded.LayersClear) { menu = false; actions.ungroup(group.id); onBack() }
                        MenuItem("Close group", Icons.Rounded.Close) { menu = false; actions.closeGroup(group.id); onBack() }
                    }
                }
            }
        }
        Box(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp).fillMaxWidth().height(1.dp).background(colors.hairline))
        AnimatedVisibility(showColors) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                TabGroupColor.entries.forEach { c ->
                    val selected = c == group.color
                    Box(
                        Modifier.size(if (selected) 30.dp else 26.dp).clip(CircleShape).background(c.color())
                            .border(if (selected) 3.dp else 0.dp, colors.inkPrimary, CircleShape).clickable { actions.recolorGroup(group.id, c); showColors = false }
                    )
                }
            }
        }
        TabGrid(
            members.map { SwitcherItem.Single(it) }, tabs, pages, thumbs, tint, actions, insideGroup = group, onOpenGroup = {},
            picked = if (selecting) picked else null,
            onPick = { id -> picked = if (id in picked) picked - id else picked + id },
        )
    }
        AnimatedVisibility(
            visible = selecting && picked.isNotEmpty(),
            enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Row(
                Modifier.padding(12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surfaceCard).border(1.dp, tint.copy(alpha = 0.6f), RoundedCornerShape(20.dp)).padding(6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                SelectionAction("Close", Icons.Rounded.Close, colors.velvetRose) { actions.closeTabs(picked); picked = emptySet(); selecting = false }
                SelectionAction("Bookmark", Icons.Rounded.BookmarkAdd, tint) { actions.bookmarkTabs(picked); picked = emptySet(); selecting = false }
                SelectionAction("Ungroup", Icons.Rounded.FolderOff, tint) { picked.forEach(actions.removeFromGroup); picked = emptySet(); selecting = false }
            }
        }
    }
}

@Composable
private fun SelectionAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = tint)
        Text(label, color = KaivoTheme.colors.inkPrimary, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun TabGrid(
    items: List<SwitcherItem>,
    tabs: TabsState,
    pages: Map<String, PageState>,
    thumbs: Map<String, androidx.compose.ui.graphics.ImageBitmap>,
    accent: Color,
    actions: TabActions,
    insideGroup: TabGroup?,
    onOpenGroup: (String) -> Unit,
    /** Non-null while picking tabs ("Select tabs"): taps tick instead of opening. */
    picked: Set<String>? = null,
    onPick: (String) -> Unit = {},
) {
    val colors = KaivoTheme.colors
    val haptics = LocalHapticFeedback.current
    // Card positions, read only while dragging. A plain map: a snapshot map was written by every card on every
    // scroll frame and made the whole grid recompose while scrolling.
    val bounds = remember { HashMap<String, Rect>() }
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var removeZone by remember { mutableStateOf<Rect?>(null) }

    /** Where a drag would land: on a card's middle joins/makes a group; on its left or right side moves the tab there. */
    data class Drop(val key: String, val join: Boolean, val after: Boolean)

    fun dropAt(p: Offset, exclude: String? = dragging): Drop? {
        val (key, r) = bounds.entries.firstOrNull { (key, r) -> key != "t:$exclude" && r.contains(p) } ?: return null
        val c = r.center
        val middle = kotlin.math.abs(p.x - c.x) < r.width * 0.26f && kotlin.math.abs(p.y - c.y) < r.height * 0.34f
        return Drop(key, join = middle && insideGroup == null, after = p.x > c.x)
    }

    fun drop(tabId: String) {
        val p = pointer
        if (insideGroup != null && removeZone?.contains(p) == true) { actions.removeFromGroup(tabId); return }
        val target = dropAt(p, exclude = tabId) ?: return
        val id = target.key.substring(2)
        when {
            !target.join -> actions.reorder(tabId, id, target.after)
            target.key.startsWith("g:") -> actions.addToGroup(tabId, id)
            else -> {
                val other = tabs.tabs.firstOrNull { it.id == id } ?: return
                if (other.id == tabId) return
                if (other.groupId != null) actions.addToGroup(tabId, other.groupId!!) else actions.group(listOf(other.id, tabId))
            }
        }
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    Box(Modifier.fillMaxSize()) {
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No tabs here", color = colors.inkSecondary)
            }
        }
        val asList = LocalTabsAsList.current
        LazyVerticalGrid(
            columns = GridCells.Fixed(if (asList) 1 else 2),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(if (asList) 6.dp else 12.dp),
            userScrollEnabled = dragging == null,
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = if (picked != null) 96.dp else 4.dp),
        ) {
            items(items, key = { it.key }) { item ->
                val isDragged = item is SwitcherItem.Single && item.tab.id == dragging
                val hover = if (dragging != null && !isDragged) dropAt(pointer)?.takeIf { it.key == item.key } else null
                val hoverTarget = hover?.join == true
                androidx.compose.runtime.DisposableEffect(item.key) { onDispose { bounds.remove(item.key) } }
                val hoverScale by animateFloatAsState(if (hoverTarget) 1.06f else 1f, spring(dampingRatio = 0.6f), label = "hover")
                Box(
                    Modifier
                        .animateItem()
                        .zIndex(if (isDragged) 10f else 0f)
                        .graphicsLayer {
                            if (isDragged) { translationX = dragOffset.x; translationY = dragOffset.y; scaleX = 1.05f; scaleY = 1.05f; alpha = 0.92f; shadowElevation = 24f }
                        }
                        .scale(hoverScale)
                        .onGloballyPositioned { bounds[item.key] = it.boundsInRoot() },
                ) {
                    // Where the tab would go when dropped beside this card.
                    if (hover != null && !hover.join) {
                        Box(Modifier.align(if (hover.after) Alignment.CenterEnd else Alignment.CenterStart).zIndex(5f).width(4.dp).fillMaxHeight(0.8f).clip(RoundedCornerShape(2.dp)).background(accent))
                    }
                    when (item) {
                        is SwitcherItem.Group -> GroupCard(item.group, item.tabs, pages, thumbs, highlighted = hoverTarget, onClick = { onOpenGroup(item.group.id) })
                        is SwitcherItem.Single -> {
                            val tab = item.tab
                            val page = pages[tab.id]
                            Box(
                                Modifier.pointerInput(tab.id, picked != null) {
                                    if (picked != null) return@pointerInput
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { start ->
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            dragging = tab.id
                                            dragOffset = Offset.Zero
                                            pointer = (bounds[item.key]?.topLeft ?: Offset.Zero) + start
                                        },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            dragOffset += amount
                                            pointer += amount
                                        },
                                        onDragEnd = {
                                            val moved = dragOffset.getDistance()
                                            val id = dragging
                                            dragging = null
                                            if (id != null) { if (moved < 24f) menuFor = id else drop(id) }
                                            dragOffset = Offset.Zero
                                        },
                                        onDragCancel = { dragging = null; dragOffset = Offset.Zero },
                                    )
                                },
                            ) {
                                TabCard(
                                    title = page?.title?.ifBlank { null } ?: tab.title.ifBlank { if (UrlResolver.isInternal(tab.url)) "Start page" else UrlResolver.hostOf(tab.url) ?: tab.url },
                                    host = if (UrlResolver.isInternal(page?.url ?: tab.url)) "Kaivo" else UrlResolver.hostOf(page?.url ?: tab.url).orEmpty(),
                                    page = page,
                                    thumb = thumbs[tab.id],
                                    selected = tab.id == tabs.selectedId,
                                    accent = tab.groupId?.let(tabs::group)?.color?.color() ?: accent,
                                    highlighted = hoverTarget,
                                    onClick = { if (picked != null) onPick(tab.id) else actions.select(tab.id) },
                                    onClose = { if (picked != null) onPick(tab.id) else actions.close(tab.id) },
                                    checked = picked?.contains(tab.id),
                                    sleeping = LocalLiveTabs.current?.let { live -> tab.id !in live && page?.isStartPage != true && !UrlResolver.isInternal(tab.url) } == true,
                                )
                                DropdownMenu(menuFor == tab.id, { menuFor = null }, modifier = Modifier.background(colors.surfaceElevated)) {
                                    if (insideGroup == null) {
                                        MenuItem("Add to new group", Icons.Rounded.CreateNewFolder) { menuFor = null; actions.group(listOf(tab.id)) }
                                        tabs.groups.filter { it.incognito == tab.incognito }.forEach { g ->
                                            MenuItem("Add to \"${g.displayName(tabs.tabsIn(g.id))}\"", Icons.Rounded.Workspaces) { menuFor = null; actions.addToGroup(tab.id, g.id) }
                                        }
                                    } else {
                                        MenuItem("Remove from group", Icons.Rounded.FolderOff) { menuFor = null; actions.removeFromGroup(tab.id) }
                                    }
                                    MenuItem("Duplicate tab", Icons.Rounded.ContentCopy) { menuFor = null; actions.duplicate(tab.id) }
                                    MenuItem("Close other tabs", Icons.Rounded.Close) { menuFor = null; actions.closeOthers(tab.id) }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Drop zone to leave a group, shown while dragging inside one.
        AnimatedVisibility(
            visible = insideGroup != null && dragging != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val over = removeZone?.contains(pointer) == true
            Row(
                Modifier
                    .padding(16.dp)
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (over) colors.velvetRose else colors.surfaceElevated)
                    .border(1.dp, colors.velvetRose, RoundedCornerShape(18.dp))
                    .onGloballyPositioned { removeZone = it.boundsInRoot() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Rounded.FolderOff, null, tint = if (over) Color.White else colors.velvetRose)
                Spacer(Modifier.width(8.dp))
                Text("Drop here to remove from group", color = if (over) Color.White else colors.inkPrimary, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun GroupCard(group: TabGroup, members: List<BrowserTab>, pages: Map<String, PageState>, thumbs: Map<String, androidx.compose.ui.graphics.ImageBitmap>, highlighted: Boolean, onClick: () -> Unit) {
    val colors = KaivoTheme.colors
    val tint = group.color.color()
    val interaction = remember { MutableInteractionSource() }
    Column(
        Modifier
            .pressScale(interaction)
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.18f), colors.surfaceCard)))
            .border(if (highlighted) 3.dp else 1.5.dp, tint, RoundedCornerShape(20.dp))
            .clickable(interaction, androidx.compose.foundation.LocalIndication.current, onClick = onClick),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 10.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(tint))
            Spacer(Modifier.width(8.dp))
            Text(group.displayName(members), style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold)
            Box(Modifier.clip(RoundedCornerShape(50)).background(tint).padding(horizontal = 7.dp, vertical = 1.dp)) {
                Text("${members.size}", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        // 2×2 mosaic of the group's tabs
        Column(Modifier.padding(8.dp).fillMaxWidth().aspectRatio(if (LocalTabsAsList.current) 2.4f else 0.9f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            members.take(4).chunked(2).forEach { row ->
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { t ->
                        val host = UrlResolver.hostOf(pages[t.id]?.url ?: t.url) ?: "Kaivo"
                        Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp)).background(colors.surfaceElevated), contentAlignment = Alignment.Center) {
                            val thumb = thumbs[t.id]
                            if (thumb != null) {
                                androidx.compose.foundation.Image(thumb, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
                                Box(Modifier.align(Alignment.BottomStart).padding(4.dp).clip(CircleShape).background(colors.surfaceElevated).padding(2.dp)) { Favicon(pages[t.id], host, size = 14) }
                            } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Favicon(pages[t.id], host, size = 26)
                                Spacer(Modifier.height(4.dp))
                                Text(host, fontSize = 9.sp, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
                            }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            if (members.size <= 2) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun TabCard(title: String, host: String, page: PageState?, thumb: androidx.compose.ui.graphics.ImageBitmap?, selected: Boolean, accent: Color, highlighted: Boolean, onClick: () -> Unit, onClose: () -> Unit, checked: Boolean? = null, sleeping: Boolean = false) {
    val colors = KaivoTheme.colors
    val interaction = remember { MutableInteractionSource() }
    if (LocalTabsAsList.current) {
        // List layout: one row per tab, like a vertical tab strip.
        Row(
            Modifier
                .pressScale(interaction)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(if (selected) accent.copy(alpha = 0.12f) else colors.surfaceCard)
                .border(if (selected || highlighted || checked == true) 1.5.dp else 1.dp, if (selected || highlighted || checked == true) accent else colors.hairline, RoundedCornerShape(16.dp))
                .clickable(interaction, androidx.compose.foundation.LocalIndication.current, onClick = onClick)
                .padding(start = 8.dp, top = 6.dp, bottom = 6.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(width = 44.dp, height = 52.dp).clip(RoundedCornerShape(10.dp)).background(colors.surfaceElevated), contentAlignment = Alignment.Center) {
                if (thumb != null) androidx.compose.foundation.Image(thumb, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
                else Favicon(page, host.ifBlank { title }, size = 22)
                if (sleeping) Box(Modifier.matchParentSize().background(colors.canvasVoid.copy(alpha = 0.4f)))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (sleeping) { Icon(Icons.Rounded.Bedtime, "Sleeping", tint = colors.inkMuted, modifier = Modifier.size(11.dp)); Spacer(Modifier.width(4.dp)) }
                    if (page?.loading == true) { Box(Modifier.size(6.dp).clip(CircleShape).background(accent)); Spacer(Modifier.width(4.dp)) }
                    Text(host, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                when (checked) {
                    null -> Icon(Icons.Rounded.Close, "Close tab", tint = colors.inkSecondary, modifier = Modifier.size(18.dp))
                    true -> Icon(Icons.Rounded.CheckCircle, "Selected", tint = accent, modifier = Modifier.size(22.dp))
                    false -> Icon(Icons.Rounded.RadioButtonUnchecked, "Not selected", tint = colors.inkMuted, modifier = Modifier.size(22.dp))
                }
            }
        }
        return
    }
    Column(
        Modifier
            .pressScale(interaction)
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surfaceCard)
            .border(if (selected || highlighted || checked == true) 2.dp else 1.dp, if (selected || highlighted || checked == true) accent else colors.hairline, RoundedCornerShape(20.dp))
            .clickable(interaction, androidx.compose.foundation.LocalIndication.current, onClick = onClick),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 10.dp, top = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Favicon(page, host.ifBlank { title }, size = 18)
            Spacer(Modifier.width(8.dp))
            Text(title, style = MaterialTheme.typography.labelLarge, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Box(Modifier.size(30.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                when (checked) {
                    null -> Icon(Icons.Rounded.Close, "Close tab", tint = colors.inkSecondary, modifier = Modifier.size(16.dp))
                    true -> Icon(Icons.Rounded.CheckCircle, "Selected", tint = accent, modifier = Modifier.size(22.dp))
                    false -> Icon(Icons.Rounded.RadioButtonUnchecked, "Not selected", tint = colors.inkMuted, modifier = Modifier.size(22.dp))
                }
            }
        }
        Box(
            Modifier
                .padding(8.dp)
                .fillMaxWidth()
                .aspectRatio(0.9f)
                .clip(RoundedCornerShape(14.dp))
                .background(Brush.verticalGradient(listOf(accent.copy(alpha = 0.10f), colors.surfaceElevated))),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                androidx.compose.foundation.Image(thumb, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
            } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                LetterTile(host.ifBlank { title }, size = 46)
                Spacer(Modifier.height(8.dp))
                Text(host, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp))
            }
            if (page?.loading == true) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(accent.copy(alpha = 0.6f)))
            }
            // Not in memory (put to sleep, or not opened since the app started): it loads again when opened.
            if (sleeping) {
                Box(Modifier.matchParentSize().background(colors.canvasVoid.copy(alpha = 0.35f)))
                Row(
                    Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(50)).background(colors.surfaceElevated.copy(alpha = 0.92f)).padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Bedtime, null, tint = colors.inkSecondary, modifier = Modifier.size(11.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Sleeping", color = colors.inkSecondary, fontSize = 10.sp)
                }
            }
        }
    }
}

/** True while the switcher shows tabs as a list. */
internal val LocalTabsAsList = androidx.compose.runtime.staticCompositionLocalOf { false }

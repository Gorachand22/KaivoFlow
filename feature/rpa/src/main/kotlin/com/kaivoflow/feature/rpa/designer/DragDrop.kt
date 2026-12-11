package com.kaivoflow.feature.rpa.designer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.kaivoflow.core.rpa.catalog.ActionSpec

/** What is being dragged: a new action from the Actions pane, or an existing step being reordered. */
sealed interface DragPayload {
    data class NewAction(val spec: ActionSpec) : DragPayload
    data class Move(val stepId: String, val fromIndex: Int, val title: String) : DragPayload
}

/**
 * Drag and drop for the designer ("drag an action onto the canvas"). Everything is in root
 * coordinates: the pane item and the workspace rows report their bounds, the pointer moves with the finger, and
 * the drop index is the number of rows whose middle is above the finger.
 */
@Stable
class DragState {
    var payload by mutableStateOf<DragPayload?>(null); private set
    var pointer by mutableStateOf(Offset.Zero); private set
    var workspace by mutableStateOf<Rect?>(null)
    val rows = mutableStateMapOf<String, Rect>()

    val active: Boolean get() = payload != null

    fun start(p: DragPayload, at: Offset) { payload = p; pointer = at }
    fun move(by: Offset) { pointer += by }
    fun cancel() { payload = null }

    /** Over the workspace? */
    val overWorkspace: Boolean get() = workspace?.contains(pointer) == true

    /** Where the item would land among [orderedIds], or null when the finger is outside the workspace. */
    fun dropIndex(orderedIds: List<String>): Int? {
        if (!overWorkspace) return null
        // Only rows on screen report bounds (the list is lazy): the first visible row below the finger wins.
        val visible = orderedIds.withIndex().filter { rows[it.value] != null }
        if (visible.isEmpty()) return orderedIds.size
        val below = visible.firstOrNull { rows.getValue(it.value).center.y > pointer.y }
        return below?.index ?: (visible.last().index + 1)
    }

    /** Ends the drag; returns the payload and drop index (null index = dropped outside). */
    fun end(orderedIds: List<String>): Pair<DragPayload, Int?>? {
        val p = payload ?: return null
        val idx = dropIndex(orderedIds)
        payload = null
        return p to idx
    }
}

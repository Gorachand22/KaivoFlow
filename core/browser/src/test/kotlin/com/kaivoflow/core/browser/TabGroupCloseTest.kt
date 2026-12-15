package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class TabGroupCloseTest {
    private val g = TabGroup("g")
    // a, [b, c, d in group g], e
    private val state = TabsState(
        tabs = listOf(BrowserTab("a"), BrowserTab("b", groupId = "g"), BrowserTab("c", groupId = "g"), BrowserTab("d", groupId = "g"), BrowserTab("e")),
        groups = listOf(g),
    )

    @Test fun `closing the group's last tab goes to the one before it, inside the group`() {
        assertEquals("c", state.copy(selectedId = "d").close("d").selectedId)
    }

    @Test fun `closing a middle tab of a group goes to its right neighbour in the group`() {
        assertEquals("d", state.copy(selectedId = "c").close("c").selectedId)
    }

    @Test fun `closing the only tab of a group leaves the group`() {
        val one = TabsState(tabs = listOf(BrowserTab("a"), BrowserTab("b", groupId = "g"), BrowserTab("e")), groups = listOf(g), selectedId = "b")
        assertEquals("e", one.close("b").selectedId)
    }

    @Test fun `ungrouped tabs keep the old rule`() {
        assertEquals("b", state.copy(selectedId = "a").close("a").selectedId)
        assertEquals("d", state.copy(selectedId = "e").close("e").selectedId)
    }

    @Test fun `sorting a group orders its tabs by site and leaves the others in place`() {
        val st = TabsState(tabs = listOf(
            BrowserTab("a", url = "https://z.com"), BrowserTab("b", url = "https://www.y.com", groupId = "g"),
            BrowserTab("x", url = "https://q.com"), BrowserTab("c", url = "https://b.com", groupId = "g"),
        ), groups = listOf(g))
        assertEquals(listOf("a", "c", "x", "b"), st.sortGroup("g").tabs.map { it.id })
    }
}

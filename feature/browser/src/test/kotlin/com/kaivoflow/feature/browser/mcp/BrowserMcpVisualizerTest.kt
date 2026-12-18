package com.kaivoflow.feature.browser.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BrowserMcpVisualizerTest {
    @Test
    fun `role and tag map to distinct Set-of-Marks colors`() {
        val btn = BrowserMcpVisualizer.colorFor("button", "", "")
        val input = BrowserMcpVisualizer.colorFor("input", "", "text")
        val link = BrowserMcpVisualizer.colorFor("a", "", "")
        val toggle = BrowserMcpVisualizer.colorFor("input", "", "checkbox")

        assertEquals(btn, BrowserMcpVisualizer.colorFor("div", "button", ""))
        assertEquals(input, BrowserMcpVisualizer.colorFor("textarea", "", ""))
        assertEquals(link, BrowserMcpVisualizer.colorFor("span", "link", ""))
        assertEquals(toggle, BrowserMcpVisualizer.colorFor("div", "switch", ""))

        assertNotEquals(btn, input)
        assertNotEquals(btn, link)
        assertNotEquals(input, toggle)
    }
}

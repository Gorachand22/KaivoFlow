package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageWatchTest {
    private val page = """
        <html><head><title>T</title><style>.a{}</style></head><body>
        <script>var now = 123;</script>
        <h1>Phone &amp; case</h1><p>Price: &#8377;999</p><div>In stock</div><!-- tracking -->
        </body></html>
    """.trimIndent()

    @Test fun `visible text drops scripts and markup`() {
        assertEquals("Phone & case\nPrice: ₹999\nIn stock", PageDiff.visibleText(page))
    }

    @Test fun `focus keeps the lines around the watched text`() {
        val text = (1..20).joinToString("\n") { "line $it" }
        assertEquals("line 7\nline 8\nline 9\nline 10\nline 11\nline 12\nline 13", PageDiff.focused(text, "line 10"))
        assertEquals("", PageDiff.focused(text, "missing"))
        assertEquals(text, PageDiff.focused(text, ""))
    }

    @Test fun `summary names what is new`() {
        assertEquals("", PageDiff.summary("a\nb", "a\nb"))
        assertEquals("Price: 899", PageDiff.summary("Phone\nPrice: 999", "Phone\nPrice: 899"))
        assertEquals("1 line removed", PageDiff.summary("a\nb", "a"))
        assertTrue(PageDiff.summary("", "x".repeat(400)).endsWith("…"))
    }
}

class MhtmlTest {
    @Test fun `reads the html part of a saved page`() {
        val raw = "From: <Saved by Blink>\r\nContent-Type: multipart/related;\r\n\ttype=\"text/html\";\r\n\tboundary=\"----MultipartBoundary--abc----\"\r\n\r\n" +
            "------MultipartBoundary--abc----\r\nContent-Type: text/html\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n" +
            "<html><body><h1>Caf=C3=A9 menu</h1><p>Espresso costs =\r\n150</p><script>x=3D1</script></body></html>\r\n" +
            "------MultipartBoundary--abc----\r\nContent-Type: image/png\r\nContent-Transfer-Encoding: base64\r\n\r\niVBORw0KGgo=\r\n------MultipartBoundary--abc------\r\n"
        val text = Mhtml.text(raw)
        assertEquals("Café menu\nEspresso costs 150", text)
        assertEquals("…menu\u0020Espresso cost…", Mhtml.snippet(text, "espresso", radius = 5))
        assertEquals(null, Mhtml.snippet(text, "tea"))
    }
}

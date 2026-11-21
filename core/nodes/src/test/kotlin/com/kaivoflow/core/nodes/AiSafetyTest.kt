package com.kaivoflow.core.nodes

import org.junit.Assert.*
import org.junit.Test

class AiSafetyTest {
    @Test fun jsonParserAcceptsValidJsonWithEscapesAndDecimals() {
        val parsed = JsonLite.parse("""{"v":-12.5e2,"text":"line\nnext","nested":[true,null,{"ok":false}]}""") as Map<*, *>
        assertEquals(-1250.0, parsed["v"])
        assertEquals("line\nnext", parsed["text"])
        assertEquals(listOf(true, null, mapOf("ok" to false)), parsed["nested"])
    }

    @Test fun validWhitespaceAndStringEscapesAreParsedCorrectly() {
        assertEquals(mapOf("x" to "line\nnext", "symbol" to "A"),
            JsonLite.parse("  \n{\"x\":\"line\\nnext\", \"symbol\":\"\\u0041\"}\t"))
        assertNull(JsonLite.parse("\"bad\ntext\""))
    }

    @Test fun parserRejectsIncompleteAndMalformedJson() {
        val bad = listOf("{\"a\":1", "[1,2", "\"unclosed", "{\"a\":}", "{\"a\":1,}",
            "[1,]", "{\"a\":1,\"a\":2}", "+1", "01", "1.", "1e999", "\"bad\\q\"", "{\"x\":true} garbage")
        bad.forEach { assertNull("Unexpected acceptance: $it", JsonLite.parse(it)) }
        assertNull(JsonLite.parse("[".repeat(70) + "0" + "]".repeat(70)))
    }
}

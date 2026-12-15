package com.kaivoflow.core.browser

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Times a full filter build from real list files (skipped unless KAIVO_LISTS points to a folder of them). */
class FilterBenchTest {
    @Test fun bench() {
        val dir = System.getenv("KAIVO_LISTS")?.let(::File)
        assumeTrue(dir != null && dir.isDirectory)
        val sources = listOf(AdBlocker.Source(AdBlocker.DEFAULT_RULES)) + dir!!.listFiles { f -> f.name.endsWith(".txt") }!!.sortedBy { it.name }.map { AdBlocker.Source(it.readText()) }
        repeat(3) {
            var t = System.nanoTime()
            sources.forEach { AdBlocker.Preprocessor.filter(it.text.lineSequence().map { l -> l.trim() }).count() }
            val prep = (System.nanoTime() - t) / 1_000_000
            t = System.nanoTime()
            val b = AdBlocker.buildSources(sources)
            val full = (System.nanoTime() - t) / 1_000_000
            t = System.nanoTime()
            AdBlocker.parse(sources.joinToString("\n") { it.text })
            val single = (System.nanoTime() - t) / 1_000_000
            println("BENCH preprocess=${prep}ms parallel=${full}ms single=${single}ms rules=${b.ruleCount}")
        }
    }
}

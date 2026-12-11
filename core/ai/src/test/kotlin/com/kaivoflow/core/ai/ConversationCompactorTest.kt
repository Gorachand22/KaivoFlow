package com.kaivoflow.core.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationCompactorTest {

    @Test
    fun `short history does not compact`() {
        val messages = listOf(
            ChatMessage.user("Create a flow"),
            ChatMessage.assistant("Here is the flow proposal.")
        )
        val result = ConversationCompactor.compact(messages, keepRecent = 6)
        assertEquals(2, result.size)
        assertEquals("Create a flow", result[0].text)
    }

    @Test
    fun `long history summarizes older turns and retains recent turns in structured format`() {
        val messages = (1..10).flatMap { i ->
            listOf(
                ChatMessage.user("User request $i: build step $i"),
                ChatMessage.assistant("Assistant response $i: built step $i")
            )
        } // 20 messages

        val result = ConversationCompactor.compact(messages, keepRecent = 6)

        // Result should have 1 context summary message + 6 recent messages = 7 messages
        assertEquals(7, result.size)
        val summary = result.first().text
        assertTrue(summary.startsWith(ConversationCompactor.HEADER))
        // every older request survives, not just the first line of the first one
        (1..7).forEach { assertTrue("request $it kept", summary.contains("Person asked: User request $it: build step $it")) }
        assertTrue(summary.contains("Assistant: Assistant response 7"))
        assertEquals("User request 8: build step 8", result[1].text)
        assertEquals("Assistant response 10: built step 10", result.last().text)
    }

    @Test
    fun `preserves earlier summaries across multiple compaction rounds`() {
        val earlierSummary = ChatMessage.user(
            """
            ## Previous Conversation Summary

            **Summary:** Initial requirement for Slack integration

            **Key Decisions:**
            - Proposed Slack webhook listener

            **Current State:** Initial workflow draft established

            **Next Steps:** Connect notification step
            """.trimIndent()
        )
        val newMessages = (1..8).flatMap { i ->
            listOf(
                ChatMessage.user("New question $i"),
                ChatMessage.assistant("New answer $i")
            )
        }

        val allMessages = listOf(earlierSummary) + newMessages
        val result = ConversationCompactor.compact(allMessages, keepRecent = 6)

        val summary = result.first().text
        assertTrue(summary.startsWith(ConversationCompactor.HEADER))
        assertTrue(summary.contains("Initial requirement for Slack integration"))
        assertTrue(summary.contains("New question"))
        assertEquals(7, result.size)
    }

    @Test
    fun `requests are kept before answers when space runs out`() {
        val messages = (1..30).flatMap { i -> listOf(ChatMessage.user("Request $i " + "r".repeat(100)), ChatMessage.assistant("Answer $i " + "a".repeat(250))) }
        val summary = ConversationCompactor.compact(messages, keepRecent = 4, maxSummaryChars = 4_000).first().text
        assertTrue(summary.length <= 4_000)
        assertTrue(summary.contains("Person asked: Request 1 ") && summary.contains("Person asked: Request 28 "))
        assertTrue(summary.contains("older assistant replies left out"))
    }

    @Test
    fun `window memory does not drop compacted summary message`() = runBlocking {
        val store = InMemoryStore()
        val memory = WindowMemory(store, maxMessages = 10)
        val messages = (1..10).flatMap { i ->
            listOf(
                ChatMessage.user("User $i"),
                ChatMessage.assistant("Assistant $i")
            )
        }
        val compacted = ConversationCompactor.compact(messages, keepRecent = 4)
        store.write("assistant", compacted)

        val loaded = memory.load("assistant")
        assertTrue(loaded.isNotEmpty())
        assertTrue(loaded.first().text.startsWith(ConversationCompactor.HEADER))
        assertEquals(5, loaded.size) // 1 summary + 4 recent
    }
}

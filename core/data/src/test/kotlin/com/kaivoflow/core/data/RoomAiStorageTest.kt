package com.kaivoflow.core.data

import com.kaivoflow.core.ai.knowledge.KnowledgeChunk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoomAiStorageTest {
    private class FakeKnowledge : KnowledgeDao {
        val rows = LinkedHashMap<Pair<String, String>, KnowledgeChunkEntity>()
        override suspend fun upsert(rows: List<KnowledgeChunkEntity>) { rows.forEach { this.rows[it.collection to it.id] = it } }
        override suspend fun chunks(collection: String) = rows.values.filter { it.collection == collection }
        override suspend fun deleteDoc(collection: String, docId: String): Int {
            val gone = rows.filterValues { it.collection == collection && it.docId == docId }.keys
            gone.forEach { rows.remove(it) }; return gone.size
        }
        override suspend fun deleteCollection(collection: String): Int {
            val gone = rows.filterValues { it.collection == collection }.keys
            gone.forEach { rows.remove(it) }; return gone.size
        }
        override suspend fun collections() = rows.values.groupBy { it.collection }.map { (c, l) -> KnowledgeCollectionRow(c, l.size, l.map { it.docId }.distinct().size) }
    }

    @Test fun `vectors and details survive the round trip and collections are kept apart`() = runBlocking {
        val store = RoomKnowledgeStore(FakeKnowledge())
        val v = floatArrayOf(0.25f, -1.5f, 3f)
        store.upsert(listOf(
            KnowledgeChunk("d#0", "a", "d", "Doc", "hello", mapOf("source" to "sms"), v, "emb", 1),
            KnowledgeChunk("d#0", "b", "d", "Doc", "other", emptyMap(), null, "", 2),
        ))
        val a = store.chunks("a").single()
        assertArrayEquals(v, a.embedding, 0f)
        assertEquals("sms", a.metadata["source"])
        assertNull(store.chunks("b").single().embedding)
        assertEquals(1, store.delete("a", "d"))
        assertEquals(listOf("b"), store.collections().map { it.name })
    }

    @Test fun `memory scopes are cleaned so any name is a valid scope`() {
        val storage = RoomAiStorage(AiDataTestMemory(), FakeKnowledge())
        // A ':' would be refused by RoomMemoryStore; the storage turns names into safe ids first.
        storage.memory("space_my chats: vip")
    }
}

/** Minimal [MemoryAccess] for construction checks. */
private class AiDataTestMemory : MemoryAccess {
    override suspend fun get(rowKey: String): AgentMemoryEntity? = null
    override suspend fun put(row: AgentMemoryEntity) {}
    override suspend fun touch(rowKey: String, at: Long) {}
    override suspend fun delete(rowKey: String) {}
    override suspend fun deleteScope(scope: String) {}
    override suspend fun deleteIdleBefore(before: Long): Int = 0
    override suspend fun scopeRows(scope: String): List<MemoryRowInfo> = emptyList()
    override suspend fun totalBytes(): Long = 0
    override suspend fun allRows(): List<MemoryRowInfo> = emptyList()
}

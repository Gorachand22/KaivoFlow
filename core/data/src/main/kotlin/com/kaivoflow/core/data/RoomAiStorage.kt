package com.kaivoflow.core.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.kaivoflow.core.ai.MemoryStore
import com.kaivoflow.core.ai.knowledge.AiStorage
import com.kaivoflow.core.ai.knowledge.CollectionInfo
import com.kaivoflow.core.ai.knowledge.KnowledgeChunk
import com.kaivoflow.core.ai.knowledge.KnowledgeStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * Schema 9. One passage of an on-phone knowledge base. [embedding] is little-endian float32, or null when the
 * knowledge base searches by words only. The primary key is (collection, id), so two knowledge bases may use the
 * same document ids.
 */
@Entity(
    tableName = "knowledge_chunks",
    primaryKeys = ["collection", "id"],
    indices = [Index("collection", "docId")],
)
data class KnowledgeChunkEntity(
    val collection: String,
    val id: String,
    val docId: String,
    val title: String,
    val text: String,
    val metadata: String,
    val embedding: ByteArray?,
    val embeddingModel: String,
    val createdAt: Long,
) {
    override fun equals(other: Any?): Boolean = other is KnowledgeChunkEntity && other.collection == collection && other.id == id
    override fun hashCode(): Int = 31 * collection.hashCode() + id.hashCode()
}

data class KnowledgeCollectionRow(val collection: String, val chunks: Int, val documents: Int)

@Dao
interface KnowledgeDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rows: List<KnowledgeChunkEntity>)

    @Query("SELECT * FROM knowledge_chunks WHERE collection = :collection ORDER BY createdAt, id LIMIT 20000")
    suspend fun chunks(collection: String): List<KnowledgeChunkEntity>

    @Query("DELETE FROM knowledge_chunks WHERE collection = :collection AND docId = :docId")
    suspend fun deleteDoc(collection: String, docId: String): Int

    @Query("DELETE FROM knowledge_chunks WHERE collection = :collection")
    suspend fun deleteCollection(collection: String): Int

    @Query("SELECT collection AS collection, COUNT(*) AS chunks, COUNT(DISTINCT docId) AS documents FROM knowledge_chunks GROUP BY collection ORDER BY collection")
    suspend fun collections(): List<KnowledgeCollectionRow>
}

class RoomKnowledgeStore(private val dao: KnowledgeDao) : KnowledgeStore {
    override suspend fun upsert(chunks: List<KnowledgeChunk>) {
        chunks.chunked(200).forEach { batch -> dao.upsert(batch.map { it.toEntity() }) }
    }

    override suspend fun chunks(collection: String): List<KnowledgeChunk> = dao.chunks(collection).map { it.toChunk() }

    override suspend fun delete(collection: String, docId: String?): Int =
        if (docId == null) dao.deleteCollection(collection) else dao.deleteDoc(collection, docId)

    override suspend fun collections(): List<CollectionInfo> = dao.collections().map { CollectionInfo(it.collection, it.chunks, it.documents) }

    companion object {
        fun encode(v: FloatArray?): ByteArray? = v?.let { arr ->
            ByteBuffer.allocate(arr.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> arr.forEach { b.putFloat(it) } }.array()
        }

        fun decode(b: ByteArray?): FloatArray? = b?.let { bytes ->
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            FloatArray(bytes.size / 4) { buf.getFloat() }
        }

        private fun KnowledgeChunk.toEntity() = KnowledgeChunkEntity(
            collection, id, docId, title, text,
            JsonObject(metadata.mapValues { JsonPrimitive(it.value) }).toString(),
            encode(embedding), embeddingModel, createdAt,
        )

        private fun KnowledgeChunkEntity.toChunk() = KnowledgeChunk(
            id, collection, docId, title, text,
            runCatching { Json.parseToJsonElement(metadata).jsonObject.mapValues { (it.value as? JsonPrimitive)?.contentOrNull.orEmpty() } }.getOrDefault(emptyMap()),
            decode(embedding), embeddingModel, createdAt,
        )
    }
}

/** The AI Steps' on-phone storage: memory in `agent_memory`, knowledge in `knowledge_chunks`. */
class RoomAiStorage(
    private val memoryAccess: MemoryAccess,
    knowledgeDao: KnowledgeDao,
    private val secrets: SecretValueSource = SecretValueSource.None,
) : AiStorage {
    private val stores = ConcurrentHashMap<String, MemoryStore>()
    override fun memory(scope: String): MemoryStore =
        stores.getOrPut(AiStorage.scopeOf(scope)) { RoomMemoryStore(AiStorage.scopeOf(scope), memoryAccess, secrets) }
    override val knowledge: KnowledgeStore = RoomKnowledgeStore(knowledgeDao)
}

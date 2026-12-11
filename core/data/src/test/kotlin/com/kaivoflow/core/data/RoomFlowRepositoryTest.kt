package com.kaivoflow.core.data

import com.kaivoflow.core.model.Flow
import kotlinx.coroutines.flow.Flow as FlowStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoomFlowRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fakeDao = object : FlowDao {
        val map = mutableMapOf<String, FlowEntity>()
        override fun observeAll(): FlowStream<List<FlowEntity>> = flowOf(map.values.toList())
        override fun observe(id: String): FlowStream<FlowEntity?> = flowOf(map[id])
        override suspend fun byId(id: String): FlowEntity? = map[id]
        override suspend fun all(): List<FlowEntity> = map.values.toList()
        override suspend fun upsert(entity: FlowEntity) { map[entity.id] = entity }
        override suspend fun delete(id: String) { map.remove(id) }
        override suspend fun updateLastRun(id: String, status: String, at: Long) {}
        override suspend fun setFavorite(id: String, favorite: Boolean) {}
        override suspend fun updateGroup(id: String, groupId: String?) {
            map[id]?.let { map[id] = it.copy(groupId = groupId) }
        }
        val cascaded = mutableListOf<String>()
        override suspend fun deleteRunsOf(id: String) { cascaded += "runs" }
        override suspend fun deleteStepDataOf(id: String) { cascaded += "step_executions" }
        override suspend fun deletePinsOf(id: String) { cascaded += "step_pins" }
        override suspend fun deleteVersionsOf(id: String) { cascaded += "flow_versions" }
        override suspend fun deleteLifecycleLogOf(id: String) { cascaded += "flow_lifecycle_log" }
        override suspend fun deleteRegistrationsOf(id: String) { cascaded += "trigger_registration" }
        override suspend fun deleteInboxOf(id: String) { cascaded += "spark_inbox" }
        override suspend fun deleteSchedulesOf(id: String) { cascaded += "schedule_state" }
        override suspend fun deleteExpectedRunsOf(id: String) { cascaded += "expected_run" }
        override suspend fun deleteExpectedDailyOf(id: String) { cascaded += "expected_run_daily" }
    }

    @Test
    fun `deleting a flow also deletes every row it owns`() = runBlocking {
        val repo = RoomFlowRepository(fakeDao, storageDir = tempFolder.root)
        repo.save(Flow(id = "gone", name = "Gone"))
        repo.delete("gone")
        assertTrue(fakeDao.map["gone"] == null)
        assertEquals(
            setOf("runs", "step_executions", "step_pins", "flow_versions", "flow_lifecycle_log", "trigger_registration",
                "spark_inbox", "schedule_state", "expected_run", "expected_run_daily"),
            fakeDao.cascaded.toSet(),
        )
    }

    @Test
    fun `save mirrors flow JSON to storageDir and delete removes it`() = runBlocking {
        val storage = tempFolder.root
        val repo = RoomFlowRepository(fakeDao, storageDir = storage)
        val flow = Flow(id = "test-123", name = "Test Flow")

        repo.save(flow)

        val file = storage.resolve("flows").resolve("test-123.json")
        assertTrue("Flow file should exist in internal storage mirror", file.exists())
        val content = file.readText()
        assertTrue(content.contains("test-123"))
        assertTrue(content.contains("Test Flow"))

        repo.delete("test-123")
        assertFalse("Flow file should be removed on delete", file.exists())
    }

    @Test
    fun `saving never changes the lifecycle and isActive mirrors the column`() = runBlocking {
        val repo = RoomFlowRepository(fakeDao)
        repo.save(Flow(id = "a", name = "A", isActive = true))
        // A new row is Draft whatever the Flow object says (imports and duplicates are always Draft).
        assertEquals("DRAFT", fakeDao.map["a"]!!.lifecycle)
        assertFalse(repo.flow("a")!!.isActive)
        // Once the state machine publishes, a later edit-and-save keeps it, and the mirror shows it.
        fakeDao.map["a"] = fakeDao.map["a"]!!.copy(lifecycle = "PUBLISHED", publishedRevision = 3)
        repo.save(repo.flow("a")!!.copy(name = "A2", isActive = false))
        assertEquals("PUBLISHED", fakeDao.map["a"]!!.lifecycle)
        assertEquals(3, fakeDao.map["a"]!!.publishedRevision)
        assertTrue(repo.flow("a")!!.isActive)
        val s = repo.observeSummaries().let { f -> f.first() }.single()
        assertEquals(com.kaivoflow.core.engine.LifecycleState.Published, s.lifecycle)
        assertTrue(s.isLive)
    }
}

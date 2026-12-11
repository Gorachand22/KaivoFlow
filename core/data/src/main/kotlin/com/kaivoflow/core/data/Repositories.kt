package com.kaivoflow.core.data

import com.kaivoflow.core.engine.CredentialProvider
import com.kaivoflow.core.engine.LifecycleSnapshot
import com.kaivoflow.core.engine.LifecycleState
import com.kaivoflow.core.engine.OAuth2TokenManager
import com.kaivoflow.core.engine.OAuth2TokenStore
import com.kaivoflow.core.model.CredentialItem
import com.kaivoflow.core.model.CredentialRef
import com.kaivoflow.core.model.CredentialRegistry
import com.kaivoflow.core.model.LocalHostRegistrar
import com.kaivoflow.core.model.DataTable
import com.kaivoflow.core.model.DataTableColumn
import com.kaivoflow.core.model.DataTableRow
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.RunRecord
import com.kaivoflow.core.model.RunStatus
import com.kaivoflow.core.model.WorkflowGroup
import com.kaivoflow.core.model.WorkflowVariable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow as FlowStream
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** Lightweight list row — the flows screen never needs the whole document. */
data class FlowSummary(
    val id: String,
    val name: String,
    val stepCount: Int,
    val updatedAt: Long,
    val isFavorite: Boolean,
    val lastRunStatus: String?,
    val lastRunAt: Long?,
    val groupId: String? = null,
    /** Publish lifecycle (spec 4.1). Replaces the Phase 1 `isActive` flag. */
    val lifecycle: LifecycleState = LifecycleState.Draft,
    val publishedRevision: Int? = null,
    val lifecycleSince: Long = 0L,
    val pausedUntil: Long? = null,
    val errorCode: String? = null,
    val nextRetryAt: Long? = null,
) {
    /** Published or Error: Sparks are armed and Runs can start. */
    val isLive: Boolean get() = lifecycle.isLive
}

interface FlowRepository {
    fun observeSummaries(): FlowStream<List<FlowSummary>>
    fun observeFlow(id: String): FlowStream<Flow?>
    suspend fun flow(id: String): Flow?
    suspend fun all(): List<Flow>
    suspend fun save(flow: Flow)
    suspend fun delete(id: String)
    suspend fun duplicate(id: String): Flow?
    suspend fun setFavorite(id: String, favorite: Boolean)
    suspend fun createEmpty(name: String = "New Flow", groupId: String? = null): Flow
    suspend fun recordRun(flowId: String, status: RunStatus, at: Long)
    suspend fun updateGroup(id: String, groupId: String?)
}

class RoomFlowRepository(
    private val flowDao: FlowDao,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val storageDir: java.io.File? = null,
) : FlowRepository {

    override fun observeSummaries(): FlowStream<List<FlowSummary>> =
        flowDao.observeAll().map { entities ->
            entities.map {
                FlowSummary(
                    id = it.id,
                    name = it.name,
                    stepCount = it.stepCount,
                    updatedAt = it.updatedAt,
                    isFavorite = it.isFavorite,
                    lastRunStatus = it.lastRunStatus,
                    lastRunAt = it.lastRunAt,
                    groupId = it.groupId,
                    lifecycle = LifecycleState.fromDb(it.lifecycle),
                    publishedRevision = it.publishedRevision,
                    lifecycleSince = it.lifecycleSince,
                    pausedUntil = it.pausedUntil,
                    errorCode = it.errorCode,
                    nextRetryAt = it.nextRetryAt,
                )
            }
        }

    override fun observeFlow(id: String): FlowStream<Flow?> =
        flowDao.observe(id).map { entity -> entity?.let(::decodeWithLifecycle) }

    /** `Flow.isActive` is a read-only mirror of the lifecycle column; the stored JSON value is never trusted. */
    private fun decodeWithLifecycle(e: FlowEntity): Flow? =
        JsonCodec.decodeFlow(e.flowJson)?.let { it.copy(isActive = LifecycleState.fromDb(e.lifecycle).isLive) }

    override suspend fun flow(id: String): Flow? = withContext(io) {
        flowDao.byId(id)?.let(::decodeWithLifecycle)
    }

    override suspend fun all(): List<Flow> = withContext(io) {
        flowDao.all().mapNotNull(::decodeWithLifecycle)
    }

    override suspend fun save(flow: Flow): Unit = withContext(io) {
        val now = System.currentTimeMillis()
        val stamped = if (flow.updatedAt == 0L) flow.copy(updatedAt = now, createdAt = if (flow.createdAt == 0L) now else flow.createdAt) else flow
        val existing = flowDao.byId(stamped.id)
        val json = JsonCodec.encodeFlow(stamped)
        flowDao.upsert(
            FlowEntity(
                id = stamped.id,
                name = stamped.name,
                flowJson = json,
                updatedAt = stamped.updatedAt,
                createdAt = stamped.createdAt,
                isFavorite = stamped.isFavorite,
                stepCount = stamped.steps.size,
                lastRunStatus = existing?.lastRunStatus,
                lastRunAt = existing?.lastRunAt,
                groupId = stamped.groupId,
            ).let { base ->
                // The upsert replaces the whole row, so the lifecycle columns are carried over untouched. Saving never
                // changes the lifecycle: only ActivationManager does, through the state machine (a new row is Draft).
                base.withLifecycle(existing?.lifecycleSnapshot() ?: LifecycleSnapshot())
            }
        )
        // Sovereign file mirror in app internal storage
        runCatching {
            storageDir?.let { root ->
                val dir = root.resolve("flows").apply { mkdirs() }
                dir.resolve("${stamped.id}.json").writeText(json)
            }
        }
        Unit
    }

    override suspend fun delete(id: String): Unit = withContext(io) {
        // The Flow and everything it owns (runs, step data, pins, versions, inbox, schedules, registrations) in one go.
        flowDao.deleteCascade(id)
        runCatching {
            storageDir?.resolve("flows")?.resolve("$id.json")?.delete()
        }
        Unit
    }

    override suspend fun duplicate(id: String): Flow? = withContext(io) {
        val original = flow(id) ?: return@withContext null
        val copy = original.copy(
            id = UUID.randomUUID().toString(),
            name = "${original.name} copy",
            updatedAt = System.currentTimeMillis(),
            createdAt = System.currentTimeMillis(),
            isFavorite = false,
        )
        save(copy)
        copy
    }

    override suspend fun setFavorite(id: String, favorite: Boolean) = withContext(io) {
        flowDao.setFavorite(id, favorite)
    }

    override suspend fun createEmpty(name: String, groupId: String?): Flow = withContext(io) {
        val now = System.currentTimeMillis()
        Flow(id = UUID.randomUUID().toString(), name = name, groupId = groupId, createdAt = now, updatedAt = now)
    }

    override suspend fun updateGroup(id: String, groupId: String?) = withContext(io) {
        flowDao.updateGroup(id, groupId)
    }

    override suspend fun recordRun(flowId: String, status: RunStatus, at: Long) = withContext(io) {
        flowDao.updateLastRun(flowId, status.name, at)
    }
}

interface RunRepository {
    fun observeRecent(limit: Int = 100): FlowStream<List<RunRecord>>
    fun observeForFlow(flowId: String, limit: Int = 50): FlowStream<List<RunRecord>>
    suspend fun save(run: RunRecord)

    /** One Run by id, or null (pruned, or a Flow that keeps no history). Used to close the record of a crashed Run. */
    suspend fun run(id: String): RunRecord?
    suspend fun clear()
    suspend fun pruneOlderThan(days: Int)
}

class RoomRunRepository(
    private val runDao: RunDao,
    /** When set, pruning or clearing Runs also deletes their stored Step data (it does not cascade from `runs`). */
    private val stepData: StepDataDao? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : RunRepository {

    override fun observeRecent(limit: Int): FlowStream<List<RunRecord>> =
        runDao.observeRecent(limit).map { list -> list.mapNotNull { JsonCodec.decodeRun(it.runJson) } }

    override fun observeForFlow(flowId: String, limit: Int): FlowStream<List<RunRecord>> =
        runDao.observeForFlow(flowId, limit).map { list -> list.mapNotNull { JsonCodec.decodeRun(it.runJson) } }

    override suspend fun run(id: String): RunRecord? = withContext(io) {
        runDao.byId(id)?.let { JsonCodec.decodeRun(it.runJson) }
    }

    override suspend fun save(run: RunRecord) = withContext(io) {
        runDao.upsert(
            RunEntity(
                id = run.id,
                flowId = run.flowId,
                flowName = run.flowName,
                status = run.status.name,
                startedAt = run.startedAt,
                finishedAt = run.finishedAt,
                trigger = run.trigger,
                error = run.error,
                itemsOut = run.itemsOut,
                runJson = JsonCodec.encodeRun(run),
            )
        )
    }

    override suspend fun clear() = withContext(io) {
        stepData?.deleteAll()
        runDao.clear()
    }

    override suspend fun pruneOlderThan(days: Int) = withContext(io) {
        val before = System.currentTimeMillis() - days * 86_400_000L
        // Step data first: it finds its Runs through the `runs` rows that are deleted next.
        stepData?.deleteForRunsOlderThan(before)
        runDao.deleteOlderThan(before)
    }
}

/** Credentials: encrypted at rest, exposed to the engine only through [CredentialProvider]. */
interface CredentialRepository : CredentialProvider {
    fun observeRefs(): FlowStream<List<CredentialRef>>
    fun observeCredentials(): FlowStream<List<CredentialItem>>
    suspend fun getFields(id: String): Map<String, String>?
    suspend fun save(id: String?, type: String, label: String, fields: Map<String, String>): String
    suspend fun delete(id: String)
}

class EncryptedCredentialRepository(
    private val credentialDao: CredentialDao,
    private val cryptoBox: SecretCipher = CryptoBox(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val tokenManager: OAuth2TokenManager? = null,
    /** Runs the one-time vault clean-ups once, in the background, after construction. Null in tests that do not want them. */
    private val migrations: CredentialMigrations? = null,
    private val secrets: SecretValueSource = SecretValueSource.None,
    private val writeLock: Mutex = Mutex(),
    /** Saving an Ollama credential allows its (local) host through the network guard. */
    private val localHosts: LocalHostRegistrar = LocalHostRegistrar.None,
    private val clock: () -> Long = System::currentTimeMillis,
) : CredentialRepository {

    override suspend fun resolve(ref: String): Map<String, String> = withContext(io) {
        val entity = credentialDao.byId(ref) ?: throw IllegalStateException("That credential was deleted. Pick another one.")
        val fields = decrypt(entity.cipherText)
        tokenManager?.refreshIfNeeded(ref, entity.type, fields) ?: fields
    }

    private fun decrypt(cipherText: String): Map<String, String> =
        VaultCodec.decode(cryptoBox, cipherText)
            ?: throw IllegalStateException("This credential could not be unlocked on this device. Please re-enter it.")

    init {
        CoroutineScope(io).launch {
            // Not a delete on every start any more (DB-18): the steps are flagged and idempotent.
            if (migrations != null) runCatching { migrations.runAll() }
            // Ollama credentials saved before the network guard existed keep working.
            runCatching { credentialDao.all().filter { CredentialRegistry.canonicalType(it.type) == "ollamaApi" }.forEach { registerLocalHost(it.type, decryptOrNull(it.cipherText)) } }
        }
    }

    private fun decryptOrNull(cipherText: String) = VaultCodec.decode(cryptoBox, cipherText)

    private fun registerLocalHost(type: String, fields: Map<String, String>?) {
        if (CredentialRegistry.canonicalType(type) != "ollamaApi") return
        fields?.get("baseUrl")?.takeIf { it.isNotBlank() }?.let { runCatching { localHosts.allowLocalHostFor(it) } }
    }

    /** Rows the person made. Internal rows (the assistant pointer) never leave the repository through a list. */
    private fun visible(rows: List<CredentialEntity>) =
        rows.filter { !CredentialRegistry.isInternal(it.id, it.type) && it.type != CredentialRegistry.LEGACY_GOOGLE_SHEETS_TYPE }

    override suspend fun list(): List<CredentialRef> = withContext(io) {
        visible(credentialDao.all()).map { CredentialRef(it.id, it.type, it.label) }
    }

    override fun observeRefs(): FlowStream<List<CredentialRef>> =
        credentialDao.observeAll().map { list ->
            visible(list).map { CredentialRef(it.id, it.type, it.label) }
        }

    override fun observeCredentials(): FlowStream<List<CredentialItem>> =
        credentialDao.observeAll().map { list ->
            visible(list).map { entity ->
                CredentialItem(
                    id = entity.id,
                    type = entity.type,
                    name = entity.label,
                    createdAt = entity.createdAt,
                    updatedAt = entity.createdAt,
                    usedInFlowCount = 0,
                )
            }
        }.flowOn(io)

    override suspend fun getFields(id: String): Map<String, String>? = withContext(io) {
        val entity = credentialDao.byId(id) ?: return@withContext null
        runCatching { decrypt(entity.cipherText) }.getOrNull()
    }

    override suspend fun save(id: String?, type: String, label: String, fields: Map<String, String>): String =
        withContext(io) {
            writeLock.withLock {
                val credentialId = id ?: UUID.randomUUID().toString()
                // One spelling per type: `openai` and `claude` from the assistant become openAiApi and anthropicApi.
                val type = if (CredentialRegistry.isInternal(credentialId, type)) type else CredentialRegistry.canonicalType(type) ?: type
                val cipherText = VaultCodec.encode(cryptoBox, fields)
                    ?: throw IllegalStateException("This device's secure storage refused to encrypt the credential.")
                val created = credentialDao.byId(credentialId)?.createdAt ?: clock()
                credentialDao.upsert(
                    CredentialEntity(id = credentialId, type = type, label = label, cipherText = cipherText, createdAt = created)
                )
                secrets.invalidate()
                registerLocalHost(type, fields)
                credentialId
            }
        }

    override suspend fun delete(id: String) = withContext(io) {
        writeLock.withLock {
            credentialDao.delete(id)
            secrets.invalidate()
        }
    }
}

/**
 * Sovereign Data Tables Repository.
 * Provides durable, typed tabular data storage directly on the phone.
 */
interface DataTableRepository {
    fun observeTables(): FlowStream<List<DataTable>>
    suspend fun tableById(id: String): DataTable?
    suspend fun createTable(name: String, description: String = "", columns: List<DataTableColumn>): String
    suspend fun deleteTable(id: String)

    fun observeRows(tableId: String): FlowStream<List<DataTableRow>>
    suspend fun rowsForTable(tableId: String): List<DataTableRow>
    suspend fun insertRow(tableId: String, data: Map<String, Any?>): String
    suspend fun deleteRow(rowId: String)
}

class RoomDataTableRepository(
    private val dataTableDao: DataTableDao,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DataTableRepository {

    override fun observeTables(): FlowStream<List<DataTable>> =
        dataTableDao.observeAll().map { list ->
            list.map { entity ->
                val columns = parseColumns(entity.columnsJson)
                val count = dataTableDao.rowCount(entity.id)
                DataTable(
                    id = entity.id,
                    name = entity.name,
                    description = entity.description,
                    columns = columns,
                    rowCount = count,
                    createdAt = entity.createdAt,
                    updatedAt = entity.updatedAt,
                )
            }
        }.flowOn(io)

    override suspend fun tableById(id: String): DataTable? = withContext(io) {
        val entity = dataTableDao.byId(id) ?: return@withContext null
        val columns = parseColumns(entity.columnsJson)
        val count = dataTableDao.rowCount(id)
        DataTable(
            id = entity.id,
            name = entity.name,
            description = entity.description,
            columns = columns,
            rowCount = count,
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt,
        )
    }

    override suspend fun createTable(name: String, description: String, columns: List<DataTableColumn>): String =
        withContext(io) {
            val id = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val columnsJson = serializeColumns(columns)
            dataTableDao.upsertTable(
                DataTableEntity(
                    id = id,
                    name = name.trim(),
                    description = description.trim(),
                    columnsJson = columnsJson,
                    createdAt = now,
                    updatedAt = now,
                )
            )
            id
        }

    override suspend fun deleteTable(id: String): Unit = withContext(io) {
        dataTableDao.deleteRowsForTable(id)
        dataTableDao.deleteTable(id)
    }

    override fun observeRows(tableId: String): FlowStream<List<DataTableRow>> =
        dataTableDao.observeRows(tableId).map { list ->
            list.map { entity ->
                DataTableRow(
                    id = entity.id,
                    tableId = entity.tableId,
                    data = parseRowData(entity.dataJson),
                    createdAt = entity.createdAt,
                    updatedAt = entity.updatedAt,
                )
            }
        }.flowOn(io)

    override suspend fun rowsForTable(tableId: String): List<DataTableRow> = withContext(io) {
        dataTableDao.rowsForTable(tableId).map { entity ->
            DataTableRow(
                id = entity.id,
                tableId = entity.tableId,
                data = parseRowData(entity.dataJson),
                createdAt = entity.createdAt,
                updatedAt = entity.updatedAt,
            )
        }
    }

    override suspend fun insertRow(tableId: String, data: Map<String, Any?>): String = withContext(io) {
        val rowId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val dataJson = JsonCodec.toJson(data)?.toString() ?: "{}"
        dataTableDao.upsertRow(
            DataTableRowEntity(
                id = rowId,
                tableId = tableId,
                dataJson = dataJson,
                createdAt = now,
                updatedAt = now,
            )
        )
        val table = dataTableDao.byId(tableId)
        if (table != null) {
            dataTableDao.upsertTable(table.copy(updatedAt = now))
        }
        rowId
    }

    override suspend fun deleteRow(rowId: String): Unit = withContext(io) {
        dataTableDao.deleteRow(rowId)
    }

    private fun serializeColumns(columns: List<DataTableColumn>): String {
        val list = columns.map { mapOf("id" to it.id, "name" to it.name, "type" to it.type) }
        return JsonCodec.toJson(list)?.toString() ?: "[]"
    }

    private fun parseColumns(json: String): List<DataTableColumn> {
        val element = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) }.getOrNull() ?: return emptyList()
        val list = JsonCodec.fromJson(element) as? List<*> ?: return emptyList()
        return list.mapNotNull { item ->
            val map = item as? Map<*, *> ?: return@mapNotNull null
            DataTableColumn(
                id = map["id"]?.toString() ?: UUID.randomUUID().toString(),
                name = map["name"]?.toString() ?: "",
                type = map["type"]?.toString() ?: "string",
            )
        }
    }

    private fun parseRowData(json: String): Map<String, Any?> {
        val element = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) }.getOrNull() ?: return emptyMap()
        return (JsonCodec.fromJsonMap(element) as? Map<String, Any?>) ?: emptyMap()
    }
}

/**
 * Encrypted persistence for refreshed OAuth2 tokens.
 *
 * This writes the credential row directly (never through [CredentialRepository.resolve]) so a
 * refresh cannot recurse into itself. The access token, refresh token and client secret are all
 * inside the same Keystore-encrypted blob as before.
 */
class RoomOAuth2TokenStore(
    private val credentialDao: CredentialDao,
    private val cryptoBox: SecretCipher = CryptoBox(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val secrets: SecretValueSource = SecretValueSource.None,
    /** The same lock the credential repository uses, so a refresh and a user Save cannot interleave their read-modify-write. */
    private val writeLock: Mutex = Mutex(),
) : OAuth2TokenStore {

    override suspend fun load(credentialId: String): Map<String, String> = withContext(io) {
        val entity = credentialDao.byId(credentialId) ?: return@withContext emptyMap()
        val json = cryptoBox.decrypt(entity.cipherText) ?: return@withContext emptyMap()
        val map = JsonCodec.fromJsonMap(kotlinx.serialization.json.Json.parseToJsonElement(json)) ?: emptyMap()
        map.mapValues { it.value?.toString().orEmpty() }
    }

    override suspend fun save(credentialId: String, fields: Map<String, String>) = withContext(io) {
        writeLock.withLock {
            val payload = JsonCodec.toJson(fields)?.toString() ?: "{}"
            val cipherText = cryptoBox.encrypt(payload)
                ?: throw IllegalStateException("This device's secure storage refused to encrypt the refreshed token.")
            val existing = credentialDao.byId(credentialId)
            credentialDao.upsert(
                CredentialEntity(
                    id = credentialId,
                    type = existing?.type ?: "oauth2",
                    label = existing?.label ?: "Connected account",
                    cipherText = cipherText,
                    createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                )
            )
            secrets.invalidate()
        }
    }
}

interface WorkflowGroupRepository {
    fun observeAll(): FlowStream<List<WorkflowGroup>>
    suspend fun save(group: WorkflowGroup)
    suspend fun delete(id: String)
}

class RoomWorkflowGroupRepository(
    private val dao: WorkflowGroupDao,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : WorkflowGroupRepository {
    override fun observeAll(): FlowStream<List<WorkflowGroup>> =
        dao.observeAll().map { entities ->
            entities.map {
                WorkflowGroup(
                    id = it.id,
                    name = it.name,
                    description = it.description,
                    color = it.color,
                    createdAt = it.createdAt,
                    updatedAt = it.updatedAt,
                )
            }
        }

    override suspend fun save(group: WorkflowGroup): Unit = withContext(io) {
        dao.upsert(
            WorkflowGroupEntity(
                id = group.id,
                name = group.name,
                description = group.description,
                color = group.color,
                createdAt = group.createdAt,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    override suspend fun delete(id: String): Unit = withContext(io) {
        dao.deleteCascade(id)
    }
}

interface WorkflowVariableRepository {
    fun observeAll(): FlowStream<List<WorkflowVariable>>
    fun observeForGroup(groupId: String): FlowStream<List<WorkflowVariable>>
    suspend fun save(variable: WorkflowVariable)
    suspend fun delete(id: String)
    suspend fun resolveVariables(groupId: String?): Map<String, String>
}

class RoomWorkflowVariableRepository(
    private val dao: WorkflowVariableDao,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : WorkflowVariableRepository {
    override fun observeAll(): FlowStream<List<WorkflowVariable>> =
        dao.observeAll().map { entities ->
            entities.map {
                WorkflowVariable(
                    id = it.id,
                    groupId = it.groupId,
                    key = it.key,
                    value = it.value,
                    createdAt = it.createdAt,
                    updatedAt = it.updatedAt,
                )
            }
        }

    override fun observeForGroup(groupId: String): FlowStream<List<WorkflowVariable>> =
        dao.observeForGroup(groupId).map { entities ->
            entities.map {
                WorkflowVariable(
                    id = it.id,
                    groupId = it.groupId,
                    key = it.key,
                    value = it.value,
                    createdAt = it.createdAt,
                    updatedAt = it.updatedAt,
                )
            }
        }

    override suspend fun save(variable: WorkflowVariable): Unit = withContext(io) {
        dao.upsert(
            WorkflowVariableEntity(
                id = variable.id,
                groupId = variable.groupId,
                key = variable.key,
                value = variable.value,
                createdAt = variable.createdAt,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    override suspend fun delete(id: String): Unit = withContext(io) {
        dao.delete(id)
    }

    override suspend fun resolveVariables(groupId: String?): Map<String, String> = withContext(io) {
        val result = mutableMapOf<String, String>()
        val all = if (groupId != null) dao.forGroup(groupId) else dao.all()
        all.filter { it.groupId == null }.forEach { result[it.key] = it.value }
        if (groupId != null) {
            all.filter { it.groupId == groupId }.forEach { result[it.key] = it.value }
        }
        result
    }
}

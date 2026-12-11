package com.kaivoflow.core.rpa.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64
import java.util.UUID

/**
 * Sharing a flow as a file: its steps, subflows, variables, UI elements (with their selectors), triggers and the
 * images its image steps look for (carried inside the file), in one JSON envelope. Pictures of UI elements stay
 * behind: they only help people recognise an element and are taken again when it's repaired. An imported flow
 * gets a new id, keeps its name with "(imported)", and starts with its triggers off, so nothing runs by itself
 * until the person turns it on.
 */
object FlowExchange {
    const val KIND = "kaivoflow-rpa-flow"
    const val VERSION = 1
    const val EXTENSION = "kfrpa"

    @Serializable
    private data class Envelope(val kind: String, val version: Int, val flow: RpaFlow, val images: Map<String, String> = emptyMap())

    /** A flow read from a file, and the image files to write before it's added (image id → bytes). */
    class Imported(val flow: RpaFlow, val imageFiles: Map<String, ByteArray>)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; prettyPrint = true }

    /** The flow as a file's text; [read] gives an image file's bytes (null when it's missing). */
    fun export(flow: RpaFlow, read: (path: String) -> ByteArray?): String {
        val images = flow.images.mapNotNull { img -> read(img.file)?.let { img.id to Base64.getEncoder().encodeToString(it) } }.toMap()
        val portable = flow.copy(uiElements = flow.uiElements.map { it.copy(image = "") }, images = flow.images.filter { it.id in images }.map { it.copy(file = "") })
        return json.encodeToString(Envelope.serializer(), Envelope(KIND, VERSION, portable, images))
    }

    /**
     * The flow in [text], ready to add as a new flow; [imagePath] says where each image will be written. Fails with
     * a message for people when the file isn't a flow.
     */
    fun import(text: String, imagePath: (flowId: String, imageId: String) -> String, now: Long = System.currentTimeMillis(), newId: () -> String = { UUID.randomUUID().toString() }): Result<Imported> = runCatching {
        val env = runCatching { json.decodeFromString(Envelope.serializer(), text) }.getOrNull()
        require(env != null && env.kind == KIND) { "This file isn't a KaivoFlow RPA flow." }
        require(env.version <= VERSION) { "This flow was made with a newer KaivoFlow. Update the app to open it." }
        val id = newId()
        val f = ActionIds.migrate(env.flow)
        val files = env.images.mapNotNull { (imgId, b64) -> runCatching { imgId to Base64.getDecoder().decode(b64) }.getOrNull() }.toMap()
        val flow = f.copy(
            id = id,
            name = (f.name.ifBlank { "Flow" } + " (imported)").take(80),
            createdAt = now, updatedAt = now,
            triggers = f.triggers.map { it.copy(enabled = false) },
            images = f.images.filter { it.id in files }.map { it.copy(file = imagePath(id, it.id)) },
        )
        Imported(flow, files)
    }
}

package com.kaivoflow.feature.rpa

import androidx.lifecycle.ViewModel
import com.kaivoflow.core.rpa.catalog.RpaCatalog
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.feature.rpa.data.RpaFlowStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import com.kaivoflow.feature.rpa.device.AndroidDevicePort
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class RpaHomeViewModel @Inject constructor(
    private val store: RpaFlowStore,
    private val device: AndroidDevicePort,
    private val prefs: com.kaivoflow.feature.rpa.data.RpaPrefs,
) : ViewModel() {
    val flows: StateFlow<List<RpaFlow>> = store.flows
    val settings: StateFlow<com.kaivoflow.feature.rpa.data.RpaSettings> = prefs.settings

    /** One permission or phone setting the studio uses: whether it's on, and what it's for. */
    data class Access(val key: String, val title: String, val why: String, val on: Boolean, val required: Boolean)

    private val _access = MutableStateFlow(readAccess())
    val access: StateFlow<List<Access>> = _access.asStateFlow()

    /** Read again when the person comes back from the phone's settings. */
    fun refreshAccess() { _access.value = readAccess() }

    private fun readAccess() = listOf(
        Access("screen", "Use other apps", "Record, read and tap in other apps (accessibility service)", device.screenAccessOn(), required = true),
        Access("notifications", "Read notifications", "Triggers and steps that react to notifications", device.notificationAccessOn(), required = false),
        Access("usage", "See the app in front", "Wait for an app, If app is open", device.hasUsageAccess(), required = false),
        Access("files", "All files", "Use Download, Documents and other folders", device.hasAllFilesAccess(), required = false),
        Access("settings", "Change system settings", "Brightness, screen timeout and similar steps", device.canModifySettings(), required = false),
        Access("sms", "Receive SMS", "Start a flow when a text message arrives", device.smsAllowed(), required = false),
        Access("alarms", "Exact schedules", "Scheduled flows start at the exact minute", device.exactAlarmsAllowed(), required = false),
        Access("battery", "No battery limits", "Triggers keep working when the phone is idle", device.batteryUnrestricted(), required = false),
    )

    /** Opens the phone's page for [key]: the person switches it there (KaivoFlow never does it for them). */
    fun openAccess(key: String) = when (key) {
        "screen" -> device.openAccessibilitySettings()
        "notifications" -> device.openNotificationAccessSettings()
        "usage" -> device.openUsageAccessSettings()
        "files" -> device.openAllFilesSettings()
        "settings" -> device.openModifySettings()
        "sms" -> device.openAppPermissions()
        "alarms" -> device.openExactAlarmSettings()
        else -> device.openBatterySettings()
    }

    fun updateSettings(change: (com.kaivoflow.feature.rpa.data.RpaSettings) -> com.kaivoflow.feature.rpa.data.RpaSettings) = prefs.update(change)

    fun create(): String = store.create(runDelayMs = prefs.current.newFlowDelayMs).id

    /**
     * Writes the flow to a share-ready file (in the cache, shared through the studio's own file provider) and gives
     * a share intent for it, or null when it can't be written.
     */
    fun exportIntent(flowId: String): android.content.Intent? {
        val f = store.get(flowId) ?: return null
        val ctx = device.context
        return runCatching {
            val dir = java.io.File(ctx.cacheDir, "rpa-export").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val safe = f.name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifBlank { "flow" }.take(60)
            val file = java.io.File(dir, "$safe.${com.kaivoflow.core.rpa.model.FlowExchange.EXTENSION}")
            file.writeText(com.kaivoflow.core.rpa.model.FlowExchange.export(f) { path -> runCatching { java.io.File(path).readBytes() }.getOrNull() })
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".rpa.files", file)
            android.content.Intent.createChooser(
                android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/json").putExtra(android.content.Intent.EXTRA_STREAM, uri)
                    .putExtra(android.content.Intent.EXTRA_SUBJECT, "${f.name} (KaivoFlow RPA flow)").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION),
                "Share flow",
            )
        }.getOrNull()
    }

    /** Adds the flow in a file the person picked; gives its name, or the reason it couldn't. */
    fun import(uri: android.net.Uri): Result<String> = runCatching {
        val ctx = device.context
        val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: error("The file couldn't be read.")
        require(text.length < 20_000_000) { "This file is too big to be a flow." }
        val r = com.kaivoflow.core.rpa.model.FlowExchange.import(text, imagePath = { f, i -> java.io.File(device.appFolder(), "rpa/images/$f/$i.png").path }).getOrThrow()
        r.imageFiles.forEach { (id, bytes) -> r.flow.image(id)?.file?.let { java.io.File(it).apply { parentFile?.mkdirs() }.writeBytes(bytes) } }
        store.save(r.flow, immediate = true)
        r.flow.name
    }

    /** The flow's schedule (its first "On a schedule" trigger), or null. */
    fun scheduleOf(f: RpaFlow): com.kaivoflow.core.rpa.trigger.RpaTrigger? = f.triggers.firstOrNull { it.kind == com.kaivoflow.core.rpa.trigger.TriggerKinds.SCHEDULE }

    /** Sets the flow's schedule to [params] (Repeat, Time, Days, Minutes), or removes it when null. */
    fun setSchedule(flowId: String, params: Map<String, String>?) {
        val f = store.get(flowId) ?: return
        val old = scheduleOf(f)
        val rest = f.triggers.filterNot { it.id == old?.id }
        val triggers = if (params == null) rest else rest + com.kaivoflow.core.rpa.trigger.RpaTrigger(
            id = old?.id ?: ("t" + java.util.UUID.randomUUID().toString().take(8)),
            kind = com.kaivoflow.core.rpa.trigger.TriggerKinds.SCHEDULE,
            // "Every N minutes" counts from now, so re-arming never pushes it back.
            params = params + ("Anchor" to System.currentTimeMillis().toString()),
        )
        store.save(f.copy(triggers = triggers))
    }
    fun duplicate(id: String) { store.duplicate(id) }
    fun delete(id: String) = store.delete(id)
    val deleted: StateFlow<List<com.kaivoflow.feature.rpa.data.RpaFlowStore.Deleted>> = store.deleted
    fun restore(id: String) = store.restore(id)
    fun purge(id: String) = store.purge(id)
    fun rename(id: String, name: String) { store.get(id)?.let { store.save(it.copy(name = name.take(80))) } }
}
internal fun RpaCatalog.specOf(step: RpaStep) = spec(step.action)

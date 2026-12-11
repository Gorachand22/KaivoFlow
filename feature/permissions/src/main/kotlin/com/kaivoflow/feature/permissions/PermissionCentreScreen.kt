package com.kaivoflow.feature.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.kaivoflow.core.design.BadgeKind
import com.kaivoflow.core.design.GhostButton
import com.kaivoflow.core.design.KaivoShapes
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.design.SectionHeader
import com.kaivoflow.core.design.StatusBadge

/**
 * A permission KaivoFlow can ask for, plus the honest reason.
 *
 * Pillar 4 requires that every sensitive permission be (a) optional, (b) explained in-app before the
 * system dialog, and (c) useless on its own. Nothing here is requested at first launch — the user
 * only meets these when a Flow they built needs one.
 */
enum class KaivoPermission(
    val key: String,
    val title: String,
    val promise: String,
    val whyNow: String,
    val isSensitive: Boolean,
    val manifestPermission: String?,
    /** Shown as the group heading in Settings. */
    val group: String = "Phone",
    /** Further runtime permissions asked together with [manifestPermission]. */
    val alsoAsks: List<String> = emptyList(),
) {
    Notifications(
        key = "notifications",
        title = "Show notifications",
        promise = "So KaivoFlow can tell you when a Run finishes or fails, and so your Flows can post notifications.",
        whyNow = "Without this, Flows still run; you just won't see the result banner.",
        isSensitive = false,
        manifestPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null,
        group = "Alerts",
    ),
    NotificationAccess(
        key = "notification_access",
        title = "Read notifications",
        promise = "Only the apps you name in a Notification trigger are looked at, and only while that Flow is switched on.",
        whyNow = "Needed for triggers like \"when my bank app notifies me, log it\".",
        isSensitive = true,
        manifestPermission = null, // granted through Settings, not a runtime dialog
        group = "Alerts",
    ),
    Sms(
        key = "sms",
        title = "Read and send SMS",
        promise = "KaivoFlow reads an incoming SMS only when an SMS trigger is on, and sends SMS only when a Step you wrote does.",
        whyNow = "Needed for triggers like \"when a bank message arrives, extract the amount\".",
        isSensitive = true,
        manifestPermission = Manifest.permission.RECEIVE_SMS,
        group = "Messages",
        alsoAsks = listOf(Manifest.permission.SEND_SMS),
    ),
    Location(
        key = "location",
        title = "Location",
        promise = "Read only when a Location Step or a place trigger in one of your Flows runs. Never collected in the background for us.",
        whyNow = "Needed for \"when I reach home\" or \"only if I am at the office\".",
        isSensitive = true,
        manifestPermission = Manifest.permission.ACCESS_FINE_LOCATION,
        group = "Place",
        alsoAsks = listOf(Manifest.permission.ACCESS_COARSE_LOCATION),
    ),
    BackgroundLocation(
        key = "background_location",
        title = "Location while the app is closed",
        promise = "Lets a place trigger fire when KaivoFlow is not open. Android asks for this one on its own screen.",
        whyNow = "Only needed for place triggers that must work 24/7.",
        isSensitive = true,
        manifestPermission = if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACCESS_BACKGROUND_LOCATION else null,
        group = "Place",
    ),
    Contacts(
        key = "contacts",
        title = "Contacts",
        promise = "A Contact Step looks up a name or number you give it. Your contact list is never copied or uploaded.",
        whyNow = "Needed for Steps like \"find Mom's number\".",
        isSensitive = true,
        manifestPermission = Manifest.permission.READ_CONTACTS,
        group = "Personal data",
    ),
    Calendar(
        key = "calendar",
        title = "Calendar",
        promise = "A Calendar Step adds the event you configured. Nothing else in your calendar is touched.",
        whyNow = "Needed for Steps like \"add a reminder event\".",
        isSensitive = true,
        manifestPermission = Manifest.permission.WRITE_CALENDAR,
        group = "Personal data",
    ),
    Camera(
        key = "camera",
        title = "Camera and torch",
        promise = "Used only to switch the torch on or off when a Torch Step runs. No photo or video is taken.",
        whyNow = "Needed for Steps like \"flash the torch when a call comes\".",
        isSensitive = false,
        manifestPermission = Manifest.permission.CAMERA,
        group = "Device",
    ),
    Bluetooth(
        key = "bluetooth",
        title = "Nearby devices (Bluetooth)",
        promise = "Lets a Bluetooth trigger see when your headphones or car connect. No device data leaves the phone.",
        whyNow = "Needed for triggers like \"when my car connects, start navigation\".",
        isSensitive = false,
        manifestPermission = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else null,
        group = "Device",
    ),
    PhoneState(
        key = "phone_state",
        title = "Phone calls",
        promise = "Lets a Phone call trigger know when a call rings, is answered, missed or ends, and who called. Calls are never recorded.",
        whyNow = "Needed for triggers like \"when I miss a call from Mom, send her an SMS\".",
        isSensitive = true,
        manifestPermission = Manifest.permission.READ_PHONE_STATE,
        group = "Messages",
        alsoAsks = listOf(Manifest.permission.READ_CALL_LOG),
    ),
    ActivityRecognition(
        key = "activity_recognition",
        title = "Physical activity",
        promise = "Lets a Flow know if you are walking, driving or still. Used only by steps that ask for it.",
        whyNow = "Needed for ideas like \"when I start driving, turn on Do not disturb\".",
        isSensitive = false,
        manifestPermission = if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACTIVITY_RECOGNITION else null,
        group = "Device",
    ),
    UsageAccess(
        key = "usage_access",
        title = "See which app is open",
        promise = "Lets an App opened trigger see the app on screen and lets App usage report screen time. Nothing is sent anywhere.",
        whyNow = "Needed for triggers like \"when I open Instagram after 11 pm, remind me to sleep\".",
        isSensitive = true,
        manifestPermission = null, // granted on Android's Usage access screen
        group = "Device",
    ),
    ModifySettings(
        key = "write_settings",
        title = "Change system settings",
        promise = "Lets a Display step set brightness, screen timeout and auto-rotate. No other setting is changed.",
        whyNow = "Needed for Steps like \"at night, dim the screen\".",
        isSensitive = false,
        manifestPermission = null, // granted on Android's Modify system settings screen
        group = "Device",
    ),
    DndAccess(
        key = "dnd_access",
        title = "Do not disturb control",
        promise = "Lets a Flow turn Do not disturb on or off and switch silent mode. KaivoFlow never reads your notifications for this.",
        whyNow = "Needed for Steps like \"in a meeting, go silent\".",
        isSensitive = false,
        manifestPermission = null, // granted on Android's Do not disturb access screen
        group = "Device",
    ),
    ExactAlarms(
        key = "exact_alarms",
        title = "Run at an exact time",
        promise = "Scheduled Flows fire on the minute instead of within a window.",
        whyNow = "Without this, an 8:00 reminder might arrive at 8:15.",
        isSensitive = false,
        manifestPermission = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.SCHEDULE_EXACT_ALARM else null,
        group = "Reliability",
    ),
    IgnoreBatteryOptimizations(
        key = "battery",
        title = "Run without battery limits",
        promise = "Stops Android from pausing KaivoFlow, so 24/7 Flows keep working. It does not drain the battery by itself.",
        whyNow = "Recommended if you use schedules, webhooks or phone triggers.",
        isSensitive = false,
        manifestPermission = null,
        group = "Reliability",
    ),
    ;

    /** Every runtime permission this item asks for in one dialog. */
    val runtimePermissions: List<String> get() = listOfNotNull(manifestPermission) + alsoAsks
}

/** Runtime state of one permission, as the UI needs to show it. */
data class PermissionStatus(
    val permission: KaivoPermission,
    val granted: Boolean,
)

fun Context.statusOf(permission: KaivoPermission): PermissionStatus {
    val granted = when (permission) {
        KaivoPermission.NotificationAccess ->
            NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        KaivoPermission.IgnoreBatteryOptimizations ->
            (getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isIgnoringBatteryOptimizations(packageName) == true
        KaivoPermission.UsageAccess -> hasUsageAccess()
        KaivoPermission.ModifySettings -> android.provider.Settings.System.canWrite(this)
        KaivoPermission.DndAccess ->
            (getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager)?.isNotificationPolicyAccessGranted == true
        KaivoPermission.PhoneState ->
            permission.runtimePermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        KaivoPermission.ExactAlarms ->
            if (Build.VERSION.SDK_INT >= 31) (getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager)?.canScheduleExactAlarms() == true else true
        else -> permission.manifestPermission?.let {
            checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        } ?: true
    }
    return PermissionStatus(permission, granted)
}

/** True when Android's Usage access screen lists KaivoFlow as allowed. */
fun Context.hasUsageAccess(): Boolean {
    val ops = getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager ?: return false
    @Suppress("DEPRECATION")
    val mode = if (Build.VERSION.SDK_INT >= 29) {
        ops.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName)
    } else {
        ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName)
    }
    return if (mode == android.app.AppOpsManager.MODE_DEFAULT) {
        checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
    } else {
        mode == android.app.AppOpsManager.MODE_ALLOWED
    }
}

/**
 * The permission switches, grouped, each with its plain-language reason. A switch shows the real Android state. Turning one on
 * asks Android; turning one off opens the system screen, because Android does not let an app take a permission back itself,
 * and the screen says so instead of pretending.
 */
@Composable
fun PermissionToggleList(onRequest: (KaivoPermission) -> Unit, onOpenAppSettings: () -> Unit) {
    val context = LocalContext.current
    val colors = KaivoTheme.colors
    var statuses by remember { mutableStateOf(KaivoPermission.entries.map { context.statusOf(it) }) }
    // Come back from a system dialog or screen and the switches show the new truth.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) statuses = KaivoPermission.entries.map { context.statusOf(it) }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val granted = statuses.count { it.granted }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "$granted of ${statuses.size} allowed. Everything is optional: a Flow that does not need a permission never asks for it, " +
                "and nothing is hidden from you.",
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
        )
        statuses.groupBy { it.permission.group }.forEach { (group, items) ->
            Spacer(Modifier.height(6.dp))
            Text(group.uppercase(), style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = colors.royalGold)
            items.forEach { status ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(KaivoShapes.stepCard)
                        .background(colors.surfaceCard)
                        .border(1.dp, if (status.granted) colors.statusSuccess.copy(alpha = 0.35f) else colors.hairline, KaivoShapes.stepCard)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(status.permission.title, style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = colors.inkPrimary)
                            if (status.permission.isSensitive) {
                                Spacer(Modifier.width(8.dp))
                                StatusBadge("Sensitive", BadgeKind.Warning)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(status.permission.promise, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkSecondary)
                        Text(status.permission.whyNow, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = colors.inkMuted)
                    }
                    Spacer(Modifier.width(10.dp))
                    androidx.compose.material3.Switch(
                        checked = status.granted,
                        onCheckedChange = { on -> if (on) onRequest(status.permission) else onOpenAppSettings() },
                        colors = androidx.compose.material3.SwitchDefaults.colors(
                            checkedThumbColor = androidx.compose.ui.graphics.Color.Black,
                            checkedTrackColor = colors.royalGold,
                            uncheckedThumbColor = colors.inkMuted,
                            uncheckedTrackColor = colors.surfaceElevated,
                            uncheckedBorderColor = colors.hairline,
                        ),
                    )
                }
            }
        }
        Text(
            "Switching one off opens Android's settings for KaivoFlow: Android does not let an app take back a permission on its own.",
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
        )
    }
}

/**
 * In-app disclosure (Play policy): shown BEFORE the system prompt, in plain language, with a decline
 * path that still leaves the app usable.
 */
@Composable
fun PermissionCentreScreen(
    onBack: () -> Unit,
    onRequest: (KaivoPermission) -> Unit,
) {
    val context = LocalContext.current
    val colors = KaivoTheme.colors
    var statuses by remember { mutableStateOf(KaivoPermission.entries.map { context.statusOf(it) }) }

    Column(
        Modifier
            .fillMaxSize()
            .background(colors.canvasVoid)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("Permissions", style = androidx.compose.material3.MaterialTheme.typography.displayLarge, color = colors.inkPrimary)
        Spacer(Modifier.height(6.dp))
        Text(
            "KaivoFlow asks for as little as it can. Every item below is optional — a Flow that does not use it keeps working.",
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
        )
        Spacer(Modifier.height(16.dp))

        SectionHeader(title = "What KaivoFlow may ask for")
        Spacer(Modifier.height(10.dp))
        statuses.forEach { status ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
                    .clip(KaivoShapes.stepCard)
                    .background(colors.surfaceCard)
                    .border(1.dp, colors.hairline, KaivoShapes.stepCard)
                    .padding(14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            status.permission.title,
                            style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                            color = colors.inkPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        StatusBadge(
                            if (status.granted) "Granted" else "Not granted",
                            if (status.granted) BadgeKind.Success else BadgeKind.Neutral,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(status.permission.promise, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium, color = colors.inkPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(status.permission.whyNow, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium, color = colors.inkSecondary)
                }
                if (!status.granted) {
                    Spacer(Modifier.width(10.dp))
                    GhostButton(
                        text = "Allow",
                        onClick = {
                            onRequest(status.permission)
                            statuses = KaivoPermission.entries.map { context.statusOf(it) }
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        Text(
            "You can revoke any of these in Android Settings at any time. Flows that needed it will show a clear warning instead of failing silently.",
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            color = colors.inkMuted,
        )
        Spacer(Modifier.height(24.dp))
    }
}

package com.kaivoflow.core.rpa.trigger

import com.kaivoflow.core.rpa.model.RpaValue
import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A trigger saved on a flow: "start this flow by itself when …". [kind] is one of [TriggerKinds]; [params] hold what
 * the person chose in its editor (the same parameter editor actions use).
 */
@Serializable
data class RpaTrigger(
    val id: String,
    val kind: String,
    val params: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val note: String = "",
)

/** Something that happened on the phone that may start flows. */
sealed interface TriggerEvent {
    val at: Long

    data class Notification(val app: String, val appName: String, val title: String, val text: String, override val at: Long, val ongoing: Boolean = false) : TriggerEvent
    data class Sms(val sender: String, val body: String, override val at: Long) : TriggerEvent
    data class AppOpened(val app: String, val appName: String, override val at: Long) : TriggerEvent
    data class Phone(val event: PhoneEvent, override val at: Long, val detail: Map<String, RpaValue> = emptyMap()) : TriggerEvent
    data class Scheduled(val triggerId: String, override val at: Long) : TriggerEvent
}

/** Phone happenings a flow can start on. */
enum class PhoneEvent(val label: String) {
    ChargerConnected("Charger connected"), ChargerDisconnected("Charger disconnected"), BatteryLow("Battery is low"),
    Unlocked("Phone unlocked"), HeadphonesIn("Headphones plugged in"), HeadphonesOut("Headphones unplugged"),
}

/** The trigger kinds (their parameters live in [TriggerKinds] as hidden action specs, so the action editor edits them). */
object TriggerKinds {
    const val NOTIFICATION = "Trigger.Notification"
    const val SMS = "Trigger.Sms"
    const val APP_OPENED = "Trigger.AppOpened"
    const val SCHEDULE = "Trigger.Schedule"
    const val PHONE = "Trigger.Phone"
    val all = listOf(NOTIFICATION, SMS, APP_OPENED, SCHEDULE, PHONE)
}

/**
 * Decides whether a trigger fires for an event, and what the flow receives as %Trigger%. Pure, so every rule is
 * unit-tested. Text filters ignore case; an empty filter accepts anything.
 */
object TriggerMatcher {

    fun matches(t: RpaTrigger, e: TriggerEvent): Boolean {
        if (!t.enabled) return false
        val p = t.params
        return when (t.kind) {
            TriggerKinds.NOTIFICATION -> e is TriggerEvent.Notification &&
                (p["App"].isNullOrBlank() || p["App"] == e.app) &&
                !(e.ongoing && (p["IgnoreOngoing"] ?: "True").equals("True", true)) &&
                text(p["Title"], e.title, p["Match"]) && text(p["Text"], e.text, p["Match"])
            TriggerKinds.SMS -> e is TriggerEvent.Sms && text(p["From"], e.sender, p["Match"]) && text(p["Text"], e.body, p["Match"])
            TriggerKinds.APP_OPENED -> e is TriggerEvent.AppOpened && !p["App"].isNullOrBlank() && p["App"] == e.app
            TriggerKinds.PHONE -> e is TriggerEvent.Phone && e.event.name == (p["Event"] ?: PhoneEvent.ChargerConnected.name)
            TriggerKinds.SCHEDULE -> e is TriggerEvent.Scheduled && e.triggerId == t.id
            else -> false
        }
    }

    /** Contains (default), Exact or Regex; an empty filter always matches. */
    fun text(filter: String?, actual: String, mode: String?): Boolean {
        val f = filter?.trim().orEmpty()
        if (f.isEmpty()) return true
        return when (mode) {
            "Exact" -> actual.trim().equals(f, ignoreCase = true)
            "Regex" -> runCatching { Regex(f, RegexOption.IGNORE_CASE).containsMatchIn(actual) }.getOrDefault(false)
            else -> actual.contains(f, ignoreCase = true)
        }
    }

    /** The %Trigger% value a run gets: what happened, in named parts. */
    fun value(e: TriggerEvent): RpaValue.Obj {
        val time = RpaValue.Text(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(e.at)))
        val parts: Map<String, RpaValue> = when (e) {
            is TriggerEvent.Notification -> linkedMapOf("Kind" to RpaValue.Text("Notification"), "App" to RpaValue.Text(e.app), "AppName" to RpaValue.Text(e.appName),
                "Title" to RpaValue.Text(e.title), "Text" to RpaValue.Text(e.text), "Amount" to amount(e.title + " " + e.text), "Code" to code(e.text))
            is TriggerEvent.Sms -> linkedMapOf("Kind" to RpaValue.Text("SMS"), "Sender" to RpaValue.Text(e.sender), "Text" to RpaValue.Text(e.body),
                "Amount" to amount(e.body), "Code" to code(e.body))
            is TriggerEvent.AppOpened -> linkedMapOf("Kind" to RpaValue.Text("App opened"), "App" to RpaValue.Text(e.app), "AppName" to RpaValue.Text(e.appName))
            is TriggerEvent.Phone -> linkedMapOf<String, RpaValue>("Kind" to RpaValue.Text("Phone event"), "Event" to RpaValue.Text(e.event.label)) + e.detail
            is TriggerEvent.Scheduled -> linkedMapOf("Kind" to RpaValue.Text("Schedule"))
        }
        return RpaValue.Obj(LinkedHashMap(parts + ("Time" to time)), "Trigger")
    }

    /** The first money amount in a message ("₹1,250.50 received", "Rs. 500", "INR 99") as a number; blank when none. */
    fun amount(s: String): RpaValue {
        val m = Regex("""(?:₹|rs\.?|inr|\$|usd|€|eur|£)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE).find(s)
            ?: Regex("""([0-9][0-9,]*(?:\.[0-9]{1,2})?)\s*(?:₹|rs\.?|inr|rupees)""", RegexOption.IGNORE_CASE).find(s)
            ?: return RpaValue.Blank
        return m.groupValues[1].replace(",", "").toDoubleOrNull()?.let { RpaValue.Num(it) } ?: RpaValue.Blank
    }

    /** A one-time code in a message (4 to 8 digits standing alone); blank when none. */
    fun code(s: String): RpaValue {
        val near = Regex("""(?:otp|code|pin|password|verification)[^0-9]{0,30}\b(\d{4,8})\b""", RegexOption.IGNORE_CASE).find(s)
        val any = near ?: Regex("""(?<![\d.,₹$])\b(\d{4,8})\b(?![.,]\d)""").find(s)
        return any?.groupValues?.get(1)?.let { RpaValue.Text(it) } ?: RpaValue.Blank
    }
}

/**
 * When a schedule trigger fires next. "Once" at a date and time; "Minutes" every N minutes (counted from its
 * "Anchor", the time it was set, when there is one); "Daily" at a
 * time; "Weekly" at a time on chosen days (Mon, Tue … as a comma list). Pure (the clock and zone are passed in).
 */
object TriggerSchedule {
    fun next(t: RpaTrigger, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val p = t.params
        val nowZ = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone)
        val time = runCatching { LocalTime.parse(p["Time"]?.trim().orEmpty().ifEmpty { "09:00" }) }.getOrNull() ?: return null
        return when (p["Repeat"] ?: "Daily") {
            "Once" -> {
                val date = runCatching { LocalDate.parse(p["Date"]?.trim().orEmpty()) }.getOrNull() ?: return null
                ZonedDateTime.of(date, time, zone).toInstant().toEpochMilli().takeIf { it > now }
            }
            "Minutes" -> {
                val every = (p["Minutes"]?.trim()?.toLongOrNull()?.coerceAtLeast(1) ?: 15) * 60_000
                // Counted from when the schedule was set, so re-arming it (any flow saved) never pushes it back.
                val anchor = p["Anchor"]?.trim()?.toLongOrNull()
                if (anchor == null || anchor > now) now + every else anchor + ((now - anchor) / every + 1) * every
            }
            "Weekly" -> {
                val days = days(p["Days"].orEmpty()).ifEmpty { return null }
                (0..7).asSequence().map { nowZ.toLocalDate().plusDays(it.toLong()) }.filter { it.dayOfWeek in days }
                    .map { ZonedDateTime.of(it, time, zone) }.firstOrNull { it.isAfter(nowZ) }?.toInstant()?.toEpochMilli()
            }
            else -> {
                val today = ZonedDateTime.of(nowZ.toLocalDate(), time, zone)
                (if (today.isAfter(nowZ)) today else today.plusDays(1)).toInstant().toEpochMilli()
            }
        }
    }

    fun days(s: String): Set<DayOfWeek> = s.split(',', ' ').map { it.trim().take(3).lowercase() }.mapNotNull { d ->
        DayOfWeek.entries.firstOrNull { it.name.take(3).lowercase() == d }
    }.toSet()
}

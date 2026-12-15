package com.kaivoflow.feature.browser.monitor

import android.app.ActivityManager
import android.content.Context
import android.net.TrafficStats
import android.os.Debug
import android.os.Environment
import android.os.Process
import com.kaivoflow.core.browser.UrlResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** One day of the week view: [day] counts days since 1970 in local time; [seconds] is time spent on pages. */
data class DayStat(val day: Long, val bytes: Long, val blocked: Int, val seconds: Long = 0)

/** One reading of the home page's dashboard. */
data class MonitorSnapshot(
    val downBps: Long = 0,
    val upBps: Long = 0,
    /** The last minute of speed, oldest first, one point a second. */
    val downHistory: List<Long> = emptyList(),
    val upHistory: List<Long> = emptyList(),
    val peakBps: Long = 0,
    val avgBps: Long = 0,
    val appMemoryMb: Int = 0,
    val deviceFreeMb: Int = 0,
    val deviceTotalMb: Int = 0,
    val storageFree: Long = 0,
    val storageTotal: Long = 0,
    val blockedSession: Int = 0,
    val blockedTotal: Long = 0,
    val dataToday: Long = 0,
    /** The last seven days, oldest first, today last. */
    val week: List<DayStat> = emptyList(),
    /** The hosts the blocker stopped most often, most first. */
    val topBlocked: List<Pair<String, Int>> = emptyList(),
    /** Seconds spent on web pages today. */
    val timeToday: Long = 0,
    /** The sites with the most time spent this week (seconds), most first. */
    val topTime: List<Pair<String, Long>> = emptyList(),
)

/**
 * The numbers behind the home page's dashboard: the browser's own network speed and data, memory, storage, and
 * what the blocker stopped (per day and per host, kept on the phone only). Live readings are taken only while the
 * dashboard is on screen.
 */
@Singleton
class BrowserMonitor @Inject constructor(@ApplicationContext private val app: Context) {
    private val prefs = app.getSharedPreferences("browser_stats", Context.MODE_PRIVATE)
    private val blockedSession = AtomicInteger()
    private val blockedUnsaved = AtomicInteger()
    private val hostsUnsaved = ConcurrentHashMap<String, Int>()

    /** Called for every ad or tracker request the blocker stopped. */
    fun onBlocked(url: String) {
        blockedSession.incrementAndGet()
        blockedUnsaved.incrementAndGet()
        val host = UrlResolver.hostOf(url)?.removePrefix("www.") ?: return
        hostsUnsaved.merge(host, 1, Int::plus)
    }

    /** Seconds spent per day and site: {"day": {"host": seconds}}, the last eight days. */
    @Synchronized
    fun addTime(host: String, seconds: Long) {
        if (host.isBlank() || seconds <= 0) return
        val day = today()
        val all = runCatching { JSONObject(prefs.getString("time", "{}")!!) }.getOrDefault(JSONObject())
        val d = all.optJSONObject(day.toString()) ?: JSONObject().also { all.put(day.toString(), it) }
        d.put(host, d.optLong(host) + seconds)
        all.keys().asSequence().toList().forEach { k -> if ((k.toLongOrNull() ?: 0) < day - 7) all.remove(k) }
        prefs.edit().putString("time", all.toString()).apply()
    }

    private fun timeByDay(): JSONObject = runCatching { JSONObject(prefs.getString("time", "{}")!!) }.getOrDefault(JSONObject())

    private fun today(): Long {
        val now = System.currentTimeMillis()
        return (now + java.util.TimeZone.getDefault().getOffset(now)) / 86_400_000L
    }

    /** Per-day totals: {"day": [bytes, blocked]} for the last two weeks. */
    private fun days(): JSONObject = runCatching { JSONObject(prefs.getString("days", "{}")!!) }.getOrDefault(JSONObject())

    /** Moves what was counted since the last save into the stored totals. */
    @Synchronized
    private fun save(bytesToday: Long) {
        val day = today()
        val days = days()
        val key = day.toString()
        val row = days.optJSONArray(key)
        val blocked = (row?.optInt(1) ?: 0) + blockedUnsaved.getAndSet(0)
        days.put(key, org.json.JSONArray().put(bytesToday).put(blocked))
        days.keys().asSequence().toList().forEach { k -> if ((k.toLongOrNull() ?: 0) < day - 14) days.remove(k) }

        val hosts = runCatching { JSONObject(prefs.getString("hosts", "{}")!!) }.getOrDefault(JSONObject())
        if (hostsUnsaved.isNotEmpty()) {
            for (h in hostsUnsaved.keys.toList()) { val n = hostsUnsaved.remove(h) ?: 0; hosts.put(h, hosts.optInt(h) + n) }
            // Only the busiest hosts are worth keeping.
            if (hosts.length() > 120) {
                val keep = hosts.keys().asSequence().map { it to hosts.optInt(it) }.sortedByDescending { it.second }.take(80).toList()
                hosts.keys().asSequence().toList().forEach { hosts.remove(it) }
                keep.forEach { (h, n) -> hosts.put(h, n) }
            }
        }
        val total = prefs.getLong("blocked_total", 0) + (blocked - (row?.optInt(1) ?: 0))
        prefs.edit().putString("days", days.toString()).putString("hosts", hosts.toString()).putLong("blocked_total", total).apply()
    }

    private fun week(): List<DayStat> {
        val day = today()
        val days = days()
        val time = timeByDay()
        return (6 downTo 0).map { back ->
            val d = day - back
            val row = days.optJSONArray(d.toString())
            val t = time.optJSONObject(d.toString())
            DayStat(d, row?.optLong(0) ?: 0, row?.optInt(1) ?: 0, t?.let { o -> o.keys().asSequence().sumOf { o.optLong(it) } } ?: 0)
        }
    }

    private fun topTime(): List<Pair<String, Long>> {
        val day = today()
        val time = timeByDay()
        val sum = HashMap<String, Long>()
        for (back in 0..6) time.optJSONObject((day - back).toString())?.let { o -> o.keys().forEach { h -> sum.merge(h, o.optLong(h), Long::plus) } }
        return sum.entries.sortedByDescending { it.value }.take(5).map { it.key to it.value }
    }

    private fun topBlocked(): List<Pair<String, Int>> {
        val hosts = runCatching { JSONObject(prefs.getString("hosts", "{}")!!) }.getOrDefault(JSONObject())
        return hosts.keys().asSequence().map { it to hosts.optInt(it) }.sortedByDescending { it.second }.take(5).toList()
    }

    /**
     * Bytes the browser received today. The system's per-app counter runs from boot, so the day keeps a baseline;
     * after a reboot the counter starts at zero again and what was counted before is carried over.
     */
    private fun dataToday(rxNow: Long): Long {
        val day = today()
        val e = prefs.edit()
        if (prefs.getLong("data_day", -1) != day) e.putLong("data_day", day).putLong("data_base", rxNow).putLong("data_carry", 0)
        else if (rxNow < prefs.getLong("data_seen", 0)) {
            e.putLong("data_carry", prefs.getLong("data_carry", 0) + prefs.getLong("data_seen", 0) - prefs.getLong("data_base", 0)).putLong("data_base", 0)
        }
        e.putLong("data_seen", rxNow).commit()
        return prefs.getLong("data_carry", 0) + (rxNow - prefs.getLong("data_base", rxNow)).coerceAtLeast(0)
    }

    fun snapshots(): Flow<MonitorSnapshot> = flow {
        val uid = Process.myUid()
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val down = ArrayDeque<Long>()
        val up = ArrayDeque<Long>()
        var lastRx = TrafficStats.getUidRxBytes(uid)
        var lastTx = TrafficStats.getUidTxBytes(uid)
        var lastAt = System.nanoTime()
        var tick = 0
        var memMb = 0
        var storageFree = 0L
        var storageTotal = 0L
        var today = 0L
        var week = emptyList<DayStat>()
        var top = emptyList<Pair<String, Int>>()
        var topTime = emptyList<Pair<String, Long>>()
        val mi = ActivityManager.MemoryInfo()
        while (true) {
            val rx = TrafficStats.getUidRxBytes(uid)
            val tx = TrafficStats.getUidTxBytes(uid)
            val now = System.nanoTime()
            val secs = ((now - lastAt) / 1e9).coerceAtLeast(0.2)
            val d = if (rx >= 0 && lastRx >= 0) ((rx - lastRx).coerceAtLeast(0) / secs).toLong() else 0
            val u = if (tx >= 0 && lastTx >= 0) ((tx - lastTx).coerceAtLeast(0) / secs).toLong() else 0
            lastRx = rx; lastTx = tx; lastAt = now
            if (tick > 0) {
                down.addLast(d); up.addLast(u)
                while (down.size > 60) down.removeFirst()
                while (up.size > 60) up.removeFirst()
                today += (d * secs).toLong()
            }
            // The slower readings: every few seconds.
            if (tick % 5 == 0) {
                memMb = runCatching { Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss / 1024 }.getOrDefault(memMb)
                val dir = Environment.getExternalStorageDirectory()
                storageFree = runCatching { dir.usableSpace }.getOrDefault(0)
                storageTotal = runCatching { dir.totalSpace }.getOrDefault(0)
                if (rx >= 0) today = dataToday(rx)
                save(today)
                week = week()
                top = topBlocked()
                topTime = topTime()
            }
            am.getMemoryInfo(mi)
            val pending = blockedUnsaved.get()
            emit(
                MonitorSnapshot(
                    downBps = d, upBps = u,
                    downHistory = down.toList(), upHistory = up.toList(),
                    peakBps = down.maxOrNull() ?: 0, avgBps = if (down.isEmpty()) 0 else down.sum() / down.size,
                    appMemoryMb = memMb, deviceFreeMb = (mi.availMem shr 20).toInt(), deviceTotalMb = (mi.totalMem shr 20).toInt(),
                    storageFree = storageFree, storageTotal = storageTotal,
                    blockedSession = blockedSession.get(), blockedTotal = prefs.getLong("blocked_total", 0) + pending,
                    dataToday = today,
                    week = week.mapIndexed { i, w -> if (i == week.lastIndex) w.copy(bytes = today, blocked = w.blocked + pending) else w },
                    topBlocked = top,
                    timeToday = week.lastOrNull()?.seconds ?: 0,
                    topTime = topTime,
                )
            )
            tick++
            delay(1_000)
        }
    }.flowOn(Dispatchers.Default)
}

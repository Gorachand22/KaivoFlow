package com.kaivoflow.feature.browser.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.kaivoflow.core.browser.HawkTimeline
import com.kaivoflow.core.browser.MediaPieces
import com.kaivoflow.feature.browser.media.MediaJoin
import com.kaivoflow.feature.browser.media.MediaMux
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executors

/** What the recording bar shows. */
data class HawkStatus(
    /** Looking for the player on the page (a moment after Record is tapped). */
    val finding: Boolean = false,
    val recording: Boolean = false,
    val saving: Boolean = false,
    val bytes: Long = 0,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    /** Seconds of the video caught so far (all pieces, whatever order they came in). */
    val recordedSec: Double = 0.0,
    val rate: Double = 1.0,
    val auto: Boolean = true,
    /**
     * "rec"; "load" (paused a moment so the site can send more, which keeps the quality up); "wait" (the internet or
     * the site sends nothing: paused, goes on by itself); "fill" (catching a missed part); "quality" (catching a part
     * again in better quality).
     */
    val state: String = "rec",
    /** Recording the video as it plays (real time), for players whose stream can't be caught. */
    val capture: Boolean = false,
    val height: Int = 0,
    val live: Boolean = false,
    val title: String = "",
    val note: String? = null,
    val error: String? = null,
    /** Set once the file is in the downloads list. */
    val savedName: String? = null,
)

/**
 * 🦅 Hawk records the video the page is playing, from the page's own player, without reloading it.
 *
 * Streaming players (hls.js, Shaka, dash.js, Video.js, most movie sites) feed the browser pieces through Media Source
 * Extensions: blob: videos with no link to grab. Hawk sits at that hand-over point in every frame. On Record it finds
 * the frame really playing (not an ad), sends back the setup pieces it kept, clears the player's buffer without the
 * player noticing so it fetches again, rewinds to the start and lets it play muted at a speed that follows how fast
 * the site delivers. Every piece's time is read (fMP4 / WebM), so the file is rebuilt in order whatever happened:
 * seeks, re-fetches, quality changes, stalls. At the end Hawk goes back for any part it missed or caught only in low
 * quality, then joins picture and sound (copied; re-encoded only when the quality changed mid-way).
 * A plain file (<video src=…mp4/m3u8>) goes to the downloader instead. DRM-protected video is refused.
 */
class Hawk(
    private val context: Context,
    private val onSaved: (tabId: String, file: File, title: String, pageUrl: String?) -> Unit,
    private val onDirect: (tabId: String, url: String, title: String, pageUrl: String?) -> Unit = { _, _, _, _ -> },
) {

    private class Gen(val id: Int, val kind: Int, val init: ByteArray, val info: MediaPieces.InitInfo?, val file: File) {
        var out: RandomAccessFile? = null
        var size = 0L
    }

    /** [scan]: where in the gen file this piece's last cluster / moof starts, to read its time again as it grows. */
    private class Stored(val gen: Gen, val seq: Long, var start: Double?, var end: Double?, val offset: Long, var len: Long, var scan: Long = offset, val tso: Double = 0.0)

    private class Cand(val fid: String, val o: JSONObject)

    private class Session(val dir: File) {
        val frames = LinkedHashMap<String, JavaScriptReplyProxy>()
        val cands = ArrayList<Cand>()
        var recFid: String? = null
        var armed = false
        var pageUrl: String? = null
        var startedAt = 0L
        var fallbackTried = false
        /** Stop & save was tapped: a shorter file is what the person asked for, not something missing. */
        var userStopped = false
        var capture = false
        /** A missed part is being caught; the normal recording goes on after it. */
        @Volatile var filling = false
        // io thread only:
        val gens = ArrayList<Gen>()
        val sbGen = HashMap<Int, Gen>()
        val sbLast = HashMap<Int, Stored>()
        val pieces = ArrayList<Stored>()
        var seq = 0L
        var mediaBytes = 0L
        var whole: File? = null
        val capFiles = LinkedHashMap<Int, File>()
        var duration = 0.0
        var startAt = 0.0
        var rounds = 0
        val tried = HashMap<Long, Int>()
        /** When everything from start to end was first seen caught (0 = not yet), and whether saving was asked for. */
        var completeSince = 0L
        var endAsked = false
    }

    private val sessions = HashMap<String, Session>()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "hawk").apply { isDaemon = true } }
    /** Saving (joining and converting) runs here, apart from the hawk thread. */
    private val saver = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val _status = MutableStateFlow<Map<String, HawkStatus>>(emptyMap())
    val status: StateFlow<Map<String, HawkStatus>> = _status.asStateFlow()
    private val binary = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)

    private fun session(tabId: String) = sessions.getOrPut(tabId) { Session(File(context.cacheDir, "hawk/$tabId").apply { mkdirs() }) }
    private fun publish(tabId: String, change: (HawkStatus) -> HawkStatus) = _status.update { it + (tabId to change(it[tabId] ?: HawkStatus())) }

    /** Lets frames of [view] talk to Hawk. Called once per WebView. */
    fun attach(view: WebView, tabId: () -> String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        WebViewCompat.addWebMessageListener(view, NAME, setOf("*")) { _, message, _, _, reply ->
            val id = tabId()
            if (message.type == WebMessageCompat.TYPE_ARRAY_BUFFER) chunk(id, message.arrayBuffer)
            else message.data?.let { onText(id, it, reply, view.url) }
        }
    }

    /** True when some frame of the page has a video. */
    fun canRecord(tabId: String) = sessions[tabId]?.frames?.isNotEmpty() == true

    /**
     * Finds the playing video and records it. [speed] 0 = automatic (follows the site), else a fixed 1–16×.
     * Everything after this shows in [status].
     */
    fun start(tabId: String, speed: Int) {
        val s = session(tabId)
        // Not while the last recording of this tab is still being saved: it uses the same folder.
        if (s.armed || _status.value[tabId]?.saving == true) return
        s.cands.clear()
        s.recFid = null
        _status.update { it - tabId }
        publish(tabId) { HawkStatus(finding = true, auto = speed == 0, rate = speed.toDouble().coerceAtLeast(1.0)) }
        s.frames.values.forEach { post(it, "probe") }
        // Frames answer within a few ms; give slow pages a moment.
        main.postDelayed({ decide(tabId, speed) }, if (s.frames.isEmpty()) 1500 else 700)
    }

    private fun decide(tabId: String, speed: Int) {
        val s = session(tabId)
        if (s.armed) return
        val found = s.cands.filter { !it.o.optBoolean("none") }
        if (found.isEmpty()) {
            if (s.frames.isEmpty()) return fail(tabId, "No video on this page yet. Open the video and press play, then tap Record.")
            return fail(tabId, "No video found. Start the video in the page, then tap Record again.")
        }
        // The real video: playing, long (not a 15 s ad), big on screen.
        fun score(c: Cand): Double {
            val o = c.o
            val dur = o.optDouble("dur", -1.0)
            return (if (o.optBoolean("playing")) 1e9 else 0.0) +
                (if (o.optBoolean("live")) 5e7 else if (dur > 0) minOf(dur, 5e7 / 1e3) * 1e3 else 0.0) +
                o.optDouble("area", 0.0) / 10 + (if (o.optBoolean("mse") || o.optString("src").isNotEmpty()) 1e6 else 0.0)
        }
        val best = found.maxBy(::score)
        val o = best.o
        val title = o.optString("title")
        val frame = s.frames[best.fid] ?: return fail(tabId, "The video's frame went away. Tap Record again.")
        when {
            o.optBoolean("drm") -> fail(tabId, "This video is protected (DRM), so it cannot be recorded. Hawk records only unprotected video.")
            o.optBoolean("mse") -> begin(tabId, s, best.fid, frame, "start:" + JSONObject().put("speed", speed).put("bin", if (binary) 1 else 0), title)
            o.optString("src").startsWith("http") -> {
                // A plain file or a stream address: the downloader fetches it whole, far faster than recording.
                onDirect(tabId, o.optString("src"), title, s.pageUrl)
                publish(tabId) { HawkStatus(note = "This video is a normal file, so it was sent to the downloader (faster than recording).", title = title) }
            }
            o.optBoolean("blob") -> begin(tabId, s, best.fid, frame, "grab:" + JSONObject().put("speed", speed).put("bin", if (binary) 1 else 0), title)
            else -> { begin(tabId, s, best.fid, frame, null, title); toCapture(tabId, s) }
        }
    }

    private fun begin(tabId: String, s: Session, fid: String, frame: JavaScriptReplyProxy, command: String?, title: String) {
        s.recFid = fid
        s.armed = true
        s.capture = false
        s.startedAt = System.currentTimeMillis()
        s.fallbackTried = false
        s.userStopped = false
        io.execute { reset(s) }
        publish(tabId) { it.copy(finding = false, recording = true, title = title) }
        if (command != null) post(frame, command)
        watchdog(tabId)
    }

    /** No stream pieces after a while: the player did not fetch again, so record the video as it plays instead. */
    private fun watchdog(tabId: String) {
        main.postDelayed({
            val s = sessions[tabId] ?: return@postDelayed
            if (!s.armed) return@postDelayed
            val st = _status.value[tabId] ?: return@postDelayed
            val waited = System.currentTimeMillis() - s.startedAt
            // "wait" is normally a slow site, but after 30 s with nothing at all the player simply won't fetch again.
            if (!s.capture && st.recordedSec < 0.5 && !s.fallbackTried && waited > (if (st.state == "wait") 30_000 else 14_000)) {
                s.fallbackTried = true
                toCapture(tabId, s)
            } else if (s.armed) watchdog(tabId)
        }, 5_000)
    }

    /** The stream can't be caught: record the video element itself as it plays (real time), without reloading. */
    private fun toCapture(tabId: String, s: Session) {
        s.capture = true
        publish(tabId) { it.copy(capture = true, state = "rec", note = "This player's stream can't be caught, so Hawk records the video as it plays (real time). Buffering is skipped.") }
        toRec(s, "capture:" + JSONObject().put("bin", if (binary) 1 else 0))
    }

    private fun fail(tabId: String, why: String) = publish(tabId) { HawkStatus(error = why) }

    /** Stops and saves what was recorded so far. */
    fun stop(tabId: String) {
        val s = sessions[tabId] ?: return
        s.userStopped = true
        toRec(s, "stop")
        if (s.capture && s.armed) {
            // The recorder hands over its last piece first ("capdone"); save anyway if it never answers.
            publish(tabId) { it.copy(recording = false, saving = true) }
            main.postDelayed({ finish(tabId) }, 4000)
        } else finish(tabId)
    }

    /** Changes the speed while recording: 0 = automatic. */
    fun setSpeed(tabId: String, speed: Int) {
        val s = sessions[tabId] ?: return
        toRec(s, "speed:$speed")
        publish(tabId) { it.copy(auto = speed == 0) } // the real rate comes with the next tick
    }

    /** Hides the finished (or failed) recording's bar. */
    fun dismiss(tabId: String) { if (_status.value[tabId]?.let { it.recording || it.saving || it.finding } != true) _status.update { it - tabId } }

    fun cancel(tabId: String) {
        val s = sessions[tabId] ?: return
        toRec(s, "stop")
        s.armed = false
        io.execute { reset(s) }
        _status.update { it - tabId }
    }

    /** The page navigated away: forget its frames; a recording in progress is saved with what it caught. */
    fun onPageStarted(tabId: String) {
        val s = sessions[tabId] ?: return
        s.frames.clear()
        if (s.armed) finish(tabId)
        // A finished recording's bar belongs to the page it came from.
        else if (_status.value[tabId]?.let { !it.saving && !it.finding } == true) _status.update { it - tabId }
    }

    private fun post(p: JavaScriptReplyProxy, msg: String) = main.post { runCatching { p.postMessage(msg) } }
    private fun toRec(s: Session, msg: String) { s.recFid?.let { s.frames[it] }?.let { post(it, msg) } }

    private fun onText(tabId: String, text: String, reply: JavaScriptReplyProxy, url: String?) {
        if (text.startsWith("B:")) { // base64 fallback for old WebViews
            chunk(tabId, android.util.Base64.decode(text.substring(2), android.util.Base64.DEFAULT)); return
        }
        val m = runCatching { JSONObject(text) }.getOrNull() ?: return
        val s = session(tabId)
        val fid = m.optString("fid")
        if (fid.isNotEmpty()) s.frames[fid] = reply
        when (m.optString("t")) {
            "hello" -> if (s.pageUrl == null || !s.armed) s.pageUrl = url
            "cand" -> s.cands += Cand(fid, m)
            "cap" -> if (fid == s.recFid) { val part = m.optInt("part"); val ext = if (m.optString("mime").contains("mp4")) "mp4" else "webm"; io.execute { s.capFiles[part] = File(s.dir, "cap-$part.$ext") } }
            "capdone" -> if (fid == s.recFid) finish(tabId)
            "begin", "meta" -> Unit
            "tick" -> if (s.armed && fid == s.recFid) {
                val dur = m.optDouble("dur", -1.0)
                val cur = m.optDouble("cur", 0.0)
                io.execute {
                    if (dur > 0) s.duration = dur; s.startAt = m.optDouble("start", 0.0)
                    // A part behind the play position was skipped (a seek): go back for it now, while the player
                    // still loads; once a player has loaded its last piece, many won't fetch the middle again.
                    if (!s.filling && !s.capture && dur > 0 && m.optString("state") != "held") behind(s, cur)?.let { g -> main.post { fillNow(tabId, s, g, "fill") } }
                    // Every second up to the end is already caught: save now instead of playing out the rest. Two
                    // seconds of quiet first, so a last piece the player hands over in parts has fully arrived.
                    if (!s.filling && !s.capture && !s.endAsked && dur > 0 && complete(s)) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (s.completeSince == 0L) s.completeSince = now
                        else if (now - s.completeSince >= 2_000) { s.endAsked = true; android.util.Log.d("KaivoHawkDbg", "complete at $cur of $dur"); next(tabId) }
                    } else s.completeSince = 0L
                }
                publish(tabId) {
                    it.copy(
                        title = it.title.ifBlank { m.optString("title") }, positionSec = m.optDouble("cur", 0.0), durationSec = dur.coerceAtLeast(0.0),
                        rate = m.optDouble("rate", it.rate), auto = m.optBoolean("auto", it.auto), live = m.optBoolean("live"),
                        recordedSec = if (s.capture) m.optDouble("capSec", it.recordedSec) else it.recordedSec,
                        state = if (it.state == "fill" || it.state == "quality") (if (m.optString("state") == "wait") "wait" else it.state) else m.optString("state", "rec"),
                        height = m.optInt("h", it.height), note = if (it.note != null && m.optString("state") == "rec" && it.recordedSec > 2) null else it.note,
                    )
                }
            }
            "end", "filled" -> if (s.armed && fid == s.recFid && !s.capture) { android.util.Log.d("KaivoHawkDbg", "got ${m.optString("t")}"); s.filling = false; next(tabId) }
            "err" -> if (fid == s.recFid) when (m.optString("msg")) {
                "blob" -> if (s.armed) toCapture(tabId, s)
                "capture" -> { s.armed = false; toRec(s, "stop"); io.execute { reset(s) }; fail(tabId, "This video can't be recorded: the site doesn't allow copying it (it comes from another site or is protected). Try Files found (⬇) or 🐻 Bear.") }
                else -> { s.armed = false; fail(tabId, "The video disappeared from the page. Play it again and tap Record.") }
            }
        }
    }

    /** The video reached its end (or a missed part was caught): go back for what is missing, or save. */
    private fun next(tabId: String) {
        val s = sessions[tabId] ?: return
        io.execute {
            val need = need(s)
            main.post {
                if (!s.armed) return@post
                if (need == null) { toRec(s, "stop"); finish(tabId); return@post }
                fillNow(tabId, s, need.first, need.second)
            }
        }
    }

    private fun fillNow(tabId: String, s: Session, range: ClosedFloatingPointRange<Double>, kind: String) {
        if (!s.armed || (kind == "fill" && s.filling && range.start > 0)) return
        s.filling = true
        // Going on from where the recording stopped (to the end) is plain recording, not a missed part.
        val onward = kind == "fill" && s.duration > 0 && range.endInclusive >= s.duration - 1.5
        if (onward) publish(tabId) { it.copy(state = "rec", note = null) }
        else publish(tabId) { it.copy(state = kind, note = if (kind == "fill") "Catching a part that was missed (${clock(range.start)}–${clock(range.endInclusive)})" else "Catching ${clock(range.start)}–${clock(range.endInclusive)} again in better quality") }
        // Only a better-quality pass clears the player's buffer; a missed part is simply not in it.
        android.util.Log.d("KaivoHawkDbg", "fillNow $kind $range")
        toRec(s, "fill:${range.start}:${range.endInclusive}:${if (kind == "quality") 1 else 0}")
    }

    /** io thread: a missed part well behind the play position, if any (each tried twice at most). */
    private fun behind(s: Session, cur: Double): ClosedFloatingPointRange<Double>? {
        if (s.pieces.isEmpty() || s.rounds >= 8) return null
        val kinds = s.gens.map { if (it.kind == 2) 2 else 1 }.distinct()
        val g = kinds.flatMap { k -> HawkTimeline.gaps(HawkTimeline.coverage(asPieces(s, k)), s.startAt, cur - 4, 2.0) }
            .filter { it.endInclusive < cur - 4 }.minByOrNull { it.start } ?: return null
        val key = g.start.toLong()
        if ((s.tried[key] ?: 0) >= 2) return null
        s.tried[key] = (s.tried[key] ?: 0) + 1
        s.rounds++
        return g
    }

    /** io thread: the first part worth fetching again, or null when the recording is complete. */
    private fun need(s: Session): Pair<ClosedFloatingPointRange<Double>, String>? {
        if (s.duration <= 0 || s.whole != null || s.rounds >= 8) return null
        val kinds = s.gens.map { if (it.kind == 2) 2 else 1 }.distinct()
        val gaps = kinds.flatMap { k -> HawkTimeline.gaps(HawkTimeline.coverage(asPieces(s, k)), s.startAt, s.duration - 0.6, 2.0) }.sortedBy { it.start }
        val heights = s.gens.associate { it.id to (it.info?.height ?: 0) }
        val low = HawkTimeline.lowQuality(HawkTimeline.choose(asPieces(s, 1), heights), heights, 3.0)
        val pick = gaps.firstOrNull { (s.tried[it.start.toLong()] ?: 0) < 2 }?.let { it to "fill" }
            ?: low.firstOrNull { (s.tried[it.start.toLong()] ?: 0) < 1 }?.let { it to "quality" }
            ?: return null
        s.tried[pick.first.start.toLong()] = (s.tried[pick.first.start.toLong()] ?: 0) + 1
        s.rounds++
        return pick
    }

    /** io thread: every second from the start to the end is caught, picture and sound. */
    private fun complete(s: Session): Boolean {
        if (s.pieces.isEmpty() || s.duration <= 0 || s.whole != null) return false
        val kinds = s.gens.map { if (it.kind == 2) 2 else 1 }.distinct()
        return kinds.all { k -> HawkTimeline.gaps(HawkTimeline.coverage(asPieces(s, k)), s.startAt, s.duration - 0.6, 0.5).isEmpty() }
    }

    private fun asPieces(s: Session, kind: Int) = s.pieces.filter { (if (it.gen.kind == 2) 2 else 1) == kind }
        .map { HawkTimeline.Piece(it.gen.id, it.seq, it.start, it.end, it.len) }

    /** One appended piece: 16-byte header (source id, kind, flags, timestamp offset) then the bytes. */
    private fun chunk(tabId: String, data: ByteArray) {
        if (data.size < 16) return
        val s = sessions[tabId] ?: return
        if (!s.armed) return
        val bb = java.nio.ByteBuffer.wrap(data, 0, 16).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val id = bb.getInt(0)
        val kind = data[4].toInt()
        val flags = data[5].toInt()
        val offset = bb.getDouble(8).takeIf { it.isFinite() } ?: 0.0
        val bytes = data.copyOfRange(16, data.size)
        io.execute {
            runCatching { store(s, id, kind, flags and 1 != 0, offset, bytes) }
            val v = HawkTimeline.covered(HawkTimeline.coverage(asPieces(s, if (s.gens.any { it.kind != 2 }) 1 else 2)))
            val total = s.gens.sumOf { it.size } + (s.whole?.length() ?: 0) + s.capFiles.values.sumOf { it.length() }
            publish(tabId) { it.copy(bytes = total, recordedSec = v) }
        }
    }

    /** io thread. */
    private fun store(s: Session, id: Int, kind: Int, initFlag: Boolean, tso: Double, bytes: ByteArray) {
        if (kind == 4) { // the real-time recorder's output, in order
            val f = s.capFiles.getOrPut(id) { File(s.dir, "cap-$id.webm") }
            f.appendBytes(bytes); return
        }
        if (kind == 3) { // a whole file the page had in memory
            val f = File(s.dir, "whole").also { s.whole = it }
            f.appendBytes(bytes); return
        }
        var media = bytes
        if (initFlag || MediaPieces.isInit(bytes)) {
            val info = MediaPieces.parseInit(bytes)
            val len = info?.length?.takeIf { it in 1..bytes.size } ?: bytes.size
            val init = bytes.copyOfRange(0, len)
            val gen = s.gens.firstOrNull { it.kind == kind && it.init.contentEquals(init) }
                ?: Gen(s.gens.size + 1, kind, init, info, File(s.dir, "gen-${s.gens.size + 1}")).also { s.gens += it }
            s.sbGen[id] = gen
            s.sbLast.remove(id)
            media = bytes.copyOfRange(len, bytes.size)
            if (media.isEmpty()) return
        }
        val gen = s.sbGen[id] ?: return // media before any setup cannot be played
        val out = gen.out ?: RandomAccessFile(gen.file, "rw").also { gen.out = it }
        val span = gen.info?.let { MediaPieces.span(media, it) }
        val last = s.sbLast[id]
        out.seek(gen.size); out.write(media)
        if (span == null && last != null && last.gen === gen && gen.info != null) {
            last.len += media.size // the rest of a piece the player appended in parts
            // YouTube sends one segment in many appends: the time it covers grows with each, so read it again (from
            // its last cluster / moof only, not the whole piece).
            val info = gen.info
            val n = last.offset + last.len - last.scan
            if (n in 1..(24L shl 20)) runCatching {
                val buf = ByteArray(n.toInt())
                out.seek(last.scan); out.readFully(buf)
                MediaPieces.span(buf, info)?.let { sp ->
                    sp.end?.let { e -> last.end = maxOf(last.end ?: (e + last.tso), e + last.tso) }
                    if (last.start == null) last.start = sp.start + last.tso
                }
                last.scan += MediaPieces.lastUnit(buf, info)
            }
        } else {
            val p = Stored(gen, s.seq++, span?.start?.plus(tso), span?.end?.plus(tso), gen.size, media.size.toLong(), tso = tso)
            gen.info?.let { info -> p.scan = gen.size + MediaPieces.lastUnit(media, info) }
            s.pieces += p
            s.sbLast[id] = p
        }
        gen.size += media.size
        s.mediaBytes += media.size
    }

    private fun reset(s: Session) {
        s.gens.forEach { g -> runCatching { g.out?.close() } }
        s.dir.listFiles()?.forEach { it.delete() }
        s.gens.clear(); s.sbGen.clear(); s.sbLast.clear(); s.pieces.clear(); s.tried.clear()
        s.capFiles.clear()
        s.seq = 0; s.mediaBytes = 0; s.whole = null; s.duration = 0.0; s.startAt = 0.0; s.rounds = 0
        s.completeSince = 0L; s.endAsked = false
    }

    private fun finish(tabId: String) {
        val s = sessions[tabId] ?: return
        if (!s.armed) return
        s.armed = false
        val title = _status.value[tabId]?.title.orEmpty()
        publish(tabId) { it.copy(recording = false, saving = true, note = null) }
        io.execute {
            s.gens.forEach { g -> runCatching { g.out?.close() }; g.out = null }
            // Say so when part of the video could not be caught, instead of a plain "Saved".
            val caught = if (s.capture || s.whole != null || s.duration <= 0) null
                else HawkTimeline.covered(HawkTimeline.coverage(asPieces(s, if (s.gens.any { it.kind != 2 }) 1 else 2))).takeIf { it < s.duration - 3 - s.startAt }
            val missing = caught?.let { if (s.userStopped) "Stopped at ${clock(it)} of ${clock(s.duration)}" else "Only ${clock(it)} of ${clock(s.duration)} could be caught: the site stopped sending the rest" }
            // Joining can take minutes: it runs apart, so the hawk thread keeps taking other tabs' pieces.
            saver.launch {
                val temps = ArrayList<File>()
                try {
                    val out = File(s.dir, "hawk-out")
                    val (ext, how) = build(s, out, temps)
                    val named = File(s.dir, "recording.$ext").also { it.delete(); out.renameTo(it) }
                    onSaved(tabId, named, title, s.pageUrl)
                    publish(tabId) { it.copy(saving = false, savedName = "${title.ifBlank { "Recording" }}.$ext", note = listOfNotNull(missing, how).joinToString(" · ").ifBlank { null }) }
                } catch (e: Throwable) {
                    android.util.Log.e("KaivoHawk", "save failed", e)
                    publish(tabId) { it.copy(saving = false, error = explain(e)) }
                } finally {
                    temps.forEach { it.delete() }
                    io.execute {
                        s.gens.forEach { it.file.delete() }
                        s.gens.clear(); s.pieces.clear(); s.sbGen.clear(); s.sbLast.clear()
                    }
                }
            }
        }
    }

    /** io thread: writes the recording into [out]; returns its extension and a note on how it was made. */
    private suspend fun build(s: Session, out: File, temps: MutableList<File>): Pair<String, String?> {
        s.whole?.takeIf { it.length() > 0 }?.let { w ->
            val ext = MediaJoin.sniff(context, MediaMux.Source(w.path)) ?: "mp4"
            w.copyTo(out, overwrite = true); return ext to null
        }
        val caps = s.capFiles.values.filter { it.length() > 0 }
        if (s.pieces.isEmpty() && caps.isNotEmpty()) return run {
            // Real-time recording: one part per player (a, b, c…), joined in order.
            if (caps.size == 1) MediaJoin.join(context, MediaMux.Source(caps[0].path), null, out).let { r -> r.ext to "Recorded as it played" }
            else { MediaJoin.concat(context, caps, emptyList(), out); "mp4" to "Recorded as it played, ${caps.size} parts joined" }
        }
        if (s.pieces.isEmpty()) error("Nothing was recorded. Play the video, then tap Record again.")
        val heights = s.gens.associate { it.id to (it.info?.height ?: 0) }
        s.pieces.sortedBy { it.start ?: -1.0 }.chunked(12).forEach { c -> android.util.Log.d("KaivoHawkDbg", c.joinToString(" ") { "k${it.gen.kind}g${it.gen.id}h${heights[it.gen.id]}#${it.seq}:${"%.2f".format(it.start ?: -1.0)}-${"%.2f".format(it.end ?: -1.0)}" }) }
        // Picture (or picture+sound in one) and sound, each rebuilt from the best piece for every moment.
        fun runsOf(kind: Int): List<MediaMux.Stretch> {
            val chosen = HawkTimeline.choose(asPieces(s, kind), heights)
            val byId = s.pieces.associateBy { it.seq }
            return HawkTimeline.runs(chosen).map { run ->
                val gen = byId.getValue(run.first().seq).gen
                val runFile = File(s.dir, "run-${temps.size}").also { f ->
                    temps += f
                    RandomAccessFile(gen.file, "r").use { src ->
                        f.outputStream().buffered(1 shl 20).use { o ->
                            o.write(gen.init)
                            val buf = ByteArray(1 shl 20)
                            run.forEach { p ->
                                val sp = byId.getValue(p.seq)
                                src.seek(sp.offset)
                                var left = sp.len
                                while (left > 0) { val n = src.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) break; o.write(buf, 0, n); left -= n }
                            }
                        }
                    }
                }
                MediaMux.Stretch(runFile, run.firstNotNullOfOrNull { it.start }).also { android.util.Log.d("KaivoHawkDbg", "run k$kind g${gen.id}h${heights[gen.id]} ${run.first().start}-${run.last().end} n=${run.size}") }
            }
        }
        val video = if (s.gens.any { it.kind != 2 }) runsOf(1) else emptyList()
        val audio = if (s.gens.any { it.kind == 2 }) runsOf(2) else emptyList()
        if (video.isEmpty() && audio.isEmpty()) error("Nothing was recorded. Play the video, then tap Record again.")
        return run {
            if (video.size <= 1 && audio.size <= 1) {
                val main = video.firstOrNull() ?: audio.first()
                val r = MediaJoin.join(context, MediaMux.Source(main.file.path), if (video.isNotEmpty()) audio.firstOrNull()?.let { MediaMux.Source(it.file.path) } else null, out)
                r.ext to (if (r.way == MediaJoin.Way.Converted) "Converted to H.264" else null)
            } else {
                // The quality changed while recording: the stretches are copied one after another into one file, never
                // re-encoded (re-encoding a whole film takes the phone for an hour and can fail on its encoder).
                val copied = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { MediaMux.joinRuns(context, video, audio, out) } }
                copied.getOrNull()?.let { ext -> return@run ext to "Quality changed while recording: joined as it was sent, nothing re-encoded" }
                android.util.Log.w("KaivoHawk", "copy join failed, converting", copied.exceptionOrNull())
                // Last resort (different codecs in one recording): convert. Slow, so only for what can't be copied.
                fun normalize(list: List<File>) = list.map { f -> File(f.path + ".mp4").also { o -> temps += o; MediaMux.join(context, listOf(MediaMux.Source(f.path)), o) } }
                MediaJoin.concat(context, normalize(video.map { it.file }), normalize(audio.map { it.file }), out)
                "mp4" to "Quality changed while recording: converted into one H.264 file"
            }
        }
    }

    companion object {
        const val NAME = "kfHawk"

        /** A readable reason: Media3's own message ("Asset loader error") says nothing, its cause does. */
        internal fun explain(e: Throwable): String {
            val chain = generateSequence(e) { it.cause }.take(6).toList()
            val root = chain.last()
            val detail = chain.mapNotNull { it.message?.takeIf { m -> m.isNotBlank() && m != "Asset loader error" } }.firstOrNull { it != e.message }
            return when {
                chain.any { it is java.io.IOException && it.message?.contains("ENOSPC") == true } -> "The phone is out of space. Free some space and record again."
                detail != null -> "Could not save: $detail"
                else -> e.message ?: root.javaClass.simpleName
            }
        }
        private fun clock(sec: Double): String { val t = sec.toLong(); return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60) }

        /** Runs at document start in every frame. Cheap until recording: it only keeps each track's setup bytes. */
        val SCRIPT = """
(function(){
  if (window.__kfHawk) return;
  var N = window.$NAME; if (!N) return;
  var MS = window.MediaSource || window.ManagedMediaSource;
  var H = window.__kfHawk = { rec:false, bin:true, next:(Math.random()*1e6|0)*16+1, sbs:[], said:false, fid:Math.random().toString(36).slice(2),
    auto:true, fixed:4, rate:1, v:null, hold:false, fillTo:null, stuck:0, lastCur:-1, muted:null, ended:false, bound:null,
    mode:'fill', growAt:0, lastAhead:0, cap:0, maxR:16, target:0, dropAt:0, lastAppend:0,
    capMode:false, recd:null, part:0, capSec:0, capEnding:false, stallAt:0, fillAt:0, fillFrom:0, fillSeen:false };
  function say(o){ o.fid=H.fid; try{ N.postMessage(JSON.stringify(o)); }catch(e){} }
  function hello(){ if(!H.said){ H.said=true; say({t:'hello'}); } }
  function kind(m){ m=(m||'').toLowerCase(); return m.indexOf('video/')==0?1:(m.indexOf('audio/')==0?2:0); }
  function isInit(u){ if(u.length<8) return false; if(u[0]==0x1A&&u[1]==0x45&&u[2]==0xDF&&u[3]==0xA3) return true;
    var p=0; while(p+8<=u.length){ var s=((u[p]<<24)>>>0)+(u[p+1]<<16)+(u[p+2]<<8)+u[p+3], t=String.fromCharCode(u[p+4],u[p+5],u[p+6],u[p+7]);
      if(t=='moov') return true; if(t=='moof'||t=='mdat'||s<8) return false; p+=s; } return false; }
  function b64(u){ var s='',i,c=0x8000; for(i=0;i<u.length;i+=c) s+=String.fromCharCode.apply(null,u.subarray(i,i+c)); return btoa(s); }
  function post(out){ try{ if(H.bin) N.postMessage(out.buffer); else N.postMessage('B:'+b64(out)); }catch(e){} }
  function send(k,u,init){
    var out=new Uint8Array(16+u.length), dv=new DataView(out.buffer), t=0;
    try{ t=k.sb.timestampOffset||0; }catch(e){}
    dv.setUint32(0,k.id,true); out[4]=k.kind; out[5]=init?1:0; dv.setFloat64(8,t,true); out.set(u,16); post(out);
  }
  if (MS) {
    var add = MS.prototype.addSourceBuffer;
    MS.prototype.addSourceBuffer = function(mime){
      var sb = add.apply(this, arguments);
      try{
        var k = sb.__kf = { id:H.next++, kind:kind(mime), mime:mime, init:null, hide:0, done:null, ms:this, sb:sb };
        H.sbs.push(sb); hello();
        // Hawk's own buffer clearing must not reach the player: its events stop here (registered before the player's).
        ['updatestart','update','updateend','abort','error'].forEach(function(ev){ sb.addEventListener(ev, function(e){
          if(!k.hide) return; e.stopImmediatePropagation();
          if(ev=='updateend'||ev=='error'||ev=='abort'){ k.hide=0; var d=k.done; k.done=null; if(d) d(); }
        }); });
        if (H.rec) say({t:'meta', id:k.id, kind:k.kind, mime:mime});
        var app = sb.appendBuffer;
        sb.appendBuffer = function(d){
          try{
            H.lastAppend = Date.now();
            var u = d instanceof ArrayBuffer ? new Uint8Array(d) : new Uint8Array(d.buffer, d.byteOffset, d.byteLength);
            var ini = isInit(u); if (ini) k.init = u.slice(0);
            if (H.rec && !H.capMode) send(k, u, ini);
          }catch(e){}
          return app.apply(this, arguments);
        };
      }catch(e){}
      return sb;
    };
  }
  document.addEventListener('play', function(e){ if(e.target && e.target.tagName=='VIDEO') hello(); }, true);
  document.addEventListener('loadedmetadata', function(e){ if(e.target && e.target.tagName=='VIDEO') hello(); }, true);
  function all(){ var out=[]; try{ document.querySelectorAll('video').forEach(function(v){ out.push(v); });
    if(!out.length) document.querySelectorAll('*').forEach(function(el){ if(el.shadowRoot) el.shadowRoot.querySelectorAll('video').forEach(function(v){ out.push(v); }); }); }catch(e){} return out; }
  function area(v){ try{ var r=v.getBoundingClientRect(); return r.width*r.height; }catch(e){ return 0; } }
  function best(){ var b=null, bs=-1; all().forEach(function(v){
    var s=(!v.paused&&v.currentTime>0?1e9:0)+(v.duration===Infinity?5e7:(isFinite(v.duration)?v.duration*1e3:0))+area(v)/10+(v.readyState>0?1e6:0);
    if(s>bs){ bs=s; b=v; } }); return b; }
  function live(){ return H.sbs.filter(function(sb){ try{ return sb.__kf.ms.readyState!='closed'; }catch(e){ return false; } }); }
  function aheadOf(v){ try{ var b=v.buffered,c=v.currentTime; for(var i=0;i<b.length;i++) if(b.start(i)<=c+0.3&&b.end(i)>=c) return b.end(i)-c; }catch(e){} return 0; }
  function nextStart(v){ try{ var b=v.buffered,c=v.currentTime; for(var i=0;i<b.length;i++) if(b.start(i)>c) return b.start(i); }catch(e){} return null; }
  function seekable0(v){ try{ if(v.seekable.length) return v.seekable.start(0); }catch(e){} return 0; }
  function pow2(x){ var r=1; while(r*2<=x && r<16) r*=2; return r; }
  // YouTube's player keeps its own list of what it has loaded: once its buffer is cleared behind its back it never
  // fetches that part again. Its own API reloads the video from any second instead (new buffers, every piece again).
  function ytp(){ try{ var p=document.getElementById('movie_player'); return p&&p.loadVideoById&&p.getVideoData&&p.getVideoData().video_id?p:null; }catch(e){ return null; } }
  // On phones it plays a low quality by itself: ask it for the best one up to 1080p (4K would make a film several GB
  // and can't be fetched 16× as fast anyway).
  function ytBest(p){ try{ var l=p.getAvailableQualityLevels()||[], o=['hd1080','hd720','large','medium'];
    for(var i=0;i<o.length;i++) if(l.indexOf(o[i])>=0){ if(p.getPlaybackQuality()!==o[i]) p.setPlaybackQualityRange(o[i],o[i]); return; } }catch(e){} }
  // It may then jump to where the person was watching, so it is sent back to [from] through its own seekTo.
  function reload(from){
    var p=ytp(); if(!p) return false;
    from=Math.max(0,from);
    ytBest(p);
    try{ p.loadVideoById({videoId:p.getVideoData().video_id, startSeconds:from}); }catch(e){ return false; }
    fresh();
    var n=0, seeks=0;
    (function fix(){
      if(++n>16 || !H.rec) return;
      if(n<=8) ytBest(p);
      var v=H.v;
      if(v && v.readyState>=1 && Math.abs(v.currentTime-from)>2 && seeks<3){ seeks++; try{ p.seekTo(from,true); }catch(e){} }
      setTimeout(fix,250);
    })();
    return true;
  }
  function wipe(sb, cb){
    var k=sb.__kf, tries=0;
    (function go(){
      try{
        if(sb.updating){ if(++tries>80){ cb(); return; } setTimeout(go,50); return; }
        if(!sb.buffered.length){ cb(); return; }
        var end = isFinite(k.ms.duration)&&k.ms.duration>0 ? k.ms.duration+1 : 1e7;
        k.hide=1; k.done=cb; sb.remove(0, end);
        setTimeout(function(){ if(k.done===cb){ k.hide=0; k.done=null; cb(); } }, 3000);
      }catch(e){ k.hide=0; k.done=null; cb(); }
    })();
  }
  function wipeAll(cb){ var list=live(), n=list.length; if(!n){ cb(); return; } list.forEach(function(sb){ wipe(sb, function(){ if(--n==0) cb(); }); }); }
  // Players pick quality from how long their buffer lasts at the current speed: at 16× they think it runs dry and drop
  // to the lowest quality. While recording, the player sees 1× (and no speed changes); Hawk sets the real speed.
  var RD = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'playbackRate');
  function rate(v){ try{ return RD.get.call(v); }catch(e){ return 1; } }
  function setRate(v, r){ try{ if(rate(v)!==r) RD.set.call(v, r); }catch(e){} }
  function mask(v){
    if(!RD || v.__kfRate) return;
    v.__kfRate = { page: rate(v) };
    try{ Object.defineProperty(v, 'playbackRate', { configurable:true, enumerable:RD.enumerable,
      get: function(){ return this.__kfRate ? this.__kfRate.page : rate(this); },
      set: function(x){ if(this.__kfRate) this.__kfRate.page = +x || 1; else setRate(this, x); } }); }catch(e){ v.__kfRate = null; }
  }
  function unmask(v){ var m=v&&v.__kfRate; if(!m) return; v.__kfRate=null; try{ delete v.playbackRate; }catch(e){} setRate(v, m.page||1); }
  window.addEventListener('ratechange', function(e){ if(e.target && e.target.__kfRate) e.stopImmediatePropagation(); }, true);
  function play(v, r){ try{ v.muted=true; setRate(v, r); }catch(e){} if(v.paused&&!v.ended){ var p=v.play(); if(p&&p.catch) p.catch(function(){}); } }
  function hush(v){ try{ if(!v.paused) v.pause(); setRate(v, 1); }catch(e){} }
  function bind(v){
    if(H.bound===v) return; H.bound=v;
    if(H.muted===null) H.muted=v.muted;
    v.addEventListener('ended', function(){ if(H.rec && !H.hold) finishUp(); });
    // Real-time recording keeps only the moments the video really plays: buffering, seeking and pauses are skipped.
    ['waiting','seeking','pause','stalled'].forEach(function(ev){ v.addEventListener(ev, function(){ var r=H.recd; if(r&&r.state=='recording'&&H.bound===v) try{ r.pause(); }catch(e){} }); });
    v.addEventListener('playing', function(){ var r=H.recd; if(r&&r.state=='paused'&&H.bound===v) try{ r.resume(); }catch(e){} });
  }
  function finishUp(){
    if(H.ended) return; H.ended=true; H.hold=true;
    if(H.capMode){ capEnd(); return; }
    try{ H.v&&H.v.pause(); }catch(e){} say({t:'end'});
  }
  function fresh(){ var now=Date.now(); H.mode='fill'; H.growAt=now; H.lastAhead=0; H.stuck=0; H.lastAppend=now; }
  function startRec(cfg){
    H.bin = cfg.bin!==0; H.auto = !cfg.speed; H.fixed = cfg.speed || 4;
    H.hold=false; H.ended=false; H.fillTo=null; H.capMode=false; H.cap=0; H.maxR=16; H.dropAt=0; H.lastH=0;
    var v = H.v = best();
    if(!v){ say({t:'err', msg:'gone'}); return; }
    bind(v); mask(v); H.target=v.videoHeight||0;
    H.rec = true; fresh();
    say({t:'begin', title:document.title});
    // Hand over the setup pieces the player sent before Record, then make it fetch everything again from the start.
    live().forEach(function(sb){ var k=sb.__kf; say({t:'meta', id:k.id, kind:k.kind, mime:k.mime}); if(k.init) send(k,k.init,true); });
    if (isFinite(v.duration)) { if (!reload(seekable0(v))) { hush(v); wipeAll(function(){ try{ v.currentTime = seekable0(v); }catch(e){} fresh(); }); } }
    else play(v, 1);
  }
  // Real time: the video element's own picture and sound, recorded while it really plays. Each player = one part.
  function capStart(v){
    var st; try{ st = v.captureStream ? v.captureStream() : v.mozCaptureStream(); }catch(e){ say({t:'err', msg:'capture'}); return false; }
    var types=['video/mp4;codecs=avc1.640028,mp4a.40.2','video/mp4;codecs=avc1,mp4a.40.2','video/mp4','video/webm;codecs=h264,opus','video/webm;codecs=vp9,opus','video/webm;codecs=vp8,opus','video/webm'], mt='';
    for (var i=0;i<types.length;i++) try{ if(MediaRecorder.isTypeSupported(types[i])){ mt=types[i]; break; } }catch(e){}
    var r; try{ r = new MediaRecorder(st, mt ? { mimeType:mt, videoBitsPerSecond:8000000, audioBitsPerSecond:192000 } : undefined); }catch(e){ say({t:'err', msg:'capture'}); return false; }
    var part=++H.part, q=Promise.resolve();
    r.ondataavailable=function(e){ if(!e.data||!e.data.size) return; var d=e.data;
      q=q.then(function(){ return d.arrayBuffer(); }).then(function(b){ var u=new Uint8Array(b), out=new Uint8Array(16+u.length), dv=new DataView(out.buffer); dv.setUint32(0,part,true); out[4]=4; out.set(u,16); post(out); }); };
    r.onstop=function(){ q.then(function(){ if(H.capEnding) say({t:'capdone'}); }); };
    r.onerror=function(){ say({t:'err', msg:'capture'}); };
    say({t:'cap', part:part, mime:r.mimeType||mt});
    try{ r.start(1000); }catch(e){ say({t:'err', msg:'capture'}); return false; }
    H.recd=r; if(v.paused||v.readyState<3) try{ r.pause(); }catch(e){}
    return true;
  }
  function capEnd(){ H.capEnding=true; var r=H.recd; H.recd=null; if(r&&r.state!='inactive') try{ r.stop(); }catch(e){ say({t:'capdone'}); } else say({t:'capdone'}); }
  function startCapture(cfg){
    H.bin = cfg.bin!==0; H.capMode=true; H.capSec=0; H.capEnding=false; H.hold=false; H.ended=false;
    var v = H.v = H.v || best(); if(!v){ say({t:'err', msg:'gone'}); return; }
    bind(v); H.rec=true;
    try{ if(isFinite(v.duration) && v.currentTime>1) v.currentTime = seekable0(v); }catch(e){}
    if (capStart(v)) play(v, 1);
  }
  function stopRec(){
    if(H.capMode && H.recd) capEnd();
    H.rec=false; H.hold=false; H.fillTo=null; H.capMode=false;
    var v=H.v; if(v){ unmask(v); try{ if(H.muted!==null) v.muted=H.muted; }catch(e){} }
    H.muted=null;
  }
  setInterval(function(){
    if (!H.rec) return;
    var v=H.v;
    if(!v || !v.isConnected){ if(v) unmask(v); v=H.v=best(); if(!v) return; bind(v); if(!H.capMode) mask(v);
      if(H.capMode){ var o=H.recd; H.recd=null; if(o) try{ o.stop(); }catch(e){} capStart(v); play(v,1); } }
    var now=Date.now(), cur=v.currentTime, dur=v.duration, ahead=aheadOf(v), isLive=dur===Infinity, h=v.videoHeight||0;
    function tick(state, r){ say({t:'tick', cur:cur, dur:isFinite(dur)?dur:-1, live:isLive, start:seekable0(v), rate:r, auto:H.auto, ahead:ahead, state:state, h:h, capSec:H.capSec, title:document.title}); }
    if (H.capMode) {
      if (H.recd && H.recd.state=='recording') H.capSec+=0.5;
      // The video broke (its source is gone): keep what was recorded.
      if (v.error && H.capSec>0) { finishUp(); return; }
      if (v.paused && !v.ended && !H.hold) play(v,1);
      try{ v.muted=true; }catch(e){}
      if (v.readyState<3 && !v.paused) { if(!H.stallAt) H.stallAt=now; } else H.stallAt=0;
      tick(H.stallAt && now-H.stallAt>3000 ? 'wait' : 'rec', 1); return;
    }
    if (H.hold) { hush(v); tick('held', 1); return; }
    // A missed part counts as caught only once playback really went through it: a player that jumps elsewhere on
    // load (YouTube resumes where the person was watching) must not end the catch early.
    if (H.fillTo!=null && cur >= H.fillFrom-1 && cur <= H.fillTo) H.fillSeen=true;
    if (H.fillTo!=null && H.fillSeen && cur >= H.fillTo + 1) { H.fillTo=null; H.hold=true; hush(v); say({t:'filled'}); return; }
    if (H.fillTo!=null && !H.fillSeen && now-H.fillAt>25000) { H.fillTo=null; H.hold=true; hush(v); say({t:'filled'}); return; }
    // The player won't fetch that part (some stop once they have the last piece): leave it, don't hang.
    if (H.fillTo!=null && now-H.fillAt>12000 && now-H.lastAppend>12000) { H.fillTo=null; H.hold=true; hush(v); say({t:'filled'}); return; }
    if (ahead > H.lastAhead+0.25) H.growAt=now; H.lastAhead=ahead; if(ahead>H.cap) H.cap=ahead;
    if (h>H.target) H.target=h;
    var atEnd = isFinite(dur) && cur+ahead >= dur-0.4;
    // Pulse: let the site fill the player's buffer while paused (at 1×, so the player keeps full quality), then play
    // through it fast, and pause again before it runs dry. A slow internet only makes the pauses longer.
    // A chosen speed is the most it may go; the player's buffer decides how fast it safely can.
    var R = isLive ? 1 : Math.min(H.auto ? 16 : H.fixed, H.maxR, pow2(H.cap/4));
    // The quality just went down while playing fast: ease off (the site may not keep up). Only a new drop counts, not
    // a lower quality that stays (the site may simply offer no more), and after 20 s without one the speed comes back.
    if (!isLive && H.mode=='run' && h && H.lastH && h<H.lastH && h<H.target && now-H.dropAt>5000) { H.dropAt=now; H.maxR=Math.max(1,R/2); H.mode='fill'; H.growAt=now; }
    else if (H.maxR<16 && now-H.dropAt>20000) { H.maxR*=2; H.dropAt=now; }
    if (h) H.lastH=h;
    if (isLive) H.mode='run';
    else if (H.mode=='run') { if(!atEnd && ahead < R*2.5) { H.mode='fill'; H.growAt=now; } }
    else if (atEnd || ahead >= Math.max(R*4+2, 3) || (ahead >= R*2.5 && now-H.growAt>2500)) H.mode='run';
    // A player that loads only while playing (or a slow site): play at 1× meanwhile; the buffer then grows slowly.
    var nudge = H.mode=='fill' && now-H.growAt>6000;
    var r = H.mode=='run' ? R : 1;
    if (H.mode=='run' || nudge) play(v, r); else hush(v);
    try{ v.muted=true; }catch(e){}
    var playing = H.mode=='run' || nudge;
    // Stuck while playing: hop a small hole in the buffer, then nudge the player to fetch again.
    H.stuck = (playing && Math.abs(cur-H.lastCur)<0.01 && !v.ended) ? H.stuck+1 : 0; H.lastCur=cur;
    if (H.stuck==6 || (H.stuck>6 && H.stuck%30==0)) {
      var nb=nextStart(v);
      try{ if(nb!=null && nb-cur<3) v.currentTime=nb+0.05; else if(H.stuck>=30) v.currentTime=cur+0.1; }catch(e){}
    }
    if (isFinite(dur) && dur>0 && cur>=dur-0.5 && (H.stuck>=4 || v.ended)) { finishUp(); return; }
    var waiting = !atEnd && now-H.lastAppend>8000 && ahead<R*2.5;
    tick(waiting ? 'wait' : (H.mode=='fill' && !nudge ? 'load' : 'rec'), R);
  }, 500);
  N.addEventListener('message', function(e){
    var d = String(e.data||'');
    if (d=='probe') {
      var v=best();
      if(!v){ say({t:'cand', none:true}); return; }
      var src=v.currentSrc||v.src||'';
      say({t:'cand', dur:isFinite(v.duration)?v.duration:-1, live:v.duration===Infinity, w:v.videoWidth, h:v.videoHeight, area:area(v),
        playing:!v.paused&&v.currentTime>0, mse:src.indexOf('blob:')==0&&live().length>0, blob:src.indexOf('blob:')==0,
        src:src.indexOf('http')==0?src:'', drm:!!v.mediaKeys, title:document.title, top:window===window.top});
    } else if (d.indexOf('start:')==0) { try{ startRec(JSON.parse(d.slice(6))); }catch(x){}
    } else if (d.indexOf('capture:')==0) { try{ startCapture(JSON.parse(d.slice(8))); }catch(x){ say({t:'err', msg:'capture'}); }
    } else if (d.indexOf('grab:')==0) {
      // A blob made from a whole file (not a stream): read it straight from the page.
      var v=best(); if(!v){ say({t:'err',msg:'gone'}); return; }
      H.v=v; H.rec=true;
      fetch(v.currentSrc).then(function(r){ return r.arrayBuffer(); }).then(function(buf){
        H.bin=true; var u=new Uint8Array(buf), out=new Uint8Array(16+u.length); out[4]=3; out.set(u,16); post(out); H.rec=false; say({t:'end'});
      }).catch(function(){ say({t:'err', msg:'blob'}); });
    } else if (d.indexOf('fill:')==0) {
      var p=d.split(':'), from=+p[1], to=+p[2], v=H.v; if(!v) return;
      H.hold=false; H.ended=false; H.fillTo=to; H.fillFrom=from; H.fillSeen=false; H.fillAt=Date.now(); hush(v);
      var jump=function(){ try{ v.currentTime=from; }catch(x){} fresh(); };
      // Only a cleared buffer needs YouTube's reload; a part it dropped by itself it fetches again on a seek.
      if (p[3]=='1') { if (!reload(from)) wipeAll(jump); } else jump();
    } else if (d.indexOf('speed:')==0) {
      var s=+d.split(':')[1]||0; H.auto=!s; if(s) H.fixed=s;
    } else if (d=='stop') stopRec();
  });
})();
""".trimIndent()
    }
}

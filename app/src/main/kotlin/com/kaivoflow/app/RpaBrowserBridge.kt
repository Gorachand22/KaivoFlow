package com.kaivoflow.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import com.kaivoflow.core.browser.BrowserTab
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.web.BrowserPort
import com.kaivoflow.core.rpa.web.WebTab
import com.kaivoflow.feature.browser.BrowserLinks
import com.kaivoflow.feature.browser.engine.BrowserEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Connects the RPA's Browser automation to the built-in browser's engine. Flow tabs are real browser tabs (same
 * cookies, sign-ins, ad blocking and settings) that live in the background: they get a phone-sized layout so pages
 * render and lay out as they would on screen, without taking the screen. Lives in the app module so the RPA and
 * the browser stay independent of each other.
 */
@Singleton
class RpaBrowserBridge @Inject constructor(
    private val engine: BrowserEngine,
    @ApplicationContext private val context: Context,
) : BrowserPort {
    private val main = Handler(Looper.getMainLooper())
    /** Tabs flows opened (id → when), in opening order. */
    private val open = ConcurrentHashMap<String, Long>()

    /** Runs [block] on the main thread (WebViews only work there) and waits for its result. */
    private fun <T> onMain(timeoutMs: Long = 10_000, block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val done = CountDownLatch(1)
        var result: Result<T>? = null
        main.post { result = runCatching(block); done.countDown() }
        if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) throw RpaError("TimeoutError", "The browser didn't respond in time.")
        return result!!.getOrThrow()
    }

    override fun open(url: String, desktop: Boolean): String {
        val id = "rpa-" + UUID.randomUUID().toString().take(8)
        val now = System.currentTimeMillis()
        onMain {
            val view = engine.obtain(BrowserTab(id = id, url = url, desktopMode = desktop, openedAt = now, lastActiveAt = now))
            // A phone-sized layout without a window, so pages lay out (and can be captured) like on screen.
            val m = context.resources.displayMetrics
            view.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, m.widthPixels, m.heightPixels)
        }
        open[id] = now
        return id
    }

    override fun tabs(): List<WebTab> = open.entries.sortedBy { it.value }.mapNotNull { (id, _) ->
        if (engine.peek(id) == null) { open.remove(id); null } else WebTab(id, url(id), title(id))
    }

    override fun go(tabId: String, url: String) = onMain { engine.load(tabId, url) }

    override fun history(tabId: String, step: Int) = onMain {
        val v = engine.peek(tabId) ?: return@onMain
        when { step < 0 -> if (v.canGoBack()) v.goBack(); step > 0 -> if (v.canGoForward()) v.goForward(); else -> v.reload() }
    }

    override fun isLoading(tabId: String): Boolean = engine.isLoading(tabId)
    override fun url(tabId: String): String = onMain { engine.urlOf(tabId).orEmpty() }
    override fun title(tabId: String): String = onMain { engine.peek(tabId)?.title.orEmpty() }

    override fun script(tabId: String, script: String, timeoutMs: Long): String? {
        if (engine.peek(tabId) == null) return null
        val done = CountDownLatch(1)
        var result: String? = null
        main.post { engine.evaluate(tabId, script) { r -> result = r; done.countDown() } }
        return if (done.await(timeoutMs, TimeUnit.MILLISECONDS)) result else null
    }

    override fun close(tabId: String) {
        open.remove(tabId)
        onMain { engine.destroy(tabId) }
    }

    override fun screenshot(tabId: String, path: String, area: IntArray?) {
        val full: Bitmap = onMain { engine.capture(tabId) } ?: throw RpaError("ScreenshotError", "The page has nothing to show yet.")
        val out = if (area == null) full else {
            val l = area[0].coerceIn(0, full.width - 1); val t = area[1].coerceIn(0, full.height - 1)
            Bitmap.createBitmap(full, l, t, area[2].coerceIn(1, full.width - l), area[3].coerceIn(1, full.height - t))
        }
        File(path).parentFile?.mkdirs()
        FileOutputStream(path).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    override fun record(url: String, pickOnly: Boolean, onEvent: (String) -> Unit, onEnd: (Boolean) -> Unit): Boolean {
        com.kaivoflow.feature.browser.RpaRecordingLink.pending = com.kaivoflow.feature.browser.RpaRecordingLink.Request(
            url = url,
            script = { bridge -> com.kaivoflow.core.rpa.web.WebScripts.recorder(bridge) },
            pickScript = com.kaivoflow.core.rpa.web.WebScripts.recorderMode("Pick"),
            stopScript = com.kaivoflow.core.rpa.web.WebScripts.RECORDER_STOP,
            holdScript = com.kaivoflow.core.rpa.web.WebScripts.RECORDER_HOLD,
            pickOnly = pickOnly,
            onEvent = { json -> main.post { onEvent(json) } },
            onEnd = { save -> main.post { onEnd(save) } },
        )
        show(url)
        return true
    }

    override fun recordCommand(script: String) { main.post { com.kaivoflow.feature.browser.RpaRecordingLink.session?.run(script) } }

    override fun recordStop() { main.post { com.kaivoflow.feature.browser.RpaRecordingLink.session?.end(true) } }

    override fun show(url: String) {
        context.startActivity(Intent(context, MainActivity::class.java).putExtra(BrowserLinks.EXTRA_URL, url)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RpaBrowserModule {
    @Binds abstract fun bindBrowserPort(bridge: RpaBrowserBridge): BrowserPort
}

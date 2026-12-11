package com.kaivoflow.feature.browser

import com.kaivoflow.feature.browser.engine.SnifferScript

/**
 * How the RPA studio records a website in this browser without the two knowing each other: the app module leaves
 * a [Request] here and opens the browser on its address; the browser picks it up, runs the request's recorder
 * script in that tab's pages and passes each recorded action on. The RPA's own recorder panel floats over the
 * browser; it reaches back through [session] to act in the page or end the recording.
 */
object RpaRecordingLink {
    /**
     * [script] builds the page recorder for the page-to-app bridge named by its argument; [pickScript] makes the
     * next tap pick one element ([pickOnly]: that element is the whole result, with a small "tap the element" bar);
     * [stopScript] stops it. [onEvent] gets each recorded action (JSON); [onEnd] gets true for Finish, false for Cancel.
     */
    class Request(
        val url: String,
        val script: (bridge: String) -> String,
        val pickScript: String,
        val stopScript: String,
        /** Opens the element menu when the browser itself saw a long press (pictures, videos). */
        val holdScript: String? = null,
        val pickOnly: Boolean,
        val onEvent: (String) -> Unit,
        val onEnd: (Boolean) -> Unit,
    )

    /** A recording the browser is running: runs a script in the recorded page, or ends it. */
    interface Session {
        fun run(script: String)
        fun end(save: Boolean)
    }

    @Volatile var pending: Request? = null
    @Volatile var session: Session? = null
    /** The tab the last recording used: the next recording opens there instead of adding a tab each time. */
    @Volatile var lastTabId: String? = null

    internal val bridge: String get() = SnifferScript.BRIDGE
}

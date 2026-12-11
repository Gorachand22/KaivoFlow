package com.kaivoflow.feature.rpa.device.recorder

import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.kaivoflow.core.design.KaivoTheme

/**
 * Windows floating over other apps (accessibility overlays, so no extra permission). Compose content gets the
 * lifecycle an activity would normally give it.
 */
internal class Overlays(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val owner = Owner().also { it.start() }
    private val shown = LinkedHashSet<View>()

    fun params(width: Int, height: Int, gravity: Int, touchable: Boolean = true, focusable: Boolean = false) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    ).apply {
        this.gravity = gravity
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
    }

    fun add(view: View, p: WindowManager.LayoutParams) { runCatching { wm.addView(view, p); shown += view } }

    fun update(view: View, p: WindowManager.LayoutParams) { if (view in shown) runCatching { wm.updateViewLayout(view, p) } }

    fun remove(view: View?) { if (view != null && shown.remove(view)) runCatching { wm.removeView(view) } }

    /** A window drawing [content] in KaivoFlow's theme. */
    fun compose(content: @Composable () -> Unit): ComposeView = ComposeView(context).apply {
        setViewTreeLifecycleOwner(owner)
        setViewTreeSavedStateRegistryOwner(owner)
        setViewTreeViewModelStoreOwner(owner)
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent { KaivoTheme { content() } }
    }

    fun closeAll() {
        shown.toList().forEach(::remove)
        owner.stop()
    }

    private class Owner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        override val viewModelStore = ViewModelStore()
        fun start() { saved.performRestore(null); registry.currentState = Lifecycle.State.RESUMED }
        fun stop() { registry.currentState = Lifecycle.State.DESTROYED; viewModelStore.clear() }
    }

    companion object {
        const val WRAP = WindowManager.LayoutParams.WRAP_CONTENT
        const val FILL = WindowManager.LayoutParams.MATCH_PARENT
        const val TOP = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        const val BOTTOM = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
    }
}

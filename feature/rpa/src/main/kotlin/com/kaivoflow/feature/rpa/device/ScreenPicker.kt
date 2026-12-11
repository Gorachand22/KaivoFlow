package com.kaivoflow.feature.rpa.device

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.ui.Bounds
import com.kaivoflow.core.rpa.ui.UiFinder
import com.kaivoflow.core.rpa.ui.UiNode
import com.kaivoflow.core.rpa.ui.UiScreen
import com.kaivoflow.feature.rpa.device.recorder.Overlays
import com.kaivoflow.feature.rpa.ui.RpaType

/** What the person picked: the screen it was on and the element (with its ancestors in [screen]). */
data class PickResult(val screen: UiScreen, val node: UiNode)

/**
 * Picking one element (or a picture) on another app's screen, over that app. A glass card at the top asks to open
 * the right screen and tap Pick; then the person touches the element (the red box follows the finger, its kind
 * on a tag) and a card at the bottom shows what was picked, with Bigger (its container), Again and Use it. For a
 * picture, the person drags a box instead. Cancel gives null.
 */
@SuppressLint("ClickableViewAccessibility")
object ScreenPicker {
    private var service: ScreenService? = null
    private var overlays: Overlays? = null
    private var bar: View? = null
    private var layer: View? = null
    private var card: View? = null
    private var onResult: ((PickResult?) -> Unit)? = null
    private var onBox: ((Bounds?) -> Unit)? = null

    /** What the cards show. */
    private sealed interface Card {
        data class Element(val name: String, val detail: String, val canBigger: Boolean) : Card
        data class Picture(val width: Int, val height: Int) : Card
    }
    private var cardState by mutableStateOf<Card?>(null)
    private var barText by mutableStateOf("")
    private var picking by mutableStateOf(true)

    private var screen: UiScreen? = null
    private var chosen: UiNode? = null
    private var box: Bounds? = null

    val isActive: Boolean get() = bar != null

    fun start(s: ScreenService, result: (PickResult?) -> Unit) {
        open(s)
        onResult = result
        picking = true
        barText = "Open the screen with the element, then tap Pick."
        showBar()
    }

    /** Image capture: the person drags a box around a picture; [result] gets the box (null when cancelled). */
    fun startBox(s: ScreenService, result: (Bounds?) -> Unit) {
        open(s)
        onBox = result
        picking = false
        barText = "Open the screen with the picture, then tap Capture."
        showBar()
    }

    private fun open(s: ScreenService) {
        stop()
        service = s
        overlays = Overlays(s)
        cardState = null
    }

    fun stop() {
        overlays?.closeAll()
        overlays = null; bar = null; layer = null; card = null
    }

    private fun finish(result: PickResult?) {
        val cb = onResult
        val boxCb = onBox
        stop(); onResult = null; onBox = null; service = null
        cb?.invoke(result)
        if (result == null) boxCb?.invoke(null)
    }

    private fun finishBox(b: Bounds) {
        val cb = onBox
        stop(); onResult = null; onBox = null; service = null
        cb?.invoke(b)
    }

    // region The cards

    private fun showBar() {
        val o = overlays ?: return
        val view = o.compose { PickerBar() }
        bar = view
        o.add(view, o.params(Overlays.WRAP, Overlays.WRAP, Overlays.TOP).apply { y = dp(40) })
    }

    @Composable
    private fun PickerBar() {
        val c = KaivoTheme.colors
        GlassCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(c.royalGold.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    Icon(if (picking) Icons.Rounded.TouchApp else Icons.Rounded.Crop, null, tint = c.royalGold, modifier = Modifier.size(21.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (picking) "Pick an element" else "Capture a picture", style = RpaType.bodyStrong, color = c.inkPrimary)
                    Text(barText, style = RpaType.caption, color = c.inkSecondary)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CardButton("Cancel", Modifier.weight(1f)) { finish(null) }
                CardButton(if (picking) "Pick" else "Capture", Modifier.weight(1.3f), primary = true) { if (picking) beginPicking() else beginBox() }
            }
        }
    }

    /** Shows the card on the side away from [over] (what was picked), so it never covers it. */
    private fun showCard(state: Card, over: Bounds? = null) {
        val o = overlays ?: return
        cardState = state
        val h = service?.resources?.displayMetrics?.heightPixels ?: 0
        val top = over != null && over.centerY > h / 2
        val p = o.params(Overlays.WRAP, Overlays.WRAP, if (top) Overlays.TOP else Overlays.BOTTOM).apply { y = dp(if (top) 40 else 36) }
        val view = card
        if (view == null) {
            val v = o.compose { PickedCard() }
            card = v
            o.add(v, p)
        } else o.update(view, p)
    }

    @Composable
    private fun PickedCard() {
        val c = KaivoTheme.colors
        when (val st = cardState) {
            is Card.Element -> GlassCard {
                Row(verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(st.name, style = RpaType.bodyStrong, color = c.inkPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(st.detail, style = RpaType.caption, color = c.inkSecondary)
                    }
                    Icon(androidx.compose.material.icons.Icons.Rounded.Close, "Cancel", tint = c.inkSecondary,
                        modifier = Modifier.size(34.dp).clip(androidx.compose.foundation.shape.CircleShape).clickable { finish(null) }.padding(6.dp))
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (st.canBigger) CardButton("Bigger", Modifier.weight(1f)) { bigger() }
                    CardButton("Again", Modifier.weight(1f)) { again() }
                    CardButton("Use it", Modifier.weight(1.2f), primary = true) { screen?.let { sc -> chosen?.let { n -> finish(PickResult(sc, n)) } } }
                }
            }
            is Card.Picture -> GlassCard {
                Text("Picture ${st.width} × ${st.height}", style = RpaType.bodyStrong, color = c.inkPrimary)
                Text("Keep it small and distinctive: just the icon or button.", style = RpaType.caption, color = c.inkSecondary)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CardButton("Again", Modifier.weight(1f)) { beginBox() }
                    CardButton("Cancel", Modifier.weight(1f)) { finish(null) }
                    CardButton("Use it", Modifier.weight(1.2f), primary = true) { box?.let(::finishBox) }
                }
            }
            null -> {}
        }
    }

    @Composable
    private fun GlassCard(content: @Composable () -> Unit) {
        val c = KaivoTheme.colors
        val shape = RoundedCornerShape(24.dp)
        Column(
            Modifier.fillMaxWidth(0.94f).widthIn(max = 520.dp).padding(vertical = 4.dp).shadow(18.dp, shape).clip(shape)
                .background(c.surfaceElevated).background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.09f), Color.Transparent)))
                .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.34f), Color(0x33F3C677))), shape).padding(16.dp),
        ) { content() }
    }

    @Composable
    private fun CardButton(text: String, modifier: Modifier, primary: Boolean = false, onClick: () -> Unit) {
        val c = KaivoTheme.colors
        val shape = RoundedCornerShape(14.dp)
        Box(
            modifier.clip(shape).background(if (primary) c.royalGold else Color.White.copy(alpha = 0.08f))
                .border(1.dp, if (primary) Color.Transparent else Color.White.copy(alpha = 0.18f), shape).clickable(onClick = onClick).padding(vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) { Text(text, style = RpaType.label.copy(fontWeight = FontWeight.SemiBold), color = if (primary) Color.Black else c.inkPrimary, maxLines = 1) }
    }

    // endregion

    // region Picking

    /** Full-screen layer: the red box follows the finger over the element; lifting picks it. */
    private fun beginPicking() {
        val s = service ?: return
        val sc = runCatching { s.snapshot(fresh = false) }.getOrNull()
        if (sc == null) { barText = "This screen can't be read. Try again in a moment."; return }
        screen = sc
        bar?.visibility = View.GONE
        overlays?.remove(card); card = null; cardState = null
        val outline = Outline(s)
        outline.setOnTouchListener { _, e ->
            val node = UiFinder.target(sc.root, e.rawX.toInt(), e.rawY.toInt())
            outline.box = node?.bounds; outline.tag = node?.let { tagOf(it) }.orEmpty()
            outline.invalidate()
            if (e.action == MotionEvent.ACTION_UP && node != null) choose(node)
            true
        }
        overlays?.remove(layer)
        layer = outline
        overlays?.add(outline, overlays!!.params(Overlays.FILL, Overlays.FILL, Gravity.TOP or Gravity.START))
    }

    private fun choose(node: UiNode) {
        val sc = screen ?: return
        chosen = node
        (layer as? Outline)?.let { it.box = node.bounds; it.tag = tagOf(node); it.invalidate(); it.setOnTouchListener(null) }
        val parent = UiFinder.ancestors(sc.root, node).lastOrNull { !it.bounds.isEmpty && it !== sc.root }
        val detail = listOfNotNull(UiFinder.kindName(node), node.id.takeIf { it.isNotBlank() }?.let { "id $it" }, "${node.bounds.width} × ${node.bounds.height}").joinToString(" · ")
        showCard(Card.Element(UiFinder.nameFor(node, sc.width), detail, canBigger = parent != null), node.bounds)
    }

    private fun bigger() {
        val sc = screen ?: return
        val node = chosen ?: return
        UiFinder.ancestors(sc.root, node).lastOrNull { !it.bounds.isEmpty && it !== sc.root }?.let(::choose)
    }

    private fun again() {
        overlays?.remove(card); card = null; cardState = null
        beginPicking()
    }

    private fun tagOf(n: UiNode): String {
        val what = n.displayName.replace('\n', ' ').trim()
        return UiFinder.kindName(n) + if (what.isBlank()) "" else " · $what"
    }

    /** Full-screen layer for a picture: drag to draw the box; lifting the finger shows the card. */
    private fun beginBox() {
        val s = service ?: return
        bar?.visibility = View.GONE
        overlays?.remove(card); card = null; cardState = null
        val outline = Outline(s)
        var startX = 0; var startY = 0
        outline.setOnTouchListener { _, e ->
            val x = e.rawX.toInt(); val y = e.rawY.toInt()
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { startX = x; startY = y }
                else -> {
                    val b = Bounds(minOf(startX, x), minOf(startY, y), maxOf(startX, x), maxOf(startY, y))
                    outline.box = b; outline.tag = "${b.width} × ${b.height}"
                    outline.invalidate()
                    if (e.action == MotionEvent.ACTION_UP && b.width >= 12 && b.height >= 12) {
                        box = b; outline.setOnTouchListener(null); showCard(Card.Picture(b.width, b.height), b)
                    }
                }
            }
            true
        }
        overlays?.remove(layer)
        layer = outline
        overlays?.add(outline, overlays!!.params(Overlays.FILL, Overlays.FILL, Gravity.TOP or Gravity.START))
    }

    private fun dp(v: Int): Int = ((service?.resources?.displayMetrics?.density ?: 3f) * v).toInt()

    /** The red box with its tag, over a light veil so the person sees they're picking. */
    private class Outline(ctx: Context) : View(ctx) {
        var box: Bounds? = null
        var tag: String = ""
        private val d = ctx.resources.displayMetrics.density
        private val veil = Paint().apply { color = 0x26000000 }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d; color = RED }
        private val fill = Paint().apply { color = 0x24E5484D }
        private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RED }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 12.5f * d; typeface = Typeface.DEFAULT_BOLD }
        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), veil)
            val b = box ?: return
            val at = IntArray(2).also(::getLocationOnScreen)
            val r = RectF((b.left - at[0]).toFloat(), (b.top - at[1]).toFloat(), (b.right - at[0]).toFloat(), (b.bottom - at[1]).toFloat())
            canvas.drawRoundRect(r, 4 * d, 4 * d, fill)
            canvas.drawRoundRect(r, 4 * d, 4 * d, stroke)
            if (tag.isNotBlank()) {
                val label = if (tag.length > 34) tag.take(33) + "…" else tag
                val w = text.measureText(label) + 16 * d
                val top = if (r.top - 28 * d > 24 * d) r.top - 28 * d else r.bottom + 4 * d
                val left = r.left.coerceIn(4 * d, (width - w - 4 * d).coerceAtLeast(4 * d))
                canvas.drawRoundRect(RectF(left, top, left + w, top + 24 * d), 6 * d, 6 * d, chip)
                canvas.drawText(label, left + 8 * d, top + 12 * d - (text.descent() + text.ascent()) / 2, text)
            }
        }
        companion object { const val RED = 0xFFE5484D.toInt() }
    }

    // endregion
}

package com.kaivoflow.feature.rpa.panels

import com.kaivoflow.feature.rpa.ui.RpaDialog
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.core.rpa.ui.RpaImage
import com.kaivoflow.feature.rpa.ui.EmptyHint
import com.kaivoflow.feature.rpa.ui.RpaButton
import com.kaivoflow.feature.rpa.ui.RpaType
import com.kaivoflow.feature.rpa.ui.SectionLabel
import java.io.File

/**
 * The Images pane: pictures captured from screens for If image, Wait for image and Tap image. "Capture" opens the
 * app; the person drags a box around the picture. Tapping one renames or deletes it.
 */
@Composable
fun ImagesPanel(
    images: List<RpaImage>,
    accessOn: Boolean,
    onCapture: () -> Unit,
    onAllow: () -> Unit,
    onRename: (RpaImage) -> Unit,
    onDelete: (RpaImage) -> Unit,
    usesOf: (String) -> Int,
) {
    val c = KaivoTheme.colors
    var editing by remember { mutableStateOf<RpaImage?>(null) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (!accessOn) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.statusWarning.copy(alpha = 0.12f)).border(1.dp, c.statusWarning.copy(alpha = 0.5f), RoundedCornerShape(14.dp)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Switch on KaivoFlow's accessibility service to capture pictures from other apps.", style = RpaType.secondary, color = c.inkPrimary, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                RpaButton("Allow", onAllow, primary = true)
            }
            Spacer(Modifier.height(10.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("${images.size} image${if (images.size == 1) "" else "s"}", Modifier.weight(1f))
            RpaButton("+ Capture image", onCapture, primary = true)
        }
        Spacer(Modifier.height(8.dp))
        if (images.isEmpty()) EmptyHint("No images yet", "Tap Capture, open the app, tap Capture again, then drag a box around an icon or button.", "image")
        else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(images, key = { it.id }) { img ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceCard).border(1.dp, c.hairline, RoundedCornerShape(14.dp)).clickable { editing = img }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ImageThumb(img, 56)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(img.name, style = RpaType.body, color = c.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${img.width} × ${img.height} px", style = RpaType.caption, color = c.inkMuted)
                    }
                }
            }
        }
    }
    editing?.let { img ->
        var name by remember(img.id) { mutableStateOf(img.name) }
        val uses = usesOf(img.id)
        RpaDialog(onDismissRequest = { editing = null }) {
            Column(Modifier.clip(RoundedCornerShape(20.dp)).background(c.surfaceCard).padding(20.dp)) {
                Box(Modifier.fillMaxWidth().heightIn(max = 220.dp), contentAlignment = Alignment.Center) { ImageThumb(img, 180) }
                Spacer(Modifier.height(12.dp))
                SectionLabel("Name")
                Box(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(10.dp)).background(c.canvasVoid).border(1.dp, c.hairline, RoundedCornerShape(10.dp)).padding(12.dp)) {
                    BasicTextField(name, { name = it }, singleLine = true, textStyle = RpaType.body.copy(color = c.inkPrimary), cursorBrush = SolidColor(c.royalGold), modifier = Modifier.fillMaxWidth())
                }
                Text(if (uses > 0) "Used by $uses step${if (uses == 1) "" else "s"}." else "No step uses it yet.", style = RpaType.caption, color = c.inkMuted, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RpaButton("Delete", { onDelete(img); editing = null })
                    Spacer(Modifier.weight(1f))
                    RpaButton("Save", { onRename(img.copy(name = name.trim().ifBlank { img.name })); editing = null }, primary = true)
                }
            }
        }
    }
}

/** A captured image, or an image icon when its file is missing. */
@Composable
fun ImageThumb(img: RpaImage, size: Int) {
    val c = KaivoTheme.colors
    val bitmap = remember(img.file) { img.file.takeIf { File(it).isFile }?.let { runCatching { BitmapFactory.decodeFile(it)?.asImageBitmap() }.getOrNull() } }
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(10.dp)).background(c.canvasVoid).border(1.dp, c.hairline, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap, img.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(3.dp))
        else Icon(Icons.Rounded.Image, null, tint = c.royalGold, modifier = Modifier.size((size / 2).dp))
    }
}

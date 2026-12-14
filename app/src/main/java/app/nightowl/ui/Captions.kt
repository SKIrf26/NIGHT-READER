package app.nightowl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ClosedCaptionOff
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.BookKind
import app.nightowl.core.playback.PlaybackHub
import kotlin.math.roundToInt

private val captionSizes = listOf(17.sp, 22.sp, 28.sp)

/** True while the reader is on screen: it has its own CC button, so the floating pill stays out of the text. */
object ReaderOnScreen { var open by androidx.compose.runtime.mutableStateOf(false) }
private val captionSizeNames = listOf("Small", "Medium", "Large")

/** True when the book that's loaded is read aloud (so it has text to caption). */
@Composable
private fun readAloudLoaded(): Boolean {
    val now by PlaybackHub.now.collectAsStateWithLifecycle()
    val id = now.bookId ?: return false
    return Library.get(id)?.kind == BookKind.EBOOK
}

fun toggleCaptions() {
    val id = PlaybackHub.now.value.bookId
    val kind = id?.let { Library.get(it)?.kind }
    if (kind == BookKind.AUDIO && !Prefs.settings.value.captionsOn) {
        UiEvents.snackbar.tryEmit("Captions work for books read aloud (EPUB, PDF, MOBI…). Audiobooks have no text to show.")
        return
    }
    Prefs.update { it.copy(captionsOn = !it.captionsOn) }
    UiEvents.snackbar.tryEmit(if (Prefs.settings.value.captionsOn) "Captions on" else "Captions off")
}

/** CC button for top bars: filled when captions are on. */
@Composable
fun CaptionButton(tint: Color = LocalContentColor.current) {
    val s by Prefs.settings.collectAsStateWithLifecycle()
    IconButton(onClick = { toggleCaptions() }) {
        Icon(
            if (s.captionsOn) Icons.Default.ClosedCaption else Icons.Default.ClosedCaptionOff,
            if (s.captionsOn) "Turn captions off" else "Turn captions on",
            tint = if (s.captionsOn) MoonGold else tint,
        )
    }
}

/**
 * Floats over every screen. While a book is being read aloud:
 *  - captions on: a dark box with the sentence being spoken, the current word highlighted,
 *    plus its own size and close buttons; drag the handle to move it up or down.
 *  - captions off: a small CC pill in the corner, so turning them back on is always one tap.
 */
@Composable
fun BoxScope.CaptionOverlay(bottomPad: Int = 88) {
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val line by PlaybackHub.caption.collectAsStateWithLifecycle()
    val now by PlaybackHub.now.collectAsStateWithLifecycle()
    if (!readAloudLoaded()) return
    val density = LocalDensity.current
    var drag by remember { mutableFloatStateOf(0f) }
    val liftPx = with(density) { s.captionLift.dp.toPx() } + drag

    if (!s.captionsOn) {
        if (ReaderOnScreen.open) return
        Box(
            Modifier.align(Alignment.BottomStart).navigationBarsPadding()
                .padding(start = 12.dp, bottom = (bottomPad + 8).dp)
                .background(Color(0xCC111118), RoundedCornerShape(50))
                .clickable { toggleCaptions() }
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.ClosedCaptionOff, "Turn captions on", tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("CC", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
        return
    }

    Column(
        Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
            .padding(start = 12.dp, end = 12.dp, bottom = bottomPad.dp)
            .offset { IntOffset(0, -liftPx.roundToInt()) }
            .widthIn(max = 640.dp).fillMaxWidth()
            .background(Color(0xE6101016), RoundedCornerShape(16.dp))
            .padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.DragHandle, "Drag to move captions", tint = Color(0x99FFFFFF),
                modifier = Modifier.size(28.dp).pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragEnd = {
                            val dp = (Prefs.settings.value.captionLift + drag / density.density).roundToInt().coerceIn(0, 600)
                            drag = 0f
                            Prefs.update { it.copy(captionLift = dp) }
                        },
                    ) { change, dy -> change.consume(); drag -= dy }
                })
            Text(if (now.isPlaying) "Captions" else "Captions · paused", color = Color(0x99FFFFFF), fontSize = 12.sp,
                modifier = Modifier.weight(1f).padding(start = 4.dp))
            IconButton(onClick = { Prefs.update { it.copy(captionSize = (it.captionSize + 1) % captionSizes.size) } }) {
                Icon(Icons.Default.TextFields, "Caption size: ${captionSizeNames[s.captionSize.coerceIn(0, 2)]}. Tap to change",
                    tint = Color.White)
            }
            IconButton(onClick = { toggleCaptions() }) { Icon(Icons.Default.Close, "Turn captions off", tint = Color.White) }
        }
        val l = line
        val size = captionSizes[s.captionSize.coerceIn(0, 2)]
        val text = if (l == null) buildAnnotatedString { append("Press play and the words will appear here.") }
        else buildAnnotatedString {
            if (l.wordStart >= 0 && l.wordEnd > l.wordStart) {
                append(l.text.substring(0, l.wordStart))
                withStyle(SpanStyle(color = MoonGold, fontWeight = FontWeight.Bold)) { append(l.text.substring(l.wordStart, l.wordEnd)) }
                append(l.text.substring(l.wordEnd))
            } else append(l.text)
        }
        Text(
            text, color = if (l == null) Color(0xAAFFFFFF) else Color.White, fontSize = size,
            lineHeight = size * 1.3f, textAlign = TextAlign.Start, maxLines = 6,
            modifier = Modifier.padding(end = 10.dp),
        )
        Spacer(Modifier.height(2.dp))
    }
}

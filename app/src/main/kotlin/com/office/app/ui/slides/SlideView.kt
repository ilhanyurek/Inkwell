package com.office.app.ui.slides

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.office.core.docx.LayoutItem
import com.office.core.pptx.Presentation
import com.office.core.pptx.Slide
import com.office.core.pptx.SlideShape
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext

/** Draws slides beside the main thread and keeps the pictures of those that were looked at last. */
class SlideImages {
    /** A slide told apart by what it is and not by how it looks: those that are alike are drawn twice at worst. */
    private class Key(val slide: Slide, val width: Int) {
        override fun equals(other: Any?) = other is Key && other.slide === slide && other.width == width
        override fun hashCode() = System.identityHashCode(slide) * 31 + width
    }

    private val pictures = SlidePictures()
    private val kept = object : LruCache<Key, Bitmap>(room()) {
        override fun sizeOf(key: Key, value: Bitmap) = value.allocationByteCount
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val lane = Dispatchers.Default.limitedParallelism(2)

    fun ready(slide: Slide, width: Int): Bitmap? = kept.get(Key(slide, width))

    suspend fun draw(pres: Presentation, slide: Slide, width: Int): Bitmap? = ready(slide, width) ?: withContext(lane) {
        ready(slide, width) ?: runCatching { SlideRenderer.thumbnail(pres, slide, width, pictures) }.getOrNull()?.also { kept.put(Key(slide, width), it) }
    }

    private companion object {
        fun room(): Int = (Runtime.getRuntime().maxMemory() / 6).coerceIn(32L shl 20, 128L shl 20).toInt()
    }
}

/** How far a slide is enlarged, and which part of it is seen. */
@Stable
class SlideZoom {
    var scale by mutableFloatStateOf(1f)
        private set
    var shift by mutableStateOf(Offset.Zero)
        private set
    val zoomed: Boolean get() = scale > 1.01f

    fun change(by: Float, pan: Offset, around: Offset, size: Size) {
        val next = (scale * by).coerceIn(1f, MOST)
        val moved = around - (around - shift) * (next / scale) + pan
        scale = next
        shift = Offset(moved.x.coerceIn(size.width * (1 - next), 0f), moved.y.coerceIn(size.height * (1 - next), 0f))
    }

    fun reset() { scale = 1f; shift = Offset.Zero }

    private companion object { const val MOST = 6f }
}

/** Two fingers enlarge what is shown, one finger moves it while it is enlarged; everything else is left to the pages around it. */
fun Modifier.slideZoom(zoom: SlideZoom): Modifier = pointerInput(zoom) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            val fingers = event.changes.count { it.pressed }
            if (fingers > 1 || fingers == 1 && zoom.zoomed) {
                val by = if (fingers > 1) event.calculateZoom() else 1f
                val pan = event.calculatePan()
                if (by != 1f || pan != Offset.Zero) {
                    zoom.change(by, pan, event.calculateCentroid(useCurrent = false).let { if (it == Offset.Unspecified) Offset.Zero else it }, Size(size.width.toFloat(), size.height.toFloat()))
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            }
        } while (event.changes.any { it.pressed })
    }
}.pointerInput(zoom) {
    detectTapGestures(onDoubleTap = { at -> if (zoom.zoomed) zoom.reset() else zoom.change(2.5f, Offset.Zero, at, Size(size.width.toFloat(), size.height.toFloat())) })
}

/** A slide as wide as its place. Its text can be read by those who listen to it, and touched when [onTextBoxClick] is there. */
@Composable
fun SlideView(
    images: SlideImages,
    pres: Presentation,
    slide: Slide,
    modifier: Modifier,
    thumbnail: Boolean = false,
    zoom: SlideZoom? = null,
    onTextBoxClick: ((SlideShape.TextBox) -> Unit)? = null,
) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier.aspectRatio(pres.aspectRatio).background(Color.White).clipToBounds().then(if (zoom != null) Modifier.slideZoom(zoom) else Modifier)) {
        val width = with(density) { maxWidth.toPx() }
        // An enlarged slide is drawn again with more dots, but not for every step of the fingers.
        val finer by remember(zoom) { derivedStateOf { val s = zoom?.scale ?: 1f; if (s > 2.2f) 3 else if (s > 1.2f) 2 else 1 } }
        val dots = (width * finer).roundToInt().coerceIn(1, MOST_DOTS)
        // Until the new one is there, the picture from before the change is seen.
        var image by remember { mutableStateOf<ImageBitmap?>(null) }
        val ready = remember(slide, dots) { images.ready(slide, dots)?.asImageBitmap() }
        LaunchedEffect(slide, dots) { images.draw(pres, slide, dots)?.let { image = it.asImageBitmap() } }

        Box(
            Modifier.fillMaxSize().then(
                if (zoom == null) Modifier
                else Modifier.graphicsLayer { transformOrigin = TransformOrigin(0f, 0f); scaleX = zoom.scale; scaleY = zoom.scale; translationX = zoom.shift.x; translationY = zoom.shift.y },
            ),
        ) {
            (ready ?: image)?.let { Image(it, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
            if (thumbnail) return@Box
            val emu = width / pres.width
            for (shape in slide.shapes) {
                val words = when (shape) {
                    is SlideShape.TextBox -> shape.text
                    is SlideShape.Table -> shape.layout.rows.joinToString("\n") { r -> r.cells.joinToString("  ") { c -> c.items.filterIsInstance<LayoutItem.Para>().joinToString("\n") { it.text } } }
                    else -> ""
                }
                val touch = onTextBoxClick?.takeIf { shape is SlideShape.TextBox && shape.shapeId != null }
                if (words.isBlank() && touch == null) continue
                val f = shape.frame
                val placed = Modifier.offset { IntOffset((f.x * emu).roundToInt(), (f.y * emu).roundToInt()) }
                    .size(with(density) { (f.width * emu).toDp() }, with(density) { (f.height * emu).toDp() })
                    .graphicsLayer { rotationZ = f.turned }
                Box(
                    placed
                        .then(if (touch != null) Modifier.border(1.dp, MaterialTheme.colorScheme.primary).clickable { touch(shape as SlideShape.TextBox) } else Modifier)
                        .semantics { if (words.isNotBlank()) text = AnnotatedString(words) },
                )
            }
        }
    }
}

/** No picture of a slide is wider than this. */
private const val MOST_DOTS = 3200

package com.apkdomusico.tabs

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.apkdomusico.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.floor

/** PDF aberto com o PdfRenderer do Android. As páginas viram imagens sob demanda (com cache). */
class PdfDoc private constructor(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) {
    val count: Int = renderer.pageCount

    /** Altura / largura de cada página. */
    val ratios: FloatArray = FloatArray(count) { i ->
        val page = renderer.openPage(i)
        try {
            if (page.width > 0) page.height.toFloat() / page.width else 1.414f
        } finally {
            page.close()
        }
    }

    private val mutex = Mutex()
    private var closed = false
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    suspend fun render(index: Int, width: Int): Bitmap? = withContext(Dispatchers.Default) {
        val w = width.coerceIn(1, 2400)
        val key = "$index@$w"
        mutex.withLock {
            if (closed) return@withLock null
            cache.get(key) ?: run {
                val h = (w * ratios[index]).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                val page = renderer.openPage(index)
                try {
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                } finally {
                    page.close()
                }
                cache.put(key, bmp)
                bmp
            }
        }
    }

    fun close() {
        CoroutineScope(Dispatchers.Default).launch {
            mutex.withLock {
                if (closed) return@withLock
                closed = true
                cache.evictAll()
                runCatching { renderer.close() }
                runCatching { pfd.close() }
            }
        }
    }

    companion object {
        fun open(file: File): PdfDoc? = runCatching {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                PdfDoc(pfd, PdfRenderer(pfd))
            } catch (e: Exception) {
                pfd.close()
                throw e
            }
        }.getOrNull()
    }
}

private val InvertMatrix = ColorMatrix(
    floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    ),
)

/** Páginas do PDF uma embaixo da outra, com rolagem automática do play along. */
@Composable
fun PdfPages(file: File, c: PlayAlongController, modifier: Modifier = Modifier) {
    val doc = remember(file) { PdfDoc.open(file) }
    DisposableEffect(doc) { onDispose { doc?.close() } }
    if (doc == null || doc.count == 0) {
        Text(
            stringResource(R.string.pa_pdf_error),
            modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.error,
        )
        return
    }
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    BoxWithConstraints(modifier.background(if (c.night) Color.Black else Color(0xFF3A3A3A))) {
        val viewportW = constraints.maxWidth
        val contentW = (viewportW * c.zoom).toInt().coerceAtLeast(1)
        val gapPx = with(density) { 6.dp.toPx() }
        val bottomPad = with(density) { (constraints.maxHeight / 2).toDp() }
        val scroller = remember(doc, contentW, listState) { PdfScroller(listState, doc, contentW, gapPx) }
        DisposableEffect(scroller) {
            c.attach(scroller)
            onDispose { c.detach(scroller) }
        }
        val filter = if (c.night) ColorFilter.colorMatrix(InvertMatrix) else null
        Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState(), enabled = c.zoom > 1f)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.width(with(density) { contentW.toDp() }).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = bottomPad),
            ) {
                items(doc.count) { i ->
                    val h = with(density) { (contentW * doc.ratios[i]).toDp() }
                    val bitmap by produceState<Bitmap?>(null, doc, i, contentW) { value = doc.render(i, contentW) }
                    Box(Modifier.width(with(density) { contentW.toDp() }).height(h).background(if (c.night) Color.Black else Color.White)) {
                        bitmap?.let {
                            Image(
                                it.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.FillBounds,
                                colorFilter = filter,
                            )
                        }
                    }
                }
            }
        }
    }
}

private class PdfScroller(
    private val state: LazyListState,
    private val doc: PdfDoc,
    private val contentW: Int,
    private val gapPx: Float,
) : DocScroller {
    private fun itemHeight(i: Int) = contentW * doc.ratios[i] + gapPx

    override fun scrollBy(px: Float): Float = state.dispatchRawDelta(px)

    override fun viewportHeight(): Int = state.layoutInfo.viewportSize.height

    override fun position(): Double {
        val i = state.firstVisibleItemIndex.coerceIn(0, doc.count - 1)
        return i + state.firstVisibleItemScrollOffset / itemHeight(i).toDouble()
    }

    override suspend fun jumpTo(pos: Double) {
        val i = floor(pos).toInt().coerceIn(0, doc.count - 1)
        val offset = ((pos - i).coerceIn(0.0, 1.0) * itemHeight(i)).toInt()
        state.scrollToItem(i, offset)
    }

    override suspend fun pageBy(px: Float) {
        state.animateScrollBy(px)
    }
}

package com.apkdomusico.tabs

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import com.apkdomusico.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.math.max

/** EPUBs são arquivos zip: ficam descompactados numa pasta do app e o livro é montado em JavaScript (assets/tabs/epub.html). */
object EpubCache {
    fun root(ctx: Context) = File(ctx.filesDir, "epub").also { it.mkdirs() }

    private fun key(file: File) = (file.name + ":" + file.length()).hashCode().toUInt().toString(16)

    fun dirFor(ctx: Context, file: File) = File(root(ctx), key(file))

    /** Descompacta (uma vez só) e devolve a pasta do livro. */
    fun prepare(ctx: Context, file: File): File {
        val dir = dirFor(ctx, file)
        val ok = File(dir, ".pronto")
        if (ok.exists()) return dir
        dir.deleteRecursively()
        dir.mkdirs()
        val base = dir.canonicalPath + File.separator
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(dir, entry.name).canonicalFile
                if (!out.path.startsWith(base)) continue // nome malicioso (../)
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
            }
        }
        if (!File(dir, "META-INF/container.xml").exists()) {
            dir.deleteRecursively()
            throw IllegalArgumentException("META-INF/container.xml")
        }
        ok.writeText("ok")
        return dir
    }

    fun forget(ctx: Context, file: File) {
        dirFor(ctx, file).deleteRecursively()
    }
}

/** Livro EPUB numa página só, rolando de cima para baixo como uma tablatura. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EpubView(file: File, c: PlayAlongController, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var failed by remember(file) { mutableStateOf(false) }
    val dir by produceState<File?>(null, file) {
        value = withContext(Dispatchers.IO) { runCatching { EpubCache.prepare(ctx, file) }.getOrNull() }
        if (value == null) failed = true
    }
    if (failed) {
        Text(stringResource(R.string.pa_epub_error), modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        return
    }
    val bookDir = dir ?: return
    var webView by remember { mutableStateOf<WebView?>(null) }
    val scroller = remember(bookDir) { WebScroller() }
    DisposableEffect(bookDir) {
        onDispose {
            c.detach(scroller)
            webView?.apply {
                loadUrl("about:blank")
                destroy()
            }
            webView = null
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val loader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
                .addPathHandler("/epub/", WebViewAssetLoader.InternalStoragePathHandler(context, EpubCache.root(context)))
                .build()
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.textZoom = c.textZoom
                // O pedal Bluetooth fala com o visualizador, não com a página.
                isFocusable = false
                isFocusableInTouchMode = false
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                        loader.shouldInterceptRequest(request.url)

                    // Links externos do livro não abrem dentro do visualizador.
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                        request.url.host != "appassets.androidplatform.net"
                }
                scroller.web = this
                val main = Handler(Looper.getMainLooper())
                addJavascriptInterface(
                    object {
                        @JavascriptInterface
                        fun ready() {
                            main.post {
                                evaluateJavascript("setNight(${c.night})", null)
                                c.attach(scroller)
                            }
                        }
                    },
                    "PlayAlong",
                )
                val url = "https://appassets.androidplatform.net/assets/tabs/epub.html?book=" +
                    Uri.encode("/epub/" + bookDir.name + "/") + "&lang=" + context.getString(R.string.web_lang)
                loadUrl(url)
                webView = this
            }
        },
        update = { wv ->
            if (wv.settings.textZoom != c.textZoom) wv.settings.textZoom = c.textZoom
            wv.evaluateJavascript("window.setNight && setNight(${c.night})", null)
        },
    )
}

private class WebScroller : DocScroller {
    var web: WebView? = null

    private fun range(w: WebView): Int {
        val content = (w.contentHeight * w.resources.displayMetrics.density).toInt()
        return max(1, content - w.height)
    }

    override fun scrollBy(px: Float): Float {
        val w = web ?: return 0f
        val n = px.toInt()
        if (n == 0) return 0f
        val before = w.scrollY
        w.scrollBy(0, n)
        return (w.scrollY - before).toFloat()
    }

    override fun viewportHeight(): Int = web?.height ?: 0

    override fun position(): Double {
        val w = web ?: return 0.0
        return (w.scrollY.toDouble() / range(w)).coerceIn(0.0, 1.0)
    }

    override suspend fun jumpTo(pos: Double) {
        val w = web ?: return
        w.scrollTo(0, (pos.coerceIn(0.0, 1.0) * range(w)).toInt())
    }

    override suspend fun pageBy(px: Float) {
        val w = web ?: return
        w.scrollBy(0, px.toInt())
    }
}

package com.apkdomusico.tabs

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import com.apkdomusico.R
import com.apkdomusico.ui.MetronomeViewModel
import com.apkdomusico.ui.TimeSignatures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Rolagem de um documento (PDF ou EPUB). A posição é um número independente do zoom:
 * no PDF é "página + fração da página"; no EPUB é a fração do livro (0 a 1).
 */
interface DocScroller {
    /** Rola [px] pixels para baixo e devolve quanto rolou de fato (0 no fim do documento). */
    fun scrollBy(px: Float): Float
    fun viewportHeight(): Int
    fun position(): Double
    suspend fun jumpTo(pos: Double)
    suspend fun pageBy(px: Float)
}

data class Marker(val name: String, val pos: Double, val trackMs: Int)

/**
 * Play along de tablaturas em PDF/EPUB. Arquivos de imagem/texto não têm notas para tocar,
 * então o "tocar junto" é a rolagem automática: em velocidade livre ou pelo andamento (BPM),
 * com metrônomo, contagem, faixa de fundo e marcadores das partes da música.
 */
class PlayAlongController(
    private val ctx: Context,
    private val file: File,
    private val metronome: MetronomeViewModel,
    private val scope: CoroutineScope,
) {
    // ---- Ajustes (guardados por arquivo) ----
    var tempoMode by mutableStateOf(false)
    var dpPerSec by mutableFloatStateOf(25f)
    var bpm by mutableIntStateOf(100)
        private set
    var beats by mutableIntStateOf(4)
        private set
    var barsPerScreen by mutableIntStateOf(4)
        private set
    var click by mutableStateOf(true)
    var countIn by mutableStateOf(true)
    var speedPct by mutableIntStateOf(100)
        private set
    var delaySec by mutableIntStateOf(0)
    var trackUri by mutableStateOf<String?>(null)
        private set
    var trackName by mutableStateOf<String?>(null)
        private set
    var trackVolume by mutableFloatStateOf(1f)
        private set
    var zoom by mutableFloatStateOf(1f)
        private set
    var textZoom by mutableIntStateOf(100)
    var night by mutableStateOf(false)
    val markers = mutableStateListOf<Marker>()

    // ---- Estado da reprodução ----
    var playing by mutableStateOf(false)
        private set
    var scrolling by mutableStateOf(false)
        private set
    var waitSeconds by mutableIntStateOf(0)
        private set
    var reachedEnd by mutableStateOf(false)
        private set
    var trackPosMs by mutableIntStateOf(0)
        private set
    var trackDurMs by mutableIntStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)

    private var scroller: DocScroller? = null
    private var pendingPos: Double? = null
    private var player: MediaPlayer? = null
    private var job: Job? = null
    private var fromStart = true
    private var startedMetronome = false
    private val density = ctx.resources.displayMetrics.density

    init {
        load()
        trackUri?.let { openTrack(Uri.parse(it), report = false) }
    }

    // ---------- Documento ----------

    /** Chamado pelo visualizador quando o conteúdo está pronto para rolar. */
    fun attach(s: DocScroller) {
        scroller = s
        val p = pendingPos ?: return
        pendingPos = null
        scope.launch { s.jumpTo(p) }
    }

    fun detach(s: DocScroller) {
        if (scroller === s) {
            pendingPos = s.position()
            scroller = null
        }
    }

    fun changeZoom(z: Float) {
        if (z == zoom) return
        scroller?.let { pendingPos = it.position() }
        zoom = z
    }

    fun page(direction: Int) {
        val s = scroller ?: return
        scope.launch { s.pageBy(direction * s.viewportHeight() * 0.85f) }
    }

    // ---------- Ajustes ----------

    fun changeBpm(value: Int) {
        bpm = value.coerceIn(20, 300)
        syncMetronome()
    }

    fun changeBeats(value: Int) {
        beats = value
        if (startedMetronome) TimeSignatures.firstOrNull { it.beats == value }?.let { metronome.changeSignature(it) }
    }

    fun changeBars(value: Int) {
        barsPerScreen = value.coerceIn(1, 32)
    }

    fun changeSpeed(value: Int) {
        speedPct = value.coerceIn(50, 150)
        player?.let { p ->
            if (p.isPlaying) runCatching { p.playbackParams = p.playbackParams.setSpeed(speedPct / 100f) }
        }
        syncMetronome()
    }

    fun changeTrackVolume(v: Float) {
        trackVolume = v
        player?.setVolume(v, v)
    }

    private fun effectiveBpm() = bpm * speedPct / 100.0

    private fun syncMetronome() {
        if (startedMetronome) metronome.changeBpm(effectiveBpm().roundToInt())
    }

    /** Pixels por segundo da rolagem automática. */
    private fun pxPerSecond(s: DocScroller): Float {
        val speed = speedPct / 100f
        return if (tempoMode) {
            val secondsPerScreen = barsPerScreen * beats * 60.0 / effectiveBpm()
            (s.viewportHeight() / secondsPerScreen).toFloat()
        } else {
            dpPerSec * density * speed
        }
    }

    // ---------- Faixa de fundo ----------

    fun setTrack(uri: Uri) {
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        pause()
        if (openTrack(uri, report = true)) {
            trackUri = uri.toString()
            trackName = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: uri.lastPathSegment
            save()
        }
    }

    fun removeTrack() {
        pause()
        player?.release()
        player = null
        trackUri = null
        trackName = null
        trackPosMs = 0
        trackDurMs = 0
        save()
    }

    private fun openTrack(uri: Uri, report: Boolean): Boolean {
        player?.release()
        player = null
        return try {
            val p = MediaPlayer()
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            p.setDataSource(ctx, uri)
            p.prepare()
            p.setVolume(trackVolume, trackVolume)
            player = p
            trackDurMs = p.duration.coerceAtLeast(0)
            trackPosMs = 0
            true
        } catch (e: Exception) {
            if (report) error = ctx.getString(R.string.pa_track_error, e.message ?: e.javaClass.simpleName)
            false
        }
    }

    fun seekTrack(ms: Int) {
        player?.let {
            runCatching { it.seekTo(ms) }
            trackPosMs = ms
        }
    }

    fun pollTrack() {
        player?.let { p -> runCatching { trackPosMs = p.currentPosition } }
    }

    val hasTrack: Boolean get() = player != null

    // ---------- Reprodução ----------

    fun toggle() = if (playing) pause() else play()

    fun play() {
        if (playing) return
        playing = true
        reachedEnd = false
        job = scope.launch {
            val speed = speedPct / 100f
            player?.let { p ->
                runCatching {
                    p.setVolume(trackVolume, trackVolume)
                    p.start()
                    p.playbackParams = p.playbackParams.setSpeed(speed)
                }
            }
            if (fromStart && delaySec > 0) countdown(delaySec.toDouble())
            if (tempoMode && (click || countIn)) {
                TimeSignatures.firstOrNull { it.beats == beats }?.let { metronome.changeSignature(it) }
                metronome.changeBpm(effectiveBpm().roundToInt())
                if (!metronome.running) {
                    metronome.start()
                    startedMetronome = metronome.running
                }
                if (countIn) countdown(beats * 60.0 / effectiveBpm())
                if (!click && startedMetronome) {
                    metronome.stop()
                    startedMetronome = false
                }
            }
            fromStart = false
            scrolling = true
            var last = withFrameNanos { it }
            var carry = 0f
            var stuck = 0
            while (isActive) {
                val now = withFrameNanos { it }
                val dt = ((now - last) / 1e9f).coerceAtMost(0.1f)
                last = now
                val s = scroller ?: continue
                val want = pxPerSecond(s) * dt + carry
                val moved = s.scrollBy(want)
                if (want >= 1f && moved == 0f) {
                    carry = 0f
                    if (++stuck > 20) {
                        reachedEnd = true
                        break
                    }
                } else {
                    stuck = 0
                    carry = (want - moved).coerceIn(0f, 4f)
                }
            }
            scrolling = false
        }
    }

    private suspend fun countdown(seconds: Double) {
        val end = System.nanoTime() + (seconds * 1e9).toLong()
        while (true) {
            val left = end - System.nanoTime()
            if (left <= 0) break
            waitSeconds = ceil(left / 1e9).toInt().coerceAtLeast(1)
            delay((left / 1_000_000).coerceIn(1, 100))
        }
        waitSeconds = 0
    }

    fun pause() {
        job?.cancel()
        job = null
        playing = false
        scrolling = false
        waitSeconds = 0
        player?.let { p -> runCatching { if (p.isPlaying) p.pause() } }
        if (startedMetronome) {
            metronome.stop()
            startedMetronome = false
        }
    }

    /** Volta ao começo: documento no topo, faixa no zero, e o atraso inicial vale de novo. */
    fun rewind() {
        pause()
        reachedEnd = false
        fromStart = true
        seekTrack(0)
        scroller?.let { s -> scope.launch { s.jumpTo(0.0) } } ?: run { pendingPos = 0.0 }
    }

    // ---------- Marcadores ----------

    fun addMarker(name: String) {
        val s = scroller ?: return
        val m = Marker(name.ifBlank { ctx.getString(R.string.pa_marker_default, markers.size + 1) }, s.position(), player?.currentPosition ?: -1)
        markers.add(m)
        markers.sortBy { it.pos }
        save()
    }

    fun removeMarker(m: Marker) {
        markers.remove(m)
        save()
    }

    fun jumpTo(m: Marker) {
        val wasPlaying = playing
        pause()
        reachedEnd = false
        fromStart = false
        if (m.trackMs >= 0) seekTrack(m.trackMs)
        scope.launch {
            scroller?.jumpTo(m.pos) ?: run { pendingPos = m.pos }
            if (wasPlaying) play()
        }
    }

    // ---------- Pedal / teclado ----------

    /** Pedal Bluetooth ou teclado: página abaixo/acima vira a página, espaço toca e pausa. */
    fun onKey(code: Int): Boolean = when (code) {
        android.view.KeyEvent.KEYCODE_PAGE_DOWN,
        android.view.KeyEvent.KEYCODE_DPAD_DOWN,
        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> { page(1); true }
        android.view.KeyEvent.KEYCODE_PAGE_UP,
        android.view.KeyEvent.KEYCODE_DPAD_UP,
        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> { page(-1); true }
        android.view.KeyEvent.KEYCODE_SPACE,
        android.view.KeyEvent.KEYCODE_ENTER,
        android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        android.view.KeyEvent.KEYCODE_HEADSETHOOK -> { toggle(); true }
        else -> false
    }

    // ---------- Guardar ----------

    private fun prefs() = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load() {
        val raw = prefs().getString(file.name, null) ?: return
        runCatching {
            val o = JSONObject(raw)
            tempoMode = o.optBoolean("tempoMode", false)
            dpPerSec = o.optDouble("dpPerSec", 25.0).toFloat()
            bpm = o.optInt("bpm", 100)
            beats = o.optInt("beats", 4)
            barsPerScreen = o.optInt("bars", 4)
            click = o.optBoolean("click", true)
            countIn = o.optBoolean("countIn", true)
            speedPct = o.optInt("speed", 100)
            delaySec = o.optInt("delay", 0)
            trackUri = o.optString("trackUri").ifEmpty { null }
            trackName = o.optString("trackName").ifEmpty { null }
            trackVolume = o.optDouble("trackVolume", 1.0).toFloat()
            zoom = o.optDouble("zoom", 1.0).toFloat()
            textZoom = o.optInt("textZoom", 100)
            night = o.optBoolean("night", false)
            pendingPos = o.optDouble("pos", 0.0)
            val arr = o.optJSONArray("markers") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                markers.add(Marker(m.getString("name"), m.getDouble("pos"), m.optInt("trackMs", -1)))
            }
        }
    }

    fun save() {
        val o = JSONObject()
            .put("tempoMode", tempoMode)
            .put("dpPerSec", dpPerSec.toDouble())
            .put("bpm", bpm)
            .put("beats", beats)
            .put("bars", barsPerScreen)
            .put("click", click)
            .put("countIn", countIn)
            .put("speed", speedPct)
            .put("delay", delaySec)
            .put("trackUri", trackUri ?: "")
            .put("trackName", trackName ?: "")
            .put("trackVolume", trackVolume.toDouble())
            .put("zoom", zoom.toDouble())
            .put("textZoom", textZoom)
            .put("night", night)
            .put("pos", scroller?.position() ?: pendingPos ?: 0.0)
        val arr = JSONArray()
        markers.forEach { arr.put(JSONObject().put("name", it.name).put("pos", it.pos).put("trackMs", it.trackMs)) }
        o.put("markers", arr)
        prefs().edit().putString(file.name, o.toString()).apply()
    }

    fun dispose() {
        pause()
        save()
        player?.release()
        player = null
    }

    companion object {
        private const val PREFS = "play_along"

        /** Apaga os ajustes guardados quando o arquivo sai da biblioteca. */
        fun forget(ctx: Context, file: File) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(file.name).apply()
        }
    }
}

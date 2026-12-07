package com.apkdomusico.tabs

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.apkdomusico.R
import com.apkdomusico.ui.MetronomeViewModel
import com.apkdomusico.ui.TimeSignatures
import kotlinx.coroutines.delay
import java.io.File

private val Compact = PaddingValues(horizontal = 10.dp, vertical = 2.dp)

/**
 * Tablatura em PDF ou EPUB com play along: a página rola sozinha (em velocidade livre ou
 * no andamento da música), com metrônomo, contagem, faixa de fundo e marcadores.
 * [onBack] nulo esconde a barra de título (modo estudo do navegador).
 */
@Composable
fun PlayAlongViewer(
    file: File,
    metronome: MetronomeViewModel,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = remember(file) { PlayAlongController(ctx.applicationContext, file, metronome, scope) }
    DisposableEffect(c) { onDispose { c.dispose() } }

    // App em segundo plano: pausa e guarda a posição.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, c) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                c.pause()
                c.save()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Tela sempre ligada enquanto a tablatura está aberta.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(c) {
        while (true) {
            c.pollTrack()
            delay(250)
        }
    }

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    val isPdf = file.extension.equals("pdf", ignoreCase = true)
    var panel by remember { mutableIntStateOf(0) } // 0 nada, 1 ajustes, 2 marcadores
    val trackPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) c.setTrack(uri)
    }

    Column(
        modifier
            .fillMaxSize()
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { e -> e.type == KeyEventType.KeyDown && c.onKey(e.key.nativeKeyCode) },
    ) {
        if (onBack != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.back_library)) }
                Text(file.nameWithoutExtension, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (isPdf) {
                PdfPages(file, c, Modifier.fillMaxSize())
            } else {
                EpubView(file, c, Modifier.fillMaxSize())
            }
            val badge = when {
                c.waitSeconds > 0 -> stringResource(R.string.pa_starts_in, c.waitSeconds)
                c.reachedEnd -> stringResource(R.string.pa_end)
                else -> null
            }
            badge?.let {
                Surface(
                    Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xCC000000),
                ) {
                    Text(it, color = Color.White, fontSize = 20.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                }
            }
        }
        c.error?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().clickable { c.error = null }.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        ControlBar(c, panel) { panel = if (panel == it) 0 else it }
        when (panel) {
            1 -> SettingsPanel(c, isPdf) { trackPicker.launch(arrayOf("audio/*")) }
            2 -> MarkersPanel(c)
        }
    }
}

@Composable
private fun ControlBar(c: PlayAlongController, panel: Int, onPanel: (Int) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
            if (c.hasTrack && c.trackDurMs > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(clock(c.trackPosMs), style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = c.trackPosMs.toFloat().coerceIn(0f, c.trackDurMs.toFloat()),
                        onValueChange = { c.seekTrack(it.toInt()) },
                        valueRange = 0f..c.trackDurMs.toFloat(),
                        modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                    )
                    Text(clock(c.trackDurMs), style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(onClick = c::rewind, contentPadding = Compact) { Text("⏮", fontSize = 18.sp) }
                Button(onClick = c::toggle, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp)) {
                    Text(if (c.playing) "⏸" else "▶", fontSize = 20.sp)
                }
                OutlinedButton(onClick = { adjustSpeed(c, -1) }, contentPadding = Compact) { Text("−") }
                Text(
                    if (c.tempoMode) "${c.bpm} BPM" else "${c.dpPerSec.toInt()}",
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                OutlinedButton(onClick = { adjustSpeed(c, 1) }, contentPadding = Compact) { Text("+") }
                FilterChip(selected = panel == 2, onClick = { onPanel(2) }, label = { Text(stringResource(R.string.pa_markers)) })
                FilterChip(selected = panel == 1, onClick = { onPanel(1) }, label = { Text(stringResource(R.string.pa_settings)) })
            }
        }
    }
}

private fun adjustSpeed(c: PlayAlongController, dir: Int) {
    if (c.tempoMode) c.changeBpm(c.bpm + dir) else c.dpPerSec = (c.dpPerSec + dir * 2f).coerceIn(2f, 200f)
}

private fun clock(ms: Int): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun SettingsPanel(c: PlayAlongController, isPdf: Boolean, onPickTrack: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 340.dp)
            .background(MaterialTheme.colorScheme.surface)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !c.tempoMode, onClick = { c.tempoMode = false; c.save() }, label = { Text(stringResource(R.string.pa_mode_free)) })
            FilterChip(selected = c.tempoMode, onClick = { c.tempoMode = true; c.save() }, label = { Text(stringResource(R.string.pa_mode_tempo)) })
        }
        if (!c.tempoMode) {
            Text(stringResource(R.string.pa_scroll_speed, c.dpPerSec.toInt()))
            Slider(value = c.dpPerSec, onValueChange = { c.dpPerSec = it }, onValueChangeFinished = c::save, valueRange = 2f..200f)
        } else {
            Text(stringResource(R.string.pa_bpm, c.bpm))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(-5, -1, 1, 5).forEach { d ->
                    OutlinedButton(onClick = { c.changeBpm(c.bpm + d); c.save() }, contentPadding = Compact) {
                        Text(if (d > 0) "+$d" else "−${-d}")
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TimeSignatures.forEach { sig ->
                    FilterChip(selected = sig.beats == c.beats, onClick = { c.changeBeats(sig.beats); c.save() }, label = { Text(sig.label) })
                }
            }
            Text(stringResource(R.string.pa_bars_screen, c.barsPerScreen))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { c.changeBars(c.barsPerScreen - 1); c.save() }, contentPadding = Compact) { Text("−") }
                OutlinedButton(onClick = { c.changeBars(c.barsPerScreen + 1); c.save() }, contentPadding = Compact) { Text("+") }
            }
            Text(stringResource(R.string.pa_bars_hint), style = MaterialTheme.typography.bodySmall)
            SwitchRow(stringResource(R.string.pa_click), c.click) { c.click = it; c.save() }
            SwitchRow(stringResource(R.string.pa_count_in), c.countIn) { c.countIn = it; c.save() }
        }
        HorizontalDivider()
        Text(stringResource(R.string.pa_practice_speed, c.speedPct))
        Slider(
            value = c.speedPct.toFloat(),
            onValueChange = { c.changeSpeed(it.toInt()) },
            onValueChangeFinished = c::save,
            valueRange = 50f..150f,
            steps = 19,
        )
        Text(stringResource(R.string.pa_practice_hint), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.pa_delay, c.delaySec))
        Slider(
            value = c.delaySec.toFloat(),
            onValueChange = { c.delaySec = it.toInt() },
            onValueChangeFinished = c::save,
            valueRange = 0f..60f,
            steps = 59,
        )
        Text(stringResource(R.string.pa_delay_hint), style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text(stringResource(R.string.pa_track), fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                c.trackName ?: stringResource(R.string.pa_track_none),
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            OutlinedButton(onClick = onPickTrack, contentPadding = Compact) { Text(stringResource(R.string.pa_track_pick)) }
            if (c.trackUri != null) {
                TextButton(onClick = c::removeTrack) { Text(stringResource(R.string.remove)) }
            }
        }
        if (c.trackUri != null) {
            Text(stringResource(R.string.pa_track_volume))
            Slider(value = c.trackVolume, onValueChange = c::changeTrackVolume, onValueChangeFinished = c::save)
        }
        HorizontalDivider()
        Text(stringResource(R.string.pa_view), fontWeight = FontWeight.SemiBold)
        if (isPdf) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.pa_zoom), Modifier.align(Alignment.CenterVertically))
            listOf(1f, 1.25f, 1.5f, 2f).forEach { z ->
                FilterChip(selected = c.zoom == z, onClick = { c.changeZoom(z); c.save() }, label = { Text("${(z * 100).toInt()}%") })
            }
        }
        if (!isPdf) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.pa_text_size), Modifier.align(Alignment.CenterVertically))
            listOf(80, 100, 125, 150, 200).forEach { t ->
                FilterChip(selected = c.textZoom == t, onClick = { c.textZoom = t; c.save() }, label = { Text("$t%") })
            }
        }
        SwitchRow(stringResource(R.string.pa_night), c.night) { c.night = it; c.save() }
        Text(stringResource(R.string.pa_pedal_hint), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun MarkersPanel(c: PlayAlongController) {
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 300.dp)
            .background(MaterialTheme.colorScheme.surface)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Button(onClick = { name = ""; naming = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.pa_add_marker))
        }
        if (c.markers.isEmpty()) {
            Text(stringResource(R.string.pa_no_markers), style = MaterialTheme.typography.bodySmall)
        }
        c.markers.toList().forEach { m ->
            Row(
                Modifier.fillMaxWidth().clickable { c.jumpTo(m) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("▸ " + m.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                if (m.trackMs >= 0) Text(clock(m.trackMs), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { c.removeMarker(m) }) { Text(stringResource(R.string.remove)) }
            }
        }
    }
    if (naming) {
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text(stringResource(R.string.pa_marker_name)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.pa_marker_default, c.markers.size + 1)) },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    c.addMarker(name.trim())
                    naming = false
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

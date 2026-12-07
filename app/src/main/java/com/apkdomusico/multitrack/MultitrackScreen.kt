package com.apkdomusico.multitrack

import com.apkdomusico.ui.LanguageButton
import com.apkdomusico.R
import androidx.compose.ui.res.stringResource
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import kotlin.math.roundToInt

@Composable
fun MultitrackScreen(vm: MultitrackViewModel, modifier: Modifier = Modifier) {
    if (vm.project == null) ProjectList(vm, modifier) else Editor(vm, modifier)
}

// ---------- Lista de projetos ----------

@Composable
private fun ProjectList(vm: MultitrackViewModel, modifier: Modifier) {
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Project?>(null) }
    Column(
        modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.studio_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            LanguageButton()
        }
        Button(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text(stringResource(R.string.new_project), fontSize = 18.sp)
        }
        if (vm.projects.isEmpty()) {
            Text(
                stringResource(R.string.studio_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vm.projects, key = { it.id }) { p ->
                Card(Modifier.fillMaxWidth().clickable { vm.open(p.id) }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, fontWeight = FontWeight.SemiBold)
                            Text(
                                stringResource(R.string.project_summary, p.tracks.size, p.bpm, formatClock(p.endFrame)),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(onClick = { deleting = p }) { Text(stringResource(R.string.delete)) }
                    }
                }
            }
        }
    }

    if (creating) {
        var name by remember { mutableStateOf("") }
        var bpm by remember { mutableStateOf("100") }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text(stringResource(R.string.new_project)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true)
                    OutlinedTextField(
                        bpm, { bpm = it.filter(Char::isDigit).take(3) }, label = { Text("BPM") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.createProject(name, bpm.toIntOrNull() ?: 100)
                    creating = false
                }) { Text(stringResource(R.string.create)) }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.delete_named_q, p.name)) },
            text = { Text(stringResource(R.string.delete_project_hint)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteProject(p.id)
                    deleting = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// ---------- Editor ----------

private val HeaderWidth = 118.dp
private val RulerHeight = 28.dp
private val TrackHeight = 84.dp
private val MaxTrackHeight = 150.dp
private val ToolbarHeight = 36.dp
private const val MaxStudioFontScale = 1.15f

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(vm: MultitrackViewModel, modifier: Modifier) {
    val project = vm.project ?: return
    val context = LocalContext.current
    val density = LocalDensity.current
    var settingsOpen by remember { mutableStateOf(false) }
    var trackDialog by remember { mutableStateOf<String?>(null) }
    var fadeDialog by remember { mutableStateOf(false) }
    var importDialog by remember { mutableStateOf(false) }
    var speedDialog by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importAudio(uri)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.startRecording() else vm.message = context.getString(R.string.no_mic_permission)
    }

    val selected = vm.selectedClip?.let { project.clip(it) }
    val hScroll = rememberScrollState()
    var viewportPx by remember { mutableIntStateOf(0) }
    val pps = vm.pixelsPerSecond
    val totalSeconds = maxOf(60.0, (maxOf(project.endFrame, vm.position) / SAMPLE_RATE.toDouble()) + 30.0)
    val contentPx = (totalSeconds * pps).toFloat()
    val contentDp = with(density) { contentPx.toDp() }

    // Segue o cursor durante a reprodução.
    LaunchedEffect(vm.position, vm.playing) {
        if (!vm.playing || viewportPx == 0) return@LaunchedEffect
        val x = (vm.position / SAMPLE_RATE.toFloat() * pps).toInt()
        if (x > hScroll.value + viewportPx * 0.85f || x < hScroll.value) {
            hScroll.scrollTo((x - viewportPx * 0.2f).toInt().coerceAtLeast(0))
        }
    }

    // Tela densa (estilo DAW): limita a escala de fonte do sistema para nada ficar cortado
    // em celulares com fonte grande. O resto do app continua respeitando a escala inteira.
    val compactDensity = Density(density.density, density.fontScale.coerceAtMost(MaxStudioFontScale))
    CompositionLocalProvider(LocalDensity provides compactDensity) {
    Column(modifier.fillMaxSize()) {
        // Barra superior
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = vm::close, contentPadding = SmallPadding) {
                Text(stringResource(R.string.back_projects), maxLines = 1, softWrap = false)
            }
            Text(
                project.name,
                modifier = Modifier.weight(1f).clickable { settingsOpen = true }.padding(horizontal = 4.dp),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val undoLabel = stringResource(R.string.undo)
            val redoLabel = stringResource(R.string.redo)
            TextButton(
                onClick = vm::undo,
                enabled = vm.canUndo,
                contentPadding = SmallPadding,
                modifier = Modifier.semantics { contentDescription = undoLabel },
            ) { Text("↶", fontSize = 22.sp) }
            TextButton(
                onClick = vm::redo,
                enabled = vm.canRedo,
                contentPadding = SmallPadding,
                modifier = Modifier.semantics { contentDescription = redoLabel },
            ) { Text("↷", fontSize = 22.sp) }
        }

        // Transporte
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedButton(onClick = { vm.seek(0) }, contentPadding = SmallPadding, modifier = Modifier.height(ToolbarHeight)) { Text("⏮") }
            Button(onClick = vm::togglePlay, contentPadding = SmallPadding, enabled = !vm.recording, modifier = Modifier.height(ToolbarHeight)) {
                Text(stringResource(if (vm.playing && !vm.recording) R.string.stop_symbol else R.string.play_symbol), maxLines = 1, softWrap = false)
            }
            Button(
                onClick = {
                    if (vm.recording) vm.stopRecording() else micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                },
                contentPadding = SmallPadding,
                modifier = Modifier.height(ToolbarHeight),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(if (vm.recording) R.string.stop_symbol else R.string.record_symbol), maxLines = 1, softWrap = false) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                // Só o número (ex.: 1.1) para caber numa linha; a palavra "Compasso" fica para o leitor de tela.
                val barText = formatBars(project, vm.position)
                val barLabel = stringResource(R.string.bar_position, barText)
                Text(
                    barText,
                    modifier = Modifier.semantics { contentDescription = barLabel },
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(formatClock(vm.position), style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false)
            }
        }

        // Opções: quebram em mais linhas em vez de sumir pela direita.
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            FilterChip(selected = vm.clickOn, onClick = { vm.clickOn = !vm.clickOn }, label = { OneLine(stringResource(R.string.click_bpm, project.bpm)) })
            SmallButton(stringResource(R.string.subdiv_label, subdivisionName(vm.clickSubdivision))) {
                vm.clickSubdivision = listOf(1, 2, 3, 4, 6).let { l -> l[(l.indexOf(vm.clickSubdivision) + 1) % l.size] }
            }
            FilterChip(selected = vm.snapOn, onClick = { vm.snapOn = !vm.snapOn }, label = { OneLine(stringResource(R.string.grid)) })
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SmallButton("−") { vm.pixelsPerSecond = (pps / 1.5f).coerceAtLeast(10f) }
                OneLine(stringResource(R.string.zoom))
                SmallButton("+") { vm.pixelsPerSecond = (pps * 1.5f).coerceAtMost(800f) }
            }
            SmallButton(stringResource(R.string.import_btn)) { importDialog = true }
            SmallButton(stringResource(R.string.add_track), enabled = project.tracks.size < MAX_TRACKS, onClick = vm::addTrack)
            SmallButton(stringResource(R.string.export_wav)) { vm.exportMix { share(context, it, context.getString(R.string.share_mix)) } }
        }

        if (vm.recording) {
            LinearProgressIndicator(
                progress = { vm.inputLevel.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).height(6.dp),
                color = MaterialTheme.colorScheme.error,
            )
        }
        vm.busy?.let { Text(it, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall) }
        vm.message?.let {
            Text(
                it,
                Modifier.padding(horizontal = 12.dp).clickable { vm.message = null },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // Pistas e linha do tempo: com poucas pistas, elas crescem para ocupar a tela.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val trackCount = project.tracks.size.coerceAtLeast(1)
            val trackHeight = ((maxHeight - RulerHeight) / trackCount).coerceIn(TrackHeight, MaxTrackHeight)
        Row(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            Column(Modifier.width(HeaderWidth)) {
                Spacer(Modifier.height(RulerHeight))
                project.tracks.forEach { t ->
                    TrackHeader(
                        track = t,
                        armed = vm.armedTrack == t.id,
                        height = trackHeight,
                        onOpen = { trackDialog = t.id },
                        onMute = { vm.edit { p -> Edits.updateTrack(p, t.id) { it.copy(mute = !it.mute) } } },
                        onSolo = { vm.edit { p -> Edits.updateTrack(p, t.id) { it.copy(solo = !it.solo) } } },
                        onArm = { vm.armedTrack = t.id },
                    )
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .onSizeChangedPx { viewportPx = it }
                    .horizontalScroll(hScroll),
            ) {
                Column(Modifier.width(contentDp)) {
                    Ruler(
                        project = project,
                        pps = pps,
                        position = vm.position,
                        scrollPx = hScroll.value,
                        viewportPx = viewportPx,
                        loopA = vm.loopA,
                        loopB = vm.loopB,
                        loopOn = vm.loopOn,
                        onSeek = { vm.seek(vm.snap(it)) },
                    )
                    project.tracks.forEach { t ->
                        TrackLane(
                            vm = vm,
                            project = project,
                            track = t,
                            pps = pps,
                            scrollPx = hScroll.value,
                            viewportPx = viewportPx,
                            height = trackHeight,
                        )
                    }
                }
            }
        }
        }

        // Ferramentas de edição
        val hasSel = selected != null
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(vertical = 2.dp),
        ) {
            // Estudo: looper, A/B e velocidade.
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                FilterChip(selected = vm.loopOn, onClick = vm::toggleLoop, label = { OneLine(stringResource(R.string.looper)) })
                SmallButton(if (vm.loopA >= 0) "A ${formatBars(project, vm.loopA)}" else stringResource(R.string.mark_a), onClick = vm::markA)
                SmallButton(if (vm.loopB >= 0) "B ${formatBars(project, vm.loopB)}" else stringResource(R.string.mark_b), onClick = vm::markB)
                if (vm.loopA >= 0 || vm.loopB >= 0) {
                    TextButton(onClick = vm::clearLoop, contentPadding = SmallPadding, modifier = Modifier.height(ToolbarHeight)) {
                        OneLine(stringResource(R.string.clear_ab))
                    }
                }
                FilterChip(
                    selected = vm.speed != 1f,
                    onClick = { speedDialog = true },
                    label = { OneLine(stringResource(R.string.speed_percent, (vm.speed * 100).roundToInt())) },
                )
            }
            if (vm.recording && (vm.loopOn || vm.speed != 1f)) {
                Text(
                    stringResource(R.string.recording_normal_speed),
                    Modifier.padding(horizontal = 10.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            // Ferramentas: tocar de novo na ferramenta ativa mostra/esconde a dica.
            var showHint by remember { mutableStateOf(false) }
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Tool.entries.forEach { t ->
                    FilterChip(
                        selected = vm.tool == t,
                        onClick = { if (vm.tool == t) showHint = !showHint else vm.tool = t },
                        label = { OneLine(stringResource(t.label)) },
                    )
                }
                TextButton(onClick = { showHint = !showHint }, contentPadding = SmallPadding, modifier = Modifier.height(ToolbarHeight)) {
                    Text("?", fontWeight = FontWeight.Bold)
                }
            }
            // Ações sobre o clipe: só aparecem quando há o que fazer.
            if (hasSel || vm.clipboard != null) {
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    if (hasSel) {
                        ActionButton(stringResource(R.string.split_at_cursor), vm::splitSelectedAtPlayhead)
                        ActionButton(stringResource(R.string.copy), vm::copySelected)
                    }
                    if (vm.clipboard != null) ActionButton(stringResource(R.string.paste_at_cursor), vm::paste)
                    if (hasSel) {
                        ActionButton(stringResource(R.string.duplicate), vm::duplicateSelected)
                        ActionButton(stringResource(R.string.fades_gain)) { fadeDialog = true }
                        ActionButton(stringResource(R.string.track_up)) { vm.moveSelectedTrack(-1) }
                        ActionButton(stringResource(R.string.track_down)) { vm.moveSelectedTrack(+1) }
                        ActionButton(stringResource(R.string.delete), vm::deleteSelected)
                    }
                }
            }
            if (showHint) {
                Text(
                    stringResource(vm.tool.hint),
                    Modifier.padding(horizontal = 10.dp, vertical = 2.dp).clickable { showHint = false },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
    }

    if (settingsOpen) ProjectSettingsDialog(vm, project) { settingsOpen = false }
    trackDialog?.let { id ->
        project.tracks.firstOrNull { it.id == id }?.let { TrackDialog(vm, it) { trackDialog = null } }
            ?: run { trackDialog = null }
    }
    if (fadeDialog && selected != null) FadeDialog(vm, selected.second) { fadeDialog = false }
    if (speedDialog) SpeedDialog(vm) { speedDialog = false }
    if (importDialog) {
        ImportDialog(
            vm = vm,
            onPickFile = {
                importDialog = false
                picker.launch(arrayOf("audio/*"))
            },
            onDismiss = { importDialog = false },
        )
    }
}

@Composable
private fun SpeedDialog(vm: MultitrackViewModel, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.speed_title, (vm.speed * 100).roundToInt())) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.speed_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = vm.speed,
                    onValueChange = { vm.changeSpeed((it * 20f).roundToInt() / 20f) },
                    valueRange = 0.25f..1.5f,
                    steps = 24,
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(0.5f, 0.75f, 0.9f, 1f, 1.1f, 1.25f).forEach { s ->
                        FilterChip(
                            selected = vm.speed == s,
                            onClick = { vm.changeSpeed(s) },
                            label = { Text("${(s * 100).roundToInt()}%") },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

private val SmallPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp)

@Composable
private fun OneLine(text: String) {
    Text(text, maxLines = 1, softWrap = false)
}

@Composable
private fun SmallButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, contentPadding = SmallPadding, modifier = Modifier.height(ToolbarHeight)) {
        OneLine(text)
    }
}

@Composable
private fun ActionButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = SmallPadding, modifier = Modifier.height(ToolbarHeight)) {
        OneLine(text)
    }
}

@Composable
private fun TrackHeader(
    track: Track,
    armed: Boolean,
    height: androidx.compose.ui.unit.Dp,
    onOpen: () -> Unit,
    onMute: () -> Unit,
    onSolo: () -> Unit,
    onArm: () -> Unit,
) {
    Column(
        Modifier
            .width(HeaderWidth)
            .height(height)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
            .padding(4.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                track.name,
                modifier = Modifier.weight(1f).clickable(onClick = onOpen),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
            Text(
                "⋮",
                Modifier.clickable(onClick = onOpen).padding(horizontal = 6.dp),
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Toggle("M", track.mute, MaterialTheme.colorScheme.tertiary, onMute)
            Toggle("S", track.solo, MaterialTheme.colorScheme.primary, onSolo)
            Toggle("●", armed, MaterialTheme.colorScheme.error, onArm)
        }
        Text(
            stringResource(R.string.vol_percent, (track.volume * 100).roundToInt()),
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.clickable(onClick = onOpen),
        )
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Box(
        Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (on) color else MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = if (on) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------- Diálogos ----------

@Composable
private fun ProjectSettingsDialog(vm: MultitrackViewModel, project: Project, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(project.name) }
    var bpm by remember { mutableFloatStateOf(project.bpm.toFloat()) }
    var beats by remember { mutableFloatStateOf(project.beatsPerBar.toFloat()) }
    var latency by remember { mutableFloatStateOf(vm.latencyAdjustMs) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.project)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true)
                Text(stringResource(R.string.bpm_value, bpm.roundToInt()))
                Slider(bpm, { bpm = it }, valueRange = 30f..300f)
                Text(stringResource(R.string.beats_per_bar, beats.roundToInt()))
                Slider(beats, { beats = it }, valueRange = 1f..12f, steps = 10)
                Text(stringResource(R.string.latency_adjust, latency.roundToInt()))
                Slider(latency, { latency = it }, valueRange = -100f..300f)
                Text(
                    stringResource(R.string.latency_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.edit { it.copy(name = name.ifBlank { it.name }, bpm = bpm.roundToInt(), beatsPerBar = beats.roundToInt()) }
                vm.setLatencyAdjust(latency.roundToInt().toFloat())
                onDismiss()
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun TrackDialog(vm: MultitrackViewModel, track: Track, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(track.name) }
    var volume by remember { mutableFloatStateOf(track.volume) }
    var pan by remember { mutableFloatStateOf(track.pan) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.track)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true)
                Text(stringResource(R.string.volume_percent, (volume * 100).roundToInt()))
                Slider(volume, { volume = it }, valueRange = 0f..2f)
                Text(when {
                    pan < -0.02f -> stringResource(R.string.pan_left, (-pan * 100).roundToInt())
                    pan > 0.02f -> stringResource(R.string.pan_right, (pan * 100).roundToInt())
                    else -> stringResource(R.string.pan_center)
                })
                Slider(pan, { pan = it }, valueRange = -1f..1f)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = {
                        vm.edit { Edits.duplicateTrack(it, track.id) }
                        onDismiss()
                    }) { Text(stringResource(R.string.duplicate_track)) }
                    OutlinedButton(onClick = {
                        vm.edit { Edits.clearTrack(it, track.id) }
                        onDismiss()
                    }) { Text(stringResource(R.string.clear)) }
                }
                TextButton(onClick = { confirmDelete = true }) {
                    Text(stringResource(if (confirmDelete) R.string.tap_again_delete_track else R.string.delete_track), color = MaterialTheme.colorScheme.error)
                }
                if (confirmDelete) {
                    Button(
                        onClick = {
                            vm.edit { Edits.removeTrack(it, track.id) }
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(R.string.delete_named, track.name)) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.edit { p -> Edits.updateTrack(p, track.id) { it.copy(name = name.ifBlank { it.name }, volume = volume, pan = pan) } }
                onDismiss()
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun FadeDialog(vm: MultitrackViewModel, clip: Clip, onDismiss: () -> Unit) {
    val maxFadeSec = minOf(clip.length / 2.0 / SAMPLE_RATE, 10.0).toFloat().coerceAtLeast(0.01f)
    var fin by remember { mutableFloatStateOf((clip.fadeIn / SAMPLE_RATE.toFloat()).coerceAtMost(maxFadeSec)) }
    var fout by remember { mutableFloatStateOf((clip.fadeOut / SAMPLE_RATE.toFloat()).coerceAtMost(maxFadeSec)) }
    var gain by remember { mutableFloatStateOf(clip.gain) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.fades_gain)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.fade_in, "%.2f".format(fin)))
                Slider(fin, { fin = it }, valueRange = 0f..maxFadeSec)
                Text(stringResource(R.string.fade_out, "%.2f".format(fout)))
                Slider(fout, { fout = it }, valueRange = 0f..maxFadeSec)
                Text(stringResource(R.string.clip_gain, (gain * 100).roundToInt()))
                Slider(gain, { gain = it }, valueRange = 0f..2f)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.edit { p ->
                    Edits.updateClip(Edits.setFades(p, clip.id, (fin * SAMPLE_RATE).toLong(), (fout * SAMPLE_RATE).toLong()), clip.id) {
                        it.copy(gain = gain)
                    }
                }
                onDismiss()
            }) { Text(stringResource(R.string.apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ImportDialog(vm: MultitrackViewModel, onPickFile: () -> Unit, onDismiss: () -> Unit) {
    val recordings = remember { vm.recorderFiles() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.import_audio)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onPickFile, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.phone_file)) }
                if (recordings.isNotEmpty()) {
                    Text(stringResource(R.string.or_recorder_recording), style = MaterialTheme.typography.labelLarge)
                    LazyColumn(Modifier.height(220.dp)) {
                        items(recordings) { f ->
                            Text(
                                f.nameWithoutExtension,
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        vm.importRecording(f)
                                        onDismiss()
                                    }
                                    .padding(vertical = 10.dp),
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.import_position_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

// ---------- Utilidades ----------

fun share(context: Context, file: File, title: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "audio/wav"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, title))
}

@Composable
fun subdivisionName(n: Int): String = when (n) {
    1 -> stringResource(R.string.subdiv_none)
    2 -> stringResource(R.string.subdiv_eighth)
    3 -> stringResource(R.string.subdiv_triplet)
    4 -> stringResource(R.string.subdiv_sixteenth)
    6 -> stringResource(R.string.subdiv_sextuplet)
    else -> "$n"
}

fun formatClock(frames: Long): String {
    val totalMs = frames * 1000 / SAMPLE_RATE
    val m = totalMs / 60_000
    val s = (totalMs / 1000) % 60
    val t = (totalMs / 100) % 10
    return "%d:%02d.%d".format(m, s, t)
}

/** Compasso e tempo, como "3.2". */
fun formatBars(p: Project, frames: Long): String {
    val beat = (frames / p.framesPerBeat()).toLong()
    return "${beat / p.beatsPerBar + 1}.${beat % p.beatsPerBar + 1}"
}

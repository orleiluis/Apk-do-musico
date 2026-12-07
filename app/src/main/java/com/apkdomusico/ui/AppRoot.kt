package com.apkdomusico.ui

import com.apkdomusico.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import com.apkdomusico.browser.BrowserHost
import com.apkdomusico.browser.BrowserScreen
import com.apkdomusico.browser.BrowserState
import com.apkdomusico.multitrack.MultitrackScreen
import com.apkdomusico.multitrack.MultitrackViewModel
import com.apkdomusico.tabs.TabsScreen
import com.apkdomusico.tabs.TabsViewModel

private val Accent = Color(0xFFE0A030)

private const val AULAS = 2

private val Tabs = listOf(
    "≡" to R.string.tab_studio,
    "♫" to R.string.tab_tabs,
    "▶" to R.string.tab_lessons,
    "♩" to R.string.tab_metronome,
    "●" to R.string.tab_recorder,
)

@Composable
fun AppRoot() {
    val colors = if (isSystemInDarkTheme()) {
        darkColorScheme(primary = Accent, secondary = Accent)
    } else {
        lightColorScheme(primary = Color(0xFFB07010), secondary = Color(0xFFB07010))
    }
    MaterialTheme(colorScheme = colors) {
        val metronome: MetronomeViewModel = viewModel()
        val recorder: RecorderViewModel = viewModel()
        val studio: MultitrackViewModel = viewModel()
        val tabs: TabsViewModel = viewModel()
        val activity = LocalContext.current as Activity
        val browser = remember(activity) { BrowserState(activity) }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(lifecycle, browser) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> browser.onPause()
                    Lifecycle.Event.ON_RESUME -> browser.onResume()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        var tab by rememberSaveable { mutableIntStateOf(0) }

        LaunchedEffect(tab) {
            if (tab == AULAS) browser.mini = false else browser.checkPlaying { browser.mini = it }
        }
        Box(Modifier.fillMaxSize()) {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    Tabs.forEachIndexed { index, (icon, label) ->
                        NavigationBarItem(
                            selected = tab == index,
                            onClick = { tab = index },
                            icon = { Text(icon) },
                            label = { TabLabel(stringResource(label)) },
                        )
                    }
                    // Timbre Chord: abre por cima do app; voltar retorna para a aba em que você estava.
                    NavigationBarItem(
                        selected = false,
                        onClick = { openTimbreChord(activity, browser) },
                        icon = { Text("◆") },
                        label = { TabLabel(stringResource(R.string.tab_timbre)) },
                    )
                }
            },
        ) { padding ->
            val modifier = Modifier.padding(padding)
            when (tab) {
                0 -> MultitrackScreen(studio, modifier)
                1 -> TabsScreen(tabs, metronome, modifier)
                2 -> BrowserScreen(browser, metronome, tabs, modifier)
                3 -> MetronomeScreen(metronome, modifier)
                else -> RecorderTab(recorder, metronome, modifier)
            }
        }
        BrowserHost(browser, onAulasTab = tab == AULAS, onExpand = { tab = AULAS })
        }
    }
}

/**
 * Rótulo das abas de baixo: são 6 abas, então em tela estreita ou com fonte grande o texto
 * diminui até caber inteiro (em vez de aparecer cortado, como "Estúdi" ou "Metrô").
 */
@Composable
private fun TabLabel(text: String) {
    val density = LocalDensity.current
    // A escala de fonte do sistema vale até 1.15x aqui; acima disso o texto não cabe em 6 abas.
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.15f))) {
        var size by remember(text) { mutableStateOf(12.sp) }
        Text(
            text,
            fontSize = size,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            onTextLayout = { if (it.hasVisualOverflow && size > 8.sp) size = (size.value - 1f).sp },
        )
    }
}

private fun openTimbreChord(activity: Activity, browser: BrowserState) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        Toast.makeText(activity, R.string.timbre_needs_android10, Toast.LENGTH_LONG).show()
        return
    }
    // A aula continua tocando enquanto o Timbre Chord está aberto (para ver os acordes dela).
    browser.keepPlaying = true
    activity.startActivity(Intent(activity, com.orleiluis.timbrechord.MainActivity::class.java))
}

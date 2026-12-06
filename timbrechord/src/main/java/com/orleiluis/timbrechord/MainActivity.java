package com.orleiluis.timbrechord;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputFilter;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.database.Cursor;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.orleiluis.timbrechord.core.AiToneEngine;
import com.orleiluis.timbrechord.core.ChainExporter;
import com.orleiluis.timbrechord.core.ChordChart;
import com.orleiluis.timbrechord.core.EffectCatalog;
import com.orleiluis.timbrechord.core.LiveAnalyzer;
import com.orleiluis.timbrechord.core.LocalToneEngine;
import com.orleiluis.timbrechord.core.PrstWriter;
import com.orleiluis.timbrechord.core.ToneAnalyzer;
import com.orleiluis.timbrechord.core.ToneChain;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Tela única: no topo, o botão Separar faixas e o botão Arquivo; embaixo, as abas Acordes (ao vivo) e
 * Timbre (cadeia de efeitos + arquivos). A música pode vir de dois lugares:
 *  - um arquivo de música do aparelho (botão Arquivo), tocado pelo próprio app; esse pode ser separado
 *    em 6 faixas (voz, guitarra, baixo, bateria, piano, outros) com uma barra de volume para cada;
 *  - qualquer outro app (YouTube, player de música): basta tocar em Ouvir e dar play lá.
 */
public class MainActivity extends Activity {
    private static final int REQ_PERMISSIONS = 10, REQ_PROJECTION = 11, REQ_FILE = 13;
    private static String idleHint() { return Tr.t("Abra um arquivo de música, ou toque em Ouvir e dê play em qualquer app (YouTube, player de música).", "Open a music file, or tap Listen and press play in any app (YouTube, music player)."); }
    private static final int ACCENT = 0xFFFFB300, PANEL = 0xFF1A2028, MUTED = 0xFF9AA7B4;
    private static final float SPEED_MIN = 0.25f, SPEED_STEP = 0.05f;
    private static final int SPEED_MAX_STEP = 35, SPEED_NORMAL_STEP = 15;

    private EditText nameField;
    private TextView speedLabel;
    private SeekBar speedBar;
    private LinearLayout speedRow;
    /** Velocidade do player (1 = normal). O tom da música não muda, só o andamento. */
    private float playbackRate = 1f;
    private TextView infoView, sampleView, resultView, statusView;
    private ChordStripView stripView;
    private BeatGridView gridView;
    private Button listenButton, chordsTab, toneTab, generateButton;
    private Spinner sourceSpinner, styleSpinner;
    private CheckBox simpleBox, aiBox, bubbleBox;
    private LinearLayout fileRow;
    private TextView fileTitle, fileNote, fileTime;
    private PlayButton filePlay;
    private String shownFileError = "";
    private SeekBar fileSeek;
    private boolean seeking;
    private boolean toneTabShown;
    private LinearLayout tabs;
    private LinearLayout chordPanel;
    private ScrollView tonePanel;

    /** O som sai do alto-falante um pouco depois de o arquivo ser decodificado (a fila do áudio). */
    private static final double FILE_OUT_DELAY = 0.12;
    private Uri fileUri;
    private String fileName = "";

    // ---- separação de faixas
    private Button stemsButton, stemAction, stemReset, stemDelete;
    private ScrollView stemPanel;
    private TextView stemInfo, stemNote;
    private ProgressBar stemProgress;
    private LinearLayout stemRows;
    private String stemRowsFor = "";
    private boolean stemPanelShown;
    private Boolean modelAvailable;
    private LinearLayout savedList;
    private TextView savedTitle;
    /** A lista de músicas separadas precisa ser lida de novo do disco. */
    private boolean savedDirty = true;
    private String savedShownFor = "";
    private final java.util.List<StemRow> rows = new java.util.ArrayList<>();

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ToneChain lastChain;
    private int tickCount;
    private String shownError = "";
    private boolean generating;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 150);
        }
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppLanguage.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Tr.init(this);
        setContentView(buildUi());
        showTab(false);
        if (savedInstanceState != null && savedInstanceState.getBoolean("stems", false)) showStemPanel(true);
        // a tela pode ter sido recriada com um arquivo tocando (o player sobrevive a ela)
        if (FilePlayer.shared.isLoaded()) fileName = FilePlayer.shared.title();
        // só na primeira abertura: ao recriar a tela, o arquivo compartilhado antigo não deve abrir de novo
        // (isso fecharia o arquivo que está tocando)
        if (savedInstanceState == null) handleShare(getIntent());
        String interrupted = SeparationJob.interruptedMessage(this);
        if (!interrupted.isEmpty())
            new AlertDialog.Builder(this).setTitle(Tr.t("Separação interrompida", "Separation interrupted")).setMessage(interrupted).setPositiveButton("OK", null).show();
        // carrega o catálogo de efeitos em segundo plano, para o primeiro Tr.t("Gerar timbre", "Generate tone") sair rápido
        new Thread(new Runnable() {
            @Override
            public void run() {
                try { AppState.catalog(MainActivity.this); } catch (Exception ignored) { }
            }
        }).start();
    }

    // ------------------------------------------------------------------ interface

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    private TextView label(String text, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(click);
        return b;
    }

    private View buildUi() {
        final int wrap = ViewGroup.LayoutParams.WRAP_CONTENT, match = ViewGroup.LayoutParams.MATCH_PARENT;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(0xFF101418);

        // barra de cima: separação de faixas e arquivo de música
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(4), dp(8), dp(4));
        stemsButton = button(Tr.t("Separar faixas", "Separate tracks"), new View.OnClickListener() {
            @Override
            public void onClick(View v) { showStemPanel(!stemPanelShown); }
        });
        stemsButton.setTextColor(ACCENT);
        bar.addView(stemsButton, lp(0, wrap, 1));
        bar.addView(button(Tr.t("Arquivo", "File"), new View.OnClickListener() {
            @Override
            public void onClick(View v) { pickFile(); }
        }), lp(wrap, wrap, 0));
        root.addView(bar, lp(match, wrap, 0));

        // ---- arquivo de música tocando
        fileRow = new LinearLayout(this);
        fileRow.setOrientation(LinearLayout.VERTICAL);
        fileRow.setBackgroundColor(0xFF222B36);
        fileRow.setPadding(dp(12), dp(8), dp(8), dp(4));
        LinearLayout fileTop = new LinearLayout(this);
        fileTop.setGravity(Gravity.CENTER_VERTICAL);
        filePlay = new PlayButton(this);
        filePlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (FilePlayer.shared.isPlaying()) FilePlayer.shared.pause();
                else FilePlayer.shared.play();
                refresh();
            }
        });
        fileTop.addView(filePlay, lp(dp(52), dp(52), 0));
        LinearLayout fileText = new LinearLayout(this);
        fileText.setOrientation(LinearLayout.VERTICAL);
        fileText.setPadding(dp(10), 0, dp(8), 0);
        fileTitle = label("", 14, 0xFFE8EDF2);
        fileTitle.setSingleLine(true);
        fileTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        fileText.addView(fileTitle, lp(match, wrap, 0));
        fileNote = label("", 12, MUTED);
        fileText.addView(fileNote, lp(match, wrap, 0));
        fileTop.addView(fileText, lp(0, wrap, 1));
        fileTop.addView(button(Tr.t("Fechar", "Close"), new View.OnClickListener() {
            @Override
            public void onClick(View v) { closeFile(); }
        }), lp(wrap, wrap, 0));
        fileRow.addView(fileTop, lp(match, wrap, 0));
        LinearLayout fileBottom = new LinearLayout(this);
        fileBottom.setGravity(Gravity.CENTER_VERTICAL);
        fileSeek = new SeekBar(this);
        fileSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) { }

            @Override
            public void onStartTrackingTouch(SeekBar bar) { seeking = true; }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                FilePlayer.shared.seekTo(bar.getProgress());
            }
        });
        fileBottom.addView(fileSeek, lp(0, wrap, 1));
        fileTime = label("0:00", 12, MUTED);
        fileBottom.addView(fileTime, lp(wrap, wrap, 0));
        fileRow.addView(fileBottom, lp(match, wrap, 0));
        fileRow.setVisibility(View.GONE);
        root.addView(fileRow, lp(match, wrap, 0));

        // velocidade do player: 0,25x a 2x em passos de 0,05 (tocar no texto volta para 1x)
        speedRow = new LinearLayout(this);
        speedRow.setGravity(Gravity.CENTER_VERTICAL);
        speedRow.setPadding(dp(12), dp(2), dp(8), dp(2));
        speedLabel = label("", 13, MUTED);
        speedLabel.setMinWidth(dp(118));
        speedLabel.setPadding(0, dp(8), 0, dp(8));
        speedLabel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { speedBar.setProgress(SPEED_NORMAL_STEP); }
        });
        speedRow.addView(speedLabel, lp(wrap, wrap, 0));
        speedBar = new SeekBar(this);
        speedBar.setMax(SPEED_MAX_STEP);
        speedBar.setProgress(SPEED_NORMAL_STEP);
        speedBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) { setPlaybackRate(SPEED_MIN + progress * SPEED_STEP); }
            @Override
            public void onStartTrackingTouch(SeekBar bar) { }
            @Override
            public void onStopTrackingTouch(SeekBar bar) { }
        });
        speedRow.addView(speedBar, lp(0, wrap, 1));
        speedRow.setVisibility(View.GONE);
        root.addView(speedRow, lp(match, wrap, 0));
        showPlaybackRate();
        FilePlayer.shared.setSpeed(playbackRate); // o tocador sobrevive à tela: volta a combinar com a barra

        // abas
        tabs = new LinearLayout(this);
        chordsTab = button(Tr.t("Acordes", "Chords"), new View.OnClickListener() {
            @Override
            public void onClick(View v) { showTab(false); }
        });
        toneTab = button(Tr.t("Timbre", "Tone"), new View.OnClickListener() {
            @Override
            public void onClick(View v) { showTab(true); }
        });
        tabs.addView(chordsTab, lp(0, wrap, 1));
        tabs.addView(toneTab, lp(0, wrap, 1));
        root.addView(tabs, lp(match, wrap, 0));

        // ---- aba Acordes
        chordPanel = new LinearLayout(this);
        chordPanel.setOrientation(LinearLayout.VERTICAL);
        chordPanel.setBackgroundColor(PANEL);
        chordPanel.setPadding(dp(12), dp(4), dp(12), dp(8));

        // anterior · atual · próximo, desenhados no braço; ocupa o espaço que sobrar na tela
        stripView = new ChordStripView(this);
        chordPanel.addView(stripView, lp(match, 0, 1f));

        infoView = label(idleHint(), 13, MUTED);
        infoView.setGravity(Gravity.CENTER);
        // o andamento pode sair no dobro ou na metade (70 ou 140?): tocar aqui corrige
        infoView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { chooseTempo(); }
        });
        chordPanel.addView(infoView, lp(match, wrap, 0));

        // grade de tempos: a linha de cima está tocando, a de baixo é o que vem depois
        gridView = new BeatGridView(this);
        LinearLayout.LayoutParams gridLp = lp(match, dp(84), 0);
        gridLp.topMargin = dp(6);
        gridLp.bottomMargin = dp(4);
        chordPanel.addView(gridView, gridLp);

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        sourceSpinner = new Spinner(this);
        sourceSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{Tr.t("Áudio interno", "Internal audio"), Tr.t("Microfone", "Microphone")}));
        controls.addView(sourceSpinner, lp(0, wrap, 1));
        listenButton = button(Tr.t("Ouvir", "Listen"), new View.OnClickListener() {
            @Override
            public void onClick(View v) { toggleListen(); }
        });
        controls.addView(listenButton, lp(wrap, wrap, 0));
        controls.addView(button(Tr.t("Zerar", "Reset"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                resetAnalysis();
                forgetChart();
                toast(Tr.t("Acordes e amostra de timbre zerados.", "Chords and tone sample reset."));
            }
        }), lp(wrap, wrap, 0));
        chordPanel.addView(controls, lp(match, wrap, 0));

        simpleBox = new CheckBox(this);
        simpleBox.setText(Tr.t("Acordes simples (só maiores e menores)", "Simple chords (major and minor only)"));
        simpleBox.setTextColor(MUTED);
        simpleBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { AppState.analyzer.chords.setSimpleMode(simpleBox.isChecked()); }
        });
        chordPanel.addView(simpleBox, lp(match, wrap, 0));

        bubbleBox = new CheckBox(this);
        bubbleBox.setText(Tr.t("Mostrar o acorde por cima de outros apps", "Show the chord over other apps"));
        bubbleBox.setTextColor(MUTED);
        bubbleBox.setChecked(prefs().getBoolean("bubble", true));
        bubbleBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs().edit().putBoolean("bubble", bubbleBox.isChecked()).apply();
                if (bubbleBox.isChecked()) askOverlayPermission();
            }
        });
        chordPanel.addView(bubbleBox, lp(match, wrap, 0));

        TextView version = label("Timbre Chord " + versionName(), 11, 0xFF5F6B78);
        version.setGravity(Gravity.CENTER);
        chordPanel.addView(version, lp(match, wrap, 0));
        root.addView(chordPanel, lp(match, 0, 1f));

        // ---- aba Timbre
        tonePanel = new ScrollView(this);
        tonePanel.setBackgroundColor(PANEL);
        LinearLayout tone = new LinearLayout(this);
        tone.setOrientation(LinearLayout.VERTICAL);
        tone.setPadding(dp(12), dp(8), dp(12), dp(12));

        sampleView = label(Tr.t("Amostra de timbre: 0 s", "Tone sample: 0 s"), 13, MUTED);
        tone.addView(sampleView, lp(match, wrap, 0));

        styleSpinner = new Spinner(this);
        styleSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, LocalToneEngine.styleLabels()));
        tone.addView(styleSpinner, lp(match, wrap, 0));

        LinearLayout aiRow = new LinearLayout(this);
        aiRow.setGravity(Gravity.CENTER_VERTICAL);
        aiBox = new CheckBox(this);
        aiBox.setText(Tr.t("Usar IA online", "Use online AI"));
        aiBox.setChecked(prefs().getBoolean("useAi", false));
        aiBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs().edit().putBoolean("useAi", aiBox.isChecked()).apply();
                if (aiBox.isChecked() && prefs().getString("apiKey", "").isEmpty()) showAiSettings();
            }
        });
        aiRow.addView(aiBox, lp(0, wrap, 1));
        aiRow.addView(button(Tr.t("Configurar IA", "Set up AI"), new View.OnClickListener() {
            @Override
            public void onClick(View v) { showAiSettings(); }
        }), lp(wrap, wrap, 0));
        tone.addView(aiRow, lp(match, wrap, 0));

        nameField = new EditText(this);
        nameField.setHint(Tr.t("Nome do timbre (opcional)", "Tone name (optional)"));
        nameField.setSingleLine(true);
        nameField.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        nameField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        nameField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        nameField.setImeOptions(EditorInfo.IME_ACTION_DONE);
        tone.addView(nameField, lp(match, wrap, 0));
        tone.addView(label(Tr.t("Em branco, o app usa o nome da música. No .prst da GP-150 cabem os 15 primeiros caracteres, sem acento.", "If blank, the app uses the song name. The GP-150 .prst holds the first 15 characters, without accents."), 12, MUTED),
                lp(match, wrap, 0));

        generateButton = button(Tr.t("Gerar timbre", "Generate tone"), new View.OnClickListener() {
            @Override
            public void onClick(View v) { generate(); }
        });
        tone.addView(generateButton, lp(match, wrap, 0));

        LinearLayout exports = new LinearLayout(this);
        exports.addView(exportButton("TXT", "txt"), lp(0, wrap, 1));
        exports.addView(exportButton("JSON", "json"), lp(0, wrap, 1));
        exports.addView(exportButton("PDF", "pdf"), lp(0, wrap, 1));
        exports.addView(exportButton(".prst", "prst"), lp(0, wrap, 1));
        tone.addView(exports, lp(match, wrap, 0));

        statusView = label(Tr.t("TXT, JSON e PDF servem para qualquer pedaleira. O .prst é o preset pronto da Valeton GP-150.", "TXT, JSON and PDF work for any pedalboard. The .prst is a ready-made Valeton GP-150 preset."), 12, MUTED);
        tone.addView(statusView, lp(match, wrap, 0));

        resultView = label("", 13, 0xFFE8EDF2);
        resultView.setTypeface(Typeface.MONOSPACE);
        resultView.setTextIsSelectable(true);
        resultView.setPadding(0, dp(8), 0, 0);
        tone.addView(resultView, lp(match, wrap, 0));

        tonePanel.addView(tone, new ViewGroup.LayoutParams(match, wrap));
        root.addView(tonePanel, lp(match, 0, 1.4f));

        stemPanel = buildStemPanel();
        stemPanel.setVisibility(View.GONE);
        root.addView(stemPanel, lp(match, 0, 1f));
        return root;
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return ""; }
    }

    /** Botão redondo de tocar/pausar. É desenhado, para não depender dos símbolos da fonte do aparelho. */
    private static final class PlayButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private boolean playing;

        PlayButton(Context context) {
            super(context);
            setClickable(true);
            setFocusable(true);
            setContentDescription(Tr.t("Tocar", "Play"));
        }

        void setPlaying(boolean value) {
            if (value == playing) return;
            playing = value;
            setContentDescription(value ? Tr.t("Pausar", "Pause") : Tr.t("Tocar", "Play"));
            invalidate();
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy);
            paint.setColor(isPressed() ? 0xFFCC8F00 : ACCENT);
            canvas.drawCircle(cx, cy, r, paint);
            paint.setColor(0xFF101418);
            float s = r * 0.42f;
            if (playing) {
                canvas.drawRect(cx - s, cy - s, cx - s * 0.3f, cy + s, paint);
                canvas.drawRect(cx + s * 0.3f, cy - s, cx + s, cy + s, paint);
            } else {
                path.rewind();
                path.moveTo(cx - s * 0.7f, cy - s);
                path.lineTo(cx + s, cy);
                path.lineTo(cx - s * 0.7f, cy + s);
                path.close();
                canvas.drawPath(path, paint);
            }
        }
    }

    private Button exportButton(String text, final String kind) {
        return button(text, new View.OnClickListener() {
            @Override
            public void onClick(View v) { export(kind); }
        });
    }

    private void showTab(boolean tone) {
        toneTabShown = tone;
        // com o painel de faixas aberto, as abas ficam escondidas
        boolean stems = stemPanelShown;
        tabs.setVisibility(stems ? View.GONE : View.VISIBLE);
        chordPanel.setVisibility(stems || tone ? View.GONE : View.VISIBLE);
        tonePanel.setVisibility(stems || !tone ? View.GONE : View.VISIBLE);
        stemPanel.setVisibility(stems ? View.VISIBLE : View.GONE);
        chordsTab.setTextColor(tone ? MUTED : ACCENT);
        toneTab.setTextColor(tone ? ACCENT : MUTED);
    }

    /** Zera acordes, andamento e a amostra de timbre: chamada quando começa outra música. */
    private void resetAnalysis() {
        AppState.analyzer.reset();
        AppState.recorder.pause();
        // som de outro app: o mapa vale só para esta escuta e recomeça junto com ela
        if (AppState.chartId.isEmpty()) AppState.chart = new ChordChart();
    }

    /**
     * Troca o mapa de acordes para o da música que abriu ("" = som de outro app, sem música definida).
     * O mapa anterior é guardado; o da música nova é carregado, se ela já foi ouvida antes.
     */
    private void switchChart(String id) {
        saveChart();
        AppState.recorder.pause();
        ChordChart saved = id.isEmpty() ? null : ChartStore.load(this, id);
        AppState.chart = saved != null ? saved : new ChordChart();
        AppState.chartId = id;
    }

    private void saveChart() {
        String id = AppState.chartId;
        ChordChart chart = AppState.chart;
        if (id.isEmpty() || !chart.isDirty() || chart.coveredSeconds() < 10) return;
        ChartStore.save(this, id, chart);
    }

    /** Botão Zerar: esquece os acordes guardados desta música e aprende de novo. */
    private void forgetChart() {
        String id = AppState.chartId;
        FileScanner.shared.cancel();
        AppState.recorder.pause();
        AppState.chart.clear();
        if (id.isEmpty()) return;
        ChartStore.delete(this, id);
        if (FilePlayer.shared.isLoaded() && fileUri != null)
            FileScanner.shared.start(this, fileUri, AppState.chart, simpleBox.isChecked());
    }

    // ------------------------------------------------------------------ separação de faixas

    /** Uma linha do painel: nome (toque = silenciar), barra de volume, porcentagem e Tr.t("Só", "Solo"). */
    private final class StemRow {
        final String source;
        final TextView name, percent;
        final SeekBar bar;
        final Button solo;

        StemRow(LinearLayout parent, final String source) {
            this.source = source;
            final int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(2), 0, dp(2));
            name = label(StemMixer.label(source), 15, 0xFFE8EDF2);
            name.setMinWidth(dp(84));
            name.setPadding(0, dp(10), dp(4), dp(10));
            name.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    StemMixer.shared.toggleMute(source);
                    updateRows();
                }
            });
            row.addView(name, lp(wrap, wrap, 0));
            bar = new SeekBar(MainActivity.this);
            bar.setMax(150);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar b, int progress, boolean fromUser) {
                    if (!fromUser) return;
                    StemMixer.shared.setGain(source, progress / 100f);
                    updateRows();
                }

                @Override
                public void onStartTrackingTouch(SeekBar b) { }

                @Override
                public void onStopTrackingTouch(SeekBar b) { }
            });
            row.addView(bar, lp(0, wrap, 1));
            percent = label("100%", 13, MUTED);
            percent.setMinWidth(dp(46));
            percent.setGravity(Gravity.END);
            row.addView(percent, lp(wrap, wrap, 0));
            solo = button(Tr.t("Só", "Solo"), new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    StemMixer.shared.toggleSolo(source);
                    updateRows();
                }
            });
            solo.setMinWidth(0);
            solo.setMinimumWidth(dp(52));
            row.addView(solo, lp(wrap, wrap, 0));
            parent.addView(row, lp(ViewGroup.LayoutParams.MATCH_PARENT, wrap, 0));
        }

        void update() {
            StemMixer m = StemMixer.shared;
            float g = m.gain(source);
            boolean muted = m.isMuted(source), soloed = source.equals(m.solo());
            boolean silent = muted || (!m.solo().isEmpty() && !soloed);
            int p = Math.round(g * 100);
            if (bar.getProgress() != p) bar.setProgress(p);
            name.setText(StemMixer.label(source) + (muted ? Tr.t(" (mudo)", " (muted)") : ""));
            name.setTextColor(silent ? 0xFF5F6B78 : 0xFFE8EDF2);
            percent.setText(p + "%");
            percent.setTextColor(p == 100 ? MUTED : ACCENT);
            solo.setTextColor(soloed ? ACCENT : MUTED);
        }
    }

    private ScrollView buildStemPanel() {
        final int wrap = ViewGroup.LayoutParams.WRAP_CONTENT, match = ViewGroup.LayoutParams.MATCH_PARENT;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PANEL);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(14));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(label(Tr.t("Faixas separadas", "Separated tracks"), 17, 0xFFE8EDF2), lp(0, wrap, 1));
        TextView back = label(Tr.t("✕ Acordes", "✕ Chords"), 13, MUTED);
        back.setPadding(dp(12), dp(10), 0, dp(10));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { showStemPanel(false); }
        });
        head.addView(back, lp(wrap, wrap, 0));
        box.addView(head, lp(match, wrap, 0));

        stemInfo = label("", 13, MUTED);
        stemInfo.setPadding(0, dp(4), 0, dp(8));
        box.addView(stemInfo, lp(match, wrap, 0));

        stemProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        stemProgress.setMax(1000);
        stemProgress.setVisibility(View.GONE);
        box.addView(stemProgress, lp(match, wrap, 0));

        stemAction = button("", new View.OnClickListener() {
            @Override
            public void onClick(View v) { stemAction(); }
        });
        box.addView(stemAction, lp(match, wrap, 0));

        stemRows = new LinearLayout(this);
        stemRows.setOrientation(LinearLayout.VERTICAL);
        box.addView(stemRows, lp(match, wrap, 0));

        stemNote = label(Tr.t("Toque no nome para silenciar a faixa; \"Só\" deixa tocando só ela. Até 150% para destacar uma faixa.", "Tap the name to mute the track; \"Solo\" plays only that one. Up to 150% to bring a track forward."), 12, MUTED);
        stemNote.setPadding(0, dp(6), 0, dp(6));
        box.addView(stemNote, lp(match, wrap, 0));

        LinearLayout buttons = new LinearLayout(this);
        stemReset = button(Tr.t("Todas em 100%", "All at 100%"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                StemMixer.shared.reset();
                updateRows();
            }
        });
        buttons.addView(stemReset, lp(0, wrap, 1));
        stemDelete = button(Tr.t("Apagar faixas", "Delete tracks"), new View.OnClickListener() {
            @Override
            public void onClick(View v) { confirmDeleteStems(); }
        });
        buttons.addView(stemDelete, lp(0, wrap, 1));
        box.addView(buttons, lp(match, wrap, 0));

        // músicas já separadas: tocam direto das faixas, sem esperar de novo
        savedTitle = label("", 15, 0xFFE8EDF2);
        savedTitle.setPadding(0, dp(18), 0, dp(4));
        box.addView(savedTitle, lp(match, wrap, 0));
        savedList = new LinearLayout(this);
        savedList.setOrientation(LinearLayout.VERTICAL);
        box.addView(savedList, lp(match, wrap, 0));

        scroll.addView(box, new ViewGroup.LayoutParams(match, wrap));
        return scroll;
    }

    private void showStemPanel(boolean show) {
        stemPanelShown = show;
        savedDirty = true;
        stemsButton.setText(show ? Tr.t("Voltar aos acordes", "Back to chords") : Tr.t("Separar faixas", "Separate tracks"));
        showTab(toneTabShown);
        refreshStems();
    }

    private void updateRows() {
        for (StemRow r : rows) r.update();
    }

    /** Arquivo aberto agora pode ser separado? (o som de outros apps não fica no aparelho) */
    private boolean fileOpen() {
        return FilePlayer.shared.isLoaded() && fileUri != null && AppState.chartId.startsWith("f_");
    }

    private void stemAction() {
        SeparationJob job = SeparationJob.shared;
        if (job.isRunning()) {
            job.cancel();
            return;
        }
        if (!fileOpen()) {
            pickFile();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMISSIONS + 100);
        long free = getFilesDir().getUsableSpace();
        long need = StemStore.estimateBytes(FilePlayer.shared.durationMs(), 6) + 400L * 1024 * 1024;
        if (FilePlayer.shared.durationMs() > 0 && free < need) {
            toast(String.format(Locale.US, Tr.t("Falta espaço: a separação precisa de uns %d MB livres.", "Not enough space: separation needs about %d MB free."), need / (1024 * 1024)));
            return;
        }
        job.start(this, fileUri, AppState.chartId, fileName.isEmpty() ? FilePlayer.shared.title() : fileName);
        refreshStems();
    }

    private void confirmDeleteStems() {
        final StemStore.StemSet set = FilePlayer.shared.stems();
        if (set == null) return;
        new AlertDialog.Builder(this)
                .setTitle(Tr.t("Apagar as faixas?", "Delete the tracks?"))
                .setMessage(String.format(Locale.US, Tr.t("Libera %d MB. A música continua tocando inteira; para usar as barras de novo, é preciso separar outra vez.", "Frees %d MB. The song keeps playing in full; to use the sliders again, you will need to separate it again."),
                        set.bytes() / (1024 * 1024)))
                .setPositiveButton(Tr.t("Apagar", "Delete"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        FilePlayer p = FilePlayer.shared;
                        int at = p.positionMs();
                        boolean playing = p.isPlaying();
                        String title = p.title();
                        StemStore.delete(MainActivity.this, set.id);
                        savedDirty = true;
                        if (fileUri != null) {
                            p.open(MainActivity.this, fileUri, title);
                            p.seekTo(at);
                            if (!playing) p.pause();
                        } else {
                            // aberta pela lista: sem o arquivo original, não há o que tocar
                            closeFile();
                        }
                        refreshStems();
                    }
                })
                .setNegativeButton(Tr.t("Cancelar", "Cancel"), null)
                .show();
    }

    /** Chamado a cada atualização da tela: troca para as faixas quando a separação termina e mostra o estado. */
    private void refreshStems() {
        SeparationJob job = SeparationJob.shared;
        FilePlayer player = FilePlayer.shared;
        String id = AppState.chartId;
        int state = job.state();
        if (state == SeparationJob.DONE) {
            if (job.songId().equals(id) && fileOpen() && !player.isStems()) {
                StemStore.StemSet set = StemStore.load(this, id);
                if (set != null) {
                    // troca sem voltar ao começo nem mudar play/pausa
                    StemMixer.shared.reset();
                    player.openStems(this, set, player.title(), player.positionMs(), player.isPlaying());
                    toast(Tr.t("Faixas prontas: use as barras para mudar o volume de cada uma.", "Tracks ready: use the sliders to change the volume of each one."));
                }
            }
            savedDirty = true;
            job.acknowledge();
        } else if (state == SeparationJob.FAILED || state == SeparationJob.CANCELLED) {
            if (state == SeparationJob.FAILED) toast(job.error());
            job.acknowledge();
        }
        if (!stemPanelShown) {
            stemsButton.setText(job.isRunning() ? String.format(Locale.US, Tr.t("Separando %d%%", "Separating %d%%"), Math.round(job.progress() * 100)) : Tr.t("Separar faixas", "Separate tracks"));
            return;
        }

        boolean ready = player.isStems();
        boolean running = job.isRunning();
        boolean mine = running && job.songId().equals(id);
        String info;
        String action = "";
        if (modelAvailable == null) modelAvailable = ModelStore.available(this);
        if (!modelAvailable) {
            info = Tr.t("Esta compilação do app veio sem o modelo de separação. Use o APK gerado pelo GitHub Actions.", "This build of the app came without the separation model. Use the APK built by GitHub Actions.");
        } else if (ready) {
            info = "“" + player.title() + Tr.t("” em 6 faixas. Mexa nas barras enquanto a música toca.", "” in 6 tracks. Move the sliders while the song plays.");
        } else if (mine) {
            info = String.format(Locale.US, Tr.t("Separando “%s”: %d%%%s\n%s\nPode usar outros apps; o andamento aparece na notificação.", "Separating “%s”: %d%%%s\n%s\nYou can use other apps; progress shows in the notification."),
                    job.title(), Math.round(job.progress() * 100),
                    job.etaSeconds() >= 0 ? " · " + SeparationService.eta(job.etaSeconds()) : "", job.stage());
            action = Tr.t("Cancelar", "Cancel");
        } else if (running) {
            info = String.format(Locale.US, Tr.t("Separando outra música (“%s”): %d%%. Espere terminar ou cancele para separar esta.", "Separating another song (“%s”): %d%%. Wait for it to finish or cancel it to separate this one."),
                    job.title(), Math.round(job.progress() * 100));
            action = Tr.t("Cancelar a outra separação", "Cancel the other separation");
        } else if (!fileOpen()) {
            info = Tr.t("A separação funciona com arquivos de música do aparelho (MP3, M4A, FLAC, OGG, WAV). ", "Separation works with music files on the device (MP3, M4A, FLAC, OGG, WAV). ")
                    + Tr.t("O som do YouTube ou de outros apps não pode ser separado: ele não fica guardado no aparelho.", "Sound from YouTube or other apps can\'t be separated: it isn\'t stored on the device.");
            action = Tr.t("Escolher música", "Choose song");
        } else {
            long mb = StemStore.estimateBytes(player.durationMs(), 6) / (1024 * 1024);
            info = Tr.t("Separa “", "Splits “") + player.title() + Tr.t("” em voz, guitarra, baixo, bateria, piano e outros, com uma IA que roda no ", "” into vocals, guitar, bass, drums, piano and other, with an AI that runs on the ")
                    + Tr.t("próprio celular (nada é enviado). Leva alguns minutos, conforme o aparelho; dá para usar outros apps enquanto isso.", "phone itself (nothing is sent). It takes a few minutes, depending on the device; you can use other apps meanwhile.")
                    + (mb > 0 ? String.format(Locale.US, Tr.t(" As faixas ocupam uns %d MB e ficam guardadas na lista abaixo.", " The tracks take about %d MB and are kept in the list below."), mb) : "");
            action = Tr.t("Separar em 6 faixas", "Separate into 6 tracks");
        }
        if (!info.equals(stemInfo.getText().toString())) stemInfo.setText(info);
        stemAction.setVisibility(action.isEmpty() ? View.GONE : View.VISIBLE);
        if (!action.equals(stemAction.getText().toString())) stemAction.setText(action);
        stemProgress.setVisibility(running ? View.VISIBLE : View.GONE);
        if (running) {
            stemProgress.setIndeterminate(job.progress() <= 0.001f);
            stemProgress.setProgress(Math.round(job.progress() * 1000));
        }

        StemStore.StemSet set = ready ? player.stems() : null;
        String key = set == null ? "" : set.id;
        if (!key.equals(stemRowsFor)) {
            stemRowsFor = key;
            stemRows.removeAllViews();
            rows.clear();
            if (set != null) {
                for (String source : StemMixer.ORDER)
                    if (java.util.Arrays.asList(set.sources).contains(source)) rows.add(new StemRow(stemRows, source));
                for (String source : set.sources) // alguma fonte fora da lista conhecida
                    if (!java.util.Arrays.asList(StemMixer.ORDER).contains(source)) rows.add(new StemRow(stemRows, source));
            }
        }
        int extras = set == null ? View.GONE : View.VISIBLE;
        stemRows.setVisibility(extras);
        stemNote.setVisibility(extras);
        stemReset.setVisibility(extras);
        stemDelete.setVisibility(extras);
        if (set != null) updateRows();
        refreshSaved();
    }

    /** Lista das músicas separadas (lida do disco só quando algo mudou). */
    private void refreshSaved() {
        String playing = FilePlayer.shared.isStems() ? FilePlayer.shared.stems().id : "";
        if (!savedDirty && playing.equals(savedShownFor)) return;
        savedDirty = false;
        savedShownFor = playing;
        final int wrap = ViewGroup.LayoutParams.WRAP_CONTENT, match = ViewGroup.LayoutParams.MATCH_PARENT;
        java.util.List<StemStore.StemSet> sets = StemStore.list(this);
        savedList.removeAllViews();
        if (sets.isEmpty()) {
            savedTitle.setVisibility(View.GONE);
            return;
        }
        savedTitle.setVisibility(View.VISIBLE);
        savedTitle.setText(String.format(Locale.US, Tr.t("Músicas separadas (%d) · %s", "Separated songs (%d) · %s"), sets.size(), megabytes(StemStore.totalBytes(sets))));
        for (final StemStore.StemSet set : sets) {
            boolean current = set.id.equals(playing);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(2), 0, dp(2));
            LinearLayout text = new LinearLayout(this);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setPadding(0, dp(8), dp(8), dp(8));
            TextView name = label((current ? "▶ " : "") + (set.title.isEmpty() ? Tr.t("Música", "Song") : set.title), 14, current ? ACCENT : 0xFFE8EDF2);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            text.addView(name, lp(match, wrap, 0));
            text.addView(label(clock((int) (set.frames * 1000 / StemStore.SAMPLE_RATE)) + " · " + megabytes(set.bytes()), 12, MUTED), lp(match, wrap, 0));
            text.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { openSaved(set); }
            });
            row.addView(text, lp(0, wrap, 1));
            Button remove = button("✕", new View.OnClickListener() {
                @Override
                public void onClick(View v) { confirmDeleteSaved(set); }
            });
            remove.setMinWidth(0);
            remove.setMinimumWidth(dp(48));
            remove.setTextColor(MUTED);
            row.addView(remove, lp(wrap, wrap, 0));
            savedList.addView(row, lp(match, wrap, 0));
        }
    }

    private static String megabytes(long bytes) {
        return bytes >= 1024L * 1024 * 1024
                ? String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
                : String.format(Locale.US, "%d MB", bytes / (1024 * 1024));
    }

    /** Toca uma música da lista direto das faixas (o arquivo original nem precisa existir mais). */
    private void openSaved(StemStore.StemSet set) {
        if (FilePlayer.shared.isStems() && set.id.equals(FilePlayer.shared.stems().id)) return;
        StemStore.StemSet fresh = StemStore.load(this, set.id); // marca como usada agora
        if (fresh == null) {
            toast(Tr.t("Essas faixas não estão mais completas no aparelho.", "These tracks are no longer complete on the device."));
            savedDirty = true;
            return;
        }
        if (CaptureService.running) startService(new Intent(this, CaptureService.class).setAction(CaptureService.ACTION_STOP));
        FileScanner.shared.cancel();
        resetAnalysis();
        StemMixer.shared.reset();
        FilePlayer.shared.openStems(this, fresh, fresh.title, 0, true);
        fileUri = null;
        fileName = fresh.title;
        switchChart(fresh.id); // os acordes guardados da música voltam junto
        shownFileError = "";
        fileTitle.setText(fresh.title);
        fileRow.setVisibility(View.VISIBLE);
        savedDirty = true;
    }

    private void confirmDeleteSaved(final StemStore.StemSet set) {
        if (FilePlayer.shared.isStems() && set.id.equals(FilePlayer.shared.stems().id)) {
            confirmDeleteStems();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(Tr.t("Apagar \u201c", "Delete \u201c") + set.title + "\u201d?")
                .setMessage(Tr.t("Libera ", "Frees ") + megabytes(set.bytes()) + Tr.t(". Para usar as barras nessa música de novo, é preciso separar outra vez.", ". To use the sliders on this song again, you will need to separate it again."))
                .setPositiveButton(Tr.t("Apagar", "Delete"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        StemStore.delete(MainActivity.this, set.id);
                        savedDirty = true;
                        refreshStems();
                    }
                })
                .setNegativeButton(Tr.t("Cancelar", "Cancel"), null)
                .show();
    }

    // ------------------------------------------------------------------ arquivo de música

    private void pickFile() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*");
        try {
            startActivityForResult(pick, REQ_FILE);
        } catch (Exception e) {
            toast(Tr.t("Não encontrei um seletor de arquivos neste aparelho.", "Couldn\'t find a file picker on this device."));
        }
    }

    private void openFile(Uri uri) {
        if (uri == null) return;
        String name = "";
        long size = 0;
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
                if (!c.isNull(1)) size = c.getLong(1);
            }
        } catch (Exception ignored) { }
        if (name == null || name.isEmpty()) name = Tr.t("Arquivo de música", "Music file");
        // o mesmo arquivo (nome e tamanho) reaproveita os acordes já analisados
        String chartId = "f_" + Integer.toHexString((name + "|" + size).hashCode()) + "_" + size;
        name = name.replaceAll("\\.[A-Za-z0-9]{2,4}$", "");
        // o arquivo já entrega o áudio direto ao analisador: a escuta de outros apps sairia em dobro
        if (CaptureService.running) startService(new Intent(this, CaptureService.class).setAction(CaptureService.ACTION_STOP));
        resetAnalysis();
        StemMixer.shared.reset();
        // já separada antes: toca direto das faixas, com as barras valendo
        StemStore.StemSet saved = StemStore.load(this, chartId);
        if (saved != null) FilePlayer.shared.openStems(this, saved, name, 0, true);
        else FilePlayer.shared.open(this, uri, name);
        fileUri = uri;
        fileName = name;
        switchChart(chartId);
        // analisa a música inteira agora, em segundo plano: o próximo acorde aparece antes de tocar
        if (!AppState.chart.isComplete()) FileScanner.shared.start(this, uri, AppState.chart, simpleBox.isChecked());
        shownFileError = "";
        fileTitle.setText(name);
        fileRow.setVisibility(View.VISIBLE);
    }

    private void closeFile() {
        if (!FilePlayer.shared.isLoaded() && fileRow.getVisibility() != View.VISIBLE) return;
        FilePlayer.shared.close();
        FileScanner.shared.cancel();
        fileUri = null;
        fileName = "";
        if (AppState.chartId.startsWith("f_")) switchChart("");
        fileRow.setVisibility(View.GONE);
    }

    private static String clock(int ms) {
        int s = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void askOverlayPermission() {
        if (Settings.canDrawOverlays(this)) return;
        new AlertDialog.Builder(this)
                .setTitle(Tr.t("Acorde por cima de outros apps", "Chord over other apps"))
                .setMessage(Tr.t("Para o acorde aparecer em um quadrinho enquanto você usa o YouTube ou o player de música, ", "For the chord to appear in a small box while you use YouTube or the music player, ")
                        + Tr.t("o Android precisa da permissão \"Sobrepor a outros apps\". Sem ela, o acorde aparece só na notificação.", "Android needs the \"Display over other apps\" permission. Without it, the chord only shows in the notification."))
                .setPositiveButton(Tr.t("Abrir a permissão", "Open the permission"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) {
                            toast(Tr.t("Abra Configurações > Apps > Timbre Chord > Sobrepor a outros apps.", "Open Settings > Apps > Timbre Chord > Display over other apps."));
                        }
                    }
                })
                .setNegativeButton(Tr.t("Agora não", "Not now"), null)
                .show();
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    private SharedPreferences prefs() { return getSharedPreferences("timbrechord", MODE_PRIVATE); }

    // ------------------------------------------------------------------ player

    private void setPlaybackRate(float rate) {
        playbackRate = Math.round(rate * 100) / 100f;
        showPlaybackRate();
        FilePlayer.shared.setSpeed(playbackRate);
    }

    /**
     * Quanto o andamento medido está esticado em relação à música original: o arquivo é analisado no
     * andamento original e o áudio de outros apps não passa pela barra, então é sempre 1.
     */
    private float tempoFactor() {
        return 1f;
    }

    private void showPlaybackRate() {
        boolean normal = Math.abs(playbackRate - 1f) < 0.001f;
        speedLabel.setText(String.format(Locale.US, Tr.t("Velocidade %.2fx", "Speed %.2fx"), playbackRate));
        speedLabel.setTextColor(normal ? MUTED : ACCENT);
    }

    /** Posição da música agora, em segundos. */
    private double songPosition() {
        if (FilePlayer.shared.isLoaded()) return Math.max(0, FilePlayer.shared.positionMs() / 1000.0 - FILE_OUT_DELAY);
        return AppState.analyzer.seconds(); // som de outro app: o relógio é o da própria escuta
    }

    /** Arquivo de música aberto ou compartilhado com o app. */
    private boolean handleShare(Intent intent) {
        if (intent == null) return false;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            openFile(intent.getData());
            return true;
        }
        if (!Intent.ACTION_SEND.equals(intent.getAction())) return false;
        Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        if (stream == null) return false;
        openFile(stream);
        return true;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShare(intent);
    }

    private String songTitle() {
        return FilePlayer.shared.isLoaded() ? FilePlayer.shared.title() : "";
    }

    // ------------------------------------------------------------------ captura

    private void toggleListen() {
        if (CaptureService.running) {
            startService(new Intent(this, CaptureService.class).setAction(CaptureService.ACTION_STOP));
            return;
        }
        if (FilePlayer.shared.isLoaded()) {
            toast(Tr.t("O arquivo aberto já está sendo analisado. Feche o arquivo para ouvir outro app.", "The open file is already being analyzed. Close the file to listen to another app."));
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            String[] wanted = Build.VERSION.SDK_INT >= 33
                    ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[]{Manifest.permission.RECORD_AUDIO};
            requestPermissions(wanted, REQ_PERMISSIONS);
            return;
        }
        if (sourceSpinner.getSelectedItemPosition() == 1) {
            startCapture(true, 0, null);
            return;
        }
        MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        Intent ask = Build.VERSION.SDK_INT >= 34
                ? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : manager.createScreenCaptureIntent();
        try {
            startActivityForResult(ask, REQ_PROJECTION);
        } catch (Exception e) {
            toast(Tr.t("Este aparelho não liberou a captura do áudio interno. Use a fonte Microfone.", "This device doesn\'t allow internal audio capture. Use the Microphone source."));
        }
    }

    private void startCapture(boolean mic, int resultCode, Intent data) {
        Intent i = new Intent(this, CaptureService.class).setAction(CaptureService.ACTION_START)
                .putExtra(CaptureService.EXTRA_MIC, mic);
        if (!mic) i.putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode).putExtra(CaptureService.EXTRA_RESULT_DATA, data);
        CaptureService.lastError = "";
        shownError = "";
        try {
            startForegroundService(i);
        } catch (Exception e) {
            toast(Tr.t("Não consegui iniciar a escuta: ", "Could not start listening: ") + e.getMessage());
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSIONS) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) toggleListen();
        else toast(Tr.t("Sem a permissão de áudio o app não consegue ouvir a música. O som é só analisado, nunca gravado.", "Without audio permission the app can\'t hear the music. The sound is only analyzed, never recorded."));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE) {
            if (resultCode == RESULT_OK && data != null) openFile(data.getData());
            return;
        }
        if (requestCode != REQ_PROJECTION) return;
        if (resultCode == RESULT_OK && data != null) {
            startCapture(false, resultCode, data);
            if (bubbleBox.isChecked()) askOverlayPermission();
        }
        else toast(Tr.t("Captura não autorizada. Para ouvir o áudio interno é preciso aceitar o aviso do Android.", "Capture not allowed. To listen to internal audio you need to accept the Android prompt."));
    }

    // ------------------------------------------------------------------ atualização da tela

    private void refresh() {
        LiveAnalyzer a = AppState.analyzer;
        boolean listening = CaptureService.running;
        listenButton.setText(listening ? Tr.t("Parar", "Stop") : Tr.t("Ouvir", "Listen"));
        sourceSpinner.setEnabled(!listening);

        FilePlayer player = FilePlayer.shared;
        boolean fileMode = player.isLoaded();
        ChordChart chart = AppState.chart;
        double position = songPosition();

        // arquivo: quem preenche o mapa é a análise antecipada; se ela não deu conta, aprende enquanto toca
        // (outro app: é o serviço de escuta)
        if (!AppState.chartId.isEmpty() && fileMode) {
            if (player.isPlaying() && !FileScanner.shared.isRunning() && !chart.isComplete())
                AppState.recorder.update(chart, a.chords, player.positionMs() / 1000.0, 1);
            else AppState.recorder.pause();
        }

        // acorde mostrado: o do mapa, quando o trecho já é conhecido (sem atraso); senão, o que o detector ouve agora
        String shownChord = listening || player.isPlaying() ? a.chords.current() : "";
        String previousChord = "", nextChord = "";
        boolean nextIsGuess = false;
        ChordChart.Grid grid = null;
        if (!Double.isNaN(position)) {
            String known = chart.at(position);
            if (known != null) shownChord = known;
            ChordChart.Seg before = chart.previous(position, shownChord), after = chart.next(position, shownChord);
            if (before != null) previousChord = before.chord;
            if (after != null) {
                nextChord = after.chord;
            } else {
                // trecho ainda não ouvido: palpite pela repetição da sequência
                List<String> played = chart.progressionUntil(position);
                if (!shownChord.isEmpty() && (played.isEmpty() || !played.get(played.size() - 1).equals(shownChord))) played.add(shownChord);
                nextChord = ChordChart.predictNext(played);
                nextIsGuess = !nextChord.isEmpty();
            }
            if (!chart.isEmpty()) grid = chart.grid(position, BeatGridView.COLS, BeatGridView.ROWS);
        }
        stripView.set(previousChord, shownChord, nextChord, nextIsGuess);
        gridView.set(grid);

        if (++tickCount % 3 == 0) {
            StringBuilder info = new StringBuilder();
            String key = a.chords.key();
            // música inteira analisada: o andamento dela, fixo; senão, o medido ao vivo (últimos 30 s)
            float bpm = songBpm();
            if (!key.isEmpty()) {
                info.append(Tr.t("Tom: ", "Key: ")).append(key);
                String relative = a.chords.relativeKey();
                if (!relative.isEmpty()) info.append(Tr.t(" · relativo: ", " · relative: ")).append(relative);
            }
            if (bpm >= 25) info.append(info.length() > 0 ? "  ·  " : "").append(Math.round(bpm)).append(" BPM");
            if (listening) {
                int bars = Math.min(8, Math.round(a.level() * 16));
                info.append(info.length() > 0 ? "  ·  " : "").append(Tr.t("nível ", "level "));
                for (int i = 0; i < 8; i++) info.append(i < bars ? '●' : '○');
                if (a.seconds() > 3 && a.level() < 0.002f)
                    info.append(Tr.t("\nSem som chegando: confira se a música está tocando. Alguns apps bloqueiam a captura; nesse caso use a fonte Microfone.", "\nNo sound coming in: check that the music is playing. Some apps block capture; in that case use the Microphone source."));
            } else if (info.length() == 0 && chart.isEmpty()) {
                info.append(idleHint());
            }
            String status = chartStatus(chart, fileMode, listening);
            if (!status.isEmpty()) info.append(info.length() > 0 ? "\n" : "").append(status);
            infoView.setText(info);

            // a grade precisa do andamento; com arquivo, quem mede é a análise antecipada
            if (!chart.isComplete() && !FileScanner.shared.isRunning() && bpm >= 50) chart.setBpm(bpm / chart.tempoScale());
            if (tickCount % 90 == 0 || (chart.isComplete() && chart.isDirty())) saveChart();

            double sample = a.tone.seconds();
            sampleView.setText(String.format(Locale.US, Tr.t("Amostra de timbre: %.0f s%s", "Tone sample: %.0f s%s"), sample,
                    sample < 8 ? Tr.t(" (deixe tocar pelo menos 8 s; 30 s ou mais dá um resultado melhor)", " (let it play at least 8 s; 30 s or more gives a better result)") : ""));
        }

        // a barra do arquivo fica na tela enquanto houver um arquivo escolhido, mesmo se ele falhar ao tocar
        int fileVisibility = player.isLoaded() ? View.VISIBLE : View.GONE;
        if (fileRow.getVisibility() != fileVisibility) fileRow.setVisibility(fileVisibility);
        int speedVisibility = fileVisibility;
        if (speedRow.getVisibility() != speedVisibility) speedRow.setVisibility(speedVisibility);
        if (player.isLoaded()) {
            if (!player.title().equals(fileTitle.getText().toString())) fileTitle.setText(player.title());
            boolean playing = player.isPlaying();
            filePlay.setPlaying(playing);
            String problem = player.error();
            String note = !problem.isEmpty() ? problem + Tr.t(" Toque no botão para tentar de novo.", " Tap the button to try again.")
                    : playing ? Tr.t("Tocando", "Playing")
                    : player.isEnded() ? Tr.t("Fim da música · toque no botão para ouvir de novo", "End of song · tap the button to listen again")
                    : Tr.t("Pausado · toque no botão para tocar", "Paused · tap the button to play");
            if (!note.equals(fileNote.getText().toString())) {
                fileNote.setText(note);
                fileNote.setTextColor(problem.isEmpty() ? MUTED : 0xFFFF8A80);
            }
            if (!problem.equals(shownFileError)) {
                shownFileError = problem;
                if (!problem.isEmpty()) toast(problem);
            }
            int duration = player.durationMs(), playedMs = player.positionMs();
            if (fileSeek.getMax() != Math.max(1, duration)) fileSeek.setMax(Math.max(1, duration));
            if (!seeking) fileSeek.setProgress(playedMs);
            fileTime.setText(clock(seeking ? fileSeek.getProgress() : playedMs) + " / " + clock(duration));
        }
        String error = CaptureService.lastError;
        if (!error.isEmpty() && !error.equals(shownError)) {
            shownError = error;
            toast(error);
        }
        refreshStems();
    }

    /** Uma linha dizendo quanto da música o app já conhece ("" quando não há nada a dizer). */
    private String chartStatus(ChordChart chart, boolean fileMode, boolean listening) {
        if (fileMode) {
            FileScanner scanner = FileScanner.shared;
            if (scanner.isRunning()) return String.format(Locale.US, Tr.t("Analisando a música inteira: %d%%", "Analyzing the whole song: %d%%"), Math.round(scanner.progress() * 100));
            return chart.isComplete() ? Tr.t("Música inteira analisada: o próximo acorde aparece adiantado.", "Whole song analyzed: the next chord shows up ahead of time.") : "";
        }
        return "";
    }

    // ------------------------------------------------------------------ timbre

    private void generate() {
        if (generating) return;
        final LiveAnalyzer a = AppState.analyzer;
        final ToneAnalyzer.Features features = a.features();
        features.bpm = songBpm(); // o delay é calculado para o andamento da música
        final int style = styleSpinner.getSelectedItemPosition();
        final String title = songTitle();
        final String customName = toneName();
        final String key = a.chords.key();
        final List<String> progression = ChainExporter.progression(a.chords.timeline(), a.seconds());
        final boolean useAi = aiBox.isChecked();
        final String apiKey = prefs().getString("apiKey", "");
        final String model = prefs().getString("model", AiToneEngine.DEFAULT_MODEL);
        final String endpoint = prefs().getString("endpoint", AiToneEngine.DEFAULT_ENDPOINT);
        if (useAi && apiKey.isEmpty()) {
            showAiSettings();
            return;
        }
        generating = true;
        generateButton.setEnabled(false);
        generateButton.setText(useAi ? Tr.t("Consultando a IA…", "Asking the AI…") : Tr.t("Gerando…", "Generating…"));
        new Thread(new Runnable() {
            @Override
            public void run() {
                ToneChain chain = null;
                String problem = null;
                EffectCatalog catalog = null;
                try {
                    catalog = AppState.catalog(MainActivity.this);
                    if (useAi) {
                        try {
                            chain = AiToneEngine.generate(catalog, endpoint, model, apiKey, features, style, title, key, progression);
                        } catch (Exception e) {
                            problem = Tr.t("A IA não respondeu (", "The AI didn\'t respond (") + e.getMessage() + Tr.t("). Usei a análise local.", "). Used the local analysis.");
                        }
                    }
                    if (chain == null) {
                        chain = LocalToneEngine.generate(catalog, features, style, title);
                        if (problem != null) chain.notes.add(0, problem);
                    }
                    if (!customName.isEmpty()) chain.name = customName;
                    chain.songTitle = title;
                    chain.key = key;
                    chain.bpm = features.bpm;
                    chain.progression.clear();
                    chain.progression.addAll(progression.subList(0, Math.min(progression.size(), 160)));
                } catch (Exception e) {
                    chain = null;
                    problem = Tr.t("Não consegui gerar o timbre: ", "Could not generate the tone: ") + e.getMessage();
                }
                final ToneChain result = chain;
                final String message = problem;
                final String text = result == null || catalog == null ? "" : ChainExporter.toText(result, catalog);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        generating = false;
                        generateButton.setEnabled(true);
                        generateButton.setText(Tr.t("Gerar timbre", "Generate tone"));
                        if (result != null) {
                            lastChain = result;
                            resultView.setText(text);
                            statusView.setText(Tr.t("Pronto. Escolha o arquivo: TXT, JSON e PDF servem para qualquer pedaleira; o .prst é o preset da Valeton GP-150.", "Done. Choose the file: TXT, JSON and PDF work for any pedalboard; the .prst is the Valeton GP-150 preset."));
                        }
                        if (message != null) toast(message);
                    }
                });
            }
        }).start();
    }

    /** Andamento mostrado: o da música inteira (arquivo analisado) ou o ao vivo, com a correção de dobro/metade. */
    private float songBpm() {
        ChordChart chart = AppState.chart;
        if (chart.isComplete() && chart.bpm() >= 30) return chart.shownBpm();
        return AppState.analyzer.tempo.bpm() / tempoFactor() * chart.tempoScale();
    }

    /** Tocar no texto do BPM: a pessoa escolhe entre a metade, o medido e o dobro (fica guardado na música). */
    private void chooseTempo() {
        final ChordChart chart = AppState.chart;
        final float shown = songBpm(), scale = chart.tempoScale();
        if (shown < 15) {
            toast(Tr.t("O andamento ainda não foi medido.", "The tempo hasn\'t been measured yet."));
            return;
        }
        final float measured = shown / scale;
        final float[] scales = {0.5f, 1f, 2f};
        String[] items = new String[3];
        String[] names = {Tr.t("metade", "half"), Tr.t("medido", "measured"), Tr.t("dobro", "double")};
        for (int i = 0; i < 3; i++)
            items[i] = Math.round(measured * scales[i]) + " BPM (" + names[i] + ")" + (scales[i] == scale ? "  ✓" : "");
        new AlertDialog.Builder(this)
                .setTitle(Tr.t("Andamento", "Tempo"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        chart.setTempoScale(scales[which]);
                        saveChart();
                        refresh();
                    }
                })
                .setNegativeButton(Tr.t("Cancelar", "Cancel"), null)
                .show();
    }

    /** Nome que a pessoa digitou para o timbre; vazio quando ela deixou o app escolher. */
    private String toneName() {
        return nameField.getText().toString().replaceAll("\\s+", " ").trim();
    }

    private void showAiSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText key = new EditText(this);
        key.setHint(Tr.t("Chave da API (sk-…)", "API key (sk-…)"));
        key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setText(prefs().getString("apiKey", ""));
        final EditText model = new EditText(this);
        model.setHint(Tr.t("Modelo", "Model"));
        model.setSingleLine(true);
        model.setText(prefs().getString("model", AiToneEngine.DEFAULT_MODEL));
        final EditText endpoint = new EditText(this);
        endpoint.setHint(Tr.t("Endereço da API", "API address"));
        endpoint.setSingleLine(true);
        endpoint.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        endpoint.setText(prefs().getString("endpoint", AiToneEngine.DEFAULT_ENDPOINT));
        box.addView(label(Tr.t("A IA é opcional. Com ela, o app envia o nome da música, os acordes e as medidas do som (nunca o áudio) ", "The AI is optional. With it, the app sends the song name, the chords and the sound measurements (never the audio) ")
                + Tr.t("para o serviço abaixo, usando a sua chave. A chave fica guardada só neste aparelho.", "to the service below, using your key. The key is stored only on this device."), 13, MUTED));
        box.addView(key);
        box.addView(model);
        box.addView(endpoint);
        new AlertDialog.Builder(this)
                .setTitle(Tr.t("IA online", "Online AI"))
                .setView(box)
                .setPositiveButton(Tr.t("Salvar", "Save"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        prefs().edit()
                                .putString("apiKey", key.getText().toString().trim())
                                .putString("model", model.getText().toString().trim())
                                .putString("endpoint", endpoint.getText().toString().trim())
                                .apply();
                    }
                })
                .setNegativeButton(Tr.t("Cancelar", "Cancel"), null)
                .show();
    }

    // ------------------------------------------------------------------ arquivos

    private void export(String kind) {
        final ToneChain chain = lastChain;
        if (chain == null) {
            toast(Tr.t("Gere o timbre primeiro.", "Generate the tone first."));
            return;
        }
        try {
            EffectCatalog catalog = AppState.catalog(this);
            // o nome pode ter sido digitado ou trocado depois de gerar: vale o que está no campo agora
            String customName = toneName();
            if (!customName.isEmpty() && !customName.equals(chain.name)) {
                chain.name = customName;
                resultView.setText(ChainExporter.toText(chain, catalog));
            }
            String base = fileBase(chain, customName);
            byte[] bytes;
            String mime, name, extra = "";
            if ("json".equals(kind)) {
                bytes = ChainExporter.toJson(chain, catalog).getBytes(StandardCharsets.UTF_8);
                mime = "application/json";
                name = base + ".json";
            } else if ("pdf".equals(kind)) {
                bytes = PdfExporter.create(ChainExporter.toText(chain, catalog));
                mime = "application/pdf";
                name = base + ".pdf";
            } else if ("prst".equals(kind)) {
                bytes = PrstWriter.create(AppState.prstTemplate(this), catalog, chain);
                mime = "application/octet-stream";
                name = base + ".prst";
                extra = "\n\nPreset \"" + PrstWriter.presetName(chain.name) + Tr.t("\" no formato da Valeton GP-150. ", "\" in Valeton GP-150 format. ")
                        + Tr.t("Importe pelo programa ou app da Valeton.", "Import it with the Valeton software or app.");
            } else {
                bytes = ChainExporter.toText(chain, catalog).getBytes(StandardCharsets.UTF_8);
                mime = "text/plain";
                name = base + ".txt";
            }
            final Uri uri = saveToDownloads(name, mime, bytes);
            final String shareMime = mime;
            new AlertDialog.Builder(this)
                    .setTitle(Tr.t("Arquivo salvo", "File saved"))
                    .setMessage("Downloads/TimbreChord/" + name + extra)
                    .setPositiveButton("OK", null)
                    .setNeutralButton(Tr.t("Compartilhar", "Share"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            Intent send = new Intent(Intent.ACTION_SEND).setType(shareMime)
                                    .putExtra(Intent.EXTRA_STREAM, uri)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(Intent.createChooser(send, Tr.t("Compartilhar arquivo", "Share file")));
                        }
                    })
                    .show();
        } catch (Exception e) {
            toast(Tr.t("Não consegui salvar o arquivo: ", "Could not save the file: ") + e.getMessage());
        }
    }

    private static String fileBase(ToneChain chain, String customName) {
        String source = !customName.isEmpty() ? customName : chain.songTitle.isEmpty() ? chain.name : chain.songTitle;
        String clean = java.text.Normalizer.normalize(source, java.text.Normalizer.Form.NFD)
                .replaceAll("[^A-Za-z0-9 _-]", "").trim().replaceAll("\\s+", "_");
        if (clean.length() > 40) clean = clean.substring(0, 40);
        if (clean.isEmpty()) clean = "timbre";
        return clean + "_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }

    private Uri saveToDownloads(String name, String mime, byte[] bytes) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TimbreChord");
        Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new java.io.IOException(Tr.t("o Android recusou a criação do arquivo", "Android refused to create the file"));
        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new java.io.IOException(Tr.t("não foi possível abrir o arquivo para escrita", "could not open the file for writing"));
            out.write(bytes);
        }
        return uri;
    }

    // ------------------------------------------------------------------ ciclo de vida

    @Override
    protected void onStart() {
        super.onStart();
        CaptureService.bubbleWanted = false;
        ui.post(ticker);
    }

    @Override
    protected void onStop() {
        ui.removeCallbacks(ticker);
        saveChart();
        // fora do app, o acorde segue em um quadrinho por cima do que estiver na tela
        CaptureService.bubbleWanted = CaptureService.running && !isFinishing() && prefs().getBoolean("bubble", true);
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("stems", stemPanelShown);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (stemPanelShown) showStemPanel(false);
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(ticker);
        if (isFinishing()) {
            FileScanner.shared.cancel();
            FilePlayer.shared.close();
            stopService(new Intent(this, CaptureService.class));
            AppState.analyzer.reset();
        }
        super.onDestroy();
    }
}

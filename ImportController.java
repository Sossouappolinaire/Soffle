package com.solfege.master;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Onglet « Import ». Deux types de partitions :
 * - avec portée (toutes clés) : lecture optique hors ligne ;
 * - en solfège chiffré (d r m f s l t), même manuscrit : lecture par IA de vision + texte modifiable.
 * Les 4 voix sont chantées : voix féminine pour soprano et alto, masculine pour ténor et basse.
 */
public final class ImportController {
    private static final int MAX_SIDE = 2000;
    private static final int MIN_SIDE = 1400;
    private static final int[] VOICE_COLORS = {0xFFD64545, 0xFFE08A1E, 0xFF2F5FD0, 0xFF2E8B57};
    private static final float[] VOICE_GAIN = {0.9f, 0.9f, 1.0f, 1.1f};
    private static final String[] VOICE_KEYS = {"S", "A", "T", "B"};

    private final AppCompatActivity act;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ScorePlayer player = new ScorePlayer();
    private final SharedPreferences prefs;
    private final ActivityResultLauncher<String> picker;
    private final ActivityResultLauncher<Uri> treePicker;     // choix de l'emplacement du dossier « solfak »
    private final LinearLayout solfakList;
    private final TextView tvSolfakInfo;
    private Runnable pendingAfterFolder;
    private final View layoutAiProgress;
    private final TextView tvAiProgress, btnSolfaAi;
    private final ProgressBar progressAi;
    private final LinearLayout volumeContainer;
    private final TextView[] tvVol = new TextView[4];
    private final int[] volPct = {100, 100, 100, 100};   // volume de chaque voix, 0 à 200 %

    private final TextView tvStatus, btnLayout, btnKey, tvTempo, btnTonic;
    private final ImageView ivPreview;
    private final ProgressBar progressPlay;
    private final TextView tvPlayProgress;
    private final LinearLayout voicesContainer;
    private final View layoutStaffControls, layoutSolfa;
    private final TextView tvLicence;
    private final EditText[] etVoice = new EditText[4];
    private final EditText etLyrics;
    private final TextView[] btnOct = new TextView[4];

    private ScoreOmr.Analysis analysis;
    private Bitmap baseBitmap, overlayBitmap;
    private byte[] lastJpeg;
    private boolean solfaMode = false;
    private boolean aiStaff = false;   // la partition importée est sur portées : l'IA la lit et la convertit en solfège chiffré
    private boolean singLyrics = false;   // false = chante les notes (do ré mi…), true = chante les paroles
    private TextView btnSingMode;
    private int perSystem = 4;
    private int[] clefBase = {ScoreOmr.CLEF_G2, ScoreOmr.CLEF_G2, ScoreOmr.CLEF_G2_8, ScoreOmr.CLEF_F4};
    private int keySig = 0;
    private int tonicPc = 0;
    private final int[] octShift = new int[4];
    private static final int MIN_BPM = 20, MAX_BPM = 200;   // 1 tempo = 1 temps (une case entre deux « : »)
    private int kickPct = 70;   // volume de la grosse caisse, 0 (coupée) à 100 %
    private boolean holdSilent = true;   // sur « - » : la voix se tait (vrai) ou tient la note (faux)
    private int notePct = VoiceRegle.NOTE_PCT_DEFAULT;   // durée tenue de la note : 92 % comme dans timbres (20 à 500 %)
    private int bpm = 60;   // tempo normal : 1 temps = 1 seconde
    private List<ScoreModel.Voice> voices = new ArrayList<>();

    public ImportController(AppCompatActivity act) {
        this.act = act;
        prefs = act.getSharedPreferences("solfege_prefs", Context.MODE_PRIVATE);
        picker = act.registerForActivityResult(new ActivityResultContracts.GetContent(), this::onImagePicked);
        tvStatus = act.findViewById(R.id.tvImportStatus);
        btnLayout = act.findViewById(R.id.btnLayout);
        btnKey = act.findViewById(R.id.btnKey);
        btnTonic = act.findViewById(R.id.btnTonic);
        tvTempo = act.findViewById(R.id.tvTempo);
        ivPreview = act.findViewById(R.id.ivScorePreview);
        progressPlay = act.findViewById(R.id.progressPlay);
        tvPlayProgress = act.findViewById(R.id.tvPlayProgress);
        voicesContainer = act.findViewById(R.id.voicesContainer);
        layoutStaffControls = act.findViewById(R.id.layoutStaffControls);
        layoutSolfa = act.findViewById(R.id.layoutSolfa);
        tvLicence = act.findViewById(R.id.tvLicence);
        etLyrics = act.findViewById(R.id.etLyrics);
        treePicker = act.registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), this::onTreePicked);
        solfakList = act.findViewById(R.id.solfakList);
        tvSolfakInfo = act.findViewById(R.id.tvSolfakInfo);
        volumeContainer = act.findViewById(R.id.volumeContainer);
        layoutAiProgress = act.findViewById(R.id.layoutAiProgress);
        tvAiProgress = act.findViewById(R.id.tvAiProgress);
        progressAi = act.findViewById(R.id.progressAi);
        btnSolfaAi = act.findViewById(R.id.btnSolfaAi);
        for (int i = 0; i < 4; i++) volPct[i] = Math.max(0, Math.min(200, prefs.getInt("vol_" + i, 100)));
        etVoice[0] = act.findViewById(R.id.etSolfaS);
        etVoice[1] = act.findViewById(R.id.etSolfaA);
        etVoice[2] = act.findViewById(R.id.etSolfaT);
        etVoice[3] = act.findViewById(R.id.etSolfaB);
        btnOct[0] = act.findViewById(R.id.btnOctS);
        btnOct[1] = act.findViewById(R.id.btnOctA);
        btnOct[2] = act.findViewById(R.id.btnOctT);
        btnOct[3] = act.findViewById(R.id.btnOctB);

        refreshLicense();

        singLyrics = prefs.getBoolean("sing_lyrics", false);
        btnSingMode = act.findViewById(R.id.btnSingMode);
        btnSingMode.setOnClickListener(v -> {
            singLyrics = !singLyrics;
            prefs.edit().putBoolean("sing_lyrics", singLyrics).apply();
            refreshLabels();
            if (HumanVoice.available(act) && !voices.isEmpty()) prefetchVoices();   // syllabes déjà connues : rapide
        });

        tvTempo.setOnClickListener(v -> {
            final EditText in = new EditText(act);
            in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            in.setText(String.valueOf(bpm));
            in.setSelectAllOnFocus(true);
            new AlertDialog.Builder(act)
                    .setTitle("Tempo (" + MIN_BPM + " à " + MAX_BPM + " temps par minute)")
                    .setMessage("Tempo normal : 60 = 1 seconde par temps (une case entre deux « : »). 30 = 2 secondes par temps : plus le nombre est petit, plus c'est lent.")
                    .setView(in)
                    .setPositiveButton("OK", (d, w) -> {
                        try {
                            bpm = Math.max(MIN_BPM, Math.min(MAX_BPM, Integer.parseInt(in.getText().toString().trim())));
                            refreshLabels();
                        } catch (NumberFormatException ignored) { }
                    })
                    .setNegativeButton("Annuler", null)
                    .show();
        });
        VoiceRegle.load(act);
        notePct = Math.max(20, Math.min(500, prefs.getInt("note_pct", VoiceRegle.NOTE_PCT_DEFAULT)));
        VoiceSynth.noteFraction = notePct / 100f;
        kickPct = Math.max(0, Math.min(100, prefs.getInt("kick_pct", 70)));
        act.findViewById(R.id.btnKickMinus).setOnClickListener(v -> changeKick(-10));
        act.findViewById(R.id.btnKickPlus).setOnClickListener(v -> changeKick(10));
        act.findViewById(R.id.tvKick).setOnClickListener(v -> changeKick(0));   // toucher le texte : retour à 70 %
        holdSilent = prefs.getBoolean("hold_silent", true);
        VoiceSynth.holdSilent = holdSilent;
        act.findViewById(R.id.btnHoldMode).setOnClickListener(v -> {
            holdSilent = !holdSilent;
            VoiceSynth.holdSilent = holdSilent;
            prefs.edit().putBoolean("hold_silent", holdSilent).apply();
            refreshLabels();
        });
        act.findViewById(R.id.btnRegle).setOnClickListener(v -> VoiceRegle.show(act, notePct, (np, changed) -> {
            if (changed) {
                notePct = np;
                VoiceSynth.noteFraction = notePct / 100f;
                prefs.edit().putInt("note_pct", notePct).apply();
            }
            refreshLabels();
            setStatus("⚙️ Règle enregistrée : elle s'applique à la prochaine lecture.");
        }));
        act.findViewById(R.id.btnNoteMinus).setOnClickListener(v -> changeNotePct(-5));
        act.findViewById(R.id.btnNotePlus).setOnClickListener(v -> changeNotePct(5));
        act.findViewById(R.id.btnPickVoices).setOnClickListener(v -> pickVoices());
        act.findViewById(R.id.btnTestVoices).setOnClickListener(v -> testVoices());

        act.findViewById(R.id.btnPickImage).setOnClickListener(v -> picker.launch("image/*"));
        act.findViewById(R.id.btnSolfaManual).setOnClickListener(v -> {
            solfaMode = true;
            showMode();
            setStatus("Saisissez ou collez le solfège de chaque voix, ou touchez « Exemple », puis lisez une voix.");
        });
        btnSolfaAi.setOnClickListener(v -> runAi());
        act.findViewById(R.id.btnExample).setOnClickListener(v -> {
            String[] ex = SolfaParser.example();
            for (int i = 0; i < 4; i++) etVoice[i].setText(ex[i]);
            tonicPc = 0;
            refreshLabels();
            setStatus("Exemple chargé : touchez « Lire Soprano », « Lire Alto », « Lire Ténor » ou « Lire Basse ».");
        });
        btnTonic.setOnClickListener(v -> {
            tonicPc = (tonicPc + 1) % 12;
            refreshLabels();
        });
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            btnOct[i].setOnClickListener(v -> {
                octShift[idx] = octShift[idx] >= 1 ? -1 : octShift[idx] + 1;
                refreshLabels();
            });
        }
        act.findViewById(R.id.btnReadS).setOnClickListener(v -> readVoices(new int[]{0}));
        act.findViewById(R.id.btnReadA).setOnClickListener(v -> readVoices(new int[]{1}));
        act.findViewById(R.id.btnReadT).setOnClickListener(v -> readVoices(new int[]{2}));
        act.findViewById(R.id.btnReadB).setOnClickListener(v -> readVoices(new int[]{3}));
        act.findViewById(R.id.btnPlayAll).setOnClickListener(v -> readVoices(new int[]{0, 1, 2, 3}));
        act.findViewById(R.id.btnStopAudio).setOnClickListener(v -> { player.stop(); stopProgress(true); });
        act.findViewById(R.id.btnTempoMinus).setOnClickListener(v -> changeTempo(-5));
        act.findViewById(R.id.btnTempoPlus).setOnClickListener(v -> changeTempo(5));
        btnLayout.setOnClickListener(v -> cycleLayout());
        btnKey.setOnClickListener(v -> {
            keySig = ScoreModel.nextKey(keySig);
            if (analysis != null) rebuild();
            else refreshLabels();
        });
        act.findViewById(R.id.btnSolfakSave).setOnClickListener(v -> saveToSolfak());
        act.findViewById(R.id.btnSolfakFolder).setOnClickListener(v -> {
            pendingAfterFolder = null;
            treePicker.launch(null);
        });
        act.findViewById(R.id.btnSolfakRefresh).setOnClickListener(v -> refreshSolfak());
        buildVolumeRows();
        showMode();
        refreshLabels();
        refreshSolfak();
    }

    /** Le dossier SolfegeMaster est prêt (accès accordé) : recharge la liste des chants enregistrés. */
    public void refreshStorage() {
        refreshSolfak();
    }

    public void refreshLicense() {
        if (LicenseManager.isActive(act)) {
            tvLicence.setText("Licence activée ✅✅" + (HumanVoice.available(act)
                    ? "\n🎤 Voix humaine : activée (chante les notes ou les paroles, au choix)"
                    : "\n🎤 Voix humaine : pas de clé voix (voix synthétique)"));
            tvLicence.setTextColor(act.getResources().getColor(R.color.success_green));
        } else {
            tvLicence.setText("🔒 Licence IA non activée : importez clicence.kop dans ⚙️ Paramètres");
            tvLicence.setTextColor(act.getResources().getColor(R.color.text_dark));
        }
    }

    public void stop() { player.stop(); stopProgress(false); }

    public void release() {
        player.stop();
        ui.removeCallbacksAndMessages(null);
        exec.shutdownNow();
    }

    private void showMode() {
        layoutStaffControls.setVisibility(solfaMode ? View.GONE : View.VISIBLE);
        layoutSolfa.setVisibility(solfaMode ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------ import de l'image

    private void onImagePicked(Uri uri) {
        if (uri == null) return;
        player.stop();
        stopProgress(false);
        setStatus("Analyse de la partition en cours…");
        exec.submit(() -> {
            try {
                Bitmap bmp = decode(uri);
                int w = bmp.getWidth(), h = bmp.getHeight();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.JPEG, 88, bos);
                final byte[] jpeg = bos.toByteArray();
                int[] px = new int[w * h];
                bmp.getPixels(px, 0, w, 0, 0, w, h);
                bmp.recycle();
                int[] gray = new int[w * h];
                for (int i = 0; i < px.length; i++) {
                    int p = px[i];
                    int a = p >>> 24;
                    int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                    r = (r * a + 255 * (255 - a)) / 255;
                    g = (g * a + 255 * (255 - a)) / 255;
                    b = (b * a + 255 * (255 - a)) / 255;
                    gray[i] = (r * 299 + g * 587 + b * 114) / 1000;
                }
                px = null;
                ScoreOmr.Analysis an = ScoreOmr.analyze(gray, w, h);
                int heads = 0;
                for (ScoreOmr.Staff st : an.staves) heads += st.heads.size();
                final boolean hasStaff = !an.staves.isEmpty() && heads >= 2;
                double k = hasStaff ? 0.55 : 1.0;
                int[] light = new int[w * h];
                for (int i = 0; i < light.length; i++) {
                    int v = 255 - (int) ((255 - an.gray[i]) * k);
                    light[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
                }
                Bitmap base = Bitmap.createBitmap(light, w, h, Bitmap.Config.ARGB_8888);
                ui.post(() -> onAnalysed(an, base, jpeg, hasStaff));
            } catch (Throwable t) {
                ui.post(() -> setStatus("Impossible de lire cette image : " + t.getMessage()));
            }
        });
    }

    private Bitmap decode(Uri uri) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = act.getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / sample > MAX_SIDE * 1.5) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        Bitmap bmp;
        try (InputStream in = act.getContentResolver().openInputStream(uri)) {
            bmp = BitmapFactory.decodeStream(in, null, o2);
        }
        if (bmp == null) throw new IOException("format d'image non reconnu");
        int rot = 0;
        try (InputStream in = act.getContentResolver().openInputStream(uri)) {
            ExifInterface ex = new ExifInterface(in);
            int ori = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (ori == ExifInterface.ORIENTATION_ROTATE_90) rot = 90;
            else if (ori == ExifInterface.ORIENTATION_ROTATE_180) rot = 180;
            else if (ori == ExifInterface.ORIENTATION_ROTATE_270) rot = 270;
        } catch (Exception ignored) { }
        int longSide = Math.max(bmp.getWidth(), bmp.getHeight());
        float sc = 1f;
        if (longSide > MAX_SIDE) sc = MAX_SIDE / (float) longSide;
        else if (longSide < MIN_SIDE) sc = Math.min(3f, MIN_SIDE / (float) longSide);
        if (rot != 0 || sc != 1f) {
            Matrix m = new Matrix();
            if (rot != 0) m.postRotate(rot);
            if (sc != 1f) m.postScale(sc, sc);
            Bitmap t = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (t != bmp) bmp.recycle();
            bmp = t;
        }
        return bmp;
    }

    private void onAnalysed(ScoreOmr.Analysis an, Bitmap base, byte[] jpeg, boolean hasStaff) {
        analysis = an;
        lastJpeg = jpeg;
        baseBitmap = base;
        if (!hasStaff) {
            // pas de portée : solfège chiffré (d r m f s l t)
            aiStaff = false;
            solfaMode = true;
            showMode();
            ivPreview.setVisibility(View.VISIBLE);
            ivPreview.setImageBitmap(base);
            refreshLabels();
            if (LicenseManager.isActive(act)) {
                setStatus("Aucune portée : partition en solfège chiffré. Traitement en cours…");
                runAi();
            } else {
                setStatus("Aucune portée : partition en solfège chiffré. Activez votre licence IA dans ⚙️ Paramètres (fichier clicence.kop), ou saisissez le texte de chaque voix.");
            }
            return;
        }
        perSystem = ScoreOmr.guessPerSystem(an.staves.size());
        clefBase = ScoreModel.defaultClefs(an, perSystem);
        if (LicenseManager.isActive(act)) {
            // partition sur portées : l'IA lit les notes, les silences et les mesures, puis la partition est
            // convertie en solfège chiffré (comme « À l'école ») pour être jouée
            aiStaff = true;
            solfaMode = true;
            showMode();
            Bitmap orig = lastJpeg == null ? null : BitmapFactory.decodeByteArray(lastJpeg, 0, lastJpeg.length);
            ivPreview.setVisibility(View.VISIBLE);
            ivPreview.setImageBitmap(orig != null ? orig : base);
            refreshLabels();
            setStatus("Partition sur portées : lecture des notes, des silences et des mesures, puis conversion en solfège chiffré…");
            runAi();
            return;
        }
        aiStaff = false;
        solfaMode = false;
        showMode();
        rebuild();
    }

    // ------------------------------------------------------------ solfège chiffré : IA

    private void runAi() {
        if (lastJpeg == null) {
            setStatus("Importez d'abord une image, ou saisissez le texte de chaque voix.");
            return;
        }
        if (!LicenseManager.isActive(act)) {
            setStatus("Licence IA non activée : importez le fichier clicence.kop dans ⚙️ Paramètres.");
            return;
        }
        final String key = LicenseManager.key(act);
        final String model = LicenseManager.model(act);
        setStatus("⏳ Traitement en cours…");
        btnSolfaAi.setVisibility(View.GONE);
        aiProgress("⏳ Traitement en cours…", 0, 0);
        final byte[] jpeg = lastJpeg;
        exec.submit(() -> {
            try {
                SolfaAiReader.Result r = SolfaAiReader.read(key, model, jpeg, aiStaff);
                ui.post(() -> applyAi(r));
            } catch (Throwable t) {
                ui.post(() -> {
                    aiProgressHide();
                    if (aiStaff && analysis != null && !analysis.staves.isEmpty()) {
                        // l'IA n'a pas répondu : lecture locale de la portée (sans silences ni mesures)
                        aiStaff = false;
                        solfaMode = false;
                        showMode();
                        rebuild();
                        setStatus("L'IA n'a pas pu lire la portée (" + t.getMessage() + "). Lecture locale utilisée, sans silences ni mesures.");
                        return;
                    }
                    btnSolfaAi.setVisibility(View.VISIBLE);   // permet de relancer après une erreur
                    setStatus("L'IA n'a pas pu lire l'image : " + t.getMessage()
                            + ". Touchez « Relancer la lecture », ou saisissez / corrigez le texte à la main.");
                });
            }
        });
    }

    private void applyAi(SolfaAiReader.Result r) {
        aiProgressHide();
        for (int i = 0; i < 4; i++) etVoice[i].setText(r.voices[i]);
        etLyrics.setText(r.lyrics);
        final boolean lyricsFound = r.lyrics != null && !r.lyrics.trim().isEmpty();
        if (lyricsFound) {   // des paroles ont été lues : la voix les chante (on peut revenir aux notes avec le bouton)
            singLyrics = true;
            prefs.edit().putBoolean("sing_lyrics", true).apply();
        }
        int pc = SolfaParser.tonicFromName(r.tonic);
        if (pc >= 0) tonicPc = pc;
        if (r.tempo > 0) bpm = Math.max(MIN_BPM, Math.min(MAX_BPM, r.tempo));   // tempo écrit sur la partition
        refreshLabels();
        voices = buildSolfa();
        int total = 0;
        for (ScoreModel.Voice v : voices) total += v.notes.size();
        setStatus((aiStaff ? "Partition sur portées convertie en solfège chiffré. " : "") + "Lecture terminée : tonalité "
                + SolfaParser.TONIC_NAMES[tonicPc] + (r.meter.isEmpty() ? "" : ", mesure " + r.meter)
                + (r.tempo > 0 ? ", tempo " + bpm : "") + ", " + total
                + " notes." + (lyricsFound ? " Paroles trouvées : la voix les chantera sur la mélodie (bouton « Chanter » pour revenir aux notes)." : "")
                + " L'IA peut se tromper sur l'écriture manuscrite : vérifiez le texte de chaque voix, corrigez-le si besoin, puis touchez « Lire Soprano », « Lire Alto », « Lire Ténor » ou « Lire Basse ».");
        if (HumanVoice.available(act)) prefetchVoices();
    }

    /** Barre de progression de la lecture automatique : total <= 0 = durée inconnue (barre qui défile). */
    private void aiProgress(String text, int done, int total) {
        layoutAiProgress.setVisibility(View.VISIBLE);
        tvAiProgress.setText(text);
        if (total <= 0) {
            progressAi.setIndeterminate(true);
        } else {
            progressAi.setIndeterminate(false);
            progressAi.setMax(total);
            progressAi.setProgress(Math.min(done, total));
        }
    }

    private void aiProgressHide() {
        layoutAiProgress.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------ choix des voix (liste de l'API)

    /** Fait dire « do ré mi fa sol la si » par les deux voix choisies, sans transformation. */
    private void testVoices() {
        if (!HumanVoice.available(act)) {
            setStatus("🎤 Importez d'abord une licence avec clé voix dans ⚙️ Paramètres.");
            return;
        }
        player.stop();
        stopProgress(false);
        setStatus("⏳ Test des voix : do ré mi fa sol la si…");
        exec.submit(() -> {
            try {
                final short[] pcm = HumanVoice.testClip(act);
                ui.post(() -> {
                    if (!player.play(pcm, VoiceSynth.SR)) {
                        setStatus("Impossible d'ouvrir la sortie audio du téléphone (volume média coupé ?).");
                    } else {
                        setStatus("🔊 Test : voix féminine puis voix masculine, telles que Speechify les dit. "
                                + "Si elles prononcent mal « do ré mi… », changez-les avec « Choisir les voix » (prenez des voix fr).");
                    }
                });
            } catch (Throwable t) {
                ui.post(() -> setStatus("Test impossible : " + t.getMessage()));
            }
        });
    }

    private void pickVoices() {
        if (!HumanVoice.available(act)) {
            setStatus("🎤 Importez d'abord une licence avec clé voix dans ⚙️ Paramètres.");
            return;
        }
        setStatus("⏳ Chargement de la liste des voix…");
        exec.submit(() -> {
            try {
                final List<SpeechifyClient.Voice> all = SpeechifyClient.voices(LicenseManager.voiceKey(act));
                ui.post(() -> {
                    if (all.isEmpty()) { setStatus("Aucune voix disponible avec cette clé."); return; }
                    setStatus("🎤 Choisissez la voix féminine (soprano, alto), puis la masculine (ténor, basse).");
                    chooseVoice(all, true);
                });
            } catch (Throwable t) {
                ui.post(() -> setStatus("Liste des voix indisponible : " + t.getMessage()));
            }
        });
    }

    private void chooseVoice(final List<SpeechifyClient.Voice> all, final boolean female) {
        final List<SpeechifyClient.Voice> l = new ArrayList<>();
        for (SpeechifyClient.Voice v : all) if (female ? v.female() : v.male()) l.add(v);
        if (l.isEmpty()) l.addAll(all);
        java.util.Collections.sort(l, (a, b) -> {
            int fa = a.locale.toLowerCase().startsWith("fr") ? 0 : 1;
            int fb = b.locale.toLowerCase().startsWith("fr") ? 0 : 1;
            return fa != fb ? fa - fb : a.name.compareToIgnoreCase(b.name);
        });
        final String[] labels = new String[l.size()];
        for (int i = 0; i < labels.length; i++) {
            SpeechifyClient.Voice v = l.get(i);
            labels[i] = v.name + "  (" + (v.gender.isEmpty() ? "?" : v.gender) + ", " + (v.locale.isEmpty() ? "?" : v.locale) + ")";
        }
        new AlertDialog.Builder(act)
                .setTitle(female ? "👩 Voix féminine (soprano, alto)" : "👨 Voix masculine (ténor, basse)")
                .setItems(labels, (d, i) -> {
                    SpeechifyClient.Voice v = l.get(i);
                    String fId = female ? v.id : LicenseManager.voiceFemale(act);
                    String mId = female ? LicenseManager.voiceMale(act) : v.id;
                    LicenseManager.setVoiceIds(act, fId, mId);
                    AppFolder.syncLicence(act);   // garde les voix choisies dans la licence sauvegardée
                    if (female) {
                        chooseVoice(all, false);
                    } else {
                        setStatus("🎤 Voix enregistrées. Elles seront utilisées à la prochaine lecture.");
                        if (!voices.isEmpty()) prefetchVoices();
                    }
                })
                .setNegativeButton(female ? "Annuler" : "Garder l'actuelle", (d, w) -> {
                    if (female) chooseVoice(all, false);
                })
                .show();
    }

    /** Paroles à chanter : vides en mode « notes », pour que la voix dise do ré mi fa sol la si. */
    private String lyricsText() {
        return solfaMode && singLyrics ? etLyrics.getText().toString() : "";
    }

    /** Une fois la partition lue par l'IA : envoi des syllabes à la voix humaine, pour que la lecture soit prête. */
    private void prefetchVoices() {
        final List<ScoreModel.Voice> snap = new ArrayList<>(voices);
        final String lyrics = lyricsText();
        exec.submit(() -> {
            try {
                HumanVoice.prefetch(act, snap, lyrics, (d, t, w) -> ui.post(() -> {
                    String s = "⏳ Traitement en cours… " + (t > 0 ? Math.round(100f * d / t) : 0) + " %";
                    setStatus(s);
                    aiProgress(s, d, t);
                }));
                ui.post(this::aiProgressHide);
                ui.post(() -> setStatus("🎤 Voix humaine prête. Vérifiez le texte de chaque voix et les paroles, puis touchez « Lire Soprano », « Lire Alto », « Lire Ténor », « Lire Basse » ou « Lire les 4 voix »."));
            } catch (Throwable t) {
                ui.post(() -> {
                    aiProgressHide();
                    setStatus("Voix humaine indisponible (" + t.getMessage() + "). La voix synthétique sera utilisée.");
                });
            }
        });
    }

    private List<ScoreModel.Voice> buildSolfa() {
        String[] t = new String[4];
        for (int i = 0; i < 4; i++) t[i] = etVoice[i].getText().toString();
        return SolfaParser.build(t, tonicPc, octShift);
    }

    // ------------------------------------------------------------ partition avec portée

    private List<Integer> validLayouts() {
        List<Integer> out = new ArrayList<>();
        int n = analysis == null ? 0 : analysis.staves.size();
        for (int opt : new int[]{4, 2, 3, 1}) if (n > 0 && n % opt == 0) out.add(opt);
        if (out.isEmpty()) out.add(1);
        return out;
    }

    private void cycleLayout() {
        if (analysis == null || analysis.staves.isEmpty()) return;
        List<Integer> opts = validLayouts();
        int i = opts.indexOf(perSystem);
        perSystem = opts.get((i + 1) % opts.size());
        clefBase = ScoreModel.defaultClefs(analysis, perSystem);
        rebuild();
    }

    private static String layoutLabel(int per) {
        switch (per) {
            case 4: return "4 portées : Soprano · Alto · Ténor · Basse";
            case 3: return "3 portées : Soprano · Alto · Basse";
            case 2: return "2 portées : Soprano+Alto / Ténor+Basse";
            default: return "1 portée : une seule voix (Soprano)";
        }
    }

    private void rebuild() {
        voices = ScoreModel.build(analysis, perSystem, clefBase, keySig);
        refreshLabels();
        refreshVoiceRows();
        refreshOverlay();
        int total = 0;
        for (ScoreModel.Voice v : voices) total += v.notes.size();
        int systems = analysis.staves.size() / Math.max(1, perSystem);
        String tilt = analysis.skewDeg != 0 ? String.format(" (image redressée de %.1f°)", -analysis.skewDeg) : "";
        setStatus(analysis.staves.size() + " portées détectées" + tilt + ", " + systems + " système(s), "
                + total + " notes lues. Vérifiez les cercles colorés sur l'image, corrigez la clé ou l'armure si besoin, puis touchez « Lire Soprano », « Lire Alto », « Lire Ténor » ou « Lire Basse ».");
    }

    // ------------------------------------------------------------ réglages et affichage

    /**
     * Gain de la grosse caisse : courbe en carré, pour que chaque pas du réglage s'entende
     * (100 % = fort, 50 % = environ 12 dB de moins, 20 % = très discret, 0 = coupée).
     */
    private float kickGain() {
        float p = kickPct / 100f;
        return 0.7f * p * p;
    }

    private void changeKick(int delta) {
        kickPct = delta == 0 ? 70 : Math.max(0, Math.min(100, kickPct + delta));
        prefs.edit().putInt("kick_pct", kickPct).apply();
        refreshLabels();
        setStatus("🥁 Grosse caisse : " + (kickPct == 0 ? "coupée" : kickPct + " %") + " (à la prochaine lecture).");
    }

    private void changeNotePct(int delta) {
        // pas de 5 jusqu'à 100 %, puis de 20 (120, 140… jusqu'à 500 %)
        int step = delta > 0 ? (notePct >= 100 ? 20 : 5) : (notePct > 100 ? 20 : 5);
        notePct = Math.max(20, Math.min(500, notePct + (delta > 0 ? step : -step)));
        VoiceSynth.noteFraction = notePct / 100f;
        prefs.edit().putInt("note_pct", notePct).apply();
        refreshLabels();
    }

    private void changeTempo(int delta) {
        bpm = Math.max(MIN_BPM, Math.min(MAX_BPM, bpm + delta));
        refreshLabels();
    }

    private void refreshLabels() {
        btnLayout.setText("Mise en page : " + layoutLabel(perSystem));
        btnKey.setText("Armure : " + ScoreModel.keyName(keySig));
        btnTonic.setText("Do = " + SolfaParser.TONIC_NAMES[tonicPc]);
        TextView tvKick = act.findViewById(R.id.tvKick);
        if (tvKick != null) tvKick.setText(kickPct == 0 ? "🥁 Grosse caisse : coupée" : "🥁 Grosse caisse : " + kickPct + " %");
        TextView btnHold = act.findViewById(R.id.btnHoldMode);
        if (btnHold != null) btnHold.setText(holdSilent
                ? "🤫 Sur les tirets « - » : la voix se tait (touchez pour tenir le son)"
                : "🎵 Sur les tirets « - » : la voix tient le son (touchez pour se taire)");
        TextView tvNoteLen = act.findViewById(R.id.tvNoteLen);
        if (tvNoteLen != null) tvNoteLen.setText("Note simple : " + notePct + " % du temps");
        if (btnSingMode != null) btnSingMode.setText(singLyrics
                ? "📝 Chanter : les paroles (touchez pour chanter les notes)"
                : "🎵 Chanter : les notes do ré mi… (touchez pour chanter les paroles)");
        tvTempo.setText("Tempo : " + bpm + " temps/min\n1 temps = " + String.format(Locale.FRANCE, "%.1f", 60.0 / bpm) + " s");
        for (int i = 0; i < 4; i++) {
            int o = octShift[i];
            btnOct[i].setText(VOICE_KEYS[i] + " : octave " + (o > 0 ? "+" + o : String.valueOf(o)));
        }
    }

    private int dp(int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }

    private TextView makeButton(String text) {
        TextView t = new TextView(act);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(13);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setTextColor(act.getResources().getColor(R.color.text_dark));
        t.setBackgroundResource(R.drawable.btn_soft);
        t.setClickable(true);
        t.setFocusable(true);
        t.setPadding(dp(10), 0, dp(10), 0);
        return t;
    }

    private void refreshVoiceRows() {
        voicesContainer.removeAllViews();
        for (int v = 0; v < 4; v++) {
            ScoreModel.Voice voice = voices.size() > v ? voices.get(v) : null;
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rp.topMargin = dp(8);
            row.setLayoutParams(rp);

            boolean present = voice != null && voice.present;
            TextView name = new TextView(act);
            String icon = ScoreModel.VOICE_FEMALE[v] ? "👩 " : "👨 ";
            String text = icon + ScoreModel.VOICE_NAMES[v] + (present ? "\n" + voice.notes.size() + " notes" : "\nabsente");
            name.setText(text);
            name.setTextSize(13);
            name.setTextColor(present ? VOICE_COLORS[v] : 0xFF8A7A4A);
            name.setTypeface(null, android.graphics.Typeface.BOLD);
            row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            if (present) {
                final int idx = v;
                int slot = ScoreModel.slotOfVoice(perSystem, v);
                int ci = ScoreModel.clefIndex(clefBase[Math.max(0, Math.min(slot, clefBase.length - 1))]);
                TextView clef = makeButton("Clé : " + ScoreModel.CLEF_NAMES[ci]);
                clef.setOnClickListener(x -> {
                    int s2 = ScoreModel.slotOfVoice(perSystem, idx);
                    int cur = ScoreModel.clefIndex(clefBase[s2]);
                    clefBase[s2] = ScoreModel.CLEF_BASES[(cur + 1) % ScoreModel.CLEF_BASES.length];
                    rebuild();
                });
                row.addView(clef, new LinearLayout.LayoutParams(0, dp(42), 1.2f));
            }
            voicesContainer.addView(row);
        }
    }

    private void refreshOverlay() {
        if (baseBitmap == null || analysis == null) return;
        Bitmap copy = baseBitmap.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(copy);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        int systems = analysis.staves.size() / Math.max(1, perSystem);
        for (int i = 0; i < systems * perSystem; i++) {
            ScoreOmr.Staff st = analysis.staves.get(i);
            int slot = i % perSystem;
            int voice = perSystem == 4 ? slot : perSystem == 3 ? (slot == 2 ? 3 : slot) : perSystem == 2 ? slot * 2 : 0;
            p.setColor(VOICE_COLORS[voice]);
            p.setStrokeWidth((float) Math.max(2.5, st.space * 0.18));
            for (ScoreOmr.Head h : st.heads) c.drawCircle(h.x, h.y, (float) (st.space * 0.85), p);
        }
        ivPreview.setVisibility(View.VISIBLE);
        ivPreview.setImageBitmap(copy);
        overlayBitmap = copy;
    }

    private void setStatus(String s) {
        tvStatus.setText(s);
    }

    // ------------------------------------------------------------ audio

    /** Boutons « Lire Soprano / Alto / Ténor / Basse » et « Lire les 4 voix ». */
    private void readVoices(int[] which) {
        if (solfaMode) voices = buildSolfa();
        List<Integer> ok = new ArrayList<>();
        for (int v : which) {
            if (v < voices.size() && voices.get(v).present) ok.add(v);
        }
        if (ok.isEmpty()) {
            if (voices.isEmpty() || (!solfaMode && analysis == null)) {
                setStatus("Importez d'abord une partition (ou saisissez le solfège chiffré).");
            } else if (which.length == 1) {
                setStatus("La voix " + ScoreModel.VOICE_NAMES[which[0]] + " ne contient aucune note : vérifiez sa ligne.");
            } else {
                setStatus("Aucune note à jouer.");
            }
            return;
        }
        int[] a = new int[ok.size()];
        for (int i = 0; i < a.length; i++) a[i] = ok.get(i);
        playVoices(a);
    }

    private void playVoices(int[] which) {
        player.stop();
        stopProgress(false);
        final double beatSec = 60.0 / bpm;
        final List<ScoreModel.Voice> snap = new ArrayList<>(voices);
        final String lyrics = lyricsText();
        final boolean wantHuman = HumanVoice.available(act);
        setStatus(wantHuman ? "🎤 Voix humaine : préparation du chant…" : "Synthèse des voix…");
        exec.submit(() -> {
            try {
                double total = 0;
                for (int v : which) total = Math.max(total, snap.get(v).lengthBeats());
                final Rendered r = render(snap, which, lyrics, beatSec, total, wantHuman);
                List<Float> gains = new ArrayList<>();
                for (int v : which) gains.add(gain(v));
                VoiceRegle.shiftVoices(r.bufs);   // Règle : décalage voix / instrument
                if (VoiceRegle.pianoVol > 0) {   // piano de timbres : joue la même mélodie que chaque voix
                    for (int v : which) {
                        r.bufs.add(VoiceRegle.shiftKick(PianoSynth.renderVoice(snap.get(v).notes, beatSec, total, VoiceRegle.timbre)));
                        gains.add(pianoGain());
                    }
                }
                if (kickPct > 0) {   // battement de grosse caisse à chaque temps, au tempo choisi
                    r.bufs.add(VoiceRegle.shiftKick(VoiceSynth.kick(beatSec, total)));
                    gains.add(kickGain());
                }
                final String humanErr = r.humanErr;
                final boolean human = r.human;
                short[] pcm = VoiceSynth.mixToPcm(r.bufs, gains, level(which), human ? 0f : 0.22f);
                final String note = humanErr == null ? ""
                        : "\n(Voix humaine indisponible : " + humanErr + ". Voix synthétique utilisée.)";
                final String kind = human ? " — voix humaine" : "";
                final String msg;
                if (which.length == 1) {
                    ScoreModel.Voice vv = snap.get(which[0]);
                    msg = "Lecture : " + vv.name + (vv.female ? " (voix féminine" : " (voix masculine") + (human ? ", humaine)" : ")") + note;
                } else {
                    msg = "Lecture des " + which.length + " voix ensemble" + kind + note;
                }
                ui.post(() -> {
                    if (!player.play(pcm, VoiceSynth.SR)) {
                        setStatus("Impossible d'ouvrir la sortie audio du téléphone (volume média coupé ?). Réessayez.");
                        return;
                    }
                    setStatus(msg);
                    startProgress(pcm.length / (double) VoiceSynth.SR, snap, which, beatSec);
                });
            } catch (Throwable t) {
                ui.post(() -> setStatus("Erreur de synthèse : " + t.getMessage()));
            }
        });
    }
    // ------------------------------------------------------------ volume de chaque voix

    /** Gain d'une voix : équilibre de base × volume choisi. */
    /** Gain du piano (réglage « Volume du piano » de Règle, 80 % par défaut comme timbres). */
    private float pianoGain() {
        return 0.6f * VoiceRegle.pianoVol / 100f;
    }

    private float gain(int v) {
        return VOICE_GAIN[v] * volPct[v] / 100f * VoiceRegle.voiceVol / 100f;   // Règle : volume de la voix
    }

    /** Niveau général : celui de la voix la plus forte jouée (plafonné pour éviter la saturation). */
    private float level(int[] which) {
        int max = 0;
        for (int v : which) max = Math.max(max, volPct[v]);
        return Math.max(0.05f, Math.min(1.15f, max / 100f));
    }

    private void saveVolumes() {
        SharedPreferences.Editor ed = prefs.edit();
        for (int i = 0; i < 4; i++) ed.putInt("vol_" + i, volPct[i]);
        ed.apply();
    }

    private void refreshVolumes() {
        for (int i = 0; i < 4; i++) if (tvVol[i] != null) tvVol[i].setText(volPct[i] + " %");
    }

    private void changeVolume(int idx, int delta) {
        volPct[idx] = Math.max(0, Math.min(200, delta == 0 ? 100 : volPct[idx] + delta));
        saveVolumes();
        refreshVolumes();
        setStatus("Volume " + ScoreModel.VOICE_NAMES[idx] + " : " + volPct[idx] + " % (à la prochaine lecture).");
    }

    private TextView volButton(String label) {
        TextView b = new TextView(act);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(20);
        b.setTextColor(act.getResources().getColor(R.color.text_dark));
        b.setBackgroundResource(R.drawable.btn_soft);
        b.setClickable(true);
        b.setFocusable(true);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(52), dp(42)));
        return b;
    }

    private void buildVolumeRows() {
        volumeContainer.removeAllViews();
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = new TextView(act);
            name.setText(ScoreModel.VOICE_NAMES[i]);
            name.setTextColor(VOICE_COLORS[i]);
            name.setTextSize(14);
            name.setTypeface(name.getTypeface(), android.graphics.Typeface.BOLD);
            row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView minus = volButton("−");
            minus.setOnClickListener(v -> changeVolume(idx, -10));
            TextView plus = volButton("+");
            plus.setOnClickListener(v -> changeVolume(idx, 10));
            TextView val = new TextView(act);
            val.setGravity(Gravity.CENTER);
            val.setTextSize(14);
            val.setTextColor(act.getResources().getColor(R.color.text_dark));
            val.setOnClickListener(v -> changeVolume(idx, 0));
            tvVol[i] = val;
            row.addView(minus);
            row.addView(val, new LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT));
            row.addView(plus);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            volumeContainer.addView(row, lp);
        }
        refreshVolumes();
    }

    private static final class Rendered {
        final List<float[]> bufs = new ArrayList<>();
        boolean human;
        String humanErr;
    }

    /** Chante les voix demandées : voix humaine si possible, sinon voix synthétique. Hors thread principal. */
    private Rendered render(List<ScoreModel.Voice> snap, int[] which, String lyrics, double beatSec,
                            double total, boolean wantHuman) {
        Rendered r = new Rendered();
        if (wantHuman) {
            try {
                for (int v : which) r.bufs.add(HumanVoice.renderVoice(act, snap.get(v), lyrics, beatSec, total, null));
                r.human = true;
                return r;
            } catch (Throwable t) {
                r.bufs.clear();
                r.humanErr = String.valueOf(t.getMessage());
            }
        }
        for (int v : which) {
            ScoreModel.Voice voice = snap.get(v);
            r.bufs.add(VoiceSynth.renderVoice(voice.notes, voice.female, beatSec, total));
        }
        return r;
    }

    // ------------------------------------------------------------ dossier « solfak » (chants enregistrés, hors ligne)

    private void onTreePicked(Uri uri) {
        Runnable next = pendingAfterFolder;
        pendingAfterFolder = null;
        if (uri == null) return;
        SolfakStore.setTree(act, uri);
        refreshSolfak();
        if (next != null) next.run();
    }

    /** Relit le dossier solfak et met à jour le panneau. */
    private void refreshSolfak() {
        if (!SolfakStore.hasFolder(act)) {
            solfakList.removeAllViews();
            tvSolfakInfo.setText("Aucun dossier choisi. Touchez « Dossier » (ou « Sauver ») et choisissez un emplacement, par exemple Documents : l'application y crée le dossier « solfak ».");
            return;
        }
        tvSolfakInfo.setText("Lecture du dossier solfak…");
        exec.submit(() -> {
            try {
                final List<SolfakStore.Entry> l = SolfakStore.list(act);
                ui.post(() -> showSolfak(l));
            } catch (Throwable t) {
                ui.post(() -> tvSolfakInfo.setText("Dossier solfak illisible : " + t.getMessage()
                        + ". Touchez « Dossier » pour le choisir de nouveau."));
            }
        });
    }

    private void showSolfak(List<SolfakStore.Entry> l) {
        solfakList.removeAllViews();
        tvSolfakInfo.setText(l.isEmpty()
                ? "Le dossier solfak est vide. Touchez « Sauver ce chant dans solfak » pour y enregistrer le chant en cours."
                : l.size() + " chant(s) enregistré(s). Touchez un chant pour le jouer (sans connexion), l'ouvrir ou le supprimer.");
        DateFormat df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        for (final SolfakStore.Entry e : l) {
            TextView t = new TextView(act);
            String detail = (e.modified > 0 ? df.format(new Date(e.modified)) : "")
                    + (e.size > 0 ? " · " + String.format(Locale.getDefault(), "%.1f Mo", e.size / 1048576.0) : "");
            t.setText("🎵 " + e.name + (detail.isEmpty() ? "" : "\n" + detail));
            t.setTextColor(act.getResources().getColor(R.color.text_dark));
            t.setTextSize(14);
            t.setPadding(dp(12), dp(10), dp(12), dp(10));
            t.setBackgroundResource(R.drawable.btn_soft);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            t.setLayoutParams(lp);
            t.setOnClickListener(v -> songMenu(e));
            solfakList.addView(t);
        }
    }

    private void songMenu(final SolfakStore.Entry e) {
        String[] items = {"▶ Jouer les 4 voix", "▶ Soprano seul", "▶ Alto seul", "▶ Ténor seul", "▶ Basse seule",
                "✏️ Ouvrir dans l'éditeur", "🗑 Supprimer"};
        new AlertDialog.Builder(act).setTitle(e.name).setItems(items, (d, i) -> {
            if (i == 0) playSaved(e, new int[]{0, 1, 2, 3});
            else if (i <= 4) playSaved(e, new int[]{i - 1});
            else if (i == 5) openSaved(e);
            else confirmDelete(e);
        }).show();
    }

    private void confirmDelete(final SolfakStore.Entry e) {
        new AlertDialog.Builder(act).setTitle("Supprimer ce chant ?")
                .setMessage("« " + e.name + " » sera effacé du dossier solfak.")
                .setPositiveButton("Supprimer", (d, w) -> exec.submit(() -> {
                    final boolean ok = SolfakStore.delete(act, e.uri);
                    ui.post(() -> {
                        setStatus(ok ? "🗑 « " + e.name + " » supprimé." : "Impossible de supprimer « " + e.name + " ».");
                        refreshSolfak();
                    });
                }))
                .setNegativeButton("Annuler", null).show();
    }

    /** Joue le fichier enregistré : aucune connexion, aucun appel à la voix ni à l'IA. */
    private void playSaved(final SolfakStore.Entry e, final int[] which) {
        player.stop();
        stopProgress(false);
        setStatus("Lecture de « " + e.name + " » (enregistré, sans connexion)…");
        exec.submit(() -> {
            try {
                SolfakStore.Song s = SolfakStore.read(act, e.uri);
                List<float[]> bufs = new ArrayList<>();
                List<Float> gains = new ArrayList<>();
                List<Integer> usedList = new ArrayList<>();
                for (int v : which) {
                    if (s.voices[v] == null) continue;
                    bufs.add(s.voices[v]);
                    gains.add(gain(v));
                    usedList.add(v);
                }
                int[] used = new int[usedList.size()];
                for (int i = 0; i < used.length; i++) used[i] = usedList.get(i);
                if (bufs.isEmpty()) {
                    ui.post(() -> setStatus("Cette voix n'est pas dans le chant enregistré."));
                    return;
                }
                final double beatSec = 60.0 / Math.max(MIN_BPM, s.meta.optInt("bpm", 90));
                int len = 0;
                for (float[] b : bufs) len = Math.max(len, b.length);
                VoiceRegle.shiftVoices(bufs);   // Règle : décalage voix / instrument
                if (kickPct > 0) {
                    double totalBeats = Math.max(1.0, (len / (double) VoiceSynth.SR - 1.2) / beatSec);
                    bufs.add(VoiceRegle.shiftKick(VoiceSynth.kick(beatSec, totalBeats)));
                    gains.add(kickGain());
                }
                final short[] pcm = VoiceSynth.mixToPcm(bufs, gains, level(used), s.meta.optBoolean("voix_humaine", false) ? 0f : 0.22f);
                ui.post(() -> {
                    if (!player.play(pcm, VoiceSynth.SR)) {
                        setStatus("Impossible d'ouvrir la sortie audio du téléphone (volume média coupé ?). Réessayez.");
                        return;
                    }
                    setStatus("▶ « " + e.name + " » — lu depuis le dossier solfak, sans connexion.");
                    startProgress(pcm.length / (double) VoiceSynth.SR, null, which, beatSec);
                });
            } catch (Throwable t) {
                ui.post(() -> setStatus("Lecture impossible : " + t.getMessage()));
            }
        });
    }

    /** Recharge le texte des voix, les paroles, la tonalité et le tempo du chant dans l'éditeur. */
    private void openSaved(final SolfakStore.Entry e) {
        exec.submit(() -> {
            try {
                final SolfakStore.Song s = SolfakStore.read(act, e.uri);
                ui.post(() -> {
                    JSONObject m = s.meta;
                    if (!"solfa".equals(m.optString("mode"))) {
                        setStatus("« " + e.name + " » vient d'une partition avec portée : seul le son est enregistré. Touchez-le puis « Jouer les 4 voix ».");
                        return;
                    }
                    player.stop();
                    stopProgress(false);
                    solfaMode = true;
                    showMode();
                    JSONArray vx = m.optJSONArray("voix");
                    JSONArray oc = m.optJSONArray("octaves");
                    for (int i = 0; i < 4; i++) {
                        etVoice[i].setText(vx == null ? "" : vx.optString(i, ""));
                        octShift[i] = oc == null ? 0 : Math.max(-1, Math.min(1, oc.optInt(i, 0)));
                    }
                    etLyrics.setText(m.optString("paroles", ""));
                    JSONArray vo = m.optJSONArray("volumes");
                    if (vo != null) {
                        for (int i = 0; i < 4; i++) volPct[i] = Math.max(0, Math.min(200, vo.optInt(i, 100)));
                        saveVolumes();
                        refreshVolumes();
                    }
                    tonicPc = Math.max(0, Math.min(11, m.optInt("tonique", 0)));
                    bpm = Math.max(MIN_BPM, Math.min(MAX_BPM, m.optInt("bpm", 90)));
                    refreshLabels();
                    voices = buildSolfa();
                    setStatus("✏️ « " + e.name + " » ouvert : vous pouvez modifier le texte, les paroles, la tonalité ou le tempo, puis relire ou sauver de nouveau.");
                });
            } catch (Throwable t) {
                ui.post(() -> setStatus("Ouverture impossible : " + t.getMessage()));
            }
        });
    }

    private void saveToSolfak() {
        if (solfaMode) voices = buildSolfa();
        boolean any = false;
        for (ScoreModel.Voice v : voices) if (v != null && v.present && !v.notes.isEmpty()) any = true;
        if (!any) {
            setStatus("Rien à sauver : importez ou saisissez d'abord une partition.");
            return;
        }
        if (!SolfakStore.hasFolder(act)) {
            pendingAfterFolder = this::askSongName;
            setStatus("Choisissez l'endroit où créer le dossier « solfak » (par exemple Documents).");
            treePicker.launch(null);
            return;
        }
        askSongName();
    }

    private String defaultSongName() {
        return "Chant " + new SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.getDefault()).format(new Date());
    }

    private void askSongName() {
        final EditText et = new EditText(act);
        et.setSingleLine(true);
        et.setText(defaultSongName());
        et.selectAll();
        new AlertDialog.Builder(act).setTitle("Nom du chant").setView(et)
                .setPositiveButton("Sauver", (d, w) -> doSave(et.getText().toString()))
                .setNegativeButton("Annuler", null).show();
    }

    /** Chante les voix (voix humaine si disponible), puis enregistre meta.json + une piste WAV par voix. */
    private void doSave(String name) {
        final String title = name.trim().isEmpty() ? defaultSongName() : name.trim();
        final double beatSec = 60.0 / bpm;
        final List<ScoreModel.Voice> snap = new ArrayList<>(voices);
        final String lyrics = lyricsText();
        final boolean solfa = solfaMode;
        final String[] txt = new String[4];
        for (int i = 0; i < 4; i++) txt[i] = solfa ? etVoice[i].getText().toString() : "";
        final int[] oct = octShift.clone();
        final int[] vol = volPct.clone();
        final int tonic = tonicPc, tempo = bpm;
        final boolean wantHuman = HumanVoice.available(act);
        setStatus(wantHuman ? "💾 Voix humaine : préparation du chant à enregistrer…" : "💾 Préparation du chant à enregistrer…");
        exec.submit(() -> {
            try {
                List<Integer> present = new ArrayList<>();
                double total = 0;
                for (int v = 0; v < 4 && v < snap.size(); v++) {
                    if (snap.get(v) != null && snap.get(v).present && !snap.get(v).notes.isEmpty()) {
                        present.add(v);
                        total = Math.max(total, snap.get(v).lengthBeats());
                    }
                }
                int[] which = new int[present.size()];
                for (int i = 0; i < which.length; i++) which[i] = present.get(i);
                Rendered r = render(snap, which, lyrics, beatSec, total, wantHuman);

                JSONObject audio = new JSONObject();
                for (int i = 0; i < which.length; i++) audio.put(VOICE_KEYS[which[i]], SolfakStore.peak(r.bufs.get(i)));
                JSONObject meta = new JSONObject()
                        .put("format", 1)
                        .put("titre", title)
                        .put("date", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(new Date()))
                        .put("mode", solfa ? "solfa" : "portee")
                        .put("bpm", tempo)
                        .put("tonique", tonic)
                        .put("voix", new JSONArray(java.util.Arrays.asList(txt)))
                        .put("octaves", new JSONArray().put(oct[0]).put(oct[1]).put(oct[2]).put(oct[3]))
                        .put("paroles", etLyrics.getText().toString())
                        .put("volumes", new JSONArray().put(vol[0]).put(vol[1]).put(vol[2]).put(vol[3]))
                        .put("voix_humaine", r.human)
                        .put("audio", audio);
                OutputStream os = SolfakStore.openWrite(act, title);
                try (ZipOutputStream zo = new ZipOutputStream(new BufferedOutputStream(os))) {
                    zo.putNextEntry(new ZipEntry("meta.json"));
                    zo.write(meta.toString(1).getBytes("UTF-8"));
                    zo.closeEntry();
                    for (int i = 0; i < which.length; i++) {
                        zo.putNextEntry(new ZipEntry(VOICE_KEYS[which[i]] + ".wav"));
                        zo.write(SolfakStore.wav(r.bufs.get(i), audio.getDouble(VOICE_KEYS[which[i]])));
                        zo.closeEntry();
                    }
                }
                final String note = r.humanErr == null ? "" : "\n(Voix humaine indisponible : " + r.humanErr + ". Voix synthétique enregistrée.)";
                ui.post(() -> {
                    setStatus("✅ « " + title + " » enregistré dans le dossier solfak : il se joue sans connexion." + note);
                    refreshSolfak();
                });
            } catch (Throwable t) {
                ui.post(() -> setStatus("Enregistrement impossible : " + t.getMessage()));
            }
        });
    }

    // ------------------------------------------------------------ progression de la lecture

    private Runnable ticker;
    private double progTotal;
    private List<ScoreModel.Voice> progVoices;
    private int[] progWhich;
    private double progBeatSec;
    private int progSignature = -1;

    private static String mmss(double sec) {
        int s = (int) Math.max(0, Math.round(sec));
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }

    private void startProgress(double totalSec, List<ScoreModel.Voice> snap, int[] which, double beatSec) {
        stopProgress(false);
        progTotal = Math.max(0.1, totalSec);
        progVoices = snap;
        progWhich = which;
        progBeatSec = beatSec;
        progSignature = -1;
        ticker = new Runnable() {
            @Override public void run() {
                if (ticker != this) return;
                double pos = player.positionSec();
                boolean playing = player.isPlaying();
                if (pos < 0 || !playing) {
                    stopProgress(true);
                    progressPlay.setProgress(progressPlay.getMax());
                    tvPlayProgress.setText("✅ Lecture terminée (" + mmss(progTotal) + ")");
                    return;
                }
                progressPlay.setProgress((int) Math.min(progressPlay.getMax(), pos / progTotal * progressPlay.getMax()));
                tvPlayProgress.setText("▶ Lecture : " + mmss(pos) + " / " + mmss(progTotal));
                highlight(pos);
                ui.postDelayed(this, 60);
            }
        };
        ui.post(ticker);
    }

    /** Arrête le suivi ; reset = remettre la barre à zéro et retirer la surbrillance. */
    private void stopProgress(boolean reset) {
        ticker = null;
        if (reset) {
            progressPlay.setProgress(0);
            tvPlayProgress.setText("⏱ Lecture : 0:00 / " + mmss(progTotal));
            progSignature = -1;
            refreshOverlay();
        } else if (progressPlay != null) {
            progressPlay.setProgress(0);
        }
    }

    /** Notes déjà chantées en vert pâle, note(s) en cours en vert vif, sur l'image de la partition. */
    private void highlight(double pos) {
        if (overlayBitmap == null || solfaMode || progVoices == null) return;
        double beat = pos / progBeatSec;
        int sig = 17;
        for (int v : progWhich) {
            for (ScoreModel.PNote n : progVoices.get(v).notes) {
                if (n.hx < 0) continue;
                if (n.start <= beat) sig = sig * 31 + 1;
                if (n.start <= beat && beat < n.start + n.dur) sig = sig * 31 + System.identityHashCode(n);
            }
        }
        if (sig == progSignature) return;
        progSignature = sig;
        Bitmap copy = overlayBitmap.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(copy);
        Paint done = new Paint(Paint.ANTI_ALIAS_FLAG);
        done.setStyle(Paint.Style.FILL);
        done.setColor(0x502E8B57);
        Paint now = new Paint(Paint.ANTI_ALIAS_FLAG);
        now.setStyle(Paint.Style.FILL);
        now.setColor(0xB0FFC400);
        for (int v : progWhich) {
            for (ScoreModel.PNote n : progVoices.get(v).notes) {
                if (n.hx < 0 || n.start > beat) continue;
                boolean active = beat < n.start + n.dur;
                c.drawCircle(n.hx, n.hy, n.hr * (active ? 1.25f : 1f), active ? now : done);
            }
        }
        ivPreview.setImageBitmap(copy);
    }
}

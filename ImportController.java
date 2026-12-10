package com.solfege.master;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.media.ExifInterface;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Toast;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
    // mixage : 4 voix (S, A, T, B) + batterie, en % du volume de base
    private static final int MIX_N = 5, MIX_DRUM = 4;
    private static final int[] MIX_MAX = {200, 200, 200, 200, 800};
    private static final float DRUM_BASE = 0.035f;   // volume de base de la grosse caisse (100 %)
    private final int[] mix = {100, 100, 100, 100, 100};
    private final SeekBar[] sbMix = new SeekBar[MIX_N];
    private final TextView[] tvMix = new TextView[MIX_N];

    private final AppCompatActivity act;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ScorePlayer player = new ScorePlayer();
    private final SharedPreferences prefs;
    private final ActivityResultLauncher<String> picker;

    private final TextView tvStatus, btnLayout, btnKey, tvTempo, btnTonic;
    private final ImageView ivPreview;
    private final ProgressBar progressPlay;
    private final ProgressBar progressImport;
    private final View btnAi;
    private Runnable aiTicker;
    private final TextView tvPlayProgress;
    private final LinearLayout voicesContainer;
    private final View layoutStaffControls, layoutSolfa;
    private final TextView tvLicence;
    private final EditText[] etVoice = new EditText[4];
    private final TextView[] btnOct = new TextView[4];

    private ScoreOmr.Analysis analysis;
    private Bitmap baseBitmap, overlayBitmap;
    private byte[] lastJpeg;
    private boolean aiStaffHint;   // true si des lignes de portée ont été vues (photo de partition sur portées)
    private boolean solfaMode = false;
    private int perSystem = 4;
    private int[] clefBase = {ScoreOmr.CLEF_G2, ScoreOmr.CLEF_G2, ScoreOmr.CLEF_G2_8, ScoreOmr.CLEF_F4};
    private int keySig = 0;
    private int tonicPc = 0;
    private final int[] octShift = new int[4];
    private int bpm = 90;
    private int soundMode = 0;   // 0 : voix Google ; 1 : piano et basse ; 2 : voix nature (les enregistrements de l'utilisateur)
    private TextView btnSound;
    private boolean beatOn = true;       // grosse caisse sur chaque temps
    private TextView btnBeat;
    private List<ScoreModel.Voice> voices = new ArrayList<>();
    // sauvegarde hors ligne (dossier « solfège kouame »)
    private String currentName;      // nom de la partition enregistrée en cours (null = pas encore enregistrée)
    private String pickedLabel;      // nom proposé pour une nouvelle partition
    private JSONObject pendingMeta;  // réglages à restaurer pendant le rechargement d'une partition enregistrée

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
        progressImport = act.findViewById(R.id.progressImport);
        btnAi = act.findViewById(R.id.btnSolfaAi);
        tvPlayProgress = act.findViewById(R.id.tvPlayProgress);
        voicesContainer = act.findViewById(R.id.voicesContainer);
        layoutStaffControls = act.findViewById(R.id.layoutStaffControls);
        layoutSolfa = act.findViewById(R.id.layoutSolfa);
        tvLicence = act.findViewById(R.id.tvLicence);
        etVoice[0] = act.findViewById(R.id.etSolfaS);
        etVoice[1] = act.findViewById(R.id.etSolfaA);
        etVoice[2] = act.findViewById(R.id.etSolfaT);
        etVoice[3] = act.findViewById(R.id.etSolfaB);
        btnOct[0] = act.findViewById(R.id.btnOctS);
        btnOct[1] = act.findViewById(R.id.btnOctA);
        btnOct[2] = act.findViewById(R.id.btnOctT);
        btnOct[3] = act.findViewById(R.id.btnOctB);

        refreshLicense();

        for (int i = 0; i < MIX_N; i++) mix[i] = clampMix(i, prefs.getInt("import_mix_" + i, 100));
        buildMixRows();
        act.findViewById(R.id.btnMixReset).setOnClickListener(v -> {
            for (int i = 0; i < MIX_N; i++) setMix(i, 100, true);
        });

        soundMode = prefs.contains("import_sound_mode") ? prefs.getInt("import_sound_mode", 0)
                : (prefs.getBoolean("import_human_voice", true) ? 0 : 1);
        beatOn = prefs.getBoolean("import_beat", true);
        btnBeat = act.findViewById(R.id.btnBeat);
        btnBeat.setOnClickListener(v -> {
            player.stop();
            stopProgress(true);
            beatOn = !beatOn;
            prefs.edit().putBoolean("import_beat", beatOn).apply();
            refreshLabels();
        });
        btnSound = act.findViewById(R.id.btnSoundMode);
        btnSound.setOnClickListener(v -> {
            player.stop();
            stopProgress(true);
            soundMode = (soundMode + 1) % 3;   // Voix Google → Piano → Voix nature → Voix Google…
            prefs.edit().putInt("import_sound_mode", soundMode).apply();
            refreshLabels();
        });

        act.findViewById(R.id.btnPickImage).setOnClickListener(v -> picker.launch("image/*"));
        act.findViewById(R.id.btnLibrary).setOnClickListener(v -> showLibrary());
        act.findViewById(R.id.btnSolfaManual).setOnClickListener(v -> {
            player.stop();
            stopProgress(false);
            currentName = null;
            pickedLabel = null;
            pendingMeta = null;
            lastJpeg = null;
            analysis = null;
            ivPreview.setVisibility(View.GONE);
            solfaMode = true;
            showMode();
            setStatus("Saisissez ou collez le solfège de chaque voix, ou touchez « Exemple », puis lisez une voix.");
        });
        act.findViewById(R.id.btnSolfaAi).setOnClickListener(v -> runAi());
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
        act.findViewById(R.id.btnTempoMinus).setOnClickListener(v -> changeTempo(-10));
        act.findViewById(R.id.btnTempoPlus).setOnClickListener(v -> changeTempo(10));
        btnLayout.setOnClickListener(v -> cycleLayout());
        btnKey.setOnClickListener(v -> {
            keySig = ScoreModel.nextKey(keySig);
            if (analysis != null) rebuild();
            else refreshLabels();
        });
        showMode();
        refreshLabels();
    }

    public void refreshLicense() {
        if (LicenseManager.isActive(act)) {
            tvLicence.setText("Licence activée ✅✅");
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

    // ------------------------------------------------------------ mixage (volume des voix et de la batterie)

    private static int clampMix(int i, int v) {
        return Math.max(0, Math.min(MIX_MAX[i], v));
    }

    private void buildMixRows() {
        LinearLayout box = act.findViewById(R.id.mixContainer);
        box.removeAllViews();
        int[] colors = {VOICE_COLORS[0], VOICE_COLORS[1], VOICE_COLORS[2], VOICE_COLORS[3], 0xFF7A5C2E};
        for (int i = 0; i < MIX_N; i++) {
            final int idx = i;
            TextView lab = new TextView(act);
            lab.setTextSize(13);
            lab.setTypeface(null, android.graphics.Typeface.BOLD);
            lab.setTextColor(colors[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            box.addView(lab, lp);
            SeekBar sb = new SeekBar(act);
            sb.setMax(MIX_MAX[i]);
            sb.setProgress(mix[i]);
            ColorStateList tint = ColorStateList.valueOf(colors[i]);
            sb.setProgressTintList(tint);
            sb.setThumbTintList(tint);
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    mix[idx] = progress;
                    refreshMixLabel(idx);
                    if (fromUser) prefs.edit().putInt("import_mix_" + idx, progress).apply();
                }
                @Override public void onStartTrackingTouch(SeekBar bar) { }
                @Override public void onStopTrackingTouch(SeekBar bar) { }
            });
            box.addView(sb, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            sbMix[i] = sb;
            tvMix[i] = lab;
            refreshMixLabel(i);
        }
    }

    private void refreshMixLabel(int i) {
        String name = i == MIX_DRUM ? "🥁 Batterie"
                : (ScoreModel.VOICE_FEMALE[i] ? "👩 " : "👨 ") + ScoreModel.VOICE_NAMES[i];
        tvMix[i].setText(name + " : " + mix[i] + " %" + (mix[i] == 0 ? " (coupé)" : ""));
    }

    private void setMix(int i, int v, boolean save) {
        mix[i] = clampMix(i, v);
        if (sbMix[i] != null && sbMix[i].getProgress() != mix[i]) sbMix[i].setProgress(mix[i]);
        refreshMixLabel(i);
        if (save) prefs.edit().putInt("import_mix_" + i, mix[i]).apply();
    }

    private void applyMetaMix() {
        try {
            JSONArray mx = pendingMeta.optJSONArray("mix");
            if (mx == null) return;
            for (int i = 0; i < MIX_N && i < mx.length(); i++) setMix(i, mx.optInt(i, 100), true);
        } catch (Throwable ignored) { }
    }

    private void showMode() {
        layoutStaffControls.setVisibility(solfaMode ? View.GONE : View.VISIBLE);
        layoutSolfa.setVisibility(solfaMode ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------ import de l'image

    private void onImagePicked(Uri uri) {
        if (uri == null) return;
        currentName = null;
        pendingMeta = null;
        pickedLabel = displayName(uri);
        startImport(uri);
    }

    private String displayName(Uri uri) {
        String n = null;
        try (Cursor c = act.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) n = c.getString(0);
        } catch (Throwable ignored) { }
        if (n != null) {
            int dot = n.lastIndexOf('.');
            if (dot > 0) n = n.substring(0, dot);
        }
        return n;
    }

    private void startImport(Uri uri) {
        player.stop();
        stopProgress(false);
        btnAi.setVisibility(View.GONE);
        showProgress(60, "1/3 · Lecture de l'image…");
        exec.submit(() -> {
            try {
                Bitmap bmp = decode(uri);
                ui.post(() -> showProgress(180, "2/3 · Détection des portées et des notes…"));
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
                // avec la licence IA, une lecture optique qui trouve très peu de notes est jugée ratée : l'IA prend le relais
                final boolean hasStaff = !an.staves.isEmpty() && heads >= (LicenseManager.isActive(act) ? 8 : 2);
                double k = hasStaff ? 0.55 : 1.0;
                int[] light = new int[w * h];
                for (int i = 0; i < light.length; i++) {
                    int v = 255 - (int) ((255 - an.gray[i]) * k);
                    light[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
                }
                Bitmap base = Bitmap.createBitmap(light, w, h, Bitmap.Config.ARGB_8888);
                ui.post(() -> onAnalysed(an, base, jpeg, hasStaff));
            } catch (Throwable t) {
                ui.post(() -> { hideProgress(); setStatus("Impossible de lire cette image : " + t.getMessage()); });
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
        aiStaffHint = !an.staves.isEmpty();
        lastJpeg = jpeg;
        baseBitmap = base;
        if (!hasStaff) {
            // pas de portée : solfège chiffré (d r m f s l t)
            solfaMode = true;
            showMode();
            ivPreview.setVisibility(View.VISIBLE);
            ivPreview.setImageBitmap(base);
            refreshLabels();
            if (pendingMeta != null) {
                applyMetaSolfa();
                hideProgress();
                setStatus("📂 « " + currentName + " » rechargée hors ligne. Touchez « Lire Soprano », « Lire Alto », « Lire Ténor » ou « Lire Basse ».");
                pendingMeta = null;
                return;
            }
            saveCurrent();
            if (LicenseManager.isActive(act)) {
                setStatus("Les portées n'ont pas pu être lues directement (photo courbée ou solfège chiffré). Lecture de la partition par l'IA…");
                runAi();
            } else {
                hideProgress();
                setStatus("Les portées de cette image n'ont pas pu être lues directement (photo courbée, solfège chiffré…). Activez votre licence IA dans ⚙️ Paramètres (fichier clicence.kop) : l'IA lit alors les partitions sur portées comme le solfège chiffré. Sinon, saisissez le texte de chaque voix.");
            }
            return;
        }
        solfaMode = false;
        showMode();
        perSystem = ScoreOmr.guessPerSystem(an.staves.size());
        clefBase = ScoreModel.defaultClefs(an, perSystem);
        boolean reloaded = pendingMeta != null;
        if (reloaded) applyMetaStaff();
        hideProgress();
        rebuild();
        if (reloaded) {
            setStatus("📂 « " + currentName + " » rechargée hors ligne. " + tvStatus.getText());
            pendingMeta = null;
        } else {
            saveCurrent();
        }
    }

    // ------------------------------------------------------------ solfège chiffré : IA

    private void runAi() {
        if (lastJpeg == null) {
            setStatus("Importez d'abord une image, ou saisissez le texte de chaque voix.");
            return;
        }
        if (!LicenseManager.isActive(act)) {
            hideProgress();
            setStatus("Licence IA non activée : importez le fichier clicence.kop dans ⚙️ Paramètres.");
            return;
        }
        final String key = LicenseManager.key(act);
        final String model = LicenseManager.model(act);
        btnAi.setVisibility(View.GONE);
        showProgress(400, "3/3 · Lecture de la partition par l'IA (10 à 40 secondes)…");
        startAiTicker();
        final byte[] jpeg = lastJpeg;
        final boolean staffHint = aiStaffHint;
        exec.submit(() -> {
            try {
                SolfaAiReader.Result r = SolfaAiReader.read(key, model, jpeg, staffHint);
                ui.post(() -> applyAi(r));
            } catch (Throwable t) {
                final String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                ui.post(() -> aiFailed(msg));
            }
        });
    }

    private void aiFailed(String msg) {
        hideProgress();
        btnAi.setVisibility(View.VISIBLE);
        setStatus("❌ L'IA n'a pas pu lire la partition. Touchez « Réessayer » ou saisissez le texte de chaque voix.");
        new AlertDialog.Builder(act)
                .setTitle("Lecture par l'IA impossible")
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show();
    }

    private void applyAi(SolfaAiReader.Result r) {
        boolean any = false;
        for (int i = 0; i < 4; i++) if (r.voices[i] != null && r.voices[i].replaceAll("[\\s|:\\-]", "").length() > 0) any = true;
        if (!any) {
            aiFailed("L'IA a répondu, mais n'a trouvé aucune note dans l'image. Vérifiez que la partition est bien visible "
                    + "(photo nette, bien cadrée), puis réessayez.");
            return;
        }
        stopAiTicker();
        progressImport.setProgress(1000);
        ui.postDelayed(this::hideProgress, 900);
        for (int i = 0; i < 4; i++) etVoice[i].setText(r.voices[i]);
        int pc = SolfaParser.tonicFromName(r.tonic);
        if (pc >= 0) tonicPc = pc;
        refreshLabels();
        voices = buildSolfa();
        int total = 0;
        for (ScoreModel.Voice v : voices) total += v.notes.size();
        saveCurrent();
        setStatus("✅ Lecture terminée : tonalité " + SolfaParser.TONIC_NAMES[tonicPc] + ", " + total
                + " notes. L'IA peut se tromper : vérifiez le texte de chaque voix, corrigez-le si besoin, puis touchez « Lire Soprano », « Lire Alto », « Lire Ténor » ou « Lire Basse ».");
    }

    // ------------------------------------------------------------ barre de progression de l'import

    private void showProgress(int v, String msg) {
        progressImport.setVisibility(View.VISIBLE);
        progressImport.setProgress(v);
        setStatus(msg);
    }

    private void hideProgress() {
        stopAiTicker();
        progressImport.setVisibility(View.GONE);
    }

    /** Pendant l'attente de l'IA, la barre avance doucement de 40 % vers 95 %. */
    private void startAiTicker() {
        stopAiTicker();
        final long t0 = System.currentTimeMillis();
        aiTicker = new Runnable() {
            @Override public void run() {
                double f = Math.min(1.0, (System.currentTimeMillis() - t0) / 45000.0);
                progressImport.setProgress((int) (400 + 550 * (1 - Math.pow(1 - f, 2))));
                ui.postDelayed(this, 300);
            }
        };
        ui.post(aiTicker);
    }

    private void stopAiTicker() {
        if (aiTicker != null) ui.removeCallbacks(aiTicker);
        aiTicker = null;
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

    // ------------------------------------------------------------ sauvegarde hors ligne (dossier « solfège kouame »)

    private JSONObject buildMeta() throws Exception {
        JSONObject m = new JSONObject();
        m.put("mode", solfaMode ? "solfa" : "staff");
        m.put("perSystem", perSystem);
        JSONArray cl = new JSONArray();
        for (int c : clefBase) cl.put(c);
        m.put("clefBase", cl);
        m.put("keySig", keySig);
        m.put("tonicPc", tonicPc);
        JSONArray oc = new JSONArray();
        for (int o : octShift) oc.put(o);
        m.put("octShift", oc);
        m.put("bpm", bpm);
        JSONArray tx = new JSONArray();
        for (int i = 0; i < 4; i++) tx.put(etVoice[i].getText().toString());
        m.put("voices", tx);
        JSONArray mx = new JSONArray();
        for (int i = 0; i < MIX_N; i++) mx.put(mix[i]);
        m.put("mix", mx);
        return m;
    }

    /** Enregistre la partition en cours dans « solfège kouame » (création au 1er appel, mise à jour ensuite). */
    private void saveCurrent() {
        boolean hasText = false;
        for (int i = 0; i < 4; i++) if (etVoice[i].getText().toString().trim().length() > 0) hasText = true;
        if (solfaMode ? (!hasText && lastJpeg == null) : (analysis == null || lastJpeg == null)) return;
        final JSONObject meta;
        try {
            meta = buildMeta();
        } catch (Exception e) {
            return;
        }
        final boolean isNew = currentName == null;
        if (isNew) {
            String label = pickedLabel;
            if (label == null || label.trim().isEmpty()) {
                label = (solfaMode && lastJpeg == null ? "Solfège " : "Partition ")
                        + new SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.FRANCE).format(new Date());
            }
            currentName = ScoreStore.uniqueName(act, label);
        }
        final String name = currentName;
        final byte[] jpeg = isNew ? lastJpeg : null;
        exec.submit(() -> {
            try {
                ScoreStore.save(act, name, jpeg, meta, isNew);
                if (isNew) ui.post(() -> Toast.makeText(act,
                        "💾 Enregistrée dans le dossier « " + ScoreStore.FOLDER + " » : « " + name + " »",
                        Toast.LENGTH_LONG).show());
            } catch (Throwable t) {
                ui.post(() -> Toast.makeText(act, "Enregistrement impossible : " + t.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showLibrary() {
        final List<String> names = ScoreStore.list(act);
        if (names.isEmpty()) {
            Toast.makeText(act, "Aucune partition enregistrée. Importez-en une : elle sera sauvegardée automatiquement.", Toast.LENGTH_LONG).show();
            return;
        }
        final AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle("📂 " + ScoreStore.FOLDER + " (hors ligne)")
                .setItems(names.toArray(new String[0]), (d, which) -> openSaved(names.get(which)))
                .setNegativeButton("Fermer", null)
                .create();
        dlg.show();
        dlg.getListView().setOnItemLongClickListener((parent, view, pos, id) -> {
            final String n = names.get(pos);
            new AlertDialog.Builder(act)
                    .setTitle("Supprimer « " + n + " » ?")
                    .setMessage("La copie de l'appli est supprimée (la copie dans Documents/" + ScoreStore.FOLDER + " reste).")
                    .setPositiveButton("Supprimer", (d2, w) -> {
                        ScoreStore.delete(act, n);
                        if (n.equals(currentName)) currentName = null;
                        dlg.dismiss();
                        Toast.makeText(act, "Supprimée.", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("Annuler", null)
                    .show();
            return true;
        });
    }

    private void openSaved(String name) {
        try {
            JSONObject meta = ScoreStore.loadMeta(act, name);
            player.stop();
            stopProgress(false);
            currentName = name;
            pickedLabel = name;
            pendingMeta = meta;
            File img = ScoreStore.image(act, name);
            if (img != null) {
                startImport(Uri.fromFile(img));
            } else {
                // solfège saisi sans image
                lastJpeg = null;
                analysis = null;
                ivPreview.setVisibility(View.GONE);
                solfaMode = true;
                showMode();
                applyMetaSolfa();
                pendingMeta = null;
                setStatus("📂 « " + name + " » rechargée hors ligne. Touchez « Lire Soprano », « Lire Alto », « Lire Ténor » ou « Lire Basse ».");
            }
        } catch (Throwable t) {
            pendingMeta = null;
            setStatus("Impossible de rouvrir « " + name + " » : " + t.getMessage());
        }
    }

    private void applyMetaSolfa() {
        try {
            JSONArray tx = pendingMeta.optJSONArray("voices");
            for (int i = 0; i < 4; i++) etVoice[i].setText(tx != null && i < tx.length() ? tx.optString(i, "") : "");
            tonicPc = Math.floorMod(pendingMeta.optInt("tonicPc", 0), 12);
            JSONArray oc = pendingMeta.optJSONArray("octShift");
            for (int i = 0; i < 4; i++) octShift[i] = oc != null && i < oc.length() ? Math.max(-1, Math.min(1, oc.optInt(i, 0))) : 0;
            bpm = Math.max(50, Math.min(160, pendingMeta.optInt("bpm", bpm)));
        } catch (Throwable ignored) { }
        applyMetaMix();
        refreshLabels();
        voices = buildSolfa();
    }

    private void applyMetaStaff() {
        try {
            int ps = pendingMeta.optInt("perSystem", perSystem);
            if (validLayouts().contains(ps)) {
                perSystem = ps;
                clefBase = ScoreModel.defaultClefs(analysis, perSystem);
            }
            JSONArray cl = pendingMeta.optJSONArray("clefBase");
            if (cl != null && cl.length() == perSystem) {
                for (int i = 0; i < perSystem; i++) clefBase[i] = cl.optInt(i, clefBase[i]);
            }
            keySig = pendingMeta.optInt("keySig", keySig);
            bpm = Math.max(50, Math.min(160, pendingMeta.optInt("bpm", bpm)));
        } catch (Throwable ignored) { }
        applyMetaMix();
    }

    // ------------------------------------------------------------ réglages et affichage

    private void changeTempo(int delta) {
        bpm = Math.max(50, Math.min(160, bpm + delta));
        refreshLabels();
    }

    private void refreshLabels() {
        btnLayout.setText("Mise en page : " + layoutLabel(perSystem));
        btnKey.setText("Armure : " + ScoreModel.keyName(keySig));
        btnTonic.setText("Do = " + SolfaParser.TONIC_NAMES[tonicPc]);
        btnBeat.setText(beatOn ? "Battement : 🥁 Grosse caisse activée" : "Battement : désactivé");
        btnSound.setText(soundMode == 0 ? "Son : 🎤 Voix Google seulement"
                : soundMode == 1 ? "Son : 🎹 Piano seulement" : "Son : 🌿 Voix nature seulement");
        tvTempo.setText("Tempo : " + bpm + " /min");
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
        saveCurrent();   // garde les corrections faites au texte, à l'armure, aux clés, au tempo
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

    /** Toutes les voix au piano ; la basse est jouée une octave plus bas pour rester bien grave. */
    private static float[] pianoOnly(List<ScoreModel.PNote> notes, int voice, double beatSec, double total) {
        if (voice != 3) return InstrumentSynth.renderClean(notes, beatSec, total, false);
        List<ScoreModel.PNote> low = new ArrayList<>();
        for (ScoreModel.PNote n : notes) {
            ScoreModel.PNote c = new ScoreModel.PNote();
            c.start = n.start;
            c.dur = n.dur;
            c.midi = n.midi - 12;
            low.add(c);
        }
        return InstrumentSynth.renderClean(low, beatSec, total, true);
    }

    /** Grosse caisse : un coup bref et grave au début de chaque temps. */
    private static float[] kick(double beatSec, double totalBeats) {
        int sr = VoiceSynth.SR;
        float[] out = new float[(int) Math.ceil((totalBeats * beatSec + 0.4) * sr)];
        int len = (int) (0.18 * sr);
        for (int beat = 0; beat < totalBeats; beat++) {
            int start = (int) Math.round(beat * beatSec * sr);
            double phase = 0;
            for (int i = 0; i < len && start + i < out.length; i++) {
                double t = i / (double) sr;
                phase += 2 * Math.PI * (55 + 110 * Math.exp(-t / 0.025)) / sr;   // la hauteur chute : effet « boum »
                double env = Math.min(1.0, t / 0.002) * Math.exp(-t / 0.04) * Math.min(1.0, (len - i) / (0.01 * sr));
                out[start + i] += (float) (0.5 * env * Math.sin(phase));
            }
        }
        return out;
    }

    private void playVoices(int[] which) {
        player.stop();
        stopProgress(false);
        final double beatSec = 60.0 / bpm;
        final List<ScoreModel.Voice> snap = new ArrayList<>(voices);
        setStatus("Préparation du son…");
        final int mode = soundMode;
        final boolean wantBeat = beatOn;
        final float[] lvl = new float[MIX_N];   // niveaux du mixage au moment du clic sur « Lire »
        for (int i = 0; i < MIX_N; i++) lvl[i] = mix[i] / 100f;
        final Context app = act.getApplicationContext();
        exec.submit(() -> {
            try {
                if (mode == 0) {
                    SampleVoice.init(app);
                    if (!SampleVoice.available()) {   // jamais d'instrument à la place de la voix
                        ui.post(() -> setStatus("La voix Google n'est pas encore installée : allez dans ⚙️ Paramètres "
                                + "et téléchargez la voix Google."));
                        return;
                    }
                } else if (mode == 2) {
                    NatureVoice.init(app);
                    if (!NatureVoice.available()) {
                        ui.post(() -> setStatus("La voix nature n'a pas pu être chargée (fichiers nature_do.wav … nature_si.wav absents de l'application)."));
                        return;
                    }
                }
                double total = 0;
                for (int v : which) total = Math.max(total, snap.get(v).lengthBeats());
                List<float[]> bufs = new ArrayList<>();
                List<Float> gains = new ArrayList<>();
                                for (int v : which) {
                    ScoreModel.Voice voice = snap.get(v);
                    bufs.add(mode == 0 ? SampleVoice.render(voice.notes, v, beatSec, total)
                            : mode == 2 ? NatureVoice.render(voice.notes, v, beatSec, total)
                            : pianoOnly(voice.notes, v, beatSec, total));
                    gains.add(VOICE_GAIN[v] * lvl[v]);
                }
                if (wantBeat) {
                    bufs.add(kick(beatSec, total));
                    gains.add(DRUM_BASE * lvl[MIX_DRUM]);   // 100 % = repère très discret ; réglable de 0 à 800 %
                }
                boolean[] dry = new boolean[bufs.size()];
                for (int k = 0; k < dry.length; k++) dry[k] = true;   // aucune résonance sur les imports
                short[] pcm = VoiceSynth.mixToPcm(bufs, gains, dry);
                final String what = which.length == 1
                        ? "Lecture : " + snap.get(which[0]).name
                        : "Lecture des " + which.length + " voix ensemble";
                final String msg;
                if (mode == 0) msg = what + " (voix Google seulement)";
                else if (mode == 2) msg = what + " (voix nature seulement)";
                else msg = what + " (piano seulement)";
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

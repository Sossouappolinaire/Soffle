package com.solfege.master;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.widget.Toast;
import androidx.annotation.NonNull;
import java.text.Normalizer;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;

public class MainActivity extends AppCompatActivity {

    private MusicStaffView staffView;
    private TextView tvStaffHeader, tvExoFeedback, tvScore, tvChantFeedback;
    private LinearLayout layoutCours, layoutExo, layoutChant, layoutImport, layoutSettings;
    private View heroCard;
    private ImportController importController;
    private SettingsController settingsController;
    private TextView btnModeCours, btnModeExo, btnModeChant, btnModeImport, btnModeSettings;

    private final String[] NOTE_NAMES = {"do", "ré", "mi", "fa", "sol", "la", "si"};
    private final String[] NOTE_DISPLAY = {"Do", "Ré", "Mi", "Fa", "Sol", "La", "Si"};
    private int currentTargetNote = 4;
    private int scoreCorrect = 0;
    private int scoreTotal = 0;
    private boolean isSongModeVoice = false;

    private final List<Integer> songSoprano = Arrays.asList(2, 2, 3, 4, 4, 3, 2, 1);
    private final List<Integer> songAlto    = Arrays.asList(0, 0, 1, 2, 2, 1, 0, 0);
    private final List<Integer> songTenor   = Arrays.asList(4, 4, 4, 4, 4, 4, 4, 5);
    private final List<Integer> songBasse   = Arrays.asList(0, 0, 3, 0, 0, 3, 0, 4);
    private List<Integer> activeSongNotes = songSoprano;
    private double activeOctaveMultiplier = 1.0;
    private boolean activeFemale = true;
    private int activeVoiceIndex = 0;
    private final ScorePlayer songPlayer = new ScorePlayer();

    private SpeechRecognizer speechRecognizer;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private String currentClef = "𝄞";
    private TextView pendingFeedbackView = null;
    private static final int REQ_AUDIO = 101;

    private static final String COURS_TEXTE =
        "Leçon 1 : la portée et la clé de sol. "
        + "La portée est formée de cinq lignes et de quatre interlignes. On les compte de bas en haut. "
        + "La clé de sol s'enroule autour de la deuxième ligne : la note placée sur cette ligne s'appelle sol. "
        + "En descendant d'un cran, on trouve fa, puis mi sur la première ligne. "
        + "Le do se place sous la portée, sur une petite ligne supplémentaire. "
        + "Voici la gamme de do : do, ré, mi, fa, sol, la, si. "
        + "Appuyez sur chaque note pour voir sa place et entendre sa hauteur.";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // charge et analyse les syllabes de la voix Google en arrière-plan (sans effet si elles ne sont pas téléchargées)
        final android.content.Context appCtx = getApplicationContext();
        new Thread(() -> SampleVoice.init(appCtx)).start();

        bindViews();
        importController = new ImportController(this);
        settingsController = new SettingsController(this);
        settingsController.setOnChange(() -> importController.refreshLicense());
        setupSpeechRecognizer();
        setupTts();
        setupCoursListeners();
        setupExoListeners();
        setupChantListeners();

        switchTab(1);
    }

    private boolean hasAudioPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_AUDIO || pendingFeedbackView == null) return;
        TextView fb = pendingFeedbackView;
        pendingFeedbackView = null;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoiceListening(fb);
        } else if (!ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.RECORD_AUDIO)) {
            fb.setTextColor(Color.parseColor("#D64545"));
            fb.setText("🔒 Micro bloqué. Autorisez-le dans les réglages de l'application (Autorisations → Micro).");
            Toast.makeText(this, "Ouverture des réglages pour autoriser le micro", Toast.LENGTH_LONG).show();
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null));
            startActivity(i);
        } else {
            fb.setTextColor(Color.parseColor("#D64545"));
            fb.setText("🎙️ Le micro est nécessaire pour corriger votre voix. Réessayez et appuyez sur « Autoriser ».");
        }
    }

    /** Lit le cours uniquement avec la voix Google du téléphone (moteur « Synthèse vocale Google », français). */
    private void setupTts() {
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int r = tts.setLanguage(Locale.FRENCH);
                ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED;
                tts.setSpeechRate(0.9f);
            }
        }, "com.google.android.tts");
    }

    private void speak(String text) {
        if (!ttsReady) {
            Toast.makeText(this, "Voix Google française indisponible. Installez « Services vocaux Google » puis le français (Réglages → Synthèse vocale → Google).", Toast.LENGTH_LONG).show();
            return;
        }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cours");
    }

    private void bindViews() {
        staffView = findViewById(R.id.musicStaffView);
        tvStaffHeader = findViewById(R.id.tvStaffHeader);
        tvExoFeedback = findViewById(R.id.tvExoFeedback);
        tvScore = findViewById(R.id.tvScore);
        tvChantFeedback = findViewById(R.id.tvChantFeedback);

        layoutCours = findViewById(R.id.layoutCours);
        layoutExo = findViewById(R.id.layoutExo);
        layoutChant = findViewById(R.id.layoutChant);
        layoutImport = findViewById(R.id.layoutImport);
        layoutSettings = findViewById(R.id.layoutSettings);
        heroCard = findViewById(R.id.heroCard);

        btnModeCours = findViewById(R.id.btnModeCours);
        btnModeExo = findViewById(R.id.btnModeExo);
        btnModeChant = findViewById(R.id.btnModeChant);
        btnModeImport = findViewById(R.id.btnModeImport);
        btnModeSettings = findViewById(R.id.btnModeSettings);

        btnModeCours.setOnClickListener(v -> switchTab(1));
        btnModeExo.setOnClickListener(v -> switchTab(2));
        btnModeChant.setOnClickListener(v -> switchTab(3));
        btnModeImport.setOnClickListener(v -> switchTab(4));
        btnModeSettings.setOnClickListener(v -> switchTab(5));
    }

    private void switchTab(int tab) {
        if (tab != 1 && tts != null) tts.stop();
        songPlayer.stop();
        layoutCours.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
        layoutExo.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);
        layoutChant.setVisibility(tab == 3 ? View.VISIBLE : View.GONE);
        layoutImport.setVisibility(tab == 4 ? View.VISIBLE : View.GONE);
        layoutSettings.setVisibility(tab == 5 ? View.VISIBLE : View.GONE);
        heroCard.setVisibility(tab >= 4 ? View.GONE : View.VISIBLE);
        if (tab != 4 && importController != null) importController.stop();

        styleNav(btnModeCours, tab == 1);
        styleNav(btnModeExo, tab == 2);
        styleNav(btnModeChant, tab == 3);
        styleNav(btnModeImport, tab == 4);
        styleNav(btnModeSettings, tab == 5);
        if (tab == 4 && importController != null) importController.refreshLicense();
        if (tab == 5 && settingsController != null) settingsController.refresh();

        if (tab == 1) {
            tvStaffHeader.setText("Cours : La gamme de Do en Clé de Sol");
            staffView.setNotes(Arrays.asList(0, 1, 2, 3, 4, 5, 6), true, "𝄞");
        } else if (tab == 2) {
            tvStaffHeader.setText("Exercice Clé de Sol : Quelle est cette note ?");
            generateRandomNote();
        } else if (tab == 3) {
            updatePupitreSelection(R.id.rbSoprano);
        }
    }

    private void styleNav(TextView item, boolean selected) {
        item.setBackgroundResource(selected ? R.drawable.nav_selected : 0);
        item.setTextColor(Color.parseColor(selected ? "#2F6B4F" : "#8A7A4A"));
    }

    private void setupCoursListeners() {
        int[] btnIds = {R.id.btnDo, R.id.btnRe, R.id.btnMi, R.id.btnFa, R.id.btnSol, R.id.btnLa, R.id.btnSi};
        for (int i = 0; i < btnIds.length; i++) {
            final int noteIdx = i;
            findViewById(btnIds[i]).setOnClickListener(v -> {
                staffView.setNotes(Collections.singletonList(noteIdx), true, "𝄞");
                if (ttsReady) tts.speak(NOTE_DISPLAY[noteIdx], TextToSpeech.QUEUE_FLUSH, null, "note");
                SoundSynthesizer.playNote(noteIdx, 1.0, 500);
            });
        }
        findViewById(R.id.btnListenCours).setOnClickListener(v -> {
            if (tts != null && tts.isSpeaking()) { tts.stop(); return; }
            speak(COURS_TEXTE);
        });
        findViewById(R.id.btnPlayGamme).setOnClickListener(v -> {
            List<Integer> gamme = Arrays.asList(0, 1, 2, 3, 4, 5, 6);
            staffView.setNotes(gamme, true, "𝄞");
            SoundSynthesizer.playSequence(gamme, 1.0, 380);
        });
    }

    private void setupExoListeners() {
        findViewById(R.id.btnSpeakNote).setOnClickListener(v -> {
            isSongModeVoice = false;
            startVoiceListening(tvExoFeedback);
        });
        findViewById(R.id.btnNextNote).setOnClickListener(v -> generateRandomNote());
    }

    private void generateRandomNote() {
        currentTargetNote = new Random().nextInt(7);
        staffView.setNotes(Collections.singletonList(currentTargetNote), false, "𝄞");
        tvExoFeedback.setTextColor(Color.parseColor("#8A7A4A"));
        tvExoFeedback.setText("Appuyez sur le micro et prononcez la note...");
    }

    private void setupChantListeners() {
        RadioGroup rgPupitre = findViewById(R.id.rgPupitre);
        rgPupitre.setOnCheckedChangeListener((group, checkedId) -> updatePupitreSelection(checkedId));

        findViewById(R.id.btnPlaySong).setOnClickListener(v -> playSongWithVoice());

        findViewById(R.id.btnReadSongVoice).setOnClickListener(v -> {
            isSongModeVoice = true;
            startVoiceListening(tvChantFeedback);
        });
    }

    /** Chante la mélodie du pupitre choisi (voix féminine pour soprano/alto, masculine pour ténor/basse). */
    private void playSongWithVoice() {
        final List<Integer> notes = new ArrayList<>(activeSongNotes);
        final int voiceIndex = activeVoiceIndex;
        final int shift = activeOctaveMultiplier < 1.0 ? -12 : 0;
        songPlayer.stop();
        if (!SampleVoice.available()) {
            Toast.makeText(this, "Téléchargez d'abord la voix Google dans ⚙️ Paramètres.", Toast.LENGTH_LONG).show();
            return;
        }
        new Thread(() -> {
            int[] semis = {0, 2, 4, 5, 7, 9, 11};
            List<ScoreModel.PNote> list = new ArrayList<>();
            for (int i = 0; i < notes.size(); i++) {
                ScoreModel.PNote n = new ScoreModel.PNote();
                n.start = i;
                n.dur = 1;
                n.syl = notes.get(i);
                n.midi = 60 + shift + semis[notes.get(i)];
                list.add(n);
            }
            double beatSec = 0.55;
            List<float[]> bufs = new ArrayList<>();
            bufs.add(VoiceSynth.renderVoice(list, voiceIndex, beatSec, notes.size()));
            short[] pcm = VoiceSynth.mixToPcm(bufs, Arrays.asList(1f));
            runOnUiThread(() -> songPlayer.play(pcm, VoiceSynth.SR));
        }).start();
    }

    private void updatePupitreSelection(int checkedId) {
        activeFemale = checkedId == R.id.rbSoprano || checkedId == R.id.rbAlto;
        if (checkedId == R.id.rbSoprano) {
            activeSongNotes = songSoprano;
            activeVoiceIndex = 0;
            activeOctaveMultiplier = 1.0;
            tvStaffHeader.setText("Partition : Pupitre SOPRANO (Clé de Sol)");
            currentClef = "𝄞";
            staffView.setNotes(activeSongNotes, false, currentClef);
        } else if (checkedId == R.id.rbAlto) {
            activeSongNotes = songAlto;
            activeVoiceIndex = 1;
            activeOctaveMultiplier = 1.0;
            tvStaffHeader.setText("Partition : Pupitre ALTO (Clé de Sol)");
            currentClef = "𝄞";
            staffView.setNotes(activeSongNotes, false, currentClef);
        } else if (checkedId == R.id.rbTenor) {
            activeSongNotes = songTenor;
            activeVoiceIndex = 2;
            activeOctaveMultiplier = 0.5;
            tvStaffHeader.setText("Partition : Pupitre TÉNOR (Clé de Sol octaviée)");
            currentClef = "𝄞";
            staffView.setNotes(activeSongNotes, false, currentClef);
        } else if (checkedId == R.id.rbBasse) {
            activeSongNotes = songBasse;
            activeVoiceIndex = 3;
            activeOctaveMultiplier = 0.5;
            tvStaffHeader.setText("Partition : Pupitre BASSE (Clé de Fa)");
            currentClef = "𝄢";
            staffView.setNotes(activeSongNotes, false, currentClef);
        }
    }

    private void setupSpeechRecognizer() {
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
        speechRecognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) {}
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float rmsdB) {}
            @Override public void onBufferReceived(byte[] buffer) {}
            @Override public void onEndOfSpeech() {}
            @Override public void onPartialResults(Bundle partialResults) {}
            @Override public void onEvent(int eventType, Bundle params) {}

            @Override
            public void onError(int error) {
                TextView targetTv = isSongModeVoice ? tvChantFeedback : tvExoFeedback;
                targetTv.setTextColor(Color.parseColor("#D64545"));
                String msg;
                switch (error) {
                    case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: msg = "🔒 Autorisation du micro manquante."; break;
                    case SpeechRecognizer.ERROR_NETWORK:
                    case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: msg = "📶 Pas de connexion : la reconnaissance vocale a besoin d'internet."; break;
                    case SpeechRecognizer.ERROR_NO_MATCH:
                    case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: msg = "❌ Rien entendu. Parlez plus fort, près du micro."; break;
                    case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: msg = "⏳ Micro occupé, réessayez dans un instant."; break;
                    default: msg = "❌ Voix non captée. Réessayez.";
                }
                targetTv.setText(msg);
            }

            @Override
            public void onResults(Bundle results) {
                ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (matches != null && !matches.isEmpty()) {
                    String spoken = matches.get(0).toLowerCase(Locale.FRENCH);
                    if (isSongModeVoice) {
                        evaluateSongReading(spoken);
                    } else {
                        evaluateSingleNote(spoken);
                    }
                }
            }
        });
    }

    private void startVoiceListening(TextView feedbackView) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            feedbackView.setTextColor(Color.parseColor("#D64545"));
            feedbackView.setText("Reconnaissance vocale absente. Installez ou activez l'application Google.");
            return;
        }
        if (!hasAudioPermission()) {
            pendingFeedbackView = feedbackView;
            feedbackView.setText("🎙️ Autorisez le micro pour continuer...");
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
            return;
        }
        if (tts != null) tts.stop();
        speechRecognizer.cancel();
        feedbackView.setTextColor(Color.parseColor("#2F6B4F"));
        feedbackView.setText("🎙️ Écoute en cours... Prononcez maintenant !");
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR");
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        speechRecognizer.startListening(intent);
    }

    private void evaluateSingleNote(String spoken) {
        scoreTotal++;
        String expected = NOTE_NAMES[currentTargetNote];
        boolean isMatch = spoken.contains(expected)
                || (expected.equals("do") && (spoken.contains("dos") || spoken.contains("d'eau")))
                || (expected.equals("ré") && (spoken.contains("raie") || spoken.contains("rey")))
                || (expected.equals("mi") && (spoken.contains("mis") || spoken.contains("mie")))
                || (expected.equals("sol") && (spoken.contains("sole") || spoken.contains("saul")))
                || (expected.equals("la") && (spoken.contains("là") || spoken.contains("las")))
                || (expected.equals("si") && (spoken.contains("six") || spoken.contains("scie")));

        if (isMatch) {
            scoreCorrect++;
            tvExoFeedback.setTextColor(Color.parseColor("#2E8B57"));
            tvExoFeedback.setText("✅ Bravo ! Vous avez dit « " + NOTE_DISPLAY[currentTargetNote] + " ».");
            SoundSynthesizer.playNote(currentTargetNote, 1.0, 450);
        } else {
            tvExoFeedback.setTextColor(Color.parseColor("#D64545"));
            tvExoFeedback.setText("❌ Entendu : « " + spoken + " ». La bonne note était : " + NOTE_DISPLAY[currentTargetNote]);
        }
        tvScore.setText("🔥 " + scoreCorrect + " / " + scoreTotal);
    }

    /** Transforme la phrase entendue en suite de notes (0=Do ... 6=Si), dans l'ordre. */
    static List<Integer> parseSpokenNotes(String spoken) {
        String n = Normalizer.normalize(spoken.toLowerCase(Locale.FRENCH), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^a-z]+", " ").trim();
        List<Integer> out = new ArrayList<>();
        if (n.isEmpty()) return out;
        for (String w : n.split(" ")) {
            int idx = wordToNote(w);
            if (idx >= 0) out.add(idx);
        }
        return out;
    }

    static int wordToNote(String w) {
        switch (w) {
            case "do": case "dos": case "dot": case "doh": case "deau": return 0;
            case "re": case "rai": case "raie": case "rey": case "rez": return 1;
            case "mi": case "mie": case "mis": case "mit": return 2;
            case "fa": case "fat": case "fas": return 3;
            case "sol": case "sole": case "saul": case "sols": return 4;
            case "la": case "las": case "lat": return 5;
            case "si": case "six": case "scie": case "ci": case "sis": return 6;
            default: return -1;
        }
    }

    /** Compte les notes justes, à la bonne place (alignement dans l'ordre, tolère un oubli ou un ajout). */
    static int countOrderedMatches(List<Integer> expected, List<Integer> got) {
        int[][] dp = new int[expected.size() + 1][got.size() + 1];
        for (int i = 1; i <= expected.size(); i++)
            for (int j = 1; j <= got.size(); j++)
                dp[i][j] = expected.get(i - 1).equals(got.get(j - 1))
                        ? dp[i - 1][j - 1] + 1 : Math.max(dp[i - 1][j], dp[i][j - 1]);
        return dp[expected.size()][got.size()];
    }

    private void evaluateSongReading(String spoken) {
        List<Integer> got = parseSpokenNotes(spoken);
        int total = activeSongNotes.size();
        int good = countOrderedMatches(activeSongNotes, got);
        StringBuilder detail = new StringBuilder();
        for (int i = 0; i < total; i++) {
            int exp = activeSongNotes.get(i);
            boolean ok = i < got.size() && got.get(i) == exp;
            detail.append(ok ? "✅" : "❌").append(NOTE_DISPLAY[exp]).append(" ");
        }
        StringBuilder heard = new StringBuilder();
        for (int g : got) heard.append(NOTE_DISPLAY[g]).append(" ");
        String verdict;
        int color;
        if (good == total && got.size() == total) { verdict = "🏆 Parfait ! " + good + "/" + total; color = Color.parseColor("#2E8B57"); }
        else if (good * 10 >= total * 7) { verdict = "👍 Presque ! " + good + "/" + total + " notes justes dans l'ordre"; color = Color.parseColor("#E08A1E"); }
        else { verdict = "❌ " + good + "/" + total + " notes justes. Réécoutez puis relisez."; color = Color.parseColor("#D64545"); }
        tvChantFeedback.setTextColor(color);
        tvChantFeedback.setText(verdict + "\nEntendu : " + (got.isEmpty() ? "« " + spoken + " »" : heard.toString().trim())
                + "\n" + detail.toString().trim());
        staffView.setNotes(activeSongNotes, true, currentClef);
    }

    @Override
    protected void onDestroy() {
        songPlayer.stop();
        if (importController != null) importController.release();
        if (settingsController != null) settingsController.release();
        if (speechRecognizer != null) {
            speechRecognizer.destroy();
        }
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }
}

package com.solfege.master;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import java.util.List;

/**
 * Écran « Règle » de la voix : mêmes réglages et mêmes valeurs que dans le fichier timbres
 * (Poncoe-timbres) : notes à prononcer, durée tenue de la note (50 à 100 %, 92 par défaut),
 * volume de la voix (0 à 100 %), écart de hauteur entre les notes (0 à 200 %) et
 * décalage voix / instrument (-300 à 300 ms, moins = voix avant), son du piano (11 sons) et volume du piano.
 * Le piano est celui de timbres ; la prononciation reste celle de la voix humaine de Sofa.
 */
public final class VoiceRegle {
    private VoiceRegle() {}

    public static final int NOTE_PCT_DEFAULT = 92;

    public static volatile int voiceVol = 100;   // 0..100
    public static volatile int contrast = 100;   // 0..200 : % d'écart de hauteur entre les notes
    public static volatile int offsetMs = 0;     // -300..300 : voix par rapport à l'instrument
    public static volatile int pianoVol = 80;    // 0..100 (0 = piano coupé), comme timbres
    public static volatile int timbre = 0;       // son du piano : index dans PianoSynth.TIMBRES
    public static final boolean[] selected = {true, true, true, true, true, true, true};

    public interface Done { void apply(int notePct, boolean notePctChanged); }

    public static void load(Context c) {
        SharedPreferences p = c.getSharedPreferences("solfege_prefs", Context.MODE_PRIVATE);
        voiceVol = Math.max(0, Math.min(100, p.getInt("regle_vol", 100)));
        contrast = Math.max(0, Math.min(200, p.getInt("regle_contrast", 100)));
        offsetMs = Math.max(-300, Math.min(300, p.getInt("regle_offset", 0)));
        pianoVol = Math.max(0, Math.min(100, p.getInt("regle_piano_vol", 80)));
        timbre = Math.max(0, Math.min(PianoSynth.TIMBRES.length - 1, p.getInt("regle_timbre", 0)));
        String sel = p.getString("regle_sel", "");
        if (sel.length() == selected.length) {
            for (int i = 0; i < selected.length; i++) selected[i] = sel.charAt(i) == '1';
        }
    }

    public static void save(Context c) {
        StringBuilder sel = new StringBuilder();
        for (boolean s : selected) sel.append(s ? '1' : '0');
        c.getSharedPreferences("solfege_prefs", Context.MODE_PRIVATE).edit()
                .putInt("regle_vol", voiceVol).putInt("regle_contrast", contrast)
                .putInt("regle_offset", offsetMs).putString("regle_sel", sel.toString())
                .putInt("regle_piano_vol", pianoVol).putInt("regle_timbre", timbre)
                .apply();
    }

    /** Hauteur (midi) de la note chantée : l'écart autour de la hauteur moyenne de la voix suit le réglage. */
    public static double pitch(int midi, double mean) {
        return mean + (midi - mean) * (contrast / 100.0);
    }

    /** Vrai si cette syllabe de solfège (0..6) doit être prononcée. */
    public static boolean spoken(int syl) {
        return syl < 0 || syl >= selected.length || selected[syl];
    }

    /** Retarde un son de {@code ms} millisecondes (silence ajouté devant). */
    public static float[] delay(float[] b, int ms) {
        if (ms <= 0 || b == null) return b;
        int n = (int) ((long) ms * VoiceSynth.SR / 1000);
        float[] out = new float[b.length + n];
        System.arraycopy(b, 0, out, n, b.length);
        return out;
    }

    /** Décalage positif : les voix arrivent après l'instrument. */
    public static void shiftVoices(List<float[]> bufs) {
        if (offsetMs <= 0) return;
        for (int i = 0; i < bufs.size(); i++) bufs.set(i, delay(bufs.get(i), offsetMs));
    }

    /** Décalage négatif : la voix arrive avant, donc c'est l'instrument (piano, grosse caisse) qui est retardé. */
    public static float[] shiftKick(float[] instrument) {
        return offsetMs < 0 ? delay(instrument, -offsetMs) : instrument;
    }

    // ------------------------------------------------------------ écran

    private static SeekBar slider(AppCompatActivity act, LinearLayout box, final String label,
                                  final int min, int max, int value, final String unit) {
        final TextView tv = new TextView(act);
        tv.setTextSize(16);
        tv.setPadding(0, dp(act, 14), 0, 0);
        tv.setText(label + " : " + value + unit);
        box.addView(tv);
        SeekBar sb = new SeekBar(act);
        sb.setMax(max - min);
        sb.setProgress(value - min);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                tv.setText(label + " : " + (p + min) + unit);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        box.addView(sb);
        return sb;
    }

    private static int dp(AppCompatActivity act, int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }

    public static void show(final AppCompatActivity act, final int notePct, final Done done) {
        ScrollView sv = new ScrollView(act);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(act, 20), dp(act, 10), dp(act, 20), dp(act, 10));
        sv.addView(box, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView t1 = new TextView(act);
        t1.setText("Notes à prononcer (quand la voix chante les notes)");
        t1.setTextSize(16);
        box.addView(t1);
        final CheckBox[] cbs = new CheckBox[HumanVoice.SOLFA.length];
        for (int i = 0; i < cbs.length; i++) {
            cbs[i] = new CheckBox(act);
            cbs[i].setText(HumanVoice.SOLFA[i]);
            cbs[i].setTextSize(16);
            cbs[i].setChecked(selected[i]);
            box.addView(cbs[i]);
        }

        TextView t3 = new TextView(act);
        t3.setText("\nSon du piano");
        t3.setTextSize(16);
        box.addView(t3);
        final android.widget.RadioGroup rgT = new android.widget.RadioGroup(act);
        rgT.setOrientation(android.widget.RadioGroup.VERTICAL);
        for (int i = 0; i < PianoSynth.TIMBRES.length; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(act);
            rb.setText(PianoSynth.TIMBRES[i]);
            rb.setTextSize(16);
            rb.setId(2000 + i);
            rgT.addView(rb);
        }
        rgT.check(2000 + timbre);
        box.addView(rgT);

        final int startNote = Math.max(50, Math.min(100, notePct));
        final SeekBar sNote = slider(act, box, "Durée tenue de la note (voix)", 50, 100, startNote, " %");
        final SeekBar sVol = slider(act, box, "Volume de la voix", 0, 100, voiceVol, " %");
        final SeekBar sPiano = slider(act, box, "Volume du piano (0 = coupé)", 0, 100, pianoVol, " %");
        final SeekBar sContrast = slider(act, box, "Écart de hauteur de la voix entre les notes", 0, 200, contrast, " %");
        final SeekBar sOffset = slider(act, box, "Décalage voix / instrument (moins = voix avant)", -300, 300, offsetMs, " ms");

        new AlertDialog.Builder(act)
                .setTitle("Règle")
                .setView(sv)
                .setPositiveButton("OK", (d, w) -> {
                    for (int i = 0; i < cbs.length; i++) selected[i] = cbs[i].isChecked();
                    voiceVol = sVol.getProgress();
                    contrast = sContrast.getProgress();
                    offsetMs = sOffset.getProgress() - 300;
                    pianoVol = sPiano.getProgress();
                    int tid = rgT.getCheckedRadioButtonId();
                    if (tid >= 2000 && tid < 2000 + PianoSynth.TIMBRES.length) timbre = tid - 2000;
                    save(act);
                    int np = sNote.getProgress() + 50;
                    done.apply(np, np != startNote);
                })
                .setNeutralButton("Valeurs de base", (d, w) -> {
                    for (int i = 0; i < selected.length; i++) selected[i] = true;
                    voiceVol = 100;
                    contrast = 100;
                    offsetMs = 0;
                    pianoVol = 80;
                    timbre = 0;
                    save(act);
                    done.apply(NOTE_PCT_DEFAULT, true);
                })
                .setNegativeButton("Annuler", null)
                .show();
    }
}

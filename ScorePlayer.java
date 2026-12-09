package com.solfege.master;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/**
 * Lecture d'un tampon PCM 16 bits mono en mode STREAM (écriture par petits blocs).
 * L'ancien mode STATIC demandait un seul buffer de plusieurs Mo pour un chant de 1-2 minutes :
 * sur beaucoup de téléphones la piste ne s'initialise pas et on n'entend rien.
 */
public final class ScorePlayer {
    private volatile AudioTrack track;
    private volatile Thread writer;
    private volatile boolean active = false;
    private volatile boolean writerDone = false;
    private volatile long startNs = 0;
    private int rate = 22050;
    private int frames = 0;

    /** Lance la lecture ; renvoie false si la sortie audio n'a pas pu être ouverte. */
    public synchronized boolean play(final short[] pcm, int sampleRate) {
        stop();
        if (pcm == null || pcm.length == 0) return false;
        rate = sampleRate;
        frames = pcm.length;
        final AudioTrack t;
        try {
            int min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) min = sampleRate;
            int buf = Math.max(min * 2, sampleRate);   // ~0,5 s de tampon (en octets)
            AudioFormat fmt = new AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            AudioAttributes attr = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            t = new AudioTrack(attr, fmt, buf, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
            if (t.getState() != AudioTrack.STATE_INITIALIZED) {
                try { t.release(); } catch (Exception ignored) { }
                return false;
            }
            try { t.setVolume(1.0f); } catch (Throwable ignored) { }
        } catch (Throwable e) {
            return false;
        }
        track = t;
        active = true;
        writerDone = false;
        startNs = System.nanoTime();
        Thread th = new Thread(() -> {
            try {
                t.play();
                int off = 0;
                while (active && track == t && off < pcm.length) {
                    int n = t.write(pcm, off, Math.min(4096, pcm.length - off));
                    if (n <= 0) break;
                    off += n;
                }
                if (active && track == t) t.stop();   // en mode STREAM, stop() laisse finir ce qui est écrit
            } catch (Throwable ignored) {
            } finally {
                writerDone = true;
            }
        }, "score-player");
        writer = th;
        th.start();
        return true;
    }

    /** Position de lecture en secondes, ou -1 si rien n'est en cours. */
    public double positionSec() {
        AudioTrack t = track;
        if (t == null) return -1;
        try {
            return t.getPlaybackHeadPosition() / (double) rate;
        } catch (Throwable e) {
            return -1;
        }
    }

    /** Vrai tant que le son n'est pas arrivé à la fin. */
    public boolean isPlaying() {
        AudioTrack t = track;
        if (t == null || !active) return false;
        try {
            if (t.getPlaybackHeadPosition() < frames - 1) {
                // sécurité : si l'écriture est finie et que le temps théorique est largement dépassé
                if (writerDone && (System.nanoTime() - startNs) / 1e9 > frames / (double) rate + 1.5) return false;
                return true;
            }
            return false;
        } catch (Throwable e) {
            return false;
        }
    }

    public synchronized void stop() {
        active = false;
        AudioTrack t = track;
        Thread th = writer;
        track = null;
        writer = null;
        if (t != null) {
            try { t.pause(); } catch (Throwable ignored) { }
            try { t.flush(); } catch (Throwable ignored) { }
        }
        if (th != null) {
            try { th.join(300); } catch (InterruptedException ignored) { }
        }
        if (t != null) {
            try { t.stop(); } catch (Throwable ignored) { }
            try { t.release(); } catch (Throwable ignored) { }
        }
    }
}

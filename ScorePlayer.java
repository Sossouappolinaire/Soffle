package com.solfege.master;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/** Lecture d'un tampon PCM 16 bits mono, avec suivi de la position de lecture. */
public final class ScorePlayer {
    private AudioTrack track;
    private int rate = 22050;
    private int frames = 0;

    public synchronized void play(short[] pcm, int sampleRate) {
        stop();
        if (pcm == null || pcm.length == 0) return;
        rate = sampleRate;
        frames = pcm.length;
        AudioFormat fmt = new AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build();
        AudioAttributes attr = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        track = new AudioTrack(attr, fmt, pcm.length * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE);
        track.write(pcm, 0, pcm.length);
        track.play();
    }

    /** Position de lecture en secondes, ou -1 si rien n'est en cours. */
    public synchronized double positionSec() {
        if (track == null) return -1;
        try {
            return track.getPlaybackHeadPosition() / (double) rate;
        } catch (Exception e) {
            return -1;
        }
    }

    /** Vrai tant que le son n'est pas arrivé à la fin. */
    public synchronized boolean isPlaying() {
        if (track == null) return false;
        try {
            return track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING
                    && track.getPlaybackHeadPosition() < frames;
        } catch (Exception e) {
            return false;
        }
    }

    public synchronized void stop() {
        if (track != null) {
            try { track.stop(); } catch (Exception ignored) { }
            try { track.release(); } catch (Exception ignored) { }
            track = null;
        }
    }
}

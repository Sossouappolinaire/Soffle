package com.solfege.master;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import java.util.List;

public class SoundSynthesizer {
    private static final double[] FREQS_BASE = {
        261.63, 293.66, 329.63, 349.23, 392.00, 440.00, 493.88
    };

    public static void playNote(final int noteIndex, final double octaveMultiplier, final int durationMs) {
        new Thread(() -> playToneSync(FREQS_BASE[noteIndex] * octaveMultiplier, durationMs)).start();
    }

    public static void playSequence(final List<Integer> notes, final double octaveMultiplier, final int durationMs) {
        new Thread(() -> {
            for (int idx : notes) {
                playToneSync(FREQS_BASE[idx] * octaveMultiplier, durationMs);
                try { Thread.sleep(60); } catch (InterruptedException ignored) {}
            }
        }).start();
    }

    private static void playToneSync(double freqHz, int durationMs) {
        int sampleRate = 44100;
        int numSamples = (durationMs * sampleRate) / 1000;
        short[] buffer = new short[numSamples];

        for (int i = 0; i < numSamples; i++) {
            double env = Math.min(1.0, i / 500.0) * Math.min(1.0, (numSamples - i) / 800.0);
            double sample = Math.sin(2.0 * Math.PI * i / (sampleRate / freqHz));
            buffer[i] = (short) (sample * 32767 * 0.6 * env);
        }

        AudioTrack track = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            .setAudioFormat(new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build())
            .setBufferSizeInBytes(buffer.length * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build();

        track.write(buffer, 0, buffer.length);
        track.play();
        try { Thread.sleep(durationMs + 30); } catch (InterruptedException ignored) {}
        track.release();
    }
}

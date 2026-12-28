package com.movieroom.app;

import android.Manifest;
import android.annotation.TargetApi;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.nio.ByteBuffer;

/** Listens to the sound other apps play (Android 10 and newer) and keeps a moment of it ready to send. */
final class MovieSound {
    static final int RATE = 48000;
    private static final int TEN_MS = RATE / 100 * 4;           // stereo, 16 bit
    private final byte[] ring = new byte[TEN_MS * 32];
    private int start, filled;
    private boolean flowing;
    private volatile boolean running = true;
    private final AudioRecord record;
    private final Thread thread;

    private MovieSound(AudioRecord r) {
        record = r;
        thread = new Thread(this::listen, "movie-sound");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    /** Null when this phone cannot share sound. The picture still works. */
    static MovieSound start(Context c, MediaProjection p) {
        if (Build.VERSION.SDK_INT < 29 || c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null;
        try {
            AudioRecord r = open(p);
            r.startRecording();
            if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) { r.release(); return null; }
            return new MovieSound(r);
        } catch (RuntimeException e) {
            Log.w("MovieRoom", "No movie sound", e);
            return null;
        }
    }

    @TargetApi(29)
    @SuppressWarnings("MissingPermission")
    private static AudioRecord open(MediaProjection p) {
        AudioPlaybackCaptureConfiguration what;
        try {
            what = movieSounds(p).excludeUid(Process.myUid()).build();   // leave out your partner's own voice
        } catch (RuntimeException e) {
            what = movieSounds(p).build();
        }
        AudioFormat f = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build();
        int size = Math.max(TEN_MS * 4, 2 * AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT));
        return new AudioRecord.Builder().setAudioFormat(f).setBufferSizeInBytes(size).setAudioPlaybackCaptureConfig(what).build();
    }

    @TargetApi(29)
    private static AudioPlaybackCaptureConfiguration.Builder movieSounds(MediaProjection p) {
        return new AudioPlaybackCaptureConfiguration.Builder(p)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN);
    }

    private void listen() {
        byte[] piece = new byte[TEN_MS];
        while (running) {
            int n = record.read(piece, 0, piece.length);
            if (n < 0) break;
            if (n > 0) add(piece, n);
        }
    }

    private synchronized void add(byte[] b, int n) {
        for (int i = 0; i < n; i++) ring[(start + filled + i) % ring.length] = b[i];
        filled += n;
        if (filled > TEN_MS * 20) {                             // running late: skip ahead, stay in step with the picture
            int skip = filled - TEN_MS * 6;
            start = (start + skip) % ring.length;
            filled -= skip;
        }
    }

    private synchronized boolean take(byte[] b) {
        if (!flowing && filled < TEN_MS * 4) return false;
        flowing = filled >= b.length;
        if (!flowing) return false;
        for (int i = 0; i < b.length; i++) b[i] = ring[(start + i) % ring.length];
        start = (start + b.length) % ring.length;
        filled -= b.length;
        return true;
    }

    /** Overwrites the whole buffer: with the movie's sound, or with silence. */
    static void fill(MovieSound s, ByteBuffer buffer) {
        byte[] b = new byte[buffer.capacity()];
        if (s != null) s.take(b);
        ByteBuffer d = buffer.duplicate();
        d.clear();
        d.put(b);
    }

    void stop() {
        running = false;
        try { record.stop(); } catch (IllegalStateException ignored) { }
        try { thread.join(500); } catch (InterruptedException ignored) { }
        record.release();
    }
}

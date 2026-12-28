package com.movieroom.app;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.Surface;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.CapturerObserver;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpParameters;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Sends the phone's screen and movie sound to the partner. The website carries the set-up messages
 * between the two phones; the picture and sound then go directly. Used from the main thread only.
 */
final class ScreenShare {
    private static final int LONGEST_SIDE = 1280;
    private static boolean ready;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final MediaProjection projection;
    private final ShareService.Listener out;
    private final DisplayManager displays;
    private final EglBase egl = EglBase.create();
    private final MovieSound sound;
    private final JavaAudioDeviceModule audioDevice;
    private final PeerConnectionFactory factory;
    private final VideoSource videoSource;
    private final AudioSource audioSource;
    private final VideoTrack video;
    private final AudioTrack audio;
    private final SurfaceTextureHelper frames;
    private final Surface surface;
    private final VirtualDisplay copy;
    private int width, height;
    private volatile long lastFrame;

    private PeerConnection pc;
    private int session;
    private boolean remoteReady, closed;
    private final List<IceCandidate> early = new ArrayList<>();

    ScreenShare(Context c, MediaProjection p, ShareService.Listener out, Runnable ended) {
        projection = p;
        this.out = out;
        displays = c.getSystemService(DisplayManager.class);
        if (!ready) {
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(c).createInitializationOptions());
            ready = true;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { ended.run(); }
        }, main);

        sound = MovieSound.start(c, projection);
        audioDevice = JavaAudioDeviceModule.builder(c)
                .setInputSampleRate(MovieSound.RATE).setUseStereoInput(true)
                .setUseHardwareAcousticEchoCanceler(false).setUseHardwareNoiseSuppressor(false)
                // The library listens to the mic here. We replace every bit of it with the movie's sound;
                // your voice goes separately through the website.
                .setAudioRecordDataCallback((format, channels, rate, buffer) -> MovieSound.fill(sound, buffer))
                .createAudioDeviceModule();
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(audioDevice)
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .createPeerConnectionFactory();

        videoSource = factory.createVideoSource(false);
        video = factory.createVideoTrack("screen", videoSource);
        MediaConstraints plain = new MediaConstraints();
        for (String k : new String[]{"googEchoCancellation", "googNoiseSuppression", "googAutoGainControl", "googHighpassFilter"})
            plain.mandatory.add(new MediaConstraints.KeyValuePair(k, "false"));
        audioSource = factory.createAudioSource(plain);
        audio = factory.createAudioTrack("movie-sound", audioSource);

        DisplayMetrics m = measure();
        frames = SurfaceTextureHelper.create("screen", egl.getEglBaseContext());
        frames.setTextureSize(width, height);
        surface = new Surface(frames.getSurfaceTexture());
        CapturerObserver observer = videoSource.getCapturerObserver();
        observer.onCapturerStarted(true);
        frames.startListening(f -> {
            // About 30 pictures a second is plenty for a movie, and keeps the phone cooler.
            if (f.getTimestampNs() - lastFrame < 28_000_000L) return;
            lastFrame = f.getTimestampNs();
            observer.onFrameCaptured(f);
        });
        copy = projection.createVirtualDisplay("Movie Room", width, height, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, main);
        displays.registerDisplayListener(turned, main);
    }

    boolean hasSound() { return sound != null; }

    // ---- follow the phone when it turns
    private DisplayMetrics measure() {
        DisplayMetrics m = new DisplayMetrics();
        displays.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m);
        float k = Math.min(1f, (float) LONGEST_SIDE / Math.max(m.widthPixels, m.heightPixels));
        width = Math.max(16, (int) (m.widthPixels * k) & ~15);
        height = Math.max(16, (int) (m.heightPixels * k) & ~15);
        return m;
    }

    private final DisplayManager.DisplayListener turned = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { }
        @Override public void onDisplayRemoved(int id) { }
        @Override public void onDisplayChanged(int id) {
            if (id != Display.DEFAULT_DISPLAY || closed) return;
            int w = width, h = height;
            DisplayMetrics m = measure();
            if (w == width && h == height) return;
            frames.setTextureSize(width, height);
            copy.resize(width, height, m.densityDpi);
        }
    };

    private void refresh() {
        if (closed) return;
        lastFrame = 0;
        frames.forceFrame();
    }

    // ---- connection to the partner
    void offer(String iceServers) {
        if (closed) return;
        hangUp();
        final int me = ++session;
        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(servers(iceServers));
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        final PeerConnection p = factory.createPeerConnection(config, new Watcher(me));
        if (p == null) return;
        pc = p;
        p.addTrack(video, Collections.singletonList("movie"));
        if (sound != null) p.addTrack(audio, Collections.singletonList("movie"));
        MediaConstraints sendOnly = new MediaConstraints();
        p.createOffer(new Step() {
            @Override public void onCreateSuccess(SessionDescription d) {
                p.setLocalDescription(new Step(), d);
                send(me, "offer", "sdp", d.description);
            }
        }, sendOnly);
    }

    void signal(String json) {
        try {
            JSONObject o = new JSONObject(json);
            if (pc == null || o.getInt("n") != session) return;
            if ("answer".equals(o.getString("t"))) {
                final PeerConnection p = pc;
                p.setRemoteDescription(new Step() {
                    @Override public void onSetSuccess() {
                        main.post(() -> {
                            if (pc != p) return;
                            remoteReady = true;
                            for (IceCandidate c : early) p.addIceCandidate(c);
                            early.clear();
                        });
                    }
                }, new SessionDescription(SessionDescription.Type.ANSWER, o.getString("sdp")));
            } else if ("ice".equals(o.getString("t"))) {
                JSONObject c = o.getJSONObject("c");
                IceCandidate ice = new IceCandidate(c.optString("sdpMid", "0"), c.optInt("sdpMLineIndex"), c.getString("candidate"));
                if (remoteReady) pc.addIceCandidate(ice); else early.add(ice);
            }
        } catch (JSONException e) { Log.w("MovieRoom", "Bad message", e); }
    }

    private static List<PeerConnection.IceServer> servers(String json) {
        List<PeerConnection.IceServer> list = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject s = a.getJSONObject(i);
                List<String> urls = new ArrayList<>();
                JSONArray many = s.optJSONArray("urls");
                if (many == null) urls.add(s.getString("urls"));
                else for (int j = 0; j < many.length(); j++) urls.add(many.getString(j));
                PeerConnection.IceServer.Builder b = PeerConnection.IceServer.builder(urls);
                if (s.has("username")) b.setUsername(s.getString("username"));
                if (s.has("credential")) b.setPassword(s.getString("credential"));
                list.add(b.createIceServer());
            }
        } catch (JSONException | IllegalArgumentException e) { Log.w("MovieRoom", "Bad server list", e); }
        return list;
    }

    private void send(int n, String type, String key, Object value) {
        try { out.on(MainActivity.event(type).put("n", n).put(key, value)); } catch (JSONException ignored) { }
    }

    private void tune(PeerConnection p) {
        for (RtpSender s : p.getSenders()) {
            if (s.track() == null || !"video".equals(s.track().kind())) continue;
            RtpParameters r = s.getParameters();
            for (RtpParameters.Encoding e : r.encodings) { e.maxBitrateBps = 4_000_000; e.maxFramerate = 30; }
            s.setParameters(r);
        }
    }

    private void hangUp() {
        remoteReady = false;
        early.clear();
        if (pc != null) { PeerConnection p = pc; pc = null; p.dispose(); }
    }

    void close() {
        if (closed) return;
        closed = true;
        displays.unregisterDisplayListener(turned);
        hangUp();
        copy.release();
        frames.stopListening();
        videoSource.getCapturerObserver().onCapturerStopped();
        frames.dispose();
        surface.release();
        video.dispose();
        audio.dispose();
        videoSource.dispose();
        audioSource.dispose();
        factory.dispose();
        audioDevice.release();
        if (sound != null) sound.stop();
        projection.stop();
        egl.release();
    }

    private final class Watcher implements PeerConnection.Observer {
        private final int me;
        Watcher(int me) { this.me = me; }
        @Override public void onIceCandidate(IceCandidate c) {
            try {
                send(me, "ice", "c", new JSONObject().put("candidate", c.sdp).put("sdpMid", c.sdpMid).put("sdpMLineIndex", c.sdpMLineIndex));
            } catch (JSONException ignored) { }
        }
        @Override public void onConnectionChange(PeerConnection.PeerConnectionState s) {
            if (s != PeerConnection.PeerConnectionState.CONNECTED) return;
            main.post(() -> {
                if (me != session || pc == null) return;
                tune(pc);
                // A still screen sends nothing new, so push the current picture a few times.
                for (int wait : new int[]{0, 700, 2000, 4000}) main.postDelayed(ScreenShare.this::refresh, wait);
            });
        }
        @Override public void onSignalingChange(PeerConnection.SignalingState s) { }
        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) { }
        @Override public void onIceConnectionReceivingChange(boolean b) { }
        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) { }
        @Override public void onIceCandidatesRemoved(IceCandidate[] c) { }
        @Override public void onAddStream(MediaStream s) { }
        @Override public void onRemoveStream(MediaStream s) { }
        @Override public void onDataChannel(DataChannel d) { }
        @Override public void onRenegotiationNeeded() { }
        @Override public void onAddTrack(RtpReceiver r, MediaStream[] s) { }
    }

    private static class Step implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription d) { }
        @Override public void onSetSuccess() { }
        @Override public void onCreateFailure(String e) { Log.e("MovieRoom", "Create: " + e); }
        @Override public void onSetFailure(String e) { Log.e("MovieRoom", "Set: " + e); }
    }
}

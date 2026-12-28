package com.movieroom.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Shows the Movie Room website, and gives it the one thing a phone browser cannot do: share the screen. */
public class MainActivity extends Activity {
    private static final int ASK_SCREEN = 1, ASK_MIC = 2;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private PermissionRequest waitingForMic;

    /** Android tells a page it is hidden when you open another app, which would slow the call down. */
    private static final class CallWebView extends WebView {
        CallWebView(Activity a) { super(a); }
        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(View.VISIBLE);
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new CallWebView(this);
        web.setBackgroundColor(0xFF000E11);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        web.addJavascriptInterface(new Bridge(), "MovieRoomApp");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (ours(r.getUrl())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl())); } catch (Exception ignored) { }
                return true;
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) showProblem("Could not open Movie Room. Check your internet.");
            }
            @Override public void onReceivedHttpError(WebView v, WebResourceRequest r, android.webkit.WebResourceResponse e) {
                if (r.isForMainFrame()) showProblem("The Movie Room website is not online yet. Turn on GitHub Pages, then try again.");
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest r) { main.post(() -> giveMic(r)); }
        });
        setContentView(web);
        ShareService.listener = e -> main.post(() -> tellPage(e));
        web.loadUrl(BuildConfig.SITE_URL);
    }

    private static boolean ours(Uri u) {
        return "https".equals(u.getScheme()) && Uri.parse(BuildConfig.SITE_URL).getHost().equals(u.getHost());
    }

    private void showProblem(String text) {
        web.loadDataWithBaseURL(null, "<body style='background:#000e11;color:#fdeacb;font:20px sans-serif;text-align:center;padding:20vh 24px'>"
                + text + "<p><a style='color:#ffd06a' href='" + BuildConfig.SITE_URL + "'>Try again</a></p>", "text/html", "utf-8", null);
    }

    // ---- microphone
    private boolean micAllowed() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void giveMic(PermissionRequest r) {
        boolean onlyMic = r.getResources().length == 1 && PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r.getResources()[0]);
        if (!onlyMic || !ours(r.getOrigin())) { r.deny(); return; }
        if (micAllowed()) { r.grant(r.getResources()); return; }
        waitingForMic = r;
        askMic();
    }

    private void askMic() {
        List<String> p = new ArrayList<>();
        p.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS);
        requestPermissions(p.toArray(new String[0]), ASK_MIC);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        PermissionRequest r = waitingForMic;
        waitingForMic = null;
        if (r == null) return;
        if (micAllowed()) r.grant(r.getResources()); else r.deny();
    }

    // ---- screen sharing
    private void askScreen() {
        MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
        Intent ask = Build.VERSION.SDK_INT >= 34
                ? m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : m.createScreenCaptureIntent();
        startActivityForResult(ask, ASK_SCREEN);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != ASK_SCREEN) return;
        if (result != RESULT_OK || data == null) { tellPage(event("denied")); return; }
        // A short wait, so Android counts Movie Room as open again before the service starts.
        main.postDelayed(() -> {
            Intent start = new Intent(this, ShareService.class).setAction(ShareService.START)
                    .putExtra("result", result).putExtra("data", data);
            try { startForegroundService(start); } catch (RuntimeException e) { tellPage(event("denied")); }
        }, 400);
    }

    static JSONObject event(String type) {
        JSONObject o = new JSONObject();
        try { o.put("t", type); } catch (JSONException ignored) { }
        return o;
    }

    private void tellPage(JSONObject e) {
        if (web != null) web.evaluateJavascript("window.movieRoom&&window.movieRoom(" + e.toString().replace("\u2028", "").replace("\u2029", "") + ")", null);
    }

    /** What the website can ask the app to do. */
    private final class Bridge {
        @JavascriptInterface public void share() { main.post(MainActivity.this::askScreen); }
        @JavascriptInterface public void offer(String iceServers) { main.post(() -> { if (ShareService.sharing != null) ShareService.sharing.offer(iceServers); }); }
        @JavascriptInterface public void signal(String json) { main.post(() -> { if (ShareService.sharing != null) ShareService.sharing.signal(json); }); }
        @JavascriptInterface public void stop() { main.post(() -> stopService(new Intent(MainActivity.this, ShareService.class))); }
        @JavascriptInterface public void sideways() {
            main.post(() -> {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
            });
        }
        @JavascriptInterface public void sendLink(String text) {
            main.post(() -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Send the room link")));
        }
    }

    /** Back only hides Movie Room, so the room stays open. */
    @Override public void onBackPressed() { moveTaskToBack(true); }

    @Override protected void onDestroy() {
        stopService(new Intent(this, ShareService.class));
        ShareService.listener = null;
        WebView w = web;
        web = null;
        w.destroy();
        super.onDestroy();
    }
}

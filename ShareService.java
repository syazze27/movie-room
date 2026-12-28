package com.movieroom.app;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import org.json.JSONObject;

/** Android only allows screen sharing while a notification like this one is showing. */
public class ShareService extends Service {
    static final String START = "start", STOP = "stop";
    interface Listener { void on(JSONObject event); }
    static Listener listener;
    static ScreenShare sharing;

    static void tell(JSONObject e) { if (listener != null) listener.on(e); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i == null || !START.equals(i.getAction())) { stopSelf(); return START_NOT_STICKY; }
        try {
            showNotification();
            Intent data = Build.VERSION.SDK_INT >= 33 ? i.getParcelableExtra("data", Intent.class) : i.getParcelableExtra("data");
            MediaProjection p = getSystemService(MediaProjectionManager.class).getMediaProjection(i.getIntExtra("result", Activity.RESULT_CANCELED), data);
            if (sharing != null) sharing.close();
            sharing = new ScreenShare(getApplicationContext(), p, ShareService::tell, this::stopSelf);
            tell(MainActivity.event("started").put("sound", sharing.hasSound()));
        } catch (Exception e) {
            Log.e("MovieRoom", "Could not share the screen", e);
            tell(MainActivity.event("denied"));
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void showNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("share", "Screen sharing", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, ShareService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "share")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Movie Room is sharing your screen")
                .setContentText("Your partner can see everything on your screen.")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop sharing", stop).build())
                .setOngoing(true).build();
        if (Build.VERSION.SDK_INT < 29) { startForeground(1, n); return; }
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        boolean mic = Build.VERSION.SDK_INT >= 30 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        try {
            startForeground(1, n, mic ? type | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : type);
        } catch (SecurityException e) {
            startForeground(1, n, type);
        }
    }

    @Override public void onDestroy() {
        if (sharing != null) { sharing.close(); sharing = null; tell(MainActivity.event("stopped")); }
        super.onDestroy();
    }
}

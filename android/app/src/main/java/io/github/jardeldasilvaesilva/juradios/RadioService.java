package io.github.jardeldasilvaesilva.juradios;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Serviço em primeiro plano do Ju Rádios: notificação de mídia fixa com
 * Pausar/Tocar e Fechar, MediaSession (controles do sistema/fone) e
 * wake lock parcial enquanto a pessoa quer ouvir (tocando ou
 * reconectando). O áudio mora na WebView; os botões chamam
 * window.__juRadioPlay/__juRadioPause/__juRadioStop na página, e um vigia
 * chama window.__juRadioWatchdog a cada 15s com a tela apagada, quando o
 * temporizador da página pode atrasar. Só para no pausar/fechar dela.
 */
public class RadioService extends Service {
    static final String ACTION_UPDATE = "juradios.UPDATE";
    static final String ACTION_TOGGLE = "juradios.TOGGLE";
    static final String ACTION_STOP = "juradios.STOP";
    private static final String CHANNEL = "ju_radios";
    private static final int NOTIF_ID = 77;

    private MediaSession session;
    private PowerManager.WakeLock wake;
    private String name = "Ju Rádios";
    private boolean playing = false; // desejo da pessoa, vindo da página
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (!playing) return;
            if (MainActivity.instance != null)
                MainActivity.instance.js(
                    "window.__juRadioWatchdog&&window.__juRadioWatchdog()");
            handler.postDelayed(this, 15000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Ju Rádios tocando", NotificationManager.IMPORTANCE_LOW));
        }
        session = new MediaSession(this, "JuRadios");
        session.setCallback(new MediaSession.Callback() {
            // Explícito, nunca alternar: pausa do sistema/fone é desejo de
            // pausar; play é desejo de tocar. Alternar dessincronizava.
            @Override public void onPlay() { jsPlay(); }
            @Override public void onPause() { jsPause(); }
            @Override public void onStop() { stopAll(); }
        });
        session.setActive(true);
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null) wake = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "juradios:stream");
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null ? intent.getAction() : null;
        if (ACTION_TOGGLE.equals(a)) { toggle(); return START_STICKY; }
        if (ACTION_STOP.equals(a)) { stopAll(); return START_NOT_STICKY; }
        if (intent != null) {
            String n = intent.getStringExtra("name");
            if (n != null && !n.isEmpty()) name = n;
            playing = intent.getBooleanExtra("playing", playing);
        }
        show();
        return START_STICKY;
    }

    private void toggle() { // botão da notificação, conforme o desejo atual
        if (playing) jsPause(); else jsPlay();
    }

    private void jsPlay() {
        if (MainActivity.instance != null)
            MainActivity.instance.js("window.__juRadioPlay&&window.__juRadioPlay()");
    }

    private void jsPause() {
        if (MainActivity.instance != null)
            MainActivity.instance.js("window.__juRadioPause&&window.__juRadioPause()");
    }

    private void stopAll() {
        handler.removeCallbacks(watchdog);
        if (MainActivity.instance != null)
            MainActivity.instance.js("window.__juRadioStop&&window.__juRadioStop()");
        playing = false;
        if (wake != null && wake.isHeld()) wake.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private PendingIntent pi(String action, int code) {
        Intent i = new Intent(this, RadioService.class).setAction(action);
        int f = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return PendingIntent.getService(this, code, i, f);
    }

    private void show() {
        session.setMetadata(new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, name)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Ju Rádios by Jardel")
            .build());
        session.setPlaybackState(new PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_STOP)
            .setState(playing ? PlaybackState.STATE_PLAYING
                              : PlaybackState.STATE_PAUSED,
                      PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .build());
        // Wake lock e vigia seguem o desejo: reconectando também precisa
        // de CPU acordada, senão a reconexão dorme junto com a tela.
        if (playing && wake != null && !wake.isHeld()) wake.acquire(6 * 60 * 60 * 1000L);
        if (!playing && wake != null && wake.isHeld()) wake.release();
        handler.removeCallbacks(watchdog);
        if (playing) handler.postDelayed(watchdog, 15000);

        Intent open = new Intent(this, MainActivity.class)
            .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int f = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL)
            : new Notification.Builder(this);
        Notification n = b
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(name)
            .setContentText(playing ? "● Ao vivo — Ju Rádios (reconecta sozinha)"
                                    : "Pausado — Ju Rádios")
            .setContentIntent(PendingIntent.getActivity(this, 0, open, f))
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(new Notification.Action.Builder(
                playing ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play,
                playing ? "Pausar" : "Tocar", pi(ACTION_TOGGLE, 1)).build())
            .addAction(new Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Fechar", pi(ACTION_STOP, 2)).build())
            .setStyle(new Notification.MediaStyle()
                .setMediaSession(session.getSessionToken())
                .setShowActionsInCompactView(0, 1))
            .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(watchdog);
        if (wake != null && wake.isHeld()) wake.release();
        if (session != null) { session.setActive(false); session.release(); }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}

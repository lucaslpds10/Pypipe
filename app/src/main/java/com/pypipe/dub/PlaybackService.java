package com.pypipe.dub;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.core.app.NotificationCompat;
import androidx.media.app.NotificationCompat.MediaStyle;

public class PlaybackService extends Service {

    public static final String CHANNEL_ID = "pypipe_dub_media_v7";
    public static final int NOTIF_ID = 1057;

    public static final String ACTION_TOGGLE = "com.pypipe.dub.ACTION_TOGGLE";
    public static final String ACTION_REWIND = "com.pypipe.dub.ACTION_REWIND";
    public static final String ACTION_FORWARD = "com.pypipe.dub.ACTION_FORWARD";
    public static final String ACTION_STOP = "com.pypipe.dub.ACTION_STOP";

    public interface MediaActionListener {
        void onMediaAction(String action);
    }

    private static volatile MediaActionListener actionListener;

    public static void setActionListener(MediaActionListener listener) {
        actionListener = listener;
    }

    private PowerManager.WakeLock wakeLock;
    private MediaSessionCompat mediaSession;
    private String currentTitle = "PyPipe Dub";
    private String currentChannel = "Reproduzindo em segundo plano";
    private boolean isPlaying = true;
    private long currentPosMs = 0;
    private long durationMs = 0;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        acquireWakeLock();
        initMediaSession();
    }

    private void initMediaSession() {
        mediaSession = new MediaSessionCompat(this, "PyPipeDubSession");
        mediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override
            public void onPlay() {
                dispatchAction("play");
            }

            @Override
            public void onPause() {
                dispatchAction("pause");
            }

            @Override
            public void onSkipToPrevious() {
                dispatchAction("rewind");
            }

            @Override
            public void onSkipToNext() {
                dispatchAction("forward");
            }

            @Override
            public void onRewind() {
                dispatchAction("rewind");
            }

            @Override
            public void onFastForward() {
                dispatchAction("forward");
            }

            @Override
            public void onStop() {
                dispatchAction("stop");
            }
        });
        mediaSession.setActive(true);
    }

    private void dispatchAction(String action) {
        MediaActionListener l = actionListener;
        if (l != null) {
            l.onMediaAction(action);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            String act = intent.getAction();
            if (ACTION_TOGGLE.equals(act)) {
                dispatchAction("toggle");
                return START_STICKY;
            } else if (ACTION_REWIND.equals(act)) {
                dispatchAction("rewind");
                return START_STICKY;
            } else if (ACTION_FORWARD.equals(act)) {
                dispatchAction("forward");
                return START_STICKY;
            } else if (ACTION_STOP.equals(act)) {
                dispatchAction("stop");
                stopSelf();
                return START_NOT_STICKY;
            }
        }

        if (intent != null) {
            if (intent.hasExtra("title")) {
                String t = intent.getStringExtra("title");
                if (t != null && !t.trim().isEmpty()) currentTitle = t;
            }
            if (intent.hasExtra("channel")) {
                String c = intent.getStringExtra("channel");
                if (c != null && !c.trim().isEmpty()) currentChannel = c;
            }
            if (intent.hasExtra("playing")) {
                isPlaying = intent.getBooleanExtra("playing", true);
            }
            if (intent.hasExtra("posMs")) {
                currentPosMs = intent.getLongExtra("posMs", 0);
            }
            if (intent.hasExtra("durMs")) {
                durationMs = intent.getLongExtra("durMs", 0);
            }
        }

        updateMediaSessionState();
        Notification notif = buildNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, notif);
        }
        return START_STICKY;
    }

    private void updateMediaSessionState() {
        if (mediaSession == null) return;
        MediaMetadataCompat.Builder meta = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentChannel);
        if (durationMs > 0) {
            meta.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs);
        }
        mediaSession.setMetadata(meta.build());

        long actions = PlaybackStateCompat.ACTION_PLAY
                | PlaybackStateCompat.ACTION_PAUSE
                | PlaybackStateCompat.ACTION_PLAY_PAUSE
                | PlaybackStateCompat.ACTION_REWIND
                | PlaybackStateCompat.ACTION_FAST_FORWARD
                | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                | PlaybackStateCompat.ACTION_STOP;

        int state = isPlaying ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED;
        PlaybackStateCompat playbackState = new PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, currentPosMs, isPlaying ? 1.0f : 0.0f)
                .build();
        mediaSession.setPlaybackState(playbackState);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "PyPipe Dub — Mini Player",
                    NotificationManager.IMPORTANCE_LOW
            );
            ch.setDescription("Mini player na tela de bloqueio e reprodução em segundo plano");
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }
    }

    private PendingIntent makeServiceAction(String action, int reqCode) {
        Intent i = new Intent(this, PlaybackService.class);
        i.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getService(this, reqCode, i, flags);
    }

    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        int playPauseIcon = isPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play;
        String playPauseLabel = isPlaying ? "Pausar" : "Tocar";

        MediaStyle style = new MediaStyle()
                .setMediaSession(mediaSession.getSessionToken())
                .setShowActionsInCompactView(0, 1, 2);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(currentTitle)
                .setContentText(currentChannel)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(contentIntent)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(isPlaying)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_media_rew, "-10s", makeServiceAction(ACTION_REWIND, 1))
                .addAction(playPauseIcon, playPauseLabel, makeServiceAction(ACTION_TOGGLE, 2))
                .addAction(android.R.drawable.ic_media_ff, "+10s", makeServiceAction(ACTION_FORWARD, 3))
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Fechar", makeServiceAction(ACTION_STOP, 4))
                .setStyle(style)
                .build();
    }

    private void acquireWakeLock() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null && (wakeLock == null || !wakeLock.isHeld())) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PyPipeDub::PlaybackWakeLock");
            wakeLock.acquire();
        }
    }

    @Override
    public void onDestroy() {
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        stopForeground(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

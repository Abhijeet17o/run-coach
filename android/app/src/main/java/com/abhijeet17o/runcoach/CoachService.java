package com.abhijeet17o.runcoach;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import androidx.core.app.NotificationCompat;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Keeps the run/walk timer going with the screen off or another app open.
 * It plays the cues itself, ducks the music for a moment, and shows a notification
 * with a countdown and Pause / End buttons.
 */
public class CoachService extends Service {
    static final String A_SET = "com.abhijeet17o.runcoach.SET";
    static final String A_PAUSE = "com.abhijeet17o.runcoach.PAUSE";
    static final String A_END = "com.abhijeet17o.runcoach.END";
    static final String A_PLAY = "com.abhijeet17o.runcoach.PLAY";
    private static final String CH = "coach";
    private static final int ID = 1, ID_DONE = 2, SR = 22050;
    private static final double FADE = 0.04;

    // state the page can read (written on the main thread, read from the plugin thread)
    static volatile boolean active = false, paused = false, ended = false, stopped = false;
    static volatile double pausedAt = 0, finalAt = 0;
    static volatile long t0Ms = 0;

    static double elapsed() {
        return paused ? pausedAt : (System.currentTimeMillis() - t0Ms) / 1000.0;
    }

    private static class Session {
        double len;
        boolean sound = true;
        double[] cueAt;
        String[] cueKind;
        double[] phStart, phEnd;
        String[] phName, phRound, phNext;
    }

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Map<String, short[]> pcm = new HashMap<>();
    private final Runnable fire = this::onFire;
    private Session s;
    private int next = 0;
    private PowerManager.WakeLock wl;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationChannel c = new NotificationChannel(CH, "Run timer", NotificationManager.IMPORTANCE_LOW);
        c.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(c);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        String a = i == null ? null : i.getAction();
        if (a == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        switch (a) {
            case A_SET:
                set(i.getStringExtra("cfg"));
                break;
            case A_PAUSE:
                if (!active || s == null) {
                    stopSelf();
                    break;
                }
                if (paused) {
                    paused = false;
                    t0Ms = System.currentTimeMillis() - (long) (pausedAt * 1000);
                } else {
                    pausedAt = elapsed();
                    paused = true;
                }
                next = firstCue(elapsed());
                update();
                reschedule();
                break;
            case A_END:
                if (active) {
                    stopped = true;
                    finalAt = elapsed();
                }
                endSession();
                break;
            case A_PLAY:
                play(i.getStringExtra("kind"));
                if (!active) h.postDelayed(() -> { if (!active) stopSelf(); }, 3000);
                break;
            default:
                break;
        }
        return START_NOT_STICKY;
    }

    private void set(String cfg) {
        try {
            JSONObject o = new JSONObject(cfg);
            Session n = new Session();
            n.len = o.getDouble("len");
            n.sound = o.optBoolean("sound", true);
            JSONArray cues = o.getJSONArray("cues");
            n.cueAt = new double[cues.length()];
            n.cueKind = new String[cues.length()];
            for (int k = 0; k < cues.length(); k++) {
                JSONArray c = cues.getJSONArray(k);
                n.cueAt[k] = c.getDouble(0);
                n.cueKind[k] = c.getString(1);
            }
            JSONArray ph = o.getJSONArray("phases");
            int m = ph.length();
            n.phStart = new double[m];
            n.phEnd = new double[m];
            n.phName = new String[m];
            n.phRound = new String[m];
            n.phNext = new String[m];
            for (int k = 0; k < m; k++) {
                JSONArray p = ph.getJSONArray(k);
                n.phStart[k] = p.getDouble(0);
                n.phEnd[k] = p.getDouble(1);
                n.phName[k] = p.getString(2);
                n.phRound[k] = p.getString(3);
                n.phNext[k] = p.getString(4);
            }
            double at = o.optDouble("at", 0);
            s = n;
            ended = false;
            stopped = false;
            paused = o.optBoolean("paused", false);
            pausedAt = at;
            t0Ms = System.currentTimeMillis() - (long) (at * 1000);
            active = true;
            getSystemService(NotificationManager.class).cancel(ID_DONE);
            next = firstCue(at);
            if (wl == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "runcoach:timer");
            }
            if (!wl.isHeld()) wl.acquire(4 * 60 * 60 * 1000L);
            Notification note = build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(ID, note);
            }
            reschedule();
        } catch (Exception e) {
            // Android insists the service shows a notification once it was started this way
            active = false;
            try {
                Notification n = new NotificationCompat.Builder(this, CH)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Run coach")
                    .build();
                startForeground(ID, n);
            } catch (Exception ignored) {
            }
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private int firstCue(double e) {
        int k = 0;
        while (k < s.cueAt.length && s.cueAt[k] < e - 0.25) k++;
        return k;
    }

    private void reschedule() {
        h.removeCallbacks(fire);
        if (!active || paused || s == null || next >= s.cueAt.length) return;
        long d = (long) ((s.cueAt[next] - elapsed()) * 1000);
        h.postDelayed(fire, Math.max(0, d));
    }

    private void onFire() {
        if (!active || s == null) return;
        double e = elapsed();
        while (next < s.cueAt.length && s.cueAt[next] <= e + 0.05) {
            double late = e - s.cueAt[next];
            String k = s.cueKind[next];
            next++;
            if (late < 2.0 || k.equals("end")) cue(k);
            if (k.equals("end")) {
                finish();
                return;
            }
        }
        update();
        reschedule();
    }

    private void cue(String k) {
        if (!s.sound) return;
        play(k);
        if (k.equals("tick") || k.equals("end")) return;
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                long[] p = k.equals("run") ? new long[] {0, 300, 100, 300, 100, 300} : new long[] {0, 700};
                v.vibrate(VibrationEffect.createWaveform(p, -1));
            }
        } catch (Exception ignored) {
        }
    }

    /** The session reached its end by itself. */
    private void finish() {
        ended = true;
        finalAt = s.len;
        active = false;
        h.removeCallbacks(fire);
        if (wl != null && wl.isHeld()) wl.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification done = new NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(0xFFE85400)
            .setContentTitle("Session finished")
            .setContentText("Open Run coach to save this run.")
            .setAutoCancel(true)
            .setContentIntent(content)
            .build();
        getSystemService(NotificationManager.class).notify(ID_DONE, done);
        h.postDelayed(this::stopSelf, 3000);
    }

    private void endSession() {
        active = false;
        h.removeCallbacks(fire);
        if (wl != null && wl.isHeld()) wl.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        active = false;
        h.removeCallbacks(fire);
        if (wl != null && wl.isHeld()) wl.release();
        super.onDestroy();
    }

    private void update() {
        if (active && s != null) getSystemService(NotificationManager.class).notify(ID, build());
    }

    private int phaseAt(double e) {
        for (int k = 0; k < s.phEnd.length; k++) if (e < s.phEnd[k]) return k;
        return s.phEnd.length - 1;
    }

    private PendingIntent action(String a, int code) {
        Intent i = new Intent(this, CoachService.class).setAction(a);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification build() {
        double e = elapsed();
        int k = phaseAt(e);
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String name = s.phName[k];
        String text = s.phRound[k];
        if (!s.phNext[k].isEmpty()) text = text.isEmpty() ? s.phNext[k] : text + "  \u00b7  " + s.phNext[k];
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(0xFFE85400)
            .setContentTitle(paused ? name + " (paused)" : name)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(content)
            .addAction(0, paused ? "Resume" : "Pause", action(A_PAUSE, 1))
            .addAction(0, "End", action(A_END, 2));
        if (paused) {
            b.setShowWhen(false);
        } else {
            b.setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setWhen(System.currentTimeMillis() + (long) ((s.phEnd[k] - e) * 1000));
        }
        return b.build();
    }

    // ---- sound -------------------------------------------------------------------------

    private void play(String kind) {
        if (kind == null) kind = "tick";
        try {
            final String key = kind;
            short[] d = pcm.get(key);
            if (d == null) {
                d = synth(key);
                pcm.put(key, d);
            }
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            AudioAttributes aa = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
            // ask other apps to turn their music down while the cue plays, then back up
            final AudioFocusRequest fr = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(aa)
                .setOnAudioFocusChangeListener(change -> { })
                .build();
            am.requestAudioFocus(fr);
            final AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(aa)
                .setAudioFormat(new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SR)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build())
                .setBufferSizeInBytes(d.length * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build();
            t.write(d, 0, d.length);
            t.play();
            final AudioManager amf = am;
            h.postDelayed(() -> {
                try {
                    t.stop();
                } catch (Exception ignored) {
                }
                t.release();
                amf.abandonAudioFocusRequest(fr);
            }, d.length * 1000L / SR + 300);
        } catch (Exception ignored) {
        }
    }

    private static double[][] tones(String k) {
        switch (k) {
            case "run":
                return new double[][] {{0, .45, 523}, {.22, .45, 659}, {.44, .8, 784}};
            case "tick":
                return new double[][] {{0, .18, 587}};
            case "end":
                return new double[][] {{0, .5, 523}, {.3, .5, 659}, {.6, 1.2, 784}};
            default:
                return new double[][] {{0, .5, 659}, {.32, .9, 523}};
        }
    }

    /** Soft sine notes that fade in and out, the same chimes as the web version. */
    private static short[] synth(String k) {
        double[][] t = tones(k);
        double total = 0;
        for (double[] n : t) total = Math.max(total, n[0] + n[1]);
        int len = (int) ((total + 0.05) * SR);
        double[] mix = new double[len];
        double peak = k.equals("tick") ? 0.3 : 0.5;
        for (double[] n : t) {
            int s0 = (int) (n[0] * SR), cnt = (int) (n[1] * SR);
            for (int i = 0; i < cnt && s0 + i < len; i++) {
                double x = (double) i / SR;
                double env = x < FADE ? x / FADE : (n[1] - x) / (n[1] - FADE);
                mix[s0 + i] += peak * env * Math.sin(2 * Math.PI * n[2] * x);
            }
        }
        short[] out = new short[len];
        for (int i = 0; i < len; i++) out[i] = (short) (Math.max(-1, Math.min(1, mix[i])) * 32000);
        return out;
    }
}

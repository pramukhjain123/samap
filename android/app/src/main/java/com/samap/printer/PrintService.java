package com.samap.printer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import com.samap.printer.core.PrintAgent;

import java.io.File;

/** Runs all the time in the background (with a permanent notification) and does the printing. */
public class PrintService extends Service {
    private static final String CH_STATUS = "status";
    private static final String CH_ALERT = "alerts";
    private static final int NOTIF_STATUS = 1;
    private static final int NOTIF_ALERT = 2;

    private PrintAgent agent;
    private Thread thread;
    private PowerManager.WakeLock wakeLock;
    private NotificationManager nm;

    static void start(Context c) {
        Intent i = new Intent(c, PrintService.class);
        c.startForegroundService(i);
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, PrintService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        nm = getSystemService(NotificationManager.class);
        NotificationChannel st = new NotificationChannel(CH_STATUS, "Printer status", NotificationManager.IMPORTANCE_LOW);
        st.setShowBadge(false);
        NotificationChannel al = new NotificationChannel(CH_ALERT, "Printer problems (jam, no paper)",
                NotificationManager.IMPORTANCE_HIGH);
        al.enableVibration(true);
        al.setVibrationPattern(new long[]{0, 600, 300, 600, 300, 600});
        al.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
        nm.createNotificationChannel(st);
        nm.createNotificationChannel(al);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = statusNotification("Starting…", "");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_STATUS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_STATUS, n);
        }
        if (agent != null) return START_STICKY;

        Prefs prefs = new Prefs(this);
        if (!prefs.configured()) {
            Status.main = "Not set up - enter website address and device key";
            Status.running = false;
            stopSelf();
            return START_NOT_STICKY;
        }

        PowerManager pm = getSystemService(PowerManager.class);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "samap:printing");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();

        PrintAgent.Config cfg = new PrintAgent.Config();
        cfg.server = prefs.server();
        cfg.token = prefs.token();
        cfg.savedPrinter = prefs.printer();
        cfg.workDir = new File(getCacheDir(), "jobs");
        //noinspection ResultOfMethodCallIgnored
        cfg.workDir.mkdirs();
        cfg.opener = new AndroidOpener();

        agent = new PrintAgent(cfg, new PrintAgent.Listener() {
            @Override
            public void status(String main, String printerLine) {
                Status.main = main;
                Status.printer = printerLine;
                nm.notify(NOTIF_STATUS, statusNotification(main, printerLine));
            }

            @Override
            public void alert(String title, String text) {
                Status.alertTitle = title;
                Status.alertText = text;
                Status.log("ALERT: " + title);
                nm.notify(NOTIF_ALERT, alertNotification(title, text));
            }

            @Override
            public void clearAlert() {
                Status.alertTitle = "";
                Status.alertText = "";
                nm.cancel(NOTIF_ALERT);
            }

            @Override
            public void log(String line) { Status.log(line); }

            @Override
            public void savePrinter(String hostPort) { new Prefs(PrintService.this).setPrinter(hostPort); }
        });
        thread = new Thread(agent, "samap-agent");
        thread.start();
        Status.running = true;
        Status.log("Service started");
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (agent != null) agent.stop();
        agent = null;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        Status.running = false;
        Status.main = "Stopped";
        Status.printer = "";
        Status.log("Service stopped");
        nm.cancel(NOTIF_ALERT);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification statusNotification(String main, String printerLine) {
        return new Notification.Builder(this, CH_STATUS)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(main)
                .setContentText(printerLine)
                .setStyle(new Notification.BigTextStyle().bigText(printerLine))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp())
                .build();
    }

    private Notification alertNotification(String title, String text) {
        return new Notification.Builder(this, CH_ALERT)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("⚠ " + title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_ALARM)
                .setOngoing(true)
                .setContentIntent(openApp())
                .build();
    }
}

package com.ucs.offline;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import com.ucs.server.Main;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

public final class UcsServerService extends Service {
    private static final String TAG = "UCS";
    private static final String CHANNEL_ID = "ucs_server";
    private static final int NOTIFICATION_ID = 9339;
    private Thread serverThread;

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "UcsServerService created pid=" + android.os.Process.myPid());
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIFICATION_ID, buildNotification());
        startServer();
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        Log.i(TAG, "task removed; stopping server");
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        Log.i(TAG, "UcsServerService destroyed; exiting server process");
        if (serverThread != null) {
            // Main.main registered a shutdown hook that closes NetworkServer and flushes saves.
            System.exit(0);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private synchronized void startServer() {
        if (serverThread != null) {
            return;
        }
        final File internal = getFilesDir();
        final File ext = getExternalFilesDir(null);
        final File base = ext != null ? new File(ext, "ucs") : internal;
        final File players = new File(base, "players");
        final File clans = new File(base, "clans");
        final boolean firstRun = ext != null && !base.exists();
        players.mkdirs();
        clans.mkdirs();
        if (firstRun) {
            copyTree(new File(internal, "players"), players);
            copyTree(new File(internal, "clans"), clans);
            copyTree(new File(internal, "server.log"), new File(base, "server.log"));
        }
        Log.i(TAG, "data dir=" + base.getAbsolutePath());
        System.setProperty("ucs.playersDir", players.getAbsolutePath());
        System.setProperty("ucs.clansDir", clans.getAbsolutePath());
        System.setProperty("ucs.logDir", base.getAbsolutePath());
        final File config = new File(base, "config.properties");
        if (!config.exists()) {
            if (new File(internal, "config.properties").isFile()) {
                copyTree(new File(internal, "config.properties"), config);
            } else {
                try (InputStream in = getAssets().open("config.properties")) {
                    Files.copy(in, config.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (Throwable t) {
                    Log.e(TAG, "config copy failed", t);
                }
            }
        }
        serverThread = new Thread(() -> {
            Log.i(TAG, "starting Main.main pid=" + android.os.Process.myPid());
            try {
                Main.main(new String[]{config.getAbsolutePath()});
            } catch (Throwable t) {
                Log.e(TAG, "UCS server failed", t);
                t.printStackTrace();
            }
        }, "ucs-server");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    private static void copyTree(File from, File to) {
        if (from.isDirectory()) {
            to.mkdirs();
            File[] list = from.listFiles();
            if (list != null) for (File f : list) copyTree(f, new File(to, f.getName()));
        } else if (from.isFile() && !to.exists()) {
            try {
                Files.copy(from.toPath(), to.toPath());
            } catch (Throwable t) {
                Log.w(TAG, "copy failed: " + from, t);
            }
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, "UCS Server", NotificationManager.IMPORTANCE_LOW);
                manager.createNotificationChannel(channel);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification() {
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("UCS Server")
                .setContentText("Clash server 127.0.0.1:9339")
                .setOngoing(true)
                .build();
    }
}

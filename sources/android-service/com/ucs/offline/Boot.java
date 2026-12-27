package com.ucs.offline;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class Boot {
    private static final String TAG = "UCS";
    private static boolean started;

    private Boot() {
    }

    public static synchronized void start(Context context) {
        if (started) {
            return;
        }
        started = true;
        Intent intent = new Intent(context, UcsServerService.class);
        Log.i(TAG, "starting UcsServerService");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
        waitForServer();
    }

    private static void waitForServer() {
        final CountDownLatch ready = new CountDownLatch(1);
        Thread probe = new Thread(() -> {
            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline) {
                try (Socket ignored = new Socket("127.0.0.1", 9339)) {
                    ready.countDown();
                    return;
                } catch (Exception e) {
                    try {
                        Thread.sleep(100L);
                    } catch (InterruptedException interrupted) {
                        return;
                    }
                }
            }
        }, "ucs-probe");
        probe.setDaemon(true);
        probe.start();
        try {
            boolean readyInTime = ready.await(5, TimeUnit.SECONDS);
            Log.i(TAG, "server port 9339 ready=" + readyInTime);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Log.w(TAG, "server wait interrupted");
        }
    }

    public static void onActivityDestroyed(Activity activity) {
        if (activity.isFinishing()) {
            stop(activity);
        }
    }

    public static void stop(Context context) {
        started = false;
        Log.i(TAG, "stopping UcsServerService");
        context.stopService(new Intent(context, UcsServerService.class));
    }
}

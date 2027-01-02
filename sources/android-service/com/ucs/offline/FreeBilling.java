package com.ucs.offline;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;

/** Local fake Google Play purchases for the offline APK (0 price). */
public final class FreeBilling {
    private static final String TAG = "UCS";
    private static final AtomicLong SEQ = new AtomicLong();

    private FreeBilling() {
    }

    public static void buyProduct(String productId) {
        final String id = productId == null ? "" : productId;
        final long seq = SEQ.incrementAndGet();
        final long now = System.currentTimeMillis();
        final String tid = "GPA.FREE." + now + "." + seq;
        final String token = "free-" + Long.toHexString(now) + "-" + seq;
        final String data = "{\"orderId\":\"" + tid + "\",\"packageName\":\"com.ucs.clashoffline\","
                + "\"productId\":\"" + escape(id) + "\",\"purchaseTime\":" + now
                + ",\"purchaseState\":0,\"purchaseToken\":\"" + token + "\"}";
        final String signature = Base64.encodeToString(
                ("ucs-free-purchase:" + token).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        Runnable task = new Runnable() {
            @Override
            public void run() {
                try {
                    Class<?> pm = Class.forName("com.supercell.titan.PurchaseManager");
                    Method bought = pm.getMethod("billingProductBought",
                            String.class, String.class, String.class,
                            String.class, String.class, boolean.class);
                    bought.invoke(null, tid, id, data, signature, token, Boolean.TRUE);
                    Log.i(TAG, "FreeBilling bought product=" + id + " tid=" + tid);
                } catch (Throwable t) {
                    Log.e(TAG, "FreeBilling failed product=" + id, t);
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            new Handler(Looper.getMainLooper()).post(task);
        }
    }

    public static String productDetails(String productId) {
        String id = productId == null ? "" : productId;
        return "{\"productId\":\"" + escape(id) + "\",\"type\":\"inapp\","
                + "\"price\":\"$0.00\",\"price_amount_micros\":0,"
                + "\"price_currency_code\":\"USD\",\"title\":\"Free\","
                + "\"description\":\"Free\"}";
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}

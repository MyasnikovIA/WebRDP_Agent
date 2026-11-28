package ru.miacomsoft.webrdp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import androidx.core.content.ContextCompat;

public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String a = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(a)) return;

        AgentPreferences prefs = AgentPreferences.of(context);
        if (!prefs.isAutostart() || !prefs.isConfigured()) {
            Log.i(TAG, "autostart disabled or not configured");
            return;
        }

        // Просто поднимаем сервис. Экран НЕ запрашиваем,
        // проекция запросится автоматически при подключении первого клиента.
        Intent svc = new Intent(context, ScreenStreamService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(context, svc);
        } else {
            context.startService(svc);
        }
        Log.i(TAG, "Service started from boot (lazy projection mode)");
    }
}
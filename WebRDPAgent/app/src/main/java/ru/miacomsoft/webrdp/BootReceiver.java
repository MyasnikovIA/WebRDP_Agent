package ru.miacomsoft.webrdp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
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

        // 1) Сразу поднимаем сервис — веб-часть (WS) работает сразу.
        Intent svc = new Intent(context, ScreenStreamService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(context, svc);
        } else {
            context.startService(svc);
        }

        // 2) Запрос MediaProjection через прозрачную Activity — нужен Overlay.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
            Log.w(TAG, "AutoStartActivity blocked: no overlay permission");
            return;
        }
        Intent autoStart = new Intent(context, AutoStartActivity.class);
        autoStart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try { context.startActivity(autoStart); }
        catch (Exception e) { Log.e(TAG, "AutoStartActivity failed", e); }
    }
}
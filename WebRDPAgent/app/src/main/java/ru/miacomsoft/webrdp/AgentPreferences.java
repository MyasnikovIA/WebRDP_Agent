package ru.miacomsoft.webrdp;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Постоянные настройки Android-агента.
 *
 * Отличия от проекта 2:
 *  - вместо httpPort/stunPort храним relayUrl (ws:// или wss:// + хост + /ws);
 *  - имя устройства и пароль доступа — как в первом проекте (регистрация на relay).
 */
public final class AgentPreferences {

    private static final String FILE = "webrdp_prefs";

    private static final String K_RELAY_URL    = "relay_url";        // ws://host:8081
    private static final String K_DEVICE_NAME  = "device_name";      // напр. "XiaomiPlanshet"
    private static final String K_DEVICE_PASS  = "device_pass";      // пароль для браузеров
    private static final String K_AUTOSTART    = "autostart";        // поднимать после boot
    private static final String K_AUTO_APPROVE = "auto_approve";     // без подтверждения
    private static final String K_LAST_SESSION = "last_session";     // для UI

    private final SharedPreferences prefs;

    private AgentPreferences(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static AgentPreferences of(Context ctx) { return new AgentPreferences(ctx); }

    public String getRelayUrl() { return prefs.getString(K_RELAY_URL, ""); }
    public void   setRelayUrl(String v) { prefs.edit().putString(K_RELAY_URL, v == null ? "" : v.trim()).apply(); }

    public String getDeviceName() { return prefs.getString(K_DEVICE_NAME, ""); }
    public void   setDeviceName(String v) { prefs.edit().putString(K_DEVICE_NAME, v == null ? "" : v.trim()).apply(); }

    public String getDevicePassword() { return prefs.getString(K_DEVICE_PASS, ""); }
    public void   setDevicePassword(String v) { prefs.edit().putString(K_DEVICE_PASS, v == null ? "" : v).apply(); }

    public boolean isAutostart()   { return prefs.getBoolean(K_AUTOSTART, true); }
    public void    setAutostart(boolean v) { prefs.edit().putBoolean(K_AUTOSTART, v).apply(); }

    public boolean isAutoApprove() { return prefs.getBoolean(K_AUTO_APPROVE, false); }
    public void    setAutoApprove(boolean v) { prefs.edit().putBoolean(K_AUTO_APPROVE, v).apply(); }

    public String getLastSession() { return prefs.getString(K_LAST_SESSION, ""); }
    public void   setLastSession(String v) { prefs.edit().putString(K_LAST_SESSION, v == null ? "" : v).apply(); }

    public boolean isConfigured() {
        String url = getRelayUrl();
        return !url.isEmpty()
                && (url.startsWith("ws://") || url.startsWith("wss://"))
                && !getDeviceName().isEmpty()
                && !getDevicePassword().isEmpty();
    }

    /** Валидация для UI. Возвращает текст ошибки или null. */
    public static String validate(String relayUrl, String name, String pass) {
        if (relayUrl == null || relayUrl.trim().isEmpty()) return "Укажите URL сигнального сервера.";
        if (!relayUrl.startsWith("ws://") && !relayUrl.startsWith("wss://"))
            return "URL должен начинаться с ws:// или wss://";
        if (name == null || name.trim().isEmpty()) return "Укажите имя устройства.";
        if (pass == null || pass.isEmpty())        return "Укажите пароль доступа.";
        return null;
    }
}
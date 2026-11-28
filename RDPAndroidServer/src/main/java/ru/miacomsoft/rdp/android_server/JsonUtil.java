package ru.miacomsoft.rdp.android_server;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Фабрики JSON-сообщений протокола и парсинг.
 */
public final class JsonUtil {

    private JsonUtil() {}

    // ---------------- сервер → Android ----------------
    public static String registerOk() {
        return new JSONObject().put("type", "register_ok").toString();
    }

    public static String registerErr(String reason) {
        return new JSONObject().put("type", "register_err").put("reason", reason).toString();
    }

    public static String connRequest(String session, String from) {
        return new JSONObject()
                .put("type", "conn_request")
                .put("session", session)
                .put("from", from)
                .toString();
    }

    public static String connCancel(String session) {
        return new JSONObject().put("type", "conn_cancel").put("session", session).toString();
    }

    public static String sessionClosed(String session, String reason) {
        return new JSONObject()
                .put("type", "session_closed")
                .put("session", session)
                .put("reason", reason == null ? "" : reason)
                .toString();
    }

    // ---------------- сервер → Browser ----------------
    public static String devices(JSONArray devices) {
        return new JSONObject().put("type", "devices").put("devices", devices).toString();
    }

    public static String deviceListChanged() {
        return new JSONObject().put("type", "device_list_changed").toString();
    }

    public static String connectPending() {
        return new JSONObject().put("type", "connect_pending").toString();
    }

    public static String connectOk(String session) {
        return new JSONObject().put("type", "connect_ok").put("session", session).toString();
    }

    public static String connectErr(String reason) {
        return new JSONObject().put("type", "connect_err").put("reason", reason).toString();
    }

    public static String disconnected(String reason) {
        return new JSONObject()
                .put("type", "disconnected")
                .put("reason", reason == null ? "" : reason)
                .toString();
    }

    // ---------------- общие ошибки ----------------
    public static String error(String reason) {
        return new JSONObject().put("type", "error").put("reason", reason).toString();
    }

    // ---------------- парсинг ----------------
    public static JSONObject parse(String line) {
        try { return new JSONObject(line); }
        catch (Exception e) { return null; }
    }
}
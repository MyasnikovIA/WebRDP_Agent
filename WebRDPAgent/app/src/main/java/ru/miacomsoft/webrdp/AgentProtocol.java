package ru.miacomsoft.webrdp;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Фабрики и парсинг JSON-сообщений протокола Android ↔ сигнальный сервер.
 */
public final class AgentProtocol {

    private AgentProtocol() {}

    public static final String T_REGISTER_ANDROID = "register_android";
    public static final String T_REGISTER_OK      = "register_ok";
    public static final String T_REGISTER_ERR     = "register_err";

    public static final String T_CONN_REQUEST     = "conn_request";
    public static final String T_CONN_CANCEL      = "conn_cancel";
    public static final String T_CONN_ACK         = "conn_ack";

    public static final String T_OFFER            = "offer";
    public static final String T_ANSWER           = "answer";
    public static final String T_ICE              = "ice";

    public static final String T_SESSION_CLOSED   = "session_closed";
    public static final String T_ERROR            = "error";

    /**
     * Хеширует пароль алгоритмом SHA-256 и кодирует в Base64 (без переносов).
     * Формат полностью совпадает с серверным AuthUtil.hash().
     */
    public static String hashPass(String password) {
        if (password == null) password = "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(password.getBytes(StandardCharsets.UTF_8));
            return android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static String registerAndroid(String name, String pass) {
        try {
            // ВАЖНО: pass здесь уже должен быть хешем (см. SignalingClient)
            return new JSONObject()
                    .put("type", T_REGISTER_ANDROID)
                    .put("name", name)
                    .put("pass", pass)
                    .toString();
        } catch (JSONException e) {
            throw new RuntimeException(e);
        }
    }

    public static String connAck(String session, boolean allow) {
        try {
            return new JSONObject()
                    .put("type", T_CONN_ACK)
                    .put("session", session)
                    .put("allow", allow)
                    .toString();
        } catch (JSONException e) {
            throw new RuntimeException(e);
        }
    }

    public static String answer(String session, String sdp) {
        try {
            return new JSONObject()
                    .put("type", T_ANSWER)
                    .put("session", session)
                    .put("sdp", sdp)
                    .toString();
        } catch (JSONException e) {
            throw new RuntimeException(e);
        }
    }

    public static String offer(String session, String sdp) {
        try {
            return new JSONObject()
                    .put("type", T_OFFER)
                    .put("session", session)
                    .put("sdp", sdp)
                    .toString();
        } catch (JSONException e) {
            throw new RuntimeException(e);
        }
    }

    public static String ice(String session, String sdpMid, int sdpMLineIndex, String candidate) {
        try {
            return new JSONObject()
                    .put("type", T_ICE)
                    .put("session", session)
                    .put("sdpMid", sdpMid)
                    .put("sdpMLineIndex", sdpMLineIndex)
                    .put("candidate", candidate)
                    .toString();
        } catch (JSONException e) {
            throw new RuntimeException(e);
        }
    }

    public static String sessionClosed(String session, String reason) {
        try {
            return new JSONObject()
                    .put("type", T_SESSION_CLOSED)
                    .put("session", session)
                    .put("reason", reason == null ? "" : reason)
                    .toString();
        } catch (JSONException e) {
            throw new RuntimeException(e);
        }
    }

    public static JSONObject parse(String line) {
        try { return new JSONObject(line); }
        catch (JSONException e) { return null; }
    }

    public static String type(JSONObject o)      { return o == null ? "" : o.optString("type", ""); }
    public static String optString(JSONObject o, String k, String def) { return o == null ? def : o.optString(k, def); }
    public static int optInt(JSONObject o, String k, int def)          { return o == null ? def : o.optInt(k, def); }
    public static boolean optBoolean(JSONObject o, String k, boolean def) { return o == null ? def : o.optBoolean(k, def); }
}
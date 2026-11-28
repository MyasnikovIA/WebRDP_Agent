package ru.miacomsoft.rdp.android_server;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe реестр Android-агентов, браузеров и активных сессий.
 *
 * Все сетевые вызовы (send/close) — вне synchronized-блоков.
 */
public final class DeviceRegistry {

    private final Map<String, AndroidConn> androids = new ConcurrentHashMap<>();
    private final Map<String, BrowserConn> browsers = new ConcurrentHashMap<>();
    private final Map<String, Session> sessions   = new ConcurrentHashMap<>();
    private final AtomicLong sessionCounter = new AtomicLong(0);

    // ------------------------------------------------------------------
    // Android
    // ------------------------------------------------------------------

    /**
     * Регистрирует Android. Если под тем же именем уже есть — старый
     * выкидывается вместе со всеми его сессиями, возвращается вызывающему.
     */
    public AndroidConn registerAndroid(String name, String passHash, org.java_websocket.WebSocket ws) {
        AndroidConn fresh = new AndroidConn(name, passHash, ws);
        AndroidConn prev = androids.put(name, fresh);
        if (prev != null) {
            cleanupAndroid(prev, "duplicate_registration");
        }
        RdpServer.log("Android зарегистрирован: " + name);
        broadcastDeviceList();
        return prev;
    }

    public AndroidConn findAndroid(String name) {
        return name == null ? null : androids.get(name);
    }

    public boolean removeAndroid(AndroidConn a, String reason) {
        if (a == null) return false;
        boolean removed = androids.remove(a.name(), a);
        if (!removed) return false;

        List<Session> toClose = new ArrayList<>(a.sessions().values());
        for (Session s : toClose) closeSessionInternal(s, reason);
        try { a.ws().close(); } catch (Exception ignored) {}

        RdpServer.log("Android отключён: " + a.name() + " (" + reason + ")");
        broadcastDeviceList();
        return true;
    }

    private void cleanupAndroid(AndroidConn a, String reason) {
        List<Session> toClose = new ArrayList<>(a.sessions().values());
        for (Session s : toClose) closeSessionInternal(s, reason);
        try { a.ws().close(); } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------
    // Browser
    // ------------------------------------------------------------------

    public BrowserConn registerBrowser(String id, org.java_websocket.WebSocket ws) {
        BrowserConn fresh = new BrowserConn(id, ws);
        browsers.put(id, fresh);
        return fresh;
    }

    public BrowserConn findBrowser(String id) {
        return id == null ? null : browsers.get(id);
    }

    public boolean removeBrowser(BrowserConn b, String reason) {
        if (b == null) return false;
        boolean removed = browsers.remove(b.id(), b);
        if (!removed) return false;

        Session current = b.clearCurrentSession();
        if (current != null) closeSessionInternal(current, reason);
        try { b.ws().close(); } catch (Exception ignored) {}
        RdpServer.log("Браузер отключён: " + b.id() + " (" + reason + ")");
        return true;
    }

    // ------------------------------------------------------------------
    // Session
    // ------------------------------------------------------------------

    public Session createSession(AndroidConn android, BrowserConn browser) {
        String id = "S" + sessionCounter.incrementAndGet() + "-" + System.currentTimeMillis();
        Session s = new Session(id, android, browser);
        sessions.put(id, s);
        android.addSession(s);
        RdpServer.log("Создана сессия " + s);
        return s;
    }

    public Session findSession(String id) {
        return id == null ? null : sessions.get(id);
    }

    public List<Session> allSessions() {
        return new ArrayList<>(sessions.values());
    }

    /**
     * Идемпотентное закрытие сессии: переводит в CLOSED ровно один поток,
     * уведомляет Android (всегда) и браузер (только если сессия была ACTIVE).
     */
    public void closeSession(Session s, String reason) {
        if (s == null) return;
        closeSessionInternal(s, reason);
    }

    private void closeSessionInternal(Session s, String reason) {
        Session.State prev = s.getAndSetClosed();
        if (prev == Session.State.CLOSED) return;

        s.android().removeSession(s.id());
        s.android().clearPendingConnRequest(s.id());

        BrowserConn b = s.browser();
        if (b != null && b.currentSession() == s) {
            b.clearCurrentSession();
        }

        // Android всегда — он должен закрыть PeerConnection и освободить камеру/микрофон.
        try {
            s.android().send(JsonUtil.sessionClosed(s.id(), reason));
        } catch (Exception ignored) {}

        // Браузер — только если он «видел» ACTIVE (при PENDING уже получил connect_err).
        if (prev == Session.State.ACTIVE && b != null) {
            try {
                b.send(JsonUtil.disconnected(reason));
            } catch (Exception ignored) {}
        }

        sessions.remove(s.id(), s);
        RdpServer.log("Сессия закрыта: " + s.id() + " (" + reason + ")");
    }

    // ------------------------------------------------------------------
    // Снимок списка
    // ------------------------------------------------------------------

    public JSONArray snapshotDevices() {
        JSONArray arr = new JSONArray();
        for (AndroidConn a : androids.values()) {
            JSONObject d = new JSONObject();
            d.put("name", a.name());
            d.put("online", true);
            d.put("info", "sessions=" + a.sessions().size());
            arr.put(d);
        }
        return arr;
    }

    private void broadcastDeviceList() {
        String msg = JsonUtil.deviceListChanged();
        for (BrowserConn b : browsers.values()) {
            b.send(msg);
        }
    }

    public List<AndroidConn> allAndroids() { return new ArrayList<>(androids.values()); }
    public List<BrowserConn> allBrowsers() { return new ArrayList<>(browsers.values()); }
}
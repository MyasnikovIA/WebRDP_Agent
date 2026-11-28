package ru.miacomsoft.rdp.android_server.ws;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.json.JSONObject;
import ru.miacomsoft.rdp.android_server.*;

import java.net.InetSocketAddress;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Единый WebSocket-сервер для Android-агентов и браузеров.
 */
public final class SignalingWsServer extends WebSocketServer {

    private final DeviceRegistry registry;
    private final long connectAckTimeoutMs;
    private final long sessionIdleTimeoutMs;

    private final ScheduledExecutorService scheduler =
            Executors.newScheduledThreadPool(2, r -> {
                Thread t = new Thread(r, "ws-scheduler");
                t.setDaemon(true);
                return t;
            });
    private final AtomicLong browserIds = new AtomicLong();

    public SignalingWsServer(InetSocketAddress addr,
                             DeviceRegistry registry,
                             long connectAckTimeoutMs,
                             long sessionIdleTimeoutMs) {
        super(addr);
        this.registry = registry;
        this.connectAckTimeoutMs = connectAckTimeoutMs;
        this.sessionIdleTimeoutMs = sessionIdleTimeoutMs;
    }

    @Override public void onStart() {
        RdpServer.log("WS-сигналинг запущен на " + getAddress());
        scheduler.scheduleAtFixedRate(this::idleSweepSafe, 60, 60, TimeUnit.SECONDS);
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        RdpServer.log("WS открыт: " + conn.getRemoteSocketAddress());
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        Object att = conn.getAttachment();
        if (att instanceof AndroidConn a) {
            registry.removeAndroid(a, "ws_closed");
        } else if (att instanceof BrowserConn b) {
            registry.removeBrowser(b, "ws_closed");
        }
    }

    @Override public void onError(WebSocket conn, Exception ex) {
        if (conn != null) RdpServer.log("WS error: " + ex.getMessage());
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        JSONObject msg = JsonUtil.parse(message);
        if (msg == null) return;

        Object att = conn.getAttachment();
        if (att == null) {
            handleFirstMessage(conn, msg);
            return;
        }
        if (att instanceof AndroidConn a)  { handleAndroidMessage(a, msg);  return; }
        if (att instanceof BrowserConn b)  { handleBrowserMessage(b, msg);  return; }
    }

    private void handleFirstMessage(WebSocket conn, JSONObject msg) {
        String type = msg.optString("type", "");

        if ("register_android".equals(type)) {
            String name = msg.optString("name", "").trim();
            // Android-клиент уже присылает готовый SHA-256 хеш (Base64).
            // НЕ хешируем его здесь повторно!
            String passHash = msg.optString("pass", "");

            if (name.isEmpty() || passHash.isEmpty()) {
                conn.send(JsonUtil.registerErr("empty_name_or_pass"));
                safeClose(conn);
                return;
            }

            AndroidConn prev = registry.registerAndroid(name, passHash, conn);
            AndroidConn fresh = registry.findAndroid(name);
            if (fresh == null || fresh.ws() != conn) {
                conn.send(JsonUtil.registerErr("register_failed"));
                safeClose(conn);
                return;
            }
            conn.setAttachment(fresh);
            fresh.send(JsonUtil.registerOk());
            if (prev != null) RdpServer.log("Android переподключился: " + name);
            return;
        }

        if ("register_win".equals(type)) {
            String name = msg.optString("name", "").trim();
            if (name.isEmpty()) name = "browser-" + browserIds.incrementAndGet();
            BrowserConn b = registry.registerBrowser(name, conn);
            conn.setAttachment(b);
            b.send(JsonUtil.registerOk());
            b.send(JsonUtil.devices(registry.snapshotDevices()));
            RdpServer.log("Браузер зарегистрирован: " + name);
            return;
        }

        conn.send(JsonUtil.error("unknown_register_type"));
        safeClose(conn);
    }

    private void handleAndroidMessage(AndroidConn android, JSONObject msg) {
        String type = msg.optString("type", "");
        switch (type) {
            case "conn_ack" -> handleConnAck(android, msg);
            case "offer", "answer" -> forwardSdp(android, msg);
            case "ice"     -> forwardIce(android, msg);
            case "session_closed" -> {
                String sid = msg.optString("session", "");
                Session s = registry.findSession(sid);
                if (s != null && s.android() == android) {
                    registry.closeSession(s, "android_closed");
                }
            }
            default -> android.send(JsonUtil.error("unknown_type:" + type));
        }
    }

    private void handleConnAck(AndroidConn android, JSONObject msg) {
        String sid = msg.optString("session", "");
        boolean allow = msg.optBoolean("allow", false);

        Session s = registry.findSession(sid);
        if (s == null) {
            android.send(JsonUtil.error("session_not_found"));
            return;
        }
        if (s.android() != android) {
            android.send(JsonUtil.error("not_owner"));
            return;
        }
        if (!android.consumePendingConnRequest(sid)) {
            android.send(JsonUtil.error("no_pending_request"));
            return;
        }
        if (!s.markActive()) {
            android.send(JsonUtil.error("session_not_pending"));
            return;
        }

        cancelTimeout(sid);
        s.touch();

        BrowserConn b = s.browser();
        if (allow) {
            b.setCurrentSession(s);
            b.send(JsonUtil.connectOk(sid));
            RdpServer.log("Сессия " + sid + " ACTIVE (approved by " + android.name() + ")");
        } else {
            b.send(JsonUtil.connectErr("rejected_by_user"));
            b.endConnect();
            registry.closeSession(s, "rejected_by_user");
            RdpServer.log("Сессия " + sid + " отклонена Android-ом");
        }
    }

    private void forwardSdp(AndroidConn android, JSONObject msg) {
        String sid = msg.optString("session", "");
        Session s = registry.findSession(sid);
        if (s == null || s.android() != android) return;
        s.touch();
        s.browser().send(msg.toString());
    }

    private void forwardIce(AndroidConn android, JSONObject msg) {
        String sid = msg.optString("session", "");
        Session s = registry.findSession(sid);
        if (s == null || s.android() != android) return;
        s.touch();
        s.browser().send(msg.toString());
    }

    private void handleBrowserMessage(BrowserConn browser, JSONObject msg) {
        String type = msg.optString("type", "");
        switch (type) {
            case "list"       -> browser.send(JsonUtil.devices(registry.snapshotDevices()));
            case "connect"    -> handleConnect(browser, msg);
            case "disconnect" -> handleDisconnect(browser, msg);
            case "offer", "answer" -> forwardSdp(browser, msg);
            case "ice"        -> forwardIce(browser, msg);
            default -> browser.send(JsonUtil.error("unknown_type:" + type));
        }
    }

    private void handleConnect(BrowserConn browser, JSONObject msg) {
        String target = msg.optString("target", "").trim();
        String presentedPass = msg.optString("pass", "");

        if (target.isEmpty()) {
            browser.send(JsonUtil.connectErr("empty_target"));
            return;
        }
        if (!browser.beginConnect(target)) {
            browser.send(JsonUtil.connectErr("already_pending"));
            return;
        }

        try {
            AndroidConn android = registry.findAndroid(target);
            if (android == null) {
                browser.send(JsonUtil.connectErr("target_not_found"));
                browser.endConnect();
                return;
            }
            // AuthUtil.verify хеширует presentedPass и сравнивает с android.passHash().
            // Так как android.passHash() уже хеш (получен от Android), всё сработает.
            if (!AuthUtil.verify(presentedPass, android.passHash())) {
                browser.send(JsonUtil.connectErr("wrong_password"));
                browser.endConnect();
                return;
            }

            Session old = browser.clearCurrentSession();
            if (old != null) registry.closeSession(old, "replaced_by_new_connect");

            Session session = registry.createSession(android, browser);
            android.markPendingConnRequest(session.id());
            session.touch();

            browser.send(JsonUtil.connectPending());

            boolean sent = android.send(JsonUtil.connRequest(session.id(), browser.id()));
            if (!sent) {
                android.clearPendingConnRequest(session.id());
                registry.closeSession(session, "android_unreachable");
                browser.endConnect();
                browser.send(JsonUtil.connectErr("android_unreachable"));
                return;
            }

            RdpServer.log("connect: " + browser.id() + " -> " + target
                    + " (session=" + session.id() + "), ждём conn_ack…");

            scheduleTimeout(session);
        } catch (RuntimeException e) {
            browser.endConnect();
            browser.send(JsonUtil.connectErr("internal_error"));
            RdpServer.log("connect error: " + e);
        }
    }

    private void handleDisconnect(BrowserConn browser, JSONObject msg) {
        String sid = msg.optString("session", "");
        Session s = registry.findSession(sid);
        if (s == null) {
            browser.send(JsonUtil.error("session_not_found"));
            return;
        }
        if (s.browser() != browser) {
            browser.send(JsonUtil.error("not_owner"));
            return;
        }
        registry.closeSession(s, "user_disconnect");
        browser.endConnect();
        RdpServer.log("disconnect: " + browser.id() + " session=" + sid);
    }

    private void forwardSdp(BrowserConn browser, JSONObject msg) {
        String sid = msg.optString("session", "");
        Session s = registry.findSession(sid);
        if (s == null || s.browser() != browser) return;
        s.touch();
        s.android().send(msg.toString());
    }

    private void forwardIce(BrowserConn browser, JSONObject msg) {
        String sid = msg.optString("session", "");
        Session s = registry.findSession(sid);
        if (s == null || s.browser() != browser) return;
        s.touch();
        s.android().send(msg.toString());
    }

    private final java.util.Map<String, ScheduledFuture<?>> timeouts =
            new java.util.concurrent.ConcurrentHashMap<>();

    private void scheduleTimeout(Session s) {
        ScheduledFuture<?> f = scheduler.schedule(() -> {
            timeouts.remove(s.id());
            if (!s.markClosedFromPending()) return;
            RdpServer.log("connect timeout для session=" + s.id());
            s.browser().send(JsonUtil.connectErr("connect_timeout"));
            s.browser().endConnect();
            registry.closeSession(s, "connect_timeout");
        }, connectAckTimeoutMs, TimeUnit.MILLISECONDS);
        timeouts.put(s.id(), f);
    }

    private void cancelTimeout(String sid) {
        ScheduledFuture<?> f = timeouts.remove(sid);
        if (f != null) f.cancel(false);
    }

    private void idleSweepSafe() {
        try {
            long now = System.currentTimeMillis();
            for (Session s : registry.allSessions()) {
                if (now - s.lastActivity() > sessionIdleTimeoutMs) {
                    RdpServer.log("idle: закрываю session=" + s.id());
                    s.browser().endConnect();
                    registry.closeSession(s, "idle_timeout");
                }
            }
        } catch (RuntimeException e) {
            RdpServer.log("idleSweep error: " + e);
        }
    }

    private static void safeClose(WebSocket conn) {
        try { conn.close(); } catch (Exception ignored) {}
    }
}
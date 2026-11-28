package ru.miacomsoft.rdp.android_server;

import org.java_websocket.WebSocket;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Один подключённый браузер. Один браузер = одна активная сессия
 * (для сценария RDP этого достаточно).
 */
public final class BrowserConn {

    private final String id;
    private final WebSocket ws;
    private final long connectedAt = System.currentTimeMillis();

    private final AtomicReference<Session> currentSession = new AtomicReference<>();
    /** Если запрос в полёте — не разрешаем второй параллельно. */
    private final AtomicReference<String> pendingConnectTarget = new AtomicReference<>();

    public BrowserConn(String id, WebSocket ws) {
        this.id = id;
        this.ws = ws;
    }

    public String id()        { return id; }
    public WebSocket ws()     { return ws; }
    public long connectedAt() { return connectedAt; }

    public Session currentSession()             { return currentSession.get(); }
    public Session setCurrentSession(Session s) { return currentSession.getAndSet(s); }
    public Session clearCurrentSession()        { return currentSession.getAndSet(null); }

    public boolean beginConnect(String target)  { return pendingConnectTarget.compareAndSet(null, target); }
    public void endConnect()                    { pendingConnectTarget.set(null); }
    public String pendingConnectTarget()        { return pendingConnectTarget.get(); }

    public boolean send(String json) {
        if (ws == null || !ws.isOpen()) return false;
        try {
            ws.send(json);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public String toString() { return "Browser[" + id + "]"; }
}
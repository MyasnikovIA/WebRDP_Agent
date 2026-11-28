package ru.miacomsoft.rdp.android_server;

import org.java_websocket.WebSocket;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Один подключённый Android-агент (одна регистрация с уникальным именем).
 * При переподключении с тем же именем создаётся новый экземпляр,
 * старый выкидывается из реестра (см. {@link DeviceRegistry#registerAndroid}).
 */
public final class AndroidConn {

    private final String name;
    private final String passHash;
    private final WebSocket ws;
    private final long connectedAt = System.currentTimeMillis();

    /** Активные сессии: sessionId → Session. */
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    /** Ожидающие conn_ack: sessionId → true. */
    private final Map<String, Boolean> pendingConnRequests = new ConcurrentHashMap<>();

    public AndroidConn(String name, String passHash, WebSocket ws) {
        this.name = name;
        this.passHash = passHash;
        this.ws = ws;
    }

    public String name()      { return name; }
    public String passHash()  { return passHash; }
    public WebSocket ws()     { return ws; }
    public long connectedAt() { return connectedAt; }

    public void addSession(Session s)             { sessions.put(s.id(), s); }
    public Session removeSession(String id)       { return sessions.remove(id); }
    public Map<String, Session> sessions()        { return sessions; }

    public void markPendingConnRequest(String id) { pendingConnRequests.put(id, Boolean.TRUE); }
    public boolean consumePendingConnRequest(String id) { return pendingConnRequests.remove(id) != null; }
    public void clearPendingConnRequest(String id) { pendingConnRequests.remove(id); }

    /** Потокобезопасная отправка JSON-строки в WS. Возвращает false, если сокет закрыт. */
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
    public String toString() { return "Android[" + name + "]"; }
}
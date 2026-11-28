package ru.miacomsoft.rdp.android_server;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Логическая сессия браузер ↔ Android для одного WebRTC-соединения.
 *
 * Жизненный цикл:
 *   PENDING_CONFIRM  — браузер запросил connect, ждём conn_ack от Android
 *   ACTIVE           — Android подтвердил; идёт SDP/ICE-обмен
 *   CLOSED           — сессия закрыта (disconnect, отказ, обрыв, таймаут)
 *
 * Атомарные переходы через AtomicReference гарантируют, что closeSession
 * выполнится ровно один раз и уведомления уйдут один раз.
 */
public final class Session {

    public enum State { PENDING_CONFIRM, ACTIVE, CLOSED }

    private final String id;
    private final AndroidConn android;
    private final BrowserConn browser;
    private final long createdAt = System.currentTimeMillis();
    private final AtomicLong lastActivity = new AtomicLong(createdAt);
    private final AtomicReference<State> state = new AtomicReference<>(State.PENDING_CONFIRM);

    public Session(String id, AndroidConn android, BrowserConn browser) {
        this.id = id;
        this.android = android;
        this.browser = browser;
    }

    public String id()              { return id; }
    public AndroidConn android()    { return android; }
    public BrowserConn browser()    { return browser; }
    public long createdAt()         { return createdAt; }
    public void touch()             { lastActivity.set(System.currentTimeMillis()); }
    public long lastActivity()      { return lastActivity.get(); }
    public State state()            { return state.get(); }
    public boolean isClosed()       { return state.get() == State.CLOSED; }

    public State getAndSetClosed()          { return state.getAndSet(State.CLOSED); }
    public boolean markActive()             { return state.compareAndSet(State.PENDING_CONFIRM, State.ACTIVE); }
    public boolean markClosedFromPending()  { return state.compareAndSet(State.PENDING_CONFIRM, State.CLOSED); }

    @Override
    public String toString() {
        return "Session[" + id + ", " + android.name() + " <-> " + browser.id() + ", " + state.get() + "]";
    }
}
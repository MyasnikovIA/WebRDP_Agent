package ru.miacomsoft.webrdp;

import android.util.Log;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONObject;

import java.net.URI;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SignalingClient {

    private static final String TAG = "SignalingClient";

    private static final long CONNECT_TIMEOUT_MS = 10_000;
    private static final long BACKOFF_MIN_MS     = 3_000;
    private static final long BACKOFF_MAX_MS     = 30_000;

    public interface Listener {
        void onRegistered();
        void onRegisterRejected(String reason);
        void onControlMessage(JSONObject msg);
        void onConnectionLost(String reason);
    }

    private final String url;
    private final String deviceName;
    private final String devicePassword;
    private final Listener listener;

    private volatile WebSocketClient ws;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread loopThread;

    private volatile CountDownLatch registerLatch;
    private volatile CountDownLatch closeLatch;
    private volatile boolean registerRejected;
    private volatile String  registerRejectReason;
    private volatile boolean successfulRegistration;

    public SignalingClient(String url, String deviceName, String devicePassword, Listener listener) {
        this.url = url;
        this.deviceName = deviceName;
        this.devicePassword = devicePassword;
        this.listener = listener;
    }

    public synchronized void start() {
        if (running.get()) return;
        running.set(true);
        Thread t = new Thread(this::loop, "signaling-loop");
        t.setDaemon(true);
        loopThread = t;
        t.start();
    }

    public synchronized void stop() {
        running.set(false);
        Thread t = loopThread;
        loopThread = null;
        if (t != null) t.interrupt();

        CountDownLatch rl = registerLatch;
        if (rl != null) rl.countDown();
        CountDownLatch cl = closeLatch;
        if (cl != null) cl.countDown();

        closeCurrent();
    }

    public boolean send(String json) {
        WebSocketClient c = ws;
        if (c == null || !c.isOpen()) return false;
        try {
            c.send(json);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "send failed: " + e.getMessage());
            return false;
        }
    }

    public boolean isConnected() {
        WebSocketClient c = ws;
        return c != null && c.isOpen();
    }

    private void loop() {
        long backoff = BACKOFF_MIN_MS;
        while (running.get()) {
            successfulRegistration = false;
            boolean keepGoing = true;
            try {
                keepGoing = tryConnectAndServe();
            } catch (Exception e) {
                Log.w(TAG, "connect failed: " + e.getMessage());
            }
            if (!keepGoing) break;
            if (!running.get()) break;

            if (successfulRegistration) backoff = BACKOFF_MIN_MS;

            try {
                Thread.sleep(backoff);
            } catch (InterruptedException e) {
                break;
            }
            backoff = Math.min(BACKOFF_MAX_MS, backoff * 2);
        }
        running.set(false);
        Log.i(TAG, "signaling loop stopped");
    }

    private boolean tryConnectAndServe() throws Exception {
        URI uri = new URI(url);

        registerLatch = new CountDownLatch(1);
        closeLatch    = new CountDownLatch(1);
        registerRejected   = false;
        registerRejectReason = null;

        final WebSocketClient client = new WebSocketClient(uri) {

            @Override
            public void onOpen(ServerHandshake handshake) {
                Log.i(TAG, "WS open " + url);
                try {
                    String passHash = AgentProtocol.hashPass(devicePassword);
                    this.send(AgentProtocol.registerAndroid(deviceName, passHash));
                } catch (Exception e) {
                    Log.e(TAG, "send register failed", e);
                }
            }

            @Override
            public void onMessage(String message) {
                Log.d(TAG, "WS onMessage: " + message);
                JSONObject msg = AgentProtocol.parse(message);
                if (msg == null) return;
                String type = AgentProtocol.type(msg);

                if (AgentProtocol.T_REGISTER_OK.equals(type)) {
                    Log.i(TAG, "register_ok for " + deviceName);
                    CountDownLatch rl = registerLatch;
                    if (rl != null) rl.countDown();
                    if (listener != null) listener.onRegistered();
                } else if (AgentProtocol.T_REGISTER_ERR.equals(type)) {
                    String reason = AgentProtocol.optString(msg, "reason", "unknown");
                    Log.w(TAG, "register_err: " + reason);
                    registerRejected = true;
                    registerRejectReason = reason;
                    CountDownLatch rl = registerLatch;
                    if (rl != null) rl.countDown();
                    CountDownLatch cl = closeLatch;
                    if (cl != null) cl.countDown();
                    if (listener != null) listener.onRegisterRejected(reason);
                } else {
                    try {
                        if (listener != null) listener.onControlMessage(msg);
                    } catch (Exception e) {
                        // Защита: если обработчик упадет, WebSocket-поток продолжит жить
                        Log.e(TAG, "onControlMessage crashed", e);
                    }
                }
            }

            @Override
            public void onClose(int code, String reason, boolean remote) {
                Log.w(TAG, "WS close code=" + code + " reason=" + reason + " remote=" + remote);
                CountDownLatch rl = registerLatch;
                if (rl != null) rl.countDown();
                CountDownLatch cl = closeLatch;
                if (cl != null) cl.countDown();
            }

            @Override
            public void onError(Exception ex) {
                Log.w(TAG, "WS error: " + ex.getMessage());
                CountDownLatch rl = registerLatch;
                if (rl != null) rl.countDown();
                CountDownLatch cl = closeLatch;
                if (cl != null) cl.countDown();
            }
        };

        // ВАЖНО: Включаем автоматический Ping/Pong каждые 15 секунд.
        // Если сеть пропадет, Android поймет это за 15 секунд, а не будет висеть часами.
        client.setConnectionLostTimeout(15);

        boolean opened = false;
        try {
            ws = client;
            opened = client.connectBlocking(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            Log.w(TAG, "connectBlocking threw: " + e.getMessage());
        }
        if (!opened) {
            ws = null;
            try { client.closeBlocking(); } catch (Exception ignored) {}
            return running.get();
        }

        ws = client;

        try {
            CountDownLatch rl = registerLatch;
            if (rl != null) rl.await();

            if (registerRejected) {
                Log.w(TAG, "register rejected permanently: " + registerRejectReason);
                try { client.closeBlocking(); } catch (Exception ignored) {}
                return false;
            }
            if (!running.get()) return false;

            successfulRegistration = true;

            CountDownLatch cl = closeLatch;
            if (cl != null) cl.await();

            if (running.get() && listener != null) {
                listener.onConnectionLost("connection closed");
            }
            return running.get();
        } catch (InterruptedException e) {
            try { client.closeBlocking(); } catch (Exception ignored) {}
            return false;
        } finally {
            ws = null;
        }
    }

    private void closeCurrent() {
        WebSocketClient c = ws;
        ws = null;
        if (c != null) {
            try { c.closeBlocking(); } catch (Exception ignored) {}
        }
    }
}
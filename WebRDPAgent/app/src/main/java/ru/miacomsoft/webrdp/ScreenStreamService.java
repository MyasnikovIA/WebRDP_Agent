package ru.miacomsoft.webrdp;

import android.app.Service;
import android.content.Intent;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.IBinder;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONObject;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpReceiver;
import org.webrtc.ScreenCapturerAndroid;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoCapturer;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class ScreenStreamService extends Service implements SignalingClient.Listener {

    private static final String TAG = "ScreenStreamService";

    public static final String ACTION_START      = "ru.miacomsoft.webrdp.START";
    public static final String ACTION_STOP       = "ru.miacomsoft.webrdp.STOP";
    public static final String ACTION_CONN_ACK   = AgentNotifier.ACTION_CONN_ACK;
    public static final String ACTION_SHARE_FILE = "ru.miacomsoft.webrdp.SHARE_FILE";

    public static final String EXTRA_RESULT_CODE = "rc";
    public static final String EXTRA_RESULT_DATA = "rd";

    private AgentPreferences prefs;
    private SignalingClient signaling;

    private MediaProjection mediaProjection;
    private PeerConnectionFactory pcFactory;
    private EglBase eglBase;
    private VideoCapturer capturer;
    private SurfaceTextureHelper surfaceHelper;
    private VideoSource videoSource;
    private VideoTrack videoTrack;
    private AudioSource audioSource;
    private AudioTrack audioTrack;

    private final Map<String, ClientSession> clients = new ConcurrentHashMap<>();
    private final Map<String, String> pendingRequests = new ConcurrentHashMap<>();

    private volatile boolean started = false;
    private volatile boolean registered = false;
    private volatile boolean shuttingDown = false;

    public static final class ClientSession {
        public final String sessionId;
        public volatile PeerConnection pc;
        public volatile DataChannel dataChannel;
        public ClientSession(String id) { this.sessionId = id; }
    }

    @Override public void onCreate() {
        super.onCreate();
        prefs = AgentPreferences.of(this);
        AgentNotifier.ensureChannels(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();

        if (ACTION_STOP.equals(action)) {
            teardown("user_stop");
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_CONN_ACK.equals(action)) {
            String session = intent.getStringExtra(AgentNotifier.EXTRA_SESSION);
            boolean allow = intent.getBooleanExtra(AgentNotifier.EXTRA_ALLOW, false);
            handleConnAck(session, allow);
            return START_STICKY;
        }

        if (ACTION_SHARE_FILE.equals(action)) {
            String name = intent.getStringExtra("filename");
            String path = intent.getStringExtra("path");
            if (name != null && path != null) broadcastFile(name, path);
            return START_STICKY;
        }

        if (AgentNotifier.startForeground(this, getString(R.string.notif_text_running))) {
            shuttingDown = false;
            final Intent startIntent = intent;
            new Thread(() -> {
                try { maybeStartSignaling(startIntent); }
                catch (Throwable t) { Log.e(TAG, "maybeStartSignaling failed", t); }
            }, "svc-start").start();
        } else {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Nullable @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        teardown("service_destroy");
        super.onDestroy();
    }

    private synchronized void maybeStartSignaling(Intent intent) {
        ensureWebRtcFactory();

        if (intent != null && intent.hasExtra(EXTRA_RESULT_DATA)) {
            int rc = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
            Intent rd = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            try {
                if (videoTrack != null) {
                    Log.i(TAG, "recreating projection");
                    disposeProjection();
                }
                startProjection(rc, rd);
            } catch (Exception e) {
                Log.e(TAG, "startProjection failed", e);
            }
        }

        if (!prefs.isConfigured()) {
            Log.w(TAG, "not configured; ws not started");
            return;
        }

        if (signaling != null && (signaling.isConnected() || started)) {
            started = true;
            return;
        }

        started = true;
        shuttingDown = false;
        signaling = new SignalingClient(prefs.getRelayUrl(), prefs.getDeviceName(), prefs.getDevicePassword(), this);
        signaling.start();
    }

    private void startProjection(int resultCode, Intent data) {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        mediaProjection = mpm.getMediaProjection(resultCode, data);
        if (mediaProjection == null) throw new IllegalStateException("MediaProjection null");

        capturer = new ScreenCapturerAndroid(data, new MediaProjection.Callback() {
            @Override public void onStop() { Log.w(TAG, "ScreenCapturer stopped"); }
        });
        surfaceHelper = SurfaceTextureHelper.create("ScreenCapture", eglBase.getEglBaseContext());
        videoSource = pcFactory.createVideoSource(capturer.isScreencast());
        capturer.initialize(surfaceHelper, this, videoSource.getCapturerObserver());
        capturer.startCapture(1280, 720, 30);
        videoTrack = pcFactory.createVideoTrack("screen0", videoSource);
        Log.i(TAG, "Projection started");
    }

    private synchronized void ensureWebRtcFactory() {
        if (pcFactory != null) return;
        PeerConnectionFactory.InitializationOptions init =
                PeerConnectionFactory.InitializationOptions.builder(this)
                        .setEnableInternalTracer(false).createInitializationOptions();
        PeerConnectionFactory.initialize(init);
        eglBase = EglBase.create();

        JavaAudioDeviceModule adm = JavaAudioDeviceModule.builder(this)
                .setUseHardwareAcousticEchoCanceler(true)
                .setUseHardwareNoiseSuppressor(true)
                .createAudioDeviceModule();

        pcFactory = PeerConnectionFactory.builder()
                .setAudioDeviceModule(adm)
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(eglBase.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(eglBase.getEglBaseContext()))
                .createPeerConnectionFactory();

        audioSource = pcFactory.createAudioSource(new MediaConstraints());
        audioTrack  = pcFactory.createAudioTrack("audio0", audioSource);
    }

    @Override
    public void onRegistered() {
        if (shuttingDown) return;
        registered = true;
        AgentNotifier.startForeground(this, getString(R.string.notif_text_registered));
    }

    @Override
    public void onRegisterRejected(String reason) {
        registered = false;
        started = false;
        AgentNotifier.startForeground(this, getString(R.string.notif_text_register_err, reason));
    }

    @Override
    public void onConnectionLost(String reason) {
        if (shuttingDown) return;
        registered = false;
        AgentNotifier.startForeground(this, getString(R.string.notif_text_offline));
    }

    @Override
    public void onControlMessage(JSONObject msg) {
        String t = AgentProtocol.type(msg);

        if (AgentProtocol.T_CONN_REQUEST.equals(t)) {
            handleConnRequest(AgentProtocol.optString(msg, "session", ""), AgentProtocol.optString(msg, "from", ""));
        } else if (AgentProtocol.T_CONN_CANCEL.equals(t)) {
            String sid = AgentProtocol.optString(msg, "session", "");
            pendingRequests.remove(sid);
            AgentNotifier.cancelConnRequest(this, sid);
        } else if (AgentProtocol.T_OFFER.equals(t)) {
            handleOffer(AgentProtocol.optString(msg, "session", ""), AgentProtocol.optString(msg, "sdp", ""));
        } else if (AgentProtocol.T_ICE.equals(t)) {
            handleIce(msg);
        } else if (AgentProtocol.T_SESSION_CLOSED.equals(t)) {
            closeClient(AgentProtocol.optString(msg, "session", ""));
        }
    }

    private void handleConnRequest(String session, String from) {
        if (session.isEmpty()) return;
        pendingRequests.put(session, from);
        if (prefs.isAutoApprove()) {
            handleConnAck(session, true);
        } else {
            AgentNotifier.showConnRequest(this, session, from);
        }
    }

    private void handleConnAck(String session, boolean allow) {
        if (session == null) return;
        pendingRequests.remove(session);
        AgentNotifier.cancelConnRequest(this, session);
        if (signaling != null) signaling.send(AgentProtocol.connAck(session, allow));
    }

    // ИСПРАВЛЕНИЕ: Асинхронная обработка offer, чтобы не блокировать WebSocket-поток
    private void handleOffer(String session, String sdp) {
        if (session.isEmpty() || sdp.isEmpty()) return;
        if (videoTrack == null) {
            Log.w(TAG, "offer received but projection not started");
            return;
        }
        try {
            closeClient(session);
            ClientSession cs = new ClientSession(session);
            clients.put(session, cs);

            PeerConnection pc = createPeerConnection(session);
            if (pc == null) { clients.remove(session); return; }
            cs.pc = pc;

            if (videoTrack != null) pc.addTrack(videoTrack, Collections.singletonList("stream_id"));
            if (audioTrack != null) pc.addTrack(audioTrack, Collections.singletonList("stream_id"));

            pc.setRemoteDescription(new SimpleSdpObserver() {
                @Override
                public void onSetSuccess() {
                    pc.createAnswer(new SimpleSdpObserver() {
                        @Override
                        public void onCreateSuccess(SessionDescription sdpAns) {
                            pc.setLocalDescription(new SimpleSdpObserver() {
                                @Override
                                public void onSetSuccess() {
                                    if (signaling != null) {
                                        signaling.send(AgentProtocol.answer(session, sdpAns.description));
                                    }
                                }
                                @Override
                                public void onSetFailure(String s) {
                                    Log.e(TAG, "setLocalDescription failed: " + s);
                                    closeClient(session);
                                }
                            }, sdpAns);
                        }
                        @Override
                        public void onCreateFailure(String s) {
                            Log.e(TAG, "createAnswer failed: " + s);
                            closeClient(session);
                        }
                    }, new MediaConstraints());
                }
                @Override
                public void onSetFailure(String s) {
                    Log.e(TAG, "setRemoteDescription failed: " + s);
                    closeClient(session);
                }
            }, new SessionDescription(SessionDescription.Type.OFFER, sdp));

        } catch (Exception e) {
            Log.e(TAG, "handleOffer error", e);
            closeClient(session);
        }
    }

    private void handleIce(JSONObject msg) {
        String session = AgentProtocol.optString(msg, "session", "");
        ClientSession cs = clients.get(session);
        if (cs == null || cs.pc == null) return;

        IceCandidate c = new IceCandidate(
                AgentProtocol.optString(msg, "sdpMid", ""),
                AgentProtocol.optInt(msg, "sdpMLineIndex", 0),
                AgentProtocol.optString(msg, "candidate", ""));
        try { cs.pc.addIceCandidate(c); } catch (Exception ignored) {}
    }

    private PeerConnection createPeerConnection(final String sessionId) {
        List<PeerConnection.IceServer> ice = new ArrayList<>();
        PeerConnection.RTCConfiguration cfg = new PeerConnection.RTCConfiguration(ice);
        cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        cfg.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;

        return pcFactory.createPeerConnection(cfg, new PeerConnection.Observer() {
            @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
            @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
                if (s == PeerConnection.IceConnectionState.FAILED || s == PeerConnection.IceConnectionState.CLOSED) {
                    closeClient(sessionId);
                }
            }
            @Override public void onIceConnectionReceivingChange(boolean b) {}
            @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {}
            @Override public void onIceCandidate(IceCandidate c) {
                if (c != null && signaling != null) signaling.send(AgentProtocol.ice(sessionId, c.sdpMid, c.sdpMLineIndex, c.sdp));
            }
            @Override public void onIceCandidatesRemoved(IceCandidate[] c) {}
            @Override public void onAddStream(MediaStream s) {}
            @Override public void onRemoveStream(MediaStream s) {}
            @Override public void onAddTrack(RtpReceiver r, MediaStream[] s) {}
            @Override public void onRenegotiationNeeded() {}
            @Override public void onDataChannel(DataChannel dc) {
                ClientSession cs = clients.get(sessionId);
                if (cs != null) cs.dataChannel = dc;
                dc.registerObserver(new DataChannel.Observer() {
                    @Override public void onBufferedAmountChange(long l) {}
                    @Override public void onStateChange() {}
                    @Override public void onMessage(DataChannel.Buffer buffer) {
                        try {
                            byte[] bytes = new byte[buffer.data.remaining()];
                            buffer.data.get(bytes);
                            handleDataChannelMessage(sessionId, new String(bytes, "UTF-8"));
                        } catch (Exception ignored) {}
                    }
                });
            }
        });
    }

    private String getHttpBaseUrl() {
        String wsUrl = prefs.getRelayUrl();
        if (wsUrl == null || wsUrl.isEmpty()) return "http://127.0.0.1:8080";
        String httpUrl = wsUrl.replace("ws://", "http://").replace("wss://", "https://");
        if (httpUrl.contains(":8081")) httpUrl = httpUrl.replace(":8081", ":8080");
        return httpUrl.endsWith("/") ? httpUrl.substring(0, httpUrl.length() - 1) : httpUrl;
    }

    private void handleDataChannelMessage(String sessionId, String json) {
        try {
            JSONObject o = new JSONObject(json);
            String t = o.optString("t", "");

            if ("upload_ready".equals(t)) {
                String name = o.optString("name", "upload.bin");
                String urlPath = o.optString("url", "");
                if (!urlPath.isEmpty()) {
                    String fullUrl = getHttpBaseUrl() + urlPath;
                    new Thread(() -> downloadFile(fullUrl, name)).start();
                }
                return;
            }

            RemoteControlAccessibilityService.handleMessage(json);
        } catch (Exception ignored) {}
    }

    private void downloadFile(String fileUrl, String fileName) {
        try (InputStream in = new URL(fileUrl).openStream()) {
            FileUtil.saveStreamToDownloads(this, fileName, in);
            Log.i(TAG, "File downloaded from server: " + fileName);
        } catch (Exception e) {
            Log.e(TAG, "Download failed: " + e.getMessage());
        }
    }

    private void broadcastFile(String name, String path) {
        new Thread(() -> {
            try {
                java.io.File f = new java.io.File(path);
                if (!f.exists()) return;

                String uploadUrl = getHttpBaseUrl() + "/api/upload?name=" + URLEncoder.encode(name, "UTF-8");
                HttpURLConnection conn = (HttpURLConnection) new URL(uploadUrl).openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                try (OutputStream os = conn.getOutputStream(); FileInputStream fis = new FileInputStream(f)) {
                    byte[] buf = new byte[8192]; int n;
                    while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
                }
                int code = conn.getResponseCode();

                if (code == 200) {
                    JSONObject msg = new JSONObject()
                            .put("t", "download")
                            .put("filename", name)
                            .put("url", "/api/download?name=" + URLEncoder.encode(name, "UTF-8"));
                    byte[] bytes = msg.toString().getBytes("UTF-8");
                    for (ClientSession cs : clients.values()) {
                        if (cs.dataChannel != null && cs.dataChannel.state() == DataChannel.State.OPEN) {
                            cs.dataChannel.send(new DataChannel.Buffer(ByteBuffer.wrap(bytes), false));
                        }
                    }
                } else {
                    Log.e(TAG, "Upload failed, HTTP code: " + code);
                }
            } catch (Exception e) {
                Log.e(TAG, "broadcastFile err", e);
            }
        }).start();
    }

    private void closeClient(String sessionId) {
        ClientSession cs = clients.remove(sessionId);
        if (cs == null) return;
        try { if (cs.dataChannel != null) cs.dataChannel.close(); } catch (Exception ignored) {}
        try { if (cs.pc != null) cs.pc.close(); } catch (Exception ignored) {}
    }

    private synchronized void teardown(String reason) {
        if (shuttingDown) return;
        shuttingDown = true;

        started = false;
        registered = false;
        pendingRequests.clear();

        if (signaling != null) { signaling.stop(); signaling = null; }
        for (String id : new ArrayList<>(clients.keySet())) closeClient(id);
        disposeProjection();

        if (pcFactory != null) { pcFactory.dispose(); pcFactory = null; }
        if (eglBase != null) { eglBase.release(); eglBase = null; }

        AgentNotifier.cancelAllRequests(this);
        try { stopForeground(true); } catch (Exception ignored) {}
    }

    private void disposeProjection() {
        try { if (capturer != null) capturer.stopCapture(); } catch (Exception ignored) {}
        try { if (capturer != null) capturer.dispose(); } catch (Exception ignored) {}
        capturer = null;
        if (videoTrack != null) { videoTrack.dispose(); videoTrack = null; }
        if (videoSource != null) { videoSource.dispose(); videoSource = null; }
        if (audioTrack != null) { audioTrack.dispose(); audioTrack = null; }
        if (audioSource != null) { audioSource.dispose(); audioSource = null; }
        if (mediaProjection != null) { mediaProjection.stop(); mediaProjection = null; }
        if (surfaceHelper != null) { surfaceHelper.dispose(); surfaceHelper = null; }
    }

    private static class SimpleSdpObserver implements org.webrtc.SdpObserver {
        @Override public void onCreateSuccess(SessionDescription sdp) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String s) {}
        @Override public void onSetFailure(String s) {}
    }
}
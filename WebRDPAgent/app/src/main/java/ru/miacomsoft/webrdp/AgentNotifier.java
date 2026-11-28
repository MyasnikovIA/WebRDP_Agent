package ru.miacomsoft.webrdp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Уведомления Android-агента:
 *  - CHANNEL_STATUS   — постоянное (FGS) «WebRDP работает»;
 *  - CHANNEL_REQUESTS — высокий приоритет, actions «Разрешить/Отклонить».
 *
 * Action-ы ведут в {@link ScreenStreamService} с action=ACTION_CONN_ACK
 * и extras session/allow/from.
 */
public final class AgentNotifier {

    private static final String TAG = "AgentNotifier";

    public static final String ACTION_CONN_ACK = "ru.miacomsoft.webrdp.CONN_ACK";
    public static final String EXTRA_SESSION   = "session";
    public static final String EXTRA_ALLOW     = "allow";
    public static final String EXTRA_FROM      = "from";

    public static final String CHANNEL_STATUS   = "webrdp_status";
    public static final String CHANNEL_REQUESTS = "webrdp_requests";

    public static final int NOTIF_ID_STATUS       = 1001;
    public static final int NOTIF_ID_REQUEST_BASE = 2000;
    private static final int REQUEST_ID_RANGE     = 1000;

    private static final Set<Integer> activeRequestIds = ConcurrentHashMap.newKeySet();

    private AgentNotifier() {}

    public static void ensureChannels(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;

        NotificationChannel status = new NotificationChannel(CHANNEL_STATUS,
                ctx.getString(R.string.notif_channel_status_name), NotificationManager.IMPORTANCE_LOW);
        status.setShowBadge(false);
        status.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);

        NotificationChannel req = new NotificationChannel(CHANNEL_REQUESTS,
                ctx.getString(R.string.notif_channel_requests_name), NotificationManager.IMPORTANCE_HIGH);
        req.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);

        nm.createNotificationChannel(status);
        nm.createNotificationChannel(req);
    }

    public static boolean startForeground(Service svc, String text) {
        Notification n = new NotificationCompat.Builder(svc, CHANNEL_STATUS)
                .setContentTitle(svc.getString(R.string.app_name))
                .setContentText(text)
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .build();
        try {
            svc.startForeground(NOTIF_ID_STATUS, n);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed: " + e.getMessage(), e);
            return false;
        }
    }

    public static void showConnRequest(Context ctx, String session, String from) {
        if (session == null || session.isEmpty()) return;

        NotificationManagerCompat nm = NotificationManagerCompat.from(ctx);
        if (!nm.areNotificationsEnabled()) {
            Log.w(TAG, "POST_NOTIFICATIONS not granted; conn_request suppressed");
            return;
        }

        int id = notifIdForSession(session);
        PendingIntent allowPi = buildAckPendingIntent(ctx, session, from, true, 1);
        PendingIntent denyPi  = buildAckPendingIntent(ctx, session, from, false, 2);

        Notification n = new NotificationCompat.Builder(ctx, CHANNEL_REQUESTS)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(ctx.getString(R.string.confirm_title))
                .setContentText(ctx.getString(R.string.confirm_message, from))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .addAction(0, ctx.getString(R.string.confirm_deny), denyPi)
                .addAction(0, ctx.getString(R.string.confirm_allow), allowPi)
                .build();

        activeRequestIds.add(id);
        try { nm.notify(id, n); }
        catch (SecurityException se) {
            activeRequestIds.remove(id);
            Log.w(TAG, "notify failed: " + se.getMessage());
        }
    }

    public static void cancelConnRequest(Context ctx, String session) {
        if (session == null || session.isEmpty()) return;
        int id = notifIdForSession(session);
        activeRequestIds.remove(id);
        NotificationManagerCompat.from(ctx).cancel(id);
    }

    public static void cancelAllRequests(Context ctx) {
        NotificationManagerCompat nm = NotificationManagerCompat.from(ctx);
        for (Integer id : activeRequestIds) if (id != null) nm.cancel(id);
        activeRequestIds.clear();
    }

    private static PendingIntent buildAckPendingIntent(Context ctx, String session, String from,
                                                       boolean allow, int reqCode) {
        Intent i = new Intent(ctx, ScreenStreamService.class);
        i.setAction(ACTION_CONN_ACK);
        i.putExtra(EXTRA_SESSION, session);
        i.putExtra(EXTRA_ALLOW, allow);
        i.putExtra(EXTRA_FROM, from);

        int rc = reqCode * 1000 + notifIdForSession(session);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return PendingIntent.getForegroundService(ctx, rc, i, flags);
        }
        return PendingIntent.getService(ctx, rc, i, flags);
    }

    private static int notifIdForSession(String session) {
        if (session == null) return NOTIF_ID_REQUEST_BASE;
        return NOTIF_ID_REQUEST_BASE + Math.floorMod(session.hashCode(), REQUEST_ID_RANGE);
    }
}
package ru.miacomsoft.webrdp;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

public class AutoStartActivity extends Activity {
    private static final int REQ_PROJ = 991;

    @Override protected void onCreate(@Nullable Bundle b) {
        super.onCreate(b);
        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJ);
    }

    @Override protected void onActivityResult(int rc, int resultCode, Intent data) {
        super.onActivityResult(rc, resultCode, data);
        if (rc == REQ_PROJ) {
            Intent svc = new Intent(this, ScreenStreamService.class);
            if (resultCode == RESULT_OK && data != null) {
                svc.setAction(ScreenStreamService.ACTION_START)
                        .putExtra(ScreenStreamService.EXTRA_RESULT_CODE, resultCode)
                        .putExtra(ScreenStreamService.EXTRA_RESULT_DATA, data);
            } else {
                // Пользователь отклонил запрос экрана
                svc.setAction(ScreenStreamService.ACTION_PROJECTION_DENIED);
            }
            ContextCompat.startForegroundService(this, svc);
            finish();
        }
    }
}
package ru.miacomsoft.webrdp;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity {

    private static final int REQ_PROJ = 101;
    private static final int REQ_PERM = 102;

    private EditText etRelayUrl, etName, etPass;
    private CheckBox cbAutostart, cbAutoApprove;
    private TextView tvAccStatus, tvOverlayStatus, tvNotifStatus;
    private AgentPreferences prefs;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        prefs = AgentPreferences.of(this);

        etRelayUrl     = findViewById(R.id.etRelayUrl);
        etName         = findViewById(R.id.etName);
        etPass         = findViewById(R.id.etPass);
        cbAutostart    = findViewById(R.id.cbAutostart);
        cbAutoApprove  = findViewById(R.id.cbAutoApprove);
        tvAccStatus    = findViewById(R.id.tvAccStatus);
        tvOverlayStatus = findViewById(R.id.tvOverlayStatus);
        tvNotifStatus  = findViewById(R.id.tvNotifStatus);

        Button btnAcc       = findViewById(R.id.btnEnableAccessibility);
        Button btnOverlay   = findViewById(R.id.btnOverlayPermission);
        Button btnBattery   = findViewById(R.id.btnBatteryOptimization);
        Button btnAppInfo   = findViewById(R.id.btnAppInfo);
        Button btnNotifPerm = findViewById(R.id.btnNotifications);
        Button btnSave      = findViewById(R.id.btnSave);
        Button btnStart     = findViewById(R.id.btnStart);
        Button btnStop      = findViewById(R.id.btnStop);

        loadSettings();
        requestRuntimePermissions();

        btnAcc.setOnClickListener(v -> {
            Toast.makeText(this, "Найдите «WebRDP» и включите", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        });
        btnOverlay.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } else {
                toast("Разрешение уже выдано");
            }
        });
        btnBattery.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName()));
                try { startActivity(i); } catch (Exception e) { toast("Не удалось открыть"); }
            }
        });
        btnAppInfo.setOnClickListener(v -> {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            try { startActivity(i); } catch (Exception ignored) {}
        });
        btnNotifPerm.setOnClickListener(v -> requestRuntimePermissions());

        btnSave.setOnClickListener(v -> { saveSettings(); toast("Настройки сохранены"); });
        btnStart.setOnClickListener(v -> requestProjection());
        btnStop.setOnClickListener(v -> {
            startService(new Intent(this, ScreenStreamService.class)
                    .setAction(ScreenStreamService.ACTION_STOP));
            toast("Сервис остановлен");
        });
    }

    @Override protected void onResume() { super.onResume(); updatePermissionsStatus(); }

    private void updatePermissionsStatus() {
        boolean acc = isAccessibilityServiceEnabled();
        tvAccStatus.setText(acc ? "Управление: ВКЛ" : "Управление: ВЫКЛ");
        tvAccStatus.setTextColor(acc ? 0xFF388E3C : 0xFFD32F2F);

        boolean overlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this);
        tvOverlayStatus.setText(overlay ? "Автозапуск экрана: РАЗРЕШЕН" : "Автозапуск экрана: ЗАПРЕЩЕН");
        tvOverlayStatus.setTextColor(overlay ? 0xFF388E3C : 0xFFD32F2F);

        boolean notif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
        tvNotifStatus.setText(notif ? "Уведомления: РАЗРЕШЕНЫ" : "Уведомления: ЗАПРЕЩЕНЫ");
        tvNotifStatus.setTextColor(notif ? 0xFF388E3C : 0xFFD32F2F);
    }

    private boolean isAccessibilityServiceEnabled() {
        String service = getPackageName() + "/" + RemoteControlAccessibilityService.class.getCanonicalName();
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            TextUtils.SimpleStringSplitter sp = new TextUtils.SimpleStringSplitter(':');
            sp.setString(enabled);
            while (sp.hasNext()) if (sp.next().equalsIgnoreCase(service)) return true;
        } catch (Exception ignored) {}
        return false;
    }

    private void requestRuntimePermissions() {
        List<String> perms = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.RECORD_AUDIO);
        }
        if (!perms.isEmpty()) ActivityCompat.requestPermissions(this,
                perms.toArray(new String[0]), REQ_PERM);
    }

    private void loadSettings() {
        etRelayUrl.setText(prefs.getRelayUrl());
        etName.setText(prefs.getDeviceName());
        etPass.setText(prefs.getDevicePassword());
        cbAutostart.setChecked(prefs.isAutostart());
        cbAutoApprove.setChecked(prefs.isAutoApprove());
    }

    private void saveSettings() {
        String url = etRelayUrl.getText().toString().trim();
        String name = etName.getText().toString().trim();
        String pass = etPass.getText().toString();
        String err = AgentPreferences.validate(url, name, pass);
        if (err != null) { toast(err); return; }
        prefs.setRelayUrl(url);
        prefs.setDeviceName(name);
        prefs.setDevicePassword(pass);
        prefs.setAutostart(cbAutostart.isChecked());
        prefs.setAutoApprove(cbAutoApprove.isChecked());
    }

    private void requestProjection() {
        saveSettings();
        if (!prefs.isConfigured()) return;
        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJ);
    }

    @Override
    protected void onActivityResult(int rc, int resultCode, Intent data) {
        super.onActivityResult(rc, resultCode, data);
        if (rc == REQ_PROJ) {
            if (resultCode == RESULT_OK && data != null) {
                Intent svc = new Intent(this, ScreenStreamService.class)
                        .setAction(ScreenStreamService.ACTION_START)
                        .putExtra(ScreenStreamService.EXTRA_RESULT_CODE, resultCode)
                        .putExtra(ScreenStreamService.EXTRA_RESULT_DATA, data);
                ContextCompat.startForegroundService(this, svc);
                toast("Трансляция запускается…");
            } else {
                toast("Разрешение не получено");
            }
        }
    }

    @Override public void onRequestPermissionsResult(int rc, @NonNull String[] p, @NonNull int[] g) {
        super.onRequestPermissionsResult(rc, p, g);
        updatePermissionsStatus();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
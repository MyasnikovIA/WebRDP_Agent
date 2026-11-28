package ru.miacomsoft.webrdp;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Log;

import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class ShareActivity extends Activity {
    private static final String TAG = "ShareActivity";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        String action = intent.getAction();

        if (Intent.ACTION_SEND.equals(action)) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri != null) new Thread(() -> processUris(List.of(uri))).start();
            else finish();
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null && !uris.isEmpty()) new Thread(() -> processUris(uris)).start();
            else finish();
        } else finish();
    }

    private void processUris(List<Uri> uris) {
        File cacheDir = new File(getCacheDir(), "shared_files");
        if (!cacheDir.exists()) cacheDir.mkdirs();

        String finalName;
        File finalFile = null;
        if (uris.size() == 1) {
            Uri uri = uris.get(0);
            DocumentFile doc = DocumentFile.fromSingleUri(this, uri);
            if (doc != null && doc.isDirectory()) {
                finalName = "dir_" + System.currentTimeMillis() + ".zip";
                finalFile = new File(cacheDir, finalName);
                try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(finalFile))) {
                    zipDirectory(doc, "", zos);
                } catch (Exception e) { Log.e(TAG, "zip dir", e); }
            } else {
                finalName = getFileName(uri);
                finalFile = new File(cacheDir, finalName);
                try (InputStream is = getContentResolver().openInputStream(uri);
                     OutputStream os = new FileOutputStream(finalFile)) {
                    if (is != null) {
                        byte[] buf = new byte[8192]; int n;
                        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                    }
                } catch (Exception e) { Log.e(TAG, "copy", e); }
            }
        } else {
            finalName = "archive_" + System.currentTimeMillis() + ".zip";
            finalFile = new File(cacheDir, finalName);
            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(finalFile))) {
                for (Uri uri : uris) {
                    DocumentFile doc = DocumentFile.fromSingleUri(this, uri);
                    if (doc == null) continue;
                    if (doc.isDirectory()) zipDirectory(doc, doc.getName() + "/", zos);
                    else {
                        zos.putNextEntry(new ZipEntry(getFileName(uri)));
                        try (InputStream is = getContentResolver().openInputStream(uri)) {
                            if (is != null) {
                                byte[] buf = new byte[8192]; int n;
                                while ((n = is.read(buf)) > 0) zos.write(buf, 0, n);
                            }
                        }
                        zos.closeEntry();
                    }
                }
            } catch (Exception e) { Log.e(TAG, "zip", e); }
        }

        if (finalFile != null) {
            Intent svc = new Intent(this, ScreenStreamService.class)
                    .setAction(ScreenStreamService.ACTION_SHARE_FILE)
                    .putExtra("filename", finalName)
                    .putExtra("path", finalFile.getAbsolutePath());
            ContextCompat.startForegroundService(this, svc);
        }
        runOnUiThread(this::finish);
    }

    private void zipDirectory(DocumentFile dir, String base, ZipOutputStream zos) throws Exception {
        for (DocumentFile f : dir.listFiles()) {
            if (f.isDirectory()) zipDirectory(f, base + f.getName() + "/", zos);
            else {
                zos.putNextEntry(new ZipEntry(base + f.getName()));
                try (InputStream is = getContentResolver().openInputStream(f.getUri())) {
                    if (is != null) {
                        byte[] buf = new byte[8192]; int n;
                        while ((n = is.read(buf)) > 0) zos.write(buf, 0, n);
                    }
                }
                zos.closeEntry();
            }
        }
    }

    private String getFileName(Uri uri) {
        String result = null;
        if ("content".equals(uri.getScheme())) {
            try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) result = c.getString(idx);
                }
            }
        }
        if (result == null) {
            result = uri.getPath();
            int cut = result.lastIndexOf('/');
            if (cut != -1) result = result.substring(cut + 1);
        }
        return result != null ? result : "file_" + System.currentTimeMillis();
    }
}
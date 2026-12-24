package com.tokay.gkdrulebuilder;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    private static final int REQ_FILE_CHOOSER = 1001;

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private boolean pageReady = false;
    private String pendingSharedBase64 = null;
    private String pendingSharedName = null;
    private final LocalSubServer localSubServer = new LocalSubServer();

    // GKD 外部调用（ExposeService / HTTP 服务）相关常量
    private static final String GKD_PKG = "li.songe.gkd";
    private static final String GKD_DEBUG_PKG = "li.songe.gkd.debug";
    private static final String GKD_EXPOSE_SERVICE = "li.gkd.app.service.ExposeService";
    private static final String GKD_HTTP_SERVICE = "li.gkd.app.service.DebugService";
    private static final int GKD_DEFAULT_HTTP_PORT = 8888;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        webView = new WebView(this);
        setContentView(webView);

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        ws.setDatabaseEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setMediaPlaybackRequiresUserGesture(false);

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pageReady = true;
                deliverPendingSharedZip();
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                } catch (Exception e) {
                    Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                    fallback.addCategory(Intent.CATEGORY_OPENABLE);
                    fallback.setType("*/*");
                    startActivityForResult(Intent.createChooser(fallback, "选择快照文件"), REQ_FILE_CHOOSER);
                }
                return true;
            }
        });

        handleIncomingIntent(getIntent());
        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER && filePathCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                    int count = data.getClipData().getItemCount();
                    results = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        results[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        localSubServer.stop();
        super.onDestroy();
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri streamUri = null;
        if (Intent.ACTION_SEND.equals(action)) {
            streamUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        } else if (Intent.ACTION_VIEW.equals(action)) {
            streamUri = intent.getData();
        }
        if (streamUri == null) return;

        final Uri finalUri = streamUri;
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(finalUri);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                if (in == null) return;
                byte[] buf = new byte[8192];
                int len;
                while ((len = in.read(buf)) != -1) {
                    out.write(buf, 0, len);
                }
                String b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                String name = queryDisplayName(finalUri);
                runOnUiThread(() -> {
                    pendingSharedBase64 = b64;
                    pendingSharedName = name;
                    deliverPendingSharedZip();
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "读取分享快照失败", Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void deliverPendingSharedZip() {
        if (!pageReady || pendingSharedBase64 == null) return;
        String b64 = pendingSharedBase64;
        String name = pendingSharedName != null ? pendingSharedName : "snapshot.zip";
        pendingSharedBase64 = null;
        pendingSharedName = null;
        String js = "window.onAndroidSharedZipBase64 && window.onAndroidSharedZipBase64("
                + JSONObject.quote(b64) + "," + JSONObject.quote(name) + ");";
        webView.evaluateJavascript(js, null);
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Exception ignored) {
        }
        return "snapshot.zip";
    }

    // =========================================================
    // GKD 外部调用：触发抓取快照（ExposeService）并通过 HTTP 取回
    // =========================================================
    private void postGkdStatus(String msg, String type) {
        runOnUiThread(() -> {
            if (webView == null) return;
            String js = "window.onGkdCaptureStatus && window.onGkdCaptureStatus("
                    + JSONObject.quote(msg) + "," + JSONObject.quote(type) + ");";
            webView.evaluateJavascript(js, null);
        });
    }

    private static String extractGkdToken(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        Matcher m = Pattern.compile("--es\\s+token\\s+([^\\s\"'&]+)").matcher(s);
        if (m.find()) return m.group(1).trim();
        m = Pattern.compile("(?:^|\\s)token\\s*[=:]?\\s*([A-Za-z0-9_-]+)").matcher(s);
        if (m.find()) return m.group(1).trim();
        if (s.matches("[A-Za-z0-9_-]+")) return s;
        String[] parts = s.split("\\s+");
        return parts[parts.length - 1].replace("\"", "").replace("'", "").trim();
    }

    private static int parseGkdPort(String portStr) {
        try {
            int p = Integer.parseInt(portStr == null ? "" : portStr.trim());
            if (p > 0 && p < 65536) return p;
        } catch (Exception ignored) {
        }
        return GKD_DEFAULT_HTTP_PORT;
    }

    private String findGkdPackage() {
        for (String pkg : new String[]{GKD_PKG, GKD_DEBUG_PKG}) {
            try {
                getPackageManager().getPackageInfo(pkg, 0);
                return pkg;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private byte[] gkdHttp(int port, String path, String body, int[] codeOut) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://127.0.0.1:" + port + path);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(1200);
            conn.setReadTimeout(20000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            int code = conn.getResponseCode();
            if (codeOut != null) codeOut[0] = code;
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) return null;
            try (InputStream is = in; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                return bos.toByteArray();
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private List<Long> gkdSnapshotIds(int port) {
        int[] code = {-1};
        byte[] body = gkdHttp(port, "/api/getSnapshots", "{}", code);
        if (body == null || code[0] != 200) return null;
        try {
            JSONArray arr = new JSONArray(new String(body, StandardCharsets.UTF_8));
            List<Long> ids = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && o.has("id")) ids.add(o.optLong("id"));
            }
            return ids;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean startGkdService(String pkg, String serviceClass, String token, boolean capture) {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName(pkg, serviceClass));
            if (getPackageManager().resolveService(i, 0) == null) return false;
            i.putExtra("token", token);
            if (capture) {
                i.putExtra("method", "capture-snapshot");
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i);
            } else {
                startService(i);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void requestOverlayPermission() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private void bringAppToFront() {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private void captureFromGkdWorker(String tokenInput, int port, boolean autoStartHttp, int delaySeconds) {
        try {
            String token = extractGkdToken(tokenInput);
            if (token.isEmpty()) {
                postGkdStatus("请先填写 GKD 外部调用 Token，或粘贴 GKD 里复制的完整命令", "err");
                return;
            }
            String pkg = findGkdPackage();
            if (pkg == null) {
                postGkdStatus("未检测到 GKD（li.songe.gkd），请先安装或更新 GKD", "err");
                return;
            }

            if (delaySeconds > 0) {
                runOnUiThread(() -> moveTaskToBack(true));
                Thread.sleep(delaySeconds * 1000L);
            }

            List<Long> ids = gkdSnapshotIds(port);
            if (ids == null) {
                if (!autoStartHttp) {
                    postGkdStatus("GKD 的 HTTP 服务未运行（127.0.0.1:" + port + "）。请在 GKD → 设置 → 高级设置 → HTTP服务 中开启，或勾选「自动开启 GKD HTTP 服务」", "err");
                    return;
                }
                postGkdStatus("正在开启 GKD 的 HTTP 服务（用于取回快照）...", "info");
                if (!startGkdService(pkg, GKD_HTTP_SERVICE, token, false)) {
                    postGkdStatus("无法启动 GKD HTTP 服务：Token 可能不正确，或 GKD 版本过旧", "err");
                    return;
                }
                for (int i = 0; i < 15 && ids == null; i++) {
                    Thread.sleep(300);
                    ids = gkdSnapshotIds(port);
                }
                if (ids == null) {
                    postGkdStatus("连接 GKD HTTP 服务失败：请检查 Token 是否正确（GKD → 设置 → 高级设置 → 外部调用）", "err");
                    return;
                }
            }

            long beforeMax = 0;
            for (long id : ids) {
                if (id > beforeMax) beforeMax = id;
            }

            long startedAt = System.currentTimeMillis();
            postGkdStatus("正在调用 GKD 抓取当前屏幕...", "info");
            if (!startGkdService(pkg, GKD_EXPOSE_SERVICE, token, true)) {
                postGkdStatus("启动 GKD 快照服务失败：当前 GKD 版本可能不支持外部调用，请更新 GKD", "err");
                return;
            }

            long foundId = -1;
            long deadline = System.currentTimeMillis() + 12000;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(400);
                List<Long> now = gkdSnapshotIds(port);
                if (now == null) continue;
                for (long id : now) {
                    if (id > beforeMax && id >= startedAt - 2000 && id > foundId) foundId = id;
                }
                if (foundId > 0) break;
            }
            if (foundId <= 0) {
                postGkdStatus("未收到新快照：请确认 GKD 无障碍服务已开启、Token 正确（若 GKD 提示 token 无效请重新复制）", "err");
                return;
            }

            postGkdStatus("快照已生成，正在取回...", "info");
            byte[] snapshotBytes = gkdHttp(port, "/api/getSnapshot", "{\"id\":" + foundId + "}", null);
            byte[] shotBytes = gkdHttp(port, "/api/getScreenshot", "{\"id\":" + foundId + "}", null);
            if (snapshotBytes == null || shotBytes == null) {
                postGkdStatus("取回快照内容失败：GKD 可能尚未保存完成，请重试", "err");
                return;
            }
            final String snapshotJson = new String(snapshotBytes, StandardCharsets.UTF_8);
            final String shotB64 = Base64.encodeToString(shotBytes, Base64.NO_WRAP);
            runOnUiThread(() -> {
                bringAppToFront();
                if (webView == null) return;
                String js = "window.onGkdCapturedSnapshot && window.onGkdCapturedSnapshot("
                        + JSONObject.quote(snapshotJson) + "," + JSONObject.quote(shotB64) + ");";
                webView.evaluateJavascript(js, null);
            });
        } catch (Exception e) {
            postGkdStatus("抓取失败：" + e.getMessage(), "err");
        }
    }

    private class AndroidBridge {
        @JavascriptInterface
        public void copyToClipboard(String text) {
            runOnUiThread(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("GKD", text));
                }
            });
        }

        @JavascriptInterface
        public void saveData(String key, String value) {
            try {
                File dir = new File(getFilesDir(), "store");
                if (!dir.exists()) dir.mkdirs();
                String safe = key.replaceAll("[^a-zA-Z0-9._-]", "_");
                try (FileOutputStream fos = new FileOutputStream(new File(dir, safe + ".json"))) {
                    fos.write(value.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {
            }
        }

        @JavascriptInterface
        public String loadData(String key) {
            try {
                File dir = new File(getFilesDir(), "store");
                String safe = key.replaceAll("[^a-zA-Z0-9._-]", "_");
                File f = new File(dir, safe + ".json");
                if (!f.exists()) return "";
                try (FileInputStream fis = new FileInputStream(f);
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = fis.read(buf)) != -1) out.write(buf, 0, n);
                    return out.toString("UTF-8");
                }
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public boolean saveFileToDownloads(String filename, String content) {
            try {
                byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, filename);
                    values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) return false;
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) return false;
                        out.write(bytes);
                    }
                    return true;
                } else {
                    File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (dir == null) return false;
                    try (FileOutputStream fos = new FileOutputStream(new File(dir, filename))) {
                        fos.write(bytes);
                    }
                    return true;
                }
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void shareSubscription(String filename, String content) {
            try {
                File exportsDir = new File(getFilesDir(), "exports");
                if (!exportsDir.exists()) exportsDir.mkdirs();
                String safeName = filename.replaceAll("[^a-zA-Z0-9._-]", "_");
                File outFile = new File(exportsDir, safeName);
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(content.getBytes(StandardCharsets.UTF_8));
                }
                Uri contentUri = Uri.parse("content://" + getPackageName() + ExportFileProvider.AUTHORITY_SUFFIX + "/" + safeName);
                runOnUiThread(() -> {
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("text/plain");
                    share.putExtra(Intent.EXTRA_STREAM, contentUri);
                    share.putExtra(Intent.EXTRA_TEXT, content);
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(share, "分享 / 导入 gkd.json5"));
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "分享失败", Toast.LENGTH_SHORT).show());
            }
        }

        @JavascriptInterface
        public String startLocalServer(String payload) {
            try {
                return localSubServer.start(payload);
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void updateSubscriptionPayload(String payload) {
            localSubServer.updatePayload(payload);
        }

        @JavascriptInterface
        public void stopLocalServer() {
            localSubServer.stop();
        }

        @JavascriptInterface
        public void captureFromGkd(String tokenInput, String portStr, int delaySeconds, boolean autoStartHttp) {
            int port = parseGkdPort(portStr);
            int delay = Math.max(0, Math.min(15, delaySeconds));
            if (delay > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(MainActivity.this)) {
                requestOverlayPermission();
                postGkdStatus("首次使用需要授予「显示在其他应用上层」权限（用于切到目标界面后抓取），授权后请再点一次", "err");
                return;
            }
            new Thread(() -> captureFromGkdWorker(tokenInput, port, autoStartHttp, delay)).start();
        }

        @JavascriptInterface
        public boolean openGkdApp() {
            String[] pkgs = new String[]{"li.songe.gkd", "li.songe.gkd.debug"};
            for (String pkg : pkgs) {
                Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(launch);
                    return true;
                }
            }
            return false;
        }
    }
}

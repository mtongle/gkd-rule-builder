package com.tokay.gkdrulebuilder;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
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
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private static final int REQ_FILE_CHOOSER = 1001;

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private boolean pageReady = false;
    private String pendingSharedBase64 = null;
    private String pendingSharedName = null;
    private final LocalSubServer localSubServer = new LocalSubServer();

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

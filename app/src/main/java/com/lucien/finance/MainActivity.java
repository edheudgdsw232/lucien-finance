package com.lucien.finance;

import android.app.Activity;
import android.os.Bundle;
import android.content.Intent;
import android.content.ComponentName;
import android.provider.Settings;
import android.text.TextUtils;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import android.net.Uri;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebSettings;
import android.webkit.ValueCallback;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient.FileChooserParams;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private String pendingFileName;
    private String pendingFileContent;
    private String pendingMimeType;
    private static final int FILE_PICKER_REQUEST = 1001;
    private static final int CREATE_FILE_REQUEST = 1002;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(0xFFEDF3FB);
        getWindow().setNavigationBarColor(0xFFEDF3FB);
        getWindow().getDecorView().setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        webView.addJavascriptInterface(new FinanceBridge(), "Android");
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                return !request.getUrl().toString().startsWith("file:///android_asset/");
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !url.startsWith("file:///android_asset/");
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                Intent intent = params.createIntent();
                try { startActivityForResult(intent, FILE_PICKER_REQUEST); }
                catch (Exception e) { filePathCallback = null; callback.onReceiveValue(null); return false; }
                return true;
            }
        });
        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
    }

    private class FinanceBridge {
        @JavascriptInterface public void saveTextFile(String name, String content, String mime) {
            runOnUiThread(() -> {
                pendingFileName = name;
                pendingFileContent = content;
                pendingMimeType = (mime == null || mime.isEmpty()) ? "application/octet-stream" : mime;
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType(pendingMimeType);
                intent.putExtra(Intent.EXTRA_TITLE, pendingFileName);
                startActivityForResult(intent, CREATE_FILE_REQUEST);
            });
        }

        @JavascriptInterface public boolean isPaymentAccessibilityEnabled() {
            String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            return enabled.toLowerCase().contains(new ComponentName(MainActivity.this, PaymentAccessibilityService.class).flattenToString().toLowerCase());
        }

        @JavascriptInterface public String getPaymentRecognitionDebug() { return getSharedPreferences("lucien_expense_monitor", MODE_PRIVATE).getString("payment_recognition_debug", "尚未收到微信页面识别事件"); }

        @JavascriptInterface public void openPaymentAccessibilitySettings() {
            runOnUiThread(() -> {
                try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
                catch (Exception e) { android.widget.Toast.makeText(MainActivity.this, "无法打开无障碍设置", android.widget.Toast.LENGTH_SHORT).show(); }
            });
        }

        @JavascriptInterface public boolean isNotificationAccessEnabled() {
            String enabled = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
            if (enabled == null) return false;
            return enabled.contains(new ComponentName(MainActivity.this, ExpenseNotificationListener.class).flattenToString());
        }

        @JavascriptInterface public void openNotificationAccessSettings() {
            runOnUiThread(() -> {
                try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
                catch (Exception e) { android.widget.Toast.makeText(MainActivity.this, "无法打开通知权限设置", android.widget.Toast.LENGTH_SHORT).show(); }
            });
        }

        @JavascriptInterface public String getPendingExpenseNotifications() {
            SharedPreferences p = getSharedPreferences("lucien_expense_monitor", MODE_PRIVATE);
            return p.getString("pending_expenses", "[]");
        }

        @JavascriptInterface public void acknowledgeExpenseNotifications(String idsJson) {
            try {
                JSONArray ids = new JSONArray(idsJson);
                java.util.HashSet<String> accepted = new java.util.HashSet<>();
                for (int i = 0; i < ids.length(); i++) accepted.add(ids.optString(i));
                synchronized (ExpenseNotificationListener.class) {
                    SharedPreferences p = getSharedPreferences("lucien_expense_monitor", MODE_PRIVATE);
                    JSONArray old = new JSONArray(p.getString("pending_expenses", "[]"));
                    JSONArray keep = new JSONArray();
                    for (int i = 0; i < old.length(); i++) {
                        JSONObject item = old.optJSONObject(i);
                        if (item != null && !accepted.contains(item.optString("sourceId"))) keep.put(item);
                    }
                    p.edit().putString("pending_expenses", keep.toString()).apply();
                }
            } catch (Exception ignored) { }
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_PICKER_REQUEST) {
            if (filePathCallback != null) {
                Uri[] results = (resultCode == RESULT_OK && data != null && data.getData() != null) ? new Uri[]{data.getData()} : null;
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            }
        } else if (requestCode == CREATE_FILE_REQUEST) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingFileContent != null) {
                try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                    if (out != null) out.write(pendingFileContent.getBytes(StandardCharsets.UTF_8));
                    android.widget.Toast.makeText(this, "文件已保存", android.widget.Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    android.widget.Toast.makeText(this, "保存失败：" + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
                }
            }
            pendingFileName = pendingFileContent = pendingMimeType = null;
        }
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}
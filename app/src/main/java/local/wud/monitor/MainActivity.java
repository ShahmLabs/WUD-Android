package local.wud.monitor;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int NOTIFICATION_PERMISSION = 10;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ConnectionSettings settings;
    private LinearLayout root;
    private WebView web;
    private String accessKey = "";
    private boolean saved;
    private boolean connected;
    private boolean connecting;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        settings = new ConnectionSettings(this);
        root = column();
        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets edges = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(edges.left, edges.top, edges.right, edges.bottom);
                return insets;
            });
        }
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::navigateBack);
        }
        try {
            accessKey = settings.token();
            saved = !accessKey.isEmpty();
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            signIn(R.string.saved_key_failed);
            return;
        }
        if (saved) connect();
        else signIn(0);
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        if (saved && !connecting) connect();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        if (web != null) {
            root.removeView(web);
            web.destroy();
        }
        super.onDestroy();
    }

    private void connect() {
        connecting = true;
        connected = false;
        LinearLayout screen = nativeScreen(R.string.loading_title, R.string.loading_message);
        screen.addView(new ProgressBar(this), new LinearLayout.LayoutParams(dp(32), dp(32)));
        worker.execute(() -> {
            try {
                WudHost.Dashboard dashboard = WudHost.connect(this, accessKey);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    try {
                        if (!saved) settings.save(accessKey);
                        saved = true;
                        CookieManager.getInstance().setCookie(WudHost.ORIGIN + "/", dashboard.cookie,
                                accepted -> {
                                    if (isDestroyed()) return;
                                    connecting = false;
                                    if (Boolean.TRUE.equals(accepted)) {
                                        showDashboard(dashboard.html, true);
                                        worker.execute(() -> WudHost.saveSnapshot(this, accessKey));
                                    }
                                    else failure(R.string.connection_error);
                                });
                    } catch (GeneralSecurityException e) {
                        connecting = false;
                        signIn(R.string.saved_key_failed);
                    }
                });
            } catch (WudHost.Rejected e) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    connecting = false;
                    if (e.status == 401) signIn(R.string.invalid_key);
                    else failure(e.status == 403 ? R.string.account_error : R.string.connection_error);
                });
            } catch (IOException | JSONException e) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    connecting = false;
                    failure(R.string.connection_error);
                });
            }
        });
    }

    private void signIn(int message) {
        connected = false;
        LinearLayout screen = nativeScreen(R.string.login_title, R.string.login_message);
        if (message != 0) screen.addView(text(message, 14, R.color.error));
        EditText key = new EditText(this);
        key.setHint(R.string.access_key);
        key.setTextColor(getColor(R.color.primary_text));
        key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setSaveEnabled(false);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        screen.addView(key, new LinearLayout.LayoutParams(-1, -2));
        Button login = button(R.string.sign_in);
        login.setOnClickListener(view -> {
            String supplied = key.getText().toString().trim();
            if (!supplied.matches("[A-Za-z0-9_+/=-]{32,80}")) {
                key.setError(getString(R.string.invalid_key));
                return;
            }
            accessKey = supplied;
            saved = false;
            connect();
        });
        screen.addView(login);
    }

    private void failure(int message) {
        connected = false;
        LinearLayout screen = nativeScreen(R.string.failure_title, message);
        Button retry = button(R.string.retry);
        retry.setOnClickListener(view -> connect());
        screen.addView(retry);
        if (saved && WudHost.cachedHtml(this) != null) {
            Button cache = button(R.string.open_cached);
            cache.setOnClickListener(view -> {
                String html = WudHost.cachedHtml(this);
                if (html != null) showDashboard(html, false);
            });
            screen.addView(cache);
        }
        Button signIn = button(R.string.change_key);
        signIn.setOnClickListener(view -> signIn(0));
        screen.addView(signIn);
    }

    private void showDashboard(String html, boolean online) {
        connected = online;
        reset();
        web = new WebView(this);
        web.setBackgroundColor(getColor(R.color.background));
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setBlockNetworkLoads(!online);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        web.setWebChromeClient(new WebChromeClient());
        web.setOnLongClickListener(view -> {
            if (web.getHitTestResult().getType() != WebView.HitTestResult.UNKNOWN_TYPE) return false;
            menu(view);
            return true;
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                return !("https".equals(uri.getScheme()) && BuildConfig.DASHBOARD_HOST.equalsIgnoreCase(uri.getHost())
                        && uri.getPort() == 9445);
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        web.loadDataWithBaseURL(WudHost.ORIGIN + "/", html, "text/html", "UTF-8", null);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        navigateBack();
    }

    private void navigateBack() {
        if (web == null) finish();
        else if (web.canGoBack()) web.goBack();
        else menu(web);
    }

    private void menu(View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        popup.getMenu().add(0, 1, 0, R.string.reconnect);
        if (connected) popup.getMenu().add(0, 2, 1, R.string.start_alerts);
        popup.getMenu().add(0, 3, 2, R.string.stop_alerts);
        popup.getMenu().add(0, 4, 3, R.string.sign_out);
        popup.getMenu().add(0, 5, 4, R.string.close_app);
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: connect(); break;
                case 2: enableAlerts(); break;
                case 3: stopService(new Intent(this, WudNotifications.class)); break;
                case 4: signOut(); break;
                case 5: finish(); break;
                default: return false;
            }
            return true;
        });
        popup.show();
    }

    private void enableAlerts() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION);
        } else {
            startForegroundService(new Intent(this, WudNotifications.class));
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == NOTIFICATION_PERMISSION && results.length > 0
                && results[0] == PackageManager.PERMISSION_GRANTED && connected) {
            startForegroundService(new Intent(this, WudNotifications.class));
        }
    }

    private void signOut() {
        stopService(new Intent(this, WudNotifications.class));
        try {
            settings.save("");
        } catch (GeneralSecurityException e) {
            failure(R.string.saved_key_failed);
            return;
        }
        CookieManager.getInstance().removeAllCookies(null);
        WudHost.clearCache(this);
        android.webkit.WebStorage.getInstance().deleteAllData();
        saved = false;
        accessKey = "";
        signIn(0);
    }

    private LinearLayout nativeScreen(int title, int message) {
        reset();
        ScrollView scroll = new ScrollView(this);
        root.addView(scroll);
        LinearLayout content = column();
        content.setPadding(dp(24), dp(32), dp(24), dp(24));
        scroll.addView(content);
        content.addView(text(R.string.app_name, 18, R.color.accent));
        TextView headline = text(title, 30, R.color.primary_text);
        headline.setPadding(0, dp(24), 0, dp(8));
        content.addView(headline);
        TextView detail = text(message, 16, R.color.secondary_text);
        detail.setPadding(0, 0, 0, dp(16));
        content.addView(detail);
        return content;
    }

    private void reset() {
        root.removeAllViews();
        if (web != null) {
            web.destroy();
            web = null;
        }
    }

    private LinearLayout column() {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }

    private TextView text(int label, int size, int color) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(getColor(color));
        return view;
    }

    private Button button(int label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

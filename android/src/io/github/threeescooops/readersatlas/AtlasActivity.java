package io.github.threeescooops.readersatlas;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.webkit.*;
import android.widget.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;

public final class AtlasActivity extends Activity {
    private static final String MAP = "https://threeescooops.github.io/readers-world-atlas/atlas.html";
    private static final String SAVED = "https://appassets.androidplatform.net/assets/atlas.html";
    private WebView map;
    private volatile boolean trustedPage;
    private volatile boolean destroyed;

    private static boolean samePage(String value, String expected) {
        if (value == null) return false;
        Uri uri = Uri.parse(value);
        return expected.equals(uri.buildUpon().query(null).fragment(null).build().toString());
    }

    private static boolean isAtlasPage(String value) {
        return samePage(value, MAP) || samePage(value, SAVED);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(getColor(R.color.parchment));
        screen.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        map = new WebView(this);
        map.setBackgroundColor(getColor(R.color.parchment));
        map.getSettings().setJavaScriptEnabled(true);
        map.getSettings().setDomStorageEnabled(true);
        map.getSettings().setAllowFileAccess(false);
        map.getSettings().setAllowContentAccess(false);
        map.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        // Load new web releases when the app opens; live data requests carry
        // their own cache-busting timestamp. Offline starts use packaged assets.
        map.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE);
        map.addJavascriptInterface(new AtlasBridge(), "AtlasNative");
        map.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                // The bridge is available only in the trusted atlas. External
                // navigations, including iframe navigations, stay blocked.
                return !isAtlasPage(req.getUrl().toString());
            }
            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap icon) {
                trustedPage = isAtlasPage(url);
            }
            @Override public void onPageFinished(WebView v, String url) {
                if (isAtlasPage(url) && trustedPage) publishPageState();
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                Uri uri = req.getUrl();
                if (!"https".equals(uri.getScheme()) || !"appassets.androidplatform.net".equals(uri.getHost())) return null;
                String path = uri.getPath();
                if (path != null && path.startsWith("/assets/")) {
                    String file = path.substring("/assets/".length());
                    if (file.matches("[A-Za-z0-9_-]+\\.(html|js|css|json|png|svg|webmanifest)")) {
                        String type = file.endsWith(".js") ? "application/javascript"
                            : file.endsWith(".css") ? "text/css"
                            : file.endsWith(".json") || file.endsWith(".webmanifest") ? "application/json"
                            : file.endsWith(".png") ? "image/png" : file.endsWith(".svg") ? "image/svg+xml" : "text/html";
                        try { return new WebResourceResponse(type, "UTF-8", getAssets().open(file)); }
                        catch (IOException ignored) { }
                    }
                }
                return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", Collections.emptyMap(),
                    new ByteArrayInputStream(new byte[0]));
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError error) {
                if (req.isForMainFrame() && samePage(req.getUrl().toString(), MAP)) v.loadUrl(SAVED);
            }
            @Override public void onReceivedHttpError(WebView v, WebResourceRequest req, WebResourceResponse res) {
                if (req.isForMainFrame() && samePage(req.getUrl().toString(), MAP) && res.getStatusCode() >= 400) v.loadUrl(SAVED);
            }
        });
        screen.addView(map, new LinearLayout.LayoutParams(-1, 0, 1));
        Button add = new Button(this, null, android.R.attr.borderlessButtonStyle);
        add.setAllCaps(false);
        add.setText(R.string.add_widget);
        add.setTextColor(getColor(R.color.ink));
        add.setGravity(Gravity.CENTER);
        add.setOnClickListener(v -> pinWidget());
        screen.addView(add, new LinearLayout.LayoutParams(-1, -2));
        setContentView(screen);
        if (state == null || map.restoreState(state) == null) map.loadUrl(MAP);
    }

    public final class AtlasBridge {
        @JavascriptInterface public void publishLedger(String message) {
            if (!trustedPage || destroyed) return;
            try {
                final Ledger fresh = Ledger.fromBridge(getApplicationContext(), message);
                runOnUiThread(() -> {
                    if (trustedPage && !destroyed) Ledger.publish(AtlasActivity.this, fresh);
                });
            } catch (IOException | org.json.JSONException e) {
                Log.w("ReadersAtlas", "Ignored an invalid or non-live atlas snapshot");
            }
        }
    }

    private void publishPageState() {
        if (map == null || !trustedPage || destroyed) return;
        map.evaluateJavascript("(function(){try{var a=window.ReaderAtlas,s=a&&a.getState&&a.getState();"
            + "if(s&&s.live===true&&window.AtlasNative)AtlasNative.publishLedger(JSON.stringify(s));}catch(e){}})()", null);
    }

    private void refreshMap() {
        if (map == null || !trustedPage || destroyed) return;
        publishPageState();
        map.evaluateJavascript("(function(){var a=window.ReaderAtlas;if(a&&typeof a.refresh==='function'){"
            + "var p=a.refresh();if(p&&p.catch)p.catch(function(){});}})()", null);
    }

    private void pinWidget() {
        AppWidgetManager manager = getSystemService(AppWidgetManager.class);
        if (manager.isRequestPinAppWidgetSupported()) {
            Bundle extras = new Bundle();
            extras.putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, ReadingWidget.render(this, Ledger.last(this)));
            if (manager.requestPinAppWidget(new ComponentName(this, ReadingWidget.class), extras, null)) return;
        }
        new AlertDialog.Builder(this).setTitle(R.string.add_widget).setMessage(R.string.widget_picker)
            .setPositiveButton(android.R.string.ok, null).show();
    }

    @Override protected void onResume() {
        super.onResume();
        if (map != null) map.onResume();
        if (ReadingWidget.ids(this).length > 0) {
            StatsJob.ensurePeriodic(this);
            Ledger saved = Ledger.last(this);
            ReadingWidget.updateAll(this, saved);
            long age = System.currentTimeMillis() - saved.checked;
            if (saved.checked == 0 || age > 60000 || age < 0) StatsJob.requestImmediate(this);
        }
        refreshMap();
    }

    @Override protected void onPause() {
        if (map != null) map.onPause();
        super.onPause();
    }

    @Override public void onSaveInstanceState(Bundle state) {
        map.saveState(state);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        destroyed = true;
        trustedPage = false;
        if (map != null) {
            map.removeJavascriptInterface("AtlasNative");
            map.stopLoading();
            map.destroy();
        }
        super.onDestroy();
    }
}

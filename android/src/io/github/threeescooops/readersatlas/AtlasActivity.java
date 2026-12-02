package io.github.threeescooops.readersatlas;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.os.Bundle;
import android.view.Gravity;
import android.webkit.*;
import android.widget.*;
import java.io.IOException;

public final class AtlasActivity extends Activity {
    private static final String MAP = "https://threeescooops.github.io/readers-world-atlas/atlas.html";
    private static final String SAVED = "https://appassets.androidplatform.net/assets/atlas.html";
    private WebView map;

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
        map.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                if (!req.isForMainFrame()) return false;
                String url = req.getUrl().buildUpon().fragment(null).build().toString();
                return !MAP.equals(url) && !SAVED.equals(url);
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                if (!SAVED.equals(req.getUrl().toString())) return null;
                try {
                    return new WebResourceResponse("text/html", "UTF-8", getAssets().open("atlas.html"));
                } catch (IOException e) { return null; }
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError error) {
                if (req.isForMainFrame() && MAP.equals(req.getUrl().toString())) v.loadUrl(SAVED);
            }
            @Override public void onReceivedHttpError(WebView v, WebResourceRequest req, WebResourceResponse res) {
                if (req.isForMainFrame() && MAP.equals(req.getUrl().toString()) && res.getStatusCode() >= 400) v.loadUrl(SAVED);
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
        if (ReadingWidget.ids(this).length > 0 && System.currentTimeMillis() - Ledger.last(this).checked > 60000)
            StatsJob.schedule(this);
    }

    @Override public void onSaveInstanceState(Bundle state) {
        map.saveState(state);
        super.onSaveInstanceState(state);
    }
}

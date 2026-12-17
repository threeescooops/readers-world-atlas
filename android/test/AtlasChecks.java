package io.github.threeescooops.readersatlas.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.appwidget.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.webkit.WebView;
import java.lang.reflect.*;
import java.util.concurrent.*;
import org.json.*;

public final class AtlasChecks extends Instrumentation {
    private static final String SHEET = "1vA4ALaNS7Zzmreb69lO7c04d4bb8k2chWaQFKOx5eUU";
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }

    private static void check(boolean accept, String message) {
        if (!accept) throw new AssertionError(message);
        android.util.Log.i("AtlasChecks", message);
    }

    private String js(WebView map, String code) throws Exception {
        ArrayBlockingQueue<String> output = new ArrayBlockingQueue<>(1);
        runOnMainSync(() -> map.evaluateJavascript(code, output::offer));
        // Cold CI emulators can take longer to service WebView callbacks.
        // Keep the same behavioural assertions with a bounded startup allowance.
        String value = output.poll(30, TimeUnit.SECONDS);
        check(value != null, "WebView JavaScript completed");
        return value;
    }

    private static JSONObject row(String title, String country) throws JSONException {
        return new JSONObject().put("Title", title).put("Author", "Test author")
            .put("Genre", "Fiction").put("Gender", "").put("Country", country);
    }

    private static JSONObject envelope(JSONArray rows, long time) throws JSONException {
        return new JSONObject().put("version", 1).put("sheet", SHEET).put("fetchedAt", time).put("rows", rows);
    }

    private static void rejected(Method method, Context context, JSONObject payload, String message) throws Exception {
        try { method.invoke(null, context, payload.toString()); }
        catch (InvocationTargetException e) {
            check(e.getCause() instanceof JSONException, message);
            return;
        }
        throw new AssertionError(message);
    }

    private void widgetLabel(AppWidgetHostView view, int totalsId, int books, int countries) throws Exception {
        java.text.NumberFormat n = java.text.NumberFormat.getIntegerInstance();
        String expected = "BOOKS READ: " + n.format(books) + "\nCOUNTRIES: " + n.format(countries);
        final boolean[] matches = {false};
        for (int i = 0; i < 30 && !matches[0]; i++) {
            runOnMainSync(() -> {
                TextView totals = view.findViewById(totalsId);
                matches[0] = totals != null && expected.contentEquals(totals.getText());
            });
            if (!matches[0]) Thread.sleep(100);
        }
        check(matches[0], "Bound widget displays " + books + " books and " + countries + " countries");
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        AppWidgetHost host = null;
        int id = -1;
        try {
            Context ctx = getTargetContext();
            String pkg = ctx.getPackageName();
            SharedPreferences saved = ctx.getSharedPreferences("ledger", Context.MODE_PRIVATE);
            AppWidgetManager manager = ctx.getSystemService(AppWidgetManager.class);
            JobScheduler jobs = ctx.getSystemService(JobScheduler.class);
            ComponentName widget = new ComponentName(pkg, pkg + ".ReadingWidget");
            AppWidgetProviderInfo provider = null;
            for (AppWidgetProviderInfo item : manager.getInstalledProviders()) {
                if (widget.equals(item.provider)) provider = item;
            }
            check(provider != null && provider.targetCellWidth == 2 && provider.targetCellHeight == 1
                    && provider.updatePeriodMillis == 0, "2x1 widget delegates background updates to the persistent scheduler");
            check(ctx.getPackageManager().getPackageInfo(pkg, 0).versionCode == 3, "Upgrade keeps the package and increments its version");

            Class<?> ledger = Class.forName(pkg + ".Ledger", true, ctx.getClassLoader());
            Method count = ledger.getDeclaredMethod("count", JSONObject.class, JSONObject.class);
            Method countRows = ledger.getDeclaredMethod("countRows", JSONArray.class, JSONObject.class, long.class);
            Method fromBridge = ledger.getDeclaredMethod("fromBridge", Context.class, String.class);
            Method publish = ledger.getDeclaredMethod("publish", Context.class, ledger);
            count.setAccessible(true); countRows.setAccessible(true); fromBridge.setAccessible(true); publish.setAccessible(true);
            Field books = ledger.getDeclaredField("books"), countries = ledger.getDeclaredField("countries");
            books.setAccessible(true); countries.setAccessible(true);
            JSONObject aliases = new JSONObject().put("usa", "united states of america")
                .put("ivory coast", "cote d ivoire").put("uk", "united kingdom");
            JSONArray records = new JSONArray();
            JSONArray cells = new JSONArray();
            for (String country : new String[]{"USA", "United States of America", " Côte d’Ivoire ", "Ivory Coast", "", "UK", " \u00a0 "})
                records.put(row("A book", country));
            records.put(row(" \u00a0\ufeff ", "UK"));
            for (int i = 0; i < records.length(); i++) {
                JSONObject record = records.getJSONObject(i);
                JSONArray values = new JSONArray();
                for (String field : new String[]{"Title", "Author", "Genre", "Gender", "Country"})
                    values.put(new JSONObject().put("v", record.getString(field)));
                cells.put(new JSONObject().put("c", values));
            }
            // Google may provide a formatted country label instead of the raw cell value.
            cells.getJSONObject(5).getJSONArray("c").getJSONObject(4).put("v", "unused raw value").put("f", "UK");
            JSONObject sheet = new JSONObject().put("status", "ok").put("table", new JSONObject().put("rows", cells));
            Object tally = count.invoke(null, sheet, aliases);
            Object direct = countRows.invoke(null, records, aliases, System.currentTimeMillis());
            check(books.getInt(tally) == 5 && countries.getInt(tally) == 3
                    && books.getInt(direct) == 5 && countries.getInt(direct) == 3,
                "Live Google rows and app rows use matching trimming, formatted values and country aliases");
            Object empty = countRows.invoke(null, new JSONArray(), aliases, System.currentTimeMillis());
            check(books.getInt(empty) == 0 && countries.getInt(empty) == 0, "A confirmed empty sheet gives zero totals");

            saved.edit().clear().commit();
            long time = System.currentTimeMillis();
            Object newer = countRows.invoke(null, records, aliases, time - 500);
            Object older = countRows.invoke(null, new JSONArray().put(row("Old response", "UK")), aliases, time - 1000);
            check((Boolean) publish.invoke(null, ctx, newer), "New live data is accepted");
            check(!(Boolean) publish.invoke(null, ctx, older) && saved.getInt("books", -1) == 5,
                "An older in-flight response cannot overwrite newer saved totals");
            rejected(fromBridge, ctx, envelope(records, time).put("sheet", "another-sheet"), "Bridge rejects another sheet");
            rejected(fromBridge, ctx, envelope(records, time + 3600000), "Bridge rejects a future timestamp");
            rejected(fromBridge, ctx, envelope(records, time).put("live", false), "Offline fallback cannot replace live data");
            rejected(fromBridge, ctx, envelope(records, time).put("endpoint", "https://example.invalid/exec"),
                "Bridge rejects an untrusted endpoint");
            String testEndpoint = "https://script.google.com/macros/s/AtlasTestOnly/exec";
            Object connected = fromBridge.invoke(null, ctx, envelope(records, time).put("endpoint", testEndpoint).toString());
            check((Boolean) publish.invoke(null, ctx, connected)
                    && testEndpoint.equals(ctx.getSharedPreferences("ledger-network", Context.MODE_PRIVATE).getString("endpoint", "")),
                "An accepted live app connection shares its public read endpoint with the widget");
            saved.edit().clear().commit();
            ctx.getSharedPreferences("ledger-network", Context.MODE_PRIVATE).edit().clear().commit();

            Intent open = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Activity activity = startActivitySync(open);
            LinearLayout screen = (LinearLayout) ((ViewGroup) activity.findViewById(android.R.id.content)).getChildAt(0);
            Button pin = (Button) screen.getChildAt(1);
            check("Add widget".contentEquals(pin.getText()), "App keeps its Add widget button");
            WebView map = (WebView) screen.getChildAt(0);
            runOnMainSync(() -> {
                map.stopLoading();
                map.getSettings().setBlockNetworkLoads(true);
                map.loadUrl("https://appassets.androidplatform.net/assets/atlas.html");
            });
            boolean ready = false;
            for (int i = 0; i < 30 && !ready; i++) {
                ready = "true".equals(js(map, "!!(window.ReaderAtlas && window.AtlasNative && document.querySelector('#map')"
                    + " && document.querySelectorAll('.country').length>100 && document.querySelector('#summary').textContent.includes('countries'))"));
                if (!ready) Thread.sleep(300);
            }
            check(ready, "Bundled atlas and bridge load with network requests blocked");

            host = new AppWidgetHost(ctx, 902);
            id = host.allocateAppWidgetId();
            check(manager.bindAppWidgetIdIfAllowed(id, widget), "Launcher can bind the existing widget provider");
            final int instance = id;
            AppWidgetHost finalHost = host;
            final AppWidgetProviderInfo info = provider;
            final AppWidgetHostView[] view = new AppWidgetHostView[1];
            runOnMainSync(() -> { finalHost.startListening(); view[0] = finalHost.createView(ctx, instance, info); });
            int totalsId = ctx.getResources().getIdentifier("reading_totals", "id", pkg);
            jobs.cancel(4714);
            jobs.cancel(4715);
            JSONArray bridgeRows = new JSONArray().put(row("First", "UK")).put(row("Second", "United Kingdom"))
                .put(row("Third", "New Zealand"));
            long bridgeTime = System.currentTimeMillis();
            js(map, "AtlasNative.publishLedger(" + JSONObject.quote(envelope(bridgeRows, bridgeTime).toString()) + ");true");
            widgetLabel(view[0], totalsId, 3, 2);
            check(saved.getLong("fetchedAt", 0) == bridgeTime, "App's successful fetch/save reaches the existing widget immediately");
            js(map, "AtlasNative.publishLedger(" + JSONObject.quote(envelope(new JSONArray(), bridgeTime - 1).toString()) + ");true");
            waitForIdleSync();
            check(saved.getInt("books", -1) == 3, "Late stale bridge data leaves the live widget unchanged");

            js(map, "window.__savedAtlasRefresh=ReaderAtlas.refresh;window.__resumeChecks=0;"
                + "ReaderAtlas.refresh=function(){window.__resumeChecks++;return Promise.resolve();};true");
            runOnMainSync(() -> { callActivityOnPause(activity); callActivityOnResume(activity); });
            check("1".equals(js(map, "window.__resumeChecks")), "Resuming the app requests a fresh ledger");
            js(map, "ReaderAtlas.refresh=window.__savedAtlasRefresh;delete window.__savedAtlasRefresh;true");

            // Simulate the package-replaced callback on the real provider: the
            // existing home-screen instance must recover its schedule unaided.
            jobs.cancel(4714);
            jobs.cancel(4715);
            BroadcastReceiver receiver = (BroadcastReceiver) Class.forName(pkg + ".ReadingWidget", true, ctx.getClassLoader())
                .getConstructor().newInstance();
            runOnMainSync(() -> receiver.onReceive(ctx, new Intent(Intent.ACTION_MY_PACKAGE_REPLACED)));
            JobInfo background = jobs.getPendingJob(4714);
            check(background != null && background.isPeriodic() && background.isPersisted()
                    && background.getIntervalMillis() == 15 * 60 * 1000,
                "An app update restores a persistent 15-minute refresh schedule");

            // WebView remains offline: this proves the native job independently
            // obtains current rows and updates the already-bound widget.
            try (ParcelFileDescriptor output = getUiAutomation().executeShellCommand("cmd jobscheduler run -f " + pkg + " 4714");
                 java.io.InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(output)) {
                byte[] buffer = new byte[256]; while (input.read(buffer) != -1) { }
            }
            long deadline = SystemClock.elapsedRealtime() + 70000;
            while (saved.getLong("fetchedAt", 0) <= bridgeTime && SystemClock.elapsedRealtime() < deadline) Thread.sleep(500);
            check(saved.getLong("fetchedAt", 0) > bridgeTime, "Background job fetched newer live data without the WebView");
            final int liveBooks = saved.getInt("books", -1), liveCountries = saved.getInt("countries", -1);
            check(liveBooks >= liveCountries && liveCountries > 0, "Live ledger returned sensible totals");
            widgetLabel(view[0], totalsId, liveBooks, liveCountries);
            android.util.Log.i("AtlasChecks", "Live Android widget: " + liveBooks + " books across " + liveCountries + " countries");

            runOnMainSync(() -> {
                View card = view[0].findViewById(ctx.getResources().getIdentifier("widget", "id", pkg));
                TextView totals = card.findViewById(totalsId);
                View dragon = card.findViewById(ctx.getResources().getIdentifier("dragon", "id", pkg));
                for (int[] dp : new int[][]{{110, 40}, {150, 56}}) {
                    float density = ctx.getResources().getDisplayMetrics().density;
                    int width = Math.round(dp[0] * density), height = Math.round(dp[1] * density);
                    card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                    card.layout(0, 0, width, height);
                    android.text.Layout layout = totals.getLayout();
                    check(dragon.getRight() < totals.getLeft() && layout.getLineCount() == 2,
                        "Dragon sits left of two lines at " + dp[0] + "x" + dp[1] + "dp");
                    int split = totals.getText().toString().indexOf('\n');
                    check(layout.getLineStart(1) == split + 1 && layout.getLineEnd(1) == totals.length()
                            && layout.getLineWidth(0) <= totals.getWidth() + 1 && layout.getLineWidth(1) <= totals.getWidth() + 1
                            && layout.getHeight() <= totals.getHeight(), "Both full stat lines fit");
                    if (dp[0] == 150) {
                        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888);
                        card.draw(new android.graphics.Canvas(bitmap));
                        try (java.io.FileOutputStream png = new java.io.FileOutputStream(new java.io.File(ctx.getExternalFilesDir(null), "reading-totals.png"))) {
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png);
                        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
                    }
                }
                check(card.performClick(), "Widget retains its working map launch action");
            });
            result.putString("stream", "PASS: widget registration, shared counting, stale-result rejection, offline WebView, live bridge, "
                + "resume refresh, persisted scheduling, native live refresh and compact layout. Live count: "
                + liveBooks + " books across " + liveCountries + " countries.\n");
            status = Activity.RESULT_OK;
        } catch (Throwable t) {
            result.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(t));
        } finally {
            if (host != null && id != -1) host.deleteAppWidgetId(id);
            finish(status, result);
        }
    }
}

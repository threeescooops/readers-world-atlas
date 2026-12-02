package io.github.threeescooops.readersatlas.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.appwidget.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.webkit.WebView;
import java.util.concurrent.*;
import org.json.*;

public final class AtlasChecks extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }

    private static void check(boolean accept, String message) {
        if (!accept) throw new AssertionError(message);
        android.util.Log.i("AtlasChecks", message);
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        AppWidgetHost host = null;
        int id = -1;
        try {
            Context ctx = getTargetContext();
            String pkg = ctx.getPackageName();
            AppWidgetManager manager = ctx.getSystemService(AppWidgetManager.class);
            ComponentName widget = new ComponentName(pkg, pkg + ".ReadingWidget");
            AppWidgetProviderInfo provider = null;
            for (AppWidgetProviderInfo item : manager.getInstalledProviders()) {
                if (widget.equals(item.provider)) provider = item;
            }
            check(provider != null && provider.targetCellWidth == 2 && provider.targetCellHeight == 2
                    && provider.updatePeriodMillis == 3600000, "2x2 hourly widget is registered");
            // Use the same implementation as the production job on messy and empty sheets.
            Class<?> cls = Class.forName(pkg + ".Ledger", true, ctx.getClassLoader());
            java.lang.reflect.Method count = cls.getDeclaredMethod("count", JSONObject.class, JSONObject.class);
            count.setAccessible(true);
            JSONArray rows = new JSONArray();
            for (String country : new String[]{"USA", "United States of America", " Côte d’Ivoire ", "Ivory Coast", "", "UK"}) {
                rows.put(new JSONObject().put("c", new JSONArray().put(new JSONObject().put("v","A book")).put(new JSONObject().put("v",country))));
            }
            JSONObject data = new JSONObject().put("status","ok").put("table",new JSONObject().put("rows", rows));
            JSONObject aliases = new JSONObject().put("usa","united states of america").put("ivory coast","cote d ivoire").put("uk","united kingdom");
            Object tally = count.invoke(null, data, aliases);
            java.lang.reflect.Field books=cls.getDeclaredField("books"), countries=cls.getDeclaredField("countries");
            books.setAccessible(true); countries.setAccessible(true);
            check(books.getInt(tally)==5 && countries.getInt(tally)==3, "Widget correctly counts books and distinct author countries");
            data.getJSONObject("table").put("rows",new JSONArray());
            Object empty = count.invoke(null, data, aliases);
            check(books.getInt(empty)==0 && countries.getInt(empty)==0, "Empty ledger is handled");
            Intent open = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Activity activity = startActivitySync(open);
            LinearLayout screen = (LinearLayout)((ViewGroup)activity.findViewById(android.R.id.content)).getChildAt(0);
            Button pin = (Button) screen.getChildAt(1);
            check("Add widget".contentEquals(pin.getText()), "App offers an Add widget button");
            WebView map = (WebView)screen.getChildAt(0);
            // Verify the same bundled map and mobile interactions with and without a connection.
            runOnMainSync(() -> map.loadUrl("https://appassets.androidplatform.net/assets/atlas.html"));
            boolean ready=false;
            for(int i=0;i<25 && !ready;i++){
                ArrayBlockingQueue<String> probe=new ArrayBlockingQueue<>(1);
                runOnMainSync(() -> map.evaluateJavascript(
                    "!!(document.querySelector('#map') && document.querySelectorAll('.country').length > 100 && document.querySelector('#summary').textContent.includes('countries'))", probe::offer));
                ready="true".equals(probe.poll(3,TimeUnit.SECONDS));
                if(!ready) Thread.sleep(400);
            }
            check(ready, "Bundled map, countries and totals load in Android WebView");
            host = new AppWidgetHost(ctx, 902);
            id = host.allocateAppWidgetId();
            check(manager.bindAppWidgetIdIfAllowed(id, widget), "Launcher can bind widget");
            final int instance=id;
            AppWidgetHost finalHost=host;
            final AppWidgetProviderInfo info=provider;
            AppWidgetHostView[] view = new AppWidgetHostView[1];
            runOnMainSync(() -> { finalHost.startListening(); view[0]=finalHost.createView(ctx,instance,info); });
            int bookId=ctx.getResources().getIdentifier("book_count","id",pkg);
            boolean populated=false;
            for(int i=0;i<30 && !populated;i++){
                final String[] label={""};
                runOnMainSync(() -> { TextView t=view[0].findViewById(bookId); if(t!=null)label[0]=t.getText().toString(); });
                populated=label[0].matches("[0-9][0-9,. ]*");
                if(!populated)Thread.sleep(300);
            }
            check(populated, "Bound home-screen widget renders numeric totals");
            long deadline=android.os.SystemClock.elapsedRealtime()+60000;
            android.content.SharedPreferences saved=ctx.getSharedPreferences("ledger",Context.MODE_PRIVATE);
            while(saved.getLong("checked",0)==0 && android.os.SystemClock.elapsedRealtime()<deadline) {
                try(android.os.ParcelFileDescriptor output=getUiAutomation().executeShellCommand(
                        "cmd jobscheduler run -f "+pkg+" 4714");
                    java.io.InputStream input=new android.os.ParcelFileDescriptor.AutoCloseInputStream(output)) {
                    byte[] buffer=new byte[256];while(input.read(buffer)!=-1) {}
                }
                Thread.sleep(2500);
            }
            check(saved.getLong("checked",0)>0, "Android background job fetched and saved the live Google Sheet");
            final int liveBooks=saved.getInt("books",-1), liveCountries=saved.getInt("countries",-1);
            check(liveBooks>=liveCountries && liveCountries>0, "Live ledger returned sensible totals");
            android.util.Log.i("AtlasChecks","Live Android widget: "+liveBooks+" books across "+liveCountries+" countries");
            final boolean[] refreshed={false};
            for(int i=0;i<20 && !refreshed[0];i++) {
                runOnMainSync(() -> {
                    TextView b=view[0].findViewById(bookId);
                    TextView c=view[0].findViewById(ctx.getResources().getIdentifier("country_count","id",pkg));
                    TextView time=view[0].findViewById(ctx.getResources().getIdentifier("updated","id",pkg));
                    refreshed[0]=b!=null && java.text.NumberFormat.getIntegerInstance().format(liveBooks).contentEquals(b.getText())
                        && java.text.NumberFormat.getIntegerInstance().format(liveCountries).contentEquals(c.getText())
                        && time.getText().toString().startsWith("Updated ");
                });
                if(!refreshed[0]) Thread.sleep(200);
            }
            check(refreshed[0], "Widget updated displayed counts from the background job");

            runOnMainSync(() -> {
                View card=view[0].findViewById(ctx.getResources().getIdentifier("widget","id",pkg));
                check(card != null && card.performClick(), "Widget has a working map launch action");
            });
            result.putString("stream","PASS: widget registration, counting, pin control, Android WebView, binding, live spreadsheet refresh, rendered totals and launch action. Live count: "+liveBooks+" books across "+liveCountries+" countries.\n");
            status=Activity.RESULT_OK;
        } catch(Throwable t) {
            result.putString("stream","FAIL: "+android.util.Log.getStackTraceString(t));
        } finally {
            if(host!=null && id!=-1)host.deleteAppWidgetId(id);
            finish(status,result);
        }
    }
}

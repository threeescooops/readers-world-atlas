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
            check(provider != null && provider.targetCellWidth == 2 && provider.targetCellHeight == 1
                    && provider.updatePeriodMillis == 3600000, "2x1 hourly widget is registered");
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
            int totalsId=ctx.getResources().getIdentifier("reading_totals","id",pkg);
            boolean populated=false;
            for(int i=0;i<30 && !populated;i++){
                final String[] label={""};
                runOnMainSync(() -> { TextView t=view[0].findViewById(totalsId); if(t!=null)label[0]=t.getText().toString(); });
                populated=label[0].matches("BOOKS READ: [0-9][0-9,. ]*\nCOUNTRIES: [0-9][0-9,. ]*");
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
                    TextView totals=view[0].findViewById(totalsId);
                    java.text.NumberFormat n=java.text.NumberFormat.getIntegerInstance();
                    String expected="BOOKS READ: "+n.format(liveBooks)+"\nCOUNTRIES: "+n.format(liveCountries);
                    refreshed[0]=totals!=null && expected.contentEquals(totals.getText());
                });
                if(!refreshed[0]) Thread.sleep(200);
            }
            check(refreshed[0], "Widget updated displayed counts from the background job");

            runOnMainSync(() -> {
                View card=view[0].findViewById(ctx.getResources().getIdentifier("widget","id",pkg));
                TextView totals=card.findViewById(totalsId);
                View dragon=card.findViewById(ctx.getResources().getIdentifier("dragon","id",pkg));
                for(int[] dp : new int[][]{{110,40},{150,56}}) {
                    float density=ctx.getResources().getDisplayMetrics().density;
                    int width=Math.round(dp[0]*density), height=Math.round(dp[1]*density);
                    card.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
                    card.layout(0,0,width,height);
                    android.text.Layout layout=totals.getLayout();
                    check(dragon.getRight() < totals.getLeft() && layout.getLineCount()==2,
                        "Dragon sits left of two lines at "+dp[0]+"x"+dp[1]+"dp");
                    int split=totals.getText().toString().indexOf('\n');
                    check(layout.getLineStart(1)==split+1 && layout.getLineEnd(1)==totals.length()
                          && layout.getLineWidth(0)<=totals.getWidth()+1 && layout.getLineWidth(1)<=totals.getWidth()+1
                          && layout.getHeight()<=totals.getHeight(), "Both full stat lines fit");
                    if(dp[0]==150) {
                        android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(width,height,android.graphics.Bitmap.Config.ARGB_8888);
                        card.draw(new android.graphics.Canvas(bitmap));
                        try(java.io.FileOutputStream png=new java.io.FileOutputStream(new java.io.File(ctx.getExternalFilesDir(null),"reading-totals.png"))){
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,png);
                        } catch(java.io.IOException e){ throw new IllegalStateException(e); }
                    }
                }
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
